package app.shizhen.lan;

import android.app.AlertDialog;
import android.content.*;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.SystemClock;
import android.provider.DocumentsContract;
import android.util.LruCache;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;
import static app.shizhen.lan.RestoreFiles.*;

// Foreground-only download lane. The long-lived backup job never sees an
// original-read capability. Reconnection after process death needs a fresh QR.
final class RestoreCenter {
    static final int PICK=93;
    static final ExecutorService lane=Executors.newSingleThreadExecutor();
    final Review ui;
    final Link link;
    final ArrayList<Item> items=new ArrayList<>();
    final ArrayList<Item> visible=new ArrayList<>();
    String query="";
    final LruCache<Integer,Bitmap> previews=new LruCache<>(16);
    volatile boolean closed,paused,busy;
    boolean backup;
    boolean showingRequests;
    int historyScreen;
    Uri tree;
    TextView summary,progressLabel;
    ProgressBar progress;
    long lastUpdate;
    int selected;
    long total;
    RestoreCenter(Review u,Link l){ui=u;link=l;}
    void post(Runnable task){ui.main.post(()->{if(!closed&&ui.restore==this)task.run();});}
    void check(){if(paused||closed)throw new Paused();}
    void awake(boolean yes){
        if(yes)ui.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else ui.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }
    void close(){
        closed=paused=true;awake(false);
        if(link!=null){
            if(ui.link==link)ui.link=null;
            if(busy)new Thread(link::close).start();
            else lane.execute(()->{
                try{
                    try{link.call("CLOSE");return;}catch(IOException idle){connect();}
                    link.call("CLOSE");
                }catch(Exception ignored){}finally{link.close();}
            });
        }
    }
    void back(){
        if(busy){pause();return;}
        if(showingRequests){history();return;}
        ui.home("");
    }
    void pause(){
        if(paused)return;
        paused=true;ui.state("正在保存进度…");
        new Thread(link::disconnect).start();
    }
    void history(){
        showingRequests=false;
        int screen=++historyScreen;
        ui.title("原片恢复中心",this::back);
        ui.state("仅接收单独授权的原片");
        ui.root.addView(ui.text("电脑「手机互联 → 恢复原片到手机」生成恢复码。中断后重新授权同一批原片，即可匹配进度。",15,ui.DIM));
        LinearLayout tools=ui.box(0);ui.root.addView(tools);
        ui.add(tools,ui.button("扫描原片恢复码",ui.MINT,()->{ui.home("");ui.requestScan();}));
        TextView manage=ui.button("待授权清单",ui.SURFACE,()->requests(0));
        ui.add(tools,manage);
        ui.root.addView(ui.text("最近任务",19,ui.INK));
        ScrollView scroll=new ScrollView(ui);TextView list=ui.text("读取中…",14,ui.DIM);
        scroll.addView(list);ui.root.addView(scroll,ui.layout(-1,0,1));
        ui.root.addView(ui.button("清空全部待恢复项目和断点",ui.SURFACE,()->new AlertDialog.Builder(ui)
            .setTitle("清空全部待恢复项目和断点？").setMessage("所有待授权项和未完成任务都会移除，下次从头下载。若只想撤回一项，请返回「待授权清单」。已恢复的文件、照片库和备份记录不受影响。")
            .setNegativeButton("取消",null).setPositiveButton("清除",(d,w)->lane.execute(()->{
                try(RestoreFiles files=new RestoreFiles(ui)){files.discard();post(this::history);}
                catch(Exception ex){post(()->ui.toast("无法清理，请检查存储"));}}
            )).show()));
        lane.execute(()->{
            try(RestoreFiles files=new RestoreFiles(ui)){
                String s=files.history();int count=files.wantedCount();
                post(()->{if(screen==historyScreen){list.setText(s);manage.setText("待授权清单 · "+count);}});
            }
            catch(Exception ex){post(()->list.setText("无法读取，请检查可用空间"));}
        });
    }
    static AlertDialog confirmWithdraw(Review ui,Wanted item,Runnable refresh){
        return new AlertDialog.Builder(ui).setTitle("撤回这条恢复请求？")
            .setMessage(item.label+"\n添加于 "+item.added()+"\n\n只移除此项。保留断点和原片，已有的未完成下载仍可按内容续传。")
            .setNegativeButton("取消",null).setPositiveButton("撤回",(d,w)->lane.execute(()->{
                try(RestoreFiles files=new RestoreFiles(ui)){
                    boolean removed=files.withdraw(item);
                    ui.main.post(()->{
                        if(ui.isDestroyed())return;
                        ui.toast(removed?"已撤回，断点保留":"清单已变化，请重新核对");
                        refresh.run();
                    });
                }catch(Exception ex){ui.main.post(()->ui.toast("撤回失败，请检查存储"));}
            })).show();
    }
    void requests(int page){
        showingRequests=true;
        int screen=++historyScreen;
        ui.title("待授权清单",this::back);ui.state("正在读取…");
        lane.execute(()->{
            try(RestoreFiles files=new RestoreFiles(ui)){
                Requests data=new Requests(files,page);
                post(()->{if(screen==historyScreen)showRequests(data,screen);});
            }catch(Exception ex){post(()->{if(screen==historyScreen)ui.state("无法读取，请检查存储");});}
        });
    }
    void showRequests(Requests data,int screen){
        if(data.count==0){
            ui.state("暂无待授权的照片");
            ui.root.addView(ui.text("打开旅行相册中的单张照片，点「加入原片恢复清单」。",15,ui.DIM));
            return;
        }
        ui.state("共 "+data.count+" 项  ·  第 "+(data.page+1)+" / "+(data.last+1)+" 页");
        ui.root.addView(ui.text("原片更换或未授权时，请求会保留在这里。撤回单项不会清除下载断点。",14,ui.DIM));
        ScrollView scroll=new ScrollView(ui);
        LinearLayout list=ui.box(1);scroll.addView(list);ui.root.addView(scroll,ui.layout(-1,0,1));
        for(Wanted item:data.entries){
            LinearLayout row=ui.box(0),info=ui.box(1);
            info.addView(ui.text(item.label,15,ui.INK));
            info.addView(ui.text("添加于 "+item.added(),12,ui.DIM));
            row.addView(info,ui.layout(0,-2,1));
            row.addView(ui.button("撤回",ui.SURFACE,()->confirmWithdraw(ui,item,()->{
                if(!closed&&ui.restore==this&&historyScreen==screen)requests(data.page);
            })),ui.layout(ui.dp(64),-2,0));
            list.addView(row);
        }
        if(data.last>0){
            LinearLayout pages=ui.box(0);ui.root.addView(pages);
            if(data.page>0)ui.add(pages,ui.button("上一页",ui.SURFACE,()->requests(data.page-1)));
            if(data.page<data.last)ui.add(pages,ui.button("下一页",ui.SURFACE,()->requests(data.page+1)));
        }
    }
    JSONObject connect()throws Exception{
        JSONObject hi=new JSONObject(link.connect());
        if(hi.getInt("protocol")!=11||hi.getInt("chunk")!=SendPhotos.CHUNK||
            hi.getInt("count")<1||hi.getInt("count")>50000)throw new IOException();
        return hi;
    }
    void receive(){
        ui.title("原片恢复中心",this::back);ui.state("正在获取授权清单…");
        lane.execute(()->{
            try(RestoreFiles files=new RestoreFiles(ui)){
                JSONObject hi=connect();backup=hi.getBoolean("backup");int count=hi.getInt("count");
                Set<String> pending=files.keys(PENDING),wanted=files.keys("SELECT ref FROM wanted");
                Map<String,Long> checkpoints=files.checkpoints();
                for(int offset=0;offset<count;){
                    check();
                    JSONObject r=new JSONObject(link.call("LIST "+offset));
                    JSONArray page=r.getJSONArray("items");
                    if(r.getInt("offset")!=offset||page.length()==0||page.length()>128||offset+page.length()>count)throw new IOException();
                    for(int j=0;j<page.length();j++){
                        Item it=new Item(page.getJSONObject(j),offset++);
                        items.add(it);
                    }
                    int done=offset;post(()->ui.state("检查可恢复文件   "+done+" / "+count));
                }
                prepare(items,pending,wanted,checkpoints);
                post(()->choose(""));
            }catch(Exception ex){post(()->ui.home("清单读取失败，请检查电脑共享并重新授权"));}
        });
    }
    static void prepare(List<Item> items,Set<String> pending,Set<String> wanted,Map<String,Long> checkpoints){
        for(Item it:items){
            it.saved=checkpoints.getOrDefault(it.hash,0L);
            it.requested=!it.ref.isEmpty()&&wanted.contains(it.ref);
            if(pending.contains(it.hash))it.result="待恢复";
        }
        selectPending(items);
    }
    // Requests identify photos. A partial download identifies bytes and may
    // match several paths, including a later page of the authorized list.
    static void selectPending(List<Item> rows){
        Set<String> covered=new HashSet<>();
        for(Item it:rows){
            it.selected=it.valid()&&it.requested;
            if(it.selected)covered.add(it.hash);
        }
        for(Item it:rows){
            if(!it.selected&&it.valid()&&(it.saved>0||it.result.startsWith("失败")||it.result.startsWith("待")))
                it.selected=covered.add(it.hash);
        }
    }
    static void clearFinished(List<Item> items,Set<String> completed){
        if(completed.isEmpty())return;
        for(Item it:items)if(completed.contains(it.hash)){
            it.saved=0;
            if(it.result.equals("待恢复"))it.result="";
        }
    }
    void update(){
        selected=0;total=0;
        for(Item it:visible)if(it.selected){selected++;total+=it.size;}
        showCount();
    }
    void showCount(){
        summary.setText(visible.isEmpty()?"没有匹配的照片，请修改搜索条件":
            "本次恢复 "+selected+" / "+visible.size()+" 张   ·   "+size(total));
    }
    void filter(ListView list,Rows rows){
        RestoreSearch.Query search=new RestoreSearch.Query(query);
        visible.clear();
        for(Item it:items)if(search.matches(it.index))visible.add(it);
        update();rows.notifyDataSetChanged();list.setSelection(0);
    }
    void choose(String note){
        awake(false);busy=false;paused=false;
        ui.title("原片恢复中心",this::back);
        ui.state(note.isEmpty()?(backup?"家庭备份记录":"电脑相册")+"   ·   仅限此次授权":note);
        LinearLayout tools=ui.box(0);ui.root.addView(tools);
        ListView list=new ListView(ui);Rows rows=new Rows();list.setAdapter(rows);list.setDividerHeight(ui.dp(1));
        EditText input=new EditText(ui);
        input.setSingleLine();input.setTextColor(ui.INK);input.setHintTextColor(ui.DIM);input.setTextSize(14);
        input.setBackground(ui.bg(ui.SURFACE,10));input.setPadding(ui.dp(12),0,ui.dp(6),0);
        input.setHint(backup?"文件名、格式，如 IMG RAW":"文件名、日期或格式，如 2025-05 RAW");
        input.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(96)});
        input.setText(query);input.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        LinearLayout bar=ui.box(0);
        bar.addView(input,ui.layout(0,ui.dp(45),1));
        TextView clear=ui.text(" 清除 ",14,ui.MINT);
        clear.setOnClickListener(v->input.setText(""));bar.addView(clear);
        ui.root.addView(bar,ui.root.getChildCount()-1);
        input.addTextChangedListener(new android.text.TextWatcher(){
            public void beforeTextChanged(CharSequence s,int start,int count,int after){}
            public void onTextChanged(CharSequence s,int start,int before,int count){}
            public void afterTextChanged(android.text.Editable s){
                query=s.toString();filter(list,rows);
            }
        });
        ui.add(tools,ui.button("全选结果",ui.SURFACE,()->{for(Item it:visible)it.selected=it.valid();update();rows.notifyDataSetChanged();}));
        ui.add(tools,ui.button("取消全选",ui.SURFACE,()->{for(Item it:visible)it.selected=false;update();rows.notifyDataSetChanged();}));
        ui.add(tools,ui.button("待恢复",ui.SURFACE,()->{
            selectPending(visible);
            update();rows.notifyDataSetChanged();
        }));
        ui.root.addView(list,ui.layout(-1,0,1));
        summary=ui.text("",15,ui.MINT);ui.root.addView(summary);filter(list,rows);
        ui.root.addView(ui.button(tree==null?"选择保存位置":"恢复所选原片",ui.MINT,()->{
            if(selected==0){ui.toast("请先勾选原片");return;}
            if(tree==null)pick();else confirm(tree);
        }));
    }
    static final class Preview extends ImageView {
        volatile int slot;
        Preview(Context c){super(c);}
    }
    class Rows extends BaseAdapter {
        public int getCount(){return visible.size();}
        public Item getItem(int pos){return visible.get(pos);}
        public long getItemId(int pos){return getItem(pos).slot;}
        public View getView(int pos,View recycled,ViewGroup parent){
            Item it=getItem(pos);
            LinearLayout row=(LinearLayout)recycled;
            if(row==null){
                row=ui.box(0);
                Preview image=new Preview(ui);image.setScaleType(ImageView.ScaleType.CENTER_CROP);
                image.setBackground(ui.bg(ui.SURFACE,9));image.setClipToOutline(true);
                row.addView(image,ui.layout(ui.dp(55),ui.dp(55),0));
                row.addView(ui.text("",14,ui.INK),ui.layout(0,-2,1));
                TextView tick=ui.text("",17,ui.MINT);tick.setGravity(Gravity.CENTER);row.addView(tick,ui.layout(ui.dp(38),-2,0));
            }
            Preview image=(Preview)row.getChildAt(0);
            image.setVisibility(backup?View.GONE:View.VISIBLE);
            final int slot=it.slot;
            image.slot=slot;image.setImageBitmap(previews.get(slot));
            if(!backup&&previews.get(slot)==null){
                lane.execute(()->{
                    if(closed||busy||image.slot!=slot||previews.get(slot)!=null)return;
                    try{
                        String encoded=new JSONObject(link.call("TILE "+slot)).getString("tile");
                        Bitmap b=GalleryImages.decode(Base64.getDecoder().decode(encoded));
                        if(b!=null){previews.put(slot,b);post(()->{if(image.slot==slot)image.setImageBitmap(b);});}
                    }catch(Exception ignored){}
                });
            }
            String status=!it.valid()?"不可用或超出上限":it.result.startsWith("失败")?it.result:
                it.saved>0?(it.requested?"已加入清单 · ":"")+"可续传 "+size(it.saved):it.requested?"已加入清单":it.result;
            TextView label=(TextView)row.getChildAt(1),tick=(TextView)row.getChildAt(2);
            label.setText(it.name+"\n"+size(it.size)+(status.isEmpty()?"":" · "+status));
            label.setTextColor(it.valid()?ui.INK:ui.DIM);
            tick.setText(!it.valid()?"—":it.selected?"✓":"○");
            row.setOnClickListener(v->{
                if(!it.valid())return;
                it.selected=!it.selected;tick.setText(it.selected?"✓":"○");
                selected+=it.selected?1:-1;total+=it.selected?it.size:-it.size;showCount();
            });
            return row;
        }
    }
    void pick(){
        Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        intent.putExtra(Intent.EXTRA_LOCAL_ONLY,true);
        try{ui.startActivityForResult(intent,PICK);}catch(Exception ex){ui.toast("系统文件选择器不可用");}
    }
    void confirm(Uri target){
        if(target==null||!AUTH.equals(target.getAuthority())){ui.toast("请选择本机存储或 SD 卡");return;}
        tree=target;
        String dest=DocumentsContract.getTreeDocumentId(tree)+(reserved(ui,tree)?"":"/"+DIR);
        new AlertDialog.Builder(ui).setTitle("恢复 "+selected+" 张原片？")
            .setMessage((query.trim().isEmpty()?"":"仅恢复当前搜索结果中的勾选项\n")+"总计 "+size(total)+"\n目标  "+dest+"\n\n仅添加副本，重复内容跳过，同名不同内容自动编号。原片可能保留 GPS 等拍摄信息。恢复目录独立于自动备份。请留出额外一张原片的临时空间。")
            .setPositiveButton("开始恢复",(d,w)->start()).setNeutralButton("换目录",(d,w)->pick()).setNegativeButton("取消",null).show();
    }
    void start(){
        if(busy||closed||tree==null)return;
        ArrayList<Item> batch=new ArrayList<>();
        for(Item it:visible)if(it.selected)batch.add(it);
        if(batch.isEmpty())return;
        busy=true;paused=false;awake(true);
        ui.title("正在恢复原片",this::pause);ui.state("准备写入位置…");
        progressLabel=ui.text("",16,ui.INK);ui.root.addView(progressLabel);
        progress=new ProgressBar(ui,null,android.R.attr.progressBarStyleHorizontal);
        progress.setMax(1000);ui.root.addView(progress);
        ui.root.addView(ui.text("请保持此页打开。暂停和断网保留下载进度，校验完成后才发布原片。",14,ui.DIM));
        ui.root.addView(ui.button("暂停恢复",ui.SURFACE,this::pause));
        lane.execute(()->transfer(batch));
    }
    void track(Item it,int index,int count,long bytes,String phase){
        long now=SystemClock.elapsedRealtime();
        if(now-lastUpdate<120&&bytes>0&&bytes<it.size)return;
        lastUpdate=now;
        post(()->{
            ui.state("第 "+index+" / "+count+" 张   ·   "+phase);
            progressLabel.setText(it.name+"\n"+size(bytes)+" / "+size(it.size));
            progress.setProgress((int)(bytes*1000/it.size));
        });
    }
    void transfer(ArrayList<Item> batch){
        int added=0,skipped=0,errors=0,resumes=0;
        Set<String> completed=new HashSet<>();
        String stop="";
        try(RestoreFiles files=new RestoreFiles(ui)){
            files.db.beginTransaction();
            try{
                for(Item it:batch){check();files.save(it,"pending","等待恢复");it.result="待恢复";}
                files.db.setTransactionSuccessful();
            }finally{files.db.endTransaction();}
            Destination dest=new Destination(ui,tree,this::check);
            check();if(connect().getInt("count")!=items.size())throw new IOException();
            for(int i=0;i<batch.size();i++){
                check();final int index=i+1;
                Item it=batch.get(i);
                completed.remove(it.hash);
                track(it,index,batch.size(),0,"核对已有文件");
                try{
                    if(dest.contains(it,this::check)){
                        it.result="目标已有 · 校验一致";
                        files.finish(it,"skipped",it.result);skipped++;
                    }else{
                        if(dest.label.startsWith("primary:")&&ui.getFilesDir().getUsableSpace()<it.size*2-Math.min(it.size,files.part(it.hash).length())+32L*1024*1024)
                            throw new Failure("手机存储空间不足，请释放空间或改存 SD 卡");
                        long resumed=files.download(link,it,this::check,(bytes,phase)->track(it,index,batch.size(),bytes,phase));
                        check();track(it,index,batch.size(),it.size,"写入并回读核对");
                        String name=dest.publish(it,files.part(it.hash),this::check);
                        it.result=(resumed>0?"续传完成":"已恢复")+" · "+name;
                        files.finish(it,"verified",it.result+"\n"+dest.label);
                        added++;if(resumed>0)resumes++;
                    }
                    completed.add(it.hash);
                    it.selected=false;it.requested=false;
                }catch(Failure ex){
                    it.result="失败 · "+ex.getMessage();errors++;
                    files.save(it,"failed",it.result);
                }catch(Paused|IOException ex){
                    files.save(it,"paused","待续传");throw ex;
                }finally{it.saved=files.part(it.hash).length();}
            }
        }catch(Paused ex){stop="已暂停，可继续恢复";}
        catch(Failure ex){stop=ex.getMessage();}
        catch(SecurityException ex){stop="目标权限失效，请重新选目录";tree=null;}
        catch(Exception ex){stop=paused?"已暂停，可继续恢复":"传输中断，请检查网络、授权或存储空间";}
        finally{
            clearFinished(items,completed);
            if(!closed&&paused)link.disconnect();
        }
        final String note=stop.isEmpty()?"已恢复 "+added+"  ·  已有 "+skipped+"  ·  失败 "+errors+(resumes>0?"  ·  续传 "+resumes:""):stop;
        post(()->choose(note));
    }
}
