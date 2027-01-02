package app.shizhen.lan;

import android.content.*;
import android.app.job.JobInfo;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import java.util.concurrent.CancellationException;
import java.io.*;

// Only installed by the isolated instrumentation APK. These rows and
// failures travel through Android's real ContentResolver and SQLite.
public final class DirectoryCheck extends ContentProvider {
    static final Uri TREE=DocumentsContract.buildTreeDocumentUri("app.shizhen.gesturetest.photos","album");
    static final int ROWS=410;
    static volatile String mode="ready";
    static volatile int opens;
    @Override public ParcelFileDescriptor openFile(Uri uri,String access)throws FileNotFoundException{
        if(!mode.equals("sample")||!"r".equals(access))throw new FileNotFoundException();
        opens++;
        String id=DocumentsContract.getDocumentId(uri);
        if(id.equals("item2"))throw new FileNotFoundException();
        File source=new File(getContext().getCacheDir(),id.equals("item0")?"swap.jpg":"control.jpg");
        return ParcelFileDescriptor.open(source,ParcelFileDescriptor.MODE_READ_ONLY);
    }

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
                return to!=300||!(source.equals("short")||source.equals("childShort"));
            }
            @Override public Bundle getExtras(){return flags;}
        };
        if(source.equals("childShort")&&DocumentsContract.getDocumentId(uri).equals("album")){
            c.newRow().add(Document.COLUMN_DISPLAY_NAME,"nested")
                .add(Document.COLUMN_DOCUMENT_ID,"nested").add(Document.COLUMN_MIME_TYPE,Document.MIME_TYPE_DIR);
            return c;
        }
        int count=source.equals("sample")?20:source.equals("error")||source.equals("empty")?0:source.equals("loading")?1:
            source.equals("shrunk")?300:ROWS;
        for(int i=0;i<count;i++){
            if(source.startsWith("gap-")&&i==ROWS-1){
                String name="item"+i+".jpg",id="item"+i;
                if(source.equals("gap-name")||source.equals("gap-both"))name=null;
                if(source.equals("gap-blank"))name="  ";
                if(source.equals("gap-id")||source.equals("gap-both"))id=null;
                if(source.equals("gap-empty-id"))id="";
                c.newRow().add(Document.COLUMN_DISPLAY_NAME,name).add(Document.COLUMN_DOCUMENT_ID,id)
                    .add(Document.COLUMN_SIZE,source.equals("gap-zero")?0:32)
                    .add(Document.COLUMN_LAST_MODIFIED,1).add(Document.COLUMN_MIME_TYPE,"image/jpeg");
                continue;
            }
            long stamp=i==0&&source.startsWith("recent")?System.currentTimeMillis():1;
            if(i==0&&source.startsWith("gap-"))stamp=2;
            if(i==ROWS-1&&source.equals("changed"))stamp=2;
            if(i==ROWS-1&&source.equals("unknown"))stamp=0;
            long size=i==0&&source.equals("recentEmpty")?0:32;
            add(c,"item"+i,size,stamp);
        }
        if(source.equals("missingName"))c.newRow().add(Document.COLUMN_DOCUMENT_ID,"missing");
        if(source.equals("unrelated")){
            add(c,"new",0,1);
            c.newRow().add(Document.COLUMN_DOCUMENT_ID,"unrelated");
            c.newRow().add(Document.COLUMN_DISPLAY_NAME,"new.jpg");
            c.newRow().add(Document.COLUMN_MIME_TYPE,"image/jpeg");
        }
        if(source.equals("capturing"))
            add(c,"new",32,System.currentTimeMillis());
        return c;
    }
    static void add(MatrixCursor c,String id,long size,long stamp){
        c.newRow().add(Document.COLUMN_DISPLAY_NAME,id+".jpg")
            .add(Document.COLUMN_SIZE,size).add(Document.COLUMN_LAST_MODIFIED,stamp)
            .add(Document.COLUMN_DOCUMENT_ID,id).add(Document.COLUMN_MIME_TYPE,"image/jpeg");
    }
    static final String KEY=TREE.toString();
    static String ref(int i){return DocumentsContract.buildDocumentUriUsingTree(TREE,"item"+i).toString();}
    static long seed(GalleryStore store){
        store.begin();
        for(int i=0;i<ROWS;i++)store.stage(ref(i),"1:32:item"+i+".jpg","20260224120000",1,"JPG");
        store.publish(KEY,"Offline");
        long last=store.page(KEY,0,0,false).get(0).id;
        store.db().execSQL("UPDATE photos SET f=1,p=1 WHERE id=?",new Object[]{last});
        Journey.layout(store.db(),KEY,0);
        store.write(last,new byte[]{1,2,3});
        return last;
    }
    static GalleryStore.Refresh scan(GalleryStore store,Context c,String source)throws Exception{
        mode=source;
        try{return GalleryImages.scan(store,c.getContentResolver(),TREE,()->{},i->{});}
        finally{mode="ready";}
    }
    static long count(GalleryStore store,String key){
        return android.database.DatabaseUtils.longForQuery(store.db(),
            "SELECT count(*) FROM photos WHERE album=?",new String[]{key});
    }
    static void retained(GalleryStore store,long last,String label){
        java.util.List<GalleryStore.Photo> favorites=store.page(KEY,0,3,false);
        require(count(store,KEY)==ROWS&&store.cached(last)&&favorites.size()==1&&
            favorites.get(0).id==last&&favorites.get(0).pinned&&favorites.get(0).pick,
            label+" lost original album, thumbnail or choices");
    }
    static void gallery(Context c)throws Exception{
        try(GalleryStore store=new GalleryStore(c)){
            long last=seed(store);
            for(String source:new String[]{"short","late","loading","error","null","revoked","missingName","childShort"}){
                try{
                    scan(store,c,source);
                    throw new AssertionError("accepted incomplete directory "+source);
                }catch(java.io.IOException|SecurityException expected){}
                retained(store,last,source);
            }
            for(String source:new String[]{"unknown","changed","empty","shrunk"}){
                GalleryStore.Refresh r=scan(store,c,source);
                int missing=source.equals("empty")?ROWS:source.equals("shrunk")?110:0;
                require(r.needsConfirmation()&&r.missing==missing&&r.found==ROWS-missing&&
                    r.changed==(missing==0?1:0)&&r.favorites==1&&r.pins==1&&r.tiles==1,"impact: "+source);
                store.discardIncoming();
                retained(store,last,source);
            }
            GalleryStore.Refresh old=scan(store,c,"empty"),current=scan(store,c,"ready");
            try{store.apply(old,()->{});throw new AssertionError("stale refresh applied");}
            catch(CancellationException expected){}
            require(!current.needsConfirmation(),"unchanged folder requires confirmation");
            store.apply(current,()->{});
            retained(store,last,"unchanged");
            GalleryStore.Refresh larger=scan(store,c,"capturing");
            require(!larger.needsConfirmation()&&larger.found==ROWS+1,"new photos blocked");
            GalleryStore.Refresh smaller=scan(store,c,"shrunk");
            int[] calls={0};
            try{
                store.apply(smaller,()->{if(++calls[0]==2)throw new CancellationException();});
                throw new AssertionError("cancelled refresh committed");
            }catch(CancellationException expected){}
            require(calls[0]==2&&store.bytes()==3,"transaction rollback");
            retained(store,last,"rollback");
        }
    }

    static void require(boolean passed,String reason){
        if(!passed)throw new AssertionError(reason);
    }
    static File sample(Context c,String name,int value)throws Exception{
        File f=new File(c.getCacheDir(),name);
        byte[] bytes=new byte[32];bytes[18]=(byte)value;
        try(FileOutputStream stream=new FileOutputStream(f)){stream.write(bytes);}
        require(f.setLastModified(1735689600000L),"fixture timestamp");
        return f;
    }
    static void checkBackupSource(Context c)throws Exception{
        mode="sample";
        SharedPreferences options=c.getSharedPreferences("sample-options",0);
        require(!BackupJob.sampleEnabled(options),"unexpected opt-in");
        options.edit().putBoolean("sample",true).apply();
        require(BackupJob.sampleEnabled(options),"local sample not enabled");
        for(String blocked:new String[]{"requested","checking","audit","repair","paused"}){
            options.edit().putBoolean(blocked,true).apply();
            require(!BackupJob.sampleEnabled(options),"ignored "+blocked);
            options.edit().remove(blocked).apply();
        }
        long now=System.currentTimeMillis();
        try(Ledger l=new Ledger(c,"sample17")){
            sample(c,"control.jpg",1);
            File first=sample(c,"swap.jpg",1);
            long size=first.length(),time=first.lastModified();
            l.scan(TREE,()->{},false,false);
            SendPhotos reader=new SendPhotos(c.getContentResolver(),null,()->{});
            SendPhotos.Item it=new SendPhotos.Item();
            it.size=size;it.uri=Uri.parse(ref(0));
            reader.fingerprint(it,new byte[64]);
            String original=it.hash;
            l.exec("UPDATE tasks SET state='ok',digest=?,actual=bytes,updated=?",original,now-2*86400000L);
            File second=sample(c,"swap.jpg",2);
            reader.fingerprint(it,new byte[64]);
            require(size==second.length()&&time==second.lastModified()&&!it.hash.equals(original),"fixture replacement");
            opens=0;
            l.scan(TREE,()->{},false,false);
            require(opens==0&&l.count("state='ok'")==20,"incremental scan unnecessarily reopened files");
            Ledger.Sample batch=l.sample(now,()->{});
            require(l.count("state='missing'")==1,"unchanged URI, time and length hid different mobile content");
            require(batch.same==14&&batch.changed==1&&batch.unreadable==1&&opens==16,"unbounded or incomplete sample");
            require(l.count("state='missing' AND name='item0.jpg' AND digest='"+original+"'")==1,"lost original receipt");
            require(l.count("state='ok' AND name='item2.jpg' AND reason<>''")==1,"transient failure lost receipt");
            try(Cursor next=l.next(false)){require(!next.moveToNext(),"unrequested upload");}
        }
        try(Ledger l=new Ledger(c,"sample17")){
            l.scan(TREE,()->{},false,false);
            require(l.sample(now+3599999L,()->{})==null&&opens==16,"restart bypassed hourly limit");
            Ledger.Sample remaining=l.sample(now+3600000L,()->{});
            require(remaining.same==4&&opens==20,"oldest-first rotation");
            require(l.sample(now+7200000L,()->{})==null&&opens==20,"same day rescan");
            l.exec("UPDATE tasks SET updated=?,bytes=?,actual=? WHERE name='item1.jpg'",now-86400000L,SendPhotos.MAX,SendPhotos.MAX);
            l.exec("UPDATE tasks SET updated=? WHERE name='item3.jpg'",now-86400000L);
            Ledger.Sample bounded=l.sample(now+7200000L,()->{});
            require(bounded.unreadable==1&&opens==21&&l.count("state='missing'")==1,"byte limit or false change");
            try{
                l.sample(now+10800000L,()->{if(opens>21)throw new BackupJob.StopSample();});
                throw new AssertionError("interruption not propagated");
            }catch(BackupJob.StopSample expected){}
            require(opens==22&&l.count("state='missing'")==1&&l.count("state='ok'")==19,"interrupted read committed");
            l.exec(Ledger.AUDIT,l.generation);
            require(l.count("state='audit'")==20&&l.sample(now+14400000L,()->{})==null,"audit scope");
            l.exec("UPDATE tasks SET state='missing' WHERE name='item0.jpg'");
            l.exec(Ledger.REPAIR,l.generation);
            require(l.count("state='pending' AND name='item0.jpg'")==1,"explicit repair");
        }finally{mode="ready";}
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
    static void incompleteRequest(Ledger ledger,long before)throws Exception{
        String target=ref(ROWS-1);
        for(boolean repair:new boolean[]{false,true}){
            String state=repair?"retry":"ok";
            ledger.exec("UPDATE tasks SET state=?,attempts=2,retry=567,offset=16 WHERE uri=?",state,target);
            for(String gap:new String[]{"gap-name","gap-blank","gap-id","gap-empty-id","gap-both","gap-zero"}){
                mode=gap;
                try{
                    ledger.scan(TREE,()->{},!repair,repair);
                    throw new AssertionError("partial request committed "+gap+" "+state);
                }catch(Ledger.DirectoryPending expected){
                    require(!expected.writing&&expected.getMessage()==null,"unexpected gap diagnostic");
                }
                require(ledger.generation==before&&ledger.count("stamp=1")==ROWS,"partial scan survived "+gap);
                require(ledger.count("state='"+state+"' AND attempts=2 AND retry=567 AND offset=16")==1,"lost request "+gap);
            }
        }
        ledger.exec("UPDATE tasks SET state='ok',attempts=0,retry=0,offset=0 WHERE uri=?",target);
        mode="unrelated";
        ledger.scan(TREE,()->{},true,false);
        require(ledger.count("state='ok'")==ROWS&&ledger.ignored==4,"new rows blocked audit");
        ledger.exec("UPDATE tasks SET state='missing' WHERE uri=?",target);
        ledger.scan(TREE,()->{},false,true);
        require(ledger.count("state='missing'")==1&&ledger.ignored==4,"new rows blocked repair");
        ledger.exec("UPDATE tasks SET state='ok' WHERE uri=?",target);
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
            incompleteRequest(ledger,before);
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
