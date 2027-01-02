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
    int columns=3,gridColumns=3,storyColumns=1,lines,selected=-1,first,top;
    boolean library,cachedOnly,selectionChanged;
    final SharedPreferences preferences;
    int mode,visible,waiting;
    long revision;
    static final String[] TABS={"全部","精选","场景","收藏"};
    LinearLayout actions;
    TextView recommendation,restoreAction;
    Gallery(Review u){
        ui=u;db=new GalleryStore(u);
        preferences=u.getSharedPreferences("gallery_layout",Context.MODE_PRIVATE);
        gridColumns=preferences.getInt("grid",3);
        storyColumns=preferences.getInt("story",1);
    }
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
            if(old.journey&&album!=null&&album.linked()){
                worker.execute(()->{try{old.call("CLOSE");}catch(IOException ignored){}finally{old.close();}});
            }else new Thread(old::close).start();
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
        else if(mode<0&&album!=null)open(album.key,2);
        else library();
    }
    void library(){
        cachedOnly=false;
        int e=++epoch;mode=0;detach();album=null;selected=-1;list=null;library=true;
        ui.title("我的相册",this::back);ui.state("正在读取本机索引…");
        run(e,()->{
            db.discardIncoming();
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
        shelf.addView(ui.text("手机目录含子目录，浏览时缓存缩略图。电脑端在「手机互联」生成离线相册码，回首页扫码保存。\n双指缩放调整列数，点日期跳转月份。",14,ui.DIM));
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
            info.addView(ui.text(a.source()+"   ·   "+a.count+" 张\n已缓存 "+a.cached+" 张"+(a.pending>0?" · 待同步 "+a.pending+" 项":""),13,ui.MINT));
            card.addView(info,ui.layout(0,-2,1));card.addView(ui.button(" 管理 ",ui.SURFACE,()->manage(a)));
            card.setOnClickListener(v->open(a.key));
            LinearLayout.LayoutParams lp=ui.layout(-1,-2,0);lp.topMargin=ui.dp(9);shelf.addView(card,lp);
        }
        shelf.addView(ui.text("\n达到缓存上限时，优先清理最久未使用的缩略图。移除相册和清理缓存都不会删除原片。",13,ui.DIM));
    }
    void manage(Album a){
        AlertDialog.Builder b=new AlertDialog.Builder(ui).setTitle(a.title)
            .setMessage(a.local()?"刷新会重新检查目录。若有照片缺失或文件信息变化，将先请你确认。移除相册不会中断同目录的家庭备份。":a.linked()?"扫描同一相册的旅行同步码可合并收藏与固定的代表照。退出本册后停止在线同步。":"这是独立保存的电脑快照。重新分享相同范围可补充未缓存的缩略图。")
            .setNegativeButton("取消",null).setNeutralButton("移除相册",(d,w)->new AlertDialog.Builder(ui)
                .setTitle("移除此相册与缓存？").setMessage((a.pending>0?"将丢弃 "+a.pending+" 项尚未同步的改动。":"")+"收藏、固定与缩略图将从手机移除。保留原片、备份和电脑记录。")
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
        cachedOnly=false;mode=0;
        int e=++epoch;list=null;
        ui.title("准备离线浏览",this::library);
        ProgressBar bar=new ProgressBar(ui,null,android.R.attr.progressBarStyleHorizontal);
        bar.setMax(a.count);ui.root.addView(bar);
        ui.root.addView(ui.text("返回即可停止。已保存的缩略图会保留。",15,ui.DIM));
        ui.root.addView(ui.button("停止并返回相册",ui.SURFACE,this::library));
        run(e,()->{
            pages.evictAll();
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
                Refresh update=GalleryImages.scan(db,ui.getContentResolver(),uri,()->check(e),n->post(e,()->ui.state("已读取 "+n+" 张")));
                check(e);
                if(update.needsConfirmation())post(e,()->confirmRefresh(e,update));
                else applyRefresh(e,update);
            }catch(Exception ex){
                if(!wasOwned)release(uri.toString());
                try{db.discardIncoming();}catch(RuntimeException cleanup){ex.addSuppressed(cleanup);}
                throw ex;
            }
        });
    }
    void applyRefresh(int e,Refresh update){
        db.apply(update,()->check(e));
        if(update.needsConfirmation())memory.evictAll();
        post(e,()->open(update.key));
    }
    AlertDialog confirmRefresh(int e,Refresh update){
        ui.state("目录已读取，等待确认");
        String message="本次找到 "+update.found+" 张照片。原相册中有 "+update.missing+" 张未找到，"+
            update.changed+" 张文件信息有变或无法核实。\n\n"+
            "应用后将移除这些旧记录，包括 "+update.favorites+" 个收藏、"+update.pins+" 个固定代表和 "+
            update.tiles+" 张缓存缩略图。不会删除原片。\n\n若存储卡或目录尚未就绪，请先保留原相册。";
        Runnable keep=()->{if(!closed&&epoch==e)library();};
        return new AlertDialog.Builder(ui).setTitle(update.found==0?"未找到照片，仍要刷新？":"确认相册变化")
            .setMessage(message).setOnCancelListener(d->keep.run())
            .setNegativeButton("保留原相册",(d,w)->keep.run())
            .setPositiveButton("应用刷新",(d,w)->{
                if(closed||epoch!=e)return;
                ui.state("正在更新时间轴…");
                run(e,()->applyRefresh(e,update));
            }).show();
    }
    void receive(Link link){
        int e=++epoch;peer=link;
        run(e,()->{
            JSONObject hi=new JSONObject(link.connect());
            int n=hi.getInt("count");String key=hi.getString("snapshot"),title=hi.getString("title");
            if(hi.getInt("protocol")!=(link.journey?10:9)||n<1||n>50000||!key.matches("[\\w-]{43}")||title.length()>60)throw new IOException();
            post(e,()->{
                ui.title(link.journey?"连接旅行相册":"保存离线相册",this::library);ui.state(link.journey?"双端同步   ·   收藏与代表照":"已验证电脑   ·   只读");
                ui.root.addView(ui.text(title+"   /   "+n+" 张",21,ui.INK));
                ui.root.addView(ui.text(link.journey?"保存整本相册的缩略图、日期、格式、RAW 摘要与电脑场景精选。确认后将提交本册离线收藏和代表照改动。前台列表会自动获取电脑改动，不传原片。":"保存日期、格式、缩略图及 RAW 内容摘要，供本机匹配同一原片。请保持本页打开，返回将停止接收。断线后已缓存的照片仍可查看。\n\n总缓存限定 512 MiB，旧图可能被清理。",15,ui.DIM));
                ui.gap(12);ui.root.addView(ui.button(link.journey?"确认并同步":"保存到我的相册",ui.MINT,()->download(link,link.journey?"trip-"+key:key,title,n)));
            });
        });
    }
    JSONArray read(Link link,String command,int pos,int max,int n)throws Exception{
        JSONObject data=new JSONObject(link.call(command+" "+pos));
        JSONArray items=data.getJSONArray("items");
        if(command.equals("MOMENTS")&&pos==0)revision=data.getLong("rev");
        if(data.getInt("offset")!=pos||items.length()==0||items.length()>max||pos+items.length()>n)throw new IOException();
        return items;
    }
    static void stageSnapshot(GalleryStore db,JSONObject moment,String s,int slot)throws Exception{
        if(!s.matches("[0-9]{14}:[0-3]:[A-Z0-9]{1,8}(:[a-f0-9]{64})?"))throw new IOException();
        String[] fields=s.split(":");
        if(!fields[0].equals("00000000000000"))java.time.LocalDateTime.parse(fields[0],GalleryImages.FORMAT);
        String version=s;
        if(moment!=null&&moment.has("cacheTag")){
            Object tag=moment.get("cacheTag");
            if(!(tag instanceof String)||!((String)tag).matches("[a-zA-Z0-9_-]{43}"))throw new IOException();
            version="trip:"+tag+":"+s;
        }
        // The phone also looks up RAW previews by the digest of a local file.
        if(fields.length==4)version="raw:"+fields[3];
        String ref=moment==null?""+slot:Journey.stage(db.db(),moment,slot);
        db.stage(ref,version,fields[0],Integer.parseInt(fields[1]),fields[2]);
    }
    void download(Link link,String key,String title,int n){
        int e=++epoch;selected=-1;mode=0;ui.title(link.journey?"同步旅行相册":"保存离线相册",this::library);ui.state("正在读取日期…");
        ProgressBar bar=new ProgressBar(ui,null,android.R.attr.progressBarStyleHorizontal);
        bar.setMax(n);ui.root.addView(bar);
        ui.root.addView(ui.text("请保持本页打开。停止后可在相册查看已保存的缩略图。",15,ui.DIM));
        ui.root.addView(ui.button("停止并返回相册",ui.SURFACE,this::library));
        run(e,()->{
            // Confirmation may outlive the idle timeout. Reconnect with the same pin and peer.
            JSONObject hello=new JSONObject(link.connect());
            if(!key.equals((link.journey?"trip-":"")+hello.getString("snapshot"))||hello.getInt("count")!=n)throw new IOException();
            if(link.journey)Journey.begin(db.db());
            db.begin();
            for(int at=0;at<n;){
                check(e);
                JSONArray dates=read(link,"DATES",at,256,n);
                JSONArray data=link.journey?read(link,"MOMENTS",at,256,n):null;
                if(data!=null&&dates.length()!=data.length())throw new IOException();
                for(int j=0;j<dates.length();j++){
                    stageSnapshot(db,data==null?null:data.getJSONObject(j),dates.getString(j),at);
                    at++;
                }
            }
            check(e);db.publish(key,title);
            Journey.Edit conflict=link.journey?Journey.send(db,link::call,key,()->check(e)):null;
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
            if(!link.journey)try{link.call("CLOSE");}catch(IOException ignored){}
            post(e,()->{
                if(!link.journey)detach();
                if(conflict!=null)resolve(conflict,key,title,n);
                else open(key,link.journey?1:0);
            });
        });
    }

    void open(String key){open(key,0);}
    void open(String key,int view){open(key,view,null);}
    void open(String key,int view,String anchor){
        selectionChanged=false;
        int e=++epoch;library=false;selected=-1;first=top=0;mode=view;
        final boolean cached=cachedOnly;
        ui.title("照片",this::library);ui.state("正在加载时间轴…");
        run(e,()->{
            pages.evictAll();
            Journey.ensure(db,key);
            ArrayList<Day> groups=db.days(key,view,cached);
            for(Album a:db.albums())if(key.equals(a.key)){
                post(e,()->{album=a;days=groups;waiting=a.pending;visible=groups.isEmpty()?0:groups.get(groups.size()-1).first+groups.get(groups.size()-1).size;
                    grid();
                    if(anchor!=null&&list!=null)for(Day d:groups)if(anchor.equals(d.date)){list.setSelection(d.line);break;}});return;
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
        int e=epoch;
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
                if(e!=epoch||list==null)return;
                String key=keys[i];list.setSelection(map.get(key));
                if(digits!=8&&!key.startsWith("0000"))jump(digits+2,key);
            }).setNegativeButton("停在这里",null).show();
    }
    // Use each month's first header as the index for both jumping and fast scroll.
    static final class Months {
        final ArrayList<Integer> starts=new ArrayList<>();
        final ArrayList<String> titles=new ArrayList<>();
        final ArrayList<Integer> counts=new ArrayList<>();
        Months(ArrayList<Day> days){
            String last="";
            for(Day d:days){
                String ym=d.date.substring(0,6);
                if(!ym.equals(last)){
                    starts.add(d.line);
                    titles.add(ym.startsWith("0000")?"日期未知":ym.substring(0,4)+" 年 "+ym.substring(4)+" 月");
                    counts.add(0);
                    last=ym;
                }
                int i=counts.size()-1;
                counts.set(i,counts.get(i)+d.size);
            }
        }
        int section(int line){
            int i=Collections.binarySearch(starts,line);
            return i>=0?i:Math.max(0,-i-2);
        }
    }
    void jumpMonth(int e,Months months){
        String[] labels=new String[months.titles.size()];
        for(int i=0;i<labels.length;i++)
            labels[i]=months.titles.get(i)+"   ·   "+months.counts.get(i)+(mode==2?" 组":" 张");
        int current=months.section(list.getFirstVisiblePosition());
        new AlertDialog.Builder(ui).setTitle("跳转月份")
            .setSingleChoiceItems(labels,current,(d,i)->{
                if(e==epoch&&list!=null)list.setSelection(months.starts.get(i));
                d.dismiss();
            })
            .setNeutralButton("按年月日选择",(d,w)->{if(e==epoch)jump(4,"");})
            .setNegativeButton("取消",null).show();
    }
    void toggleCached(){
        String anchor=list==null||days.isEmpty()?null:day(list.getFirstVisiblePosition(),false).date;
        cachedOnly=!cachedOnly;
        open(album.key,mode,anchor);
    }
    void grid(){
        if(selectionChanged){open(album.key,mode);return;}
        int e=++epoch;selected=-1;library=false;
        list=null;
        ui.title(mode<0?"场景 "+(-mode):album.title,this::back);ui.header.setSingleLine();
        ui.state(album.source()+"  ·  "+visible+(mode==2?" 组":" 张")+"  ·  "+
            (waiting>0?waiting+" 项待同步":album.linked()?(peer==null?"离线":"已连接"):mode==0?"按日期浏览":"本机时间分组"));
        LinearLayout nav=ui.box(0);ui.root.addView(nav);
        for(int i=0;i<TABS.length;i++){
            int tab=i;
            ui.add(nav,ui.button(TABS[i],(mode<0?2:mode)==i?ui.MINT:ui.SURFACE,()->open(album.key,tab)));
        }
        if(album.linked()){
            if(peer!=null&&waiting==0)watch(e);
            TextView sync=ui.text(peer==null?"离线改动已保存在手机 · 回首页扫码同步":"同步收藏与代表照   ↻   获取电脑改动",13,ui.MINT);
            sync.setGravity(Gravity.CENTER);sync.setMinHeight(ui.dp(38));sync.setOnClickListener(v->sync());
            ui.root.addView(sync);
        }
        if(days.isEmpty()){
            if(cachedOnly){
                ui.root.addView(ui.text("本分类还没有已缓存的缩略图。",16,ui.DIM));
                ui.root.addView(ui.button("显示全部照片",ui.MINT,this::toggleCached));
                return;
            }
            ui.root.addView(ui.text(mode==3?"暂无收藏，点开照片后轻触「收藏」。":mode==1?"暂无精选，在场景里选择一张照片并设为代表。":"暂无照片，可在相册管理中刷新。",16,ui.DIM));return;
        }
        boolean story=mode==1||mode==2;
        columns=story?storyColumns:gridColumns;
        lines=0;
        for(Day d:days){d.line=lines;lines+=1+(d.size+columns-1)/columns;}
        LinearLayout toolbar=ui.box(0);ui.root.addView(toolbar);
        Months months=new Months(days);
        dateLabel=ui.button("跳转月份",ui.SURFACE,()->jumpMonth(e,months));
        dateLabel.setTextSize(13);dateLabel.setSingleLine();
        toolbar.addView(dateLabel,ui.layout(0,-2,1));
        TextView cached=ui.button(cachedOnly?" ✓ 仅缓存 ":" 仅缓存 ",cachedOnly?ui.MINT:ui.SURFACE,this::toggleCached);
        cached.setTextSize(13);toolbar.addView(cached);
        if(album.local()&&mode==0&&!cachedOnly){
            TextView download=ui.button(" 缓存本册 ",ui.SURFACE,()->prepare(album));
            download.setTextSize(13);toolbar.addView(download);
        }
        toolbar.addView(ui.button(" "+columns+" 列 ",ui.MINT,()->
            resize(columns==(story?2:4)?(story?1:2):columns+1,list.getFirstVisiblePosition(),0)));
        list=new ZoomGrid(e);list.setDivider(null);list.setCacheColorHint(0);list.setVerticalScrollBarEnabled(true);
        list.setAdapter(new Timeline(e,months));list.setFastScrollEnabled(true);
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
        ui.root.addView(list,ui.layout(-1,0,1));list.setSelectionFromTop(Math.min(first,lines-1),top);
    }
    int rowHeight(int width,int count){
        return count==1?Math.min(ui.dp(252),width*2/3):width/count;
    }
    void resize(int target,int row,int y){resize(target,row,y,0,-1f);}
    void resize(int target,int row,int y,int col,float focusY){
        boolean story=mode==1||mode==2;
        target=story?Math.max(1,Math.min(2,target)):Math.max(2,Math.min(4,target));
        if(columns==target||row<0||row>=lines)return;
        Day d=day(row,false);
        int offset=(row-d.line-1)*columns;
        if(offset>=0&&focusY>=0){
            // Keep the tile under the fingers in the focal row, including
            // the partially filled last row of a day and the cover layout.
            offset=Math.min(d.size-1,offset+col);
            int width=list.getWidth();
            float fraction=(focusY-y)/Math.max(1,rowHeight(width,columns));
            y=Math.round(focusY-fraction*rowHeight(width,target));
        }
        if(story)storyColumns=target;else gridColumns=target;
        preferences.edit().putInt(story?"story":"grid",target).apply();
        first=top=0;
        grid();
        // grid recomputes Day.line for the new density.
        list.setSelectionFromTop(d.line+(offset<0?0:1+offset/columns),y);
    }
    // Wait until all fingers lift to rebuild the list. Cancel the first
    // touch so that Android cannot also open a tile after a pinch.
    final class ZoomGrid extends ListView {
        final int version;
        final ScaleGestureDetector pinch;
        boolean multi;
        int anchor,offset,column;
        float ratio,focusY;
        ZoomGrid(int e){
            super(ui);version=e;
            pinch=new ScaleGestureDetector(ui,new ScaleGestureDetector.SimpleOnScaleGestureListener(){
                @Override public boolean onScaleBegin(ScaleGestureDetector d){
                    anchor=pointToPosition((int)d.getFocusX(),(int)d.getFocusY());
                    View child=getChildAt(anchor-getFirstVisiblePosition());
                    if(child==null||getWidth()<=0){anchor=-1;return false;}
                    offset=child.getTop();
                    column=Math.min(columns-1,Math.max(0,(int)(columns*d.getFocusX()/getWidth())));
                    focusY=d.getFocusY();
                    return true;
                }
                @Override public boolean onScale(ScaleGestureDetector d){
                    ratio*=d.getScaleFactor();
                    return true;
                }
            });
            pinch.setQuickScaleEnabled(false);
        }
        @Override public boolean dispatchTouchEvent(MotionEvent event){
            int action=event.getActionMasked();
            if(action==MotionEvent.ACTION_DOWN){multi=false;ratio=1;anchor=-1;}
            if(action==MotionEvent.ACTION_POINTER_DOWN&&!multi){
                multi=true;
                MotionEvent stop=MotionEvent.obtain(event);
                stop.setAction(MotionEvent.ACTION_CANCEL);
                super.dispatchTouchEvent(stop);
                stop.recycle();
            }
            pinch.onTouchEvent(event);
            if(!multi)return super.dispatchTouchEvent(event);
            if(action==MotionEvent.ACTION_UP&&epoch==version&&anchor>=0){
                if(ratio>1.18f)resize(columns-1,anchor,offset,column,focusY);
                else if(ratio<0.84f)resize(columns+1,anchor,offset,column,focusY);
            }
            return true;
        }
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
    class Timeline extends BaseAdapter implements SectionIndexer {
        final int e;
        final Months months;
        Timeline(int version,Months index){e=version;months=index;}
        public Object[] getSections(){return months.titles.toArray();}
        public int getPositionForSection(int index){
            return months.starts.get(Math.max(0,Math.min(index,months.starts.size()-1)));
        }
        public int getSectionForPosition(int position){return months.section(position);}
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
                    TextView badge=ui.text("",columns==1?14:11,ui.INK);badge.setGravity(columns==1?Gravity.START:Gravity.CENTER);
                    if(columns==1)badge.setPadding(ui.dp(12),ui.dp(8),ui.dp(12),ui.dp(8));
                    badge.setBackgroundColor(0xc0131619);slot.addView(badge,new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM));
                    row.addView(slot,lp);
                }
            }
            int w=parent.getWidth()>0?parent.getWidth():ui.getResources().getDisplayMetrics().widthPixels-ui.dp(28);
            row.setLayoutParams(new AbsListView.LayoutParams(-1,rowHeight(w,columns)));
            for(int i=0;i<columns;i++){
                int index=d.first+(p-d.line-1)*columns+i;
                FrameLayout slot=(FrameLayout)row.getChildAt(i);
                if(index>=d.first+d.size){slot.setVisibility(View.INVISIBLE);retire(slot);continue;}
                slot.setVisibility(View.VISIBLE);
                if(slot.getTag() instanceof Request&&((Request)slot.getTag()).pos==index)continue;
                retire(slot);slot.setContentDescription("照片 "+(index+1));
                ImageView pic=(ImageView)slot.getChildAt(1);pic.setImageDrawable(null);
                TextView status=(TextView)slot.getChildAt(0);status.setText("·");
                slot.getChildAt(2).setVisibility(View.GONE);
                slot.setOnClickListener(v->{
                    if(mode==2){
                        run(e,()->{int scene=item(e,album.key,index).scene;post(e,()->open(album.key,-scene));});
                        return;
                    }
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
    Photo item(int e,String key,int pos){
        // UI epochs cancel obsolete work. The underlying page survives
        // ordinary swipes and density changes within the same data set.
        check(e);
        if(!key.equals(pageAlbum)){pages.evictAll();pageAlbum=key;}
        int start=pos/PAGE*PAGE;
        ArrayList<Photo> batch=pages.get(start);
        if(batch==null){batch=db.page(key,start,mode,cachedOnly);pages.put(start,batch);}
        return batch.get(pos-start);
    }
    void bind(int e,int pos,boolean detail,FrameLayout slot,ImageView pic,TextView status){
        Album a=album;
        final boolean allowLocal=a.local()&&!cachedOnly;
        Request request=new Request(pos);slot.setTag(request);
        run(e,()->{
            if(request.stale)return;
            Photo p=item(e,a.key,pos);
            Bitmap b=memory.get(p.id);
            if(b==null){
                b=GalleryImages.decode(db.read(p.id));
                if(request.stale)return;
                if(b==null&&allowLocal){
                    check(e);
                    b=thumbnail(p);
                    check(e);
                    if(request.stale)return;
                    if(b!=null&&ui.getFilesDir().getUsableSpace()>64L*1024*1024)db.write(p.id,GalleryImages.compress(b));
                }
                if(b!=null)memory.put(p.id,b);
            }
            final Bitmap image=b;
            post(e,()->{
                if(request.stale||request!=slot.getTag())return;
                pic.setImageBitmap(image);
                status.setText(image!=null?"":a.local()?p.ext+"\n无法预览":p.ext+"\n未缓存");
                if(!detail){
                    TextView badge=(TextView)slot.getChildAt(2);
                    String message=(p.favorite?"♥  ":"")+(mode==2?"场景 "+p.scene+" · "+p.members+" 张":
                        !p.canPin?"待核验":p.pinned?"已固定":p.pick?(mode==1?Journey.REASONS[p.reason]:"精选"):"");
                    if(columns==1&&mode==1)message="场景 "+p.scene+"   ·   "+message;
                    badge.setText(message);badge.setVisibility(message.isEmpty()?View.GONE:View.VISIBLE);
                }else{
                    recommendation.setText("场景 "+p.scene+"   ·   "+(!p.canPin?"请在电脑核验原片后重新同步":
                        p.pinned?"手动固定代表照":p.pick?Journey.REASONS[p.reason]:"未选为代表照"));
                    if(a.linked())bindRestore(e,a,p,false);
                    actions.removeAllViews();
                    ui.add(actions,ui.button(p.favorite?"取消收藏":"♡ 收藏",p.favorite?ui.GOLD:ui.SURFACE,()->change(p,false,pos)));
                    if(p.canPin)ui.add(actions,ui.button(p.pinned?"解除固定":"设为代表",p.pinned?ui.MINT:ui.SURFACE,()->change(p,true,pos)));
                    ui.add(actions,ui.button("同组 "+p.members+" 张",ui.SURFACE,()->open(a.key,-p.scene)));
                    String source=new String[]{"无日期","拍摄时间","文件名推测","修改时间"}[p.kind];
                    ui.state(pretty(p.stamp)+(p.kind==0?"":"  "+p.stamp.substring(8,10)+":"+p.stamp.substring(10,12))+"   ·   "+source);
                    String prefix=p.ext+"  ·  "+a.source()+"  ·  ";
                    caption.setText(prefix+(image==null?(a.local()?"请检查授权或导入电脑快照":"请重新扫码补图"):"离线缩略图"));
                    if(allowLocal){
                        caption.setTextColor(ui.MINT);
                        caption.setMinHeight(ui.dp(44));
                        caption.setGravity(Gravity.CENTER);
                        caption.setText(prefix+"点击加载高清预览");
                        caption.setOnClickListener(v->{
                            if(epoch!=e)return;
                            caption.setEnabled(false);
                            caption.setText(prefix+"读取已授权文件…");
                            run(e,()->{
                                Bitmap full;
                                try{full=GalleryImages.load(ui.getContentResolver(),Uri.parse(p.ref),1920);}
                                catch(IOException|RuntimeException ignored){full=null;}
                                final Bitmap rendered=full;
                                post(e,()->{
                                    if(rendered==null){
                                        caption.setText(prefix+"加载失败，点击重试");
                                        caption.setEnabled(true);
                                    }else{
                                        status.setText("");
                                        pic.setImageBitmap(rendered);
                                        pan(pic,0,0);
                                        caption.setTextColor(ui.DIM);
                                        caption.setText(prefix+"本机预览 "+rendered.getWidth()+" × "+rendered.getHeight());
                                    }
                                });
                            });
                        });
                    }
                }
            });
        });
    }
    void bindRestore(int e,Album album,Photo photo,boolean add){
        if(closed||epoch!=e)return;
        TextView action=restoreAction;
        action.setEnabled(false);
        RestoreCenter.lane.execute(()->{
            if(!add&&(closed||epoch!=e))return;
            try(RestoreFiles files=new RestoreFiles(ui)){
                if(add){
                    String date=pretty(photo.stamp);
                    if(photo.kind!=0)date+=" "+photo.stamp.substring(8,10)+":"+photo.stamp.substring(10,12)+":"+photo.stamp.substring(12,14);
                    files.request(photo.ref,album.title+" · "+date+" · 场景 "+photo.scene+" · "+photo.ext);
                }
                RestoreFiles.Wanted request=files.wanted(photo.ref);
                post(e,()->{
                    if(action!=restoreAction)return;
                    action.setText(request==null?"加入原片恢复清单   ＋":"已加入恢复清单   ·   撤回");
                    action.setEnabled(true);
                    action.setOnClickListener(v->{
                        if(request==null)bindRestore(e,album,photo,true);
                        else RestoreCenter.confirmWithdraw(ui,request,()->bindRestore(e,album,photo,false));
                    });
                    if(add)ui.toast("已加入恢复清单，请在电脑单独授权原片");
                });
            }catch(Exception ex){
                post(e,()->{
                    action.setText("无法读取清单 · 重试");
                    action.setEnabled(true);
                    action.setOnClickListener(v->bindRestore(e,album,photo,false));
                });
            }
        });
    }
    TextView caption;
    void detail(int pos){
        if(selectionChanged){open(album.key,mode);return;}
        if(pos<0||pos>=visible)return;
        int e=++epoch;
        if(selected>=0){
            Day d=day(pos,true);first=d.line+1+(pos-d.first)/columns;top=0;
        }
        selected=pos;list=null;
        ui.title((pos+1)+"  /  "+visible,this::grid);
        FrameLayout box=new FrameLayout(ui);
        TextView status=ui.text("载入中…",16,ui.DIM);status.setGravity(Gravity.CENTER);box.addView(status);
        ImageView pic=new ImageView(ui);pic.setScaleType(ImageView.ScaleType.FIT_CENTER);box.addView(pic);
        ui.root.addView(box,ui.layout(-1,0,1));
        recommendation=ui.text("",16,ui.MINT);ui.root.addView(recommendation);
        actions=ui.box(0);ui.root.addView(actions);
        if(album.linked()){
            restoreAction=ui.text("正在读取恢复清单…",14,ui.MINT);
            restoreAction.setGravity(Gravity.CENTER);restoreAction.setMinHeight(ui.dp(40));ui.root.addView(restoreAction);
        }
        caption=ui.text("左右滑动切换，双指缩放",13,ui.DIM);ui.root.addView(caption);
        LinearLayout nav=ui.box(0);ui.root.addView(nav);
        ui.add(nav,ui.button("上一张",ui.SURFACE,()->detail(pos-1)));
        ui.add(nav,ui.button("返回列表",ui.MINT,this::grid));
        ui.add(nav,ui.button("下一张",ui.SURFACE,()->detail(pos+1)));
        zoom(box,pic,pos);bind(e,pos,true,box,pic,status);
    }
    // Poll only while this album grid is visible. The backup service owns no
    // gallery connection and does not wake the device for travel changes.
    void watch(int e){
        ui.main.postDelayed(()->{
            if(closed||epoch!=e||peer==null)return;
            if(!ui.foreground){watch(e);return;}
            Link link=peer;
            Album a=album;
            worker.execute(()->{
                try{
                    if(epoch!=e)return;
                    JSONObject delta;
                    try{delta=new JSONObject(link.call("CHANGES "+revision));}
                    catch(IOException stale){
                        if(!a.key.equals("trip-"+new JSONObject(link.connect()).getString("snapshot")))throw new IOException();
                        delta=new JSONObject(link.call("CHANGES "+revision));
                    }
                    check(e);
                    if(delta.getBoolean("refresh")){post(e,this::sync);return;}
                    boolean changed=Journey.changes(db,a.key,delta.getJSONArray("items"));
                    if(changed)pages.evictAll();
                    revision=delta.getLong("rev");
                    post(e,()->{
                        if(changed){
                            ui.toast("已同步电脑改动");
                            int row=list==null?0:list.getFirstVisiblePosition();
                            open(a.key,mode);first=row;
                        }else watch(e);
                    });
                }catch(CancellationException ignored){}
                catch(Exception ex){post(e,()->{detach();grid();});}
            });
        },4000);
    }
    void sync(){
        if(peer==null){ui.toast("请从首页扫描电脑的旅行同步码");return;}
        download(peer,album.key,album.title,album.count);
    }
    void resolve(Journey.Edit edit,String key,String title,int count){
        int e=epoch;
        ui.title("同步待确认",this::library);
        selected=-1;
        ui.state("两端记录均已保留");
        String action=edit.field.equals("P")?(edit.val==1?"设为代表":"解除固定"):(edit.val==1?"收藏":"取消收藏");
        String which=edit.slot<0?"原片已更换或不在本次共享范围内":pretty(edit.stamp)+" · 场景 "+edit.scene+" · 第 "+(edit.slot+1)+" 张";
        String reason=edit.blocked?"原片尚未通过电脑核验。选「稍后处理」保留手机选择，核验后重新同步。":
            edit.slot<0?"这条改动不会应用到其他照片。选「稍后处理」保留改动，确认电脑共享范围后再同步。":edit.regrouped()?"电脑分组已改变。":"电脑已有新选择。";
        ui.root.addView(ui.text(which+"\n手机选择了「"+action+"」。"+reason,16,ui.INK));
        if(edit.slot>=0&&!edit.regrouped()&&!edit.blocked){
            LinearLayout row=ui.box(0);ui.root.addView(row,ui.layout(-1,0,1));
            for(int i=0;i<2;i++){
                boolean mobile=i==0;
                int slot=mobile?edit.slot:edit.other;
                LinearLayout panel=ui.box(1);row.addView(panel,ui.layout(0,-1,1));
                ImageView pic=new ImageView(ui);pic.setScaleType(ImageView.ScaleType.FIT_CENTER);
                panel.addView(pic,ui.layout(-1,0,1));
                String choice=edit.field.equals("F")?(mobile?edit.val==1:slot>=0)?"收藏":"不收藏":
                    (mobile?edit.val==1:slot>=0)?"第 "+(slot+1)+" 张":"自动精选";
                panel.addView(ui.text((mobile?"手机":"电脑")+" · "+choice,13,ui.MINT));
                if(slot>=0&&slot<count)run(e,()->{
                    Bitmap b=GalleryImages.decode(db.read(db.tileId(key,slot)));
                    post(e,()->pic.setImageBitmap(b));
                });
            }
        }
        if(edit.slot>=0&&!edit.blocked)ui.root.addView(ui.button("使用手机选择",ui.MINT,()->run(e,()->{
            db.db().execSQL("UPDATE edits SET expected=?,cluster=? WHERE album=? AND ref=? AND field=?",
                new Object[]{edit.current,edit.currentCluster,key,edit.ref,edit.field});
            post(e,()->download(peer,key,title,count));
        })));
        ui.gap(10);
        ui.root.addView(ui.button(edit.slot<0?"放弃这条旧改动":"保留电脑结果",ui.SURFACE,()->run(e,()->{
            db.db().execSQL(Journey.REMOVE,new Object[]{key,edit.ref,edit.field});
            post(e,()->download(peer,key,title,count));
        })));
        ui.gap(10);ui.root.addView(ui.button("稍后处理",ui.SURFACE,()->open(key)));
    }
    void change(Photo photo,boolean pin,int pos){
        int e=epoch;Album a=album;Link link=peer;
        actions.removeAllViews();
        // Returning or swiping before the worker responds must not reuse stale
        // row counts after an item is removed from a filtered timeline.
        selectionChanged=(mode==3&&!pin)||(mode==1&&pin);
        // Persist the tap even if the user immediately backs out or loses Wi-Fi.
        worker.execute(()->{
            try{
                pages.evictAll();
                if(!Journey.edit(db,a,photo,pin)){
                    post(e,()->{ui.toast("照片状态已变化，请重新选择");open(a.key,mode);});
                    return;
                }
                boolean offline=false;
                Journey.Edit conflict=null;
                if(a.linked()&&link!=null&&!closed){
                    try{
                        if(!a.key.equals("trip-"+new JSONObject(link.connect()).getString("snapshot")))throw new IOException();
                        conflict=Journey.send(db,link::call,a.key,()->{});
                    }catch(Exception ex){offline=true;}
                }
                final boolean lost=offline;
                final Journey.Edit pending=conflict;
                int count=Journey.pending(db.db(),a.key).size();
                post(e,()->{
                    waiting=count;
                    if(lost)detach();
                    if(pending!=null){resolve(pending,a.key,a.title,a.count);return;}
                    ui.toast(count>0?"已保存在手机，重新扫码后同步":a.linked()?"已同步到电脑":"已保存在本机");
                    detail(pos);
                });
            }catch(Exception ex){post(e,()->{ui.toast("未能保存，请检查可用空间");detail(pos);});}
        });
    }
    void zoom(FrameLayout box,ImageView image,int pos){
        class Scale extends ScaleGestureDetector.SimpleOnScaleGestureListener {
            float factor;
            public boolean onScale(ScaleGestureDetector d){
                factor=d.getScaleFactor();return true;
            }
        }
        Scale scale=new Scale();
        ScaleGestureDetector pinch=new ScaleGestureDetector(ui,scale);
        GestureDetector gesture=new GestureDetector(ui,new GestureDetector.SimpleOnGestureListener(){
            public boolean onDown(MotionEvent ev){return true;}
            public boolean onDoubleTap(MotionEvent ev){
                zoomAt(image,image.getScaleX()>1?1:2,ev.getX(),ev.getY());return true;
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
        box.setOnTouchListener(new View.OnTouchListener(){
            boolean multi;
            float lastX,lastY;
            public boolean onTouch(View v,MotionEvent event){
                int action=event.getActionMasked();
                if(action==MotionEvent.ACTION_DOWN)multi=false;
                if(action==MotionEvent.ACTION_POINTER_DOWN&&!multi){
                    multi=true;
                    MotionEvent stop=MotionEvent.obtain(event);
                    stop.setAction(MotionEvent.ACTION_CANCEL);
                    gesture.onTouchEvent(stop);
                    stop.recycle();
                }
                scale.factor=1;
                pinch.onTouchEvent(event);
                // Lifting a finger after pinching back to 1x must not turn
                // the remaining pointer's motion into a page swipe.
                if(!multi){gesture.onTouchEvent(event);return true;}
                // Parallel fingers may never trigger onScale. Track their
                // center separately and re-anchor when pointers change.
                float x=0,y=0;
                int count=0;
                for(int i=0;i<event.getPointerCount();i++){
                    if(action==MotionEvent.ACTION_POINTER_UP&&event.getActionIndex()==i)continue;
                    x+=event.getX(i);y+=event.getY(i);count++;
                }
                if(count<2)return true;
                x/=count;y/=count;
                if(action==MotionEvent.ACTION_MOVE){
                    float s=Math.max(1,Math.min(5,image.getScaleX()*scale.factor));
                    zoomAt(image,s,lastX,lastY,x-lastX,y-lastY);
                }
                lastX=x;lastY=y;
                return true;
            }
        });
    }
    void zoomAt(ImageView image,float scale,float x,float y){
        zoomAt(image,scale,x,y,0,0);
    }
    void zoomAt(ImageView image,float scale,float x,float y,float moveX,float moveY){
        float ratio=scale/image.getScaleX();
        float dx=(1-ratio)*(x-image.getWidth()/2f-image.getTranslationX());
        float dy=(1-ratio)*(y-image.getHeight()/2f-image.getTranslationY());
        image.setScaleX(scale);image.setScaleY(scale);
        pan(image,dx+moveX,dy+moveY);
    }
    void pan(ImageView image,float x,float y){
        // FIT_CENTER adds letterboxing. Never pan farther than the actual bitmap.
        float width=image.getWidth(),height=image.getHeight();
        if(image.getDrawable()!=null){
            float iw=image.getDrawable().getIntrinsicWidth(),ih=image.getDrawable().getIntrinsicHeight();
            if(iw>0&&ih>0){
                float fit=Math.min(width/iw,height/ih);
                width=iw*fit;height=ih*fit;
            }
        }
        float w=Math.max(0,(image.getScaleX()*width-image.getWidth())/2);
        float h=Math.max(0,(image.getScaleY()*height-image.getHeight())/2);
        image.setTranslationX(Math.max(-w,Math.min(w,image.getTranslationX()+x)));
        image.setTranslationY(Math.max(-h,Math.min(h,image.getTranslationY()+y)));
    }
}
