package app.shizhen.lan;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import java.io.*;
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
            db.execSQL("CREATE TABLE IF NOT EXISTS sent(uri TEXT PRIMARY KEY,bytes INTEGER,stamp INTEGER,digest TEXT)");
            // The owner is the public certificate fingerprint, never a device credential.
            try(Cursor cur=db.rawQuery("SELECT id FROM profile08 LIMIT 1",null)){
                if(!cur.moveToFirst()){
                    db.execSQL("INSERT OR IGNORE INTO tasks(uri,bytes,stamp,actual,digest,state,seen) SELECT uri,bytes,stamp,bytes,digest,'audit',0 FROM sent");
                }else if(!owner.equals(cur.getString(0))){
                    db.execSQL("DELETE FROM tasks");db.execSQL("DELETE FROM sent");
                }
            }
            db.execSQL("DELETE FROM profile08");db.execSQL("INSERT INTO profile08 VALUES(?)",new Object[]{owner});
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
    }
    void exec(String sql,Object...args){db.execSQL(sql,args);}
    void scan(Uri tree,Runnable guard,boolean auditing)throws Exception{
        generation=System.currentTimeMillis();
        Uri children=DocumentsContract.buildChildDocumentsUriUsingTree(tree,DocumentsContract.getTreeDocumentId(tree));
        String[] projection={Document.COLUMN_DISPLAY_NAME,Document.COLUMN_SIZE,Document.COLUMN_LAST_MODIFIED,Document.COLUMN_DOCUMENT_ID,Document.COLUMN_MIME_TYPE};
        try(Cursor cur=app.getContentResolver().query(children,projection,null,null,null)){
            if(cur==null)throw new FileNotFoundException();
            int i=0;
            db.beginTransaction();
            try{
                while(cur.moveToNext()){
                    guard.run();
                    if(++i%256==0){db.setTransactionSuccessful();db.endTransaction();db.beginTransaction();}
                    if(Document.MIME_TYPE_DIR.equals(cur.getString(4)))continue;
                    String name=cur.getString(0);
                    long stamp=cur.isNull(2)?0:cur.getLong(2),size=cur.isNull(1)?-1:cur.getLong(1);
                    if(name==null||name.startsWith(".")||name.lastIndexOf('.')<=0||!SendPhotos.ext.contains(name.substring(name.lastIndexOf('.')+1).toLowerCase(Locale.ROOT))||size>SendPhotos.MAX||size==0){ignored++;continue;}
                    if(stamp>0&&Math.abs(generation-stamp)<8000){recent++;continue;}
                    String uri=DocumentsContract.buildDocumentUriUsingTree(tree,cur.getString(3)).toString();
                    exec(ADD,uri,name,size,stamp,generation);
                    exec(REFRESH,generation,name,uri);
                    exec(CHANGED,size,stamp,auditing?1:0,uri,size,stamp);
                }
                // A daily content probe covers unreliable providers. An explicit audit
                // also rehashes files with apparently unchanged metadata.
                exec("UPDATE tasks SET state='probe' WHERE seen=? AND state='ok' AND (stamp<=0 OR bytes<0) AND updated<?",generation,generation-86400000L);
                db.setTransactionSuccessful();
            }finally{db.endTransaction();}
        }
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
