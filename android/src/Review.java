package app.shizhen.lan;

import android.app.*;
import android.os.*;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.hardware.Camera;
import android.view.*;
import android.widget.*;
import org.json.*;
import java.util.*;
import java.util.concurrent.*;
import java.io.*;
import com.google.zxing.*;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;

@SuppressWarnings("deprecation")
public final class Review extends Activity {
    final int BG=0xff131619, SURFACE=0xff24292d, INK=0xfff5f7f7, DIM=0xffa5afba, MINT=0xff81e2c0, RED=0xffff9095, GOLD=0xffffce7b;
    final Handler main=new Handler(Looper.getMainLooper());
    final ExecutorService worker=Executors.newSingleThreadExecutor();
    final String[] marks=new String[12], initial=new String[12];
    final Bitmap[] thumbs=new Bitmap[12];
    LinearLayout root;
    TextView header,connection;
    EditText direct;
    Camera camera;
    long lastScan;
    boolean foreground,busy,linked,loadingPage;
    Link link;
    Gallery gallery;
    RestoreCenter restore;
    SendPhotos sender;
    HomeSetup setup;
    int start,total,count,selected=-1;
    // start, selected and the thumbnail arrays always refer to the same
    // published page. Only a complete P response can switch that page.
    int pendingStart,pendingSelection;
    int dp(int n){return Math.round(n*getResources().getDisplayMetrics().density);}
    LinearLayout box(int orientation){
        LinearLayout v=new LinearLayout(this);v.setOrientation(orientation);v.setGravity(Gravity.CENTER_VERTICAL);return v;
    }
    LinearLayout.LayoutParams layout(int w,int h,float wt){return new LinearLayout.LayoutParams(w,h,wt);}
    GradientDrawable bg(int color,int radius){
        GradientDrawable d=new GradientDrawable();d.setColor(color);d.setCornerRadius(dp(radius));return d;
    }
    TextView text(String title,int size,int color){
        TextView t=new TextView(this);t.setText(title);t.setTextSize(size);t.setTextColor(color);
        t.setPadding(dp(4),dp(7),dp(4),dp(7));if(size>=19)t.setTypeface(Typeface.DEFAULT_BOLD);return t;
    }
    TextView button(String name,int color,Runnable run){
        TextView b=text(name,15,color==SURFACE?INK:BG);b.setBackground(bg(color,12));
        b.setGravity(Gravity.CENTER);b.setMinHeight(dp(48));b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setOnClickListener(v->run.run());return b;
    }
    void add(LinearLayout parent,View v){
        LinearLayout.LayoutParams p=layout(0,-2,1);p.setMargins(dp(3),dp(3),dp(3),dp(3));parent.addView(v,p);
    }
    void gap(int h){root.addView(new Space(this),layout(-1,dp(h),0));}
    void toast(String s){Toast.makeText(this,s,Toast.LENGTH_SHORT).show();}
    void title(String s,Runnable back){
        root.removeAllViews();LinearLayout row=box(0);
        header=text(s,21,INK);row.addView(header,layout(0,-2,1));
        if(back!=null)row.addView(button("  返回  ",SURFACE,back));
        root.addView(row);connection=text("",13,MINT);root.addView(connection);
    }
    void state(String s){connection.setText(s);}
    public void onCreate(Bundle b){
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        getWindow().setStatusBarColor(BG);getWindow().setNavigationBarColor(BG);
        root=box(1);root.setBackgroundColor(BG);root.setGravity(Gravity.TOP);
        root.setOnApplyWindowInsetsListener((v,i)->{
            v.setPadding(dp(14)+i.getSystemWindowInsetLeft(),dp(12)+i.getSystemWindowInsetTop(),dp(14)+i.getSystemWindowInsetRight(),dp(12)+i.getSystemWindowInsetBottom());return i;});
        setContentView(root);home("");BackupJob.restore(this);
    }
    void requestScan(){
        if(checkSelfPermission("android.permission.CAMERA")!=PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{"android.permission.CAMERA"},5);
        else scan();
    }
    void home(String note){
        stopCamera();disconnect();setup=null;
        title("拾帧   /   手机选片",null);
        state(note.isEmpty()?"本地图库   ·   0.9.6-r13 测试版":note);
        ScrollView scroll=new ScrollView(this);LinearLayout view=box(1);scroll.addView(view);root.addView(scroll,layout(-1,0,1));
        view.addView(button("我的相册   /   时间轴",MINT,()->{gallery=new Gallery(this);gallery.library();}));
        view.addView(text("旅行精选、场景和收藏，离线也能看。",13,DIM));
        view.addView(button("原片恢复中心",SURFACE,()->{restore=new RestoreCenter(this,null);restore.history();}));
        view.addView(text("无线导入与选片",22,INK));
        view.addView(text("01    手机与电脑连接同一可信局域网\n\n02    电脑上打开「手机互联」，选择旅行同步、原片恢复或导入\n\n03    扫描电脑上的二维码",16,DIM));
        view.addView(new Space(this),layout(-1,dp(6),0));
        view.addView(button("扫码连接电脑",MINT,this::requestScan));
        view.addView(new Space(this),layout(-1,dp(12),0));
        view.addView(button(BackupJob.enabled(this)?"家庭备份 · 查看状态":"家庭 Wi-Fi 自动备份",SURFACE,()->{setup=new HomeSetup(this);setup.show();}));
        view.addView(text("自动备份需单独配对和授权。手机原片始终保留。",13,DIM));
        direct=new EditText(this);direct.setTextSize(14);direct.setSingleLine(true);direct.setHint("也可粘贴电脑配对串");direct.setTextColor(INK);
        direct.setInputType(0x00080081);direct.setSaveEnabled(false);view.addView(direct);
        view.addView(button("使用配对串连接",SURFACE,()->join(direct.getText().toString())));
        TextView privacy=text("隐私与开源许可",13,MINT);privacy.setGravity(Gravity.CENTER);privacy.setMinHeight(dp(46));
        privacy.setOnClickListener(v->{
            String notice="恢复原片需单独授权。手机保存恢复清单、进度与内容摘要，临时文件位于应用私有空间。恢复的原片可能含 GPS。相机仅用于本机识别二维码，不保存画面。开启家庭备份后将保存 Wi-Fi 名称、目录授权、备份记录和加密的配对信息。位置权限只用于核对 Wi-Fi 名称，不读取坐标。旅行同步可交换整本授权相册的缩略图、场景、精选和 RAW 摘要，并双向更新收藏和代表照。相册只读取主动授权的目录，并在应用内保存日期、目录索引与缩略图。移除相册可清除该副本。手机不申请全相册权限，不连接云端。配对期间的操作会写入电脑图库。使用结束后请在电脑端停止共享。\n\nZXing Core 3.5.3 · ZXing Authors\nhttps://github.com/zxing/zxing\n";
            try(InputStream in=getAssets().open("Apache-2.0.txt")){
                notice+=new Scanner(in,"UTF-8").useDelimiter("\\A").next();
            }catch(Exception ignored){}
            new AlertDialog.Builder(this).setTitle("隐私与许可").setMessage(notice).setPositiveButton("关闭",null).show();
        });view.addView(privacy);
    }
    @Override public void onRequestPermissionsResult(int code,String[] ps,int[] rs){
        super.onRequestPermissionsResult(code,ps,rs);
        if(code==71||code==72){if(setup!=null)setup.show();return;}
        if(code==5&&rs.length>0&&rs[0]==0)scan();else state("相机未获授权，可以粘贴配对串");
    }
    void stopCamera(){
        if(camera!=null){try{camera.setPreviewCallback(null);camera.stopPreview();}catch(Exception ignored){}camera.release();camera=null;}
    }
    void scan(){
        title("扫描电脑二维码",()->home(""));state("将整个二维码放在取景框内");
        SurfaceView view=new SurfaceView(this);root.addView(view,layout(-1,0,1));
        view.getHolder().addCallback(new SurfaceHolder.Callback(){
            public void surfaceCreated(SurfaceHolder holder){
                try{
                    camera=Camera.open();Camera.Parameters params=camera.getParameters();
                    Camera.Size size=null;
                    for(Camera.Size s:params.getSupportedPreviewSizes())
                        if(s.width<=1280&&(size==null||s.width>size.width))size=s;
                    if(size!=null)params.setPreviewSize(size.width,size.height);
                    if(params.getSupportedFocusModes().contains("continuous-picture"))params.setFocusMode("continuous-picture");
                    camera.setParameters(params);camera.setDisplayOrientation(90);camera.setPreviewDisplay(holder);
                    camera.setPreviewCallback((bytes,c)->{
                        if(c!=camera||bytes==null||SystemClock.elapsedRealtime()-lastScan<270)return;
                        lastScan=SystemClock.elapsedRealtime();
                        String qr;
                        try{
                            Camera.Size sz=c.getParameters().getPreviewSize();
                            LuminanceSource src=new PlanarYUVLuminanceSource(bytes,sz.width,sz.height,0,0,sz.width,sz.height,false);
                            qr=new QRCodeReader().decode(new BinaryBitmap(new HybridBinarizer(src))).getText();
                        }catch(Exception ignored){return;}
                        if(qr.startsWith("SZ5|")||qr.startsWith("SZ6|")||qr.startsWith("SZ7|")||qr.startsWith("SZ8|")||qr.startsWith("SZ9|")||qr.startsWith("SZ10|")||qr.startsWith("SZ11|")){stopCamera();join(qr);}
                        else state("请扫描拾帧电脑端的二维码");
                    });camera.startPreview();
                }catch(Exception ex){main.post(()->home("无法使用相机，请粘贴配对串"));}
            }
            public void surfaceChanged(SurfaceHolder h,int f,int w,int height){}
            public void surfaceDestroyed(SurfaceHolder holder){stopCamera();}
        });
    }
    void join(String code){
        try{link=new Link(code);}catch(Exception e){home("配对串无效，请重新扫码");return;}
        title("正在安全连接",()->home(""));state("正在验证电脑身份…");
        if(direct!=null)direct.setText("");
        if(link.restore){restore=new RestoreCenter(this,link);restore.receive();return;}
        if(link.gallery){gallery=new Gallery(this);gallery.receive(link);return;}
        if(link.home){setup=new HomeSetup(this);setup.pair(code.trim(),link);return;}
        if(link.upload){sender=new SendPhotos(this,link);sender.pair();return;}
        start=count=0;selected=-1;linked=false;load(true);
    }
    void disconnect(){
        if(restore!=null){restore.close();restore=null;}
        if(gallery!=null){gallery.close();gallery=null;}
        if(sender!=null){sender.stop();sender=null;}
        main.removeCallbacks(poll);busy=false;loadingPage=false;linked=false;
        final Link old=link;link=null;if(old!=null)new Thread(old::close).start();
        Arrays.fill(thumbs,null);Arrays.fill(marks,null);Arrays.fill(initial,null);
        start=total=count=0;selected=-1;
    }
    final Runnable poll=()->{if(foreground&&linked&&!busy&&link!=null)load(false);};
    void schedule(){main.removeCallbacks(poll);if(foreground&&linked)main.postDelayed(poll,3000);}
    String label(String v){return "keep".equals(v)?"已入选":"reject".equals(v)?"已剔除":"待复核";}
    int color(String v){return "keep".equals(v)?MINT:"reject".equals(v)?RED:GOLD;}
    String status(int i){return marks[i].isEmpty()?initial[i]:marks[i];}
    static String checkedMark(String value,boolean manual)throws IOException{
        if((manual&&value.isEmpty())||"keep".equals(value)||"reject".equals(value)||"review".equals(value))return value;
        throw new IOException("选片状态异常");
    }
    void failed(Link source){
        if(link!=source)return;
        final int offset=loadingPage?pendingStart:start;
        final int target=loadingPage?pendingSelection:selected;
        linked=false;busy=false;loadingPage=false;
        title("连接中断",()->home(""));state("未收到的操作不会自动重放");
        root.addView(text("请检查电脑端是否仍开启共享、局域网是否可达，以及系统时间是否准确。标记以重新连接后的电脑记录为准。",16,DIM));
        gap(20);root.addView(button("重新连接",MINT,()->{
            if(link==source&&!linked)requestPage(true,offset,target);
        }));gap(12);
        root.addView(button("重新扫码",SURFACE,()->home("请在电脑端重新开启共享")));
    }
    void load(boolean full){requestPage(full,start,selected);}
    void requestPage(boolean full,int offset,int target){
        if(busy||link==null||(!full&&(!linked||offset!=start)))return;
        busy=true;loadingPage=full;final Link l=link;final boolean init=!linked;
        final int knownTotal=total;
        final String[] expected=full?null:Arrays.copyOf(initial,count);
        if(full){
            pendingStart=offset;pendingSelection=target;
            state(init?"正在验证电脑身份…":"正在读取第 "+(offset/12+1)+" 页…");
        }
        worker.execute(()->{
            try{
                JSONObject hi=init?new JSONObject(l.connect()):null;
                if(init&&hi.getInt("protocol")!=5)throw new IOException();
                int length=init?hi.getInt("count"):knownTotal;
                if(length<1||length>30000||(knownTotal>0&&length!=knownTotal)||
                    offset<0||offset>=length||offset%12!=0)throw new IOException();
                JSONArray all=new JSONObject(l.call((full?"P ":"S ")+offset)).getJSONArray("items");
                int n=all.length();
                if(n!=Math.min(12,length-offset)||target < -1||target>=n||
                    (!full&&n!=expected.length))throw new IOException();
                String[] values=new String[n],base=new String[n];Bitmap[] images=new Bitmap[n];
                for(int i=0;i<n;i++){
                    JSONObject row=all.getJSONObject(i);if(row.getInt("index")!=offset+i)throw new IOException();
                    values[i]=checkedMark(row.getString("mark"),true);
                    base[i]=checkedMark(row.getString("initial"),false);
                    if(!full&&!base[i].equals(expected[i]))throw new IOException();
                    if(full&&!row.isNull("thumb")){
                        byte[] b=android.util.Base64.decode(row.getString("thumb"),0);
                        BitmapFactory.Options opts=new BitmapFactory.Options();opts.inJustDecodeBounds=true;
                        BitmapFactory.decodeByteArray(b,0,b.length,opts);
                        if(opts.outWidth>0&&opts.outWidth<=1024&&opts.outHeight>0&&opts.outHeight<=1024)
                            images[i]=BitmapFactory.decodeByteArray(b,0,b.length);
                    }
                }
                main.post(()->{
                    if(link!=l)return;
                    boolean changed=false;
                    if(full){
                        start=offset;selected=pendingSelection;
                        Arrays.fill(thumbs,null);Arrays.fill(marks,null);Arrays.fill(initial,null);
                        System.arraycopy(images,0,thumbs,0,n);
                        System.arraycopy(base,0,initial,0,n);
                    }else{
                        // Status-only updates must describe the visible page.
                        for(int i=0;i<n;i++)changed|=!values[i].equals(marks[i]);
                    }
                    System.arraycopy(values,0,marks,0,n);
                    count=n;total=length;busy=false;loadingPage=false;linked=true;
                    if(full||changed){draw();if(changed&&!full)toast("已同步电脑标记");}
                    schedule();
                });
            }catch(Exception e){l.disconnect();main.post(()->failed(l));}
        });
    }
    void change(int index,String next){
        if(!linked||selected<0||index!=start+selected)return;
        if(busy){toast("正在同步，请稍后再试");return;}
        final Link l=link;final int i=selected;final String prev=marks[i];
        if(prev.equals(next))return;
        busy=true;state("正在提交选片标记…");
        final String command="M "+index+" "+(prev.isEmpty()?"-":prev)+" "+(next.isEmpty()?"-":next);
        worker.execute(()->{
            try{
                JSONObject reply=new JSONObject(l.call(command));boolean ok=reply.getBoolean("ok");
                String value=checkedMark(reply.getString("mark"),true);
                main.post(()->{
                    if(link!=l)return;
                    busy=false;
                    if(start+i!=index){load(false);return;}
                    marks[i]=value;draw();
                    String item="第 "+(index+1)+" 张";
                    if(!ok)new AlertDialog.Builder(this).setTitle(item+"已在电脑端改标")
                        .setMessage("已保留电脑端的「"+label(status(i))+"」。请查看该照片后再选择。")
                        .setPositiveButton("知道了",null).show();
                    else if(selected==i)state("已同步到电脑   ·   "+(value.isEmpty()?"初筛":"手动")+" · "+label(status(i)));
                    else toast(item+"已同步 · "+label(status(i)));
                    schedule();
                });
            }catch(Exception e){l.disconnect();main.post(()->failed(l));}
        });
    }
    void backToGrid(){
        selected=-1;
        if(loadingPage)pendingSelection=-1;
        draw();
        if(loadingPage)state("正在读取第 "+(pendingStart/12+1)+" 页…");
    }
    void draw(){
        final int pageStart=start;
        title(selected<0?"拾帧   /   "+total+" 张":(start+selected+1)+" / "+total,()->{if(selected>=0)backToGrid();else home("已断开手机连接");});
        state(selected<0?"已连接   ·   点开照片开始选片":"缩略图   ·   "+(marks[selected].isEmpty()?"初筛":"手动")+" · "+label(status(selected)));
        if(selected<0){
            LinearLayout grid=box(1);root.addView(grid,layout(-1,0,1));
            for(int r=0;r<4;r++){
                LinearLayout row=box(0);grid.addView(row,layout(-1,0,1));
                for(int col=0;col<3;col++){
                    final int i=r*3+col;FrameLayout cell=new FrameLayout(this);
                    LinearLayout.LayoutParams lp=layout(0,-1,1);lp.setMargins(dp(3),dp(3),dp(3),dp(3));row.addView(cell,lp);
                    if(i>=count)continue;
                    cell.setBackground(bg(SURFACE,9));cell.setClipToOutline(true);
                    ImageView pic=new ImageView(this);pic.setScaleType(ImageView.ScaleType.CENTER_CROP);pic.setImageBitmap(thumbs[i]);cell.addView(pic);
                    TextView badge=text((start+i+1)+"  "+label(status(i)),11,color(status(i)));badge.setBackgroundColor(0xbb101318);
                    cell.addView(badge,new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM));
                    cell.setOnClickListener(v->{if(linked&&!loadingPage&&start==pageStart&&selected<0){selected=i;draw();}});
                }
            }
        }else{
            ImageView pic=new ImageView(this);pic.setScaleType(ImageView.ScaleType.FIT_CENTER);pic.setImageBitmap(thumbs[selected]);
            pic.setContentDescription("第 "+(start+selected+1)+" 张");root.addView(pic,layout(-1,0,1));
            root.addView(text("仅同步标记，剔除不会删除原片",12,DIM));
            LinearLayout actions=box(0);root.addView(actions);
            final int index=start+selected;
            add(actions,button("入选",MINT,()->change(index,"keep")));add(actions,button("复核",GOLD,()->change(index,"review")));
            add(actions,button("剔除",RED,()->change(index,"reject")));
            root.addView(button("恢复电脑初筛",SURFACE,()->change(index,"")));
        }
        gap(6);LinearLayout nav=box(0);root.addView(nav);
        add(nav,button(selected<0?"上一页":"上一张",SURFACE,()->move(-1)));
        if(selected<0){
            TextView page=text((start/12+1)+" / "+((total+11)/12),14,MINT);page.setGravity(Gravity.CENTER);
            page.setOnClickListener(v->{
                EditText field=new EditText(this);field.setInputType(2);field.setHint("1 – "+((total+11)/12));
                new AlertDialog.Builder(this).setTitle("跳转到页").setView(field).setNegativeButton("取消",null).setPositiveButton("跳转",(d,w)->{
                    try{int n=Integer.parseInt(field.getText().toString());
                        if(n<1||n>(total+11)/12)throw new NumberFormatException();
                        if(!busy&&linked)requestPage(true,(n-1)*12,-1);else toast("正在同步，请稍后再试");
                    }catch(NumberFormatException e){toast("请输入有效页码");}
                }).show();
            });add(nav,page);
        }
        add(nav,button(selected<0?"下一页":"下一张",SURFACE,()->move(1)));
    }
    void move(int d){
        if(busy||!linked)return;
        int dest=selected<0?start+d*12:start+selected+d;
        if(dest<0||dest>=total)return;
        int offset=dest/12*12;
        int target=selected<0?-1:dest%12;
        if(start!=offset)requestPage(true,offset,target);
        else{selected=target;draw();}
    }
    @Override protected void onActivityResult(int request,int result,android.content.Intent data){
        super.onActivityResult(request,result,data);
        if(request==RestoreCenter.PICK){if(restore!=null&&result==RESULT_OK&&data!=null)restore.confirm(data.getData());return;}
        if(request==Gallery.PICK&&result==RESULT_OK&&data!=null&&data.getData()!=null){
            if(gallery==null)gallery=new Gallery(this);
            gallery.add(data.getData());return;
        }
        if(request==HomeSetup.REAUTHORIZE){
            if(result==RESULT_OK&&data!=null&&BackupJob.enabled(this)){
                if(setup==null)setup=new HomeSetup(this);
                setup.reauthorize(data.getData());
            }
            return;
        }
        if(request==HomeSetup.PICK&&setup!=null&&result==RESULT_OK&&data!=null){setup.folder(data);return;}
        if(sender!=null&&result==RESULT_OK&&data!=null)sender.selected(request,data);
    }
    @Override public void onBackPressed(){
        if(restore!=null){restore.back();return;}
        if(gallery!=null){gallery.back();return;}
        if(setup!=null){home("");return;}
        if(sender!=null){sender.back();return;}
        if(link!=null&&linked&&selected>=0)backToGrid();
        else if(link!=null||camera!=null)home("");else super.onBackPressed();
    }
    @Override protected void onResume(){super.onResume();foreground=true;schedule();if(setup!=null)setup.resume();}
    @Override protected void onPause(){foreground=false;main.removeCallbacks(poll);if(camera!=null)home("");super.onPause();}
    @Override protected void onDestroy(){disconnect();worker.shutdownNow();super.onDestroy();}
}
