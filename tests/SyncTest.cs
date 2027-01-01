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
      // Do not prefix Java's first ASCII pairing line with a console UTF-8 BOM.
      var encoding=Console.InputEncoding;
      try{Console.InputEncoding=new System.Text.UTF8Encoding(false);Run(args);return 0;}
      catch(Exception e){Console.Error.WriteLine(e);return 1;}
      finally{Console.InputEncoding=encoding;}
    }
    static void TripRecord(string root,string id,string hash,bool preview=false,bool miss=false){
      catalog.Register(new[]{new Entry{id=id,path=Path.Combine(root,id+".jpg")}});
      Op("begin","job","{\"key\":\"42\",\"title\":\"test\",\"recheck\":true}","ids",id);
      var row=new Catalog.Record{id=id,hash=hash,preview=preview,miss=miss,meta="{}",thumb="YWJj"};
      Op("commit","key","42","elapsed","1","batch",new JavaScriptSerializer().Serialize(new[]{row}));
      Op("finish");
    }
    static void CheckTripEligibility(string[] args,string root){
      var ids=new[]{"abc123","partial15","preview15","changed15"};
      var group=ids.Take(3).ToArray();
      TripRecord(root,ids[1],new string('b',64),miss:true);
      // Simulate a previously pinned original downgraded to preview after a
      // recheck. Its old decision is retained for the next complete scan.
      TripRecord(root,ids[2],new string('c',64));
      Check(catalog.StoryEdit(ids[2],"P","1",0,new[]{ids[2]}).ok,"setup preview pin");
      Check(catalog.SuspendVerified(ids[2],new string('c',64)),"suspend preview source");
      TripRecord(root,ids[2],null,preview:true);
      TripRecord(root,ids[3],new string('d',64));
      long version=catalog.StoryRevision();
      int signals=0;
      var labels=new[]{"20240301123500:1:JPG/1/5","20240301123501:1:JPG/1/3",
                       "20240301123502:1:JPG/1/4","20240301123503:1:JPG/2/0"};
      using(var trip=new SyncSession(catalog,new SyncSession.Port{ip="127.0.0.1",mask=IPAddress.Parse("255.0.0.0")},
        ids,labels,(a,b,c)=>{if(a=="story")System.Threading.Interlocked.Increment(ref signals);},null,null,"trip","42")){
        var pi=new ProcessStartInfo(args[0],"-cp \""+args[1]+"\" app.shizhen.lan.LinkTest"){
          UseShellExecute=false,CreateNoWindow=true,RedirectStandardInput=true,RedirectStandardOutput=true};
        using(var test=Process.Start(pi)){
          test.StandardInput.WriteLine(trip.code);
          test.StandardInput.WriteLine(version);
          string response=test.StandardOutput.ReadLine();
          Check(response=="blocked","FAIL | SZ10 restricted edit: "+response);
          var state=catalog.StoryState();
          Check(signals==0&&catalog.StoryRevision()==version&&state[ids[0]][3]=="1"&&state[ids[2]][3]=="1",
            "rejected mobile edits changed the clock or either pin");
          Check(catalog.SuspendVerified(ids[3],new string('d',64)),"late source invalidation");
          test.StandardInput.WriteLine("suspended");
          Check(test.StandardOutput.ReadLine()=="protected"&&test.WaitForExit(6000)&&test.ExitCode==0,"preview reconnect");
          state=catalog.StoryState();
          Check(signals==2&&catalog.StoryRevision()==version+2&&state[ids[1]][1]=="1"&&state[ids[2]][1]=="1",
            "preview favorites remain independent");
        }
      }
      Check(!catalog.StoryEdit(ids[1],"P","1",version,group).ok,"desktop preview cannot replace pin");
      var release=catalog.StoryEdit(ids[2],"P","0",version,group);
      var saved=catalog.StoryState();
      Check(release.ok&&release.members.SequenceEqual(new[]{ids[2]})&&saved[ids[2]][3]=="0"&&saved[ids[0]][3]=="1",
        "explicit desktop release changed an unrelated pin");
      Console.WriteLine("PASS | SZ10 preview guard, hidden pin retention, favorites, reconnect and late invalidation");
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
        var albumGrant=db.RecoveryList(new[]{"abc123"},null);
        using(var albumRestore=new SyncSession(db,new SyncSession.Port{ip="127.0.0.1",mask=IPAddress.Parse("255.0.0.0")},
          new string[0],new string[0],(a,b,c)=>{},restore:albumGrant)){
          Check(albumRestore.IncludesSource("abc123")&&!albumRestore.IncludesSource("other"),"album recovery session scope");
        }
        using(var session=new SyncSession(db,new SyncSession.Port{ip="127.0.0.1",mask=IPAddress.Parse("255.0.0.0")},new[]{"abc123"},new[]{"keep"},(a,b,c)=>{})){
          Check(session.IncludesSource("abc123")&&!session.IncludesSource("other"),"only affected album session");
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
        using(var gallery=new SyncSession(db,new SyncSession.Port{ip="127.0.0.1",mask=IPAddress.Parse("255.0.0.0")},
          new[]{"abc123"},new[]{"20240301123500:1:CR2"},(a,b,c)=>{},null,null,"selected")){
          var pi=new ProcessStartInfo(args[0],"-cp \""+args[1]+"\" app.shizhen.lan.LinkTest"){
            UseShellExecute=false,CreateNoWindow=true,RedirectStandardInput=true,RedirectStandardOutput=true};
          using(var test=Process.Start(pi)){
            test.StandardInput.WriteLine(gallery.code);
            Check(test.StandardOutput.ReadLine()=="album"&&test.WaitForExit(6000)&&test.ExitCode==0&&db.MarkOf("abc123")=="review"&&gallery.Stopped,"read-only gallery");
          }
          Console.WriteLine("PASS | SZ9 isolated gallery, no file names, scope, mark denial, close");
        }
        using(var trip=new SyncSession(db,new SyncSession.Port{ip="127.0.0.1",mask=IPAddress.Parse("255.0.0.0")},
          new[]{"abc123"},new[]{"20240301123500:1:CR2/2/5"},(a,b,c)=>{},null,null,"trip","42")){
          var pi=new ProcessStartInfo(args[0],"-cp \""+args[1]+"\" app.shizhen.lan.LinkTest"){
            UseShellExecute=false,CreateNoWindow=true,RedirectStandardInput=true,RedirectStandardOutput=true};
          using(var test=Process.Start(pi)){
            test.StandardInput.WriteLine(trip.code);
            Check(test.StandardOutput.ReadLine()=="favorite","favorite sync");
            var state=db.StoryState()["abc123"];
            Check(state[1]=="1"&&state[3]=="1"&&db.MarkOf("abc123")=="review","independent user intent");
            var edit=db.StoryEdit("abc123","F","0",long.Parse(state[2]),new[]{"abc123"});
            Check(edit.ok,"PC favorite");
            test.StandardInput.WriteLine(edit.rev);
            Check(test.StandardOutput.ReadLine()=="trip"&&test.WaitForExit(6000)&&test.ExitCode==0,"trip merge");
          }
          Console.WriteLine("PASS | travel snapshots, phone favorite and pin, desktop changes, stale and repeated edits");
        }
        CheckTripEligibility(args,root);
        var original=Path.Combine(root,"recovery.jpg");
        byte[] data=Enumerable.Range(0,Inbox.Chunk+123).Select(i=>(byte)(i%251)).ToArray();
        File.WriteAllBytes(original,data);
        var stamp=File.GetLastWriteTimeUtc(original);
        string digest;
        using(var sha=SHA256.Create())digest=BitConverter.ToString(sha.ComputeHash(data)).Replace("-","");
        db.Receipt(root,"recovery.jpg",digest,false);
        db.Receipt(root,"unfinished.jpg",digest,true);
        var grant=db.RecoveryList(null,root);
        Check(grant.Length==1&&grant[0].backup&&grant[0].size==data.Length,"only completed receipts");
        using(var restore=new SyncSession(db,new SyncSession.Port{ip="127.0.0.1",mask=IPAddress.Parse("255.0.0.0")},
          new string[0],new string[0],(a,b,c)=>{},restore:grant)){
          Check(!restore.IncludesSource("abc123")&&!restore.IncludesSource(grant[0].id),"independent receipt grant");
          var pi=new ProcessStartInfo(args[0],"-cp \""+args[1]+"\" app.shizhen.lan.LinkTest"){
            UseShellExecute=false,CreateNoWindow=true,RedirectStandardInput=true,RedirectStandardOutput=true};
          using(var test=Process.Start(pi)){
            test.StandardInput.WriteLine(restore.code);
            Check(test.StandardOutput.ReadLine()=="resumed","resume at 512 KiB");
            data[0]^=1;File.WriteAllBytes(original,data);File.SetLastWriteTimeUtc(original,stamp);
            test.StandardInput.WriteLine("modified");
            Check(test.StandardOutput.ReadLine()=="verified"&&test.WaitForExit(6000)&&test.ExitCode==0&&restore.Stopped,"detect source replacement and close");
          }
        }
        File.Delete(original);
        Check(db.RecoveryList(null,root)[0].size==0,"missing original");
        Console.WriteLine("PASS | SZ11 scope, single phone, resume, prefix + block integrity, same-size edits, missing file and revoke");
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
        var journal=Path.Combine(root,"home07.bin.queue");
        File.WriteAllLines(journal,new[]{"同名.jpg","missing.jpg","同名 (2).jpg"});
        db.MigrateInbox(root,box.root);
        var todo=db.SelectInbox(box.root);
        Check(todo.Length==2,"two available");
        db.Receipt(box.root,"later.jpg","",false);
        db.AckInbox(todo);
        Check(db.Waiting(box.root)==2,"missing and concurrent rows must survive");
        File.Copy(Path.Combine(box.root,"同名.jpg"),Path.Combine(box.root,"missing.jpg"));
        Check(db.SelectInbox(box.root).Length==1,"restored file ready");
        db.AckInbox(db.SelectInbox(box.root));
        Check(db.Waiting(box.root)==1,"one outstanding row");
        Console.WriteLine("PASS | migration, individual acknowledgements, missing file recovery, concurrent arrivals");
        var store=new BackupStore(root);
        var lan=new SyncSession.Port{ip="127.0.0.1",mask=IPAddress.Parse("255.0.0.0")};
        var process=new ProcessStartInfo(args[0],"-cp \""+args[1]+"\" app.shizhen.lan.LinkTest"){
          UseShellExecute=false,CreateNoWindow=true,RedirectStandardInput=true,RedirectStandardOutput=true};
        using(var test=Process.Start(process)){
          using(var first=new SyncSession(db,lan,new string[0],new string[0],(a,b,c)=>{},new Inbox(root),store)){
            Check(!store.Exists,"unpaired listener persisted");
            var nonce=System.Text.Encoding.ASCII.GetBytes("SHIZHEN8"+new string('n',32));
            using(var h=new HMACSHA256(System.Text.Encoding.ASCII.GetBytes(first.code.Split('|')[4])))
              Check(first.DiscoveryReply(nonce,IPAddress.Loopback).SequenceEqual(h.ComputeHash(nonce)),"discovery response");
            Check(first.DiscoveryReply(nonce,IPAddress.Parse("192.0.2.1"))==null,"discovery subnet");
            test.StandardInput.WriteLine(first.code);
            Check(test.StandardOutput.ReadLine()=="reserved"&&!store.Exists,"no binding on scan");
            test.StandardInput.WriteLine("confirm");
            Check(test.StandardOutput.ReadLine()=="restart"&&store.Exists,"first backup");
          }
          var saved=new BackupStore(root);saved.Read();
          Check(db.Waiting(box.root)==2&&saved.record.peer==store.record.peer,"durable pairing and queue");
          using(var second=new SyncSession(db,lan,new string[0],new string[0],(a,b,c)=>{},new Inbox(root),saved)){
            test.StandardInput.WriteLine("restored");
            Check(test.StandardOutput.ReadLine()=="discovered","address failover via UDP");
            Console.WriteLine("PASS | simulated IP change, UDP discovery over loopback, pinned TLS reconnect");
            Check(test.StandardOutput.ReadLine()=="paired","restored pin and peer");
            Check(db.Waiting(box.root)==2,"idempotent retry");
          }
          saved.Delete();test.StandardInput.WriteLine("closed");
          Check(test.StandardOutput.ReadLine()=="unpaired"&&test.WaitForExit(6000)&&test.ExitCode==0,"revoke");
          Check(!saved.Exists&&db.Waiting(box.root)==2&&File.Exists(Path.Combine(box.root,"backup.jpg")),"retention");
          Console.WriteLine("PASS | home pair, DPAPI restart, reject second phone, repeat backup, queue, revoke and retention");
        }
        Console.WriteLine("PASS | TLS pin, pairing, private thumbnail page, two-way sync, conflict, reconnect, single device, revoke, undo and export verification");
      }
    }
  }
}
