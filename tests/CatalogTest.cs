using System;
using System.Collections.Generic;
using System.Linq;
using System.IO;
using System.Web.Script.Serialization;
namespace Shizhen {
  class CatalogTest {
    static Catalog db;
    static JavaScriptSerializer json=new JavaScriptSerializer();
    static object Op(string op, params string[] pairs){
      var m=new Dictionary<string,string>{{"op",op}};
      for(int i=0;i<pairs.Length;i+=2)m[pairs[i]]=pairs[i+1];
      return db.Request(m);
    }
    static Catalog.Job Start(string ids){
      return (Catalog.Job)Op("begin","job","{\"key\":\"42\",\"title\":\"test\"}","ids",ids);
    }
    static Catalog.Job Commit(params Catalog.Record[] r){
      return (Catalog.Job)Op("commit","key","42","elapsed","30","batch",json.Serialize(r));
    }
    static void Assert(bool condition,string message){
      if(!condition)throw new Exception(message);
    }
    // Read the same serialized reply as the Windows album. Before per-file
    // versions were returned, the viewer used the scene revision for every row.
    sealed class Reply {
      public long[] pinVersions {get;set;}
    }
    static long[] PinVersions(Catalog.Change change){
      return json.Deserialize<Reply>(json.Serialize(change)).pinVersions;
    }
    static void RegroupPins(){
      string[] scene={"a","b","c"};
      var a=db.StoryEdit("a","P","1",0,scene);
      var versions=PinVersions(a);
      long expected=versions==null?a.rev:versions[1];
      var b=db.StoryEdit("b","P","1",expected,new[]{"b","c"});
      if(!b.ok)Console.WriteLine("FAIL | split scene, pin untouched b: viewer expected "+expected+", catalog returned "+b.rev);
      Assert(a.ok&&b.ok,"split scene should not cause a stale pin conflict");
      Assert(versions.SequenceEqual(new[]{a.rev,0L,0L})&&PinVersions(b).SequenceEqual(new[]{b.rev,0L}),"independent pin versions");
      Assert(!db.StoryState().ContainsKey("c"),"untouched scene member acquired a row");
      var repeat=db.StoryEdit("b","P","1",0,new[]{"c","b"});
      Assert(repeat.ok&&repeat.rev==b.rev&&PinVersions(repeat).SequenceEqual(new[]{0L,b.rev}),"idempotent pin preserves member order");

      // Both sub-scenes have pins. Keeping the last selected member still
      // requires clearing the first one, so a stale request must fail.
      var stale=db.StoryEdit("b","P","1",a.rev,scene);
      Assert(!stale.ok&&stale.rev==b.rev&&PinVersions(stale).SequenceEqual(new[]{a.rev,b.rev,0L}),"stale merged selection");
      var merged=db.StoryEdit("b","P","1",b.rev,scene);
      Assert(merged.ok&&merged.rev>b.rev&&PinVersions(merged).SequenceEqual(new[]{merged.rev,b.rev,0L}),"merged pins update only changed rows");
      var state=db.StoryState();
      Assert(state["a"][3]=="0"&&state["b"][3]=="1"&&db.StoryChanges(b.rev).Single()[0]=="a","sparse pin changes");
      var again=db.StoryEdit("b","P","1",b.rev,scene);
      Assert(again.ok&&again.rev==merged.rev&&PinVersions(again).SequenceEqual(PinVersions(merged)),"merged pin retry");
      var swap=db.StoryEdit("c","P","1",merged.rev,scene);
      Assert(swap.ok&&PinVersions(swap).SequenceEqual(new[]{merged.rev,swap.rev,swap.rev}),"replace representative");
      var clear=db.StoryEdit("c","P","0",swap.rev,scene);
      Assert(clear.ok&&PinVersions(clear).SequenceEqual(new[]{merged.rev,swap.rev,clear.rev}),"release representative");
      var favorite=db.StoryEdit("c","F","1",0,scene);
      Assert(favorite.ok&&PinVersions(favorite)==null&&db.StoryState()["c"][4]==clear.rev.ToString(),"favorite independence");
      Console.WriteLine("PASS | SQLite split and merged scenes, sparse pin versions, stale edits, retries and favorites");
    }
    static void AssessmentTest(){
      string digest=new string('a',64);
      db.Register(new[]{"f","g","h"}.Select(id=>new Entry{id=id,path="test/"+id,name=id}));
      Start("f,g,h");
      Commit(new Catalog.Record{id="f",hash=digest,meta="{}"},
             new Catalog.Record{id="g",hash=digest,reuse=true},
             new Catalog.Record{id="h",hash=digest,meta="{}",preview=true});
      Op("finish");
      Op("assess","id","f","hash",digest,"blink","yes","blur","unknown");
      Assert(db.SuspendVerified("f",digest)&&db.SuspendVerified("g",digest),"suspend both originals");
      Assert(((List<string[]>)Op("assessments","key","*")).Count==0,"pending copies in assessment");
      Start("h");Commit(new Catalog.Record{id="h",hash=digest,meta="{}",preview=true});Op("finish");
      Start("f,g");
      Commit(new Catalog.Record{id="f",hash=digest,reuse=true},new Catalog.Record{id="g",hash=digest,reuse=true});
      Op("finish");
      var entries=(List<string[]>)Op("assessments","key","42");
      Assert(entries.Count==1&&entries[0].SequenceEqual(new[]{digest,"yes","unknown"}),"distinct labels");
      Assert(((List<string[]>)Op("assessments","key","other")).Count==0,"assessment scope");
      Assert((string)Op("markOf","id","f")=="","human label is not a mark");
      bool blocked=false;
      try{Op("assess","id","h","hash",digest,"blink","no","blur","no");}catch(IOException){blocked=true;}
      Assert(blocked,"cannot label preview with someone else's digest");
      blocked=false;
      try{Op("assess","id","g","hash",new string('b',64),"blink","no","blur","yes");}catch(IOException){blocked=true;}
      Assert(blocked,"stale photo cannot overwrite label");
      blocked=false;
      try{Op("assess","id","g","hash",digest,"blink","invalid","blur","yes");}catch(IOException){blocked=true;}
      Assert(blocked,"label values are constrained");
      Assert(((List<string[]>)Op("assessments","key","*")).Single()[1]=="yes","invalid edit kept answer");
      Op("unassess","id","g","hash",digest);
      Assert(((List<string[]>)Op("assessments","key","*")).Count==0,"remove a shared answer");
      Op("assess","id","g","hash",digest,"blink","no","blur","yes");
      Op("forget","key","42");
      db.Register(new[]{new Entry{id="f",path="test/f",name="f"}});
      Start("f");Commit(new Catalog.Record{id="f",hash=digest,meta="{}"});Op("finish");
      Assert(((List<string[]>)Op("assessments","key","*")).Count==0,"last copy removed clears labels");
      Console.WriteLine("PASS | SQLite assessment scope, duplicate editing, validation and cleanup");
    }
    static void Main(){
      Catalog.CheckManifest();
      Catalog.CheckIntegrityUpgrade();
      Catalog.CheckSourceEligibility();
      Catalog.CheckSharedUpgrade();
      var brand=System.Text.Encoding.ASCII.GetBytes("\0\0\0\u001cftypmif1\0\0\0\0mif1heichevc");
      Assert(Originals.IsHeic(brand),"compatible HEIC brand");
      brand[3]=20;
      Assert(!Originals.IsHeic(brand),"ignore brands beyond ftyp");
      Assert(!Originals.IsHeic(System.Text.Encoding.ASCII.GetBytes("\0\0\0\u0014ftypavif\0\0\0\0mif1")),"do not intercept AVIF");
      Assert(!Originals.IsHeic(new byte[5]),"short input");
      Assert(Originals.IsHeic(System.Text.Encoding.ASCII.GetBytes("\0\0\0\u0010ftypheic\0\0\0\0")),"primary HEIC brand");
      // Synthetic identity rows. No WebView, source file reads or real library.
      var dir=Path.Combine(Path.GetTempPath(),"Shizhen-QA-"+Guid.NewGuid().ToString("N"));
      Directory.CreateDirectory(dir);
      string registry=Path.Combine(dir,"none.json");
      using(db=new Catalog(dir,registry)){
        Op("migrated");
        db.Register(new[]{"a","b","c"}.Select(id=>new Entry{id=id,path="test/"+id,name=id}));
        Assert(Start("a,b,c").total==3,"queue");
        var first=new Catalog.Record{id="a",hash="A",meta="{}",thumb="YWJj"};
        Assert(Commit(first).done==1,"first commit");
        bool rollback=false;
        try{Commit(new Catalog.Record{id="b",reuse=true,hash="A"},new Catalog.Record{id="invalid"});}
        catch(IOException){rollback=true;}
        Assert(rollback,"reject invalid batch");
      }
      using(db=new Catalog(dir,registry)){
        Assert(((string[])Op("next")).Length==2,"durable resume after rollback");
        var job=Commit(new Catalog.Record{id="b",reuse=true,hash="A"},new Catalog.Record{id="c",hash="C",meta="{\"faces\":[]}",thumb="eHl6"});
        Assert(job.cached==1&&job.done==3,"content reuse");
        Op("finish");
        Assert(db.Thumb("b").SequenceEqual(db.Thumb("a")),"shared thumbnail");
        Op("mark","id","b","value","keep");
        Assert(Start("a,b,c").cached==3,"incremental import");Op("finish");
        Op("compact");
        var rows=(List<string[]>)Op("list","key","42","after","");
        Assert(rows.Count==3&&rows[1][4]=="keep","manual decision");
        var compact=(Catalog.AlbumPage)Op("list","key","42","after","","compact","1");
        Assert(compact.metadata.Count==2&&compact.rows.Count==3,"transfer shared metadata once");
        for(int i=0;i<rows.Count;i++){
          var restored=(string[])compact.rows[i].Clone();
          restored[1]=compact.metadata[int.Parse(restored[1])];
          Assert(restored.SequenceEqual(rows[i]),"page keeps individual fields");
        }
        var tail=(Catalog.AlbumPage)Op("list","key","*","after","b","compact","1");
        Assert(tail.rows.Count==1&&tail.rows[0][1]=="0"&&tail.metadata.Single()==rows[2][1],"page-local metadata");
        Console.WriteLine("PASS | compact album pages, mark isolation and cursor");
        RegroupPins();
        Op("forget","key","42");
        Assert(!db.Cached("A")&&!db.Cached("C"),"orphan removal");
        db.Register(new[]{"d","e"}.Select(id=>new Entry{id=id,path="test/"+id,name=id}));
        Start("d,e");
        Commit(new Catalog.Record{id="d",hash="D",meta="{\"faces\":[{}]}"},
               new Catalog.Record{id="e",hash="E",meta="{\"faces\":[]}"});
        Op("finish");
        Op("mark","id","d","value","keep");
        Assert(!db.Cached("D")&&db.Cached("E"),"legacy portrait-only refresh");
        Assert(Start("d,e").cached==1,"refresh queue");
        Commit(new Catalog.Record{id="d",hash="D",meta="{\"faces\":[{}],\"focusLargest\":true}"});
        Op("finish");
        Assert(db.Cached("D")&&Start("d,e").cached==2,"new portrait cache");
        Op("finish");
        Assert(((List<string[]>)Op("list","key","42","after",""))[0][4]=="keep","upgrade preserves mark");
        AssessmentTest();
      }
      Console.WriteLine("PASS: SQLite rollback, restart, queue, dedup, marks, compaction and removal");
    }
  }
}
