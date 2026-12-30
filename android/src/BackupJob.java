package app.shizhen.lan;

import android.app.job.*;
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
    static final int PERIOD=707,ONCE=708;
    static final String KEY="shizhen.home.07", LOG="backup07.db";
    static final ExecutorService queue=Executors.newSingleThreadExecutor();
    static final Map<Integer,Run> active=new HashMap<>();
    static ConnectivityManager.NetworkCallback watcher;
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
    static boolean plan(Context c,int id){
        try{
            JobScheduler js=c.getSystemService(JobScheduler.class);
            JobInfo.Builder b=new JobInfo.Builder(id,new ComponentName(c,BackupJob.class));
            if(Build.VERSION.SDK_INT>=28)b.setRequiredNetwork(new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build());
            else b.setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY);
            if(id==PERIOD)b.setPeriodic(15*60000L).setPersisted(true);
            else b.setBackoffCriteria(60000,JobInfo.BACKOFF_POLICY_EXPONENTIAL);
            return js.schedule(b.build())==JobScheduler.RESULT_SUCCESS;
        }catch(Exception e){return false;}
    }
    static synchronized void restore(Context c){
        if(!enabled(c)||prefs(c).getBoolean("paused",false))return;
        if(c.getSystemService(JobScheduler.class).getPendingJob(PERIOD)==null)start(c);
        else watch(c);
    }
    static synchronized void now(Context c){
        if(enabled(c)&&!prefs(c).getBoolean("paused",false)&&active.isEmpty())plan(c,ONCE);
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
        JobScheduler js=c.getSystemService(JobScheduler.class);js.cancel(PERIOD);js.cancel(ONCE);
        if(watcher!=null){
            try{c.getSystemService(ConnectivityManager.class).unregisterNetworkCallback(watcher);}catch(Exception ignored){}
            watcher=null;
        }
        if(forget){
            String tree=p.getString("tree","");
            p.edit().clear().commit();
            try{c.getContentResolver().releasePersistableUriPermission(Uri.parse(tree),Intent.FLAG_GRANT_READ_URI_PERMISSION);}catch(Exception ignored){}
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
            if(!enabled(this)||prefs(this).getBoolean("paused",false)||!active.isEmpty())return false;
            watch(this);
            Run r=new Run(this,params);active.put(params.getJobId(),r);
            queue.execute(()->{
                boolean retry=r.execute();
                new Handler(Looper.getMainLooper()).post(()->{
                    synchronized(BackupJob.class){
                        if(active.get(params.getJobId())!=r)return;
                        active.remove(params.getJobId());
                        jobFinished(params,retry&&params.getJobId()==ONCE);
                        if(r.more)now(this);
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
            return r!=null;
        }
    }
    static class Halt extends RuntimeException{}
    static class Run {
        final Context c;final SharedPreferences p;
        final JobParameters job;
        volatile boolean cancelled;
        volatile Link link;
        Network net;String ssid;
        long nextCheck;
        boolean more;
        Run(Context context,JobParameters j){c=context.getApplicationContext();p=prefs(c);job=j;}
        void cancel(){cancelled=true;Link l=link;if(l!=null)new Thread(l::close).start();}
        void status(String text){
            synchronized(BackupJob.class){
                if(!cancelled&&enabled(c)&&!p.getBoolean("paused",false))
                    p.edit().putString("status",new SimpleDateFormat("MM-dd HH:mm",Locale.CHINA).format(new Date())+"  "+text).apply();
            }
        }
        void guard(){
            if(cancelled)throw new Halt();
            long t=SystemClock.elapsedRealtime();if(t<nextCheck)return;
            nextCheck=t+900;
            if(net==null||!net.equals(wireless(c))||!background(c)||!ssid.equals(wifi(c)))throw new Halt();
        }
        boolean execute(){
            try{
                ssid=p.getString("ssid","");net=wireless(c);
                if(!precise(c)||!background(c)){status("需要精确位置和后台位置权限以核对 Wi-Fi");return false;}
                if(ssid.isEmpty()||net==null||!ssid.equals(wifi(c))){status("等待指定 Wi-Fi · 请检查系统位置开关");return false;}
                if(Build.VERSION.SDK_INT>=28&&!net.equals(job.getNetwork())){status("等待家庭 Wi-Fi 路由");return true;}
                guard();
                try{link=unlock(p.getString("secret",""));}catch(Exception e){status("无法读取配对信息，请重新配对");return false;}
                link.route=net::bindSocket;
                Uri tree=Uri.parse(p.getString("tree",""));
                Uri children=DocumentsContract.buildChildDocumentsUriUsingTree(tree,DocumentsContract.getTreeDocumentId(tree));
                String[] fields={Document.COLUMN_DISPLAY_NAME,Document.COLUMN_SIZE,Document.COLUMN_LAST_MODIFIED,Document.COLUMN_DOCUMENT_ID,Document.COLUMN_MIME_TYPE};
                SendPhotos sender=new SendPhotos(c.getContentResolver(),link,this::guard);
                status("正在检查相机目录");
                int cached=0,recent=0;
                try(SQLiteDatabase db=c.openOrCreateDatabase(LOG,MODE_PRIVATE,null)){
                    db.execSQL("CREATE TABLE IF NOT EXISTS sent (uri TEXT PRIMARY KEY, bytes INTEGER, stamp INTEGER, digest TEXT)");
                    HashMap<String,String> done=new HashMap<>();
                    try(Cursor rows=db.rawQuery("SELECT uri,bytes,stamp FROM sent",null)){
                        while(rows.moveToNext())done.put(rows.getString(0),rows.getLong(1)+":"+rows.getLong(2));
                    }
                    try(Cursor cur=c.getContentResolver().query(children,fields,null,null,null)){
                        if(cur==null){status("无法读取目录，请检查授权");return false;}
                        while(cur.moveToNext()){
                            guard();
                            if(Document.MIME_TYPE_DIR.equals(cur.getString(4)))continue;
                            Uri uri=DocumentsContract.buildDocumentUriUsingTree(tree,cur.getString(3));
                            long stamp=cur.getLong(2),size=cur.getLong(1);
                            if(stamp>0&&size>0&&(size+":"+stamp).equals(done.get(uri.toString()))){cached++;continue;}
                            if(stamp>0&&stamp<=System.currentTimeMillis()&&System.currentTimeMillis()-stamp<8000){recent++;continue;}
                            sender.append(uri,cur);
                        }
                    }
                    if(sender.files.isEmpty()){status((recent>0?"新拍 "+recent+" 项待写入稳定，下轮检查":"无新增")+" · 已跳过 "+cached+" 张 · 忽略 "+sender.ignored+" 项");return false;}
                    guard();status("正在连接电脑");
                    if(new JSONObject(link.connect()).getInt("protocol")!=7)throw new IOException();
                    byte[] buffer=new byte[SendPhotos.CHUNK];long start=SystemClock.elapsedRealtime();
                    for(SendPhotos.Item it:sender.files){
                        guard();
                        if(SystemClock.elapsedRealtime()-start>360000){more=true;break;}
                        status("备份中  "+(sender.index+1)+" / "+sender.files.size());
                        try{
                            long before=it.size;
                            sender.upload(it,buffer);
                            guard();
                            if(before==it.size&&it.modified>0)db.execSQL("INSERT OR REPLACE INTO sent VALUES(?,?,?,?)",new Object[]{it.uri.toString(),it.size,it.modified,it.hash});
                        }catch(SendPhotos.Rejected e){sender.errors++;sender.lastError=e.getMessage();}
                        sender.index++;
                    }
                    link.call("DONE");
                    status(sender.summary()+" · 跳过 "+cached+" 张 · 忽略 "+sender.ignored+" 项"+(sender.errors>0?" · "+sender.lastError:""));
                    return false;
                }
            }catch(Halt e){status("已离开家庭 Wi-Fi · 等待续传");return false;}
            catch(SecurityException e){status("授权失效，请检查位置权限或重新选择目录");return false;}
            catch(Exception e){status("电脑离线或连接中断 · 稍后自动重试");return true;}
            finally{if(link!=null)link.close();}
        }
    }
}
