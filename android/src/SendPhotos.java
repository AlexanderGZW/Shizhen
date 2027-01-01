package app.shizhen.lan;

import android.app.AlertDialog;
import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.*;
import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;
import org.json.JSONObject;

// All streams come from the system picker. The client never requests whole-library access.
final class SendPhotos {
    static final int PICK=60,FOLDER=61,CHUNK=524288,MAX_FILES=10000;
    static final long MAX=200L*1024*1024;
    static final String[] columns={Document.COLUMN_DISPLAY_NAME,Document.COLUMN_SIZE,Document.COLUMN_LAST_MODIFIED};
    static final Set<String> ext=new HashSet<>(Arrays.asList(("jpg jpeg jfif png webp bmp avif heic heif hif dng cr2 cr3 crw nef nrw arw sr2 srf raf rw2 orf pef srw 3fr fff iiq rwl mrw erf kdc dcr raw").split(" ")));
    final Review ui;
    final Link link;
    final ContentResolver resolver;
    final ArrayList<Item> files=new ArrayList<>();
    volatile boolean paused,stopped;
    boolean sending,loading;
    int index,newFiles,existing,errors,ignored;
    long estimated;
    String lastError="";
    TextView itemText,details;
    ProgressBar progress;

    static class Item {
        Uri uri;String name,hash;long size,modified;
    }
    enum Failure { PERMANENT, TEMPORARY, STORAGE }
    static class Rejected extends Exception{
        final Failure kind;
        Rejected(String reason){this(reason,Failure.PERMANENT);}
        Rejected(String reason,Failure kind){super(reason);this.kind=kind;}
    }
    // Only catch provider errors around the source stream. A failed BLOCK
    // or cancellation must interrupt the session, not just this photo.
    static final class PhotoInput implements AutoCloseable {
        final InputStream in;
        PhotoInput(InputStream in){this.in=in;}
        Rejected unreadable(){return new Rejected("读取原片失败",Failure.TEMPORARY);}
        int read(byte[] buffer,int off,int len)throws Rejected{
            try{
                int n=in.read(buffer,off,len);
                if(n==0)throw unreadable();
                return n;
            }catch(IOException|SecurityException e){throw unreadable();}
        }
        long skip(long bytes)throws Rejected{
            try{return in.skip(bytes);}
            catch(IOException|SecurityException e){throw unreadable();}
        }
        public void close()throws Rejected{
            try{in.close();}
            catch(IOException|SecurityException e){throw unreadable();}
        }
    }
    Runnable guard;
    java.util.function.LongConsumer progressUpdate;
    SendPhotos(ContentResolver source,Link peer,Runnable check){ui=null;link=peer;resolver=source;guard=check;}
    SendPhotos(Review activity,Link peer){ui=activity;link=peer;resolver=ui.getContentResolver();}
    void post(Runnable r){ui.main.post(()->{if(!stopped&&ui.sender==this)r.run();});}
    void awake(boolean yes){
        if(yes)ui.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else ui.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }
    void stop(){stopped=true;paused=true;awake(false);}
    void back(){
        if(sending||loading){
            new AlertDialog.Builder(ui).setTitle("退出本次传输？").setMessage("已完成的文件会保留。请在电脑上结束接收，重新配对后可选择相同文件续传。")
                .setPositiveButton("退出",(d,w)->ui.home("已断开，请在电脑端结束接收")).setNegativeButton("继续",null).show();
        }else ui.home("");
    }
    void connect()throws Exception{
        JSONObject reply=new JSONObject(link.connect());
        if(reply.getInt("protocol")!=6||!reply.getString("mode").equals("receive")||reply.getInt("chunk")!=CHUNK)throw new IOException();
    }
    void pair(){
        ui.worker.execute(()->{
            try{connect();link.disconnect();post(this::choose);}
            catch(Exception e){link.disconnect();post(()->ui.home("配对失败，请检查网络、版本和二维码有效期"));}
        });
    }
    void button(String title,boolean active,Runnable action){
        ui.root.addView(ui.button(title,active?ui.MINT:ui.SURFACE,action));ui.gap(10);
    }
    String mb(long bytes){return String.format(Locale.ROOT,"%.1f MiB",bytes/1048576.0);}
    void choose(){
        loading=false;
        ui.title("发送手机原片",this::back);
        ui.state("已配对   ·   "+link.address);
        ui.gap(12);
        if(files.isEmpty()){
            ui.root.addView(ui.text("选择要导入电脑的照片",21,ui.INK));
            ui.root.addView(ui.text("可多选照片，也可选择 DCIM 下的相机文件夹。仅处理当前目录，不含子目录。",15,ui.DIM));
        }else{
            ui.root.addView(ui.text(files.size()+" 张  ·  "+(estimated>=0?mb(estimated):"部分大小未知"),23,ui.INK));
            ui.root.addView(ui.text("发送原文件，含文件名及照片内的拍摄信息。重复文件跳过，同名不同内容另存。",14,ui.DIM));
            ui.gap(8);button("确认发送到电脑",true,this::start);
        }
        if(ignored>0)ui.root.addView(ui.text("跳过 "+ignored+" 项，可能是格式、大小或访问限制",13,ui.GOLD));
        ui.gap(10);
        button(files.isEmpty()?"选择照片":"重新选择照片",files.isEmpty(),()->pick(false));
        button("选择相机文件夹",false,()->pick(true));
        ui.root.addView(ui.text("单张最大 200 MiB · 每次最多 10,000 张\n请保持在前台，发送期间不会删除手机照片。",13,ui.DIM));
    }
    void pick(boolean folder){
        Intent i=new Intent(folder?Intent.ACTION_OPEN_DOCUMENT_TREE:Intent.ACTION_OPEN_DOCUMENT);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        i.putExtra(Intent.EXTRA_LOCAL_ONLY,true);
        if(!folder){i.addCategory(Intent.CATEGORY_OPENABLE);i.setType("*/*");i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true);}
        try{ui.startActivityForResult(i,folder?FOLDER:PICK);}
        catch(ActivityNotFoundException e){ui.toast("未找到系统文件选择器");}
    }
    void append(Uri uri,Cursor c){
        if(uri==null||!"content".equals(uri.getScheme())){ignored++;return;}
        String name=c.getString(0);
        if(name==null||name.startsWith(".")||name.lastIndexOf('.')<=0||!ext.contains(name.substring(name.lastIndexOf('.')+1).toLowerCase(Locale.ROOT))){ignored++;return;}
        long size=c.isNull(1)?-1:c.getLong(1);
        if(size>MAX||size==0||files.size()>=MAX_FILES){ignored++;return;}
        Item it=new Item();it.name=name;it.uri=uri;it.size=size;it.modified=c.isNull(2)?0:c.getLong(2);
        files.add(it);estimated=size>=0&&estimated>=0?estimated+size:-1;
    }
    void selected(int request,Intent data){
        if(request!=PICK&&request!=FOLDER)return;
        loading=true;ui.title("正在整理文件",this::back);ui.state("正在读取文件名和大小，尚未发送原片");
        ui.worker.execute(()->{
            files.clear();index=ignored=newFiles=existing=errors=0;estimated=0;
            try{
                if(request==FOLDER){
                    Uri tree=data.getData();
                    Uri children=DocumentsContract.buildChildDocumentsUriUsingTree(tree,DocumentsContract.getTreeDocumentId(tree));
                    String[] projection={columns[0],columns[1],columns[2],Document.COLUMN_DOCUMENT_ID,Document.COLUMN_MIME_TYPE};
                    try(Cursor c=resolver.query(children,projection,null,null,null)){
                        if(c==null)throw new IOException();
                        while(!stopped&&c.moveToNext()){
                            if(Document.MIME_TYPE_DIR.equals(c.getString(4)))continue;
                            append(DocumentsContract.buildDocumentUriUsingTree(tree,c.getString(3)),c);
                        }
                    }
                }else{
                    Set<Uri> uris=new LinkedHashSet<>();
                    if(data.getData()!=null)uris.add(data.getData());
                    ClipData clip=data.getClipData();
                    if(clip!=null)for(int n=0;n<clip.getItemCount();n++)uris.add(clip.getItemAt(n).getUri());
                    for(Uri uri:uris){
                        if(stopped)return;
                        if(uri==null||!"content".equals(uri.getScheme())){ignored++;continue;}
                        try(Cursor c=resolver.query(uri,columns,null,null,null)){
                            if(c==null||!c.moveToFirst())ignored++;else append(uri,c);
                        }catch(Exception e){ignored++;}
                    }
                }
                post(()->{choose();if(files.isEmpty())ui.toast("未找到可发送的照片");});
            }catch(Exception e){files.clear();post(()->{choose();ui.state("无法读取目录，请尝试选择单张照片");});}
        });
    }
    void check()throws InterruptedIOException{if(guard!=null)guard.run();if(paused||stopped)throw new InterruptedIOException();}
    InputStream open(Item it)throws Rejected{
        try{InputStream in=resolver.openInputStream(it.uri);if(in!=null)return in;}catch(Exception ignored){}
        throw new Rejected("无法读取手机文件",Failure.TEMPORARY);
    }
    void fingerprint(Item it,byte[] buffer)throws Exception{
        long size=0;MessageDigest sha=MessageDigest.getInstance("SHA-256");
        try(PhotoInput in=new PhotoInput(open(it))){
            int r;
            // A stale provider size must not turn a small scheduled read into
            // a download of the entire replacement. Read one byte past it.
            long limit=it.size>0?Math.min(it.size,MAX):MAX;
            while((r=in.read(buffer,0,(int)Math.min(buffer.length,limit-size+1)))!=-1){
                check();size+=r;
                if(size>MAX)throw new Rejected("超过 200 MiB");
                if(size>limit)throw new Rejected("文件已改变",Failure.TEMPORARY);
                sha.update(buffer,0,r);
            }
        }
        // A provider can signal EOF early without throwing. Never offer
        // or check a prefix when the source reported a known length.
        if(it.size>0&&it.size!=size)throw new Rejected("文件已改变",Failure.TEMPORARY);
        if(size<16)throw new Rejected("文件过小");
        StringBuilder hex=new StringBuilder();
        for(byte b:sha.digest()){hex.append(Character.forDigit((b>>4)&15,16)).append(Character.forDigit(b&15,16));}
        it.hash=hex.toString();it.size=size;
    }
    void update(String caption,int percent){
        if(ui==null)return;
        int position=index+1;String summary=summary();
        post(()->{if(!sending)return;ui.state("第 "+position+" / "+files.size()+" 张");itemText.setText(caption);progress.setProgress(percent);details.setText(summary);});
    }
    String summary(){return "新增 "+newFiles+" 张   ·   已有 "+existing+" 张   ·   失败 "+errors+" 张";}
    String result(JSONObject reply)throws Exception{
        String s=reply.getString("status");
        if(s.equals("space"))throw new Rejected("电脑剩余空间不足",Failure.STORAGE);
        if(s.equals("storage"))throw new Rejected("电脑无法写入文件",Failure.STORAGE);
        if(s.equals("type"))throw new Rejected("图片格式或文件名不支持");
        if(s.equals("hash"))throw new Rejected("文件内容校验失败",Failure.TEMPORARY);
        if(s.equals("limit"))throw new Rejected("已达到接收上限",Failure.STORAGE);
        return s;
    }
    void upload(Item it,byte[] buffer)throws Exception{
        check();update("正在核对原片",0);
        if(it.hash==null)fingerprint(it,buffer);
        String encoded=Base64.getEncoder().encodeToString(it.name.getBytes(StandardCharsets.UTF_8));
        if(encoded.length()>1500)throw new Rejected("文件名过长");
        JSONObject reply=new JSONObject(link.call("OPEN "+it.hash+" "+it.size+" "+it.modified+" "+encoded));
        String status=result(reply);
        if(status.equals("duplicate")){existing++;return;}
        if(!status.equals("ready"))throw new IOException();
        long offset=reply.getLong("offset");
        if(offset<0||offset>it.size)throw new IOException();
        sendBody(it,buffer,offset,open(it));
        check();
        if(!result(new JSONObject(link.call("SEAL"))).equals("saved"))throw new IOException();
        newFiles++;
    }
    void sendBody(Item it,byte[] buffer,long offset,InputStream source)throws Exception{
        boolean resumed=offset>0;
        try(PhotoInput in=new PhotoInput(source)){
            long skip=offset;
            while(skip>0){
                check();long n=in.skip(skip);
                if(n<=0)n=in.read(buffer,0,(int)Math.min(skip,buffer.length));
                if(n<=0||n>skip)throw new Rejected("文件已改变",Failure.TEMPORARY);
                skip-=n;
            }
            while(offset<it.size){
                check();
                int needed=(int)Math.min(it.size-offset,buffer.length),n=0;
                while(n<needed){
                    int r=in.read(buffer,n,needed-n);
                    if(r<0)throw new Rejected("文件已改变",Failure.TEMPORARY);
                    n+=r;
                }
                JSONObject ack=new JSONObject(link.send("BLOCK "+offset+" "+n,buffer,n));
                offset+=n;
                if(!result(ack).equals("ok")||ack.getLong("offset")!=offset)throw new IOException();
                if(progressUpdate!=null&&(offset%(4L*1024*1024)==0||offset==it.size))progressUpdate.accept(offset);
                int pct=(int)(offset*100/it.size);update((resumed?"断点续传":"正在发送")+" · "+pct+"%",pct);
            }
            check();
            if(in.read(buffer,0,1)!=-1)throw new Rejected("文件已改变",Failure.TEMPORARY);
        }
    }
    void start(){
        if(sending)return;
        sending=true;paused=false;awake(true);
        ui.title("无线传输",this::back);ui.state("正在连接电脑…");
        ui.gap(22);itemText=ui.text("准备发送",21,ui.INK);ui.root.addView(itemText);
        progress=new ProgressBar(ui,null,android.R.attr.progressBarStyleHorizontal);progress.setMax(100);ui.root.addView(progress);
        details=ui.text(summary(),14,ui.DIM);ui.root.addView(details);ui.gap(18);
        button("暂停传输",false,()->{paused=true;ui.state("正在保存本次进度…");});
        ui.worker.execute(()->{
            byte[] buffer=new byte[CHUNK];int retries=0;boolean online=false;
            while(!stopped&&!paused){
                try{
                    if(!online){connect();online=true;}
                    if(index==files.size()){
                        if(!result(new JSONObject(link.call("DONE"))).equals("done"))throw new IOException();
                        link.disconnect();post(()->finish(true));return;
                    }
                    try{upload(files.get(index),buffer);}
                    catch(Rejected e){errors++;lastError=e.getMessage();}
                    index++;retries=0;
                }catch(Exception e){
                    online=false;link.disconnect();
                    if(stopped||paused||++retries>3)break;
                    final int attempts=retries;
                    post(()->ui.state("连接中断，重试 "+attempts+" / 3"));
                    try{Thread.sleep(900L*attempts);}catch(InterruptedException ignored){break;}
                }
            }
            link.disconnect();post(()->finish(false));
        });
    }
    void finish(boolean done){
        sending=false;awake(false);ui.title(done?"传输结束":paused?"已暂停":"等待重新连接",this::back);
        ui.state("已处理 "+index+" / "+files.size()+" 张");
        ui.gap(22);ui.root.addView(ui.text(summary(),17,ui.INK));
        if(errors>0)ui.root.addView(ui.text("最近一次失败 · "+lastError,14,ui.GOLD));
        if(done){
            ui.root.addView(ui.text("本次连接已结束。电脑会整理收到的原片，手机文件已保留。请在电脑核对分析结果。",15,ui.DIM));
            button("返回首页",true,()->ui.home(""));
        }else{
            ui.root.addView(ui.text("保持电脑接收窗口开启，再继续传输。若会话已结束，请重新配对，选择相同目录和文件，可从已接收的部分续传。",15,ui.DIM));
            button("继续传输",true,this::start);
            button("返回首页",false,()->ui.home("请在电脑端结束接收"));
        }
    }
}
