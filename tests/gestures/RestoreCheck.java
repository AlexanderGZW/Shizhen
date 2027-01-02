package app.shizhen.lan;

import android.content.*;
import android.database.*;
import android.net.Uri;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import java.io.*;
import java.util.*;
import org.json.JSONObject;
import static app.shizhen.lan.RestoreFiles.*;

// This provider is never registered. Its resolver is bound directly to this
// object. Every file is a disposable fixture in the test APK's own cache.
final class RestoreCheck extends ContentProvider {
    static final String ROOT="primary:qa-restore", FOLDER=ROOT+"/"+DIR;
    static final Uri TREE=DocumentsContract.buildTreeDocumentUri(AUTH,ROOT);
    final Map<String,File> files=new LinkedHashMap<>();
    final List<String> failures=new ArrayList<>();
    String mode="ready";
    String unreadable,revoked;
    int writes;
    boolean missingFolder,denyDelete,partIsDirectory;
    Context context;
    @Override public boolean onCreate(){return true;}
    @Override public String getType(Uri uri){return "application/octet-stream";}
    @Override public Uri insert(Uri uri,ContentValues v){throw new UnsupportedOperationException();}
    @Override public int delete(Uri uri,String where,String[] args){throw new UnsupportedOperationException();}
    @Override public int update(Uri uri,ContentValues v,String where,String[] args){throw new UnsupportedOperationException();}
    @Override public Cursor query(Uri uri,String[] columns,String where,String[] args,String order){
        boolean root=ROOT.equals(DocumentsContract.getDocumentId(uri));
        String fault=mode.startsWith(root?"parent-":"child-")?mode.substring(mode.indexOf('-')+1):"";
        if(fault.equals("revoked"))throw new SecurityException();
        Bundle extras=new Bundle();
        if(fault.equals("loading"))extras.putBoolean(DocumentsContract.EXTRA_LOADING,true);
        if(fault.equals("error"))extras.putString(DocumentsContract.EXTRA_ERROR,"private path");
        MatrixCursor rows=new MatrixCursor(columns){
            @Override public Bundle getExtras(){return extras;}
            @Override public boolean onMove(int old,int position){
                if(fault.equals("late"))extras.putBoolean(DocumentsContract.EXTRA_LOADING,true);
                return !fault.equals("short")||position!=1;
            }
        };
        if(root){
            if(!missingFolder)add(rows,DIR,FOLDER,Document.MIME_TYPE_DIR,0L);
            add(rows,"camera.jpg",ROOT+"/camera.jpg","image/jpeg",32L);
            if(missingFolder)add(rows,"other.txt",ROOT+"/other.txt","text/plain",32L);
        }else{
            for(Map.Entry<String,File> f:files.entrySet()){
                String name=f.getKey();
                String type=partIsDirectory&&name.endsWith(".part")?Document.MIME_TYPE_DIR:"image/jpeg";
                boolean unknown=fault.equals("unknown")||fault.equals("mixed")&&name.equals("copy.jpg");
                add(rows,name,FOLDER+"/"+name,type,unknown?null:f.getValue().length());
            }
        }
        return rows;
    }
    void add(MatrixCursor rows,String name,String id,String mime,Long size){
        rows.newRow().add(Document.COLUMN_DISPLAY_NAME,name).add(Document.COLUMN_DOCUMENT_ID,id)
            .add(Document.COLUMN_MIME_TYPE,mime).add(Document.COLUMN_SIZE,size);
    }
    static String name(Uri uri){
        String id=DocumentsContract.getDocumentId(uri);
        return id.substring(id.lastIndexOf('/')+1);
    }
    @Override public ParcelFileDescriptor openFile(Uri uri,String access)throws FileNotFoundException{
        if(name(uri).equals(revoked))throw new SecurityException();
        if(name(uri).equals(unreadable))throw new FileNotFoundException();
        File f=files.get(name(uri));
        if(f==null)throw new FileNotFoundException();
        if(access.contains("w")){
            if(!name(uri).endsWith(".part"))throw new AssertionError("overwriting final file");
            return ParcelFileDescriptor.open(f,ParcelFileDescriptor.MODE_WRITE_ONLY|ParcelFileDescriptor.MODE_TRUNCATE);
        }
        return ParcelFileDescriptor.open(f,ParcelFileDescriptor.MODE_READ_ONLY);
    }
    @Override public Bundle call(String method,String arg,Bundle data){
        writes++;
        Uri source=data.getParcelable("uri");
        String dest=data.getString(Document.COLUMN_DISPLAY_NAME);
        Bundle out=new Bundle();
        if(method.equals("android:deleteDocument")){
            if(denyDelete)throw new SecurityException();
            if(!name(source).endsWith(".part"))throw new AssertionError("unexpected delete");
            files.remove(name(source));
            return out;
        }
        if(dest==null||files.containsKey(dest))throw new AssertionError("missing or conflicting name");
        if(method.equals("android:createDocument")){
            if(!dest.endsWith(".part")||!DocumentsContract.getDocumentId(source).equals(FOLDER))
                throw new AssertionError("unexpected creation");
            try{files.put(dest,File.createTempFile("new-",".bin",context.getCacheDir()));}
            catch(IOException ex){throw new AssertionError(ex);}
        }else if(method.equals("android:renameDocument")){
            File original=files.remove(name(source));
            if(original==null||!name(source).endsWith(".part"))throw new AssertionError("unexpected rename");
            files.put(dest,original);
        }else throw new AssertionError("unexpected write "+method);
        out.putParcelable("uri",DocumentsContract.buildDocumentUriUsingTree(TREE,FOLDER+"/"+dest));
        return out;
    }
    static byte[] bytes(int seed){
        byte[] result=new byte[131072];
        new Random(seed).nextBytes(result);
        return result;
    }
    File addFile(String name,int seed)throws IOException{
        File f=File.createTempFile("item-",".bin",context.getCacheDir());
        try(FileOutputStream out=new FileOutputStream(f)){out.write(bytes(seed));}
        files.put(name,f);
        return f;
    }
    Item item(int seed)throws Exception{
        byte[] b=bytes(seed);
        return new Item(new JSONObject().put("name","IMG.jpg").put("size",b.length)
            .put("hash",hex(digest().digest(b))).put("reference",""),0);
    }
    void expect(boolean ok,String reason){if(!ok)failures.add(reason);}
    Destination open()throws Exception{return new Destination(context,TREE,()->{});}
    void rejectListing(String fault)throws Exception{
        int before=writes;
        mode=fault;
        try{
            open();
            failures.add("accepted "+fault);
        }catch(IOException|SecurityException|Failure expected){
            expect(!String.valueOf(expected.getMessage()).contains("private path"),"leaked provider text");
        }
        expect(writes==before,"mutated incomplete listing "+fault);
        mode="ready";
    }
    static void run(Context c)throws Exception{
        RestoreCheck provider=new RestoreCheck();
        provider.attachInfo(c,null);
        final ContentResolver resolver=ContentResolver.wrap(provider);
        provider.context=new ContextWrapper(c){
            @Override public ContentResolver getContentResolver(){return resolver;}
        };
        provider.exercise();
    }
    void exercise()throws Exception{
        Item a=item(1),b=item(2);
        addFile("IMG.jpg",2);
        addFile("other.jpg",3);
        for(String fault:new String[]{"parent-short","parent-loading","parent-late","parent-error",
                "child-short","child-loading","child-late","child-error","child-revoked"})rejectListing(fault);
        missingFolder=true;
        rejectListing("parent-short");
        missingFolder=false;
        expect(writes==0,"mutated incomplete listing");
        Destination target=open();
        expect(!target.contains(a,()->{}),"different contents skipped");
        expect(target.available(a.name).equals("IMG (2).jpg"),"name collision");
        addFile("IMG.jpg",4);
        expect(!target.contains(b,()->{}),"cached digest hid changed target");
        target=open();
        try(RandomAccessFile out=new RandomAccessFile(files.get("IMG.jpg"),"rw")){out.setLength(16);}
        try{
            target.contains(b,()->{});
            failures.add("ignored length change");
        }catch(IOException expected){}
        files.clear();
        for(String name:new String[]{"unfinished.part","old.tmp","report.txt",".hidden.jpg"}){
            files.clear();addFile(name,1);
            expect(!open().contains(a,()->{}),"counted "+name);
        }
        files.clear();addFile("IMG.jpg",1);
        mode="child-unknown";
        expect(open().contains(a,()->{}),"duplicated unknown-size original");
        mode="ready";
        checkBusyCandidates(a,b);
        checkPublishing(a);
        if(!failures.isEmpty())throw new AssertionError(failures.toString());
    }
    void expectMatch(Destination target,Item item,String scenario)throws Exception{
        try{expect(target.contains(item,()->{}),"missed duplicate "+scenario);}
        catch(IOException ex){failures.add("unreadable candidate blocked duplicate "+scenario);}
    }
    void checkBusyCandidates(Item a,Item b)throws Exception{
        int before=writes;
        files.clear();
        File first=addFile("busy.jpg",2);
        addFile("copy.jpg",1);
        for(String listing:new String[]{"ready","child-unknown","child-mixed"}){
            mode=listing;
            Destination target=open();
            unreadable="busy.jpg";
            expectMatch(target,a,listing);
            for(int attempt=0;attempt<2;attempt++){
                try{
                    target.contains(b,()->{});
                    failures.add("decided without reading candidate "+listing);
                }catch(IOException expected){}
            }
            unreadable=null;
            expectMatch(target,b,"after unlock "+listing);
        }
        mode="ready";
        Destination indexed=open();
        expect(indexed.contains(b,()->{}),"seed digest index");
        unreadable="busy.jpg";
        addFile("copy.jpg",2);
        expectMatch(indexed,b,"previously indexed candidate");
        unreadable=null;
        revoked="busy.jpg";
        try{open().contains(b,()->{});failures.add("ignored permission loss");}
        catch(SecurityException expected){}
        revoked=null;
        Destination shorter=open();
        try(RandomAccessFile out=new RandomAccessFile(first,"rw")){out.setLength(16);}
        expectMatch(shorter,b,"short first read");
        try{
            shorter.contains(a,()->{throw new Paused();});
            failures.add("ignored cancellation while finding duplicates");
        }catch(Paused expected){}
        expect(writes==before,"duplicate lookup modified destination");
    }
    void checkPublishing(Item a)throws Exception{
        Uri child=DocumentsContract.buildTreeDocumentUri(AUTH,FOLDER);
        expect(reserved(context,child),"unregistered restore folder");
        expect(new Destination(context,child,()->{}).label.equals(FOLDER),"nested restore folder");
        SharedPreferences prefs=BackupJob.prefs(context);
        prefs.edit().putString("tree",child.toString()).commit();
        try{open();failures.add("accepted backup source as target");}
        catch(Failure expected){}
        finally{prefs.edit().remove("tree").commit();}
        try(RestoreFiles restore=new RestoreFiles(context);Ledger ledger=new Ledger(context,"restore-fixture")){
            restore.spool.mkdirs();
            File spool=restore.part(a.hash);
            try(FileOutputStream out=new FileOutputStream(spool)){out.write(bytes(1));}
            restore.save(a,"paused","待续传");
            files.clear();
            // Interrupt the second write and simulate lost permission on cleanup.
            Destination first=open();
            denyDelete=true;
            int[] chunks={0};
            try{
                first.publish(a,spool,()->{if(++chunks[0]==3)throw new Paused();});
                failures.add("ignored pause");
            }catch(Paused expected){}
            finally{denyDelete=false;}
            String temp=files.keySet().iterator().next();
            expect(temp.endsWith(".part")&&files.get(temp).length()==65536,"wrong partial");
            File partial=files.get(temp);
            addFile("IMG.jpg",2);
            rejectListing("child-revoked");
            rejectListing("child-short");
            expect(restore.keys(PENDING).contains(a.hash)&&spool.length()==a.size,"lost checkpoint");
            ledger.scan(TREE,()->{},false,false);
            expect(ledger.count("1")==1,"partial entered backup");
            partIsDirectory=true;
            open();
            partIsDirectory=false;
            expect(files.containsKey(temp),"deleted directory");
            addFile(temp,5);
            open();
            expect(files.containsKey(temp),"deleted replaced part");
            files.put(temp,partial);
            Destination retry=open();
            expect(!files.containsKey(temp),"did not clean matching part");
            String name=retry.publish(a,spool,()->{});
            expect("IMG (2).jpg".equals(name)&&retry.contains(a,()->{}),"retry or collision");
            expect(fingerprint(new FileInputStream(files.get("IMG.jpg")),()->{}).key().equals(a.size+":"+item(2).hash),
                "overwrote original");
            ledger.scan(TREE,()->{},false,false);
            expect(ledger.count("1")==1,"restored file entered backup");
            addFile(name,3);
            expect(!retry.contains(a,()->{}),"trusted replaced published file");
            expect(spool.length()==a.size,"discarded checkpoint before finish");
            retry.publish(a,spool,()->{});
            expect(open().contains(a,()->{}),"lost verified copy after reopen");
            restore.finish(a,"verified","已恢复");
            expect(!spool.exists()&&!restore.keys(PENDING).contains(a.hash),"checkpoint after confirmation");
        }
    }
}
