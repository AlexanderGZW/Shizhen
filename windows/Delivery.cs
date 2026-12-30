using System;
using System.IO;
using System.Linq;
using System.Security.Cryptography;
namespace Shizhen {
  sealed partial class Catalog {
    internal sealed class DeliveryResult {
      public int copied,failed,skipped;
      public bool stopped;
      public string destination;
    }
    internal DeliveryResult CopySelected(string folder,string[] ids,Func<bool> stop,Action<int,int> progress) {
      if(ids.Length==0||ids.Any(String.IsNullOrEmpty))throw new IOException("尚未选择原片");
      string dir=Path.Combine(folder,"拾帧导出-"+DateTime.Now.ToString("yyyyMMdd-HHmmss")+"-"+Guid.NewGuid().ToString("N").Substring(0,6));
      if(Directory.Exists(dir))throw new IOException("目标目录重名，请重试");
      Directory.CreateDirectory(dir);
      var report=new DeliveryResult{destination=dir};
      byte[] buffer=new byte[131072];
      for(int i=0;i<ids.Length;i++){
        if(stop()){report.stopped=true;break;}
        string id=ids[i],hash;
        lock(this)hash=One("SELECT token FROM photos JOIN analysis USING(token) WHERE id=? AND quality=2",id);
        var item=Source(id);
        if(item==null||hash==null||hash.Length!=64){report.skipped++;continue;}
        string temp=Path.Combine(dir,Guid.NewGuid().ToString("N")+".part");
        bool own=false;
        try{
          var f=new FileInfo(item.path);
          if(!f.Exists||f.Length!=item.size||f.LastWriteTimeUtc.Ticks!=item.version)throw new IOException();
          string name=f.Name.Length>120?f.Name.Substring(0,104)+f.Extension:f.Name;
          var dest=Path.Combine(dir,(i+1).ToString("D5")+"-"+name);
          using(var s=f.Open(FileMode.Open,FileAccess.Read,FileShare.Read))
          using(var d=new FileStream(temp,FileMode.CreateNew,FileAccess.Write,FileShare.None))
          using(var sha=SHA256.Create()){
            own=true;int n;
            while((n=s.Read(buffer,0,buffer.Length))>0){
              if(stop())throw new OperationCanceledException();
              sha.TransformBlock(buffer,0,n,buffer,0);d.Write(buffer,0,n);
            }
            sha.TransformFinalBlock(buffer,0,0);
            if(!String.Equals(hash,BitConverter.ToString(sha.Hash).Replace("-",""),StringComparison.OrdinalIgnoreCase))throw new IOException();
            d.Flush(true);
          }
          File.SetLastWriteTimeUtc(temp,f.LastWriteTimeUtc);
          File.Move(temp,dest);own=false;report.copied++;
        }catch(OperationCanceledException){report.stopped=true;break;}
        catch(IOException){report.failed++;}
        catch(UnauthorizedAccessException){report.failed++;}
        finally{if(own)try{File.Delete(temp);}catch(IOException){}catch(UnauthorizedAccessException){}}
        progress(i+1,ids.Length);
      }
      return report;
    }
  }
}
