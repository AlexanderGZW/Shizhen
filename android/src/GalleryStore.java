package app.shizhen.lan;

import android.content.Context;
import android.database.Cursor;
import android.database.DatabaseUtils;
import android.database.sqlite.*;
import java.util.*;

// A single gallery worker owns this connection. No access to the backup ledger.
final class GalleryStore extends SQLiteOpenHelper {
    static final long LIMIT=512L*1024*1024;
    static final int PAGE=60;
    static final String PHOTOS="CREATE TABLE photos(id INTEGER PRIMARY KEY AUTOINCREMENT,album TEXT NOT NULL,ref TEXT NOT NULL,version TEXT NOT NULL,stamp TEXT NOT NULL,kind INTEGER,ext TEXT,UNIQUE(album,ref))";
    static final String SORT="CREATE INDEX timeline ON photos(album,stamp DESC,id DESC)";
    static final String TILES="CREATE TABLE tiles(id INTEGER PRIMARY KEY REFERENCES photos ON DELETE CASCADE,used INTEGER NOT NULL,image BLOB NOT NULL)";
    static final String DAYS="SELECT substr(stamp,1,8),count(*) FROM photos WHERE album=? GROUP BY 1 ORDER BY 1 DESC";
    static final String FETCH="SELECT id,ref,stamp,kind,ext FROM photos WHERE album=? ORDER BY stamp DESC,id DESC LIMIT 60 OFFSET ?";
    static final String CACHED_ONLY=" AND EXISTS (SELECT 1 FROM tiles WHERE tiles.id=photos.id)";
    static final String EVICT="DELETE FROM tiles WHERE id=(SELECT id FROM tiles ORDER BY used,id LIMIT 1)";
    static final String STAGE="CREATE TEMP TABLE incoming(ref TEXT PRIMARY KEY,version TEXT,stamp TEXT,kind INTEGER,ext TEXT)";
    static final String PRUNE="DELETE FROM photos WHERE album=? AND NOT EXISTS (SELECT 1 FROM incoming i WHERE i.ref=photos.ref AND i.version=photos.version AND i.version<>'')";
    // Same set of rows as PRUNE, including photos whose version is unknown.
    static final String IMPACT="SELECT count(*),count(i.ref),coalesce(sum(p.f),0),coalesce(sum(p.p),0),count(t.id) FROM photos p LEFT JOIN incoming i ON i.ref=p.ref LEFT JOIN tiles t ON t.id=p.id WHERE p.album=? AND (i.version IS NULL OR i.version='' OR i.version<>p.version)";
    static final String ADD="INSERT OR IGNORE INTO photos(album,ref,version,stamp,kind,ext) SELECT ?,ref,version,stamp,kind,ext FROM incoming";
    static final String PLUS="CREATE TRIGGER add_size AFTER INSERT ON tiles BEGIN UPDATE budget SET bytes=bytes+length(new.image); END";
    static final String MINUS="CREATE TRIGGER sub_size AFTER DELETE ON tiles BEGIN UPDATE budget SET bytes=bytes-length(old.image); END";
    static final class Album {
        final String key,title;
        final int count,cached,pending;
        Album(Cursor c){key=c.getString(0);title=c.getString(1);count=c.getInt(2);cached=c.getInt(3);pending=c.getInt(4);}
        boolean local(){return key.startsWith("content:");}
        boolean linked(){return key.startsWith("trip-");}
        String source(){return linked()?"旅行同步":local()?"手机目录":"电脑快照";}
    }
    static final class Photo {
        final long id;
        final String ref,stamp,ext;
        final int kind,scene,reason,members;
        final boolean favorite,pinned,pick,canPin;
        Photo(Cursor c){id=c.getLong(0);ref=c.getString(1);stamp=c.getString(2);kind=c.getInt(3);ext=c.getString(4);
            scene=c.getInt(5);reason=c.getInt(6);favorite=c.getInt(7)!=0;
            canPin=c.getInt(11)==0;pinned=canPin&&c.getInt(8)!=0;
            pick=c.getInt(9)!=0;members=c.getInt(10);}
    }
    static final class Day {
        final String date;
        final int first,size;
        int line;
        Day(String d,int f,int s){date=d;first=f;size=s;}
    }
    GalleryStore(Context context){super(context.getApplicationContext(),"gallery09.sqlite",null,3);}
    public void onConfigure(SQLiteDatabase db){
        db.setForeignKeyConstraintsEnabled(true);
        if(db.getVersion()==0)db.execSQL("PRAGMA auto_vacuum=FULL");
    }
    public void onCreate(SQLiteDatabase db){
        db.execSQL("CREATE TABLE albums(key TEXT PRIMARY KEY,title TEXT,updated INTEGER)");
        db.execSQL(PHOTOS);db.execSQL(SORT);db.execSQL(TILES);
        db.execSQL("CREATE INDEX least ON tiles(used,id)");
        db.execSQL("CREATE TABLE budget(bytes INTEGER)");
        db.execSQL("INSERT INTO budget VALUES(0)");
        db.execSQL(PLUS);db.execSQL(MINUS);Journey.install(db);
    }
    public void onUpgrade(SQLiteDatabase db,int old,int next){
        if(old==1)Journey.install(db);
        else if(old==2)db.execSQL("ALTER TABLE photos ADD COLUMN pinBlocked INTEGER NOT NULL DEFAULT 0");
    }
    SQLiteDatabase db(){return getWritableDatabase();}
    void transaction(Runnable r){
        SQLiteDatabase d=db();d.beginTransaction();
        try{r.run();d.setTransactionSuccessful();}finally{d.endTransaction();}
    }
    long bytes(){return DatabaseUtils.longForQuery(db(),"SELECT bytes FROM budget",null);}
    ArrayList<Album> albums(){
        ArrayList<Album> list=new ArrayList<>();
        try(Cursor c=db().rawQuery("SELECT a.key,a.title,count(p.id),count(t.id),(SELECT count(*) FROM edits e WHERE e.album=a.key) FROM albums a LEFT JOIN photos p ON p.album=a.key LEFT JOIN tiles t ON t.id=p.id GROUP BY a.key ORDER BY a.updated DESC",null)){
            while(c.moveToNext())list.add(new Album(c));
        }
        return list;
    }
    // Counts and paged reads must address exactly the same filtered rows.
    String filter(int view,boolean cachedOnly){
        return Journey.filter(view)+(cachedOnly?CACHED_ONLY:"");
    }
    ArrayList<Day> days(String key,int view,boolean cachedOnly){
        ArrayList<Day> list=new ArrayList<>();int start=0;
        try(Cursor c=db().rawQuery(DAYS.replace(" GROUP BY",filter(view,cachedOnly)+" GROUP BY"),new String[]{key})){
            while(c.moveToNext()){
                int size=c.getInt(1);
                list.add(new Day(c.getString(0),start,size));start+=size;
            }
        }
        return list;
    }
    ArrayList<Photo> page(String key,int offset,int view,boolean cachedOnly){
        ArrayList<Photo> list=new ArrayList<>();
        try(Cursor c=db().rawQuery(FETCH.replace("ext FROM","ext,scene,reason,f,p,chosen,members,pinBlocked FROM").replace(" ORDER BY",filter(view,cachedOnly)+" ORDER BY"),new String[]{key,""+offset})){
            while(c.moveToNext())list.add(new Photo(c));
        }
        return list;
    }
    static final class Refresh {
        final String key,title;
        final int found,missing,changed,favorites,pins,tiles;
        Refresh(String k,String name,int total,Cursor c){
            key=k;title=name;found=total;
            changed=c.getInt(1);missing=c.getInt(0)-changed;
            favorites=c.getInt(2);pins=c.getInt(3);tiles=c.getInt(4);
        }
        boolean needsConfirmation(){return missing!=0||changed!=0;}
    }
    private Refresh pendingRefresh;
    void discardIncoming(){
        pendingRefresh=null;
        db().execSQL("DROP TABLE IF EXISTS temp.incoming");
    }
    void begin(){
        discardIncoming();
        db().execSQL(STAGE);
    }
    void stage(String ref,String version,String stamp,int kind,String ext){
        if(pendingRefresh!=null)throw new IllegalStateException();
        db().execSQL("INSERT INTO incoming VALUES(?,?,?,?,?)",new Object[]{ref,version,stamp,kind,ext});
    }
    boolean reuse(String key,String ref,String version){
        if(pendingRefresh!=null)throw new IllegalStateException();
        if(version.isEmpty())return false;
        try(SQLiteStatement cmd=db().compileStatement("INSERT INTO incoming SELECT ref,version,stamp,kind,ext FROM photos WHERE album=? AND ref=? AND version=?")){
            cmd.bindString(1,key);cmd.bindString(2,ref);cmd.bindString(3,version);
            return cmd.executeInsert()!=-1;
        }
    }
    Refresh preview(String key,String title,int found){
        try(Cursor c=db().rawQuery(IMPACT,new String[]{key})){
            if(!c.moveToFirst())throw new IllegalStateException();
            return pendingRefresh=new Refresh(key,title,found,c);
        }
    }
    void apply(Refresh refresh,Runnable check){
        // A delayed dialog must never publish a newer scan under an old key.
        if(refresh==null||refresh!=pendingRefresh)throw new java.util.concurrent.CancellationException();
        pendingRefresh=null;
        publish(refresh.key,refresh.title,check);
    }
    void publish(String key,String title){
        if(pendingRefresh!=null)throw new IllegalStateException();
        publish(key,title,()->{});
    }
    private void publish(String key,String title,Runnable check){
        transaction(()->{
            check.run();
            if(key.startsWith("trip-"))Journey.preserveRestrictions(db(),key);
            db().execSQL(PRUNE,new String[]{key});
            db().execSQL(ADD,new String[]{key});
            db().execSQL("INSERT OR REPLACE INTO albums VALUES(?,?,?)",new Object[]{key,title,System.currentTimeMillis()});
            if(key.startsWith("trip-"))Journey.merge(db(),key);
            else Journey.local(db(),key);
            db().execSQL("DROP TABLE incoming");
            check.run();
        });
    }
    void remove(String key){
        transaction(()->{
            db().execSQL("DELETE FROM photos WHERE album=?",new String[]{key});
            db().execSQL("DELETE FROM albums WHERE key=?",new String[]{key});
            db().execSQL("DELETE FROM edits WHERE album=?",new String[]{key});
        });
    }
    void clear(){db().execSQL("DELETE FROM tiles");}
    boolean hasRaw(String ext){
        return DatabaseUtils.longForQuery(db(),"SELECT EXISTS(SELECT 1 FROM photos WHERE version LIKE 'raw:%' AND ext=?)",new String[]{ext})!=0;
    }
    byte[] rawTile(String digest){
        try(Cursor c=db().rawQuery("SELECT image FROM tiles JOIN photos USING(id) WHERE version=? LIMIT 1",new String[]{"raw:"+digest})){
            return c.moveToFirst()?c.getBlob(0):null;
        }
    }
    byte[] cover(String key){
        try(Cursor c=db().rawQuery("SELECT t.image FROM photos p JOIN tiles t ON p.id=t.id WHERE p.album=? ORDER BY stamp DESC,p.id DESC LIMIT 1",new String[]{key})){
            return c.moveToFirst()?c.getBlob(0):null;
        }
    }
    byte[] read(long id){
        byte[] b;
        try(Cursor c=db().rawQuery("SELECT image FROM tiles WHERE id=?",new String[]{""+id})){
            if(!c.moveToFirst())return null;
            b=c.getBlob(0);
        }
        db().execSQL("UPDATE tiles SET used=? WHERE id=?",new Object[]{System.currentTimeMillis(),id});
        return b;
    }
    void write(long id,byte[] b){
        if(b==null||b.length==0||b.length>524288)return;
        transaction(()->{
            db().execSQL("INSERT OR IGNORE INTO tiles VALUES(?,?,?)",new Object[]{id,System.currentTimeMillis(),b});
            while(bytes()>LIMIT)db().execSQL(EVICT);
        });
    }
    long tileId(String key,int pos){
        String column=key.startsWith("trip-")?"slot":"ref";
        try(Cursor c=db().rawQuery("SELECT id FROM photos WHERE album=? AND "+column+"=?",new String[]{key,""+pos})){
            if(!c.moveToFirst())throw new IllegalStateException();
            return c.getLong(0);
        }
    }
    boolean cached(long id){
        return DatabaseUtils.longForQuery(db(),"SELECT EXISTS(SELECT 1 FROM tiles WHERE id=?)",new String[]{""+id})!=0;
    }
}
