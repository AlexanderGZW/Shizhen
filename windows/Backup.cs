using System;
using System.IO;
using System.Linq;
using System.Text;
using System.Security.Cryptography;
using System.Web.Script.Serialization;
using System.Threading.Tasks;
using System.Collections.Generic;
using System.Windows.Forms;

namespace Shizhen {
  // Only a successfully paired receiver is persisted. Protect the entire record
  // (including the private key and client credential) for this Windows user.
  sealed class BackupStore {
    public sealed class Data {
      public string ip,parent,pfx,token,peer;
      public int port;
      public bool paused;
    }
    internal Data record;
    readonly string path;
    readonly object gate=new object();
    internal BackupStore(string dir){path=Path.Combine(dir,"home07.bin");}
    internal bool Exists{get{return File.Exists(path);}}
    internal void Read(){
      var bytes=ProtectedData.Unprotect(File.ReadAllBytes(path),null,DataProtectionScope.CurrentUser);
      record=new JavaScriptSerializer().Deserialize<Data>(Encoding.UTF8.GetString(bytes));
      if(record==null||string.IsNullOrEmpty(record.peer)||record.port<=0)throw new IOException();
    }
    internal void Save(){
      lock(gate){
        var bytes=Encoding.UTF8.GetBytes(new JavaScriptSerializer().Serialize(record));
        File.WriteAllBytes(path+".tmp",ProtectedData.Protect(bytes,null,DataProtectionScope.CurrentUser));
        if(File.Exists(path))File.Replace(path+".tmp",path,null);else File.Move(path+".tmp",path);
      }
    }
    internal void Delete(){
      lock(gate){File.Delete(path);File.Delete(path+".tmp");File.Delete(path+".queue");record=null;}
    }
    // Append only after the receiver has a complete file. A restart before
    // catalog commit will replay this list through the existing catalog cache.
    internal void Queue(string filename){
      lock(gate)File.AppendAllText(path+".queue",Path.GetFileName(filename)+"\n",Encoding.UTF8);
    }
    internal string[] Pending(){
      lock(gate)return !File.Exists(path+".queue")?new string[0]:File.ReadAllLines(path+".queue");
    }
    internal void Ack(int n){
      lock(gate){
        var rest=Pending().Skip(n).ToArray();
        if(rest.Length==0)File.Delete(path+".queue");
        else{File.WriteAllLines(path+".tmp",rest,Encoding.UTF8);File.Replace(path+".tmp",path+".queue",null);}
      }
    }
  }

  partial class MainWindow {
    BackupStore homeStore;
    SyncSession homeSession;
    readonly Timer homeTimer=new Timer{Interval=30000};
    string homeMessage="";
    int homeBatch;
    bool receiving;
    void HomeInit(){
      homeStore=new BackupStore(user);
      homeTimer.Tick+=delegate{HomeRestore();};
      homeTimer.Start();
      HomeRestore();
    }
    void HomeClose(){
      var s=homeSession;homeSession=null;receiving=false;
      if(s!=null)s.Dispose();
    }
    void HomeRestore(){
      if(homeSession!=null&&!homeSession.Stopped||!homeStore.Exists)return;
      try{
        if(homeStore.record==null)homeStore.Read();
        var data=homeStore.record;
        if(data.paused){homeMessage="自动接收已暂停";return;}
        if(!Directory.Exists(Path.Combine(data.parent,"拾帧手机原片")))throw new IOException();
        var adapter=SyncSession.Networks().FirstOrDefault(a=>a.ip==data.ip);
        if(adapter==null)throw new IOException();
        HomeListen(adapter,data.parent);
      }catch{homeMessage="未能恢复接收，请检查原网卡、地址、端口和磁盘。每 30 秒重试。";}
    }
    void HomeListen(SyncSession.Port net,string parent){
      var box=new Inbox(parent);
      SyncSession s=null;
      s=new SyncSession(catalog,net,new string[0],new string[0],(action,id,value)=>{
        try{BeginInvoke(new Action(()=>{
          if(s!=homeSession||IsDisposed)return;
          if(action=="expired"){
            HomeClose();homeMessage="配对已过期或网络已断开";
            if(!homeStore.Exists)homeStore.record=null;
          }else if(action=="connected"){
            receiving=true;homeMessage="手机已连接 · 正在核对增量";
          }else if(action=="idle"||action=="delivered"){
            receiving=false;
            homeMessage="上次连接 "+DateTime.Now.ToString("MM-dd HH:mm")+" · 等待下一次备份";
          }else if(action=="received"){
            homeMessage="正在接收 · 本批已核对 "+id+" 张";
          }else return;
          Send(new{type="homeUpdate"});
        }));}catch(InvalidOperationException){}
      },box,homeStore);
      homeSession=s;
      homeMessage=homeStore.Exists?"自动接收已启用 · 等待手机":"等待手机扫码 · 两分钟内有效";
    }
    object HomeStatus(){
      var d=homeStore.record;
      bool listening=homeSession!=null&&!homeSession.Stopped;
      bool paired=homeStore.Exists;
      return new{paired=paired,active=listening,paused=d!=null&&d.paused,receiving=receiving,
        note=homeMessage,ip=d==null?"":d.ip,root=d==null?"":Path.Combine(d.parent,"拾帧手机原片"),
        code=listening&&!paired?homeSession.code:null,waiting=paired?homeStore.Pending().Length:0};
    }
    object HomeAction(Dictionary<string,string> m){
      switch(m["op"]){
        case "homeStart":
          if(homeStore.Exists||homeSession!=null&&!homeSession.Stopped)throw new IOException("已开启家庭备份");
          var net=SyncSession.Networks().FirstOrDefault(x=>x.ip==m["ip"]);
          if(net==null)throw new IOException("请重新选择家庭网络");
          string parent=PickFolder.Open(Handle,true);
          if(parent==null)return null;
          HomeListen(net,parent);break;
        case "homeOff":HomeClose();homeStore.Delete();homeMessage="已解除配对，已接收的原片仍在电脑";break;
        case "homePause":case "homeResume":
          if(!homeStore.Exists||homeStore.record==null)throw new IOException("请重新配对");
          HomeClose();homeStore.record.paused=m["op"]=="homePause";homeStore.Save();HomeRestore();break;
        case "homeAck":if(homeBatch>0)homeStore.Ack(homeBatch);homeBatch=0;break;
      }
      return HomeStatus();
    }
    async Task<bool> HomeImport(){
      if(busy||sharing!=null||receiving||!homeStore.Exists||homeStore.record==null)return false;
      var box=new Inbox(homeStore.record.parent);
      var pendingFiles=homeStore.Pending();
      var files=pendingFiles.Where(n=>n.Length>0&&n==Path.GetFileName(n)&&!n.Contains(":")&&supported.Contains(Path.GetExtension(n).ToLowerInvariant()))
        .Distinct(StringComparer.OrdinalIgnoreCase).Select(n=>Path.Combine(box.root,n))
        .Where(n=>File.Exists(n)&&(File.GetAttributes(n)&FileAttributes.ReparsePoint)==0).ToArray();
      if(files.Length==0)return false;
      homeBatch=pendingFiles.Length;
      await Import(files,box,true);return true;
    }
  }
}
