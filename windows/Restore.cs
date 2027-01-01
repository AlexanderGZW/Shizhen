using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Net.Security;
using System.Security.Cryptography;
using System.Text.RegularExpressions;

namespace Shizhen {
  // Only the local operator builds the grant. Paths and internal catalog keys
  // never cross the wire. A receipt is usable even before gallery analysis.
  sealed class RestoreEntry {
    internal string path,id,digest,album,generation;
    internal long size,version;
    internal int day;
    internal bool backup;
    internal static bool Valid(string hash){
      return hash!=null&&Regex.IsMatch(hash,@"\A[0-9a-fA-F]{64}\z");
    }
    internal object Describe(string reference){
      return new{name=Path.GetFileName(path),size=size,hash=digest,reference=reference,day=day};
    }
    internal FileStream Open(long offset,Func<bool> cancelled,out string prefix){
      prefix="";
      var f=new FileInfo(path);
      if(size<16||size>Inbox.MaxSize||!Valid(digest)||!f.Exists||f.Length!=size||
        (f.Attributes&FileAttributes.ReparsePoint)!=0||f.LastWriteTimeUtc.Ticks!=version||
        (backup&&(f.Directory.Attributes&FileAttributes.ReparsePoint)!=0))throw new IOException();
      var file=f.Open(FileMode.Open,FileAccess.Read,FileShare.Read);
      try{
        // Check before disclosure, even for same-size edits with a preserved timestamp.
        // Read the source once for both digests, including on a slow mounted share.
        if(file.Length!=size||offset<0||offset>size)throw new IOException();
        using(var sha=SHA256.Create())
        using(var head=offset>0&&offset<size?SHA256.Create():null){
          var buf=new byte[65536];
          long read=0;
          while(read<size){
            if(cancelled())throw new OperationCanceledException();
            int n=file.Read(buf,0,(int)Math.Min(size-read,buf.Length));
            if(n==0)throw new IOException();
            sha.TransformBlock(buf,0,n,buf,0);
            if(head!=null&&read<offset)head.TransformBlock(buf,0,(int)Math.Min(offset-read,n),buf,0);
            read+=n;
          }
          sha.TransformFinalBlock(buf,0,0);
          if(file.Length!=size||!String.Equals(BitConverter.ToString(sha.Hash).Replace("-",""),digest,StringComparison.OrdinalIgnoreCase))
            throw new IOException();
          if(head!=null){
            head.TransformFinalBlock(buf,0,0);
            prefix=Convert.ToBase64String(head.Hash);
          }else if(offset==size)prefix=Convert.ToBase64String(sha.Hash);
        }
        file.Position=offset;return file;
      }catch{file.Dispose();throw;}
    }
  }

