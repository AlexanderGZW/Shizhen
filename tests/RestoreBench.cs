using System;
using System.IO;
using System.Diagnostics;
using System.Linq;

namespace Shizhen {
  sealed partial class Catalog {
    // Reproduce interrupted imports and verification failures with the real
    // native queue/approval code and a private temporary catalog.
    void Recheck(Record r){
      Transaction(()=>{
        Exec("INSERT INTO queue(id) VALUES(?)",r.id);
        Save(r,new Job{key="test",title="test",recheck=true});
        Sweep();
      });
    }
    void OnlyAllowed(string[] ids,params string[] expected){
      try{
        var actual=RecoveryList(ids,null);
        if(!actual.Select(x=>x.id).SequenceEqual(expected))
          throw new Exception("unexpected recovery scope: "+String.Join(",",actual.Select(x=>x.id)));
      }catch(IOException){if(expected.Length!=0)throw;}
    }
    internal static void CheckSourceEligibility(){
      string root=Path.Combine(Path.GetTempPath(),"Eligibility-"+Guid.NewGuid().ToString("N"));
      Directory.CreateDirectory(root);
      try{
        var token=new string('c',64);
        var other=new string('d',64);
        var ids=new[]{"a","b","new"};
        using(var db=new Catalog(root,null)){
          db.Register(new[]{new Entry{id="a",path="X/a.jpg"}});
          db.Recheck(new Record{id="a",hash=token,meta="{}",thumb="YWJj"});
          db.Register(new[]{new Entry{id="b",path="X/b.jpg"}});
          db.Recheck(new Record{id="b",hash=token,reuse=true});
          db.MarkIf("a","","keep");
          db.Exec("INSERT INTO story(id,f,p) VALUES('a',1,1)");
          var pair=new[]{"a","b"};
          var oldGrant=db.RecoveryList(pair,null);
          if(!db.CanShare(pair,null)||!db.CanShare(null,oldGrant)||db.SuspendVerified("a",other)||
             !db.SuspendVerified("a",token)||db.SuspendVerified("a",token))
            throw new Exception("digest guard or repeated suspension");
          if(db.CanShare(pair,null)||db.CanShare(null,oldGrant)||!db.CanShare(new[]{"b"},null)||
             db.VerifiedDigest("a")!=null||db.VerifiedDigest("b")!=token||db.Thumb("a").Length!=3)
            throw new Exception("stale sharing scope or damaged copy");
          db.OnlyAllowed(ids,"b");
          var skip=db.CopySelected(root,new[]{"a"},()=>false,(i,n)=>{});
          if(skip.skipped!=1||skip.copied!=0)throw new Exception("suspended export");
          db.Recheck(new Record{id="a",hash=token,reuse=true});
          if(!db.CanShare(null,oldGrant)||db.MarkOf("a")!="keep"||db.One("SELECT f FROM story WHERE id='a'")!="1")
            throw new Exception("same original recheck lost decisions");
          Console.WriteLine("PASS | viewer digest guard, isolated suspension, stale grants, export and same-content recheck");
          db.Recheck(new Record{id="a",failed=true,meta="{}"});
          db.OnlyAllowed(ids,"a","b");  // Missing drive, no evidence of corruption.
          db.Recheck(new Record{id="a",failed=true,invalid=true,changed=true,meta="{}"});
          db.OnlyAllowed(ids,"b");
          if(db.MarkOf("a")!="keep"||db.Thumb("b").Length!=3)throw new Exception("shared cache damaged");
          db.Recheck(new Record{id="a",reuse=true,hash=token});
          db.OnlyAllowed(ids,"a","b");
          db.Register(new[]{new Entry{id="new",path="x/A.JPG"}});
          db.Recheck(new Record{id="new",failed=true,invalid=true,meta="{}"});
          db.OnlyAllowed(ids,"b");
          if(db.MarkOf("a")!="keep"||db.MarkOf("new")!=""||
             db.CopySelected(root,new[]{"a","new"},()=>false,(a,b)=>{}).skipped!=2)
            throw new Exception("stale same-path record");
        }
        using(var db=new Catalog(root,null)){
          db.OnlyAllowed(ids,"b");
          db.Recheck(new Record{id="new",reuse=true,hash=token});
          db.OnlyAllowed(ids,"b","new");
          if(db.MarkOf("a")!=null||db.MarkOf("new")!="keep"||
             db.One("SELECT f+p FROM story WHERE id='new'")!="2"||
             db.One("SELECT count(*) FROM decisions WHERE id='new'")!="1")
            throw new Exception("same-content decisions lost");
          // A queued old id cannot invalidate the new file after it succeeds.
          db.Register(new[]{new Entry{id="a",path="X/a.jpg"}});
          db.Recheck(new Record{id="a",failed=true,invalid=true,changed=true,meta="{}"});
          db.OnlyAllowed(ids,"b","new");
          if(db.MarkOf("a")!=null)throw new Exception("stale id resurrected");
          db.Recheck(new Record{id="new",failed=true,invalid=true,meta="{}"});
          db.Recheck(new Record{id="new",hash=other,meta="{}"});
          if(db.SuspendVerified("new",token)||db.VerifiedDigest("new")!=other)
            throw new Exception("late viewer invalidated a newer analysis");
          if(db.MarkOf("new")!=""||db.One("SELECT 1 FROM story WHERE id='new'")!=null||
             db.One("SELECT 1 FROM decisions WHERE id='new'")!=null)
            throw new Exception("manual decisions transferred to unrelated bytes");
          db.Recheck(new Record{id="b",failed=true,invalid=true,meta="{}"});
          db.OnlyAllowed(ids,"new");
          db.Register(new[]{new Entry{id="legacy",path="X/legacy.jpg"}});
          db.Save(new Record{id="legacy",hash=other,meta="{}",album="x",albumTitle="x",mark=""},null);
          db.OnlyAllowed(new[]{"legacy","new"},"new");
        }
      }finally{Directory.Delete(root,true);}
      Console.WriteLine("PASS | per-source eligibility, retry after 409, transient offline, same-path replacement and aliases");
    }
    internal static void CheckSharedUpgrade(){
      string root=Path.Combine(Path.GetTempPath(),"Shared-"+Guid.NewGuid().ToString("N"));
      string shared=new string('1',64),other=new string('2',64);
      var ids=new[]{"a","b","single"};
      Directory.CreateDirectory(root);
      try{
        using(var db=new Catalog(root,null)){
          db.Register(new[]{new Entry{id="a",path="a.jpg"}});
          db.Recheck(new Record{id="a",hash=shared,meta="{}",thumb="YWJj"});
          db.Register(new[]{new Entry{id="b",path="b.jpg"}});
          db.Recheck(new Record{id="b",hash=shared,reuse=true});
          db.Register(new[]{new Entry{id="single",path="single.jpg"}});
          db.Recheck(new Record{id="single",hash=other,meta="{}"});
          db.Exec("DELETE FROM settings WHERE k='sourceScope96'");
        }
        using(var db=new Catalog(root,null)){
          db.OnlyAllowed(ids,"single");
          db.Recheck(new Record{id="b",hash=shared,meta="{}",thumb="YWJj"});
          db.OnlyAllowed(ids,"b","single");
        }
        using(var db=new Catalog(root,null)){
          db.OnlyAllowed(ids,"b","single");
          db.Recheck(new Record{id="a",hash=shared,reuse=true});
          db.OnlyAllowed(ids,ids);
        }
        using(var db=new Catalog(root,null))db.OnlyAllowed(ids,ids);
      }finally{Directory.Delete(root,true);}
      Console.WriteLine("PASS | one-time v0.9.6 shared-source migration and independent revalidation");
    }
    internal static void CheckIntegrityUpgrade(){
      string root=Path.Combine(Path.GetTempPath(),"Integrity-"+Guid.NewGuid().ToString("N"));
      Directory.CreateDirectory(root);
      try{
        string token=new string('b',64);
        using(var db=new Catalog(root,null)){
          db.Register(new[]{new Entry{id="a",path="x/sample.HeIc"},new Entry{id="b",path="x/sample.dng"}});
          db.Exec("INSERT INTO analysis VALUES(?,?,2)",token,"{}");
          db.Exec("INSERT INTO thumbs VALUES(?,?)",token,new byte[]{1,2,3});
          db.Exec("INSERT INTO photos VALUES('a','A','old','keep',?)",token);
          db.Exec("INSERT INTO photos VALUES('b','B','copy','',?)",token);
          db.Exec("INSERT INTO story(id,f,p) VALUES('a',1,1)");
          db.Exec("DELETE FROM settings WHERE k='integrity96'");
        }
        using(var db=new Catalog(root,null)){
          if(db.Cached(token)||db.Thumb("a").Length!=3||db.MarkOf("a")!="keep"||
             db.One("SELECT f+p FROM story WHERE id='a'")!="2")
            throw new Exception("legacy integrity state");
          try{db.RecoveryList(new[]{"a"},null);throw new Exception("unverified restore");}
          catch(IOException){}
          if(db.CopySelected(root,new[]{"a"},()=>false,(a,b)=>{}).skipped!=1)throw new Exception("unverified export");
          db.Exec("INSERT INTO queue(id) VALUES('a')");
          db.Save(new Record{id="a",hash=token,preview=true,invalid=true,meta="{}"},new Job());
          if(db.Cached(token)||db.One("SELECT quality FROM analysis JOIN photos USING(token) WHERE id='a'")!="1")
            throw new Exception("preview was promoted");
          db.Exec("INSERT INTO queue(id) VALUES('a')");
          db.Save(new Record{id="a",hash=token,meta="{}"},new Job());
          if(!db.Cached(token)||db.MarkOf("a")!="keep"||db.RecoveryList(new[]{"a"},null).Length!=1)
            throw new Exception("full analysis failed to restore eligibility");
          db.OnlyAllowed(new[]{"a","b"},"a");
          if(db.Thumb("b").Length!=3)throw new Exception("offline legacy thumbnail lost");
          db.Exec("INSERT INTO queue(id) VALUES('a')");
          db.Save(new Record{id="a",failed=true,invalid=true,meta="{}"},new Job());
          if(db.One("SELECT quality FROM analysis JOIN photos USING(token) WHERE id='a'")!="0")
            throw new Exception("stale full result survived a failed recheck");
        }
      }finally{Directory.Delete(root,true);}
      Console.WriteLine("PASS | integrity migration, marks, preview downgrade, restore and export gating");
    }
    internal static void CheckManifest(){
      string root=Path.Combine(Path.GetTempPath(),"Manifest-"+Guid.NewGuid().ToString("N"));
      Directory.CreateDirectory(root);
      try{
        using(var db=new Catalog(root,null)){
          var ids=Enumerable.Range(1,5000).Select(i=>i.ToString("x32")).Reverse().ToArray();
          var js=Json();
          db.Transaction(()=>{
            foreach(var id in ids.Concat(new[]{"unverified","invalid"})){
              var token=id=="invalid"?id:id.PadLeft(64,'0');
              var data=js.Serialize(new Entry{id=id,name=id+".jpg",path=Path.Combine(root,id+".jpg"),size=1024,version=10});
              db.Exec("INSERT INTO sources VALUES(?,?,?)",id,id,data);
              db.Exec("INSERT INTO analysis VALUES(?,?,?)",token,"{}",id=="unverified"?1:2);
              db.Exec("INSERT INTO photos VALUES(?,?,?,?,?)",id,"test","test","keep",token);
            }
          });
          var input=ids.Take(511).Concat(new[]{"missing","unverified","invalid",ids[0]}).Concat(ids.Skip(511)).ToArray();
          var oldGrant=db.RecoveryList(ids,null);
          if(!db.CanShare(ids,null)||!db.CanShare(null,oldGrant)||!db.CanShare(new[]{"unverified"},null))
            throw new Exception("valid multi-page grant or ordinary preview refused");
          db.Exec("UPDATE photos SET token=? WHERE id=?",oldGrant[0].digest,ids[512]);
          if(db.CanShare(null,oldGrant))throw new Exception("stale digest on a later page");
          db.Exec("UPDATE photos SET token=? WHERE id=?",oldGrant[512].digest,ids[512]);
          var days=input.Select((id,n)=>(20250401+n%28).ToString()).ToArray();
          var times=new long[3];
          for(int i=0;i<times.Length;i++){
            var sw=Stopwatch.StartNew();
            var list=db.RecoveryList(input,null,days);
            times[i]=sw.ElapsedMilliseconds;
            if(list[0].day!=20250401||list[511].day!=20250401+515%28||!ids.SequenceEqual(list.Select(x=>x.id))||list.Any(x=>x.digest!=x.id.PadLeft(64,'0')||x.album!="test"||Path.GetFileName(x.path)!=x.id+".jpg"))
              throw new Exception("Recovery scope, order or metadata changed");
          }
          Array.Sort(times);
          Console.WriteLine("RecoveryList 5000 entries (median of 3): "+times[1]+" ms");
        }
      }finally{Directory.Delete(root,true);}
    }
  }
}
