package app.shizhen.lan;
import android.app.AlertDialog;
import android.content.*;
import android.net.*;
import android.os.Build;
import android.provider.*;
import android.widget.*;
import org.json.JSONObject;

final class HomeSetup {
    static final int PICK=73,REAUTHORIZE=74;
    final Review ui;
    final SharedPreferences p;
    String code,network;
    Uri tree;
    boolean connecting,trusted;
    LinearLayout view;
    TextView status;
    HomeSetup(Review u){ui=u;p=BackupJob.prefs(ui);}
    void pair(String value,Link link){
        if(BackupJob.enabled(ui)){ui.home("请先解除已有家庭备份，再配对新电脑");return;}
        Network n=BackupJob.wireless(ui);
        if(n==null){ui.home("请先连接家庭 Wi-Fi，关闭 VPN 后重试");return;}
        connecting=true;link.route=n::bindSocket;
        ui.worker.execute(()->{
            try{
                if(new JSONObject(link.prepare()).getInt("protocol")!=(link.staged?8:7))throw new Exception();
                link.disconnect();
                ui.main.post(()->{if(ui.setup==this){connecting=false;code=value;show();}});
            }catch(Exception e){ui.main.post(()->{if(ui.setup==this)ui.home("无法配对，请在电脑端重新打开家庭备份");});}
        });
    }
    void resume(){if(!connecting)show();}
    void text(String s){view.addView(ui.text(s,14,ui.DIM));}
    void btn(String label,boolean primary,Runnable run){
        view.addView(ui.button(label,primary?ui.MINT:ui.SURFACE,run));
        view.addView(new Space(ui),ui.layout(-1,ui.dp(10),0));
    }
    final Runnable refresh=new Runnable(){
        public void run(){
            if(ui.setup!=HomeSetup.this||!ui.foreground||status==null)return;
            String line=p.getString("status","等待调度");
            if(!p.getBoolean("paused",false)&&!BackupJob.power(ui))line="正在等待充电或电量恢复";
            String sample=p.getBoolean("sample",false)?"\n手机抽查  "+p.getString("lastSample","暂无记录"):"";
            status.setText(line+"\n"+p.getString("summary","正在建立备份记录")+"\n最近检查  "+p.getString("lastScan","—")+"   保存  "+p.getString("lastSaved","—")+"\n副本核对  "+p.getString("lastAudit","尚未核对")+sample+p.getString("details",""));
            ui.main.postDelayed(this,2000);
        }
    };
    void show(){
        ui.main.removeCallbacks(refresh);status=null;
        ui.title("家庭 Wi-Fi 自动备份",()->ui.home(""));
        ScrollView sc=new ScrollView(ui);view=ui.box(1);sc.addView(view);ui.root.addView(sc,ui.layout(-1,0,1));
        if(BackupJob.enabled(ui)){
            boolean paused=p.getBoolean("paused",false);
            boolean any=p.getBoolean("trusted",false);
            boolean granted=BackupJob.hasReadGrant(ui,Uri.parse(p.getString("tree","")));
            ui.state(!granted?"需恢复目录授权":paused?"已暂停":any?"已开启  ·  仅限已配对电脑":"已开启  ·  仅限指定 Wi-Fi");
            view.addView(ui.text(any?"可信电脑 · 任意 Wi-Fi":p.getString("ssid",""),22,ui.INK));
            text("电脑  "+p.getString("ip","")+"\n目录  "+p.getString("folder",""));
            if(!granted){
                text("请重新选择上面的原备份目录。配对和备份进度会保留。"+(paused?"授权后仍保持暂停。":"授权后将自动继续。"));
                btn("重新授权原备份目录",true,()->chooseDirectory(REAUTHORIZE));
            }
            status=ui.text("",15,ui.MINT);view.addView(status);refresh.run();
            if(!any&&(!BackupJob.precise(ui)||!BackupJob.background(ui)))btn("检查位置权限",true,this::settings);
            if(!paused&&granted){
                btn("立即检查增量",true,()->{
                    if(!any&&!p.getString("ssid","").equals(BackupJob.wifi(ui))||BackupJob.wireless(ui)==null){ui.toast("请连接指定 Wi-Fi 并开启系统位置");return;}
                    BackupJob.manual(ui);ui.toast("已请求系统调度");
                });
                btn("核对电脑副本",false,()->new AlertDialog.Builder(ui).setTitle("完整核对当前目录？")
                    .setMessage("会重新读取手机照片并核对电脑内容，可能耗时较长。缺失副本将单独列出，确认后才补传。")
                    .setPositiveButton("开始核对",(d,w)->request("audit")).setNegativeButton("取消",null).show());
                btn("补传缺失与失败项",false,()->new AlertDialog.Builder(ui).setTitle("重新发送缺失与失败项？")
                    .setMessage("已移出电脑接收目录的照片也可能重新保存。已有同名文件不会被覆盖。")
                    .setPositiveButton("确认补传",(d,w)->request("repair")).setNegativeButton("取消",null).show());
            }
            if(!paused)btn("暂停自动备份",false,()->{BackupJob.stop(ui,false);show();});
            else if(granted)btn("继续自动备份",true,()->{if(!BackupJob.start(ui))ui.toast("系统未能安排任务");show();});
            btn("查看脱敏诊断",false,this::diagnostics);
            toggle("charging","仅在充电时备份",false);
            toggle("protect","低电量暂停",true);
            boolean sample=p.getBoolean("sample",false);
            btn("接电时抽查手机原片"+(sample?"  ·  已开启":"  ·  已关闭"),false,()->{
                p.edit().putBoolean("sample",!sample).apply();
                show();
            });
            text("增量任务空闲时，对照上次确认的内容检查手机照片，只抽查至少 24 小时没检查的原片。每小时最多一批，每批最多 16 张，登记大小合计不超过 200 MiB。抽查只读手机，发现变化需确认补传。检查电脑请用「核对电脑副本」。");
            btn("解除配对并清除记录",false,()->new AlertDialog.Builder(ui).setTitle("关闭家庭备份？")
                .setMessage("将取消后台任务、释放目录授权并清除手机备份记录。两端原片均保留。请在电脑端也解除配对。")
                .setPositiveButton("解除配对",(d,w)->{BackupJob.stop(ui,true);ui.home("已关闭自动备份");}).setNegativeButton("取消",null).show());
            text("电脑端需保持拾帧运行。手机会在系统允许时检查新增照片，省电或待机可能延后。指定网络模式需位置权限。统计范围为最近一次扫描的当前目录，历史确认不代表副本仍然存在。");
            return;
        }
        if(code==null){
            ui.state("一次配对  ·  在家自动传原片");
            text("1   在电脑「手机互联」打开「家庭自动备份」，选择接收位置。\n\n2   手机连家庭 Wi-Fi，返回首页扫描电脑的家庭备份二维码。\n\n3   核对 Wi-Fi 名称并授权一个本地目录。首次备份已有照片，以后自动补传。");
            btn("返回首页扫码",true,()->ui.home("请扫描家庭备份二维码"));return;
        }
        ui.state("待确认  ·  "+ui.link.address);
        btn(trusted?"改用指定家庭 Wi-Fi":"改用可信电脑模式（免位置权限）",false,()->{trusted=!trusted;show();});
        if(!trusted){
        text("仅用位置权限在后台核对 Wi-Fi 名称，不读取坐标。需开启系统位置，并允许精确位置和后台访问。若不授权，可返回首页使用单次导入。");
        if(!BackupJob.precise(ui)){
            btn("授权读取 Wi-Fi 名称",true,()->ui.requestPermissions(new String[]{"android.permission.ACCESS_COARSE_LOCATION","android.permission.ACCESS_FINE_LOCATION"},71));
            btn("前往应用设置",false,this::settings);return;
        }
        if(!BackupJob.background(ui)){
            text("请在应用权限 → 位置中选择「始终允许」，再返回此页面。");
            btn("设置后台位置权限",true,()->{
                if(Build.VERSION.SDK_INT==29)ui.requestPermissions(new String[]{"android.permission.ACCESS_BACKGROUND_LOCATION"},72);
                else settings();
            });return;
        }
        network=BackupJob.wifi(ui);
        if(network.isEmpty()||BackupJob.wireless(ui)==null){
            text("未能读取当前 Wi-Fi，请检查网络、精确位置授权和系统位置开关。");btn("重新检查",true,this::show);
            btn("系统位置设置",false,()->ui.startActivity(new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)));return;
        }
        view.addView(ui.text("家庭 Wi-Fi  ·  "+network,19,ui.INK));
        }else{
            network="";
            view.addView(ui.text("仅连接已配对电脑",19,ui.INK));
            text("在任何 Wi-Fi 下，只要能验证已配对电脑就可能发送，不限定家庭网络。不会使用移动数据。");
        }
        text("请选择本机 DCIM 下的相机目录。仅备份当前层的照片，含拍摄信息。手机删除照片不会删除电脑副本。");
        if(tree!=null)text("已选  "+DocumentsContract.getTreeDocumentId(tree));
        btn(tree==null?"选择备份文件夹":"重新选择目录",tree==null,()->chooseDirectory(PICK));
        if(tree!=null)btn("确认并开启自动备份",true,this::enable);
    }
    void chooseDirectory(int request){
        try{
            Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            i.putExtra(Intent.EXTRA_LOCAL_ONLY,true);
            if(request==REAUTHORIZE){
                Uri saved=Uri.parse(p.getString("tree",""));
                i.putExtra(DocumentsContract.EXTRA_INITIAL_URI,DocumentsContract.buildDocumentUriUsingTree(saved,DocumentsContract.getTreeDocumentId(saved)));
            }
            ui.startActivityForResult(i,request);
        }catch(Exception e){ui.toast("未能打开系统文件选择器");}
    }
    void reauthorize(Uri selected){
        if(!BackupJob.enabled(ui)||selected==null)return;
        if(!selected.toString().equals(p.getString("tree",""))||RestoreFiles.reserved(ui,selected)){
            ui.toast("所选目录与原备份目录不符，未更改授权");
            return;
        }
        try{
            ui.getContentResolver().takePersistableUriPermission(selected,Intent.FLAG_GRANT_READ_URI_PERMISSION);
            if(!BackupJob.hasReadGrant(ui,selected))throw new SecurityException();
        }catch(Exception e){ui.toast("未能保存读取授权，请检查目录是否可用");return;}
        if(!p.getBoolean("paused",false)){
            p.edit().putString("status","目录授权已恢复 · 等待检查").apply();
            BackupJob.restore(ui);
            BackupJob.now(ui);
        }
        ui.toast("已恢复目录读取授权");
        show();
    }
    void diagnostics(){
        android.app.job.JobScheduler jobs=ui.getSystemService(android.app.job.JobScheduler.class);
        boolean treeGranted=BackupJob.hasReadGrant(ui,Uri.parse(p.getString("tree","")));
        boolean trusted=p.getBoolean("trusted",false);
        String location=trusted?"无需位置权限":BackupJob.precise(ui)&&BackupJob.background(ui)?"位置已授权":"请检查精确及后台位置权限";
        long delay=p.getLong("nextDelay",0);
        String once=jobs.getPendingJob(BackupJob.MANUAL)!=null?"手动检查已安排":
            jobs.getPendingJob(BackupJob.ONCE)==null?"无":delay>0?"已安排，最短延时 "+delay/1000+" 秒":"已安排";
        String diagnostic="拾帧 0.9.6-r17 · Android API "+Build.VERSION.SDK_INT+
            "\n周期任务  "+(jobs.getPendingJob(BackupJob.PERIOD)==null?"未安排":"已安排")+
            "\n单次任务  "+once+
            "\nWi-Fi  "+(BackupJob.wireless(ui)==null?"不可用":"已连接")+
            "\n电量条件  "+(BackupJob.power(ui)?"满足":"等待")+
            "\n模式  "+(trusted?"可信电脑":"指定网络")+" · "+location+
            "\n目录读取授权  "+(treeGranted?"已保留":"未找到，请检查授权")+
            "\n连续中断  "+p.getInt("interruptions",0)+" 次"+(p.getInt("interruptions",0)>=BackupPolicy.MAX_INTERRUPTS?" · 等待周期任务":"")+
            "\n"+p.getString("status","")+"\n"+p.getString("summary","")+
            "\n上次保存  "+p.getString("lastSaved","—")+"\n上次核对  "+p.getString("lastAudit","—")+
            "\n手机抽查  "+(p.getBoolean("sample",false)?p.getString("lastSample","暂无记录"):"已关闭")+
            "\n\n最近事件\n"+p.getString("events","暂无记录");
        new AlertDialog.Builder(ui).setTitle("本机诊断 · 无文件名和地址").setMessage(diagnostic)
            .setNeutralButton("重新授权",(d,w)->chooseDirectory(REAUTHORIZE))
            .setPositiveButton("复制",(d,w)->{
                ui.getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("拾帧诊断",diagnostic));
                ui.toast("已复制诊断信息");
            }).setNegativeButton("关闭",null).show();
    }
    void request(String action){
        p.edit().remove("audit".equals(action)?"repair":"audit")
            .putBoolean(action,true).putString("status","等待系统调度").commit();
        BackupJob.manual(ui);
    }
    void toggle(String key,String label,boolean fallback){
        boolean value=p.getBoolean(key,fallback);
        btn(label+(value?"  ·  已开启":"  ·  已关闭"),false,()->{
            p.edit().putBoolean(key,!value).commit();
            if(!p.getBoolean("paused",false)){BackupJob.plan(ui,BackupJob.PERIOD);BackupJob.now(ui);}
            show();
        });
    }
    void settings(){ui.startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:"+ui.getPackageName())));}
    void folder(Intent data){
        if(RestoreFiles.reserved(ui,data.getData())){ui.toast("请另选备份目录，恢复副本不会重复上传");return;}
        tree=data.getData();show();
    }
    void enable(){
        if(!trusted&&(!network.equals(BackupJob.wifi(ui))||!BackupJob.background(ui))||BackupJob.wireless(ui)==null){show();return;}
        try{
            String secret=BackupJob.seal(code+"\n"+ui.link.client);
            ui.getContentResolver().takePersistableUriPermission(tree,Intent.FLAG_GRANT_READ_URI_PERMISSION);
            if(!p.edit().putBoolean("trusted",trusted).putString("secret",secret).putString("ssid",network).putString("tree",tree.toString())
                .putString("folder",DocumentsContract.getTreeDocumentId(tree)).putString("ip",ui.link.address).putBoolean("paused",true).commit())throw new Exception();
            final Link peer=ui.link;
            peer.route=BackupJob.wireless(ui)::bindSocket;
            connecting=true;ui.title("正在确认配对",null);ui.state("正在保存备份设置…");
            ui.worker.execute(()->{
                boolean ok=false;
                try{ok=new JSONObject(peer.connect()).getInt("protocol")==7;}catch(Exception ignored){}
                peer.disconnect();
                final boolean success=ok;
                ui.main.post(()->{
                    if(ui.setup!=this)return;
                    connecting=false;
                    if(!success){BackupJob.stop(ui,true);ui.home("确认配对失败，请检查电脑并重新配对");return;}
                    if(!BackupJob.start(ui))ui.toast("调度失败，请点击继续自动备份");
                    ui.disconnect();code=null;show();
                });
            });
        }catch(Exception e){ui.toast("保存授权失败，请重新选择本地文件夹");}
    }
}
