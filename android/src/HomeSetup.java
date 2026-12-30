package app.shizhen.lan;
import android.app.AlertDialog;
import android.content.*;
import android.net.*;
import android.os.Build;
import android.provider.*;
import android.widget.*;
import org.json.JSONObject;

final class HomeSetup {
    final Review ui;
    final SharedPreferences p;
    String code,network;
    Uri tree;
    boolean connecting;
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
                if(new JSONObject(link.connect()).getInt("protocol")!=7)throw new Exception();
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
            status.setText(p.getString("status","等待调度"));
            ui.main.postDelayed(this,2000);
        }
    };
    void show(){
        ui.main.removeCallbacks(refresh);status=null;
        ui.title("家庭 Wi-Fi 自动备份",()->ui.home(""));
        ScrollView sc=new ScrollView(ui);view=ui.box(1);sc.addView(view);ui.root.addView(sc,ui.layout(-1,0,1));
        if(BackupJob.enabled(ui)){
            boolean paused=p.getBoolean("paused",false);
            ui.state(paused?"已暂停":"已开启  ·  仅限指定 Wi-Fi");
            view.addView(ui.text(p.getString("ssid",""),22,ui.INK));
            text("电脑  "+p.getString("ip","")+"\n目录  "+p.getString("folder",""));
            status=ui.text("",15,ui.MINT);view.addView(status);refresh.run();
            if(!BackupJob.precise(ui)||!BackupJob.background(ui))btn("检查位置权限",true,this::settings);
            if(!paused){
                btn("立即检查增量",true,()->{
                    if(!p.getString("ssid","").equals(BackupJob.wifi(ui))||BackupJob.wireless(ui)==null){ui.toast("请连接指定 Wi-Fi 并开启系统位置");return;}
                    BackupJob.now(ui);ui.toast("已请求系统调度");
                });
                btn("暂停自动备份",false,()->{BackupJob.stop(ui,false);show();});
            }else btn("继续自动备份",true,()->{if(!BackupJob.start(ui))ui.toast("系统未能安排任务");show();});
            btn("解除配对并清除记录",false,()->new AlertDialog.Builder(ui).setTitle("关闭家庭备份？")
                .setMessage("将取消后台任务、释放目录授权并清除手机备份记录。两端原片均保留。请在电脑端也解除配对。")
                .setPositiveButton("解除配对",(d,w)->{BackupJob.stop(ui,true);ui.home("已关闭自动备份");}).setNegativeButton("取消",null).show());
            text("电脑端需保持拾帧运行。手机会在系统允许时检查新增照片，省电或待机可能延后。关闭应用位置权限后将停止发送。");
            return;
        }
        if(code==null){
            ui.state("一次配对  ·  在家自动传原片");
            text("1   在电脑「手机互联」打开「家庭自动备份」，选择接收位置。\n\n2   手机连家庭 Wi-Fi，返回首页扫描电脑的家庭备份二维码。\n\n3   核对 Wi-Fi 名称并授权一个本地目录。首次备份已有照片，以后自动补传。");
            btn("返回首页扫码",true,()->ui.home("请扫描家庭备份二维码"));return;
        }
        ui.state("已绑定电脑  ·  "+ui.link.address);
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
        text("请选择本机 DCIM 下的相机目录。仅备份当前层的照片，含拍摄信息。手机删除照片不会删除电脑副本。");
        if(tree!=null)text("已选  "+DocumentsContract.getTreeDocumentId(tree));
        btn(tree==null?"选择备份文件夹":"重新选择目录",tree==null,()->{
            Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            i.putExtra(Intent.EXTRA_LOCAL_ONLY,true);
            try{ui.startActivityForResult(i,73);}catch(Exception e){ui.toast("未找到系统文件选择器");}
        });
        if(tree!=null)btn("确认并开启自动备份",true,this::enable);
    }
    void settings(){ui.startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:"+ui.getPackageName())));}
    void folder(Intent data){tree=data.getData();show();}
    void enable(){
        if(!network.equals(BackupJob.wifi(ui))||!BackupJob.background(ui)||BackupJob.wireless(ui)==null){show();return;}
        try{
            String secret=BackupJob.seal(code+"\n"+ui.link.client);
            ui.getContentResolver().takePersistableUriPermission(tree,Intent.FLAG_GRANT_READ_URI_PERMISSION);
            if(!p.edit().putString("secret",secret).putString("ssid",network).putString("tree",tree.toString())
                .putString("folder",DocumentsContract.getTreeDocumentId(tree)).putString("ip",ui.link.address).putBoolean("paused",true).commit())throw new Exception();
            if(!BackupJob.start(ui))ui.toast("调度失败，请点击继续自动备份");
            ui.disconnect();code=null;show();
        }catch(Exception e){ui.toast("保存授权失败，请重新选择本地文件夹");}
    }
}
