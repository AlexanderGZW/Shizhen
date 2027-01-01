using System;
using System.Collections.Generic;
using System.Drawing;
using System.IO;
using System.Linq;
using System.Runtime.InteropServices;
using System.Security.Cryptography;
using System.Text;
using System.Threading.Tasks;
using System.Web.Script.Serialization;
using System.Windows.Forms;
using Microsoft.Web.WebView2.Core;
using Microsoft.Web.WebView2.WinForms;

namespace Shizhen {
  public class Entry {
    public string id, path, name, folder;
    public long size, modified, version;
  }

  static class PickFolder {
    [ComImport, Guid("DC1C5A9C-E88A-4DDE-A5A1-60F82A20AEF7")] class Dialog {}
    [ComImport, Guid("42f85136-db7e-439c-85f1-e4075d135fc8"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IFileDialog {
      [PreserveSig] int Show(IntPtr hwnd);
      void SetFileTypes();void SetFileTypeIndex();void GetFileTypeIndex();void Advise();void Unadvise();
      void SetOptions(uint flags); void GetOptions(out uint flags);
      void SetDefaultFolder();void SetFolder();void GetFolder();void GetCurrentSelection();
      void SetFileName();void GetFileName();void SetTitle([MarshalAs(UnmanagedType.LPWStr)]string name);
      void SetOkButtonLabel();void SetFileNameLabel();void GetResult(out IShellItem item);
    }
    [ComImport, Guid("43826d1e-e718-42ee-bc55-a1e261c37bfe"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IShellItem{
      void BindToHandler();void GetParent();
      void GetDisplayName(uint kind,[MarshalAs(UnmanagedType.LPWStr)]out string name);
    }
    public static string Open(IntPtr owner,bool inbox=false){
      IFileDialog d=(IFileDialog)new Dialog(); IShellItem i=null;
      try {
        uint flags;d.GetOptions(out flags);d.SetOptions(flags|0x20|0x40|0x02000000);
        d.SetTitle(inbox?"选择本地保存位置 · 将创建「拾帧手机原片」子目录":"选择照片文件夹 · 可粘贴网络共享路径");
        if(d.Show(owner)!=0)return null;
        d.GetResult(out i);string path;i.GetDisplayName(0x80058000,out path);return path;
      } finally { if(i!=null)Marshal.ReleaseComObject(i);Marshal.ReleaseComObject(d); }
    }
  }

  partial class MainWindow:Form {
    const string Home="https://shizhen.invalid/";
    static string web=Path.Combine(AppDomain.CurrentDomain.BaseDirectory,"web");
    static string user=Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),"Shizhen","Library");
    static string registry;
    static readonly string[] supported=new[]{".jpg",".jpeg",".png",".webp",".avif",".bmp",".jfif"}.Concat(Originals.Extensions).ToArray();
    readonly WebView2 view=new WebView2();
    CoreWebView2 core;
    bool busy;
    int albumWrites;
    Catalog catalog;
    SyncSession sharing;
    async Task FinishPhone(SyncSession source){
      if(source==null||source!=sharing||source.receiver==null)return;
      var box=source.receiver;
      EndSharing();
      try{
        string[] files=box.Files();
        if(files.Length==0){Send(new{type="wireless",list=new string[0],stats=box.Stats()});return;}
        await Import(files,box);
      }catch(Exception ex){Send(new{type="error",message="接收结束。可重新导入目标目录。"+ex.Message});}
    }
    void EndSharing(){
      var last=sharing;sharing=null;
      if(last!=null){last.Dispose();Send(new{type="sync",action="ended"});}
    }
    object BeginSharing(Dictionary<string,string> m,RestoreEntry[] restore=null){
      if(busy||sharing!=null&&!sharing.Stopped)throw new IOException("请先停止当前连接或导入");
      // An asynchronous restore list can arrive while a scan or removal
      // is queued on the database worker, before Current() reflects it.
      if(albumWrites>0&&m["op"]!="receive"&&(restore==null||restore.Any(r=>!r.backup)))
        throw new IOException("相册正在更新，请稍后重新选择共享范围。");
      var net=SyncSession.Networks().FirstOrDefault(p=>p.ip==m["ip"]);
      if(net==null)throw new IOException("找不到所选局域网，请重新连接 Wi-Fi。");
      Inbox box=null;
      if(m["op"]=="receive"){
        string parent=PickFolder.Open(Handle,true);
        if(parent==null)return null;
        box=new Inbox(parent);
      }
      SyncSession session=null;
      session=new SyncSession(catalog,net,box==null&&restore==null?m["ids"].Split(','):new string[0],box==null&&restore==null?m["labels"].Split(','):new string[0],(a,id,mark)=>{
        try{BeginInvoke(new Action(async ()=>{
          if(IsDisposed)return;
          if(box!=null&&(a=="delivered"||a=="expired")){await FinishPhone(session);return;}
          if(session==sharing||a=="remote")Send(new{type="sync",action=a,id=id,mark=mark,stats=box==null?null:box.Stats()});
        }));}catch(InvalidOperationException){}
      },box,null,m["op"]=="gallery"||m["op"]=="journey"?m["albumName"]:null,m["op"]=="journey"?m["key"]:null,restore);
      sharing=session;
      if(restore!=null)return new{code=session.code,count=restore.Length};
      if(box!=null)return new{code=session.code,root=box.root};
      return session.code;
    }
    static JavaScriptSerializer Json(){return new JavaScriptSerializer{MaxJsonLength=int.MaxValue};}
    static readonly string[] args=Environment.GetCommandLineArgs().Skip(1).Where(a=>a!="--tray").ToArray();
    [DllImport("user32.dll")]static extern bool SetProcessDpiAwarenessContext(IntPtr value);
    [STAThread]
    static void Main(){
      try{SetProcessDpiAwarenessContext(new IntPtr(-4));}catch{}
      Application.EnableVisualStyles();Application.SetCompatibleTextRenderingDefault(false);
      bool first;
      using(var mutex=new System.Threading.Mutex(true,@"Local\ShizhenCatalog03",out first)){
        if(!first){MessageBox.Show("拾帧已在运行，请先退出旧版或切换至已有窗口。","拾帧");return;}
        Application.Run(new MainWindow());
      }
    }
    public MainWindow(){
      registry=Path.Combine(user,"sources.json");
      Text="拾帧 0.9.6-r16  ·  本地智能选片";
      Icon=Icon.ExtractAssociatedIcon(Application.ExecutablePath);
      BackColor=Color.FromArgb(20,22,23);
      StartPosition=FormStartPosition.CenterScreen;
      Rectangle area=Screen.PrimaryScreen.WorkingArea;
      double scale;
      using(Graphics g=CreateGraphics())scale=g.DpiX/96.0;
      ClientSize=new Size(Math.Min((int)(1440*scale),area.Width-60),Math.Min((int)(900*scale),area.Height-80));
      MinimumSize=new Size(Math.Min(area.Width,(int)(840*scale)),Math.Min(area.Height,(int)(560*scale)));
      view.Dock=DockStyle.Fill;view.DefaultBackgroundColor=BackColor;
      Controls.Add(view);
      Shown+=async delegate{
        try{
          Directory.CreateDirectory(user);
          catalog=await Task.Run(()=>new Catalog(user,registry));
          FormClosed+=delegate{ResetViews();DisposeResident();homeTimer.Stop();HomeClose();if(sharing!=null)sharing.Dispose();Originals.Release();catalog.Dispose();};
          var options=new CoreWebView2EnvironmentOptions("--disable-background-networking --disable-component-update --disable-sync");
          var env=await CoreWebView2Environment.CreateAsync(null,Path.Combine(user,"View"),options);
          await view.EnsureCoreWebView2Async(env);
          core=view.CoreWebView2;
          core.Settings.AreDefaultContextMenusEnabled=false;
          core.Settings.IsStatusBarEnabled=false;
          core.Settings.AreDevToolsEnabled=false;
          core.Settings.IsPasswordAutosaveEnabled=false;
          core.Settings.IsGeneralAutofillEnabled=false;
          core.Settings.AreBrowserAcceleratorKeysEnabled=false;
          core.Settings.IsZoomControlEnabled=false;
          core.NewWindowRequested+=(s,e)=>{e.Handled=true;};
          core.PermissionRequested+=(s,e)=>{e.State=CoreWebView2PermissionState.Deny;};
          core.NavigationStarting+=(s,e)=>{if(e.Uri!=Home+"index.html")e.Cancel=true;};
          core.AddWebResourceRequestedFilter("*",CoreWebView2WebResourceContext.All);
          core.WebResourceRequested+=Resource;
          core.WebMessageReceived+=Incoming;
           
          InitResident();HomeInit();core.Navigate(Home+"index.html");
        }catch(Exception e){ MessageBox.Show("无法打开拾帧。请检查图库目录权限和 WebView2 运行时。"+Environment.NewLine+e.Message,"拾帧"); Close(); }
      };
    }
    static string Mime(string name){
      switch(Path.GetExtension(name).ToLowerInvariant()){
        case ".html":return "text/html; charset=utf-8";
        case ".js": case ".mjs":return "text/javascript; charset=utf-8";
        case ".css":return "text/css";
        case ".txt":return "text/plain; charset=utf-8";
        case ".json":return "application/json";
        case ".wasm":return "application/wasm";
        case ".png":return "image/png";
        case ".bmp":return "image/bmp";
        case ".avif":return "image/avif";
        case ".webp":return "image/webp";
        case ".jpg":case ".jpeg":case ".jfif":return "image/jpeg";
        default:return "application/octet-stream";
      }
    }
    CoreWebView2WebResourceResponse Response(Stream data,int code,string type){
      return core.Environment.CreateWebResourceResponse(data,code,code==200?"OK":"Unavailable",
          "Cache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\nContent-Type: "+type);
    }
    readonly ViewLane[] panes={new ViewLane(),new ViewLane()};
    void ResetViews(){
      for(int i=0;i<panes.Length;i++){
        panes[i].CancelThrough(long.MaxValue);
        panes[i]=new ViewLane();
      }
    }
    // Only read files previously granted through a picker or a drop. No general path API.
    async void Resource(object sender,CoreWebView2WebResourceRequestedEventArgs ev){
      string uri=ev.Request.Uri;
      if(!uri.StartsWith(Home,StringComparison.Ordinal)||ev.Request.Method!="GET"){
        ev.Response=Response(null,403,"text/plain");return;
      }
      Uri url=new Uri(uri);string route=url.AbsolutePath.TrimStart('/');
      if(route.StartsWith("thumb/")){
        byte[] bytes=catalog.Thumb(route.Substring(6));
        if(bytes==null)ev.Response=Response(null,404,"text/plain");
        else ev.Response=core.Environment.CreateWebResourceResponse(new MemoryStream(bytes,false),200,"OK",
          "Content-Type: image/webp\r\nCache-Control: private, max-age=86400");
        return;
      }
      if(!route.StartsWith("media/")){
        try{
          string f=Path.GetFullPath(Path.Combine(web,route));
          if(!f.StartsWith(web+Path.DirectorySeparatorChar,StringComparison.OrdinalIgnoreCase))throw new IOException();
          ev.Response=Response(File.OpenRead(f),200,Mime(f));
        }catch{ev.Response=Response(null,404,"text/plain");}
        return;
      }
      Entry item=catalog.Source(route.Substring(6));
      if(item==null||!supported.Contains(Path.GetExtension(item.path).ToLowerInvariant())){
        ev.Response=Response(null,404,"text/plain");return;
      }
      bool head=url.Query=="?head=1",scan=url.Query=="?scan=1",small=scan||url.Query=="?fresh=1";
      ViewLane lane=null;
      System.Threading.CancellationTokenSource request=null;
      if(url.Query.StartsWith("?left=",StringComparison.Ordinal)||url.Query.StartsWith("?right=",StringComparison.Ordinal)){
        long sequence;
        lane=panes[url.Query[1]=='l'?0:1];
        if(!long.TryParse(url.Query.Substring(url.Query.IndexOf('=')+1),out sequence)||(request=lane.Begin(sequence))==null){
          ev.Response=Response(null,409,"text/plain");return;
        }
      }
      var task=ev.GetDeferral();
      try{
        bool inspect=url.Query=="?inspect=1";
        var expected=inspect||lane!=null?catalog.VerifiedDigest(item.id):null;
        var cancel=request==null?System.Threading.CancellationToken.None:request.Token;
        Frame result=await Task.Run(()=>Originals.Read(item,head,Mime(item.path),small,
          scan?new Func<string,bool>(catalog.Cached):null,inspect,cancel,expected),cancel);
        cancel.ThrowIfCancellationRequested();
        if(!IsDisposed){
          if(result==null||result.mismatch){
            if(expected!=null&&catalog.SuspendVerified(item.id,expected)){
              // Dispose outside the catalog lock. The session's position
              // numbers are immutable; removing just one entry is unsafe.
              bool ended=sharing!=null&&sharing.IncludesSource(item.id);
              if(ended)EndSharing();
              Send(new{type="sourceChanged",id=item.id,digest=expected,reimport=result==null,ended=ended});
            }
            ev.Response=Response(null,result==null?409:412,"text/plain");return;
          }
          var resp=Response(new MemoryStream(result.bytes,false),200,result.type);
          if(result.meta!=null)resp.Headers.AppendHeader("X-Frame-Info",result.meta);
          if(result.hash!=null)resp.Headers.AppendHeader("X-Source-Hash",result.hash);
          if(result.reuse)resp.Headers.AppendHeader("X-Reuse","1");
          ev.Response=resp;
        }
      }catch(OperationCanceledException){if(!IsDisposed)ev.Response=Response(null,409,"text/plain");
      }catch(InvalidDataException){if(!IsDisposed)ev.Response=Response(null,422,"text/plain");
      }catch(IOException){if(!IsDisposed)ev.Response=Response(null,503,"text/plain");
      }catch{if(!IsDisposed)ev.Response=Response(null,404,"text/plain");}
      finally{
        if(request!=null)lane.Finish(request);
        if(!IsDisposed)task.Complete();
      }
    }
    void Send(object msg){if(!IsDisposed)core.PostWebMessageAsJson(Json().Serialize(msg));}
    bool canceled;
    volatile bool cancelScan;
    async Task Import(string[] paths,Inbox inbox=null,bool automatic=false){
      if(busy||paths.Length==0)return;
      EndSharing();
      busy=true;cancelScan=false;canceled=false;
      Send(new{type="listing"});
      try{
        int misses=0; bool remote=false;
        var list=await Task.Run(()=>{
          var result=new Dictionary<string,Entry>();
          var pending=new Stack<string>(paths.Reverse());
          var visited=new HashSet<string>(StringComparer.OrdinalIgnoreCase);
          using(var hash=SHA256.Create()){
            while(pending.Count>0&&!cancelScan){
              string path=pending.Pop();
              try{
                if(!visited.Add(path))continue;
                var attr=File.GetAttributes(path);
                if((attr&FileAttributes.Directory)!=0){
                  // Skip nested junctions to avoid cycles, but allow cloud placeholders.
                  if((attr&FileAttributes.ReparsePoint)!=0 && !paths.Contains(path) &&
                    ((int)attr & (0x1000|0x40000|0x400000|0x80000|0x100000))==0){misses++;continue;}
                  foreach(var x in Directory.EnumerateFileSystemEntries(path))pending.Push(x);
                  continue;
                }
                if(!supported.Contains(Path.GetExtension(path).ToLowerInvariant()))continue;
                var f=new FileInfo(path);var date=f.LastWriteTimeUtc;
                if(path.StartsWith(@"\\")||(((int)attr&(0x1000|0x40000|0x400000|0x100000))!=0))remote=true;
                string value=f.FullName.ToUpperInvariant()+"\n"+f.Length+"\n"+date.Ticks;
                var key=BitConverter.ToString(hash.ComputeHash(Encoding.UTF8.GetBytes(value))).Replace("-","");
                result[key]=new Entry{id=key,name=f.Name,path=f.FullName,folder=f.Directory.Name,size=f.Length,
                  version=date.Ticks,modified=new DateTimeOffset(date).ToUnixTimeMilliseconds()};
              }catch{misses++;}
            }
          }
          foreach(var path in paths)try{if(new DriveInfo(Path.GetPathRoot(path)).DriveType==DriveType.Network)remote=true;}catch{}
          return result.Values.ToList();
        });
        if(canceled||IsDisposed)return;
        if(automatic&&homeBatch!=null){
          var imported=new HashSet<string>(list.Select(e=>e.path),StringComparer.OrdinalIgnoreCase);
          homeBatch=homeBatch.Where(t=>imported.Contains(t.file)).ToArray();
        }
        await Task.Run(()=>catalog.Register(list));
        if(canceled||IsDisposed)return;
        string title=list.Count>0?list[0].folder:"";
        if(paths.Length==1&&Directory.Exists(paths[0]))title=new DirectoryInfo(paths[0]).Name;
        if(inbox==null)Send(new{type="files",list=list.Select(e=>e.id).ToArray(),title=title,misses=misses,remote=remote});
        else using(var h=SHA256.Create()){
          string key="mobile-"+BitConverter.ToString(h.ComputeHash(Encoding.UTF8.GetBytes(inbox.root.ToUpperInvariant()))).Replace("-","").Substring(0,24);
          Send(new{type="wireless",automatic=automatic,list=list.Select(e=>e.id).ToArray(),key=key,stats=inbox.Stats(),misses=misses,root=inbox.root});
        }
      }finally{busy=false;}
    }
    async void Incoming(object sender,CoreWebView2WebMessageReceivedEventArgs ev){
      if(ev.Source!=Home+"index.html")return;
      try{
        var data=Json().Deserialize<Dictionary<string,string>>(ev.WebMessageAsJson);
        switch(data["cmd"]){
          case "ready":
            ResetViews();
            if(args.Length>0)await Import(args);
            break;
          case "viewStop":{
            long sequence;
            if(long.TryParse(data["sequence"],out sequence))
              panes[data["pane"]=="right"?1:0].CancelThrough(sequence);
            break;
          }
          case "drop":
            var paths=ev.AdditionalObjects.OfType<CoreWebView2File>().Select(o=>o.Path).Where(p=>!String.IsNullOrEmpty(p)).ToArray();
            if(paths.Length==0)Send(new{type="error",message="未取得路径，请使用「导入照片」选择文件夹。"});
            else await Import(paths);
            break;
          case "pick":
            using(var d=new OpenFileDialog{Filter=Originals.Filter(supported),Multiselect=true,Title="选择照片"}){
              if(d.ShowDialog(this)==DialogResult.OK)await Import(d.FileNames);
            }
            break;
          case "folder":string pth=PickFolder.Open(Handle);if(pth!=null)await Import(new[]{pth});break;
          case "stop":canceled=true;cancelScan=true;break;
          case "db":
            string seq=data["seq"];
            try{
              object reply;
              switch(data["op"]){
                case "list":{
                  // Large galleries can require hundreds of pages. Keep JSON
                  // serialization off the UI thread along with the query.
                  string page=await Task.Run(()=>Json().Serialize(new{type="db",seq=seq,result=catalog.Request(data)}));
                  if(!IsDisposed)core.PostWebMessageAsJson(page);
                  return;
                }
                case "homeVerify":case "homeRecover":
                  if(homeStore.record==null||!homeStore.Exists)throw new IOException("尚未配对");
                  string dest=data["op"]=="homeRecover"?PickFolder.Open(Handle):null;
                  if(dest==null&&data["op"]=="homeRecover"){reply=null;break;}
                  string rootDir=Path.Combine(homeStore.record.parent,"拾帧手机原片");
                  cancelScan=false;
                  reply=await Task.Run(()=>catalog.Inspect(rootDir,dest,()=>cancelScan));break;
                case "tray":case "startup":case "homeInfo":case "homeStart":case "homeOff":case "homePause":case "homeResume":case "homeAck":reply=HomeAction(data);break;
                case "homeImport":reply=await HomeImport();break;
                case "nets":reply=SyncSession.Networks();break;
                case "restorePhone":{
                  string root=null;
                  if(data["source"]=="home"){
                    if(homeStore.record==null||!homeStore.Exists)throw new IOException("尚未设置家庭备份");
                    root=Path.Combine(homeStore.record.parent,"拾帧手机原片");
                  }
                  var requested=root==null?data["ids"].Split(','):null;
                  var days=root==null&&data.ContainsKey("days")?data["days"].Split(','):null;
                  var files=await Task.Run(()=>catalog.RecoveryList(requested,root,days));
                  reply=BeginSharing(data,files);break;
                }
                case "journey":case "gallery":case "receive":case "share":reply=BeginSharing(data);break;
                case "finishPhone":await FinishPhone(sharing);reply=true;break;
                case "stopSharing":EndSharing();reply=true;break;
                case "copyOriginals":
                  string folder=PickFolder.Open(Handle);
                  if(folder==null){reply=null;break;}
                  cancelScan=false;
                  reply=await Task.Run(()=>catalog.CopySelected(folder,data["ids"].Split(','),()=>cancelScan,(n,total)=>{
                    BeginInvoke(new Action(()=>Send(new{type="copying",n=n,total=total})));
                  }));
                  break;
                case "begin":case "forget":case "commit":
                  albumWrites++;
                  try{
                    if(data["op"]!="commit"||(sharing!=null&&sharing.SharesAlbum))EndSharing();
                    reply=await Task.Run(()=>catalog.Request(data));
                  }finally{albumWrites--;}
                  break;
                default:
                  reply=await Task.Run(()=>catalog.Request(data));break;
              }
              Send(new{type="db",seq=seq,result=reply});
            }catch(Exception ex){Send(new{type="db",seq=seq,error=ex.Message});}
            break;
          case "export":
            string title=data.ContainsKey("report")&&data["report"]=="assessment"?"初筛抽检汇总":"选片清单";
            using(var d=new SaveFileDialog{Filter=title+"|*.json",FileName="拾帧"+title+"-"+DateTime.Now.ToString("yyyyMMdd-HHmm")+".json",OverwritePrompt=true}){
              if(d.ShowDialog(this)==DialogResult.OK){
                if(!d.FileName.EndsWith(".json",StringComparison.OrdinalIgnoreCase))throw new IOException("请选择 .json 文件。");
                File.WriteAllText(d.FileName,data["text"],new UTF8Encoding(false));
                Send(new{type="toast",message=title+"已保存"});
              }
            }
            break;
        }
      } catch(Exception e){Send(new{type="error",message="操作未完成 · "+e.Message});}
    }
  }
}


