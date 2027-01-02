package app.shizhen.lan;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import java.io.*;
import java.util.HashSet;
import java.util.Locale;

// One database per app. A new pairing resets the previous device's ledger.
// File sources may supply neither a timestamp nor a byte count.
final class Ledger implements AutoCloseable {
    static final String CREATE="CREATE TABLE IF NOT EXISTS tasks(uri TEXT PRIMARY KEY,name TEXT,bytes INTEGER,stamp INTEGER,seen INTEGER,state TEXT DEFAULT 'pending',digest TEXT,actual INTEGER,updated INTEGER DEFAULT 0,attempts INTEGER DEFAULT 0,retry INTEGER DEFAULT 0,reason TEXT DEFAULT '',offset INTEGER DEFAULT 0)";
    static final String ADD="INSERT OR IGNORE INTO tasks(uri,name,bytes,stamp,seen) VALUES(?,?,?,?,?)";
    static final String REFRESH="UPDATE tasks SET seen=?,name=? WHERE uri=?";
    // A changed timestamp during CHECK must not turn verification into an upload.
    static final String CHANGED="UPDATE tasks SET bytes=?,stamp=?,state=CASE WHEN state IN ('audit','probe','missing') THEN state WHEN ?=1 AND state='ok' THEN 'audit' ELSE 'pending' END,attempts=0,retry=0,digest=NULL,offset=0,reason='' WHERE uri=? AND (bytes<>? OR stamp<>?)";
    static final String NEXT="SELECT uri,name,bytes,stamp,state,digest,actual FROM tasks WHERE seen=? AND state IN ('pending','retry','sending','audit','probe') AND retry<=? ORDER BY updated,rowid LIMIT 64";
    static final String NEXT_CHECK="SELECT uri,name,bytes,stamp,state,digest,actual FROM tasks WHERE seen=? AND state IN ('audit','probe') AND retry<=? ORDER BY updated,rowid LIMIT 64";
    static final String OK="UPDATE tasks SET state='ok',digest=?,actual=?,updated=?,reason='',attempts=0,retry=0,offset=0 WHERE uri=?";
    static final String REPAIR="UPDATE tasks SET state='pending',retry=0,attempts=0,reason='' WHERE seen=? AND state IN ('missing','error','retry')";
    static final String AUDIT="UPDATE tasks SET state='audit',retry=0,attempts=0,reason='' WHERE seen=? AND state IN ('ok','missing','probe','audit')";
    static final String FAIL="UPDATE tasks SET attempts=attempts+1,state=?,reason=?,updated=?,retry=?+MIN(21600000,60000*(1 << MIN(attempts,9))) WHERE uri=?";
    static final String NEXT_RETRY="SELECT MIN(retry) FROM tasks WHERE seen=? AND state='retry' AND retry>0";
    // Only confirmed, stable sources with a real content baseline. Unknown
    // metadata already has its own daily, read-only CHECK path.
    static final String SAMPLE="SELECT uri,bytes,digest FROM tasks WHERE seen=? AND state='ok' AND updated>0 AND updated<=? AND stamp>0 AND bytes BETWEEN 16 AND ? AND bytes=actual AND length(digest)=64 AND digest NOT GLOB '*[^a-fA-F0-9]*' ORDER BY updated,rowid LIMIT 16";
    static final String SAMPLED="UPDATE tasks SET updated=?,state=?,reason=? WHERE uri=? AND seen=? AND state='ok' AND digest=?";
    final SQLiteDatabase db;
    final Context app;
    long generation;
    int ignored,recent;

