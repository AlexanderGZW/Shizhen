using System;
using System.IO;
using System.Linq;
using System.Collections.Generic;
using System.Runtime.InteropServices;
using System.Web.Script.Serialization;

namespace Shizhen {
  // The OS SQLite library is part of Windows 10/11. SQL is fixed here. The web
  // view only has named catalog operations, never file paths or arbitrary SQL.
  sealed partial class Catalog : IDisposable {
    const string D="winsqlite3.dll";
    [DllImport(D,ExactSpelling=true,CharSet=CharSet.Unicode)] static extern int sqlite3_open16(string path,out IntPtr db);
    [DllImport(D)] static extern int sqlite3_close(IntPtr db);
    [DllImport(D)] static extern IntPtr sqlite3_errmsg16(IntPtr db);
    [DllImport(D,ExactSpelling=true,CharSet=CharSet.Unicode)] static extern int sqlite3_prepare16_v2(IntPtr db,string sql,int bytes,out IntPtr stmt,IntPtr tail);
    [DllImport(D,ExactSpelling=true,CharSet=CharSet.Unicode)] static extern int sqlite3_bind_text16(IntPtr s,int i,string v,int size,IntPtr copy);
    [DllImport(D)] static extern int sqlite3_bind_blob(IntPtr s,int i,byte[] b,int size,IntPtr copy);
    [DllImport(D)] static extern int sqlite3_step(IntPtr s);
    [DllImport(D)] static extern int sqlite3_finalize(IntPtr s);
    [DllImport(D)] static extern int sqlite3_column_count(IntPtr s);
    [DllImport(D)] static extern IntPtr sqlite3_column_text16(IntPtr s,int col);
    [DllImport(D)] static extern IntPtr sqlite3_column_blob(IntPtr s,int col);
    [DllImport(D)] static extern int sqlite3_column_bytes(IntPtr s,int col);

