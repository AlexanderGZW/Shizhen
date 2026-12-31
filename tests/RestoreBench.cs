using System;
using System.IO;
using System.Diagnostics;
using System.Linq;

namespace Shizhen {
  sealed partial class Catalog {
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
