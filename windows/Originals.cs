using System;
using System.IO;
using System.Diagnostics;
using System.Security.Cryptography;
using System.Linq;
using System.Threading;
using System.Collections.Generic;
using System.Web.Script.Serialization;

namespace Shizhen {
  sealed class Frame {
    internal byte[] bytes;
    internal bool reuse,complete,mismatch;
    internal string meta,hash,type;
  }
  // All requests for a pane start and finish on the WebView UI thread.
  // A late request must not displace a newer one, even after closing the viewer.
  sealed class ViewLane {
    long latest;
    CancellationTokenSource pending;
    internal CancellationTokenSource Begin(long sequence){
      if(sequence<=latest)return null;
      CancelThrough(sequence);
      return pending=new CancellationTokenSource();
    }
    internal void CancelThrough(long sequence){
      if(sequence<latest)return;
      latest=sequence;
      if(pending!=null)pending.Cancel();
      pending=null;
    }
    internal void Finish(CancellationTokenSource request){
      if(pending==request)pending=null;
      request.Dispose();
    }
  }
  static class Originals {
    static readonly string[] heif={".heic",".heif",".hif"};
    static readonly string[] raw={
      ".dng",".cr2",".cr3",".crw",".nef",".nrw",".arw",".sr2",".srf",".raf",".rw2",
      ".orf",".pef",".srw",".3fr",".fff",".iiq",".rwl",".mrw",".erf",".kdc",".dcr",".raw"
    };
    internal static readonly string[] Extensions=heif.Concat(raw).ToArray();
    internal static string Filter(string[] all) {
      return "所有支持的照片|*"+String.Join(";*",all)+"|手机 HEIC / HEIF|*"+String.Join(";*",heif)
        +"|相机 RAW / DNG|*"+String.Join(";*",raw);
    }
    // Keep the last two rendered images for immediate side-by-side review. RAM only.
    static readonly object gate=new object();
    static readonly Dictionary<string,Frame> cache=new Dictionary<string,Frame>();
    static readonly Queue<string> order=new Queue<string>();
    // A failed or timed-out decoder only affects one item. Recycle after 48
    // frames to cap native heap growth. Idle workers exit after 30 seconds.
    static readonly Stack<Worker> pool=new Stack<Worker>();
    static readonly SemaphoreSlim slots=new SemaphoreSlim(2);
    static readonly Timer cleanup=new Timer(delegate{
      lock(gate){
        if((DateTime.UtcNow-last).TotalSeconds>30)Release();
      }
    },null,15000,15000);
    static DateTime last=DateTime.UtcNow;
    static int generation;
    internal static void Release(){
      lock(gate){
        generation++;
        while(pool.Count>0)pool.Pop().Close();
        cache.Clear();order.Clear();
      }
    }
    sealed class Worker {
      Process proc;
      BinaryReader reader;
      BinaryWriter writer;
      internal int count;
      internal Worker(){
        var dir=AppDomain.CurrentDomain.BaseDirectory;
        var info=new ProcessStartInfo(Path.Combine(dir,"Decoder.exe")){
          CreateNoWindow=true,UseShellExecute=false,RedirectStandardInput=true,
          RedirectStandardOutput=true,RedirectStandardError=true,WorkingDirectory=dir
        };
        proc=Process.Start(info);proc.BeginErrorReadLine();
        reader=new BinaryReader(proc.StandardOutput.BaseStream);
        writer=new BinaryWriter(proc.StandardInput.BaseStream);
      }
      internal void Close(){
        try{writer.Close();}catch{}
        try{if(!proc.WaitForExit(250))proc.Kill();}catch{}
        proc.Dispose();
      }
      internal Frame Decode(byte[] bytes,bool isRaw,bool small){
        using(var timer=new Timer(_=>{try{if(!proc.HasExited)proc.Kill();}catch{}},null,90000,Timeout.Infinite)){
          writer.Write(bytes.Length);writer.Write(isRaw);writer.Write(small);writer.Write(bytes);writer.Flush();
          int n=reader.ReadInt32();
          if(n<1||n>4096)throw new InvalidDataException();
          byte[] header=reader.ReadBytes(n);
          if(header.Length!=n)throw new InvalidDataException();
          var info=new JavaScriptSerializer().Deserialize<Dictionary<string,object>>(System.Text.Encoding.UTF8.GetString(header));
          bool complete=Object.Equals(info["preview"],false)&&Object.Equals(info["integrity"],"checked");
          int length=reader.ReadInt32();
          if(length<2||length>200*1024*1024)throw new InvalidDataException();
          byte[] jpg=reader.ReadBytes(length);
          if(jpg.Length!=length||jpg[0]!=255||jpg[1]!=216)throw new InvalidDataException();
          count++;
          return new Frame{bytes=jpg,type="image/jpeg",meta=Convert.ToBase64String(header),complete=complete};
        }
      }
    }
    static Frame Decode(byte[] b,bool isRaw,bool small,int epoch){
      Worker worker=null;
      try{
        lock(gate){if(epoch==generation&&pool.Count>0)worker=pool.Pop();}
        if(worker==null)worker=new Worker();
        var frame=worker.Decode(b,isRaw,small);
        if(worker.count<48)lock(gate){
          if(epoch==generation){pool.Push(worker);last=DateTime.UtcNow;worker=null;}
        }
        return frame;
      }catch(Exception ex){throw new InvalidDataException("Decoder error",ex);}
      finally{if(worker!=null)worker.Close();}
    }
    static byte[] ReadBytes(Entry item,bool head,CancellationToken cancel){
      using(var input=new FileStream(item.path,FileMode.Open,FileAccess.Read,FileShare.Read,65536,FileOptions.SequentialScan)){
        if(input.Length!=item.size||File.GetLastWriteTimeUtc(item.path).Ticks!=item.version)return null;
        byte[] b=new byte[head?Math.Min(262144,item.size):item.size];
        int offset=0;
        while(offset<b.Length){
          cancel.ThrowIfCancellationRequested();
          int n=input.Read(b,offset,Math.Min(262144,b.Length-offset));
          if(n==0)throw new EndOfStreamException();
          offset+=n;
        }
        return b;
      }
    }
    // Some phone exports retain HEVC image data under a .jpg or .png name.
    // Check only the declared ftyp box. mif1 alone can also describe AVIF.
    internal static bool IsHeic(byte[] b){
      if(b.Length<16||b[4]!='f'||b[5]!='t'||b[6]!='y'||b[7]!='p')return false;
      int end=(b[0]<<24)|(b[1]<<16)|(b[2]<<8)|b[3];
      if(end<16||end>b.Length||end%4!=0)return false;
      for(int i=8;i<Math.Min(end,1024);i+=4){
        if(i==12)continue; // minor version
        if(b[i]!='h'||b[i+1]!='e'||(b[i+2]!='i'&&b[i+2]!='v'))continue;
        if(b[i+3]=='c'||b[i+3]=='x')return true;
      }
      return false;
    }
    internal static Frame Read(Entry item,bool head,string mime,bool small,Func<string,bool> cached,bool inspect=false,
                               CancellationToken cancel=default(CancellationToken),string expected=null){
      cancel.ThrowIfCancellationRequested();
      if(!head&&item.size>200*1024*1024)throw new InvalidDataException();
      string ext=Path.GetExtension(item.path).ToLowerInvariant();
      bool native=Extensions.Contains(ext);
      if(head&&item.size>262144){
        var prefix=ReadBytes(item,true,cancel);
        return prefix==null?null:new Frame{bytes=prefix,type=mime};
      }
      int epoch;
      lock(gate){epoch=generation;}
      slots.Wait(cancel);
      try{
        cancel.ThrowIfCancellationRequested();
        var bytes=ReadBytes(item,false,cancel);
        if(bytes==null)return null;
        cancel.ThrowIfCancellationRequested();
        string hash;
        using(var sha=SHA256.Create())hash=BitConverter.ToString(sha.ComputeHash(bytes)).Replace("-","").ToLowerInvariant();
        cancel.ThrowIfCancellationRequested();
        // Detect replacement even if the new file cannot be decoded. Never
        // send mismatched pixels or treat a decoder timeout as a source edit.
        if(expected!=null&&!String.Equals(expected,hash,StringComparison.OrdinalIgnoreCase))
          return new Frame{mismatch=true};
        native=native||IsHeic(bytes);
        // Browsers can display a partially received JPEG. Check scan boundaries
        // before hash reuse, including a complete file read in preview mode.
        bool jpeg=bytes.Length>=2&&bytes[0]==0xff&&bytes[1]==0xd8;
        if(!native&&(jpeg||ext==".jpg"||ext==".jpeg"||ext==".jfif")&&!ContainerIntegrity.Jpeg(bytes))
          throw new InvalidDataException("Incomplete JPEG");
        if(cached!=null&&cached(hash))
          return new Frame{bytes=new byte[]{0},type="application/octet-stream",hash=hash,reuse=true};
        if(!native)return new Frame{bytes=bytes,type=mime,hash=hash};
        // The path, byte length and timestamp may all survive an edit.
        // Only reuse a complete render of the exact bytes just read.
        bool isRaw=raw.Contains(ext),display=!small&&!inspect&&!head;
        string key=(isRaw?"raw:":"heic:")+hash;
        Frame frame;
        if(display)lock(gate){
          if(epoch==generation&&cache.TryGetValue(key,out frame)){
            last=DateTime.UtcNow;
            return frame;
          }
        }
        cancel.ThrowIfCancellationRequested();
        frame=Decode(bytes,isRaw,small,epoch);frame.hash=hash;
        cancel.ThrowIfCancellationRequested();
        if(display&&frame.complete&&frame.bytes.Length<=32*1024*1024)lock(gate){
          if(epoch==generation&&!cache.ContainsKey(key)){
            while(order.Count>=2)cache.Remove(order.Dequeue());
            cache[key]=frame;order.Enqueue(key);
          }
        }
        return frame;
      }finally{slots.Release();}
    }
  }
}
