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
      public string ip,parent,pfx,token,peer,adapter;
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
  }

  partial class MainWindow {
    BackupStore homeStore;
    SyncSession homeSession;
    readonly Timer homeTimer=new Timer{Interval=30000};
    string homeMessage="";
    Catalog.Ticket[] homeBatch;
    bool receiving,reserving;
    void HomeInit(){
      homeStore=new BackupStore(user);
      homeTimer.Tick+=delegate{
        var old=homeSession;HomeRestore();
        if(old!=homeSession)Send(new{type="homeUpdate"});
      };
      homeTimer.Start();
      HomeRestore();
    }
    void HomeClose(){
      var s=homeSession;homeSession=null;receiving=false;reserving=false;
      if(s!=null)s.Dispose();
    }
    void HomeRestore(){
      if(!homeStore.Exists)return;
      try{
        if(homeStore.record==null)homeStore.Read();
        var data=homeStore.record;
        if(data.paused){homeMessage="自动接收已暂停";return;}
        if(!Directory.Exists(Path.Combine(data.parent,"拾帧手机原片"))){HomeClose();throw new IOException();}
        var nets=SyncSession.Networks();
        var adapter=nets.FirstOrDefault(a=>a.ip==data.ip&&(String.IsNullOrEmpty(data.adapter)||a.adapter==data.adapter));
        if(adapter==null&&!string.IsNullOrEmpty(data.adapter))adapter=nets.FirstOrDefault(a=>a.adapter==data.adapter);
        if(homeSession!=null&&!homeSession.Stopped){
          if(adapter!=null&&adapter.ip==data.ip)return;
          HomeClose();
        }
        if(adapter==null)throw new IOException();
        HomeListen(adapter,data.parent);
        if(data.adapter!=adapter.adapter||data.ip!=adapter.ip){data.adapter=adapter.adapter;data.ip=adapter.ip;homeStore.Save();}
      }catch{homeMessage="未能恢复接收，请检查原网卡、地址、端口和磁盘。每 30 秒重试。";}
    }
    void HomeListen(SyncSession.Port net,string parent){
      var box=new Inbox(parent);catalog.MigrateInbox(user,box.root);
      SyncSession s=null;
      s=new SyncSession(catalog,net,new string[0],new string[0],(action,id,value)=>{
        try{BeginInvoke(new Action(()=>{
          if(s!=homeSession||IsDisposed)return;
          if(action=="expired"){
            HomeClose();homeMessage="配对已过期或网络已断开";
            if(!homeStore.Exists)homeStore.record=null;
          }else if(action=="reserved"){reserving=true;homeMessage="请在手机上完成授权并确认，十分钟后自动取消";}else if(action=="connected"){
            reserving=false;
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
        reserving=reserving,code=listening&&!paired&&!reserving?homeSession.code:null,waiting=paired&&d!=null?catalog.Waiting(Path.Combine(d.parent,"拾帧手机原片")):0,tray=trayMode,startup=AutoStart(),warning=homeSession==null?"":homeSession.Warning};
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
        case "homeOff":HomeClose();homeBatch=null;homeStore.Delete();homeMessage="已解除配对，已接收的原片仍在电脑";break;
        case "homePause":case "homeResume":
          if(!homeStore.Exists||homeStore.record==null)throw new IOException("请重新配对");
          HomeClose();homeStore.record.paused=m["op"]=="homePause";homeStore.Save();HomeRestore();break;
        case "homeAck":if(homeBatch!=null)catalog.AckInbox(homeBatch);homeBatch=null;break;
        case "tray":ToggleTray();break;
        case "startup":SetAutoStart(!AutoStart());break;
      }
      return HomeStatus();
    }
    async Task<bool> HomeImport(){
      if(busy||sharing!=null||receiving||!homeStore.Exists||homeStore.record==null)return false;
      string root=Path.Combine(homeStore.record.parent,"拾帧手机原片");
      if(!Directory.Exists(root))return false;
      var box=new Inbox(homeStore.record.parent);
      var batch=await Task.Run(()=>catalog.SelectInbox(box.root));
      if(busy||sharing!=null||receiving||IsDisposed||homeStore.record==null||batch.Length==0)return false;
      homeBatch=batch;
      await Import(batch.Select(t=>t.file).Distinct(StringComparer.OrdinalIgnoreCase).ToArray(),box,true);
      return true;
    }
  }
}
