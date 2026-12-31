using System;
using System.IO;
using System.Net;
using System.Diagnostics;
using System.Security.Cryptography;

namespace Shizhen {
  class PhoneHost {
    static void Main(string[] args) {
      var encoding=Console.InputEncoding;
      try {
        Console.InputEncoding=new System.Text.UTF8Encoding(false);
        Run(args);
      } finally { Console.InputEncoding=encoding; }
    }
    static void Run(string[] args) {
      var dir=Directory.CreateDirectory(Path.Combine(Path.GetTempPath(),"Shizhen-"+Guid.NewGuid().ToString("N"))).FullName;
      var lan=new SyncSession.Port{ip="127.0.0.1",mask=IPAddress.Parse("255.0.0.0")};
      var start=new ProcessStartInfo("dotnet","\""+args[0]+"\""){
        UseShellExecute=false,CreateNoWindow=true,RedirectStandardInput=true,WorkingDirectory=dir};
      using(var db=new Catalog(dir,Path.Combine(dir,"old.json")))
      using(var child=Process.Start(start)) {
        var box=new Inbox(dir);
        using(var up=new SyncSession(db,lan,new string[0],new string[0],(a,b,c)=>{},box)) {
          child.StandardInput.WriteLine(up.code);
          var files=new string[]{"旅行.jpg","原片.heic","相机.cr2"};
          foreach(var name in files) {
            var path=Path.Combine(box.root,name);
            for(int n=0;n<300&&!File.Exists(path)&&!child.HasExited;n++)System.Threading.Thread.Sleep(100);
            using(var sha=SHA256.Create())
              db.Receipt(box.root,name,BitConverter.ToString(sha.ComputeHash(File.ReadAllBytes(path))).Replace("-",""),false);
          }
          var grant=db.RecoveryList(null,box.root);
          using(var down=new SyncSession(db,lan,new string[0],new string[0],(a,b,c)=>{},restore:grant)){
            child.StandardInput.WriteLine(down.code);
            if(!child.WaitForExit(60000)){child.Kill();throw new Exception("timeout");}
            if(child.ExitCode!=0||Directory.GetFiles(box.root).Length!=3)throw new Exception("transfer failed");
          }
        }
      }
      Directory.Delete(dir,true);
    }
  }
}
