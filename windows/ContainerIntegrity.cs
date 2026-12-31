using System;
using System.Collections.Generic;
using System.IO;
using System.Text;

// Check the bounds declared by the original container before trusting native
// output. A successful check does not guarantee lossless pixels or provenance.
// No references to Magick: the Windows host also uses the JPEG check.
internal sealed class ContainerIntegrity {
  readonly byte[] data;
  bool little;
  int budget=262144;

  ContainerIntegrity(byte[] bytes){data=bytes;}

  static void Require(bool ok){
    if(!ok)throw new InvalidDataException("Incomplete or unsupported photo container");
  }
  void Spend(int n){
    Require(n>=0&&n<=budget);
    budget-=n;
  }
  void Bounds(int start,int length){
    Require(start>=0&&length>=0&&start<=data.Length-length);
  }

  // All address arithmetic is checked before converting file offsets to int.
  int Read(int pos,int n){
    Bounds(pos,n);
    int v=0;
    for(int i=0;i<n;i++){
      Require(v<=Int32.MaxValue/256);
      v=(v<<8)|data[little?pos+n-1-i:pos+i];
    }
    return v;
  }
  int Take(ref int pos,int width,int end){
    Require(width<=8&&pos<=end-width);
    int v=Read(pos,width);
    pos+=width;
    return v;
  }

  public static bool Jpeg(byte[] bytes){
    return bytes!=null&&Jpeg(bytes,0,bytes.Length);
  }

  // A thumbnail's EOI inside APP1 must not end the main image. Only accept
  // marker segments fully present in this span, and a scan with payload.
  static bool Jpeg(byte[] b,int start,int length){
    int end=start+length;
    if(length<16||b[start]!=255||b[start+1]!=216)return false;
    bool frame=false,scan=false,payload=false;
    int p=start+2;
    while(p<end){
      if(b[p++]!=255){
        if(!scan)return false;
        payload=true;
        continue;
      }
      while(p<end&&b[p]==255)p++;
      if(p==end)return false;
      int marker=b[p++];
      if(marker==0||(marker>=208&&marker<=215)){
        if(!scan)return false;
        if(marker==0)payload=true;
        continue;
      }
      if(marker==217)return frame&&scan&&payload;
      if(marker==216||p>end-2||(scan&&!payload))return false;
      int size=b[p]*256+b[p+1];
      if(size<2||size>end-p)return false;
      scan=false;
      if(marker>=192&&marker<=207&&marker!=196&&marker!=200&&marker!=204){
        if(size<11||b[p+7]==0||size!=8+b[p+7]*3||
          (b[p+3]|b[p+4])==0||(b[p+5]|b[p+6])==0)return false;
        frame=true;
      }
      if(marker==218){
        if(!frame||size<8||b[p+2]==0||size!=6+b[p+2]*2)return false;
        scan=true;payload=false;
      }
      p+=size;
    }
    return false;
  }

  sealed class Box {
    internal int start,end;
    internal string type;
    internal bool Contains(int offset,int length){
      return offset>=start&&length>0&&offset<=end-length;
    }
  }
  Box Next(ref int at,int end){
    Spend(1);
    int p=at;
    int n=Take(ref at,4,end);
    Require(at<=end-4);
    string type=Encoding.ASCII.GetString(data,at,4);
    at+=4;
    if(n==1)n=Take(ref at,8,end);
    else if(n==0)n=end-p;
    Require(n>=at-p&&n<=end-p);
    var box=new Box{type=type,start=at,end=p+n};
    at=box.end;
    return box;
  }