    IntPtr db;
    static JavaScriptSerializer Json(){return new JavaScriptSerializer{MaxJsonLength=int.MaxValue};}
    public void Dispose(){lock(this){if(db!=IntPtr.Zero){sqlite3_close(db);db=IntPtr.Zero;}}}
    void Check(int rc){if(rc!=0)throw new IOException(Marshal.PtrToStringUni(sqlite3_errmsg16(db)));}
    void Run(string sql,Action<IntPtr> row,params object[] args){
      if(db==IntPtr.Zero)throw new ObjectDisposedException("Catalog");
      IntPtr s;
      Check(sqlite3_prepare16_v2(db,sql,-1,out s,IntPtr.Zero));
      try{
        for(int i=0;i<args.Length;i++){
          var blob=args[i] as byte[];
          Check(blob!=null?sqlite3_bind_blob(s,i+1,blob,blob.Length,new IntPtr(-1)):
            sqlite3_bind_text16(s,i+1,Convert.ToString(args[i]),-1,new IntPtr(-1)));
        }
        int rc;
        while((rc=sqlite3_step(s))==100){if(row!=null)row(s);}
        if(rc!=101)Check(rc);
      }finally{sqlite3_finalize(s);}
    }
    void Exec(string sql,params object[] args){Run(sql,null,args);}
    List<string[]> Query(string sql,params object[] args){
      var list=new List<string[]>();
      Run(sql,s=>{
        var v=new string[sqlite3_column_count(s)];
        for(int i=0;i<v.Length;i++)v[i]=Marshal.PtrToStringUni(sqlite3_column_text16(s,i));
        list.Add(v);
      },args);
      return list;
    }
    string One(string sql,params object[] args){
      var list=Query(sql,args);return list.Count==0?null:list[0][0];
    }
    void Transaction(Action work){
      Exec("BEGIN IMMEDIATE");
      try{work();Exec("COMMIT");}catch{try{Exec("ROLLBACK");}catch{}throw;}
    }
    public Catalog(string folder,string registry){
      Check(sqlite3_open16(Path.Combine(folder,"catalog-v3.sqlite"),out db));
      Exec("PRAGMA busy_timeout=6000");
      Exec("PRAGMA journal_mode=WAL");
      Exec("PRAGMA synchronous=FULL");
      Exec("PRAGMA foreign_keys=ON");InitReceipts();
      Exec("CREATE TABLE IF NOT EXISTS settings(k TEXT PRIMARY KEY,v TEXT NOT NULL)");
      Exec("CREATE TABLE IF NOT EXISTS sources(id TEXT PRIMARY KEY,pathkey TEXT NOT NULL,data TEXT NOT NULL)");
      Exec("CREATE INDEX IF NOT EXISTS ix_path ON sources(pathkey)");
      Exec("CREATE TABLE IF NOT EXISTS analysis(token TEXT PRIMARY KEY,meta TEXT NOT NULL,quality INTEGER NOT NULL)");
      // Only verified originals can receive a human assessment. Identical
      // content shares one answer, removed when the last analysis is swept.
      Exec("CREATE TABLE IF NOT EXISTS assessments(token TEXT PRIMARY KEY REFERENCES analysis(token) ON DELETE CASCADE,"+
        "blink TEXT NOT NULL CHECK(blink IN ('yes','no','unknown')),blur TEXT NOT NULL CHECK(blur IN ('yes','no','unknown')))");
      Exec("CREATE TABLE IF NOT EXISTS thumbs(token TEXT PRIMARY KEY REFERENCES analysis ON DELETE CASCADE,image BLOB)");
      Exec("CREATE TABLE IF NOT EXISTS photos(id TEXT PRIMARY KEY REFERENCES sources,album TEXT,title TEXT,mark TEXT,token TEXT REFERENCES analysis)");
      // While the source is unreadable, keep the digest behind its manual
      // decisions separately. This table must never grant access to bytes.
      Exec("CREATE TABLE IF NOT EXISTS priorContent(id TEXT PRIMARY KEY REFERENCES photos ON DELETE CASCADE,digest TEXT NOT NULL)");
      // Rows predating this table keep their original mobile identity.
      // New imports never reuse a reference from a forgotten album.
      Exec("CREATE TABLE IF NOT EXISTS photoGeneration(id TEXT PRIMARY KEY REFERENCES photos ON DELETE CASCADE,generation TEXT NOT NULL)");
      Exec("CREATE TABLE IF NOT EXISTS story(id TEXT PRIMARY KEY REFERENCES photos ON DELETE CASCADE,f INTEGER DEFAULT 0,fv INTEGER DEFAULT 0,p INTEGER DEFAULT 0,pv INTEGER DEFAULT 0)");
      if(Get("storyLibrary")==null)Put("storyLibrary",Guid.NewGuid().ToString("N"));
      Exec("CREATE INDEX IF NOT EXISTS ix_album ON photos(album,id)");
      Exec("CREATE INDEX IF NOT EXISTS ix_token ON photos(token)");
      Exec("CREATE TABLE IF NOT EXISTS decisions(seq INTEGER PRIMARY KEY AUTOINCREMENT,id TEXT REFERENCES photos ON DELETE CASCADE,beforeMark TEXT,afterMark TEXT)");
      Exec("CREATE TABLE IF NOT EXISTS queue(pos INTEGER PRIMARY KEY,id TEXT UNIQUE REFERENCES sources)");
      // Retain thumbnail, story and manual decisions. A full analysis from a
      // decoder without structure checks must not authorize a restore/export.
      bool alreadyChecked=Get("integrity96")!=null;
      if(!alreadyChecked)Transaction(()=>{
        var formats=Originals.Extensions.Concat(new[]{".jpg",".jpeg",".jfif"});
        var affected=String.Join(" OR ",formats.Select(x=>"s.pathkey LIKE '%"+x+"'"));
        Exec("UPDATE analysis SET quality=-1 WHERE quality=2 AND (instr(meta,'\"detectedFormat\":\"HEIC\"')>0 "+
             "OR token IN (SELECT p.token FROM photos p JOIN sources s USING(id) WHERE "+affected+"))");
        Put("integrity96","done");
      });
      if(Get("sourceScope96")==null)Transaction(()=>{
        // v0.9.6 tracked eligibility only on the shared digest. We cannot
        // infer which paths were rechecked. Quarantine ambiguous groups once.
        if(alreadyChecked)Exec("UPDATE analysis SET quality=-1 WHERE quality=2 AND token IN "+
          "(SELECT token FROM photos GROUP BY token HAVING count(*)>1)");
        Put("sourceScope96","done");
      });
      if(Get("legacy")==null&&File.Exists(registry)){
        var entries=Json().Deserialize<Dictionary<string,Entry>>(File.ReadAllText(registry));
        if(entries!=null)Register(entries.Values);
      }
    }
    string Get(string key){return One("SELECT v FROM settings WHERE k=?",key);}
    void Put(string key,string val){Exec("INSERT OR REPLACE INTO settings(k,v) VALUES(?,?)",key,val);}
    public void Register(IEnumerable<Entry> entries){
      lock(this)Transaction(()=>{
        var js=Json();
        foreach(var item in entries)
          Exec("INSERT OR IGNORE INTO sources VALUES(?,?,?)",item.id,item.path.ToUpperInvariant(),js.Serialize(item));
      });
    }
    public Entry Source(string id){
      lock(this){
        var data=One("SELECT data FROM sources WHERE id=?",id);
        return data==null?null:Json().Deserialize<Entry>(data);
      }
    }
    public byte[] Thumb(string id){
      lock(this){
        byte[] bytes=null;
        Run("SELECT image FROM photos JOIN thumbs USING(token) WHERE id=?",s=>{
          var b=sqlite3_column_blob(s,0);
          if(b==IntPtr.Zero)return;
          bytes=new byte[sqlite3_column_bytes(s,0)];
          Marshal.Copy(b,bytes,0,bytes.Length);
        },id);
        return bytes;
      }
    }
    // 0.3 caches have no eyelid ratios and measure the first face even if
    // it is very small. Only those portraits need an original-file refresh.
    // The application serializes both fields with JSON.stringify.
    const string CurrentPortrait="(instr(meta,'\"faces\":[{')=0 OR instr(meta,'\"focusLargest\":true')>0)";
    public bool Cached(string hash){
      lock(this)return One("SELECT 1 FROM analysis WHERE token=? AND quality=2 AND "+CurrentPortrait,hash)!=null;
    }
    void Sweep(){
      // Do not cascade away a human assessment during an unrelated import
      // while the only remaining copy of its original is awaiting a recheck.
      Exec("DELETE FROM analysis WHERE NOT EXISTS(SELECT 1 FROM photos WHERE photos.token=analysis.token) "+
        "AND NOT (EXISTS(SELECT 1 FROM assessments WHERE assessments.token=analysis.token) "+
        "AND EXISTS(SELECT 1 FROM photos WHERE photos.token='pending:'||analysis.token))");
      Exec("DELETE FROM sources WHERE NOT EXISTS(SELECT 1 FROM photos WHERE photos.id=sources.id) AND NOT EXISTS(SELECT 1 FROM queue WHERE queue.id=sources.id)");
    }
    #pragma warning disable 0649 // populated by JavaScriptSerializer
    public sealed class Job {
      public string key,title;
      public bool peek,recheck;
      public int total,done,cached,unchanged,errors,miss;
      public long elapsed;
    }
    public sealed class Record {
      public string id,meta,hash,thumb,mark,album,albumTitle;
      public bool failed,preview,miss,reuse,invalid,changed;
    }
    #pragma warning restore 0649
    Job Current(){string v=Get("job");return String.IsNullOrEmpty(v)?null:Json().Deserialize<Job>(v);}
    // Leave the shared analysis in place for other verified files. Group
    // unverified copies under a different token, sharing one preview only.
    void Suspend(string token,string id){
      var pending="pending:"+token;
      Exec("INSERT OR IGNORE INTO analysis SELECT ?,meta,-1 FROM analysis WHERE token=?",pending,token);
      Exec("INSERT OR IGNORE INTO thumbs SELECT ?,image FROM thumbs WHERE token=?",pending,token);
      if(id==null)Exec("UPDATE photos SET token=? WHERE token=?",pending,token);
      else Exec("UPDATE photos SET token=? WHERE id=? AND token=?",pending,id,token);
    }
    internal string VerifiedDigest(string id){
      lock(this)return One("SELECT token FROM photos JOIN analysis USING(token) WHERE id=? AND quality=2",id);
    }
    internal bool SuspendVerified(string id,string expected){
      if(!RestoreEntry.Valid(expected))return false;
      lock(this){
        bool changed=false;
        Transaction(()=>{
          // A reanalysis may already have replaced this record while the
          // viewer was reading it. Only suspend the exact version it opened.
          if(VerifiedDigest(id)!=expected)return;
          Suspend(expected,id);
          changed=true;
        });
        return changed;
      }
    }
    internal sealed class ShareEvidence {
      internal string generation,digest;
    }
    // RecoveryList runs asynchronously and the web album may hold a previous
    // snapshot. Reject the whole grant if any position is no longer eligible.
    internal bool CanShare(string[] ids,RestoreEntry[] restore,ISet<string> pinGrant=null,
                           IDictionary<string,ShareEvidence> evidence=null){
      var selected=restore==null?ids:restore.Where(r=>!r.backup).Select(r=>r.id).ToArray();
      var grants=restore==null?null:restore.Where(r=>!r.backup).ToDictionary(r=>r.id);
      lock(this){
        // A resumed job may commit without a new "begin". Do not grant
        // positions in a changing album, even during asynchronous pairing.
        if(selected.Length!=0&&Current()!=null)return false;
        for(int offset=0;offset<selected.Length;offset+=512){
          int n=Math.Min(512,selected.Length-offset);
          var args=new string[n];
          Array.Copy(selected,offset,args,0,n);
          var eligible=Query("SELECT id,token,quality,generation FROM photos JOIN analysis USING(token) "+
            "LEFT JOIN photoGeneration USING(id) WHERE quality"+
            (restore==null?">0":"=2")+" AND id IN ("+String.Join(",",Enumerable.Repeat("?",n))+")",args);
          if(eligible.Count!=n)return false;
          foreach(var row in eligible){
            string id=row[0];
            if(grants!=null&&(grants[id].generation!=row[3]||
                !String.Equals(row[1],grants[id].digest,StringComparison.OrdinalIgnoreCase)))return false;
            bool verified=row[2]=="2";
            if(pinGrant!=null&&verified)pinGrant.Add(id);
            if(evidence!=null)evidence[id]=new ShareEvidence{generation=row[3],digest=verified?row[1]:null};
          }
        }
        return true;
      }
    }
    static string PreviousDigest(string token){
      if(token==null||token.StartsWith("local:",StringComparison.Ordinal))return null;
      return token.StartsWith("pending:",StringComparison.Ordinal)?token.Substring(8):token;
    }
    const string SamePath="SELECT id FROM sources WHERE pathkey=(SELECT pathkey FROM sources WHERE id=?) AND id<>?";
    void Save(Record r,Job job){
      bool legacy=job==null;
      var old=Query("SELECT p.album,p.title,p.mark,coalesce(c.digest,p.token),a.quality FROM photos p "+
        "LEFT JOIN priorContent c USING(id) JOIN analysis a ON a.token=p.token WHERE p.id=?",r.id).FirstOrDefault();
      string previous=old==null?null:PreviousDigest(old[3]);
      bool replaced=previous!=null&&!String.IsNullOrEmpty(r.hash)&&!r.failed&&!r.preview&&
        !String.Equals(previous,r.hash,StringComparison.OrdinalIgnoreCase);
      bool complete=!r.failed&&!r.invalid&&!r.preview&&!r.miss&&!String.IsNullOrEmpty(r.hash);
      if(legacy && (old!=null || One("SELECT 1 FROM sources WHERE id=?",r.id)==null))return;
      if(!legacy){
        if(One("SELECT 1 FROM queue WHERE id=?",r.id)==null)throw new IOException("任务已更改");
        Exec("DELETE FROM queue WHERE id=?",r.id);
        job.done++;
        if(r.failed)job.errors++;
        if(r.miss)job.miss++;
        if(r.reuse)job.cached++;
        if(old!=null&&!r.invalid&&!replaced&&(r.failed||((r.miss||r.preview)&&old[4]=="2")))return;
        // A stale queue entry (409) refers only to the old id, never to a
        // newer file already imported at this path.
        if(r.changed&&old==null&&One("SELECT 1 FROM photos WHERE id IN ("+SamePath+")",r.id,r.id)!=null)return;
        if(!complete&&!r.changed&&(r.invalid||!r.failed)){
          foreach(var prior in Query("SELECT id,token FROM photos JOIN analysis USING(token) "+
            "WHERE id IN ("+SamePath+") AND quality=2",r.id,r.id))
            Suspend(prior[1],prior[0]);
        }
      }
      string token=complete?(legacy?"pending:"+r.hash:r.hash):"local:"+r.id;
      if(r.reuse){
        if(!Cached(token))throw new IOException("缓存已失效");
      }else{
        // Updating the old digest in place would silently approve every
        // legacy path with the same hash, including offline files.
        if(complete&&!legacy&&One("SELECT 1 FROM analysis WHERE token=? AND quality=-1",token)!=null&&
           One("SELECT 1 FROM photos WHERE token=? AND id<>? LIMIT 1",token,r.id)!=null)
          Suspend(token,null);
        int quality=r.failed?0:!complete?1:legacy?-1:2;
        Exec("INSERT OR IGNORE INTO analysis VALUES(?,?,?)",token,r.meta,quality);
        if(!legacy)Exec("UPDATE analysis SET meta=?,quality=? WHERE token=?",r.meta,quality,token);
        if(!String.IsNullOrEmpty(r.thumb))
          Exec("INSERT OR REPLACE INTO thumbs VALUES(?,?)",token,Convert.FromBase64String(r.thumb));
        else Exec("DELETE FROM thumbs WHERE token=?",token);
      }
      if(replaced){
        // A same-size edit can preserve the timestamp and even the source id.
        Exec("UPDATE photos SET mark='' WHERE id=?",r.id);
        Exec("DELETE FROM story WHERE id=?",r.id);
        Exec("DELETE FROM decisions WHERE id=?",r.id);
      }
      if(old!=null)
        Exec("UPDATE photos SET token=? WHERE id=?",token,r.id);
      else Exec("INSERT INTO photos VALUES(?,?,?,?,?)",r.id,
        legacy?r.album:job.key,legacy?r.albumTitle:job.title,legacy?r.mark:"",token);
      // Never copy the old authorization when a path changes ID. Only
      // decisions are transferable, subject to the content check below.
      if(old==null||replaced)
        Exec("INSERT OR REPLACE INTO photoGeneration VALUES(?,hex(randomblob(16)))",r.id);
      if(legacy)return;
      if(!complete){
        if(previous!=null&&!replaced)
          Exec("INSERT OR IGNORE INTO priorContent VALUES(?,?)",r.id,previous);
        if(replaced)Exec("DELETE FROM priorContent WHERE id=?",r.id);
        return;
      }
      if(old!=null)Exec("DELETE FROM priorContent WHERE id=?",r.id);
      // Recover prior decisions only if the *content* still matches. The
      // current row can already exist after a failed import or a preview.
      if(old==null||old[4]!="2"){
        var match=Query("SELECT p.id,p.album,p.title,p.mark FROM photos p LEFT JOIN priorContent c USING(id) "+
          "WHERE p.id IN ("+SamePath+") AND coalesce(c.digest,p.token) IN (?,?) LIMIT 1",
          r.id,r.id,token,"pending:"+token).FirstOrDefault();
        if(match!=null){
          Exec("UPDATE photos SET album=?,title=?,mark=CASE WHEN mark='' THEN ? ELSE mark END WHERE id=?",match[1],match[2],match[3],r.id);
          Exec("INSERT OR IGNORE INTO story SELECT ?,f,fv,p,pv FROM story WHERE id=?",r.id,match[0]);
          Exec("UPDATE decisions SET id=? WHERE id=?",r.id,match[0]);
        }
      }
      Exec("DELETE FROM photos WHERE id IN ("+SamePath+")",r.id,r.id);
    }
    internal string StoryLibrary(){lock(this)return Get("storyLibrary");}
    internal long StoryRevision(){lock(this)return long.Parse(Get("storyClock")??"0");}
    internal List<string[]> StoryChanges(long rev){
      lock(this)return Query("SELECT id,f,fv,p,pv FROM story WHERE fv>? OR pv>?",rev,rev);
    }
    internal Dictionary<string,string[]> StoryState(){
      lock(this)return Query("SELECT id,f,fv,p,pv FROM story").ToDictionary(x=>x[0]);
    }
    // Favorites and scene overrides have independent revisions. A stale client
    // can safely repeat a committed write, but never overwrite a newer choice.
    internal sealed class Change {
      public bool ok,blocked;
      public long rev;
      public string field,id,value;
      internal string selected;
      public string[] members;
      // The phone compares a whole scene's maximum revision. The desktop
      // can split that scene again, so it also needs each member's own pv.
      public long[] pinVersions;
    }
    internal Change StoryEdit(string id,string field,string value,long expected,string[] group,ISet<string> pinGrant=null){
      bool pin=field=="P";
      if((!pin&&field!="F")||(value!="0"&&value!="1")||expected<0||!group.Contains(id))throw new IOException("无效选择");
      if(!pin)group=new[]{id};
      lock(this){
        if(MarkOf(id)==null)throw new IOException("照片已移出相册");
        long version=0;string selected="";
        var oldPins=pin?new HashSet<string>():null;
        var editable=pin?new List<string>():null;
        var revisions=pin?new List<long>():null;
        bool restricted=false;
        long? releaseRevision=null;
        // Keep the scene's version across all members, but only change
        // eligible pins. Old decisions on partial analyses stay dormant.
        foreach(string member in group){
          var row=Query(pin?
            "SELECT s.p,s.pv,a.quality FROM photos t LEFT JOIN analysis a ON a.token=t.token LEFT JOIN story s ON s.id=t.id WHERE t.id=?":
            "SELECT f,fv FROM story WHERE id=?",member).FirstOrDefault();
          if(row==null){
            if(pin)throw new IOException("场景成员已变化，请重新打开相册");
            continue;
          }
          long current=long.Parse(row[1]??"0");
          version=Math.Max(version,current);
          if(pin){
            // Both the original grant and the current catalog must allow a
            // pin. Recheck here under the same lock as the eventual write.
            if(row[2]!="2"||(pinGrant!=null&&!pinGrant.Contains(member))){
              if(member==id){
                restricted=true;
                if(pinGrant==null&&value=="0"&&row[0]=="1")releaseRevision=current;
              }
              continue;
            }
            editable.Add(member);
            revisions.Add(current);
          }
          if(row[0]=="1"){
            selected=member;
            if(pin)oldPins.Add(member);
          }
        }
        if(restricted&&!releaseRevision.HasValue)return new Change{blocked=true,rev=version,selected=selected};
        if(releaseRevision.HasValue){
          // The desktop may explicitly discard this single dormant pin.
          // Preserve all other representatives even if scenes were merged.
          group=new[]{id};
          oldPins.Clear();oldPins.Add(id);selected=id;
          revisions.Clear();revisions.Add(releaseRevision.Value);
        }else if(pin)group=editable.ToArray();
        var versions=pin?revisions.ToArray():null;
        var result=new Change{ok=false,field=field,id=id,value=value,rev=version,members=group,selected=selected,pinVersions=versions};
        // A merged scene may contain several previous representatives.
        // Keeping one still changes the others and requires a fresh revision.
        string desired=value=="1"?id:"";
        if(desired==selected&&(!pin||oldPins.Count<=1)){result.ok=true;return result;}
        if(expected!=version)return result;
        Transaction(()=>{
          long rev=long.Parse(Get("storyClock")??"0")+1;
          Put("storyClock",rev.ToString());
          if(pin){
            foreach(string member in oldPins)
              if(member!=desired)Exec("UPDATE story SET p=0,pv=? WHERE id=?",rev,member);
            if(value=="1"&&!oldPins.Contains(id)){
              Exec("INSERT OR IGNORE INTO story(id) VALUES(?)",id);
              Exec("UPDATE story SET p=1,pv=? WHERE id=?",rev,id);
            }
            for(int i=0;i<group.Length;i++)
              if(oldPins.Contains(group[i])!=(group[i]==desired))versions[i]=rev;
          }else{
            Exec("INSERT OR IGNORE INTO story(id) VALUES(?)",id);
            Exec("UPDATE story SET f=?,fv=? WHERE id=?",value,rev,id);
          }
          result.ok=true;result.rev=rev;
        });
        return result;
      }
    }
    // Page-local references never outlive this SQLite result. Only the
    // analysis JSON is shared, never source, eligibility or decision fields.
    internal sealed class AlbumPage {
      public readonly List<string[]> rows;
      public readonly List<string> metadata=new List<string>();
      public AlbumPage(List<string[]> chunk){
        rows=chunk;
        var indices=new Dictionary<string,string>(StringComparer.Ordinal);
        foreach(var row in rows){
          string value=row[1],index;
          if(!indices.TryGetValue(value,out index)){
            index=metadata.Count.ToString(System.Globalization.CultureInfo.InvariantCulture);
            indices.Add(value,index);
            metadata.Add(value);
          }
          row[1]=index;
        }
      }
    }
    public object Request(Dictionary<string,string> m){
      lock(this){
        var js=Json();var job=Current();
        switch(m["op"]){
          case "info":
            return new{legacy=Get("legacy")!=null,job=job,albums=Query("SELECT album,title,count(*) FROM photos GROUP BY album ORDER BY album DESC"),
              stats=Query("SELECT count(*),coalesce(sum(length(image)),0) FROM thumbs").First()};
          case "legacy":
            if(Get("legacy")==null)Transaction(()=>{foreach(var r in js.Deserialize<Record[]>(m["batch"]))Save(r,null);});
            break;
          case "migrated":
            Transaction(()=>{Put("legacy","done");Sweep();});break;
          case "list":
            const string select="SELECT s.data,a.meta,p.album,p.title,p.mark,coalesce(t.f,0),coalesce(t.fv,0),coalesce(t.p,0),coalesce(t.pv,0),a.quality FROM photos p JOIN sources s ON s.id=p.id JOIN analysis a ON a.token=p.token LEFT JOIN story t ON t.id=p.id WHERE p.id>? ";
            var chunk=m["key"]=="*"?Query(select+"ORDER BY p.id LIMIT 384",m["after"]):Query(select+"AND p.album=? ORDER BY p.id LIMIT 384",m["after"],m["key"]);
            if(m.ContainsKey("compact")&&m["compact"]=="1")return new AlbumPage(chunk);
            return chunk;
          case "assessments":
            const string labels="SELECT x.token,x.blink,x.blur FROM assessments x JOIN analysis a USING(token) WHERE a.quality=2 "+
              "AND EXISTS(SELECT 1 FROM photos p WHERE p.token=x.token";
            return m["key"]=="*"?Query(labels+")"):Query(labels+" AND p.album=?)",m["key"]);
          case "assess":
          case "unassess":{
            var digest=m["hash"];
            if(digest.Length!=64||digest.Any(c=>!(c>='0'&&c<='9'||c>='a'&&c<='f'))||
              One("SELECT 1 FROM photos JOIN analysis USING(token) WHERE id=? AND token=? AND quality=2",m["id"],digest)==null)
              throw new IOException("原片记录已变化，请重新打开相册");
            if(m["op"]=="unassess")Exec("DELETE FROM assessments WHERE token=?",digest);
            else Exec("INSERT OR REPLACE INTO assessments(token,blink,blur) VALUES(?,?,?)",digest,m["blink"],m["blur"]);
            break;
          }
          case "storyEdit":
            return StoryEdit(m["id"],m["field"],m["value"],long.Parse(m["rev"]),m["members"].Split(','));
          case "markOf":return MarkOf(m["id"]);
          case "mark":
            if(!MarkIf(m["id"],m.ContainsKey("before")?m["before"]:MarkOf(m["id"]),m["value"]))throw new IOException("标记已在另一端更新");
            break;
          case "undoMark":
            var edit=Query("SELECT seq,id,beforeMark,afterMark FROM decisions ORDER BY seq DESC LIMIT 1").FirstOrDefault();
            if(edit==null)throw new IOException("暂无可恢复的标记");
            if(m.ContainsKey("editSeq")&&m["editSeq"]!=edit[0])throw new IOException("已有新标记，请重新查看后确认");
            if(MarkOf(edit[1])!=edit[3])throw new IOException("该照片已更改，未覆盖新标记");
            Transaction(()=>{Exec("UPDATE photos SET mark=? WHERE id=?",edit[2],edit[1]);Exec("DELETE FROM decisions WHERE seq=?",edit[0]);});
            return new{id=edit[1],mark=edit[2]};
          case "lastMark":
            return Query("SELECT data,beforeMark,afterMark,seq FROM decisions JOIN sources USING(id) ORDER BY seq DESC LIMIT 1").FirstOrDefault();
          case "discard":
            Transaction(()=>{Exec("DELETE FROM queue");Put("job","");Sweep();});break;
          case "forget":
            if(job!=null)throw new IOException("请先完成或放弃上次扫描");
            Transaction(()=>{
              if(m["key"]=="*")Exec("DELETE FROM photos");else Exec("DELETE FROM photos WHERE album=?",m["key"]);
              Sweep();
            });break;
          case "clean":
            if(Get("legacy")!=null)Transaction(Sweep);
            break;
          case "compact":
            if(job!=null)throw new IOException("完成扫描后再整理缓存");
            Originals.Release();
            Transaction(Sweep);
            Exec("VACUUM");Exec("PRAGMA wal_checkpoint(TRUNCATE)");
            break;
          case "begin":
            if(job!=null)throw new IOException("已有待续扫任务");
            job=js.Deserialize<Job>(m["job"]);
            Transaction(()=>{
              Exec("DELETE FROM queue");
              foreach(string id in m["ids"].Split(','))Exec("INSERT INTO queue(id) VALUES(?)",id);
              job.total=int.Parse(One("SELECT count(*) FROM queue"));
              if(!job.recheck){
                var matched=Query("SELECT DISTINCT p.album,p.title FROM queue q JOIN photos p ON p.id=q.id LIMIT 2");
                if(matched.Count==1 && matched[0][1]==job.title)job.key=matched[0][0];
                Exec("DELETE FROM queue WHERE id IN (SELECT p.id FROM photos p JOIN analysis a USING(token) JOIN queue q ON p.id=q.id WHERE a.quality>=?"+(job.peek?"":" AND "+CurrentPortrait)+")",job.peek?1:2);
              }
              job.done=job.cached=job.unchanged=job.total-int.Parse(One("SELECT count(*) FROM queue"));
              Put("job",js.Serialize(job));
            });
            return job;
          case "next":
            return Query("SELECT s.data FROM queue q JOIN sources s USING(id) ORDER BY pos LIMIT 32").Select(r=>r[0]).ToArray();
          case "commit":
            if(job==null||m["key"]!=job.key)throw new IOException("任务已变更");
            Transaction(()=>{
              foreach(var r in js.Deserialize<Record[]>(m["batch"]))Save(r,job);
              job.elapsed=long.Parse(m["elapsed"]);
              Put("job",js.Serialize(job));
            });
            return job;
          case "finish":
            if(job==null||job.done!=job.total)throw new IOException("任务未完成");
            Transaction(()=>{Put("job","");Sweep();});break;
          default:throw new IOException("不支持的操作");
        }
        return true;
      }
    }
  }
}
