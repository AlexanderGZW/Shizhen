using System;
using System.IO;
using System.Diagnostics;
using System.Linq;

namespace Shizhen {
  sealed partial class Catalog {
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
          db.RecoveryList(ids.Take(50).ToArray(),null);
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
