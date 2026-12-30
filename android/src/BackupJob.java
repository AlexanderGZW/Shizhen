package app.shizhen.lan;

import android.app.job.*;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.*;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.*;
import android.net.wifi.*;
import android.os.*;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.security.keystore.*;
import java.io.*;
import java.security.KeyStore;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.*;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;
import org.json.JSONObject;

/** Bounded, restartable Wi-Fi jobs. No alarm, wake lock or always-on service. */
public final class BackupJob extends JobService {
    static final int PERIOD=707,ONCE=708,MANUAL=709;
    static final String KEY="shizhen.home.07", LOG="backup07.db";
    static final ExecutorService queue=Executors.newSingleThreadExecutor();
    static final Map<Integer,Run> active=new HashMap<>();
    static ConnectivityManager.NetworkCallback watcher;
    static boolean power(Context c){
        SharedPreferences p=prefs(c);
        Intent battery=c.registerReceiver(null,new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if(battery==null)return !p.getBoolean("charging",false);
        boolean plugged=battery.getIntExtra(BatteryManager.EXTRA_PLUGGED,0)!=0;
        int level=battery.getIntExtra(BatteryManager.EXTRA_LEVEL,-1);
        int scale=battery.getIntExtra(BatteryManager.EXTRA_SCALE,100);
        return plugged||!p.getBoolean("charging",false)&&(!p.getBoolean("protect",true)||level<0||level*100>scale*15);
    }
    static SharedPreferences prefs(Context c){return c.getSharedPreferences("home07",MODE_PRIVATE);}
    static boolean enabled(Context c){return prefs(c).contains("secret");}
    static boolean allowed(Context c,String suffix){return c.checkSelfPermission("android.permission."+suffix)==0;}
    static boolean precise(Context c){return allowed(c,"ACCESS_FINE_LOCATION");}
    static boolean background(Context c){return Build.VERSION.SDK_INT<29||allowed(c,"ACCESS_BACKGROUND_LOCATION");}
    static String wifi(Context c){
        if(!precise(c))return "";
        try{
            WifiInfo info=c.getApplicationContext().getSystemService(WifiManager.class).getConnectionInfo();
            String name=info.getSSID();
            if(name==null||name.equals(WifiManager.UNKNOWN_SSID))return "";
            if(name.startsWith("\"")&&name.endsWith("\"")&&name.length()>1)name=name.substring(1,name.length()-1);
            return name;
        }catch(Exception e){return "";}
    }
    static Network wireless(Context c){
        ConnectivityManager cm=c.getSystemService(ConnectivityManager.class);
        Network n=cm.getActiveNetwork();
        NetworkCapabilities caps=cm.getNetworkCapabilities(n);
        return caps!=null&&caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)&&!caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)?n:null;
    }
    static KeyStore store()throws Exception{
        KeyStore ks=KeyStore.getInstance("AndroidKeyStore");ks.load(null);return ks;
    }
    static String seal(String text)throws Exception{
        KeyGenerator gen=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore");
        gen.init(new KeyGenParameterSpec.Builder(KEY,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.ENCRYPT_MODE,gen.generateKey());
        return Base64.getEncoder().encodeToString(cipher.getIV())+"."+Base64.getEncoder().encodeToString(cipher.doFinal(text.getBytes("UTF-8")));
    }
    static Link unlock(String secret)throws Exception{
        String[] parts=secret.split("\\.");
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE,store().getKey(KEY,null),new GCMParameterSpec(128,Base64.getDecoder().decode(parts[0])));
        String[] result=new String(cipher.doFinal(Base64.getDecoder().decode(parts[1])),"UTF-8").split("\n");
        return new Link(result[0],result[1]);
    }
    public static final class Pause extends BroadcastReceiver{
        @Override public void onReceive(Context c,Intent i){stop(c,false);}
    }
    static synchronized void manual(Context c){
        if(!enabled(c)||prefs(c).getBoolean("paused",false))return;
        if(Build.VERSION.SDK_INT>=34&&active.isEmpty()&&power(c)&&wireless(c)!=null&&plan(c,MANUAL))return;
        now(c);
    }
    private void announce(JobParameters job,String line){
        if(Build.VERSION.SDK_INT<34||job.getJobId()!=MANUAL)return;
        String channel="backup08";
        NotificationManager manager=getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(channel,"手动备份",NotificationManager.IMPORTANCE_LOW));
        PendingIntent pause=PendingIntent.getBroadcast(this,0,new Intent(this,Pause.class),PendingIntent.FLAG_IMMUTABLE);
        Notification notification=new Notification.Builder(this,channel)
            .setSmallIcon(getApplicationInfo().icon).setContentTitle("拾帧 · 正在检查照片")
            .setContentText(line).setOnlyAlertOnce(true).setOngoing(true)
            .addAction(new Notification.Action.Builder((android.graphics.drawable.Icon)null,"暂停备份",pause).build()).build();
        setNotification(job,MANUAL,notification,JOB_END_NOTIFICATION_POLICY_REMOVE);
    }
    static boolean plan(Context c,int id){
        try{
            JobScheduler js=c.getSystemService(JobScheduler.class);
            JobInfo.Builder b=new JobInfo.Builder(id,new ComponentName(c,BackupJob.class));
            if(Build.VERSION.SDK_INT>=28)b.setRequiredNetwork(new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build());
            else b.setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY);
            b.setRequiresCharging(prefs(c).getBoolean("charging",false));
            b.setRequiresBatteryNotLow(prefs(c).getBoolean("protect",true));
            if(id==MANUAL&&Build.VERSION.SDK_INT>=34)b.setUserInitiated(true);
            else if(id==PERIOD)b.setPeriodic(15*60000L).setPersisted(true);
            else b.setBackoffCriteria(60000,JobInfo.BACKOFF_POLICY_EXPONENTIAL).setMinimumLatency(prefs(c).getBoolean("delay",false)?12000:0);
            return js.schedule(b.build())==JobScheduler.RESULT_SUCCESS;
        }catch(Exception e){return false;}
    }
    static synchronized void restore(Context c){
        if(!enabled(c)||prefs(c).getBoolean("paused",false))return;
        if(c.getSystemService(JobScheduler.class).getPendingJob(PERIOD)==null)start(c);
        else watch(c);
    }
    static synchronized void now(Context c){
        if(!enabled(c)||prefs(c).getBoolean("paused",false))return;
        if(!active.isEmpty()){prefs(c).edit().putBoolean("requested",true).apply();return;}
        if(!plan(c,ONCE))prefs(c).edit().putString("status","系统未能安排单次任务，将随周期检查").apply();
    }
    static synchronized void watch(Context context){
        Context c=context.getApplicationContext();
        if(watcher!=null||!enabled(c)||prefs(c).getBoolean("paused",false))return;
        watcher=new ConnectivityManager.NetworkCallback(){
            boolean first=wireless(c)!=null;
            @Override public void onAvailable(Network network){
                if(!first)new Handler(Looper.getMainLooper()).postDelayed(()->now(c),3500);first=false;
            }
            @Override public void onLost(Network n){first=false;}
        };
        try{c.getSystemService(ConnectivityManager.class).registerNetworkCallback(new NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(),watcher);}
        catch(Exception e){watcher=null;}
    }
    static synchronized void stop(Context c,boolean forget){
        SharedPreferences p=prefs(c);
        p.edit().putBoolean("paused",true).putString("status","已暂停").commit();
        for(Run r:active.values())r.cancel();
        active.clear();
        JobScheduler js=c.getSystemService(JobScheduler.class);js.cancel(PERIOD);js.cancel(ONCE);js.cancel(MANUAL);
        if(watcher!=null){
            try{c.getSystemService(ConnectivityManager.class).unregisterNetworkCallback(watcher);}catch(Exception ignored){}
            watcher=null;
        }
        if(forget){
            String tree=p.getString("tree","");
            p.edit().clear().commit();
            if(!Gallery.owns(c,tree))try{c.getContentResolver().releasePersistableUriPermission(Uri.parse(tree),Intent.FLAG_GRANT_READ_URI_PERMISSION);}catch(Exception ignored){}
            try{store().deleteEntry(KEY);}catch(Exception ignored){}
            Context app=c.getApplicationContext();queue.execute(()->app.deleteDatabase(LOG));
        }
    }
    static synchronized boolean start(Context c){
        if(!plan(c,PERIOD))return false;
        prefs(c).edit().putBoolean("paused",false).putString("status","等待家庭 Wi-Fi 和系统调度").commit();
        watch(c);now(c);return true;
    }
    @Override public boolean onStartJob(JobParameters params){
        synchronized(BackupJob.class){
            if(!enabled(this)||prefs(this).getBoolean("paused",false))return false;
            if(!active.isEmpty()){
                if(params.getJobId()==MANUAL)prefs(this).edit().putBoolean("requested",true).apply();
                return false;
            }
            if(params.getJobId()==MANUAL)announce(params,"正在核对目录");
            watch(this);
            Run r=new Run(this,params);active.put(params.getJobId(),r);
            queue.execute(()->{
                boolean retry=r.execute();
                new Handler(Looper.getMainLooper()).post(()->{
                    synchronized(BackupJob.class){
                        if(active.get(params.getJobId())!=r)return;
                        active.remove(params.getJobId());
                        jobFinished(params,retry&&params.getJobId()==ONCE);
                        if(r.more||prefs(this).getBoolean("requested",false)){
                            prefs(this).edit().remove("requested").putBoolean("delay",r.more).apply();
                            now(this);prefs(this).edit().remove("delay").apply();
                        }
                    }
                });
            });
            return true;
        }
    }
    @Override public boolean onStopJob(JobParameters params){
        synchronized(BackupJob.class){
            Run r=active.remove(params.getJobId());
            if(r!=null){r.status("系统暂停 · 下次自动续传");r.cancel();}
            return r!=null&&params.getJobId()!=MANUAL;
        }
    }
    static class Halt extends RuntimeException{}
    static class Run {
        final BackupJob service;
        final Context c;final SharedPreferences p;
        final JobParameters job;
        volatile boolean cancelled;
        volatile Link link;
        Network net;String ssid;
        long nextCheck;
        boolean more;
        Run(BackupJob context,JobParameters j){service=context;c=context.getApplicationContext();p=prefs(c);job=j;}
        void cancel(){cancelled=true;Link l=link;if(l!=null)new Thread(l::close).start();}
        long nextNotice;
        void status(String text){
            if(!cancelled&&job.getJobId()==MANUAL&&SystemClock.elapsedRealtime()>=nextNotice){
                nextNotice=SystemClock.elapsedRealtime()+1500;
                new Handler(Looper.getMainLooper()).post(()->{
                    synchronized(BackupJob.class){if(active.get(MANUAL)==this&&!cancelled)service.announce(job,text);}
                });
            }
            synchronized(BackupJob.class){
                if(!cancelled&&enabled(c)&&!p.getBoolean("paused",false))
                    p.edit().putString("status",new SimpleDateFormat("MM-dd HH:mm",Locale.CHINA).format(new Date())+"  "+text).apply();
            }
        }
        void guard(){
            if(cancelled)throw new Halt();
            long t=SystemClock.elapsedRealtime();if(t<nextCheck)return;
            nextCheck=t+900;
            if(t>=deadline){more=true;throw new Halt();}
            if(!power(c)||net==null||!net.equals(wireless(c))||!trusted&&(!background(c)||!ssid.equals(wifi(c))))throw new Halt();
        }
        boolean trusted;
        long deadline;
        boolean connect()throws Exception{
            guard();
            link.route=net::bindSocket;
            String cached=p.getString("ip",link.address);
            String old=link.address;
            if(cached.matches("[0-9.]+")&&java.net.InetAddress.getByName(cached).isSiteLocalAddress())link.address=cached;
            JSONObject hi;
            try{hi=new JSONObject(link.connect());}
            catch(IOException ex){
                link.disconnect();guard();
                String found=link.discover(net::bindSocket,"255.255.255.255");
                if(found==null&&old.equals(link.address))throw ex;
                link.address=found==null?old:found;
                guard();hi=new JSONObject(link.connect());
            }
            if(hi.getInt("protocol")!=7)throw new IOException();
            if(!cancelled&&enabled(c))p.edit().putString("ip",link.address).apply();
            return hi.optBoolean("audit",false);
        }
        String time(){return new SimpleDateFormat("MM-dd HH:mm",Locale.CHINA).format(new Date());}
        void stats(Ledger l){
            int ok=l.count("state='ok'"),missing=l.count("state='missing'"),errors=l.count("state IN ('retry','error')");
            int total=l.count("1");
            String summary="已确认 "+ok+" / "+total+" 张   ·   待传或核对 "+(total-ok-errors-missing)+" 张\n副本缺失或变更 "+missing+" 张   ·   异常 "+errors+" 张";
            if(l.ignored>0||l.recent>0)summary+="\n忽略 "+l.ignored+" 项   ·   等待写入稳定 "+l.recent+" 项";
            synchronized(BackupJob.class){
                if(!cancelled&&enabled(c))p.edit().putString("summary",summary).putString("details",l.failures()).apply();
            }
        }
        boolean execute(){
            deadline=SystemClock.elapsedRealtime()+330000;
            try{
                trusted=p.getBoolean("trusted",false);
                ssid=p.getString("ssid","");net=wireless(c);
                if(!trusted&&(!precise(c)||!background(c))){status("需要精确位置和后台位置权限以核对 Wi-Fi");return false;}
                if(net==null||!trusted&&(ssid.isEmpty()||!ssid.equals(wifi(c)))){status("等待指定 Wi-Fi · 请检查网络和系统位置开关");return false;}
                if(Build.VERSION.SDK_INT>=28&&!net.equals(job.getNetwork())){status("等待 Wi-Fi 路由");return true;}
                guard();
                try{link=unlock(p.getString("secret",""));}catch(Exception e){status("无法读取配对信息，请重新配对");return false;}
                Uri tree=Uri.parse(p.getString("tree",""));
                status("正在检查相机目录");
                try(Ledger l=new Ledger(c,Base64.getEncoder().encodeToString(link.pin))){
                    long continuation=p.getLong("continuation",0);
                    if(continuation!=0&&!p.getBoolean("audit",false)&&!p.getBoolean("repair",false)){
                        l.generation=continuation;
                        if(l.count("1")==0)l.scan(tree,this::guard);
                    }
                    else l.scan(tree,this::guard);
                    guard();
                    if(p.getBoolean("audit",false)){
                        l.exec("UPDATE tasks SET state='audit',retry=0 WHERE seen=? AND state IN ('ok','missing','probe')",l.generation);
                        p.edit().remove("audit").putBoolean("checking",true).commit();
                    }
                    if(p.getBoolean("repair",false)){
                        l.exec(Ledger.REPAIR);
                        p.edit().remove("repair").commit();
                    }
                    if(continuation==0)p.edit().putString("lastScan",time()).apply();
                    stats(l);
                    try{
                        int due=l.count("state IN ('pending','retry','sending','audit','probe') AND retry<="+System.currentTimeMillis());
                        if(due==0){
                            if(l.recent>0)more=true;
                            status(l.count("state<>'ok'")>0?"有未完成项，请查看详情":l.recent>0?"等待新照片写入稳定":"检查完成 · 无新增");
                            return false;
                        }
                        status("正在连接已配对电脑");
                        boolean audit=connect();
                        if(!audit)l.exec("UPDATE tasks SET state='error',reason='请升级电脑端后再核对' WHERE seen=? AND state IN ('audit','probe')",l.generation);
                        SendPhotos sender=new SendPhotos(c.getContentResolver(),link,this::guard);
                        byte[] buffer=new byte[SendPhotos.CHUNK];
                        while(true){
                            guard();
                            try(Cursor cur=l.next()){
                                if(!cur.moveToFirst())break;
                                do{
                                    guard();
                                    if(sender.index>=384){more=true;break;}
                                    String uri=cur.getString(0),state=cur.getString(4);
                                    SendPhotos.Item it=new SendPhotos.Item();
                                    it.uri=Uri.parse(uri);it.name=cur.getString(1);it.size=cur.getLong(2);it.modified=cur.getLong(3);
                                    boolean verify=state.equals("audit")||state.equals("probe");
                                    status((verify?"核对副本  ":"正在备份  ")+(sender.index+1)+" / "+due);
                                    sender.index++;
                                    try{
                                        if(verify){
                                            if(!audit){status("电脑端需升级到 v0.8 后才能核对");return false;}
                                            sender.fingerprint(it,buffer);
                                            String result=new JSONObject(link.call("CHECK "+it.hash+" "+it.size)).getString("status");
                                            if(result.equals("missing")){
                                                l.exec("UPDATE tasks SET state='missing',reason='电脑副本缺失或内容已变化',updated=? WHERE uri=?",System.currentTimeMillis(),uri);
                                                continue;
                                            }
                                            if(!result.equals("verified"))throw new IOException();
                                        }else{
                                            l.exec("UPDATE tasks SET state='sending' WHERE uri=?",uri);
                                            sender.progressUpdate=offset->l.exec("UPDATE tasks SET offset=? WHERE uri=?",offset,uri);
                                            sender.upload(it,buffer);
                                        }
                                        guard();
                                        if(cur.getLong(2)>0&&cur.getLong(2)!=it.size)throw new SendPhotos.Rejected("文件已改变");
                                        l.complete(it);
                                        if(!verify&&!cancelled)p.edit().putString("lastSaved",time()).apply();
                                    }catch(SendPhotos.Rejected e){
                                        String why=e.getMessage();
                                        boolean disk=why.contains("空间")||why.contains("写入")||why.contains("上限");
                                        boolean temporary=disk||why.contains("读取")||why.contains("改变")||why.contains("校验");
                                        l.error(it,why,temporary);
                                        if(disk){status(why+" · 已停止本批");return false;}
                                    }
                                }while(cur.moveToNext());
                            }
                            if(more)break;
                        }
                        link.call("DONE");
                        if(!more&&audit&&p.getBoolean("checking",false)&&l.count("state IN ('audit','probe','retry','error')")==0)
                            p.edit().putString("lastAudit",time()).remove("checking").apply();
                        status(more?"本批进度已保存，等待续传":"本轮完成 · "+sender.summary());
                        if(l.recent>0)more=true;
                        return false;
                    }finally{
                        if(!cancelled){
                            if(more&&l.recent==0)p.edit().putLong("continuation",l.generation).commit();
                            else p.edit().remove("continuation").commit();
                            stats(l);
                        }
                    }
                }
            }catch(Halt e){status(more?"已暂停 · 等待下次自动续传":"网络或电量条件变化 · 等待恢复");return false;}
            catch(FileNotFoundException|SecurityException e){status("无法访问目录或权限失效，请检查授权");return false;}
            catch(javax.net.ssl.SSLHandshakeException e){status("电脑证书验证失败，请核对时间和配对");return false;}
            catch(android.database.SQLException e){status("手机备份记录写入失败，请检查可用空间");return false;}
            catch(EOFException e){status("连接被关闭，请确认电脑仍已配对");return true;}
            catch(Exception e){status("电脑离线或连接中断 · 稍后自动重试");return true;}
            finally{if(link!=null)link.close();}
        }
    }
}
