using System;
using System.IO;
using System.Diagnostics;
using System.Security.Cryptography;
using System.Linq;
using System.Threading;
using System.Collections.Generic;

namespace Shizhen {
  sealed class Frame {
    internal byte[] bytes;
    internal bool reuse;
    internal string meta,hash,type;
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
    internal static void Release(){
      lock(gate){while(pool.Count>0)pool.Pop().Close();cache.Clear();order.Clear();}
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
          string meta=Convert.ToBase64String(reader.ReadBytes(n));
          int length=reader.ReadInt32();
          if(length<2||length>200*1024*1024)throw new InvalidDataException();
          byte[] jpg=reader.ReadBytes(length);
          if(jpg.Length!=length||jpg[0]!=255||jpg[1]!=216)throw new InvalidDataException();
          count++;
          return new Frame{bytes=jpg,type="image/jpeg",meta=meta};
        }
      }
    }
    static Frame Decode(byte[] b,bool isRaw,bool small){
      Worker worker=null;
      try{
        lock(gate){if(pool.Count>0)worker=pool.Pop();}
        if(worker==null)worker=new Worker();
        var frame=worker.Decode(b,isRaw,small);
        if(worker.count<48)lock(gate){pool.Push(worker);last=DateTime.UtcNow;worker=null;}
        return frame;
      }catch(Exception ex){throw new InvalidDataException("Decoder error",ex);}
      finally{if(worker!=null)worker.Close();}
    }
    static byte[] ReadBytes(Entry item,bool head){
      byte[] b=new byte[head?Math.Min(262144,item.size):item.size];
      using(var input=new FileStream(item.path,FileMode.Open,FileAccess.Read,FileShare.Read,65536,FileOptions.SequentialScan)){
        if(input.Length!=item.size)throw new InvalidDataException();
        int offset=0;
        while(offset<b.Length){
          int n=input.Read(b,offset,b.Length-offset);
          if(n==0)throw new EndOfStreamException();
          offset+=n;
        }
      }
      return b;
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
    internal static Frame Read(Entry item,bool head,string mime,bool small,Func<string,bool> cached,bool inspect=false){
      var file=new FileInfo(item.path);
      if(file.Length!=item.size||file.LastWriteTimeUtc.Ticks!=item.version)return null;
      if(!head&&item.size>200*1024*1024)throw new InvalidDataException();
      string ext=file.Extension.ToLowerInvariant();
      bool native=Extensions.Contains(ext);
      if(head&&item.size>262144)return new Frame{bytes=ReadBytes(item,true),type=mime};
      slots.Wait();
      try{
        Frame frame;
        if(!small&&!inspect)lock(gate){if(cache.TryGetValue(item.id,out frame))return frame;}
        var bytes=ReadBytes(item,false);
        native=native||IsHeic(bytes);
        // Browsers can display a partially received JPEG. Check scan boundaries
        // before hash reuse, including a complete file read in preview mode.
        bool jpeg=bytes.Length>=2&&bytes[0]==0xff&&bytes[1]==0xd8;
        if(!native&&(jpeg||ext==".jpg"||ext==".jpeg"||ext==".jfif")&&!ContainerIntegrity.Jpeg(bytes))
          throw new InvalidDataException("Incomplete JPEG");
        if(!native&&!small&&!inspect)return new Frame{bytes=bytes,type=mime};
        string hash;
        using(var sha=SHA256.Create())hash=BitConverter.ToString(sha.ComputeHash(bytes)).Replace("-","").ToLowerInvariant();
        if(cached!=null&&cached(hash))
          return new Frame{bytes=new byte[]{0},type="application/octet-stream",hash=hash,reuse=true};
        if(!native)return new Frame{bytes=bytes,type=mime,hash=hash};
        frame=Decode(bytes,raw.Contains(ext),small);frame.hash=hash;
        if(!small&&!inspect&&frame.bytes.Length<=32*1024*1024)lock(gate){
          if(!cache.ContainsKey(item.id)){
            while(order.Count>=2)cache.Remove(order.Dequeue());
            cache[item.id]=frame;order.Enqueue(item.id);
          }
        }
        return frame;
      }finally{slots.Release();}
    }
  }
}
