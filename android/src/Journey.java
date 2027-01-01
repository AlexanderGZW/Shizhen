package app.shizhen.lan;

import android.database.Cursor;
import android.database.DatabaseUtils;
import android.database.sqlite.*;
import org.json.*;
import java.io.*;
import java.time.*;
import java.util.*;
import static app.shizhen.lan.GalleryStore.*;

// All mutations run on the gallery worker. No pairing material, backup queue
// or source paths are exchanged with the travel server.
final class Journey {
    static final String[] REASONS={"未选为代表照","手动入选优先","补充不同构图","优先覆盖不同日期","连拍优选","场景代表照","时段代表照"};
    static final String EDITS="CREATE TABLE edits(album TEXT,ref TEXT,field TEXT,expected INTEGER,val INTEGER,cluster TEXT,PRIMARY KEY(album,ref,field))";
    static final String REMOTE="CREATE TEMP TABLE remote(ref TEXT PRIMARY KEY,slot INTEGER UNIQUE,scene INTEGER,reason INTEGER,f INTEGER,fv INTEGER,p INTEGER,pv INTEGER,cluster TEXT,pinBlocked INTEGER)";
    static final String GROUPS="CREATE TEMP TABLE groups92(scene INTEGER PRIMARY KEY,n INTEGER,pinned INTEGER,hero INTEGER)";
    static final String COUNT="INSERT INTO groups92 SELECT scene,count(*),max(p=1 AND pinBlocked=0),coalesce(max(CASE WHEN p=1 AND pinBlocked=0 THEN id END),max(CASE WHEN reason>0 AND pinBlocked=0 THEN id END),min(CASE WHEN pinBlocked=0 THEN id END),min(id)) FROM photos WHERE album=? GROUP BY scene";
    static final String APPLY="UPDATE photos SET members=(SELECT n FROM groups92 WHERE scene=photos.scene),cover=(id=(SELECT hero FROM groups92 WHERE scene=photos.scene)),chosen=(CASE WHEN pinBlocked=1 THEN 0 WHEN (SELECT pinned FROM groups92 WHERE scene=photos.scene)=1 THEN p ELSE reason>0 END) WHERE album=?";
    static final String QUEUE="INSERT OR REPLACE INTO edits VALUES(?,?,?,?,?,?)";
    static final String REMOVE="DELETE FROM edits WHERE album=? AND ref=? AND field=?";
    static final String PENDING="SELECT e.ref,e.field,e.expected,e.val,e.cluster,t.slot,t.scene,t.fv,t.pv,t.cluster,t.stamp,t.pinBlocked FROM edits e LEFT JOIN photos t ON t.album=e.album AND t.ref=e.ref WHERE e.album=? ORDER BY e.rowid";
    static final String COLUMNS="scene,reason,f,fv,p,pv,slot,chosen,cover,members,pinBlocked";
    static void install(SQLiteDatabase db){
        for(String name:COLUMNS.split(","))db.execSQL("ALTER TABLE photos ADD COLUMN "+name+" INTEGER NOT NULL DEFAULT 0");
        db.execSQL("ALTER TABLE photos ADD COLUMN cluster TEXT NOT NULL DEFAULT ''");
        db.execSQL("CREATE INDEX scene92 ON photos(album,scene)");
        db.execSQL("CREATE INDEX wire92 ON photos(album,slot)");
        db.execSQL(EDITS);
    }
    static String filter(int view){
        if(view<0)return " AND scene="+(-view);
        return view==1?" AND chosen=1":view==2?" AND cover=1":view==3?" AND f=1":"";
    }
    static long number(SQLiteDatabase db,String query,String album){
        return DatabaseUtils.longForQuery(db,query,new String[]{album});
    }
    static void layout(SQLiteDatabase db,String key,int scene){
        db.execSQL("DROP TABLE IF EXISTS temp.groups92");
        db.execSQL(GROUPS);
        if(scene==0){
            db.execSQL(COUNT,new Object[]{key});db.execSQL(APPLY,new Object[]{key});
        }else{
            String scope=" AND scene="+scene;
            db.execSQL(COUNT.replace(" GROUP BY",scope+" GROUP BY"),new Object[]{key});
            db.execSQL(APPLY+scope,new Object[]{key});
        }
        db.execSQL("DROP TABLE groups92");
    }
    static void ensure(GalleryStore store,String key){
        if(!key.startsWith("trip-")&&number(store.db(),"SELECT EXISTS(SELECT 1 FROM photos WHERE album=? AND scene=0)",key)!=0)
            store.transaction(()->local(store.db(),key));
    }
    // Unlinked directories and legacy snapshots have no PC visual embeddings.
    // Split by day and 90-minute gaps, then give each day a bounded set of picks.
    static void local(SQLiteDatabase db,String key){
        ArrayList<ArrayList<Long>> groups=new ArrayList<>();
        ArrayList<String> dates=new ArrayList<>();
        String last="";long prev=0;
        try(Cursor c=db.rawQuery("SELECT id,stamp FROM photos WHERE album=? ORDER BY stamp,id",new String[]{key})){
            while(c.moveToNext()){
                String stamp=c.getString(1),day=stamp.substring(0,8);
                long time=0;
                if(!stamp.startsWith("0000"))time=LocalDateTime.parse(stamp,GalleryImages.FORMAT).toEpochSecond(ZoneOffset.UTC);
                if(!day.equals(last)||time-prev>5400){
                    dates.add(day);groups.add(new ArrayList<>());
                }
                groups.get(groups.size()-1).add(c.getLong(0));
                last=day;prev=time;
            }
        }
        // Choose one moment per known date before filling a second and third
        // slot. Sample the whole day instead of always taking the first groups.
        int total=0;
        for(ArrayList<Long> group:groups)total+=group.size();
        int budget=total<=12?total:Math.max(3,(total+4)/5);
        HashSet<Integer> chosen=representatives(dates,budget);
        try(SQLiteStatement stmt=db.compileStatement("UPDATE photos SET scene=?,reason=? WHERE id=?")){
            for(int i=0;i<groups.size();i++){
                ArrayList<Long> ids=groups.get(i);
                boolean pick=chosen.contains(i);
                for(int j=0;j<ids.size();j++){
                    stmt.bindLong(1,i+1);stmt.bindLong(2,pick&&j==ids.size()/2?6:0);stmt.bindLong(3,ids.get(j));stmt.execute();
                }
            }
        }
        layout(db,key,0);
    }
    static HashSet<Integer> representatives(List<String> dates,int budget){
        HashSet<Integer> chosen=new HashSet<>();
        for(int pass=0;pass<3&&chosen.size()<budget;pass++){
            ArrayList<Integer> candidates=new ArrayList<>();
            for(int start=0;start<dates.size();){
                String day=dates.get(start);
                int end=start+1;
                while(end<dates.size()&&day.equals(dates.get(end)))end++;
                if(!day.equals("00000000")&&end-start>pass){
                    candidates.add(pass==0?start:pass==1?end-1:start+(end-start)/2);
                }
                start=end;
            }
            int take=Math.min(budget-chosen.size(),candidates.size());
            for(int i=0;i<take;i++){
                int index=take==1?candidates.size()/2:(int)Math.round(i*(candidates.size()-1.0)/(take-1));
                chosen.add(candidates.get(index));
            }
        }
        return chosen;
    }
    private static Integer pinRestriction(JSONObject row)throws Exception{
        if(!row.has("canPin"))return null;
        Object value=row.get("canPin");
        if(!(value instanceof Boolean))throw new IOException();
        return (Boolean)value?0:1;
    }
    static boolean changes(GalleryStore store,String key,JSONArray items)throws Exception{
        SQLiteDatabase db=store.db();boolean changed=false;
        HashSet<Integer> touched=new HashSet<>();
        db.beginTransaction();
        try{
            for(int i=0;i<items.length();i++){
                JSONObject item=items.getJSONObject(i);
                int slot=item.getInt("slot"),f=item.getInt("f"),p=item.getInt("p");
                long fv=item.getLong("fv"),pv=item.getLong("pv");
                if(f<0||f>1||p<0||p>1||slot<0||fv<0||pv<0)throw new IOException();
                Integer blocked=pinRestriction(item);
                try(Cursor c=db.rawQuery("SELECT id,scene,fv,pv,pinBlocked FROM photos WHERE album=? AND slot=?",new String[]{key,""+slot})){
                    if(!c.moveToFirst())throw new IOException();
                    long id=c.getLong(0);
                    // Only a new full snapshot may lift a restriction.
                    if(blocked!=null&&blocked==1&&c.getInt(4)==0){
                        db.execSQL("UPDATE photos SET pinBlocked=1 WHERE id=?",new Object[]{id});
                        touched.add(c.getInt(1));changed=true;
                    }
                    if(fv>c.getLong(2)){
                        db.execSQL("UPDATE photos SET f=?,fv=? WHERE id=?",new Object[]{f,fv,id});
                        changed=true;
                    }
                    if(pv>c.getLong(3)){
                        db.execSQL("UPDATE photos SET p=?,pv=? WHERE id=?",new Object[]{p,pv,id});
                        touched.add(c.getInt(1));changed=true;
                    }
                }
            }
            for(int scene:touched){
                db.execSQL("UPDATE photos SET pv=(SELECT max(pv) FROM photos WHERE album=? AND scene=?) WHERE album=? AND scene=?",new Object[]{key,scene,key,scene});
                layout(db,key,scene);
            }
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
        return changed;
    }
    static void begin(SQLiteDatabase db){
        db.execSQL("DROP TABLE IF EXISTS temp.remote");db.execSQL(REMOTE);
    }
    static String stage(SQLiteDatabase db,JSONObject row,int slot)throws Exception{
        String ref=row.getString("key"),cluster=row.getString("cluster");
        int group=row.getInt("group"),reason=row.getInt("reason"),f=row.getInt("f"),p=row.getInt("p");
        long fv=row.getLong("fv"),pv=row.getLong("pv");
        if(!ref.matches("[\\w-]{43}")||!cluster.matches("[\\w-]{43}")||group<1||group>1000000||
           reason<0||reason>5||f<0||f>1||p<0||p>1||fv<0||pv<0)throw new IOException();
        // Older SZ10 peers omit this field. Missing metadata must not undo a
        // restriction already learned for this copy from an updated peer.
        Integer blocked=pinRestriction(row);
        db.execSQL("INSERT INTO remote VALUES(?,?,?,?,?,?,?,?,?,?)",new Object[]{ref,slot,group,reason,f,fv,p,pv,cluster,blocked});
        return ref;
    }
    // Copy restrictions before a cache version change can evict the old row.
    // Only an explicit flag from an updated computer can lift a restriction.
    static void preserveRestrictions(SQLiteDatabase db,String key){
        db.execSQL("UPDATE remote SET pinBlocked=1 WHERE pinBlocked IS NULL AND EXISTS("+
            "SELECT 1 FROM photos t WHERE t.album=? AND t.ref=remote.ref AND t.pinBlocked=1)",new Object[]{key});
    }
    static void merge(SQLiteDatabase db,String key){
        StringBuilder q=new StringBuilder();
        for(String field:"scene,reason,f,fv,p,pv,slot,cluster".split(",")){
            if(q.length()>0)q.append(',');
            q.append(field).append("=(SELECT ").append(field).append(" FROM remote WHERE remote.ref=photos.ref)");
        }
        q.append(",pinBlocked=coalesce((SELECT pinBlocked FROM remote WHERE remote.ref=photos.ref),pinBlocked)");
        db.execSQL("UPDATE photos SET "+q+" WHERE album=?",new Object[]{key});
        // Keep conflicts queued. Applying an edit to the wrong group, even
        // temporarily, would hide the PC's actual choice while offline.
        for(Edit edit:pending(db,key)){
            if(edit.slot<0||edit.regrouped()||edit.blocked)continue;
            if(edit.field.equals("P")&&edit.current!=edit.expected)continue;
            apply(db,key,edit.ref,edit.field,edit.val,edit.scene);
        }
        layout(db,key,0);
        db.execSQL("DROP TABLE remote");
    }
    static final class Edit {
        String ref,field,cluster,currentCluster,stamp;
        int val,slot,scene,other=-1;
        long expected,current;
        boolean blocked;
        Edit(Cursor c){
            ref=c.getString(0);field=c.getString(1);expected=c.getLong(2);val=c.getInt(3);cluster=c.getString(4);
            slot=c.isNull(5)?-1:c.getInt(5);scene=c.getInt(6);current=c.getLong(field.equals("F")?7:8);
            currentCluster=c.getString(9);stamp=c.getString(10);
            blocked=field.equals("P")&&c.getInt(11)!=0;
        }
        boolean regrouped(){return field.equals("P")&&!cluster.equals(currentCluster);}
    }
    static ArrayList<Edit> pending(SQLiteDatabase db,String key){
        ArrayList<Edit> edits=new ArrayList<>();
        try(Cursor c=db.rawQuery(PENDING,new String[]{key})){while(c.moveToNext())edits.add(new Edit(c));}
        return edits;
    }
    static void apply(SQLiteDatabase db,String key,String ref,String field,int val,int scene){
        if(field.equals("F"))db.execSQL("UPDATE photos SET f=? WHERE album=? AND ref=?",new Object[]{val,key,ref});
        else db.execSQL("UPDATE photos SET p=CASE WHEN ref=? THEN ? ELSE 0 END WHERE album=? AND scene=?",new Object[]{ref,val,key,scene});
    }
    static boolean edit(GalleryStore store,Album album,Photo photo,boolean pin){
        SQLiteDatabase db=store.db();
        String key=album.key,field=pin?"P":"F";
        int val=(pin?photo.pinned:photo.favorite)?0:1;
        // A tap can outlive a queued refresh. Check the exact local row and
        // scene on the gallery worker before replacing any earlier intent.
        if((pin&&!photo.canPin)||DatabaseUtils.longForQuery(db,
            "SELECT EXISTS(SELECT 1 FROM photos WHERE album=? AND ref=? AND id=? AND scene=?"+
            (pin?" AND pinBlocked=0":"")+")",new String[]{key,photo.ref,""+photo.id,""+photo.scene})==0)return false;
        store.transaction(()->{
            if(album.linked()){
                String[] args={key,photo.ref};
                long rev=DatabaseUtils.longForQuery(db,"SELECT "+(pin?"pv":"fv")+" FROM photos WHERE album=? AND ref=?",args);
                String cluster=DatabaseUtils.stringForQuery(db,"SELECT cluster FROM photos WHERE album=? AND ref=?",args);
                if(pin)db.execSQL("DELETE FROM edits WHERE album=? AND field='P' AND cluster=?",new Object[]{key,cluster});
                db.execSQL(QUEUE,new Object[]{key,photo.ref,field,rev,val,cluster});
            }
            apply(db,key,photo.ref,field,val,photo.scene);
            if(pin)layout(db,key,photo.scene);
        });
        return true;
    }
    static void accept(GalleryStore store,String key,Edit edit,long rev){
        store.transaction(()->{
            SQLiteDatabase db=store.db();
            if(edit.field.equals("P"))db.execSQL("UPDATE photos SET pv=? WHERE album=? AND scene=?",new Object[]{rev,key,edit.scene});
            else db.execSQL("UPDATE photos SET fv=? WHERE album=? AND ref=?",new Object[]{rev,key,edit.ref});
            db.execSQL(REMOVE,new Object[]{key,edit.ref,edit.field});
        });
    }
    interface Exchange {String call(String message)throws IOException;}
    static Edit send(GalleryStore store,Exchange link,String key,Runnable check)throws Exception{
        Edit conflict=null;
        for(Edit edit:pending(store.db(),key)){
            check.run();
            // A disputed representative must not block unrelated favorites.
            if(conflict!=null&&edit.field.equals("P"))continue;
            if(edit.slot<0||edit.regrouped()||edit.blocked){
                if(conflict==null)conflict=edit;
                continue;
            }
            JSONObject answer=new JSONObject(link.call("EDIT "+edit.slot+" "+edit.field+" "+edit.expected+" "+edit.val));
            long rev=answer.getLong("rev");
            if(rev<0)throw new IOException();
            if(!answer.getBoolean("ok")){
                edit.current=rev;edit.other=answer.getInt("selected");
                if(edit.field.equals("P")&&answer.optBoolean("blocked")){
                    edit.blocked=true;
                    store.transaction(()->{
                        SQLiteDatabase db=store.db();
                        db.execSQL("UPDATE photos SET pinBlocked=1 WHERE album=? AND ref=?",new Object[]{key,edit.ref});
                        db.execSQL("UPDATE photos SET p=(slot=? AND pinBlocked=0),pv=? WHERE album=? AND scene=?",
                            new Object[]{edit.other,rev,key,edit.scene});
                        layout(db,key,edit.scene);
                    });
                }
                if(conflict==null)conflict=edit;
            }else accept(store,key,edit,rev);
        }
        return conflict;
    }
}
