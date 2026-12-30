using System;
using System.IO;
using System.Net;
using System.Linq;
using System.Diagnostics;
using System.Security.Cryptography;
using System.Collections.Generic;
using System.Web.Script.Serialization;
namespace Shizhen {
  class SyncTest {
    static void Check(bool value,string msg){if(!value)throw new Exception(msg);}
    static Catalog catalog;
    static object Op(string op,params string[] pairs){
      var m=new Dictionary<string,string>{{"op",op}};
      for(int i=0;i<pairs.Length;i+=2)m[pairs[i]]=pairs[i+1];
      return catalog.Request(m);
    }
    static int Main(string[] args){
      try{Run(args);return 0;}catch(Exception e){Console.Error.WriteLine(e);return 1;}
    }
    static void Run(string[] args){
      var root=Path.Combine(Path.GetTempPath(),"ShizhenSync-"+Guid.NewGuid().ToString("N"));
      Directory.CreateDirectory(root);
      using(var db=new Catalog(root,Path.Combine(root,"legacy.json"))){
        catalog=db;Op("migrated");
        string file=Path.Combine(root,"privatePhoto.jpg");
        File.WriteAllText(file,"abc");var f=new FileInfo(file);
        db.Register(new[]{new Entry{id="abc123",path=file,version=f.LastWriteTimeUtc.Ticks,size=f.Length}});
        Op("begin","job","{\"key\":\"42\",\"title\":\"test\"}","ids","abc123");
        string hash;using(var sha=SHA256.Create())hash=BitConverter.ToString(sha.ComputeHash(File.ReadAllBytes(file))).Replace("-","");
        Op("commit","key","42","elapsed","1","batch",new JavaScriptSerializer().Serialize(new[]{new Catalog.Record{id="abc123",hash=hash,meta="{}",thumb="YWJj"}}));
        Op("finish");
        var result=db.CopySelected(root,new[]{"abc123"},()=>false,(n,t)=>{});
        Check(result.copied==1&&File.ReadAllText(Directory.GetFiles(result.destination).First())=="abc","export");
        var old=f.LastWriteTimeUtc;
        File.WriteAllText(file,"xyz");File.SetLastWriteTimeUtc(file,old);
        Check(db.CopySelected(root,new[]{"abc123"},()=>false,(n,t)=>{}).failed==1,"changed photo");
        using(var session=new SyncSession(db,new SyncSession.Port{ip="127.0.0.1",mask=IPAddress.Parse("255.0.0.0")},new[]{"abc123"},new[]{"keep"},(a,b,c)=>{})){
          var pi=new ProcessStartInfo(args[0],"-cp \""+args[1]+"\" app.shizhen.lan.LinkTest"){
            UseShellExecute=false,CreateNoWindow=true,RedirectStandardInput=true,RedirectStandardOutput=true};
          using(var test=Process.Start(pi)){
            test.StandardInput.WriteLine(session.code);
            Check(test.StandardOutput.ReadLine()=="marked"&&db.MarkOf("abc123")=="keep","mobile write");
            Check(db.MarkIf("abc123","keep","review"),"desktop write");
            test.StandardInput.WriteLine("continue");
            Check(test.StandardOutput.ReadLine()=="revoke"&&db.MarkOf("abc123")=="","conflict, reconnect");
            session.Dispose();test.StandardInput.WriteLine("stopped");
            Check(test.StandardOutput.ReadLine()=="passed"&&test.WaitForExit(6000)&&test.ExitCode==0,"closed");
          }
        }
        Op("undoMark");Check(db.MarkOf("abc123")=="review","restore mark");
        var box=new Inbox(root);
        using(var receiver=new SyncSession(db,new SyncSession.Port{ip="127.0.0.1",mask=IPAddress.Parse("255.0.0.0")},new string[0],new string[0],(a,b,c)=>{},box)){
          var pi=new ProcessStartInfo(args[0],"-cp \""+args[1]+"\" app.shizhen.lan.LinkTest"){
            UseShellExecute=false,CreateNoWindow=true,RedirectStandardInput=true,RedirectStandardOutput=true};
          using(var test=Process.Start(pi)){
            test.StandardInput.WriteLine(receiver.code);
            Check(test.StandardOutput.ReadLine()=="received"&&test.WaitForExit(6000)&&test.ExitCode==0,"wireless protocol");
          }
          Check(box.Files().Length==2&&Directory.GetFiles(box.root).Length==2,"dedup");
          Check(new FileInfo(Path.Combine(box.root,"同名.jpg")).Length==524411,"preserved original");
          Check(new FileInfo(Path.Combine(box.root,"同名 (2).jpg")).Length==321,"renamed copy");
          Check(!File.Exists(Path.Combine(root,"escape.jpg")),"restricted folder");
          Console.WriteLine("PASS | wireless transfer, interrupted 512 KiB chunk, resume, hash mismatch, retry, dedup, collision and paths");
        }
        var store=new BackupStore(root);
        var lan=new SyncSession.Port{ip="127.0.0.1",mask=IPAddress.Parse("255.0.0.0")};
        var process=new ProcessStartInfo(args[0],"-cp \""+args[1]+"\" app.shizhen.lan.LinkTest"){
          UseShellExecute=false,CreateNoWindow=true,RedirectStandardInput=true,RedirectStandardOutput=true};
        using(var test=Process.Start(process)){
          using(var first=new SyncSession(db,lan,new string[0],new string[0],(a,b,c)=>{},new Inbox(root),store)){
            Check(!store.Exists,"unpaired listener persisted");
            test.StandardInput.WriteLine(first.code);
            Check(test.StandardOutput.ReadLine()=="restart"&&store.Exists,"first backup");
          }
          var saved=new BackupStore(root);saved.Read();
          Check(saved.Pending().Single()=="backup.jpg"&&saved.record.peer==store.record.peer,"durable pairing and queue");
          using(var second=new SyncSession(db,lan,new string[0],new string[0],(a,b,c)=>{},new Inbox(root),saved)){
            test.StandardInput.WriteLine("restored");
            Check(test.StandardOutput.ReadLine()=="paired","restored pin and peer");
            saved.Ack(1);Check(saved.Pending().Length==1,"concurrent queue append");
          }
          saved.Delete();test.StandardInput.WriteLine("closed");
          Check(test.StandardOutput.ReadLine()=="unpaired"&&test.WaitForExit(6000)&&test.ExitCode==0,"revoke");
          Check(!saved.Exists&&saved.Pending().Length==0&&File.Exists(Path.Combine(box.root,"backup.jpg")),"retention");
          Console.WriteLine("PASS | home pair, DPAPI restart, reject second phone, repeat backup, queue, revoke and retention");
        }
        Console.WriteLine("PASS | TLS pin, pairing, private thumbnail page, two-way sync, conflict, reconnect, single device, revoke, undo and export verification");
      }
    }
  }
}