  // File-based and idat-relative construction are supported. Fail closed for
  // external data references and unsupported item transformations.
  void Heic(){
    var media=new List<Box>();
    Box meta=null,idat=null,iloc=null,info=null;
    int p=0;
    while(p<data.Length){
      var box=Next(ref p,data.Length);
      if(box.type=="meta"){Require(meta==null);meta=box;}
      if(box.type=="mdat"){Require(media.Count<64);media.Add(box);}
    }
    Require(meta!=null);
    p=meta.start+4;
    while(p<meta.end){
      var box=Next(ref p,meta.end);
      if(box.type=="iloc"){Require(iloc==null);iloc=box;}
      if(box.type=="iinf"){Require(info==null);info=box;}
      if(box.type=="idat"){Require(idat==null);idat=box;}
    }
    Require(iloc!=null&&info!=null);
    p=info.start;
    int infoVersion=Take(ref p,1,info.end);
    p+=3;
    int count=Take(ref p,infoVersion==0?2:4,info.end);
    Require(count>0&&count<=16384);
    var types=new Dictionary<int,string>();
    for(int i=0;i<count;i++){
      Box item=Next(ref p,info.end);
      Require(item.type=="infe");
      int pos=item.start;
      int v=Take(ref pos,1,item.end);
      Require(v==2||v==3);
      pos+=3;
      int id=Take(ref pos,v==2?2:4,item.end);
      Require(!types.ContainsKey(id)&&Take(ref pos,2,item.end)==0&&pos<=item.end-4);
      types.Add(id,Encoding.ASCII.GetString(data,pos,4));
    }
    Require(p==info.end);
    p=iloc.start;
    int version=Take(ref p,1,iloc.end);
    Require(version<=2);
    p+=3;
    int sizes=Take(ref p,1,iloc.end),extra=Take(ref p,1,iloc.end);
    int offsetWidth=sizes>>4,lengthWidth=sizes&15,baseWidth=extra>>4,indexWidth=extra&15;
    Require(lengthWidth>0&&Take(ref p,version==2?4:2,iloc.end)==count);
    bool image=false;
    for(int i=0;i<count;i++){
      int id=Take(ref p,version==2?4:2,iloc.end);
      string type;
      Require(types.TryGetValue(id,out type));
      types.Remove(id);
      int method=version==0?0:Take(ref p,2,iloc.end);
      Require(method<=1&&Take(ref p,2,iloc.end)==0);
      int origin=Take(ref p,baseWidth,iloc.end);
      if(method==1){
        Require(idat!=null&&origin<=idat.end-idat.start);
        origin+=idat.start;
      }
      int extents=Take(ref p,2,iloc.end);
      Require(extents>0&&origin<=data.Length);
      Spend(extents);
      for(int j=0;j<extents;j++){
        if(version>0)Take(ref p,indexWidth,iloc.end);
        int rel=Take(ref p,offsetWidth,iloc.end);
        int length=Take(ref p,lengthWidth,iloc.end);
        Require(rel<=data.Length-origin);
        int start=origin+rel;
        if(method==1)Require(idat.Contains(start,length));
        else Require(media.Exists(m=>m.Contains(start,length)));
        if(type=="hvc1"||type=="hev1"){
          // Only validate single-extent HEVC items with four-byte NAL sizes.
          Require(extents==1);
          int end=start+length;
          bool slice=false;
          while(start<end){
            Spend(1);
            int n=Take(ref start,4,end);
            Require(n>=3&&n<=end-start&&(data[start]&128)==0&&(data[start+1]&7)!=0);
            if(((data[start]>>1)&63)<32)slice=true;
            start+=n;
          }
          Require(slice);image=true;
        }
      }
    }
    Require(p==iloc.end&&image);
  }

  static readonly int[] Widths={0,1,1,2,4,8,1,1,2,4,8,4,8,4};
  readonly HashSet<int> directories=new HashSet<int>();
  int cr2RawIfd;
  long checkedBytes;
  bool sensor;

