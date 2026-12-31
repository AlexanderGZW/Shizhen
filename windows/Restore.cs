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
    internal string path,id,digest,album;
    internal long size,version;
    internal bool backup;
    internal static bool Valid(string hash){
      return hash!=null&&Regex.IsMatch(hash,@"\A[0-9a-fA-F]{64}\z");
    }
    internal object Describe(string reference){
      return new{name=Path.GetFileName(path),size=size,hash=digest,reference=reference};
    }
    internal FileStream Open(){
      var f=new FileInfo(path);
      if(size<16||size>Inbox.MaxSize||!Valid(digest)||!f.Exists||f.Length!=size||
        (f.Attributes&FileAttributes.ReparsePoint)!=0||f.LastWriteTimeUtc.Ticks!=version||
        (backup&&(f.Directory.Attributes&FileAttributes.ReparsePoint)!=0))throw new IOException();
      var file=f.Open(FileMode.Open,FileAccess.Read,FileShare.Read);
      try{
        // Check before disclosure, even for same-size edits with a preserved timestamp.
        using(var sha=SHA256.Create()){
          if(file.Length!=size||!String.Equals(BitConverter.ToString(sha.ComputeHash(file)).Replace("-",""),digest,StringComparison.OrdinalIgnoreCase))
            throw new IOException();
        }
        file.Position=0;return file;
      }catch{file.Dispose();throw;}
    }
  }

  sealed partial class Catalog {
    internal RestoreEntry[] RecoveryList(string[] selected,string backupRoot){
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
        foreach(string id in selected.Distinct()){
          string[] r;
          lock(this)r=Query("SELECT p.token,p.album FROM photos p JOIN analysis a USING(token) WHERE p.id=? AND a.quality=2",id).FirstOrDefault();
          if(r==null||!RestoreEntry.Valid(r[0]))continue;
          var file=Source(id);
          if(file!=null)list.Add(new RestoreEntry{path=file.path,id=id,album=r[1],digest=r[0].ToLowerInvariant(),size=file.size,version=file.version});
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
            var items=grant.Skip(n).Take(128).Select(f=>f.Describe(f.album==null?"":Opaque(Opaque(library+"|trip|"+f.album)+"|"+f.id))).ToArray();
            Reply(tls,new{offset=n,items=items});
          }else if(a.Length==2&&a[0]=="TILE"){
            var tile=entry.id==null?null:catalog.Thumb(entry.id);
            Reply(tls,new{tile=tile==null||tile.Length>524288?"":Convert.ToBase64String(tile)});
          }else if(a.Length==4&&a[0]=="FETCH"){
            if(!long.TryParse(a[2],out offset)||offset<0||offset>entry.size||a[3]!=entry.digest)return;
            if(current!=null){current.Dispose();current=null;}
            try{current=entry.Open();}
            catch(IOException){Reply(tls,new{status="changed"});continue;}
            catch(UnauthorizedAccessException){Reply(tls,new{status="denied"});continue;}
            string prefix="";
            if(offset>0){
              using(var sha=SHA256.Create()){
                byte[] buf=new byte[65536];
                while(current.Position<offset){
                  int count=current.Read(buf,0,(int)Math.Min(buf.Length,offset-current.Position));
                  if(count<1||disposed)return;
                  sha.TransformBlock(buf,0,count,buf,0);
                }
                sha.TransformFinalBlock(buf,0,0);
                prefix=Convert.ToBase64String(sha.Hash);
              }
            }
            Reply(tls,new{status="ready",offset=offset,hash=entry.digest,prefix=prefix});
            if(offset==entry.size){current.Dispose();current=null;}
          }else return;
        }
      }finally{if(current!=null)current.Dispose();}
    }
  }
}
