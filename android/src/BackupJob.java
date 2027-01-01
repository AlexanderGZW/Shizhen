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
    static boolean sampleEnabled(SharedPreferences p){
        return p.getBoolean("sample",false)&&!p.getBoolean("paused",false)&&!p.getBoolean("requested",false)
            &&!p.getBoolean("checking",false)&&!p.getBoolean("audit",false)&&!p.getBoolean("repair",false);
    }
    static boolean pluggedIn(Context c){
        Intent battery=c.registerReceiver(null,new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        return battery!=null&&battery.getIntExtra(BatteryManager.EXTRA_PLUGGED,0)!=0;
    }
    static boolean verified(String status)throws IOException,SendPhotos.Rejected{
        if("verified".equals(status))return true;
        if("missing".equals(status))return false;
        // CHECK read failures are per-file. Keep the read-only state and let
        // later photos continue, even when one PC file is locked.
        if("storage".equals(status))throw new SendPhotos.Rejected(
            "电脑副本暂时无法读取，稍后重试核对",SendPhotos.Failure.TEMPORARY);
        throw new IOException();
    }
    static boolean hasReadGrant(Context c,Uri tree){
        for(UriPermission grant:c.getContentResolver().getPersistedUriPermissions()){
            if(grant.isReadPermission()&&grant.getUri().equals(tree))return true;
        }
        return false;
    }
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
        SharedPreferences p=prefs(c);
        if(!enabled(c)||p.getBoolean("paused",false))return;
        if(!active.isEmpty()){
            // A running scan already satisfies a repeated tap. Keep one follow-up
            // only when the operator explicitly requested a different operation.
            if(BackupPolicy.shouldFollowUp(p.getBoolean("audit",false),p.getBoolean("repair",false)))
                p.edit().putBoolean("requested",true).apply();
            return;
        }
        JobScheduler js=c.getSystemService(JobScheduler.class);
        if(js.getPendingJob(MANUAL)!=null)return;
        if(Build.VERSION.SDK_INT>=34&&power(c)&&wireless(c)!=null&&plan(c,MANUAL)){
            js.cancel(ONCE);
            return;
        }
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
    static boolean plan(Context c,int id){return plan(c,id,0);}
    static JobInfo jobInfo(Context c,int id,long delay){
        JobInfo.Builder b=new JobInfo.Builder(id,new ComponentName(c,BackupJob.class));
        if(Build.VERSION.SDK_INT>=28)b.setRequiredNetwork(new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build());
        else b.setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY);
        b.setRequiresCharging(prefs(c).getBoolean("charging",false));
        b.setRequiresBatteryNotLow(prefs(c).getBoolean("protect",true));
        if(id==MANUAL&&Build.VERSION.SDK_INT>=34)b.setUserInitiated(true);
        else if(id==PERIOD)b.setPeriodic(15*60000L).setPersisted(true);
        else{
            // Keep a delayed retry or continuation across a device reboot.
            // No credentials or file metadata are attached to a system job.
            b.setBackoffCriteria(60000,JobInfo.BACKOFF_POLICY_EXPONENTIAL).setMinimumLatency(delay);
            if(id==ONCE&&delay>0)b.setPersisted(true);
        }
        return b.build();
    }
    static boolean plan(Context c,int id,long delay){
        try{
            JobScheduler js=c.getSystemService(JobScheduler.class);
            return js.schedule(jobInfo(c,id,delay))==JobScheduler.RESULT_SUCCESS;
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
        JobScheduler js=c.getSystemService(JobScheduler.class);
        JobInfo pending=js.getPendingJob(ONCE);
        if(js.getPendingJob(MANUAL)!=null||pending!=null&&pending.getMinLatencyMillis()==0)return;
        if(!plan(c,ONCE))prefs(c).edit().putString("status","系统未能安排单次任务，将随周期检查").apply();
    }
    static synchronized void watch(Context context){
        Context c=context.getApplicationContext();
        if(watcher!=null||!enabled(c)||prefs(c).getBoolean("paused",false))return;
        watcher=new ConnectivityManager.NetworkCallback(){
            boolean first=wireless(c)!=null;
            @Override public void onAvailable(Network network){
                if(!first)new Handler(Looper.getMainLooper()).postDelayed(()->{
                    synchronized(BackupJob.class){if(watcher==this&&active.isEmpty())now(c);}
                },3500);first=false;
            }
            @Override public void onLost(Network n){first=false;}
        };
        try{c.getSystemService(ConnectivityManager.class).registerNetworkCallback(new NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(),watcher);}
        catch(Exception e){watcher=null;}
    }
    static synchronized void stop(Context c,boolean forget){
        SharedPreferences p=prefs(c);
        p.edit().putBoolean("paused",true).putString("status","已暂停").remove("requested").remove("interruptions").remove("nextDelay").commit();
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
            if(!active.isEmpty())return false;
            JobScheduler js=getSystemService(JobScheduler.class);
            if(params.getJobId()!=MANUAL&&js.getPendingJob(MANUAL)!=null)return false;
            if(params.getJobId()!=ONCE)js.cancel(ONCE);
            prefs(this).edit().remove("requested").remove("nextDelay").apply();
            if(params.getJobId()==MANUAL)announce(params,"正在核对目录");
            watch(this);
            Run r=new Run(this,params);active.put(params.getJobId(),r);
            queue.execute(()->{
                boolean retry=r.execute();
                new Handler(Looper.getMainLooper()).post(()->{
                    synchronized(BackupJob.class){
                        if(active.get(params.getJobId())!=r)return;
                        active.remove(params.getJobId());
                        jobFinished(params,false);
                        // A periodic job or a user-initiated job cannot reliably
                        // schedule an immediate network retry via jobFinished.
                        SharedPreferences p=prefs(this);
                        if(!enabled(this)||p.getBoolean("paused",false))return;
                        int failures=BackupPolicy.interruptions(p.getInt("interruptions",0),retry);
                        long delay=BackupPolicy.delay(p.getBoolean("requested",false),r.more,failures,
                            r.retryAt,System.currentTimeMillis());
                        SharedPreferences.Editor edit=p.edit().remove("requested").putInt("interruptions",failures);
                        if(delay!=BackupPolicy.NONE){
                            if(plan(this,ONCE,delay))edit.putLong("nextDelay",delay);
                            else edit.putString("status","系统未能安排重试，将随周期检查");
                        }
                        edit.apply();
                    }
                });
            });
            return true;
        }
    }
    @Override public boolean onStopJob(JobParameters params){
        synchronized(BackupJob.class){
            Run r=active.remove(params.getJobId());
            if(r!=null){
                r.status("系统暂停 · 下次自动续传");
                if(Build.VERSION.SDK_INT>=31)r.event("系统暂停，原因码 "+params.getStopReason());
                else r.event("系统暂停");
                r.cancel();
            }
            return r!=null&&params.getJobId()!=MANUAL;
        }
    }
    static class Halt extends RuntimeException{}
    static class StopSample extends RuntimeException{}
    static class Run {
        final BackupJob service;
        final Context c;final SharedPreferences p;
        final JobParameters job;
        volatile boolean cancelled;
        volatile Link link;
        Network net;String ssid;
        long nextCheck;
        long retryAt;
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
        // Keep only short local categories. Never pass file names, SSIDs,
        // addresses, server messages or exception text into the event trail.
        void event(String category){
            synchronized(BackupJob.class){
                if(cancelled||!enabled(c))return;
                String[] lines=p.getString("events","").split("\n");
                StringBuilder history=new StringBuilder(time()).append("  ").append(category);
                for(int i=0;i<Math.min(4,lines.length);i++)if(!lines[i].isEmpty())history.append('\n').append(lines[i]);
                p.edit().putString("events",history.toString()).apply();
            }
        }
        boolean unavailable(String category,String message,boolean retry){
            event(category);status(message);return retry;
        }
        void stats(Ledger l){
            int ok=l.count("state='ok'"),missing=l.count("state='missing'"),
                errors=l.count("(state IN ('retry','error') OR (state IN ('audit','probe') AND attempts>0))");
            int total=l.count("1");
            String summary="已确认 "+ok+" / "+total+" 张   ·   待传或核对 "+(total-ok-errors-missing)+" 张\n副本缺失或变更 "+missing+" 张   ·   异常 "+errors+" 张";
            if(l.ignored>0||l.recent>0)summary+="\n忽略 "+l.ignored+" 项   ·   等待写入稳定 "+l.recent+" 项";
            synchronized(BackupJob.class){
                if(!cancelled&&enabled(c))p.edit().putString("summary",summary).putString("details",l.failures()).apply();
            }
        }
        int sampleIdle(Ledger l)throws Exception{
            if(!sampleEnabled(p)||!pluggedIn(c))return 0;
            try{
                Ledger.Sample sample=l.sample(System.currentTimeMillis(),()->{
                    boolean recheck=SystemClock.elapsedRealtime()>=nextCheck;
                    guard();
                    if(!sampleEnabled(p)||(recheck&&!pluggedIn(c)))throw new StopSample();
                });
                if(sample==null)return 0;
                synchronized(BackupJob.class){
                    if(!cancelled&&enabled(c))
                        p.edit().putString("lastSample",time()+"  "+sample.summary()).apply();
                }
                event("手机原片抽查 · "+sample.summary());
                return sample.unreadable;
            }catch(StopSample stopped){
                event("手机原片抽查已暂停");
                return 0;
            }
        }
        void finishCheck(boolean successful){
            // Release the read-only run even if nothing was due. Delayed items
            // remain audit/probe in SQLite without blocking ordinary backups.
            synchronized(BackupJob.class){
                if(cancelled||!enabled(c))return;
                SharedPreferences.Editor done=p.edit().remove("checking");
                if(successful)done.putString("lastAudit",time());
                done.commit();
            }
        }
        boolean execute(){
            deadline=SystemClock.elapsedRealtime()+330000;
            try{
                trusted=p.getBoolean("trusted",false);
                ssid=p.getString("ssid","");net=wireless(c);
                if(!trusted&&(!precise(c)||!background(c)))return unavailable("位置授权不足","需要精确位置和后台位置权限以核对 Wi-Fi",false);
                if(net==null)return unavailable("Wi-Fi 不可用","等待 Wi-Fi · 请检查网络和 VPN 设置",true);
                if(!trusted&&(ssid.isEmpty()||!ssid.equals(wifi(c))))return unavailable("指定网络不匹配","等待指定 Wi-Fi · 请检查网络和系统位置开关",false);
                if(Build.VERSION.SDK_INT>=28&&!net.equals(job.getNetwork()))return unavailable("路由尚未就绪","等待 Wi-Fi 路由",true);
                guard();
                try{link=unlock(p.getString("secret",""));}catch(Exception e){return unavailable("配对信息失效","无法读取配对信息，请重新配对",false);}
                Uri tree=Uri.parse(p.getString("tree",""));
                // A resumed batch can skip enumeration, but never the grant.
                if(!hasReadGrant(c,tree))
                    return unavailable("目录授权失效","目录授权已失效，请重新授权原备份目录",false);
                status("正在检查相机目录");
                try(Ledger l=new Ledger(c,Base64.getEncoder().encodeToString(link.pin))){
                    long continuation=p.getLong("continuation",0);
                    boolean auditing=p.getBoolean("audit",false);
                    boolean repair=!auditing&&p.getBoolean("repair",false);
                    boolean checking=BackupPolicy.checkOnly(auditing,p.getBoolean("checking",false),repair);
                    if(continuation!=0&&!auditing&&!repair)l.generation=continuation;
                    if(l.generation==0||l.count("1")==0)l.scan(tree,this::guard,checking,repair);
                    guard();
                    if(auditing){
                        l.exec(Ledger.AUDIT,l.generation);
                        p.edit().remove("audit").putBoolean("checking",true).commit();
                    }
                    if(repair){
                        l.exec(Ledger.REPAIR,l.generation);
                        p.edit().remove("repair").remove("checking").commit();
                    }
                    if(continuation!=l.generation)p.edit().putString("lastScan",time()).apply();
                    stats(l);
                    try{
                        // A manual audit must never upload an unrelated queued photo.
                        String states=checking?"('audit','probe')":"('pending','retry','sending','audit','probe')";
                        int due=l.count("state IN "+states+" AND retry<="+System.currentTimeMillis());
                        if(due==0){
                            if(checking){
                                finishCheck(false);
                                status(l.count("state IN ('audit','probe')")>0?
                                    "有副本待重试核对，未上传照片":"没有待核对的副本，未上传照片");
                                return false;
                            }
                            if(l.recent>0)more=true;
                            else retryAt=l.retryAt(checking);
                            // Only spend idle time on an optional local read.
                            // Never extend a repair, continuation or manual audit.
                            int unread=!repair&&!more&&continuation==0&&retryAt==0?sampleIdle(l):0;
                            int missing=l.count("state='missing'");
                            if(missing>0)status("有 "+missing+" 张副本缺失或变更 · 确认后才会补传");
                            else if(unread>0)status("手机抽查有 "+unread+" 张未读，保留上次确认");
                            else if(retryAt>0)status("部分照片等待自动重试，请查看详情");
                            else status(l.count("state<>'ok'")>0?"有未完成项，请查看详情":l.recent>0?"等待新照片写入稳定":"检查完成 · 无新增");
                            return false;
                        }
                        status("正在连接已配对电脑");
                        boolean audit=connect();
                        if(!audit)l.exec("UPDATE tasks SET state='error',reason='请升级电脑端后再核对' WHERE seen=? AND state IN ('audit','probe')",l.generation);
                        SendPhotos sender=new SendPhotos(c.getContentResolver(),link,this::guard);
                        byte[] buffer=new byte[SendPhotos.CHUNK];
                        while(true){
                            guard();
                            try(Cursor cur=l.next(checking)){
                                if(!cur.moveToFirst())break;
                                do{
                                    guard();
                                    if(sender.index>=384){more=true;break;}
                                    String uri=cur.getString(0),state=cur.getString(4);
                                    SendPhotos.Item it=new SendPhotos.Item();
                                    it.uri=Uri.parse(uri);it.name=cur.getString(1);it.size=cur.getLong(2);it.modified=cur.getLong(3);
                                    boolean verify=BackupPolicy.verifyOnly(state);
                                    status((verify?"核对副本  ":"正在备份  ")+(sender.index+1)+" / "+due);
                                    sender.index++;
                                    try{
                                        if(verify){
                                            if(!audit){status("电脑端需升级到 v0.8 后才能核对");return false;}
                                            sender.fingerprint(it,buffer);
                                            String result=new JSONObject(link.call("CHECK "+it.hash+" "+it.size)).getString("status");
                                            if(!verified(result)){
                                                l.exec("UPDATE tasks SET state='missing',reason='电脑副本缺失或内容已变化',attempts=0,retry=0,updated=? WHERE uri=?",System.currentTimeMillis(),uri);
                                                continue;
                                            }
                                        }else{
                                            l.exec("UPDATE tasks SET state='sending' WHERE uri=?",uri);
                                            sender.progressUpdate=offset->l.exec("UPDATE tasks SET offset=? WHERE uri=?",offset,uri);
                                            sender.upload(it,buffer);
                                        }
                                        guard();
                                        l.complete(it);
                                        if(!verify&&!cancelled)p.edit().putString("lastSaved",time()).apply();
                                    }catch(SendPhotos.Rejected e){
                                        if(cancelled)throw new Halt();
                                        String why=e.getMessage();
                                        sender.errors++;
                                        l.error(it,state,why,e.kind!=SendPhotos.Failure.PERMANENT);
                                        if(e.kind==SendPhotos.Failure.STORAGE)
                                            return unavailable("电脑存储或接收受限",why+" · 已停止本批",false);
                                    }
                                }while(cur.moveToNext());
                            }
                            if(more)break;
                        }
                        if(!"done".equals(new JSONObject(link.call("DONE")).getString("status")))throw new IOException();
                        if(checking&&!more){
                            boolean complete=audit&&sender.errors==0&&l.count("state IN ('audit','probe','error')")==0;
                            finishCheck(complete);
                            int missing=l.count("state='missing'");
                            status(!complete?"核对未全部完成，请查看详情":missing>0?
                                "核对发现 "+missing+" 张副本缺失或变更 · 未上传照片":"副本核对完成 · 未上传照片");
                        }else status(more?"本批进度已保存，等待续传":"本轮完成 · "+sender.summary());
                        if(sender.errors>0)event("文件处理失败 "+sender.errors+" 张");
                        if(!checking&&l.recent>0)more=true;
                        if(!more)retryAt=l.retryAt(checking);
                        return false;
                    }finally{
                        if(!cancelled){
                            if(more&&l.recent==0)p.edit().putLong("continuation",l.generation).commit();
                            else p.edit().remove("continuation").commit();
                            stats(l);
                        }
                    }
                }
            }catch(Halt e){return unavailable(more?"已保存批次进度":"运行条件变化",more?"已暂停 · 等待下次自动续传":"网络或电量条件变化 · 等待恢复",!more);}
            catch(Ledger.DirectoryPending e){
                return e.writing
                    ?unavailable("照片正在写入","等待照片写入完成 · 已保留请求，稍后重试",true)
                    :unavailable("目录尚未就绪","未能完整读取目录 · 已保留上次进度，稍后重试",true);
            }
            catch(FileNotFoundException|SecurityException e){return unavailable("目录不可访问","无法访问目录或权限失效，请检查授权",false);}
            catch(javax.net.ssl.SSLHandshakeException e){return unavailable("证书验证失败","电脑证书验证失败，请核对时间和配对",false);}
            catch(android.database.SQLException e){return unavailable("本地记录异常","手机备份记录写入失败，请检查可用空间",false);}
            catch(EOFException e){return unavailable("连接关闭","连接被关闭，请确认电脑仍已配对",true);}
            catch(java.net.SocketTimeoutException e){return unavailable("连接超时","电脑响应超时 · 稍后自动重试",true);}
            catch(IOException e){return unavailable("电脑离线或网络中断","电脑离线或连接中断 · 稍后自动重试",true);}
            catch(Exception e){return unavailable("未知异常","任务未完成，请检查版本与本机诊断",false);}
            finally{if(link!=null)link.close();}
        }
    }
}
