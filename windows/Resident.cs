using System;
using System.IO;
using System.Windows.Forms;
using System.Net;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Text;
using Microsoft.Win32;

namespace Shizhen {
  partial class MainWindow {
    NotifyIcon tray;
    bool trayMode,quitting;
    const string RunPath=@"Software\Microsoft\Windows\CurrentVersion\Run";
    string TrayFile {get{return Path.Combine(user,"tray.enabled");}}
    void ToggleTray(){
      if(trayMode)File.Delete(TrayFile);else File.WriteAllText(TrayFile,"1");
      trayMode=!trayMode;
    }
    bool AutoStart(){
      using(var k=Registry.CurrentUser.OpenSubKey(RunPath))return k!=null&&k.GetValue("ShizhenBackup")!=null;
    }
    void SetAutoStart(bool enable){
      using(var k=Registry.CurrentUser.CreateSubKey(RunPath)){
        if(!enable)k.DeleteValue("ShizhenBackup",false);
        else{
          var path=Environment.GetEnvironmentVariable("SHIZHEN_LAUNCHER");
          if(String.IsNullOrEmpty(path)||!File.Exists(path))path=Application.ExecutablePath;
          k.SetValue("ShizhenBackup","\""+path+"\" --tray");
        }
      }
    }
    void RestoreWindow(){Show();WindowState=FormWindowState.Normal;Activate();}
    void InitResident(){
      trayMode=File.Exists(TrayFile);
      var menu=new ContextMenuStrip();
      menu.Items.Add("打开拾帧",null,(s,e)=>RestoreWindow());
      menu.Items.Add("停止接收并退出",null,(s,e)=>{quitting=true;Close();});
      tray=new NotifyIcon{Text="拾帧 · 本地选片与备份",Icon=Icon,ContextMenuStrip=menu,Visible=true};
      tray.DoubleClick+=(s,e)=>RestoreWindow();
      FormClosing+=(s,e)=>{
        if(!quitting&&trayMode&&e.CloseReason==CloseReason.UserClosing){e.Cancel=true;Hide();}
      };
      if(Environment.GetCommandLineArgs().Length==2&&Environment.GetCommandLineArgs()[1]=="--tray")Hide();
    }
    void DisposeResident(){if(tray!=null){tray.Visible=false;tray.Dispose();}}
  }

  sealed partial class SyncSession {
    UdpClient discovery;
    string reserved;
    DateTime reservation;
    public string Warning {get{
      if(certificate.NotAfter<DateTime.Now.AddDays(30))return "电脑证书即将到期或已到期，请重新配对";
      return discovery==null&&!IPAddress.IsLoopback(host)?"局域网发现不可用，仍可按原地址连接":"";
    }}
    // The phone sends a random challenge on the paired port. No file,
    // password, certificate or stable identifier is sent over UDP.
    internal byte[] DiscoveryReply(byte[] question,IPAddress source){
      if(question.Length!=40||Encoding.ASCII.GetString(question,0,8)!="SHIZHEN8")return null;
      var a=source.GetAddressBytes();var h=host.GetAddressBytes();
      if(a.Length!=4)return null;
      for(int i=0;i<4;i++)if((a[i]&mask[i])!=(h[i]&mask[i]))return null;
      using(var mac=new HMACSHA256(Encoding.ASCII.GetBytes(token)))return mac.ComputeHash(question);
    }
    void Discovery(){
      if(IPAddress.IsLoopback(host)||home==null)return;
      try{
        var udp=new UdpClient(home.record.port);
        discovery=udp;
        new System.Threading.Thread(()=>{
          var ep=new IPEndPoint(IPAddress.Any,0);
          try{
            while(!disposed){
              var q=udp.Receive(ref ep);
              if(peer==null||disposed)continue;
              var reply=DiscoveryReply(q,ep.Address);
              if(reply!=null)udp.Send(reply,reply.Length,ep);
            }
          }catch(ObjectDisposedException){}catch(SocketException){}
          finally{udp.Close();discovery=null;}
        }){IsBackground=true}.Start();
      }catch(SocketException){}
    }
  }
}
