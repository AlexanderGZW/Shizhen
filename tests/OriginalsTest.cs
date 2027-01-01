using System;
using System.IO;
using System.Reflection;
using System.Security.Cryptography;
using System.Threading;
using System.Threading.Tasks;

namespace Shizhen {
  // Only these fields are used by Originals.Read. The files under test are
  // temporary copies in the test executable's private directory.
  sealed class Entry {
    internal string id,path;
    internal long size,version;
  }
  static class OriginalsTest {
    static void Require(bool ok,string message){
      if(!ok)throw new Exception(message);
    }
    static string Digest(byte[] bytes){
      using(var sha=SHA256.Create())
        return BitConverter.ToString(sha.ComputeHash(bytes)).Replace("-","").ToLowerInvariant();
    }
    static Entry Copy(string name,byte[] bytes){
      string path=Path.Combine(AppDomain.CurrentDomain.BaseDirectory,name);
      File.WriteAllBytes(path,bytes);
      return new Entry{id=name,path=path,size=bytes.Length,version=File.GetLastWriteTimeUtc(path).Ticks};
    }
    static void Replace(Entry file,byte[] bytes){
      File.WriteAllBytes(file.path,bytes);
      File.SetLastWriteTimeUtc(file.path,new DateTime(file.version,DateTimeKind.Utc));
      var info=new FileInfo(file.path);
      Require(info.Length==file.size&&info.LastWriteTimeUtc.Ticks==file.version,"replacement changed metadata");
    }
    static Frame Full(Entry file){
      return Originals.Read(file,false,"application/octet-stream",false,null);
    }
    static void CachedOriginal(string fixture){
      var bytes=File.ReadAllBytes(fixture);
      var file=Copy("photo.heic",bytes);
      var first=Full(file);
      Require(first.hash==Digest(bytes)&&Object.ReferenceEquals(first,Full(file)),"unchanged cache miss");
      var broken=(byte[])bytes.Clone();
      Array.Clear(broken,0x1f6a,4);
      Replace(file,broken);
      Frame changed=Originals.Read(file,false,"",false,null,expected:first.hash);
      Require(changed.mismatch&&changed.bytes==null,"damaged replacement escaped digest check");
      bool rejected=false;
      try{Full(file);}catch(InvalidDataException){rejected=true;}
      Require(rejected,"stale full frame after same-size same-timestamp HEIC damage");
      Replace(file,bytes);
      Require(Originals.Read(file,false,"",false,null,expected:first.hash.ToUpperInvariant()).hash==first.hash,
              "digest comparison is case sensitive");
      Require(Full(file).hash==first.hash,"restored content");
      var alias=Copy("other.heic",bytes);
      Require(Object.ReferenceEquals(first,Full(alias)),"identical HEIC cache miss");
      using(File.Open(alias.path,FileMode.Open,FileAccess.Write,FileShare.None)){
        bool unavailable=false;
        try{Full(alias);}catch(IOException){unavailable=true;}
        Require(unavailable,"served cached image without source access");
      }
      Require(!Object.ReferenceEquals(first,Originals.Read(file,false,"",false,null,true)),"inspection reused viewer");
      var small=Originals.Read(file,false,"",true,null);
      Require(small.hash==first.hash&&!Object.ReferenceEquals(first,small)&&small.bytes.Length<first.bytes.Length,
              "analysis received viewer frame");
      var raw=Copy("other.dng",bytes);
      try{Require(!Object.ReferenceEquals(first,Full(raw)),"RAW and HEIC cache collision");}
      catch(InvalidDataException){/* expected for a forced RAW decoder */}
      Originals.Release();
      Require(!Object.ReferenceEquals(first,Full(file)),"release retained viewer cache");
      Console.WriteLine("PASS | same-size, same-timestamp HEIC replacement and repair");
    }
    static void RawFallback(string fixture){
      var bytes=File.ReadAllBytes(fixture);
      var file=Copy("photo.dng",bytes);
      var first=Full(file);
      Require(first.complete,"DNG original");
      Array.Clear(bytes,189278,31692);
      Replace(file,bytes);
      var preview=Full(file);
      Require(!preview.complete&&preview.hash==Digest(bytes)&&preview.hash!=first.hash,"DNG served stale full image");
      Require(!Object.ReferenceEquals(preview,Full(file)),"preview entered full cache");
      Console.WriteLine("PASS | same-metadata DNG missing tile demoted to uncached preview");
    }
    static void QueuedReads(string fixture){
      var bytes=File.ReadAllBytes(fixture);
      var file=Copy("photo.jpg",bytes);
      var left=new ViewLane();
      var right=new ViewLane();
      var first=left.Begin(1);
      var neighbor=right.Begin(2);
      var slots=(SemaphoreSlim)typeof(Originals).GetField("slots",BindingFlags.NonPublic|BindingFlags.Static).GetValue(null);
      // Hold both permits until the superseded request has actually exited.
      slots.Wait();slots.Wait();
      try{
        using(var ready=new ManualResetEventSlim()){
          var queued=Task.Run(()=>{
            ready.Set();
            try{Originals.Read(file,false,"image/jpeg",false,null,false,first.Token);return false;}
            catch(OperationCanceledException){return true;}
          });
          Require(ready.Wait(5000)&&!queued.Wait(100),"read did not queue");
          var next=left.Begin(3);
          Require(queued.Wait(5000)&&queued.Result,"cancel did not unblock queued viewer");
          left.Finish(first);
          left.CancelThrough(1);
          Require(left.Begin(1)==null&&!next.IsCancellationRequested,"late event cancelled current read");
          left.CancelThrough(4);
          Require(next.IsCancellationRequested&&left.Begin(4)==null,"close before request delivery");
          left.Finish(next);
        }
      }finally{slots.Release(2);}
      var frame=Originals.Read(file,false,"image/jpeg",false,null,false,neighbor.Token);
      Require(frame.hash==Digest(bytes),"sibling lost or JPEG not hashed");
      var inspected=Originals.Read(file,false,"image/jpeg",false,null,true,expected:new string('a',64));
      Require(inspected.mismatch&&inspected.bytes==null,"mismatched inspection returned pixels");
      right.Finish(neighbor);
      Require(Originals.Read(file,false,"image/jpeg",true,h=>h==frame.hash).reuse,"scan interrupted");
      Require(slots.CurrentCount==2,"lost semaphore permit");
      Console.WriteLine("PASS | queued viewer cancellation, late events, independent comparison pane and scan");
    }
    static int Main(string[] args){
      try{
        CachedOriginal(args[0]);
        RawFallback(args[1]);
        QueuedReads(args[2]);
        return 0;
      }catch(Exception e){
        Console.Error.WriteLine("FAIL | "+e.Message);
        return 1;
      }finally{Originals.Release();}
    }
  }
}
