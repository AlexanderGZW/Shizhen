package app.shizhen.lan;

import android.content.*;
import android.app.job.JobInfo;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;

// Only installed by the isolated instrumentation APK. These rows and
// failures travel through Android's real ContentResolver and SQLite.
public final class DirectoryCheck extends ContentProvider {
    static final Uri TREE=DocumentsContract.buildTreeDocumentUri("app.shizhen.gesturetest.photos","album");
    static final int ROWS=410;
    static volatile String mode="ready";

    @Override public boolean onCreate(){return true;}
    @Override public String getType(Uri uri){return null;}
    @Override public Uri insert(Uri uri,ContentValues values){throw new UnsupportedOperationException();}
    @Override public int update(Uri uri,ContentValues values,String where,String[] args){throw new UnsupportedOperationException();}
    @Override public int delete(Uri uri,String where,String[] args){throw new UnsupportedOperationException();}
    @Override public Cursor query(Uri uri,String[] columns,String selection,String[] args,String order){
        final String source=mode;
        if(source.equals("revoked"))throw new SecurityException("unavailable");
        if(source.equals("null"))return null;
        final Bundle flags=new Bundle();
        if(source.equals("loading"))flags.putBoolean(DocumentsContract.EXTRA_LOADING,true);
        if(source.equals("error"))flags.putString(DocumentsContract.EXTRA_ERROR,"private provider message");
        MatrixCursor c=new MatrixCursor(columns){
            @Override public boolean onMove(int from,int to){
                if(to==300&&source.equals("late"))flags.putBoolean(DocumentsContract.EXTRA_LOADING,true);
                return to!=300||!source.equals("short");
            }
            @Override public Bundle getExtras(){return flags;}
        };
        int count=source.equals("error")||source.equals("empty")?0:source.equals("loading")?1:ROWS;
        for(int i=0;i<count;i++){
            long stamp=i==0&&source.startsWith("recent")?System.currentTimeMillis():1;
            long size=i==0&&source.equals("recentEmpty")?0:32;
            c.addRow(new Object[]{"item"+i+".jpg",size,stamp,"item"+i,"image/jpeg"});
        }
        if(source.equals("capturing"))
            c.addRow(new Object[]{"new.jpg",32,System.currentTimeMillis(),"new","image/jpeg"});
        return c;
    }

    static void require(boolean passed,String reason){
        if(!passed)throw new AssertionError(reason);
    }
    static void prepare(Context c)throws Exception{
        try(Ledger ledger=new Ledger(c,"local-test")){
            ledger.scan(TREE,()->{},false,false);
            require(ledger.count("1")==ROWS,"initial directory");
            ledger.exec("UPDATE tasks SET state='ok'");
            require(c.getSharedPreferences("fixture",0).edit()
                .putLong("before",ledger.generation).putInt("pid",android.os.Process.myPid()).commit(),"seed");
            int[] reads={0};
            try{
                ledger.scan(TREE,()->{if(++reads[0]==300)throw new BackupJob.Halt();},false,false);
                throw new AssertionError("cancel ignored");
            }catch(BackupJob.Halt expected){}
        }
    }
    static void verify(Context c)throws Exception{
        JobInfo retry=BackupJob.jobInfo(c,BackupJob.ONCE,60000);
        require(retry.isPersisted()&&retry.getMinLatencyMillis()==60000&&!retry.isPeriodic(),"lost delayed retry");
        require(retry.getExtras().isEmpty(),"sensitive job metadata");
        require(BackupJob.jobInfo(c,BackupJob.PERIOD,0).isPersisted(),"periodic scan");
        require(!BackupJob.jobInfo(c,BackupJob.ONCE,0).isPersisted(),"instant check persisted");
        require(!BackupJob.jobInfo(c,BackupJob.MANUAL,0).isPersisted(),"manual check persisted");
        require(!BackupJob.hasReadGrant(c,TREE),"test process unexpectedly has a permanent grant");
        SharedPreferences fixture=c.getSharedPreferences("fixture",0);
        long before=fixture.getLong("before",0);
        require(before>0&&android.os.Process.myPid()!=fixture.getInt("pid",0),"missing process restart");
        try(Ledger ledger=new Ledger(c,"local-test")){
            ledger.generation=before;
            int retained=ledger.count("state='ok'");
            StringBuilder accepted=new StringBuilder();
            for(String failure:new String[]{"loading","error","null","late","short","revoked","recent","recentEmpty","recentRepair"}){
                mode=failure;
                boolean repair=failure.equals("recentRepair");
                if(repair)ledger.exec("UPDATE tasks SET state='missing' WHERE name='item0.jpg'");
                try{
                    ledger.scan(TREE,()->{},!repair,repair);
                    accepted.append(" ").append(failure);
                }catch(SecurityException e){
                    require(failure.equals("revoked"),"unexpected permission failure");
                }catch(Ledger.DirectoryPending e){
                    require(!failure.equals("revoked"),"permission confused with transient listing");
                    require(e.writing==failure.startsWith("recent"),"wrong directory status");
                    require(e.getMessage()==null,"private diagnostic");
                }
                if(repair){
                    require(ledger.count("state='missing'")==1,"lost repair state");
                    ledger.exec("UPDATE tasks SET state='ok' WHERE name='item0.jpg'");
                }
                require(ledger.generation==before&&ledger.count("state='ok'")==ROWS,"partial update "+failure);
            }
            require(accepted.length()==0&&retained==ROWS,"restart retained "+retained+"/"+ROWS+", incomplete scans accepted:"+accepted);
            ledger.generation=before;
            require(ledger.count("state='ok'")==ROWS,"partial directory published");
            mode="capturing";
            ledger.scan(TREE,()->{},true,false);
            require(ledger.recent==1&&ledger.count("1")==ROWS,"new capture blocked existing copies");
            ledger.exec(Ledger.AUDIT,ledger.generation);
            require(ledger.generation!=before&&ledger.count("state='audit'")==ROWS,"retry after recovery");
            mode="recent";
            ledger.scan(TREE,()->{},false,false);
            require(ledger.count("1")==ROWS-1&&ledger.recent==1,"normal scan should process stable photos");
            mode="empty";
            ledger.scan(TREE,()->{},false,false);
            require(ledger.count("1")==0&&ledger.recent==0,"legitimate empty directory");
            mode="ready";
            ledger.scan(TREE,()->{},false,false);
            require(ledger.count("state='audit'")==ROWS,"lost prior verification state");
        }
    }
}
