using System;
using System.Diagnostics;
using System.IO;
using System.IO.Compression;
using System.Linq;
using System.Reflection;
using System.Security.Cryptography;
using System.Text;
using System.Windows.Forms;
[assembly:AssemblyTitle("拾帧 · 本地智能选片")]
[assembly:AssemblyProduct("Shizhen")]
[assembly:AssemblyVersion("0.9.6.1")]
[assembly:AssemblyFileVersion("0.9.6.15")]
static class Starter {
  static string Quote(string a){
    int tail=a.Length-a.TrimEnd('\\').Length;
    return "\""+a.Replace("\"","\\\"")+new string('\\',tail)+"\"";
  }
  [STAThread] static void Main(string[] args){
    try {
      var root=Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),"Shizhen","Runtime");
      Directory.CreateDirectory(root);
      using(var pack=Assembly.GetExecutingAssembly().GetManifestResourceStream("assets.zip"))
      using(var sha=SHA256.Create()){
        string id=BitConverter.ToString(sha.ComputeHash(pack)).Replace("-","").Substring(0,24);
        string dest=Path.Combine(root,id);
        if(!Directory.Exists(dest)){
          var temp=Path.Combine(root,Guid.NewGuid().ToString("N"));
          Directory.CreateDirectory(temp);
          try{
            pack.Position=0;
            using(var arc=new ZipArchive(pack,ZipArchiveMode.Read))arc.ExtractToDirectory(temp);
            try{Directory.Move(temp,dest);}catch(IOException){if(!Directory.Exists(dest))throw;}
          }finally{
            if(Directory.Exists(temp))Directory.Delete(temp,true);
          }
        }
        string app=Path.Combine(dest,"Shizhen.exe");
        Environment.SetEnvironmentVariable("SHIZHEN_LAUNCHER",Application.ExecutablePath);
        Process.Start(new ProcessStartInfo(app,String.Join(" ",args.Select(Quote))){UseShellExecute=false,WorkingDirectory=dest});
      }
    }catch(Exception ex){MessageBox.Show("启动失败，请检查磁盘空间和文件完整性。\n"+ex.Message,"拾帧");}
  }
}
