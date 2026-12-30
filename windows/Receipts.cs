using System;
using System.IO;
using System.Linq;
using System.Collections.Generic;
using System.Security.Cryptography;

namespace Shizhen {
  sealed partial class Catalog {
    internal sealed class Ticket {
      internal string id,file,digest;
    }
    void InitReceipts(){
      Exec("CREATE TABLE IF NOT EXISTS receipts(seq INTEGER PRIMARY KEY AUTOINCREMENT,root TEXT NOT NULL,name TEXT NOT NULL,digest TEXT NOT NULL,phase TEXT NOT NULL,UNIQUE(root,name,digest))");
      Exec("CREATE INDEX IF NOT EXISTS receipts_pending ON receipts(root,phase,seq)");
      Exec("CREATE INDEX IF NOT EXISTS receipts_content ON receipts(root,digest)");
    }
    internal void Receipt(string root,string name,string hash,bool staging){
      if(string.IsNullOrEmpty(name)||name!=Path.GetFileName(name)||name.Contains(":"))throw new IOException("无效文件名");
      lock(this){
        Exec("INSERT OR IGNORE INTO receipts(root,name,digest,phase) VALUES(?,?,?,?)",root,name,hash,staging?"writing":"ready");
        if(!staging)Exec("UPDATE receipts SET phase='ready' WHERE root=? AND name=? AND digest=? AND phase='writing'",root,name,hash);
      }
    }
    internal void MigrateInbox(string profile,string root){
      string old=Path.Combine(profile,"home07.bin.queue");
      if(!File.Exists(old))return;
      lock(this){
        var names=File.ReadAllLines(old);
        Transaction(()=>{foreach(var n in names)if(n.Length!=0)Receipt(root,n,"",false);});
        File.Move(old,old+"."+Guid.NewGuid().ToString("N")+".migrated");
      }
    }
    internal int Waiting(string root){
      lock(this)return int.Parse(One("SELECT COUNT(*) FROM receipts WHERE root=? AND phase<>'done'",root));
    }
    internal string CachedPath(string root,string hash){
      lock(this)return One("SELECT name FROM receipts WHERE root=? AND digest=? AND phase<>'writing' ORDER BY seq DESC LIMIT 1",root,hash);
    }
    internal static bool Healthy(string file,string hash){
      try{
        if(!File.Exists(file)||(File.GetAttributes(file)&FileAttributes.ReparsePoint)!=0)return false;
        if(hash.Length==0)return true;
        using(var sha=SHA256.Create())using(var s=File.OpenRead(file))
          return BitConverter.ToString(sha.ComputeHash(s)).Replace("-","").Equals(hash,StringComparison.OrdinalIgnoreCase);
      }catch(IOException){return false;}catch(UnauthorizedAccessException){return false;}
    }
    internal Ticket[] Tickets(string root,bool all){
      lock(this)return Query("SELECT seq,name,digest FROM receipts WHERE root=?"+(all?"":" AND phase<>'done'")+" ORDER BY seq",root)
        .Select(r=>new Ticket{id=r[0],file=Path.Combine(root,r[1]),digest=r[2]}).ToArray();
    }
    internal Ticket[] SelectInbox(string root){
      var selected=new List<Ticket>();
      foreach(var t in Tickets(root,false)){
        if(Healthy(t.file,t.digest))selected.Add(t);
        if(selected.Count==128)break;
      }
      return selected.ToArray();
    }
    internal void AckInbox(IEnumerable<Ticket> items){
      lock(this)Transaction(()=>{
        foreach(var t in items)Exec("UPDATE receipts SET phase='done' WHERE seq=?",t.id);
      });
    }
    internal object Inspect(string root,string destination,Func<bool> stop){
      if(!Directory.Exists(root)||(File.GetAttributes(root)&FileAttributes.ReparsePoint)!=0)throw new IOException("接收磁盘不可用");
      var list=Tickets(root,true);
      int ok=0,missing=0,unknown=0,copied=0,failed=0;
      var names=new List<string>();
      if(destination!=null){
        destination=Path.Combine(destination,"拾帧恢复-"+DateTime.Now.ToString("yyyyMMdd-HHmmss")+"-"+Guid.NewGuid().ToString("N").Substring(0,6));
        Directory.CreateDirectory(destination);
      }
      foreach(var t in list){
        if(stop())break;
        if(!Healthy(t.file,t.digest)){
          missing++;if(names.Count<12)names.Add(Path.GetFileName(t.file));continue;
        }
        if(t.digest.Length==0)unknown++;else ok++;
        if(destination==null)continue;
        string temp=Path.Combine(destination,Guid.NewGuid().ToString("N")+".part");
        try{
          File.Copy(t.file,temp,false);
          if(!Healthy(temp,t.digest))throw new IOException();
          File.Move(temp,Path.Combine(destination,t.id+"-"+Path.GetFileName(t.file)));copied++;
        }catch(IOException){failed++;}catch(UnauthorizedAccessException){failed++;}
        finally{try{File.Delete(temp);}catch(IOException){}catch(UnauthorizedAccessException){}}
      }
      return new{ok=ok,missing=missing,unknown=unknown,copied=copied,failed=failed,names=names,path=destination,total=list.Length,stopped=stop()};
    }
  }
}
