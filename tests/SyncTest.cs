using System;
using System.IO;
using System.Net;
using System.Linq;
using System.Diagnostics;
using System.Security.Cryptography;
using System.Collections.Generic;
using System.Web.Script.Serialization;
namespace Shizhen {
  sealed partial class Catalog {
    // Only in this isolated test database, reproduce the pre-upgrade schema.
    internal void SimulateOlderCatalog(){Exec("DROP TABLE photoGeneration");}
  }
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
    const string identityLabel="20240301123500:1:JPG";
    static string Anonymous(string text){
      using(var sha=SHA256.Create())return Convert.ToBase64String(sha.ComputeHash(System.Text.Encoding.UTF8.GetBytes(text)))
        .TrimEnd('=').Replace('+','-').Replace('/','_');
    }
    class Page{
      public string snapshot{get;set;}
      public Item[] items{get;set;}
      public class Item{
        public string key{get;set;}
        public string cluster{get;set;}
        public string cacheTag{get;set;}
        public string reference{get;set;}
      }
    }
    class Identity{
      public string gallery,trip,key,cluster,restore,tag,previewTag,otherTag,otherKey;
    }
    static Identity ReadIdentity(string[] args,string hash){
      var port=new SyncSession.Port{ip="127.0.0.1",mask=IPAddress.Parse("255.0.0.0")};
      var ids=new[]{"identity16","preview16","control16"};
      var only=new[]{ids[0]};
      var pi=new ProcessStartInfo(args[0],"-cp \""+args[1]+"\" app.shizhen.lan.LinkTest"){
        UseShellExecute=false,CreateNoWindow=true,RedirectStandardInput=true,RedirectStandardOutput=true};
      using(var gallery=new SyncSession(catalog,port,only,new[]{identityLabel},(a,b,c)=>{},null,null,"album"))
      using(var trip=new SyncSession(catalog,port,ids,new[]{identityLabel+"/1/5",identityLabel+"/1/0",identityLabel+"/2/4"},
        (a,b,c)=>{},null,null,"trip","42"))
      using(var restore=new SyncSession(catalog,port,new string[0],new string[0],(a,b,c)=>{},
        restore:catalog.RecoveryList(new[]{ids[2],ids[0],ids[2]},null)))
      using(var test=Process.Start(pi)){
        test.StandardInput.WriteLine("identity16");
        test.StandardInput.WriteLine(gallery.code);
        test.StandardInput.WriteLine(trip.code);
        test.StandardInput.WriteLine(restore.code);
        test.StandardInput.Close();
        var js=new JavaScriptSerializer();
        var album=js.Deserialize<Page>(test.StandardOutput.ReadLine());
        var journey=js.Deserialize<Page>(test.StandardOutput.ReadLine());
        var data=test.StandardOutput.ReadLine();
        var rows=js.Deserialize<Page>(data).items;
        var recovery=test.StandardOutput.ReadLine();
        Check(test.WaitForExit(8000)&&test.ExitCode==0,"identity transport");
        Check(!data.Contains(ids[0])&&!data.Contains(hash.ToUpperInvariant())&&!data.Contains(hash.ToLowerInvariant())&&
          !data.Contains("digest")&&!data.Contains("generation")&&!recovery.Contains("generation")&&
          !(data+recovery).Contains(catalog.StoryLibrary())&&!(data+recovery).Contains("ShizhenSync-"),"private identity exposed");
        var entries=js.Deserialize<Page>(recovery).items;
        Check(entries.Length==2&&entries[0].reference==rows[2].key&&entries[0].reference!=entries[1].reference,
          "same-content photos lost their own references or authorization order");
        var reference=entries[1].reference;
        Check(reference==rows[0].key&&rows[0].cluster==rows[1].cluster,"trip/restore identity mismatch");
        return new Identity{gallery=album.snapshot,trip=journey.snapshot,key=rows[0].key,restore=reference,
          cluster=rows[0].cluster,tag=rows[0].cacheTag,previewTag=rows[1].cacheTag,otherTag=rows[2].cacheTag,otherKey=rows[2].key};
      }
    }
    static string SaveIdentity(string root,byte value,DateTime time,bool lower=false){
      string path=Path.Combine(root,"identity16.jpg");
      byte[] bytes=Enumerable.Repeat(value,4096).ToArray();
      File.WriteAllBytes(path,bytes);File.SetLastWriteTimeUtc(path,time);
      catalog.Register(new[]{new Entry{id="identity16",path=path,size=bytes.Length,version=time.Ticks}});
      string hash;
      using(var sha=SHA256.Create())hash=BitConverter.ToString(sha.ComputeHash(bytes)).Replace("-","");
      TripRecord(root,"identity16",lower?hash.ToLowerInvariant():hash);
      return hash;
    }
    static void CheckIdentity(string[] args,string root){
      Directory.CreateDirectory(root);
      string legacy=Path.Combine(root,"legacy.json");
      var time=new DateTime(2024,3,1,12,35,0,DateTimeKind.Utc);
      Identity first,second;
      RestoreEntry[] old;
      using(var db=new Catalog(root,legacy)){
        catalog=db;Op("migrated");
        string hash=SaveIdentity(root,1,time);
        TripRecord(root,"preview16",null,preview:true);
        TripRecord(root,"control16",hash);
        db.SimulateOlderCatalog();
      }
      using(var db=new Catalog(root,legacy)){
        catalog=db;
        string hash=SaveIdentity(root,1,time);
        first=ReadIdentity(args,hash);
        old=catalog.RecoveryList(new[]{"identity16"},null);
        Check(first.trip==Anonymous(catalog.StoryLibrary()+"|trip|42")&&first.key==Anonymous(first.trip+"|identity16")&&
          first.gallery==Anonymous("identity16|"+identityLabel),"legacy snapshot compatibility");
        second=ReadIdentity(args,SaveIdentity(root,2,time));
        Console.WriteLine("same-ID replacement | SZ9 rotated={0}, SZ10 rotated={1}, SZ11 rotated={2}, cluster rotated={3}, cacheTag present={4}",
          first.gallery!=second.gallery,first.key!=second.key,first.restore!=second.restore,first.cluster!=second.cluster,second.tag!=null);
        Check(first.key!=second.key&&first.gallery!=second.gallery&&first.cluster!=second.cluster&&first.trip==second.trip,
          "stale album/restore identity after same-size same-time replacement");
        Check(first.otherKey==second.otherKey&&first.otherTag==second.otherTag&&first.tag!=first.otherTag&&first.tag!=second.tag,
          "thumbnail identity must be scoped to photo and content");
        Check(!catalog.CanShare(null,old),"stale recovery grant");
      }
      using(var db=new Catalog(root,legacy)){
        catalog=db;
        string hash=SaveIdentity(root,2,time,true);
        var reopened=ReadIdentity(args,hash);
        Check(reopened.gallery==second.gallery&&reopened.key==second.key&&reopened.cluster==second.cluster&&
          reopened.tag==second.tag,"restart or digest case changed identity");
        Check(reopened.previewTag!=second.previewTag&&new[]{first.tag,second.tag,second.previewTag,reopened.previewTag}.All(
          t=>t!=null&&System.Text.RegularExpressions.Regex.IsMatch(t,@"\A[A-Za-z0-9_-]{43}\z")),"preview must be scoped to session");
        Check(db.SuspendVerified("identity16",hash.ToLowerInvariant()),"suspend replacement");
        TripRecord(root,"identity16",null,preview:true);
        var restored=ReadIdentity(args,SaveIdentity(root,2,time));
        Check(restored.key==second.key&&restored.tag==second.tag,"preview invalidated verified generation");
        var again=ReadIdentity(args,SaveIdentity(root,1,time));
        Check(again.key!=first.key&&again.key!=second.key&&again.gallery!=first.gallery&&!db.CanShare(null,old),
          "return to earlier bytes revived a stale grant");
        CheckReimport(args,root,time,first,again);
      }
      Console.WriteLine("PASS | SZ9/10/11 generation, compatibility, preview isolation, restart and replacement cycle");
    }
    static void CheckReimport(string[] args,string root,DateTime time,Identity legacy,Identity previous){
      const string id="identity16";
      var ids=new[]{id};
      var stale=catalog.RecoveryList(ids,null);
      Op("forget","key","42");
      string hash=SaveIdentity(root,1,time);
      TripRecord(root,"preview16",null,preview:true);
      TripRecord(root,"control16",hash);
      var current=ReadIdentity(args,hash);
      Check(current.trip==legacy.trip&&current.key!=legacy.key&&current.key!=previous.key&&
        current.gallery!=legacy.gallery&&current.gallery!=previous.gallery&&!catalog.CanShare(null,stale),
        "forget/reimport revived earlier mobile identity");
      var grant=catalog.RecoveryList(ids,null);
      Op("begin","job","{\"key\":\"42\",\"title\":\"test\",\"recheck\":true}","ids",id);
      Check(!catalog.CanShare(ids,null)&&!catalog.CanShare(null,grant)&&
        catalog.CanShare(null,new[]{new RestoreEntry{backup=true}}),"pending scan must isolate only album grants");
      Op("discard");
      Check(catalog.CanShare(ids,null)&&catalog.CanShare(null,grant),"discard did not restore access");
      Check(catalog.MarkIf(id,"","keep")&&catalog.StoryEdit(id,"F","1",0,ids).ok,"setup path inheritance");
      string moved="newid16";
      catalog.Register(new[]{new Entry{id=moved,path=Path.Combine(root,id+".jpg"),size=4096,version=time.AddSeconds(1).Ticks}});
      TripRecord(root,moved,hash);
      Check(catalog.MarkOf(moved)=="keep"&&catalog.StoryState()[moved][1]=="1"&&
        catalog.RecoveryList(new[]{moved},null)[0].generation!=grant[0].generation,"path inherited authorization");
      var back=ReadIdentity(args,SaveIdentity(root,1,time));
      Check(back.key!=current.key&&back.key!=legacy.key&&!catalog.CanShare(null,grant)&&
        catalog.MarkOf(id)=="keep"&&catalog.StoryState()[id][1]=="1","same-path round trip mixed decisions and grants");
      Console.WriteLine("PASS | pending scan guard, home recovery, forget/reimport, same path ID change and decision retention");
    }
    static void CheckHomeCopies(Process phone,string root){
      // This is the synthetic upload inside ShizhenSync-<guid>, never a user file.
      string path=Path.Combine(root,"backup.jpg");
      var files=new HashSet<string>(Directory.GetFiles(root));
      var receipts=catalog.Tickets(root,true).Select(t=>t.id).ToArray();
      byte[] original=File.ReadAllBytes(path);
      DateTime timestamp=File.GetLastWriteTimeUtc(path);
      Check(original.Length==2048&&original[1023]==0,"synthetic home backup");
      Check(phone.StandardOutput.ReadLine()=="phone-edited","changed phone digest must be missing");
      Check(files.SetEquals(Directory.GetFiles(root))&&original.SequenceEqual(File.ReadAllBytes(path))&&
        File.GetLastWriteTimeUtc(path)==timestamp,"read-only CHECK wrote a file");
      byte[] changed=(byte[])original.Clone();
      changed[1023]^=1;
      try{
        File.WriteAllBytes(path,changed);File.SetLastWriteTimeUtc(path,timestamp);
        Check(new FileInfo(path).Length==original.Length&&File.GetLastWriteTimeUtc(path)==timestamp,
          "replacement did not preserve metadata");
        phone.StandardInput.WriteLine("desktop-edited");
        Check(phone.StandardOutput.ReadLine()=="replacement-detected","receipt hid a changed backup");
        Check(changed.SequenceEqual(File.ReadAllBytes(path)),"CHECK overwrote changed bytes");
      }finally{
        File.WriteAllBytes(path,original);File.SetLastWriteTimeUtc(path,timestamp);
      }
      phone.StandardInput.WriteLine("desktop-restored");
      Check(phone.StandardOutput.ReadLine()=="lock-test","restored content check");
      using(File.Open(path,FileMode.Open,FileAccess.Read,FileShare.None)){
        phone.StandardInput.WriteLine("locked");
        Check(phone.StandardOutput.ReadLine()=="retry-later","unreadable CHECK and OPEN must report storage");
        Check(files.SetEquals(Directory.GetFiles(root)),"unreadable OPEN created a partial upload");
      }
      phone.StandardInput.WriteLine("unlocked");
      Check(phone.StandardOutput.ReadLine()=="paired","restored pin, peer and verified copy");
      Check(files.SetEquals(Directory.GetFiles(root))&&original.SequenceEqual(File.ReadAllBytes(path))&&
        receipts.SequenceEqual(catalog.Tickets(root,true).Select(t=>t.id)),"CHECK added files or receipts");
      Console.WriteLine("PASS | SZ7 read-only CHECK, changed phone digest, same-size same-time PC replacement and restored bytes");
      Console.WriteLine("PASS | SZ7 locked receipt reports storage on CHECK and OPEN, then verifies after unlock");
    }
    static void CheckLockedCandidates(string parent){
      var box=new Inbox(parent);
      byte[] bytes=new byte[2048];
      bytes[0]=255;bytes[1]=216;bytes[2]=255;
      string digest;
      using(var input=new MemoryStream(bytes))digest=Inbox.Hash(input);
      foreach(string name in new[]{"one.jpg","two.jpg"})File.WriteAllBytes(Path.Combine(box.root,name),bytes);
      // Use the actual enumeration order. Do not assume an alphabetical listing.
      var paths=new DirectoryInfo(box.root).EnumerateFiles().Select(f=>f.FullName).ToArray();
      Check(paths.Length==2&&box.Match(bytes.Length,digest)==paths[0],"prime size index");
      using(File.Open(paths[0],FileMode.Open,FileAccess.Read,FileShare.None))
      using(var transfer=new Inbox.Transfer(box,(a,b,c)=>{})){
        string status;
        try{status=box.Match(bytes.Length,digest)==paths[1]?"verified":"missing";}
        catch(IOException){status="storage";}
        Console.WriteLine("locked first candidate | 2048 bytes, readable matching second candidate: "+status);
        Check(status=="verified","locked first file hid matching second file");
        box.lookup=hash=>hash==digest?Path.GetFileName(paths[0]):null;
        string name=Convert.ToBase64String(System.Text.Encoding.UTF8.GetBytes("copy.jpg"));
        transfer.Begin(new[]{"OPEN",digest,"2048","0",name});
        Check(box.Files().Single()==paths[1]&&Directory.GetFiles(box.root).Length==2,"OPEN missed healthy copy");
        bool uncertain=false;
        try{box.Match(bytes.Length,new string('0',64));}catch(IOException){uncertain=true;}
        Check(uncertain,"unreadable candidate was treated as missing");
      }
      Check(box.Match(bytes.Length,new string('0',64))==null,"readable non-matches should be missing");
      Console.WriteLine("PASS | locked first file, matching sibling, OPEN dedup and uncertain negative");
    }
    static void Run(string[] args){
      var root=Path.Combine(Path.GetTempPath(),"ShizhenSync-"+Guid.NewGuid().ToString("N"));
      Directory.CreateDirectory(root);
      CheckIdentity(args,Path.Combine(root,"identity"));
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
            CheckHomeCopies(test,box.root);
            Check(db.Waiting(box.root)==2,"idempotent retry");
          }
          saved.Delete();test.StandardInput.WriteLine("closed");
          Check(test.StandardOutput.ReadLine()=="unpaired"&&test.WaitForExit(6000)&&test.ExitCode==0,"revoke");
          Check(!saved.Exists&&db.Waiting(box.root)==2&&File.Exists(Path.Combine(box.root,"backup.jpg")),"retention");
          Console.WriteLine("PASS | home pair, DPAPI restart, reject second phone, repeat backup, queue, revoke and retention");
          CheckLockedCandidates(Path.Combine(root,"locked17"));
        }
        Console.WriteLine("PASS | TLS pin, pairing, private thumbnail page, two-way sync, conflict, reconnect, single device, revoke, undo and export verification");
      }
    }
  }
}