  int[] Values(int type,int count,int pos){
    Require(type==1||type==3||type==4||type==13);
    Spend(count);
    var v=new int[count];
    int width=Widths[type];
    for(int i=0;i<count;i++,pos+=width)v[i]=Read(pos,width);
    return v;
  }
  void Tiff(){
    little=data[0]=='I';
    Require((little||data[0]=='M')&&data[1]==data[0]);
    int magic=Read(2,2);
    Require(magic==42||magic==85||magic==0x4f52||magic==0x5352);
    if(data[8]=='C'&&data[9]=='R'&&data[10]==2)cr2RawIfd=Read(12,4);
    Directory(Read(4,4),0);
    Require(sensor&&(cr2RawIfd==0||directories.Contains(cr2RawIfd)));
  }
  void Directory(int offset,int depth){
    Require(depth<=12&&directories.Count<256&&offset>=8&&directories.Add(offset));
    int count=Read(offset,2);
    Spend(count);
    Bounds(offset+2,count*12+4);
    int[] strips=null,stripSizes=null,tiles=null,tileSizes=null,jpeg=null,jpegSizes=null;
    int width=0,height=0,rows=0,tileW=0,tileH=0,samples=1,planar=1,bits=0;
    int kind=0,compression=1,photo=0;
    for(int i=0,pos=offset+2;i<count;i++,pos+=12){
      int tag=Read(pos,2),type=Read(pos+2,2),n=Read(pos+4,4);
      Require(type>0&&type<Widths.Length&&n<=data.Length/Widths[type]);
      int size=n*Widths[type],at=size>4?Read(pos+8,4):pos+8;
      Bounds(at,size);
      switch(tag){
        case 254:case 256:case 257:case 258:case 259:case 262:case 277:case 278:
        case 284:case 322:case 323:
          Require(n==1||(tag==258&&n>0&&n<=32));
          // TIFF RowsPerStrip may be an unsigned 0xffffffff for a single strip.
          if(tag==278&&type==4&&data[at]==255&&data[at+1]==255&&data[at+2]==255&&data[at+3]==255)break;
          int value=Values(type,n,at)[0];
          switch(tag){
            case 254:kind=value;break;
            case 256:width=value;break;
            case 257:height=value;break;
            case 258:bits=value;break;
            case 259:compression=value;break;
            case 262:photo=value;break;
            case 277:samples=value;break;
            case 278:rows=value;break;
            case 284:planar=value;break;
            case 322:tileW=value;break;
            case 323:tileH=value;break;
          }
          break;
        case 273:Require(strips==null);strips=Values(type,n,at);break;
        case 279:Require(stripSizes==null);stripSizes=Values(type,n,at);break;
        case 324:Require(tiles==null);tiles=Values(type,n,at);break;
        case 325:Require(tileSizes==null);tileSizes=Values(type,n,at);break;
        case 513:Require(jpeg==null);jpeg=Values(type,n,at);break;
        case 514:Require(jpegSizes==null);jpegSizes=Values(type,n,at);break;
        case 330:case 34665:case 34853:case 40965:
          Require(n<=256);
          foreach(int child in Values(type,n,at))Directory(child,depth+1);
          break;
      }
    }
    Require(samples>=1&&samples<=32&&(planar==1||planar==2));
    bool isRaw=offset==cr2RawIfd||((kind&1)==0&&width>0&&height>0&&
      (photo==32803||photo==34892||bits>8&&photo==1));
    int planes=planar==2?samples:1;
    Require(strips==null||tiles==null);
    if(strips!=null||stripSizes!=null){
      long expected=rows==0||height==0?planes:((height-1L)/rows+1)*planes;
      CheckBlocks(strips,stripSizes,expected,compression==7||offset==cr2RawIfd);
      if(isRaw&&compression==1){
        Require(bits>0&&bits<=64&&width<=26000&&height<=26000);
        long line=((long)width*bits*(samples/planes)+7)/8;
        for(int i=0;i<strips.Length;i++){
          int lines=rows==0?height:Math.Min(rows,height-rows*(i%(strips.Length/planes)));
          Require(stripSizes[i]>=line*lines);
        }
      }
    }
    if(tiles!=null||tileSizes!=null){
      Require(width>0&&height>0&&width<=26000&&height<=26000&&tileW>0&&tileH>0);
      long expected=((width-1L)/tileW+1)*((height-1L)/tileH+1)*planes;
      CheckBlocks(tiles,tileSizes,expected,compression==7);
    }
    if(jpeg!=null||jpegSizes!=null)CheckBlocks(jpeg,jpegSizes,1,false);
    if(isRaw){
      Require(strips!=null||tiles!=null);
      sensor=true;
    }
    int next=Read(offset+2+count*12,4);
    if(next!=0)Directory(next,depth+1);
  }
  void CheckBlocks(int[] positions,int[] lengths,long expected,bool jpeg){
    Require(positions!=null&&lengths!=null&&expected>0&&positions.Length==expected&&lengths.Length==expected);
    // Sort private copies of these offsets so reordered tiles remain legal,
    // but a missing tile pointing at its neighbour is never counted twice.
    int[] sorted=(int[])positions.Clone();
    int[] sizes=(int[])lengths.Clone();
    Array.Sort(sorted,sizes);
    int previous=8;
    for(int i=0;i<sorted.Length;i++){
      int at=sorted[i],size=sizes[i];
      Bounds(at,size);
      Require(size>0&&at>=previous);
      previous=at+size;
      checkedBytes+=size;
      Require(checkedBytes<=2L*data.Length);
      if(jpeg)Require(Jpeg(data,at,size));
    }
  }
  // TIFF validation is separate from the native reader, which may silently
  // substitute a lower-resolution image when sensor data is missing.
  public static bool Complete(byte[] bytes,bool raw){
    if(bytes==null||bytes.Length<16)return false;
    try{
      var parser=new ContainerIntegrity(bytes);
      if(raw)parser.Tiff();else parser.Heic();
      return true;
    }catch(InvalidDataException){return false;}
  }
}
