package app.shizhen.lan;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.net.Uri;
import android.os.*;
import android.provider.DocumentsContract;
import android.util.LruCache;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;
import static app.shizhen.lan.GalleryStore.*;

// Only the foreground album screen owns this worker, never a JobScheduler task.
final class Gallery {
    static final int PICK=91;
    final Review ui;
    final GalleryStore db;
    final ExecutorService worker=Executors.newSingleThreadExecutor();
    final LruCache<Long,Bitmap> memory=new LruCache<Long,Bitmap>((int)Math.min(24L<<20,Runtime.getRuntime().maxMemory()/8)){
        protected int sizeOf(Long id,Bitmap b){return b.getAllocationByteCount();}
    };
    volatile int epoch;
    volatile boolean closed;
    Link peer;
    Album album;
    ArrayList<Day> days;
    ListView list;
    TextView dateLabel;
    int columns=3,lines,selected=-1,first,top;
    boolean library;
    Gallery(Review u){ui=u;db=new GalleryStore(u);}
    static SharedPreferences grants(Context c){return c.getSharedPreferences("gallery_grants",Context.MODE_PRIVATE);}
    static boolean owns(Context c,String key){return grants(c).contains(key);}
    void release(String key){
        if(!key.startsWith("content:"))return;
        grants(ui).edit().remove(key).apply();
        if(!key.equals(BackupJob.prefs(ui).getString("tree",""))){
            try{ui.getContentResolver().releasePersistableUriPermission(Uri.parse(key),Intent.FLAG_GRANT_READ_URI_PERMISSION);}
            catch(Exception ignored){}
        }
    }
    void detach(){
        if(peer!=null){
            Link old=peer;peer=null;if(ui.link==old)ui.link=null;
            new Thread(old::close).start();
        }
    }
    void close(){
        closed=true;epoch++;detach();memory.evictAll();
        worker.execute(db::close);worker.shutdown();
    }
    void check(int e){if(closed||epoch!=e)throw new CancellationException();}
    void post(int e,Runnable r){ui.main.post(()->{if(!closed&&epoch==e)r.run();});}
    interface Work{void run()throws Exception;}
    void run(int e,Work task){
        worker.execute(()->{
            try{check(e);task.run();}
            catch(CancellationException ignored){}
            catch(Exception ex){
                post(e,()->{
                    detach();ui.title("相册未能完成",this::library);
                    ui.state("已保存的内容仍可浏览");
                    String note=ex instanceof SecurityException?"请重新选择手机文件夹并授予读取权限。":
                        ex instanceof android.database.sqlite.SQLiteFullException?"手机存储空间不足，请先释放空间。":
                        ex instanceof IOException&&ex.getMessage()!=null&&ex.getMessage().matches("^[\\u4e00-\\u9fff].*")?ex.getMessage():
                        "请检查可用空间、文件夹权限或电脑共享。重新生成相同范围的相册码可补齐缺图。";
                    ui.root.addView(ui.text(note,15,ui.DIM));
                    ui.root.addView(ui.button("查看我的相册",ui.MINT,this::library));
                });
            }
        });
    }
    void back(){
        if(library)ui.home("");
        else if(selected>=0)grid();
        else library();
    }
    void library(){
        int e=++epoch;detach();album=null;selected=-1;list=null;library=true;
        ui.title("我的相册",this::back);ui.state("正在读取本机索引…");
        run(e,()->{
            ArrayList<Album> all=db.albums();long bytes=db.bytes();
            post(e,()->shelf(all,bytes));
        });
    }
    String usage(long bytes){return String.format(Locale.ROOT,"%.1f / 512 MiB",bytes/1048576.0);}
    void shelf(ArrayList<Album> all,long bytes){
        ui.state(all.size()+" 本   ·   离线缩略图 "+usage(bytes));
        LinearLayout actions=ui.box(0);ui.root.addView(actions);
        ui.add(actions,ui.button("添加手机目录",ui.MINT,()->{
            Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            try{ui.startActivityForResult(i,PICK);}catch(ActivityNotFoundException ex){ui.toast("系统文件选择器不可用");}
        }));
        ui.add(actions,ui.button("清理缩略图",ui.SURFACE,()->new AlertDialog.Builder(ui)
            .setTitle("清理全部缩略图？").setMessage("保留相册日期、手机原片和备份记录。电脑相册需重新扫码才能补图。")
            .setNegativeButton("取消",null).setPositiveButton("清理",(d,w)->{
                int e=++epoch;run(e,()->{db.clear();memory.evictAll();post(e,this::library);});
            }).show()));
        ScrollView scroll=new ScrollView(ui);LinearLayout shelf=ui.box(1);
        scroll.addView(shelf);ui.root.addView(scroll,ui.layout(-1,0,1));
        if(all.isEmpty())shelf.addView(ui.text("\n从一次旅行开始",23,ui.INK));
        shelf.addView(ui.text("手机目录含子目录，浏览时缓存缩略图。电脑端在「手机互联」生成离线相册码，回首页扫码保存。",14,ui.DIM));
        for(Album a:all){
            LinearLayout card=ui.box(0);card.setBackground(ui.bg(ui.SURFACE,16));int pad=ui.dp(9);card.setPadding(pad,pad,pad,pad);
            if(a.cached>0){
                ImageView cover=new ImageView(ui);
                cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
                cover.setBackground(ui.bg(ui.BG,10));cover.setClipToOutline(true);
                LinearLayout.LayoutParams lp=ui.layout(ui.dp(65),ui.dp(76),0);lp.rightMargin=ui.dp(8);
                card.addView(cover,lp);
                int e=epoch;
                run(e,()->{
                    Bitmap original=GalleryImages.decode(db.cover(a.key));
                    if(original!=null){
                        Bitmap tile=android.media.ThumbnailUtils.extractThumbnail(original,144,168);
                        post(e,()->cover.setImageBitmap(tile));
                    }
                });
            }
            LinearLayout info=ui.box(1);
            TextView name=ui.text(a.title,19,ui.INK);name.setMaxLines(2);info.addView(name);
            info.addView(ui.text(a.source()+"   ·   "+a.count+" 张\n已缓存 "+a.cached+" 张",13,ui.MINT));
            card.addView(info,ui.layout(0,-2,1));card.addView(ui.button(" 管理 ",ui.SURFACE,()->manage(a)));
            card.setOnClickListener(v->open(a.key));
            LinearLayout.LayoutParams lp=ui.layout(-1,-2,0);lp.topMargin=ui.dp(9);shelf.addView(card,lp);
        }
        shelf.addView(ui.text("\n达到缓存上限时，优先清理最久未使用的缩略图。移除相册和清理缓存都不会删除原片。",13,ui.DIM));
    }
    void manage(Album a){
        AlertDialog.Builder b=new AlertDialog.Builder(ui).setTitle(a.title)
            .setMessage(a.local()?"刷新将重新检查已授权目录。移除相册不会中断同目录的家庭备份。":"这是独立保存的电脑快照。重新分享相同范围可补充未缓存的缩略图。")
            .setNegativeButton("取消",null).setNeutralButton("移除相册",(d,w)->new AlertDialog.Builder(ui)
                .setTitle("移除此相册与缓存？").setMessage("仅从拾帧手机相册移除，原片和备份保留。")
                .setNegativeButton("取消",null).setPositiveButton("移除",(q,j)->{
                    int e=++epoch;run(e,()->{db.remove(a.key);memory.evictAll();post(e,()->{release(a.key);library();});});
                }).show());
        if(a.local())b.setPositiveButton("刷新目录",(d,w)->add(Uri.parse(a.key)));
        b.show();
    }
    Bitmap thumbnail(Photo p){
        Uri uri=Uri.parse(p.ref);
        try{
            Bitmap tile=GalleryImages.load(ui.getContentResolver(),uri,448);
            if(tile!=null)return tile;
        }catch(IOException|RuntimeException ignored){}
        // Some cameras store only sensor data. Reuse an authorized desktop rendering
        // only after reading and matching the entire local file. No network lookup.
        if(!db.hasRaw(p.ext))return null;
        try{
            String digest=GalleryImages.fingerprint(ui.getContentResolver(),uri);
            if(digest!=null)return GalleryImages.decode(db.rawTile(digest));
        }catch(IOException|SecurityException ignored){}
        return null;
    }
    void prepare(Album a){
        new AlertDialog.Builder(ui).setTitle("缓存本册缩略图？")
            .setMessage("将读取本册尚未缓存的照片，系统文件提供方可能会下载原片。共用 512 MiB 上限，最久未使用的缩略图可能被清理。")
            .setNegativeButton("取消",null).setPositiveButton("开始缓存",(d,w)->cacheAlbum(a)).show();
    }
    void cacheAlbum(Album a){
        int e=++epoch;list=null;
        ui.title("准备离线浏览",this::library);
        ProgressBar bar=new ProgressBar(ui,null,android.R.attr.progressBarStyleHorizontal);
        bar.setMax(a.count);ui.root.addView(bar);
        ui.root.addView(ui.text("返回即可停止。已保存的缩略图会保留。",15,ui.DIM));
        ui.root.addView(ui.button("停止并返回相册",ui.SURFACE,this::library));
        run(e,()->{
            long added=0;
            for(int i=0;i<a.count;i++){
                check(e);
                if(i%10==0){
                    int n=i;
                    post(e,()->{ui.state("正在检查   "+n+" / "+a.count);bar.setProgress(n);});
                }
                Photo p=item(e,a.key,i);
                if(db.cached(p.id))continue;
                if(ui.getFilesDir().getUsableSpace()<64L*1024*1024)throw new IOException("手机空间不足，请先释放空间");
                Bitmap tile=thumbnail(p);
                if(tile==null)continue;
                byte[] bytes=GalleryImages.compress(tile);
                if(bytes==null)continue;
                check(e);
                added+=bytes.length;
                if(added>LIMIT)break;
                db.write(p.id,bytes);
            }
            for(Album result:db.albums())if(result.key.equals(a.key)){
                post(e,()->{
                    ui.toast("已缓存 "+result.cached+" / "+result.count+" 张");
                    library();
                });return;
            }
        });
    }
    void add(Uri uri){
        int e=++epoch;library=false;
        ui.title("索引手机目录",this::library);ui.state("正在整理拍摄时间…");
        ui.root.addView(ui.text("仅在本机建立索引，返回可取消。",15,ui.DIM));
        boolean wasOwned=owns(ui,uri.toString());
        run(e,()->{
            try{
                ui.getContentResolver().takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION);
                grants(ui).edit().putBoolean(uri.toString(),true).apply();
                GalleryImages.scan(db,ui.getContentResolver(),uri,()->check(e),n->post(e,()->ui.state("已读取 "+n+" 张")));
                post(e,()->open(uri.toString()));
            }catch(Exception ex){
                if(!wasOwned)release(uri.toString());
                throw ex;
            }
        });
    }
    void receive(Link link){
        int e=++epoch;peer=link;
        run(e,()->{
            JSONObject hi=new JSONObject(link.connect());
            int n=hi.getInt("count");String key=hi.getString("snapshot"),title=hi.getString("title");
            if(hi.getInt("protocol")!=9||n<1||n>50000||!key.matches("[\\w-]{43}")||title.length()>60)throw new IOException();
            post(e,()->{
                ui.title("保存离线相册",this::library);ui.state("已验证电脑   ·   只读");
                ui.root.addView(ui.text(title+"   /   "+n+" 张",21,ui.INK));
                ui.root.addView(ui.text("保存日期、格式、缩略图及 RAW 内容摘要，供本机匹配同一原片。请保持本页打开，返回将停止接收。断线后已缓存的照片仍可查看。\n\n总缓存限定 512 MiB，旧图可能被清理。",15,ui.DIM));
                ui.gap(12);ui.root.addView(ui.button("保存到我的相册",ui.MINT,()->download(link,key,title,n)));
            });
        });
    }
    JSONArray read(Link link,String command,int pos,int max,int n)throws Exception{
        JSONObject data=new JSONObject(link.call(command+" "+pos));
        JSONArray items=data.getJSONArray("items");
        if(data.getInt("offset")!=pos||items.length()==0||items.length()>max||pos+items.length()>n)throw new IOException();
        return items;
    }
    void download(Link link,String key,String title,int n){
        int e=++epoch;ui.title("保存离线相册",this::library);ui.state("正在读取日期…");
        ProgressBar bar=new ProgressBar(ui,null,android.R.attr.progressBarStyleHorizontal);
        bar.setMax(n);ui.root.addView(bar);
        ui.root.addView(ui.text("请保持本页打开。停止后可在相册查看已保存的缩略图。",15,ui.DIM));
        ui.root.addView(ui.button("停止并返回相册",ui.SURFACE,this::library));
        run(e,()->{
            // Confirmation may outlive the idle timeout. Reconnect with the same pin and peer.
            if(!key.equals(new JSONObject(link.connect()).getString("snapshot")))throw new IOException();
            db.begin();
            for(int at=0;at<n;){
                check(e);
                JSONArray dates=read(link,"DATES",at,256,n);
                for(int j=0;j<dates.length();j++){
                    String s=dates.getString(j);
                    if(!s.matches("[0-9]{14}:[0-3]:[A-Z0-9]{1,8}(:[a-f0-9]{64})?"))throw new IOException();
                    String[] fields=s.split(":");
                    if(!fields[0].equals("00000000000000"))java.time.LocalDateTime.parse(fields[0],GalleryImages.FORMAT);
                    db.stage(""+at++,fields.length==4?"raw:"+fields[3]:s,fields[0],Integer.parseInt(fields[1]),fields[2]);
                }
            }
            check(e);db.publish(key,title);
            memory.evictAll();
            long received=0;
            for(int at=0;at<n;){
                check(e);
                if(db.cached(db.tileId(key,at))){at++;continue;}
                if(ui.getFilesDir().getUsableSpace()<64L*1024*1024)throw new IOException("手机可用空间不足，请释放空间后重试");
                JSONArray tiles=read(link,"TILES",at,12,n);
                for(int j=0;j<tiles.length();j++,at++){
                    check(e);
                    if(tiles.isNull(j))continue;
                    byte[] bytes=Base64.getDecoder().decode(tiles.getString(j));
                    long id=db.tileId(key,at);
                    if(db.cached(id)||GalleryImages.decode(bytes)==null)continue;
                    received+=bytes.length;
                    if(received>LIMIT)throw new IOException("本次缓存达到上限，请缩小电脑共享范围");
                    db.write(id,bytes);
                }
                final int done=at;
                post(e,()->{ui.state("缩略图   "+done+" / "+n);bar.setProgress(done);});
            }
            try{link.call("CLOSE");}catch(IOException ignored){}
            post(e,()->{detach();open(key);});
        });
    }

    void open(String key){
        int e=++epoch;library=false;selected=-1;first=top=0;
        ui.title("照片",this::library);ui.state("正在加载时间轴…");
        run(e,()->{
            ArrayList<Day> groups=db.days(key);
            for(Album a:db.albums())if(key.equals(a.key)){
                post(e,()->{album=a;days=groups;grid();});return;
            }
            post(e,this::library);
        });
    }
    String pretty(String d){
        if(d.startsWith("0000"))return "日期未知";
        return d.substring(0,4)+"年"+d.substring(4,6)+"月"+d.substring(6,8)+"日";
    }
    Day day(int n,boolean position){
        int lo=0,hi=days.size();
        while(lo+1<hi){
            int mid=(lo+hi)/2;Day d=days.get(mid);
            if((position?d.first:d.line)<=n)lo=mid;else hi=mid;
        }
        return days.get(lo);
    }
    void jump(int digits,String prefix){
        LinkedHashMap<String,Integer> map=new LinkedHashMap<>();
        for(Day d:days)if(d.date.startsWith(prefix)){
            String part=d.date.substring(0,digits);
            if(!map.containsKey(part))map.put(part,d.line);
        }
        String[] keys=map.keySet().toArray(new String[0]),names=new String[keys.length];
        for(int i=0;i<keys.length;i++){
            String k=keys[i];
            names[i]=k.startsWith("0000")?"日期未知":digits==4?k+" 年":digits==6?k.substring(4)+" 月":k.substring(6)+" 日";
        }
        new AlertDialog.Builder(ui).setTitle(digits==4?"跳转到年份":digits==6?prefix+" 年":prefix.substring(0,4)+" 年 "+prefix.substring(4)+" 月")
            .setItems(names,(d,i)->{
                String key=keys[i];list.setSelection(map.get(key));
                if(digits!=8&&!key.startsWith("0000"))jump(digits+2,key);
            }).setNegativeButton("停在这里",null).show();
    }
    void grid(){
        int e=++epoch;selected=-1;library=false;
        ui.title(album.title,this::library);ui.header.setSingleLine();
        ui.state(album.source()+"   ·   "+album.count+" 张   ·   "+(album.local()?"按需读取":"已缓存 "+album.cached+" 张"));
        if(days.isEmpty()){
            ui.root.addView(ui.text("这个目录里没有支持的照片。可在相册管理中刷新。",16,ui.DIM));return;
        }
        lines=0;
        for(Day d:days){d.line=lines;lines+=1+(d.size+columns-1)/columns;}
        LinearLayout toolbar=ui.box(0);ui.root.addView(toolbar);
        dateLabel=ui.button("跳转日期",ui.SURFACE,()->jump(4,""));
        dateLabel.setTextSize(14);
        toolbar.addView(dateLabel,ui.layout(0,-2,1));
        if(album.local())toolbar.addView(ui.button(" 缓存本册 ",ui.SURFACE,()->prepare(album)));
        toolbar.addView(ui.button("  "+columns+" 列  ",ui.MINT,()->{
            Day d=day(list.getFirstVisiblePosition(),false);
            int offset=Math.max(0,list.getFirstVisiblePosition()-d.line-1)*columns;
            columns=columns==3?4:columns==4?2:3;
            first=top=0;grid();list.setSelection(d.line+(offset==0?0:1+offset/columns));
        }));
        list=new ListView(ui);list.setDivider(null);list.setCacheColorHint(0);list.setVerticalScrollBarEnabled(true);
        list.setFastScrollEnabled(true);list.setAdapter(new Timeline(e));
        list.setRecyclerListener(v->{
            if(v instanceof LinearLayout){
                LinearLayout row=(LinearLayout)v;
                for(int i=0;i<row.getChildCount();i++)retire(row.getChildAt(i));
            }
        });
        list.setOnScrollListener(new AbsListView.OnScrollListener(){
            int last=-1;
            public void onScrollStateChanged(AbsListView v,int state){}
            public void onScroll(AbsListView v,int start,int shown,int count){
                if(epoch!=e||count==0)return;
                Day d=day(start,false);
                if(last!=d.line){dateLabel.setText(pretty(d.date)+"   ▾");last=d.line;}
            }
        });
        ui.root.addView(list,ui.layout(-1,0,1));list.setSelectionFromTop(first,top);
    }
    // Avoid opening a long queue of off-screen original files during fast scrolling.
    static class Request {
        final int pos;
        volatile boolean stale;
        Request(int index){pos=index;}
    }
    void retire(View v){
        if(v.getTag() instanceof Request)((Request)v.getTag()).stale=true;
        v.setTag(null);
    }
    class Timeline extends BaseAdapter {
        final int e;
        Timeline(int version){e=version;}
        public int getCount(){return lines;}
        public Day getItem(int p){return day(p,false);}
        public long getItemId(int p){return p;}
        public int getViewTypeCount(){return 2;}
        public int getItemViewType(int p){return p==getItem(p).line?0:1;}
        public boolean isEnabled(int p){return false;}
        public boolean areAllItemsEnabled(){return false;}
        public View getView(int p,View recycled,ViewGroup parent){
            Day d=getItem(p);
            if(p==d.line){
                TextView t=recycled==null?ui.text("",14,ui.INK):(TextView)recycled;
                t.setText(pretty(d.date)+"     ·     "+d.size+" 张");t.setMinHeight(ui.dp(42));return t;
            }
            LinearLayout row=(LinearLayout)recycled;
            if(row==null){
                row=ui.box(0);
                for(int i=0;i<columns;i++){
                    FrameLayout slot=new FrameLayout(ui);
                    LinearLayout.LayoutParams lp=ui.layout(0,-1,1);
                    int gap=ui.dp(1);lp.setMargins(gap,gap,gap,gap);
                    slot.setBackground(ui.bg(ui.SURFACE,5));slot.setClipToOutline(true);
                    TextView label=ui.text("",12,ui.DIM);label.setGravity(Gravity.CENTER);slot.addView(label);
                    ImageView pic=new ImageView(ui);pic.setScaleType(ImageView.ScaleType.CENTER_CROP);slot.addView(pic);
                    row.addView(slot,lp);
                }
            }
            int w=parent.getWidth()>0?parent.getWidth():ui.getResources().getDisplayMetrics().widthPixels-ui.dp(28);
            row.setLayoutParams(new AbsListView.LayoutParams(-1,w/columns));
            for(int i=0;i<columns;i++){
                int index=d.first+(p-d.line-1)*columns+i;
                FrameLayout slot=(FrameLayout)row.getChildAt(i);
                if(index>=d.first+d.size){slot.setVisibility(View.INVISIBLE);retire(slot);continue;}
                slot.setVisibility(View.VISIBLE);
                if(slot.getTag() instanceof Request&&((Request)slot.getTag()).pos==index)continue;
                retire(slot);slot.setContentDescription("照片 "+(index+1));
                ImageView pic=(ImageView)slot.getChildAt(1);pic.setImageDrawable(null);
                TextView status=(TextView)slot.getChildAt(0);status.setText("·");
                slot.setOnClickListener(v->{
                    first=list.getFirstVisiblePosition();top=list.getChildAt(0)==null?0:list.getChildAt(0).getTop();
                    detail(index);
                });
                bind(e,index,false,slot,pic,status);
            }
            return row;
        }
    }
    final LruCache<Integer,ArrayList<Photo>> pages=new LruCache<>(6);
    String pageAlbum;
    int pageEpoch;
    Photo item(int e,String key,int pos){
        if(pageEpoch!=e||!key.equals(pageAlbum)){pages.evictAll();pageAlbum=key;pageEpoch=e;}
        int start=pos/PAGE*PAGE;
        ArrayList<Photo> batch=pages.get(start);
        if(batch==null){batch=db.page(key,start);pages.put(start,batch);}
        return batch.get(pos-start);
    }
    void bind(int e,int pos,boolean detail,FrameLayout slot,ImageView pic,TextView status){
        Album a=album;
        Request request=new Request(pos);slot.setTag(request);
        run(e,()->{
            if(request.stale)return;
            Photo p=item(e,a.key,pos);
            Bitmap b=memory.get(p.id);
            if(b==null){
                b=GalleryImages.decode(db.read(p.id));
                if(request.stale)return;
                if(b==null&&a.local()){
                    b=thumbnail(p);
                    check(e);
                    if(request.stale)return;
                    if(b!=null&&ui.getFilesDir().getUsableSpace()>64L*1024*1024)db.write(p.id,GalleryImages.compress(b));
                }
                if(b!=null)memory.put(p.id,b);
            }
            boolean large=false;
            if(detail&&a.local()){
                try{
                    Bitmap preview=GalleryImages.load(ui.getContentResolver(),Uri.parse(p.ref),1600);
                    if(preview!=null){b=preview;large=true;}
                }catch(IOException|RuntimeException ignored){}
            }
            final Bitmap image=b;final boolean preview=large;
            post(e,()->{
                if(request.stale||request!=slot.getTag())return;
                pic.setImageBitmap(image);
                status.setText(image!=null?"":a.local()?p.ext+"\n无法预览":p.ext+"\n未缓存");
                if(detail){
                    String source=new String[]{"无日期","拍摄时间","文件名推测","修改时间"}[p.kind];
                    ui.state(pretty(p.stamp)+(p.kind==0?"":"  "+p.stamp.substring(8,10)+":"+p.stamp.substring(10,12))+"   ·   "+source);
                    caption.setText(p.ext+"    /    "+a.source()+"    /    "+(image==null?(a.local()?"请检查授权或导入电脑快照":"请重新扫码补图"):preview?"本机预览":"离线缩略图"));
                }
            });
        });
    }
    TextView caption;
    void detail(int pos){
        if(pos<0||pos>=album.count)return;
        int e=++epoch;
        if(selected>=0){
            Day d=day(pos,true);first=d.line+1+(pos-d.first)/columns;top=0;
        }
        selected=pos;list=null;
        ui.title((pos+1)+"  /  "+album.count,this::grid);
        FrameLayout box=new FrameLayout(ui);
        TextView status=ui.text("载入中…",16,ui.DIM);status.setGravity(Gravity.CENTER);box.addView(status);
        ImageView pic=new ImageView(ui);pic.setScaleType(ImageView.ScaleType.FIT_CENTER);box.addView(pic);
        ui.root.addView(box,ui.layout(-1,0,1));
        caption=ui.text("左右滑动切换，双指缩放",14,ui.DIM);ui.root.addView(caption);
        LinearLayout nav=ui.box(0);ui.root.addView(nav);
        ui.add(nav,ui.button("上一张",ui.SURFACE,()->detail(pos-1)));
        ui.add(nav,ui.button("时间轴",ui.MINT,this::grid));
        ui.add(nav,ui.button("下一张",ui.SURFACE,()->detail(pos+1)));
        zoom(box,pic,pos);bind(e,pos,true,box,pic,status);
    }
    void zoom(FrameLayout box,ImageView image,int pos){
        ScaleGestureDetector pinch=new ScaleGestureDetector(ui,new ScaleGestureDetector.SimpleOnScaleGestureListener(){
            public boolean onScale(ScaleGestureDetector d){
                float s=Math.max(1,Math.min(5,image.getScaleX()*d.getScaleFactor()));
                image.setScaleX(s);image.setScaleY(s);pan(image,0,0);return true;
            }
        });
        GestureDetector gesture=new GestureDetector(ui,new GestureDetector.SimpleOnGestureListener(){
            public boolean onDown(MotionEvent ev){return true;}
            public boolean onDoubleTap(MotionEvent ev){
                float s=image.getScaleX()>1?1:2;image.setScaleX(s);image.setScaleY(s);pan(image,0,0);return true;
            }
            public boolean onScroll(MotionEvent a,MotionEvent b,float x,float y){
                if(!pinch.isInProgress())pan(image,-x,-y);
                return true;
            }
            public boolean onFling(MotionEvent a,MotionEvent b,float x,float y){
                if(a!=null&&image.getScaleX()==1&&Math.abs(x)>Math.abs(y)&&Math.abs(a.getX()-b.getX())>ui.dp(50))
                    detail(pos+(x<0?1:-1));
                return true;
            }
        });
        pinch.setQuickScaleEnabled(false);
        box.setOnTouchListener((v,event)->{pinch.onTouchEvent(event);gesture.onTouchEvent(event);return true;});
    }
    void pan(View image,float x,float y){
        float w=(image.getScaleX()-1)*image.getWidth()/2,h=(image.getScaleY()-1)*image.getHeight()/2;
        image.setTranslationX(Math.max(-w,Math.min(w,image.getTranslationX()+x)));
        image.setTranslationY(Math.max(-h,Math.min(h,image.getTranslationY()+y)));
    }
}