  sealed partial class Catalog {
    internal RestoreEntry[] RecoveryList(string[] selected,string backupRoot,string[] days=null){
      var list=new List<RestoreEntry>();
      if(backupRoot!=null){
        if(!Directory.Exists(backupRoot)||(File.GetAttributes(backupRoot)&FileAttributes.ReparsePoint)!=0)
          throw new IOException("家庭备份目录不可用");
        List<string[]> records;
        lock(this)records=Query("SELECT name,digest FROM receipts WHERE root=? AND phase<>'writing' AND length(digest)=64 ORDER BY seq DESC LIMIT 50001",backupRoot);
        if(records.Count>50000)throw new IOException("请从相册中选择较小的恢复范围");
        foreach(var r in records){
          if(Path.GetFileName(r[0])!=r[0]||r[0].Contains(":")||!RestoreEntry.Valid(r[1]))continue;
          var file=new FileInfo(Path.Combine(backupRoot,r[0]));
          long size=0,version=0;
          try{
            if(file.Exists&&(file.Attributes&FileAttributes.ReparsePoint)==0){
              size=file.Length;version=file.LastWriteTimeUtc.Ticks;
            }
          }catch(IOException){}catch(UnauthorizedAccessException){}
          list.Add(new RestoreEntry{path=file.FullName,digest=r[1].ToLowerInvariant(),size=size,version=version,backup=true});
        }
      }else{
        if(selected==null||selected.Length>50000)throw new IOException("请选择不超过 5 万张照片");
        if(days!=null&&days.Length!=selected.Length)throw new IOException("日期与照片数量不符");
        var dates=new Dictionary<string,int>(StringComparer.Ordinal);
        var ids=new List<string>();
        for(int i=0;i<selected.Length;i++){
          if(dates.ContainsKey(selected[i]))continue;
          int day=0;
          if(days!=null)Int32.TryParse(days[i],out day);
          dates.Add(selected[i],day);ids.Add(selected[i]);
        }
        // Preserve the operator's order, independent of the SQLite query plan.
        var js=Json();
        const int batch=512;
        for(int i=0;i<ids.Count;i+=batch){
          var chunk=ids.GetRange(i,Math.Min(batch,ids.Count-i)).ToArray();
          List<string[]> rows;
          lock(this)rows=Query("SELECT p.id,p.token,p.album,s.data,g.generation FROM photos p JOIN analysis a USING(token) "+
            "LEFT JOIN photoGeneration g USING(id) "+
            "JOIN sources s ON s.id=p.id WHERE a.quality=2 AND p.id IN ("+String.Join(",",Enumerable.Repeat("?",chunk.Length))+")",chunk);
          var byId=rows.ToDictionary(r=>r[0],StringComparer.Ordinal);
          foreach(string id in chunk){
            string[] r;
            if(!byId.TryGetValue(id,out r)||!RestoreEntry.Valid(r[1]))continue;
            var file=js.Deserialize<Entry>(r[3]);
            if(file!=null)list.Add(new RestoreEntry{path=file.path,id=id,album=r[2],generation=r[4],
              digest=r[1].ToLowerInvariant(),size=file.size,version=file.version,day=dates[id]});
          }
        }
      }
      if(list.Count==0)throw new IOException("没有带完整摘要的原片，请先完整分析照片或核对家庭备份。");
      return list.ToArray();
    }
  }

  sealed partial class SyncSession {
    readonly RestoreEntry[] grant;
    void Restore(SslStream tls){
      FileStream current=null;
      var library=catalog.StoryLibrary();
      try{
        while(!disposed){
          var a=Receive(tls).Split(' ');
          if(a.Length==1&&a[0]=="CLOSE"){
            Reply(tls,new{status="closed"});Dispose();signal("ended","","");return;
          }
          long offset;
          if(a.Length==2&&a[0]=="READ"){
            if(current==null||!long.TryParse(a[1],out offset)||offset!=current.Position||offset>=current.Length)return;
            var bytes=new byte[(int)Math.Min(Inbox.Chunk,current.Length-offset)];
            ReadAll(current,bytes);
            if(disposed||Expired())return;
            using(var sha=SHA256.Create())Reply(tls,new{offset=offset,block=Convert.ToBase64String(bytes),check=Convert.ToBase64String(sha.ComputeHash(bytes))});
            if(current.Position==current.Length){current.Dispose();current=null;}
            continue;
          }
          int n;
          if(a.Length<2||!int.TryParse(a[1],out n)||n<0||n>=grant.Length)return;
          var entry=grant[n];
          if(a.Length==2&&a[0]=="LIST"){
            var items=grant.Skip(n).Take(128).Select(f=>f.Describe(f.album==null?"":
              PhotoReference(TripSnapshot(library,f.album),f.id,f.generation))).ToArray();
            Reply(tls,new{offset=n,items=items});
          }else if(a.Length==2&&a[0]=="TILE"){
            var tile=entry.id==null?null:catalog.Thumb(entry.id);
            Reply(tls,new{tile=tile==null||tile.Length>524288?"":Convert.ToBase64String(tile)});
          }else if(a.Length==4&&a[0]=="FETCH"){
            if(!long.TryParse(a[2],out offset)||offset<0||offset>entry.size||a[3]!=entry.digest)return;
            if(current!=null){current.Dispose();current=null;}
            string prefix;
            try{current=entry.Open(offset,()=>disposed||Expired(),out prefix);}
            catch(OperationCanceledException){return;}
            catch(IOException){Reply(tls,new{status="changed"});continue;}
            catch(UnauthorizedAccessException){Reply(tls,new{status="denied"});continue;}
            if(disposed||Expired())return;
            Reply(tls,new{status="ready",offset=offset,hash=entry.digest,prefix=prefix});
            if(offset==entry.size){current.Dispose();current=null;}
          }else return;
        }
      }finally{if(current!=null)current.Dispose();}
    }
  }
}
