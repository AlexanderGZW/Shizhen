package app.shizhen.lan;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import java.io.*;
import java.util.Base64;

// No network, external storage or paired device. Inject errors on the
// second read, after the initial fingerprint has already succeeded.
final class BackupQueueCheck {
    static void require(boolean value,String why){
        if(!value)throw new AssertionError(why);
    }
    static final class Broken extends ByteArrayInputStream {
        final String stage;
        Broken(String stage){super(new byte[32]);this.stage=stage;}
        public long skip(long n){
            if(stage.equals("skip"))throw new SecurityException("permission changed");
            return 0;
        }
        public int read(byte[] b,int off,int n){
            if(stage.equals("short"))return -1;
            return super.read(b,off,n);
        }
        public void close()throws IOException{
            if(stage.equals("close"))throw new IOException("local close");
        }
    }
    static SendPhotos.Rejected reject(SendPhotos sender,SendPhotos.Item item,long offset,InputStream source)throws Exception{
        try{sender.sendBody(item,new byte[32],offset,source);}
        catch(SendPhotos.Rejected e){
            require(e.kind==SendPhotos.Failure.TEMPORARY,"expected a retryable source error");
            return e;
        }
        catch(IOException e){throw new AssertionError("local file failure escaped as a network error",e);}
        throw new AssertionError("failed file unexpectedly accepted");
    }
    static void run(Context context)throws Exception{
        String zero=Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]);
        Link offline=new Link("SZ7|192.168.1.1|1|"+zero+"|"+zero);
        offline.close();
        SendPhotos sender=new SendPhotos(context.getContentResolver(),offline,()->{});
        SendPhotos.Item item=new SendPhotos.Item();
        File file=File.createTempFile("input",".jpg",context.getCacheDir());
        try(FileOutputStream out=new FileOutputStream(file)){out.write(new byte[24]);}
        item.uri=Uri.fromFile(file);
        item.size=32;
        try{
            sender.fingerprint(item,new byte[32]);
            throw new AssertionError("accepted truncated first read");
        }catch(SendPhotos.Rejected e){
            require(item.hash==null&&e.kind==SendPhotos.Failure.TEMPORARY,"wrong short-read handling");
        }
        item.size=-1;
        sender.fingerprint(item,new byte[32]);
        require(item.size==24&&item.hash.length()==64,"unknown original length");
        item.hash=null;
        item.uri=Uri.parse("content://fixture/bad");
        item.size=32;
        long batch=123;
        try(Ledger ledger=new Ledger(context,"local-test")){
            ledger.generation=batch;
            ledger.exec(Ledger.ADD,item.uri.toString(),"bad.jpg",32,1,batch);
            ledger.exec(Ledger.ADD,"good","ok.jpg",32,1,batch);
            ledger.exec("UPDATE tasks SET state='sending' WHERE uri=?",item.uri.toString());
            InputStream failure=new InputStream(){
                int read;
                @Override public int read()throws IOException{
                    if(read++<8)return 1;
                    throw new IOException("unavailable storage");
                }
            };
            SendPhotos.Rejected e=reject(sender,item,0,failure);
            ledger.error(item,"sending",e.getMessage(),e.kind!=SendPhotos.Failure.PERMANENT);
        }
        try(Ledger ledger=new Ledger(context,"local-test")){
            ledger.generation=batch;
            try(Cursor next=ledger.next(false)){
                require(next.moveToFirst()&&"good".equals(next.getString(0))&&!next.moveToNext(),"bad file blocked good file");
            }
            require(ledger.count("state='retry' AND attempts=1")==1,"file retry was not persisted");
            long now=System.currentTimeMillis();
            long delay=BackupPolicy.delay(false,false,0,ledger.retryAt(false),now);
            require(delay>=12000&&delay<=60000&&ledger.retryAt(true)==0,"retry deadline or audit scope");
            ledger.exec("UPDATE tasks SET retry=1 WHERE state='retry'");
            try(Cursor due=ledger.next(false)){
                require(due.getCount()==2,"failed photo never became eligible");
            }
            require(BackupJob.verified("verified")&&!BackupJob.verified("missing"),"wrong CHECK result");
            try{
                BackupJob.verified("other");throw new AssertionError("malformed CHECK accepted");
            }catch(IOException expected){}
            ledger.exec("UPDATE tasks SET state='audit',attempts=0,retry=0");
            try{
                BackupJob.verified("storage");throw new AssertionError("unreadable PC file accepted");
            }catch(SendPhotos.Rejected e){
                require(e.kind==SendPhotos.Failure.TEMPORARY,"PC read lock ended entire batch");
                ledger.error(item,"audit",e.getMessage(),true);
            }
            try(Cursor due=ledger.next(true)){
                require(due.moveToFirst()&&"good".equals(due.getString(0))&&!due.moveToNext(),"locked copy blocked sibling");
            }
            require(ledger.count("state='audit' AND attempts=1 AND retry>0")==1,"locked copy lost CHECK retry");
        }
        reject(sender,item,32,new ByteArrayInputStream(new byte[33]));
        reject(sender,item,8,new Broken("skip"));
        reject(sender,item,0,new Broken("short"));
        reject(sender,item,32,new Broken("close"));
        sender.sendBody(item,new byte[32],32,new ByteArrayInputStream(new byte[32]));
        // A failed write to the peer is still a network error, even when
        // closing the local source also fails.
        try{
            sender.sendBody(item,new byte[32],8,new Broken("close"));
            throw new AssertionError("peer was offline");
        }catch(IOException expected){
            require(expected.getSuppressed().length==1,"local close masked the network error");
        }
        sender.paused=true;
        try{
            sender.sendBody(item,new byte[32],0,new Broken("short"));
            throw new AssertionError("pause lost");
        }catch(InterruptedIOException expected){}
    }
}
