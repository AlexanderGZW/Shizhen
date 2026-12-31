using System;
using System.Globalization;
using System.IO;
using System.Linq;
using System.Text;
using System.Text.RegularExpressions;
using System.Web.Script.Serialization;
using ImageMagick;
using ImageMagick.Formats;

// Bounded worker loop. The parent supplies only bytes, never the user's path.
// Return a length-prefixed JSON record and a display JPEG through stdout.
static class Decoder {
  static double? Coordinate(MagickImage im, string axis){
    var val=im.GetAttribute("exif:GPS"+axis);
    string dir=im.GetAttribute("exif:GPS"+axis+"Ref");
    if(String.IsNullOrWhiteSpace(val)){
      val=im.GetAttribute("dng:gps."+axis.ToLowerInvariant());
      if(String.IsNullOrWhiteSpace(val))return null;
      dir=Regex.Match(val,@"\b[NSEW]\b").Value;
      if(val.TrimStart().StartsWith("-"))dir="W";
    }
    if(String.IsNullOrEmpty(dir))return null;
    var parts=Regex.Matches(val,@"\d+(?:\.\d+)?(?:/\d+)?");
    if(parts.Count<3)return null;
    double pos=0;
    for(int i=0;i<3;i++){
      var a=parts[i].Value.Split('/');
      double d=a.Length>1?double.Parse(a[1],CultureInfo.InvariantCulture):1;
      if(d<=0)return null;
      pos+=double.Parse(a[0],CultureInfo.InvariantCulture)/d/Math.Pow(60,i);
    }
    if(pos>(axis=="Latitude"?90:180))return null;
    return dir=="S"||dir=="W"?-pos:pos;
  }
  // Some cameras embed several JPEGs. Skip APP segments (which can contain
  // nested thumbnails) and lossless sensor streams. Never decode a partial JPEG.
  static byte[] FindJpeg(byte[] b) {
    int best=0, count=0, attempts=0;
    for(int i=0;i<b.Length-10 && attempts<128;i++){
      if(b[i]!=255 || b[i+1]!=216 || b[i+2]!=255)continue;
      attempts++;
      bool frame=false,scan=false;
      int j=i+2;
      while(j<b.Length-1 && j-i<48*1024*1024){
        if(b[j++]!=255){if(!scan)break;continue;}
        int m=b[j++];
        if(m==255){j--;continue;}
        if(m==0 || (m>=208 && m<=215))continue;
        if(m==217){
          if(scan && frame && j-i>count){best=i;count=j-i;}
          break;
        }
        if(m==216 || m==195 || j+1>=b.Length)break;
        int n=256*b[j]+b[j+1];
        if(n<2 || n>b.Length-j)break;
        if(m==192 || m==194)frame=true;
        if(m==218)scan=true;
        j+=n;
      }
    }
    if(count<1024)throw new InvalidDataException();
    byte[] output=new byte[count];
    Buffer.BlockCopy(b,best,output,0,count);
    return output;
  }
  static BinaryWriter writer;
  static bool small;
  static void Render(byte[] b,bool raw,bool preview,bool jpeg=false) {
    var opts=new MagickReadSettings{Format=jpeg?MagickFormat.Jpeg:raw?MagickFormat.Dng:MagickFormat.Heic,FrameCount=1};
    if(raw&&!jpeg)opts.SetDefines(new DngReadDefines{UseCameraWhiteBalance=true,ReadThumbnails=preview,MaxRawMemory=1536});
    using(var img=new MagickImage()){
      bool warned=false;
      img.Warning+=(sender,warning)=>warned=true;
      img.Read(b,opts);
      // The native reader can return pixels on a warning. Do not classify
      // data by localized message fragments or by the presence of pixels.
      if(warned&&!preview)throw new InvalidDataException("Decoder warning");
      if(img.Width==0||img.Height==0||(long)img.Width*img.Height>160000000)throw new InvalidDataException();
      string captured=img.GetAttribute("exif:DateTimeOriginal")??img.GetAttribute("exif:DateTimeDigitized")??img.GetAttribute("dng:create.date");
      string camera=img.GetAttribute("exif:Model")??img.GetAttribute("dng:camera.model.name");
      double? lat=Coordinate(img,"Latitude"),lon=Coordinate(img,"Longitude");
      img.AutoOrient();
      if(img.GetColorProfile()!=null){
        try{img.TransformColorSpace(ColorProfiles.SRGB);}catch(MagickException){}
      }
      var meta=new {captured,camera,lat,lon,raw,preview,integrity=preview?"preview":"checked",width=img.Width,height=img.Height};
      if(small&&(img.Width>1536||img.Height>1536))img.Thumbnail(1536,1536);
      byte[] header=Encoding.UTF8.GetBytes(new JavaScriptSerializer().Serialize(meta));
      if(header.Length>4096)throw new InvalidDataException();
      img.Strip();
      img.Quality=94;
      byte[] result=img.ToByteArray(MagickFormat.Jpeg);
      {
        writer.Write(header.Length);writer.Write(header);writer.Write(result.Length);writer.Write(result);
      }
    }
  }
  static int Main(string[] args){
    try{
      CultureInfo.CurrentCulture=CultureInfo.InvariantCulture;
      ResourceLimits.Width=26000;ResourceLimits.Height=26000;
      ResourceLimits.ListLength=128;ResourceLimits.Disk=0;ResourceLimits.Memory=1536UL*1024*1024;
      using(var reader=new BinaryReader(Console.OpenStandardInput()))
      using(writer=new BinaryWriter(Console.OpenStandardOutput())){
       for(int k=0;k<48;k++){
        int size=reader.ReadInt32();
        if(size<16||size>200*1024*1024)return 2;
        bool raw=reader.ReadBoolean();
        small=reader.ReadBoolean();
        byte[] bytes=reader.ReadBytes(size);
        if(bytes.Length!=size)return 2;
        try{
          if(!ContainerIntegrity.Complete(bytes,raw))throw new InvalidDataException("Unverified photo container");
          Render(bytes,raw,false);
        }
        catch(Exception e) when(raw && (e is InvalidDataException || e is MagickException)){
          try{Render(bytes,true,true);}
          catch(Exception inner) when(inner is InvalidDataException || inner is MagickException){
            Render(FindJpeg(bytes),true,true,true);
          }
        }
        writer.Flush();
       }
      }
      return 0;
    }catch(EndOfStreamException){return 0;}catch(Exception e){Console.Error.WriteLine(e.Message);return 1;}
  }
}
