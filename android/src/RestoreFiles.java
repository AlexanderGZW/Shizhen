package app.shizhen.lan;

import android.content.*;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import java.io.*;
import java.security.*;
import java.util.*;
import java.util.regex.Pattern;
import org.json.*;

// Only this worker writes the private spool. The selected tree is a temporary
// system grant, never a backup credential. All camera bytes remain untouched.
final class RestoreFiles implements AutoCloseable {
    static final String JOBS="CREATE TABLE IF NOT EXISTS jobs(hash TEXT PRIMARY KEY,name TEXT,size INTEGER,state TEXT,note TEXT,updated INTEGER)";
    static final String WANT="CREATE TABLE IF NOT EXISTS wanted(ref TEXT PRIMARY KEY,description TEXT,updated INTEGER)";
    static final String WANTED_INDEX="CREATE INDEX IF NOT EXISTS wantTime ON wanted(updated)";
    static final String WANTED_PAGE="SELECT rowid,ref,description,updated FROM wanted ORDER BY updated DESC,rowid DESC LIMIT ? OFFSET ?";
    static final String WITHDRAW="ref=? AND rowid=? AND updated=?";
    static final String SAVE="INSERT OR REPLACE INTO jobs VALUES(?,?,?,?,?,?)";
    static final String PENDING="SELECT hash FROM jobs WHERE state IN ('pending','paused','failed')";
    final SQLiteDatabase db;
    final File spool;
    final Context app;
    static final String DIR="拾帧恢复";
    static final String AUTH="com.android.externalstorage.documents";
    static final Pattern HASH=Pattern.compile("[0-9a-f]{64}"),PART=Pattern.compile("[0-9a-f]{64}\\.part"),
        REF=Pattern.compile("[\\w-]{43}"),UNSAFE=Pattern.compile("[\\x00-\\x1f/\\\\:]");
    static final class Item {
        final RestoreSearch index;
        final boolean valid;
        final int slot;
        final String name,hash,ref;
        final long size;
        boolean selected,requested;
        long saved;
        String result="";
        Item(JSONObject row,int index)throws Exception{
            slot=index;name=row.getString("name");size=row.getLong("size");hash=row.getString("hash");ref=row.getString("reference");
            if(!HASH.matcher(hash).matches()||(!ref.isEmpty()&&!REF.matcher(ref).matches())||
               name.isEmpty()||name.length()>255||UNSAFE.matcher(name).find())throw new IOException("无效清单");
            this.index=new RestoreSearch(name,row.optInt("day",0));
            valid=!name.startsWith(".")&&name.lastIndexOf('.')>0&&size>=16&&size<=SendPhotos.MAX&&SendPhotos.ext.contains(this.index.ext);
        }
        boolean valid(){return valid;}
    }
    static class Failure extends Exception {Failure(String why){super(why);}}
    static class Paused extends RuntimeException {}
    interface Progress {void report(long offset,String phase);}
    RestoreFiles(Context c){
        app=c.getApplicationContext();
        db=app.openOrCreateDatabase("restore93.sqlite",Context.MODE_PRIVATE,null);
        db.execSQL(JOBS);db.execSQL(WANT);db.execSQL(WANTED_INDEX);
        spool=new File(app.getFilesDir(),"restore93");
    }
    public void close(){db.close();}
    File part(String hash){
        if(!HASH.matcher(hash).matches())throw new IllegalArgumentException();
        return new File(spool,hash+".part");
    }
    void save(Item it,String state,String note){
        db.execSQL(SAVE,new Object[]{it.hash,it.name,it.size,state,note,System.currentTimeMillis()});
    }
    void request(String ref,String label){
        if(!REF.matcher(ref).matches())throw new IllegalArgumentException();
        db.execSQL("INSERT OR REPLACE INTO wanted VALUES(?,?,?)",new Object[]{ref,label,System.currentTimeMillis()});
    }
    static final class Wanted {
        final long row,updated;
        final String ref,label;
        Wanted(Cursor c){
            row=c.getLong(0);ref=c.getString(1);label=c.getString(2);updated=c.getLong(3);
        }
        String added(){
            return new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss",Locale.ROOT).format(new Date(updated));
        }
    }
    Wanted wanted(String ref){
        try(Cursor c=db.rawQuery("SELECT rowid,ref,description,updated FROM wanted WHERE ref=?",new String[]{ref})){
            return c.moveToFirst()?new Wanted(c):null;
        }
    }
    int wantedCount(){
        return (int)android.database.DatabaseUtils.queryNumEntries(db,"wanted");
    }
    static final class Requests {
        static final int LIMIT=20;
        final int count,page,last;
        final ArrayList<Wanted> entries=new ArrayList<>();
        Requests(RestoreFiles files,int requested){
            count=files.wantedCount();
            last=Math.max(0,(count-1)/LIMIT);
            page=Math.min(Math.max(0,requested),last);
            try(Cursor c=files.db.rawQuery(WANTED_PAGE,new String[]{""+LIMIT,""+(page*LIMIT)})){
                while(c.moveToNext())entries.add(new Wanted(c));
            }
        }
    }
    boolean withdraw(Wanted it){
        // An old confirmation must not remove a freshly re-added request.
        // A checkpoint belongs to content, not to this album reference.
        return db.delete("wanted",WITHDRAW,new String[]{it.ref,""+it.row,""+it.updated})==1;
    }
    HashSet<String> keys(String query){
        HashSet<String> set=new HashSet<>();
        try(Cursor c=db.rawQuery(query,null)){while(c.moveToNext())set.add(c.getString(0));}
        return set;
    }
    void finish(Item it,String state,String note){
        db.beginTransaction();
        try{
            save(it,state,note);
            if(!it.ref.isEmpty())db.execSQL("DELETE FROM wanted WHERE ref=?",new Object[]{it.ref});
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
        part(it.hash).delete();
    }
    Map<String,Long> checkpoints(){
        Map<String,Long> saved=new HashMap<>();
        File[] list=spool.listFiles();
        if(list!=null)for(File f:list){
            String name=f.getName();
            if(PART.matcher(name).matches())saved.put(name.substring(0,64),f.length());
        }
        return saved;
    }
    void discard(){
        File[] list=spool.listFiles();
        if(list!=null)for(File f:list)if(PART.matcher(f.getName()).matches()&&!f.delete())throw new IllegalStateException();
        db.execSQL("DELETE FROM jobs WHERE state IN ('pending','paused','failed')");
        db.execSQL("DELETE FROM wanted");
    }
    static String size(long bytes){
        return bytes>=1048576?String.format(Locale.ROOT,"%.2f MiB",bytes/1048576.0):((bytes+1023)/1024)+" KiB";
    }
    String history(){
        StringBuilder text=new StringBuilder();
        try(Cursor c=db.rawQuery("SELECT hash,name,size,state,note FROM jobs ORDER BY updated DESC LIMIT 50",null)){
            while(c.moveToNext()){
                long bytes=part(c.getString(0)).length();
                text.append("\n").append(c.getString(1)).append("\n").append(c.getString(4));
                if(bytes>0)text.append("  ·  ").append(size(bytes)).append(" / ").append(size(c.getLong(2)));
                text.append("\n");
            }
        }
        return text.length()==0?"还没有恢复任务":text.toString();
    }
    static MessageDigest digest(){
        try{return MessageDigest.getInstance("SHA-256");}catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
    static String hex(byte[] bytes){
        StringBuilder b=new StringBuilder(64);
        for(byte a:bytes)b.append(Character.forDigit((a>>4)&15,16)).append(Character.forDigit(a&15,16));
        return b.toString();
    }
    static final class Fingerprint {
        final byte[] hash;
        final long length;
        Fingerprint(long length,byte[] hash){this.length=length;this.hash=hash;}
        String key(){return length+":"+hex(hash);}
    }
    static Fingerprint fingerprint(InputStream stream,Runnable check)throws IOException{
        if(stream==null)throw new IOException();
        try(InputStream in=stream){
            long length=0;
            MessageDigest sha=digest();byte[] buffer=new byte[65536];int n;
            while((n=in.read(buffer))!=-1){
                check.run();
                length+=n;
                if(n==0||length>SendPhotos.MAX)throw new IOException();
                sha.update(buffer,0,n);
            }
            check.run();
            return new Fingerprint(length,sha.digest());
        }
    }
    // File length, not a UI counter, is authoritative after a process restart.
    // Validate the durable prefix against the PC before appending a single byte.
    long download(Link link,Item it,Runnable check,Progress progress)throws Exception{
        if(!spool.isDirectory()&&!spool.mkdirs())throw new Failure("无法创建续传缓存");
        File file=part(it.hash);
        if(file.length()>it.size&&!file.delete())throw new Failure("请清理异常缓存");
        long offset=file.length();
        if(spool.getUsableSpace()<it.size-offset+32L*1024*1024)throw new Failure("手机缓存空间不足");
        for(;;){
            check.run();progress.report(offset,"检查电脑原片");
            JSONObject r=new JSONObject(link.call("FETCH "+it.slot+" "+offset+" "+it.hash));
            check.run();
            if(!r.getString("status").equals("ready"))throw new Failure("电脑原片缺失、不可读或已变更");
            if(r.getLong("offset")!=offset||!r.getString("hash").equals(it.hash))throw new Failure("电脑版本不符");
            if(offset==0||MessageDigest.isEqual(fingerprint(new FileInputStream(file),check).hash,Base64.getDecoder().decode(r.getString("prefix"))))break;
            if(!file.delete())throw new Failure("缓存校验失败，请清理后重试");
            offset=0;
        }
        long resumed=offset;
        try(RandomAccessFile out=new RandomAccessFile(file,"rw")){
            out.seek(offset);
            while(offset<it.size){
                check.run();
                JSONObject reply=new JSONObject(link.call("READ "+offset));
                check.run();
                byte[] data=Base64.getDecoder().decode(reply.getString("block"));
                if(reply.getLong("offset")!=offset||data.length!=Math.min(SendPhotos.CHUNK,it.size-offset)||
                   !MessageDigest.isEqual(digest().digest(data),Base64.getDecoder().decode(reply.getString("check"))))
                    throw new Failure("分块校验失败，可继续重试");
                out.write(data);offset+=data.length;
                if(offset%(4L*1024*1024)==0||offset==it.size)out.getFD().sync();
                progress.report(offset,resumed>0?"断点续传":"接收原片");
            }
        }
        check.run();progress.report(it.size,"校验原片 SHA-256");
        if(file.length()!=it.size||!it.hash.equals(hex(fingerprint(new FileInputStream(file),check).hash))){
            file.delete();throw new Failure("整张校验失败，未发布");
        }
        return resumed;
    }
    static boolean reserved(Context c,Uri tree){
        return tree!=null&&AUTH.equals(tree.getAuthority())&&c.getSharedPreferences("restoreDirs",Context.MODE_PRIVATE)
            .getBoolean(DocumentsContract.getTreeDocumentId(tree),false);
    }
    static final class Destination {
        final ContentResolver resolver;
        final Uri folder;
        final String label;
        final Set<String> names=new HashSet<>();
        final Map<Long,Deque<Uri>> existing=new HashMap<>();
        final Deque<Uri> unknown=new ArrayDeque<>();
        final Map<String,Deque<Uri>> indexed=new HashMap<>();
        final SharedPreferences temporary;
        static final Pattern TEMP=Pattern.compile("sz-[a-f0-9]{32}\\.part");
        Destination(Context context,Uri tree,Runnable check)throws Exception{
            if(!AUTH.equals(tree.getAuthority()))throw new Failure("请选择系统文件中的手机存储或 SD 卡目录");
            resolver=context.getContentResolver();
            temporary=context.getSharedPreferences("restoreTemp",Context.MODE_PRIVATE);
            String parentId=DocumentsContract.getTreeDocumentId(tree);
            Uri parent=DocumentsContract.buildDocumentUriUsingTree(tree,parentId);
            folder=reserved(context,tree)?parent:findOrCreate(parent,check);
            if(folder==null)throw new Failure("无法创建恢复目录");
            label=DocumentsContract.getDocumentId(folder);
            String backup=BackupJob.prefs(context).getString("tree","");
            if(!backup.isEmpty()&&label.equalsIgnoreCase(DocumentsContract.getTreeDocumentId(Uri.parse(backup))))
                throw new Failure("目标是自动备份来源，请换一个目录");
            Map<String,Uri> leftovers=new HashMap<>();
            list(folder,check,(doc,name,directory,size)->{
                String lower=name.toLowerCase(Locale.ROOT);
                names.add(lower);
                if(directory)return;
                if(TEMP.matcher(name).matches()&&temporary.contains(name))leftovers.put(name,doc);
                int dot=lower.lastIndexOf('.');
                if(lower.startsWith(".")||dot<=0||!SendPhotos.ext.contains(lower.substring(dot+1)))return;
                if(size<=0)unknown.add(doc);
                else if(size<=SendPhotos.MAX)existing.computeIfAbsent(size,k->new ArrayDeque<>()).add(doc);
            });
            if(!context.getSharedPreferences("restoreDirs",Context.MODE_PRIVATE).edit().putBoolean(label,true).commit())throw new IOException();
            for(Map.Entry<String,Uri> entry:leftovers.entrySet())
                cleanPartial(context,entry.getKey(),entry.getValue(),check);
        }
        Uri findOrCreate(Uri parent,Runnable check)throws Exception{
            Uri[] found={null};
            list(parent,check,(doc,name,directory,size)->{
                if(!DIR.equals(name))return;
                if(!directory||found[0]!=null)throw new Failure("恢复目录名称冲突，请换一个目录");
                found[0]=doc;
            });
            return found[0]!=null?found[0]:DocumentsContract.createDocument(resolver,parent,Document.MIME_TYPE_DIR,DIR);
        }
        interface Visitor {void visit(Uri doc,String name,boolean directory,long size)throws Failure;}
        Failure incomplete(){return new Failure("目录信息不完整，已保留恢复进度。请稍后重试");}
        void ready(Cursor c)throws Failure{
            if(c==null)throw incomplete();
            Bundle extras=c.getExtras();
            if(extras!=null&&(extras.getBoolean(DocumentsContract.EXTRA_LOADING,false)
                    ||extras.get(DocumentsContract.EXTRA_ERROR)!=null))throw incomplete();
        }
        // Never create a second folder or clean old parts using a partial snapshot.
        void list(Uri dir,Runnable check,Visitor visitor)throws Failure{
            check.run();
            Uri listing=DocumentsContract.buildChildDocumentsUriUsingTree(dir,DocumentsContract.getDocumentId(dir));
            String[] columns={Document.COLUMN_DOCUMENT_ID,Document.COLUMN_DISPLAY_NAME,Document.COLUMN_MIME_TYPE,Document.COLUMN_SIZE};
            try(Cursor c=resolver.query(listing,columns,null,null,null)){
                ready(c);
                int expected=c.getCount(),read=0;
                while(c.moveToNext()){
                    check.run();
                    read++;
                    String id=c.getString(0),name=c.getString(1),mime=c.getString(2);
                    if(id==null||id.isEmpty()||name==null||name.isEmpty()||mime==null||mime.isEmpty())throw incomplete();
                    visitor.visit(DocumentsContract.buildDocumentUriUsingTree(dir,id),name,
                        Document.MIME_TYPE_DIR.equals(mime),c.isNull(3)?-1:c.getLong(3));
                }
                if(read!=expected||read!=c.getCount())throw incomplete();
                ready(c);
            }
            check.run();
        }
        // Process death can leave a visible part. A filename alone is not proof
        // of ownership, and external storage document IDs can be reused.
        void cleanPartial(Context context,String name,Uri doc,Runnable check){
            String record=temporary.getString(name,"");
            if(record.length()<66||!record.substring(64).equals(":"+DocumentsContract.getDocumentId(doc)))return;
            String hash=record.substring(0,64);
            if(!HASH.matcher(hash).matches())return;
            File spool=new File(context.getFilesDir(),"restore93/"+hash+".part");
            if(!spool.isFile()||spool.length()>SendPhotos.MAX)return;
            try{
                check.run();
                try(InputStream part=resolver.openInputStream(doc);
                    DataInputStream original=new DataInputStream(new FileInputStream(spool))){
                    if(part==null)return;
                    byte[] a=new byte[65536],b=new byte[a.length];int n;
                    while((n=part.read(a))!=-1){
                        check.run();
                        if(n==0)return;
                        original.readFully(b,0,n);
                        for(int i=0;i<n;i++)if(a[i]!=b[i])return;
                    }
                }
                check.run();
                if(DocumentsContract.deleteDocument(resolver,doc))temporary.edit().remove(name).apply();
            }catch(IOException ignored){} // Keep unverified leftovers.
        }
        boolean contains(Item item,Runnable check)throws IOException{
            String key=item.size+":"+item.hash;
            IOException unreadable=null;
            for(Deque<Uri> candidates:Arrays.asList(indexed.get(key),existing.get(item.size),unknown)){
                if(candidates==null)continue;
                // Visit each candidate at most once. Keep unreadable documents
                // in their queue so a later lookup can retry them.
                for(int left=candidates.size();left>0;left--){
                    check.run();
                    Uri doc=candidates.getFirst();
                    Fingerprint snapshot;
                    try{
                        snapshot=fingerprint(resolver.openInputStream(doc),check);
                        if(candidates!=unknown&&snapshot.length!=item.size)throw new IOException();
                    }catch(InterruptedIOException interrupted){
                        throw interrupted;
                    }catch(IOException ex){
                        check.run();
                        if(unreadable==null)unreadable=ex;
                        candidates.addLast(candidates.removeFirst());
                        continue;
                    }
                    String actual=snapshot.key();
                    candidates.removeFirst();
                    remember(actual,doc);
                    if(actual.equals(key))return true;
                }
            }
            // A verified hit is conclusive. An incomplete search cannot
            // authorize another copy or discard a private resume checkpoint.
            if(unreadable!=null)throw unreadable;
            return false;
        }
        void remember(String key,Uri doc){
            indexed.computeIfAbsent(key,k->new ArrayDeque<>()).add(doc);
        }
        String available(String name){
            String base=name.substring(0,name.lastIndexOf('.')),ext=name.substring(name.lastIndexOf('.'));
            if(base.length()>60)base=base.substring(0,60);
            String result=base+ext;
            for(int i=2;names.contains(result.toLowerCase(Locale.ROOT));i++)result=base+" ("+i+")"+ext;
            return result;
        }
        String publish(Item it,File file,Runnable check)throws Exception{
            String temp="sz-"+UUID.randomUUID().toString().replace("-","")+".part";
            String name=available(it.name);
            check.run();
            Uri doc=DocumentsContract.createDocument(resolver,folder,"application/octet-stream",temp);
            if(doc==null)throw new Failure("无法创建目标，请检查存储和写入权限");
            try{
                if(!temporary.edit().putString(temp,it.hash+":"+DocumentsContract.getDocumentId(doc)).commit())throw new IOException();
                try(InputStream in=new FileInputStream(file);OutputStream out=resolver.openOutputStream(doc,"w")){
                    if(out==null)throw new IOException();
                    byte[] buf=new byte[65536];int n;
                    while((n=in.read(buf))!=-1){check.run();out.write(buf,0,n);}
                    out.flush();
                }
                String key=it.size+":"+it.hash;
                if(!key.equals(fingerprint(resolver.openInputStream(doc),check).key()))throw new Failure("目标回读校验失败，未发布");
                check.run();
                Uri result=DocumentsContract.renameDocument(resolver,doc,name);
                if(result==null)throw new Failure("目标无法重命名，已保留续传进度");
                doc=null;
                temporary.edit().remove(temp).apply();
                if(!key.equals(fingerprint(resolver.openInputStream(result),()->{}).key()))throw new Failure("成品核对异常，请检查存储");
                String filename=DocumentsContract.getDocumentId(result);
                filename=filename.substring(filename.lastIndexOf('/')+1);
                names.add(filename.toLowerCase(Locale.ROOT));
                remember(key,result);
                return filename;
            }finally{
                if(doc!=null)try{
                    if(DocumentsContract.deleteDocument(resolver,doc))temporary.edit().remove(temp).apply();
                }catch(Exception ignored){}
            }
        }
    }
}
