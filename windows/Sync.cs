using System;
using System.IO;
using System.Linq;
using System.Text;
using System.Threading;
using System.Collections.Generic;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Net.Security;
using System.Security.Authentication;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using System.Web.Script.Serialization;

namespace Shizhen {
  sealed partial class Catalog {
    internal string MarkOf(string id) {
      lock(this)return One("SELECT coalesce(mark,'') FROM photos WHERE id=?",id);
    }
    internal bool MarkIf(string id,string expected,string next){
      if(next!=""&&next!="keep"&&next!="review"&&next!="reject")throw new IOException("无效标记");
      lock(this){
        if(MarkOf(id)!=expected)return false;
        if(next==expected)return true;
        Transaction(()=>{
          Exec("UPDATE photos SET mark=? WHERE id=?",next,id);
          Exec("INSERT INTO decisions(id,beforeMark,afterMark) VALUES(?,?,?)",id,expected,next);
          Exec("DELETE FROM decisions WHERE seq<=(SELECT max(seq)-500 FROM decisions)");
        });
        return true;
      }
    }
  }
  // One explicitly selected, immutable list of opaque local row identifiers.
  // Peers address items only by their position in that list.
  sealed partial class SyncSession:IDisposable {
    public sealed class Port {
      public string ip,label;
      internal IPAddress mask;
      internal string adapter;
    }
    static bool Local(IPAddress ip){
      var b=ip.GetAddressBytes();
      return b.Length==4&&(b[0]==10||b[0]==172&&b[1]>=16&&b[1]<=31||b[0]==192&&b[1]==168);
    }
    public static Port[] Networks(){
      var result=new List<Port>();
      foreach(var nic in NetworkInterface.GetAllNetworkInterfaces()){
        if(nic.OperationalStatus!=OperationalStatus.Up||nic.NetworkInterfaceType==NetworkInterfaceType.Loopback)continue;
        try{
          foreach(var a in nic.GetIPProperties().UnicastAddresses){
            if(!Local(a.Address)||a.IPv4Mask==null||a.IPv4Mask.Equals(IPAddress.Any))continue;
            result.Add(new Port{adapter=nic.Id,ip=a.Address.ToString(),label=nic.Name+" · "+a.Address,mask=a.IPv4Mask});
          }
        }catch(NetworkInformationException){}
      }
      return result.OrderBy(p=>p.label.IndexOf("Wi-Fi",StringComparison.OrdinalIgnoreCase)<0?1:0).ToArray();
    }
    static string B64(byte[] v){return Convert.ToBase64String(v).TrimEnd('=').Replace('+','-').Replace('/','_');}
    static bool Equal(string a,string b){
      if(a.Length!=b.Length)return false;
      int mismatch=0;for(int i=0;i<a.Length;i++)mismatch|=a[i]^b[i];return mismatch==0;
    }
    readonly object gate=new object();
    readonly Catalog catalog;
    readonly string[] ids;
    readonly string[] auto;
    readonly string albumName,snapshot;
    readonly string[] refs,cacheTags;
    readonly string previewSalt;
    readonly int[] scene,why;
    readonly Dictionary<int,int[]> members;
    readonly Dictionary<int,string> clusters;
    readonly Dictionary<string,int> slots;
    readonly HashSet<string> pinGrant;
    static string Opaque(string value){
      using(var sha=SHA256.Create())return B64(sha.ComputeHash(Encoding.UTF8.GetBytes(value)));
    }
    static string TripSnapshot(string library,string album){
      return Opaque(library+"|trip|"+album);
    }
    static string VersionedId(string id,string generation){
      return generation==null?id:id+"~"+generation;
    }
    // SZ10 and SZ11 must agree, including for pre-upgrade offline selections.
    static string PhotoReference(string trip,string id,string generation){
      return Opaque(trip+"|"+VersionedId(id,generation));
    }
    readonly Action<string,string,string> signal;
    readonly IPAddress host;
    readonly byte[] mask;
    readonly TcpListener listener;
    readonly X509Certificate2 certificate;
    readonly string token;
    readonly BackupStore home;
    Inbox active;
    internal readonly Inbox receiver;
    int transferOpen;
    readonly DateTime started=DateTime.UtcNow;
    readonly HashSet<TcpClient> clients=new HashSet<TcpClient>();
    readonly Timer timer;
    string peer;
    volatile bool disposed;
    public readonly string code;
    public bool Stopped {get{return disposed;}}
    internal bool SharesAlbum {
      get{return receiver==null&&home==null&&(grant==null||grant.Any(r=>!r.backup));}
    }
    internal bool IncludesSource(string id){
      if(disposed||receiver!=null||home!=null)return false;
      return grant==null?ids.Contains(id):grant.Any(item=>!item.backup&&item.id==id);
    }
    public SyncSession(Catalog db,Port adapter,string[] list,string[] labels,Action<string,string,string> callback,Inbox inbox=null,BackupStore backup=null,string gallery=null,string journey=null,RestoreEntry[] restore=null){
      home=backup;
      receiver=inbox;
      grant=restore;
      if(grant!=null&&(grant.Length<1||grant.Length>50000||gallery!=null||journey!=null||backup!=null||inbox!=null||list.Length!=0))
        throw new IOException("恢复授权范围无效");
      if(journey!=null){
        if(gallery==null||String.IsNullOrEmpty(journey)||journey=="*"||list.Length>50000||list.Length!=labels.Length)
          throw new IOException("请先打开一本真实相册");
        slots=Enumerable.Range(0,list.Length).ToDictionary(i=>list[i]);
        pinGrant=new HashSet<string>(StringComparer.Ordinal);
        scene=new int[list.Length];why=new int[list.Length];
        for(int i=0;i<list.Length;i++){
          var info=labels[i].Split('/');
          if(info.Length!=3||!Int32.TryParse(info[1],out scene[i])||scene[i]<1||!Int32.TryParse(info[2],out why[i])||why[i]<0||why[i]>5)
            throw new IOException("请刷新场景分组");
          labels[i]=info[0];
        }
        members=Enumerable.Range(0,scene.Length).GroupBy(i=>scene[i]).ToDictionary(g=>g.Key,g=>g.ToArray());
      }
      if(gallery!=null){
        if(inbox!=null||backup!=null||list.Length<1||list.Length>50000||labels.Length!=list.Length||
          list.Distinct().Count()!=list.Length||labels.Any(s=>!System.Text.RegularExpressions.Regex.IsMatch(s,@"^[0-9]{14}:[0-3]:[A-Z0-9]{1,8}(:[a-f0-9]{64})?$")))
          throw new IOException("请选择 1 至 50000 张带缩略图的照片。");
        albumName=gallery.Substring(0,Math.Min(60,gallery.Length));
      }else if(grant==null&&inbox==null&&(list.Length==0||list.Length>30000||labels.Length!=list.Length||labels.Any(s=>s!="keep"&&s!="review"&&s!="reject")
        ||list.Distinct().Count()!=list.Length))throw new IOException("请选择 1 至 30000 张照片。");
      var evidence=gallery==null?null:new Dictionary<string,Catalog.ShareEvidence>(list.Length,StringComparer.Ordinal);
      if(inbox==null&&backup==null&&!db.CanShare(list,grant,pinGrant,evidence))
        throw new IOException("照片核验状态已变化，请刷新相册并重新选择共享范围。");
      if(journey!=null){
        var library=db.StoryLibrary();
        snapshot=TripSnapshot(library,journey);
        refs=new string[list.Length];cacheTags=new string[list.Length];
        previewSalt=Opaque(library+"|preview|"+Guid.NewGuid().ToString("N"));
        // No reusable tag for a preview. Verified tags are specific to this
        // private library and reference, never a public content fingerprint.
        using(var mac=new HMACSHA256(Encoding.UTF8.GetBytes(library))){
          for(int i=0;i<list.Length;i++){
            var photo=evidence[list[i]];
            refs[i]=PhotoReference(snapshot,list[i],photo.generation);
            if(photo.digest!=null)
              cacheTags[i]=B64(mac.ComputeHash(Encoding.UTF8.GetBytes("tile|"+refs[i]+"|"+photo.digest.ToLowerInvariant())));
          }
        }
        clusters=members.ToDictionary(x=>x.Key,x=>Opaque(String.Join(",",x.Value.Select(i=>refs[i]).OrderBy(v=>v,StringComparer.Ordinal))));
      }else if(gallery!=null){
        var content=list.Select(id=>VersionedId(id,evidence[id].generation));
        snapshot=Opaque(String.Join(",",content)+"|"+String.Join(",",labels));
      }
      catalog=db;ids=list;auto=labels;signal=callback;
      host=IPAddress.Parse(adapter.ip);mask=adapter.mask.GetAddressBytes();
      var saved=home==null?null:home.record;
      if(saved!=null){
        certificate=new X509Certificate2(Convert.FromBase64String(saved.pfx));
        token=saved.token;peer=saved.peer;
      }else{
      var nonce=new byte[32];using(var r=RandomNumberGenerator.Create())r.GetBytes(nonce);token=B64(nonce);
      using(var rsa=new RSACng(2048)){
        var req=new CertificateRequest("CN=Shizhen LAN",rsa,HashAlgorithmName.SHA256,RSASignaturePadding.Pkcs1);
        req.CertificateExtensions.Add(new X509BasicConstraintsExtension(false,false,0,true));
        req.CertificateExtensions.Add(new X509KeyUsageExtension(X509KeyUsageFlags.DigitalSignature|X509KeyUsageFlags.KeyEncipherment,true));
        using(var temp=req.CreateSelfSigned(DateTimeOffset.UtcNow.AddMinutes(-5),home==null?DateTimeOffset.UtcNow.AddHours(3):DateTimeOffset.UtcNow.AddYears(3))){
          certificate=new X509Certificate2(temp.Export(X509ContentType.Pfx),"",X509KeyStorageFlags.Exportable);
        }
      }
      }
      listener=new TcpListener(host,saved==null?0:saved.port);
      try{listener.Start(4);}catch{certificate.Dispose();throw;}
      string fingerprint;
      using(var sha=SHA256.Create())fingerprint=B64(sha.ComputeHash(certificate.RawData));
      if(home!=null&&saved==null)home.record=new BackupStore.Data{ip=adapter.ip,adapter=adapter.adapter,parent=Directory.GetParent(receiver.root).FullName,
        port=((IPEndPoint)listener.LocalEndpoint).Port,token=token,pfx=Convert.ToBase64String(certificate.Export(X509ContentType.Pfx))};
      Discovery();
      code=(grant!=null?"SZ11|":refs!=null?"SZ10|":albumName!=null?"SZ9|":home!=null?"SZ8|":receiver==null?"SZ5|":"SZ6|")+host+"|"+((IPEndPoint)listener.LocalEndpoint).Port+"|"+fingerprint+"|"+token;
      timer=new Timer(_=>Expire(),null,2000,2000);
      new Thread(Accept){IsBackground=true}.Start();
    }
    bool Expired(){
      if(home!=null&&peer!=null)return false;
      if(reserved!=null)return DateTime.UtcNow>reservation;
      return DateTime.UtcNow-started>TimeSpan.FromMinutes(peer==null?2:120);
    }
    void Expire(){lock(gate){if(disposed||!Expired())return;Dispose();}signal("expired","","");}
    void Accept(){
      try{
        while(!disposed){
          var c=listener.AcceptTcpClient();
          var ip=((IPEndPoint)c.Client.RemoteEndPoint).Address.GetAddressBytes();var h=host.GetAddressBytes();
          bool inside=true;for(int i=0;i<4;i++)if((ip[i]&mask[i])!=(h[i]&mask[i]))inside=false;
          lock(gate){
            if(!inside||disposed||clients.Count>=4){c.Close();continue;}
            clients.Add(c);
          }
          ThreadPool.QueueUserWorkItem(_=>Serve(c));
        }
      }catch(Exception){if(!disposed){Dispose();signal("expired","","");}}
    }
    // Bounded network-order frames. No remote paths, SQL, IDs or object deserialization.
    static string Receive(Stream stream){
      byte[] b=new byte[4];ReadAll(stream,b);
      int n=IPAddress.NetworkToHostOrder(BitConverter.ToInt32(b,0));
      if(n<1||n>2048)throw new InvalidDataException();
      b=new byte[n];ReadAll(stream,b);return Encoding.ASCII.GetString(b);
    }
    static void ReadAll(Stream s,byte[] b){
      int n=0;while(n<b.Length){int k=s.Read(b,n,b.Length-n);if(k==0)throw new EndOfStreamException();n+=k;}
    }
    static void Reply(Stream s,object value){
      byte[] b=Encoding.UTF8.GetBytes(new JavaScriptSerializer{MaxJsonLength=4*1024*1024}.Serialize(value));
      s.Write(BitConverter.GetBytes(IPAddress.HostToNetworkOrder(b.Length)),0,4);s.Write(b,0,b.Length);s.Flush();
    }
    void Upload(SslStream tls){
      Inbox box=receiver;
      Action<string,string,string> report=(action,id,n)=>signal(action,action=="received"?"":id,n);
      if(home!=null){
        int count=0;
        lock(gate){if(disposed)return;active=box=new Inbox(home.record.parent);box.lookup=hash=>catalog.CachedPath(box.root,hash);}
        report=(action,id,n)=>{
          if(action=="staging"||action=="received"&&id.Length>0){
            if(disposed)throw new IOException();
            catalog.Receipt(box.root,System.IO.Path.GetFileName(id),n,action=="staging");
            if(action=="staging")return;
            count++;if(count==1||count%25==0)signal(action,count.ToString(),"");
          }
        };
      }
      using(var tx=new Inbox.Transfer(box,report)){
        while(!disposed){
          var a=Receive(tls).Split(' ');
          if(a[0]=="DONE"&&a.Length==1){
            tx.Dispose();
            Reply(tls,new{status="done",summary=box.Stats()});
            signal("delivered","","");return;
          }
          object answer;
          try{
            if(home!=null&&a.Length==3&&a[0]=="CHECK"){
              long length;
              if(!long.TryParse(a[2],out length)||length<16||length>Inbox.MaxSize||a[1].Length!=64)return;
              string found=box.Match(length,a[1]);
              if(found!=null)catalog.Receipt(box.root,Path.GetFileName(found),a[1],false);
              answer=new{status=found==null?"missing":"verified"};
            }else if(a[0]=="OPEN")answer=tx.Begin(a);
            else if(a[0]=="BLOCK"&&a.Length==3){
              int n;long offset;
              if(!int.TryParse(a[2],out n)||n<1||n>Inbox.Chunk||!long.TryParse(a[1],out offset))return;
              byte[] block=new byte[n];
              try{ReadAll(tls,block);}catch(IOException){return;}
              answer=tx.Block(offset,block);
            }else if(a[0]=="SEAL"&&a.Length==1)answer=tx.Finish();
            else return;
          }catch(InvalidDataException){answer=tx.Fail("type");}
           catch(ArgumentException){answer=tx.Fail("type");}
           catch(FormatException){answer=tx.Fail("type");}
           catch(IOException){answer=tx.Fail("storage");}
           catch(UnauthorizedAccessException){answer=tx.Fail("storage");}
          Reply(tls,answer);
        }
      }
    }
    // SZ9 is read-only. Only explicit SZ10 grants can change travel preferences.
    // The network sees positions in this immutable album, never paths or original bytes.
    void Album(SslStream tls){
      Dictionary<string,string[]> state=null;
      Dictionary<int,long> pinVersions=null;
      long revision=0;
      while(!disposed){
        var a=Receive(tls).Split(' ');
        if(a.Length==1&&a[0]=="CLOSE"){
          Reply(tls,new{status="closed"});
          Dispose();signal("ended","","");return;
        }
        int n;
        if(refs!=null&&a.Length==2&&a[0]=="CHANGES"){
          long since;
          if(!long.TryParse(a[1],out since)||since<0)return;
          var changes=new List<object>();
          long clock;
          lock(catalog){
            clock=catalog.StoryRevision();
            if(since<clock)foreach(var row in catalog.StoryChanges(since)){
              int slot;
              if(!slots.TryGetValue(row[0],out slot))continue;
              bool canPin=pinGrant.Contains(row[0]);
              changes.Add(new{slot=slot,f=row[1],fv=row[2],p=canPin?row[3]:"0",pv=row[4],canPin,reason=canPin?why[slot]:0});
              if(changes.Count>512)break;
            }
          }
          Reply(tls,new{rev=clock,refresh=changes.Count>512,items=changes});continue;
        }
        if(a.Length<2||!Int32.TryParse(a[1],out n)||n<0||n>=ids.Length)return;
        if(refs!=null&&a.Length==5&&a[0]=="EDIT"){
          long rev;
          if(!long.TryParse(a[3],out rev))return;
          var group=a[2]=="P"?members[scene[n]].Select(i=>ids[i]).ToArray():new[]{ids[n]};
          Catalog.Change result;
          lock(gate){
            if(disposed||Expired())return;
            lock(catalog){
              result=catalog.StoryEdit(ids[n],a[2],a[4],rev,group,pinGrant);
              // A late invalidation can race the normal session shutdown.
              // Never advertise that capability again on this grant.
              if(result.blocked)pinGrant.Remove(ids[n]);
            }
            if(result.ok)signal("story",ids[n],new JavaScriptSerializer{MaxJsonLength=int.MaxValue}.Serialize(result));
          }
          Reply(tls,new{ok=result.ok,rev=result.rev,selected=result.selected.Length==0?-1:slots[result.selected],blocked=result.blocked});continue;
        }
        if(a.Length!=2)return;
        if(refs!=null&&a[0]=="MOMENTS"){
          if(n==0){
            lock(catalog){revision=catalog.StoryRevision();state=catalog.StoryState();}
            pinVersions=members.ToDictionary(x=>x.Key,x=>x.Value.Max(i=>state.ContainsKey(ids[i])?long.Parse(state[ids[i]][4]):0L));
          }
          if(state==null)return;
          var rows=new List<object>();
          lock(catalog)for(int i=n;i<Math.Min(n+256,ids.Length);i++){
            string[] flags;
            if(!state.TryGetValue(ids[i],out flags))flags=new[]{"","0","0","0","0"};
            bool canPin=pinGrant.Contains(ids[i]);
            rows.Add(new{key=refs[i],cacheTag=canPin?cacheTags[i]:Opaque(previewSalt+"|"+refs[i]),
              cluster=clusters[scene[i]],group=scene[i],reason=canPin?why[i]:0,
              f=flags[1],fv=flags[2],p=canPin?flags[3]:"0",pv=pinVersions[scene[i]],canPin});
          }
          Reply(tls,new{offset=n,items=rows,rev=revision});
        }else if(a[0]=="DATES"){
          Reply(tls,new{offset=n,items=auto.Skip(n).Take(256).ToArray()});
        }else if(a[0]=="TILES"){
          var page=new List<string>();
          int bytes=0;
          for(int i=n;i<Math.Min(n+12,ids.Length);i++){
            var b=catalog.Thumb(ids[i]);
            if(b!=null&&b.Length>524288)b=null;
            bytes+=b==null?0:b.Length;
            if(bytes>1048576)break;
            page.Add(b==null?null:Convert.ToBase64String(b));
          }
          Reply(tls,new{offset=n,items=page});
        }else return;
      }
    }
    void Serve(TcpClient client){
      bool auth=false,uploading=false;
      try{
        client.NoDelay=true;client.SendTimeout=10000;client.ReceiveTimeout=10000;
        using(var tls=new SslStream(client.GetStream(),false)){
          tls.AuthenticateAsServer(certificate,false,SslProtocols.Tls12,false);
          string[] hello=Receive(tls).Split(' ');
          if(home!=null&&hello.Length==3&&hello[0]=="PREP8"&&Equal(hello[1],token)&&hello[2].Length==43){
            lock(gate){
              if(disposed||Expired()||peer!=null||reserved!=null&&!Equal(reserved,hello[2]))return;
              if(reserved==null){reserved=hello[2];reservation=DateTime.UtcNow.AddMinutes(10);}
            }
            signal("reserved","","");Reply(tls,new{status="pending",protocol=8});return;
          }
          if(hello.Length!=3||hello[0]!=(grant!=null?"RESTORE11":refs!=null?"TRIP10":albumName!=null?"ALBUM9":home!=null?"HOME7":receiver==null?"HELLO":"SEND6")||!Equal(hello[1],token)||hello[2].Length!=43)return;
          lock(gate){
            if(disposed||Expired()||peer!=null&&!Equal(peer,hello[2]))return;
            if(home!=null&&peer==null){
              if(reserved==null||!Equal(reserved,hello[2]))return;
              home.record.peer=hello[2];home.Save();reserved=null;
            }
            peer=hello[2];auth=true;
          }
          if(receiver!=null){
            if(Interlocked.CompareExchange(ref transferOpen,1,0)!=0){auth=false;return;}
            uploading=true;
            signal("connected","","");
            Reply(tls,new{protocol=home==null?6:7,audit=home!=null,mode="receive",chunk=Inbox.Chunk});
            client.ReceiveTimeout=180000;
            Upload(tls);return;
          }
          signal("connected","","");
          if(grant!=null){
            Reply(tls,new{count=grant.Length,protocol=11,chunk=Inbox.Chunk,backup=grant[0].backup});
            client.ReceiveTimeout=180000;
            Restore(tls);return;
          }
          if(albumName!=null){
            Reply(tls,new{count=ids.Length,protocol=refs==null?9:10,title=albumName,snapshot=snapshot});
            client.ReceiveTimeout=45000;
            Album(tls);return;
          }
          Reply(tls,new{count=ids.Length,protocol=5});
          client.ReceiveTimeout=45000;
          while(!disposed){
            string[] parts=Receive(tls).Split(' ');
            int n;
            if(parts.Length<2||!Int32.TryParse(parts[1],out n)||n<0||n>=ids.Length)return;
            if(parts[0]=="P"||parts[0]=="S"){
              var page=new List<object>();
              for(int i=n;i<Math.Min(n+12,ids.Length);i++){
                var mark=catalog.MarkOf(ids[i]);if(mark==null)return;
                var b=parts[0]=="P"?catalog.Thumb(ids[i]):null;
                page.Add(new{index=i,mark=mark,initial=auto[i],thumb=b==null?null:Convert.ToBase64String(b)});
              }
              Reply(tls,new{items=page});
            }else if(parts[0]=="M"&&parts.Length==4){
              var old=parts[2]=="-"?"":parts[2];var value=parts[3]=="-"?"":parts[3];
              bool ok;
              lock(gate){
                if(disposed||Expired())return;
                ok=catalog.MarkIf(ids[n],old,value);
                if(ok)signal("remote",ids[n],value);
              }
              Reply(tls,new{ok=ok,mark=catalog.MarkOf(ids[n])});
            }else return;
          }
        }
      }catch(Exception){/* A malformed request, disconnect or timeout affects only this client. */}
      finally{
        if(uploading){lock(gate){active=null;Interlocked.Exchange(ref transferOpen,0);}}
        client.Close();lock(gate){clients.Remove(client);}
        if(auth&&!disposed)signal("idle","","");
      }
    }
    public void Dispose(){
      lock(gate){
        if(disposed)return;
        disposed=true;if(active!=null)active.Stop();if(receiver!=null)receiver.Stop();timer.Dispose();listener.Stop();var udp=discovery;if(udp!=null)udp.Close();
        foreach(var c in clients)c.Close();
        certificate.Dispose();
      }
    }
  }
}
