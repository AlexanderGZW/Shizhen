using System;
using System.IO;
using System.Linq;
using System.Text;
using System.Collections.Generic;
using System.Globalization;
using System.Security.Cryptography;
using System.Text.RegularExpressions;

namespace Shizhen {
  // The user grants one local directory. Nothing in the wire protocol
  // selects an absolute path or retrieves a file from this directory.
  sealed class Inbox {
    internal const int Chunk=512*1024;
    internal const long MaxSize=200L*1024*1024;
    static readonly string[] allowed=Originals.Extensions.Concat(new[]{".jpg",".jpeg",".jfif",".webp",".avif",".png",".bmp"}).ToArray();
    internal readonly string root;
    readonly Dictionary<long,List<string>> bySize=new Dictionary<long,List<string>>();
    readonly HashSet<string> completed=new HashSet<string>(StringComparer.OrdinalIgnoreCase);
    readonly object gate=new object();
    bool indexed,closed;
    int saved,skipped,errors,offers;
    long received;
    public Inbox(string parent){
      string p=Path.GetFullPath(parent);
      if(p.StartsWith(@"\\")||new DriveInfo(Path.GetPathRoot(p)).DriveType!=DriveType.Fixed)
        throw new IOException("请使用电脑本地固定磁盘的文件夹");
      root=Path.Combine(p,"拾帧手机原片");
      if(root.Length>160)throw new IOException("请使用层级较浅的文件夹");
      Directory.CreateDirectory(root);
      CheckRoot();
    }
    void CheckRoot(){
      if((File.GetAttributes(root)&FileAttributes.ReparsePoint)!=0)throw new IOException("接收目录不能是链接");
    }
    internal void Stop(){lock(gate)closed=true;}
    internal string[] Files(){lock(gate)return completed.ToArray();}
    internal object Stats(){lock(gate)return new{saved=saved,skipped=skipped,errors=errors,bytes=received};}
    void Add(long length,string file){
      List<string> group;
      if(!bySize.TryGetValue(length,out group))bySize[length]=group=new List<string>();
      group.Add(file);
    }
    internal static string Hash(Stream file){
      file.Position=0;
      using(var sha=SHA256.Create())return BitConverter.ToString(sha.ComputeHash(file)).Replace("-","").ToLowerInvariant();
    }
    internal Func<string,string> lookup;
    static bool MatchesFile(string path,long size,string digest,ref bool unreadable){
      try{
        // File.Exists also returns false on access errors. Distinguish a
        // removed candidate from one we could not rule out as a duplicate.
        if((File.GetAttributes(path)&(FileAttributes.ReparsePoint|FileAttributes.Directory))!=0)return false;
        if(new FileInfo(path).Length!=size)return false;
        using(var stream=File.Open(path,FileMode.Open,FileAccess.Read,FileShare.Read))
          return stream.Length==size&&String.Equals(digest,Hash(stream),StringComparison.OrdinalIgnoreCase);
      }catch(FileNotFoundException){return false;}
       catch(IOException){unreadable=true;}
       catch(UnauthorizedAccessException){unreadable=true;}
      return false;
    }
    internal string Match(long size,string digest){
      CheckRoot();
      bool unreadable=false;
      string cached=null;
      if(lookup!=null){
        var name=lookup(digest);
        if(!string.IsNullOrEmpty(name)&&Path.GetFileName(name)==name&&!name.Contains(":")){
          cached=Path.Combine(root,name);
          if(MatchesFile(cached,size,digest,ref unreadable))return cached;
        }
      }
      if(!indexed){
        bySize.Clear();
        foreach(var f in new DirectoryInfo(root).EnumerateFiles()){
          if((f.Attributes&FileAttributes.ReparsePoint)==0&&allowed.Contains(f.Extension.ToLowerInvariant()))Add(f.Length,f.FullName);
        }
        indexed=true;
      }
      List<string> list;
      if(bySize.TryGetValue(size,out list))foreach(var path in list){
        if(path!=cached&&MatchesFile(path,size,digest,ref unreadable))return path;
      }
      // CHECK may only say missing, and OPEN may only create a new copy,
      // after all candidates have been ruled out. A later match wins.
      if(unreadable)throw new IOException("暂时无法核对接收目录中的文件");
      return null;
    }
    static string Clean(string encoded){
      string original=new UTF8Encoding(false,true).GetString(Convert.FromBase64String(encoded));
      if(original.Length==0||original.IndexOfAny(new[]{'/','\\',':','\0'})>=0)throw new InvalidDataException();
      string ext=Path.GetExtension(original).ToLowerInvariant();
      if(!allowed.Contains(ext))throw new InvalidDataException();
      var stem=Path.GetFileNameWithoutExtension(original);
      stem=Regex.Replace(stem,@"[\p{C}<>""|?*]","_").Trim(' ','.');
      if(stem.Length>68)stem=stem.Substring(0,68).TrimEnd(' ','.');
      if(stem.Length==0)stem="IMG";
      if(Regex.IsMatch(stem,@"^(con|prn|aux|nul|com[0-9]|lpt[0-9])(\.|$)",RegexOptions.IgnoreCase))stem="_"+stem;
      return stem+ext;
    }
    static bool HasImageHeader(Stream s,string ext){
      byte[] b=new byte[16];s.Position=0;
      if(s.Read(b,0,b.Length)<16)return false;
      string text=Encoding.ASCII.GetString(b);
      if(ext==".jpg"||ext==".jpeg"||ext==".jfif"||ext==".png"||ext==".heic"||ext==".heif"||ext==".hif"||ext==".avif")
        return b[0]==255&&b[1]==216&&b[2]==255||b[0]==137&&text.Substring(1,3)=="PNG"||text.Substring(4,4)=="ftyp";
      if(ext==".webp")return text.StartsWith("RIFF")&&text.Substring(8,4)=="WEBP";
      if(ext==".bmp")return text.StartsWith("BM");
      return text.StartsWith("II")||text.StartsWith("MM")||text.StartsWith("FUJIFILM")||
        text.Substring(4,4)=="ftyp"||text.StartsWith("FOVb")||text.StartsWith("HEAP")||
        text.Substring(1,3)=="MRM";
    }
    // Each connection owns the exclusive handle, even when disconnected in the middle of a chunk.
    internal sealed class Transfer:IDisposable {
      readonly Inbox box;
      readonly Action<string,string,string> signal;
      FileStream file;
      string digest,temp,name;
      long size,modified;
      public Transfer(Inbox owner,Action<string,string,string> callback){box=owner;signal=callback;}
      public void Dispose(){if(file!=null){file.Dispose();file=null;}}
      public object Begin(string[] a){
        Dispose();
        if(a.Length!=5||!Regex.IsMatch(a[1],@"\A[a-f0-9]{64}\z")||
          !long.TryParse(a[2],out size)||size<16||size>MaxSize||!long.TryParse(a[3],out modified))return Fail("type");
        name=Clean(a[4]);digest=a[1];
        lock(box.gate){
          if(box.closed||++box.offers>20000)return Fail("limit");
        }
        var prior=box.Match(size,digest);
        if(prior!=null){
          lock(box.gate){box.completed.Add(prior);box.skipped++;}
          signal("received",prior,digest);return new{status="duplicate"};
        }
        temp=Path.Combine(box.root,".sz-"+digest+".part");
        if(File.Exists(temp)&&(File.GetAttributes(temp)&FileAttributes.ReparsePoint)!=0)return Fail("storage");
        var drive=new DriveInfo(Path.GetPathRoot(temp));
        if(drive.AvailableFreeSpace<size-(File.Exists(temp)?Math.Min(new FileInfo(temp).Length,size):0)+67108864L)return Fail("space");
        file=new FileStream(temp,FileMode.OpenOrCreate,FileAccess.ReadWrite,FileShare.None,131072);
        if(file.Length>size)file.SetLength(0);
        file.Position=file.Length;
        signal("receiving",file.Position.ToString(),size.ToString());
        return new{status="ready",offset=file.Position};
      }
      public object Block(long offset,byte[] data){
        if(file==null||data.Length==0||data.Length>Chunk||file.Position!=offset||data.Length>size-offset)
          return Fail("offset");
        lock(box.gate){
          if(box.closed||box.received+data.Length>100L*1024*1024*1024)return Fail("limit");
          box.received+=data.Length;
        }
        file.Write(data,0,data.Length);
        file.Flush();
        if(file.Position==size||file.Position%(4*1024*1024)==0)signal("receiving",file.Position.ToString(),size.ToString());
        return new{status="ok",offset=file.Position};
      }
      public object Fail(string error){
        Dispose();
        lock(box.gate)box.errors++;
        signal("received","","");
        return new{status=error};
      }
      public object Finish(){
        if(file==null||file.Position!=size)return Fail("offset");
        file.Flush(true);
        if(Hash(file)!=digest){file.SetLength(0);return Fail("hash");}
        string ext=Path.GetExtension(name);
        if(!HasImageHeader(file,ext)){file.SetLength(0);return Fail("type");}
        Dispose();
        lock(box.gate){
          if(box.closed)return Fail("closed");
          box.CheckRoot();
          if(modified>0&&modified<=DateTimeOffset.UtcNow.AddDays(1).ToUnixTimeMilliseconds())
            File.SetLastWriteTimeUtc(temp,DateTimeOffset.FromUnixTimeMilliseconds(modified).UtcDateTime);
          string target=Path.Combine(box.root,name);
          for(int j=2;File.Exists(target)||Directory.Exists(target);j++){
            if(j>30000)return Fail("limit");
            target=Path.Combine(box.root,Path.GetFileNameWithoutExtension(name)+" ("+j+")"+ext);
          }
          signal("staging",target,digest);
          File.Move(temp,target);
          box.saved++;box.Add(size,target);box.completed.Add(target);name=target;
        }
        signal("received",name,digest);
        return new{status="saved"};
      }
    }
  }
}