    Ledger(Context c,String owner){
        app=c;
        db=c.openOrCreateDatabase(BackupJob.LOG,Context.MODE_PRIVATE,null);
        db.beginTransaction();
        try{
            db.execSQL(CREATE);
            db.execSQL("CREATE INDEX IF NOT EXISTS jobs08 ON tasks(seen,updated)");
            db.execSQL("CREATE TABLE IF NOT EXISTS profile08(id TEXT PRIMARY KEY)");
            db.execSQL("CREATE TABLE IF NOT EXISTS localCycle17(id INTEGER PRIMARY KEY,started INTEGER NOT NULL)");
            db.execSQL("CREATE TABLE IF NOT EXISTS sent(uri TEXT PRIMARY KEY,bytes INTEGER,stamp INTEGER,digest TEXT)");
            // The owner is the public certificate fingerprint, never a device credential.
            try(Cursor cur=db.rawQuery("SELECT id FROM profile08 LIMIT 1",null)){
                if(!cur.moveToFirst()){
                    db.execSQL("INSERT OR IGNORE INTO tasks(uri,bytes,stamp,actual,digest,state,seen) SELECT uri,bytes,stamp,bytes,digest,'audit',0 FROM sent");
                }else if(!owner.equals(cur.getString(0))){
                    db.execSQL("DELETE FROM tasks");db.execSQL("DELETE FROM sent");
                    db.execSQL("DELETE FROM localCycle17");
                }
            }
            db.execSQL("DELETE FROM profile08");db.execSQL("INSERT INTO profile08 VALUES(?)",new Object[]{owner});
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
    }
    void exec(String sql,Object...args){db.execSQL(sql,args);}
    static final class DirectoryPending extends IOException {
        final boolean writing;
        DirectoryPending(boolean writing){this.writing=writing;}
    }
    private static void checkListing(Cursor cur)throws DirectoryPending{
        if(cur==null)throw new DirectoryPending(false);
        Bundle extras=cur.getExtras();
        // The provider's error text may contain a private path. Never log it.
        if(extras!=null&&(extras.getBoolean(DocumentsContract.EXTRA_LOADING,false)
                ||extras.get(DocumentsContract.EXTRA_ERROR)!=null))
            throw new DirectoryPending(false);
    }
    private static String requestedStates(boolean auditing){
        // Match AUDIT and REPAIR. A newly captured photo has no previous
        // copy to verify and must not block a check of already saved photos.
        return auditing?"('ok','missing','probe','audit')":"('missing','error','retry')";
    }
    private boolean inRequestedScope(String uri,boolean auditing){
        try(Cursor c=db.rawQuery("SELECT 1 FROM tasks WHERE uri=? AND state IN "+requestedStates(auditing),new String[]{uri})){
            return c.moveToFirst();
        }
    }
    void scan(Uri tree,Runnable guard,boolean auditing,boolean repair)throws Exception{
        long now=System.currentTimeMillis(),batch=now,previous=0;
        int skipped=0,writing=0;
        HashSet<String> incomplete=new HashSet<>(),withoutId=new HashSet<>();
        boolean unidentified=false;
        Uri children=DocumentsContract.buildChildDocumentsUriUsingTree(tree,DocumentsContract.getTreeDocumentId(tree));
        String[] projection={Document.COLUMN_DISPLAY_NAME,Document.COLUMN_SIZE,Document.COLUMN_LAST_MODIFIED,Document.COLUMN_DOCUMENT_ID,Document.COLUMN_MIME_TYPE};
        // A continuation can refer to the previous snapshot across process
        // restarts. Publish the new membership and state changes together.
        // This DB is private to the single backup worker.
        db.beginTransaction();
        try{
            try(Cursor prior=db.rawQuery("SELECT MAX(seen) FROM tasks",null)){
                if(prior.moveToFirst()&&!prior.isNull(0))previous=prior.getLong(0);
                batch=Math.max(now,previous+1);
            }
            try(Cursor cur=app.getContentResolver().query(children,projection,null,null,null)){
                checkListing(cur);
                int rows=cur.getCount(),read=0;
                while(cur.moveToNext()){
                    guard.run();
                    read++;
                    if(Document.MIME_TYPE_DIR.equals(cur.getString(4)))continue;
                    String name=cur.getString(0);
                    long stamp=cur.isNull(2)?0:cur.getLong(2),size=cur.isNull(1)?-1:cur.getLong(1);
                    boolean unnamed=name==null||name.trim().isEmpty();
                    if(!unnamed&&(name.startsWith(".")||name.lastIndexOf('.')<=0||
                            !SendPhotos.ext.contains(name.substring(name.lastIndexOf('.')+1).toLowerCase(Locale.ROOT))||size>SendPhotos.MAX)){
                        skipped++;continue;
                    }
                    String id=cur.getString(3);
                    if(id==null||id.isEmpty()){
                        if(auditing||repair){
                            if(unnamed)unidentified=true;
                            else withoutId.add(name);
                        }else if(!unnamed&&size!=0)throw new DirectoryPending(false);
                        skipped++;continue;
                    }
                    String uri=DocumentsContract.buildDocumentUriUsingTree(tree,id).toString();
                    if(unnamed){
                        if(auditing||repair)incomplete.add(uri);
                        skipped++;continue;
                    }
                    if(stamp>0&&Math.abs(now-stamp)<8000){
                        if((auditing||repair)&&inRequestedScope(uri,auditing))throw new DirectoryPending(true);
                        writing++;
                        continue;
                    }
                    if(size==0){
                        if(auditing||repair)incomplete.add(uri);
                        skipped++;continue;
                    }
                    exec(ADD,uri,name,size,stamp,batch);
                    exec(REFRESH,batch,name,uri);
                    exec(CHANGED,size,stamp,auditing?1:0,uri,size,stamp);
                }
                checkListing(cur);
                if(read!=rows||read!=cur.getCount())throw new DirectoryPending(false);
            }
            guard.run();
            // Resolve gaps once, after all valid rows have been seen. A name
            // can veto a partial listing but can never authorize a transfer.
            if(unidentified||!incomplete.isEmpty()||!withoutId.isEmpty()){
                try(Cursor gaps=db.rawQuery("SELECT uri,name,seen FROM tasks WHERE seen<>? AND state IN "+
                        requestedStates(auditing),new String[]{""+batch})){
                    while(gaps.moveToNext()){
                        guard.run();
                        if(incomplete.contains(gaps.getString(0))||withoutId.contains(gaps.getString(1))||
                                (unidentified&&gaps.getLong(2)==previous))throw new DirectoryPending(false);
                    }
                }
            }
            // A daily content probe covers providers with unreliable metadata.
            exec("UPDATE tasks SET state='probe' WHERE seen=? AND state='ok' AND (stamp<=0 OR bytes<0) AND updated<?",batch,now-86400000L);
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
        generation=batch;
        recent=writing;
        ignored=skipped;
    }
    int count(String filter){
        try(Cursor cur=db.rawQuery("SELECT COUNT(*) FROM tasks WHERE seen=? AND "+filter,new String[]{""+generation})){
            cur.moveToFirst();return cur.getInt(0);
        }
    }
    Cursor next(boolean checking){return db.rawQuery(checking?NEXT_CHECK:NEXT,new String[]{""+generation,""+System.currentTimeMillis()});}
    long retryAt(boolean checking){
        // A read-only audit must never launch an upload as its follow-up.
        if(checking)return 0;
        try(Cursor cur=db.rawQuery(NEXT_RETRY,new String[]{""+generation})){
            return cur.moveToFirst()&&!cur.isNull(0)?cur.getLong(0):0;
        }
    }
    void complete(SendPhotos.Item it){exec(OK,it.hash,it.size,System.currentTimeMillis(),it.uri.toString());}
    static final class Sample {
        int same,changed,unreadable;
        String summary(){
            return "一致 "+same+" 张 · 变化 "+changed+" 张 · 未读 "+unreadable+" 张";
        }
    }
    // Called only when there is no work due. No peer, no OPEN, no writes to
    // the image, and no change to the record of the last full PC audit.
    Sample sample(long now,Runnable guard)throws Exception{
        try(Cursor c=db.rawQuery("SELECT started FROM localCycle17 WHERE id=1",null)){
            if(c.moveToFirst()&&now>=c.getLong(0)&&now-c.getLong(0)<3600000L)return null;
        }
        long remaining=SendPhotos.MAX;
        String[] args={""+generation,""+(now-86400000L),""+remaining};
        try(Cursor rows=db.rawQuery(SAMPLE,args)){
            if(!rows.moveToFirst())return null;
            guard.run();
            // Reserve the batch before opening any file, including on restart.
            exec("INSERT OR REPLACE INTO localCycle17 VALUES(1,?)",now);
            SendPhotos reader=new SendPhotos(app.getContentResolver(),null,guard);
            Sample result=new Sample();
            byte[] buffer=new byte[SendPhotos.CHUNK];
            do{
                long size=rows.getLong(1);
                if(size>remaining)break;
                guard.run();
                remaining-=size;
                String uri=rows.getString(0),expected=rows.getString(2);
                SendPhotos.Item it=new SendPhotos.Item();
                it.uri=Uri.parse(uri);it.size=size;
                String state="ok",reason="";
                try{
                    reader.fingerprint(it,buffer);
                    if(expected.equalsIgnoreCase(it.hash))result.same++;
                    else{
                        result.changed++;
                        state="missing";
                        reason="手机原片内容已变，请核对电脑副本或确认补传";
                    }
                }catch(SendPhotos.Rejected e){
                    // A transient short read is not evidence of replacement.
                    // Rotate past the item while retaining the previous receipt.
                    result.unreadable++;
                    reason="手机抽查未读到完整原片，保留上次确认";
                }
                guard.run();
                exec(SAMPLED,now,state,reason,uri,generation,expected);
            }while(rows.moveToNext());
            return result;
        }
    }
    void error(SendPhotos.Item it,String state,String why,boolean temporary){
        long t=System.currentTimeMillis();
        exec(FAIL,BackupPolicy.afterFailure(state,temporary),why,t,t,it.uri.toString());
    }
    String failures(){
        StringBuilder result=new StringBuilder();
        try(Cursor cur=db.rawQuery("SELECT name,reason FROM tasks WHERE seen=? AND (state IN ('error','retry','missing') OR (state IN ('audit','probe') AND attempts>0)) ORDER BY updated DESC LIMIT 5",new String[]{""+generation})){
            while(cur.moveToNext())result.append("\n").append(cur.getString(0)).append(" · ").append(cur.getString(1));
        }
        return result.toString();
    }
    public void close(){db.close();}
}
