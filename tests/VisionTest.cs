using System;
using System.IO;
using System.Windows.Forms;
using Microsoft.Web.WebView2.Core;
using Microsoft.Web.WebView2.WinForms;

// A separate local origin and disposable profile. No application catalog,
// camera permissions, pairing or access to the user's photo folders.
class VisionTest : Form {
    readonly WebView2 view = new WebView2();
    readonly Timer timeout = new Timer { Interval=120000 };
    int result = 1;
    bool finished;
    [STAThread]
    static int Main() {
        using(var test = new VisionTest()) {
            Application.Run(test);
            return test.result;
        }
    }
    void Finish(string message) {
        if(finished)return;
        finished=true;
        timeout.Stop();
        Console.WriteLine(message);
        result=message.StartsWith("PASS | vision")?0:1;
        Close();
    }
    VisionTest() {
        Opacity=0; ShowInTaskbar=false;
        ClientSize=new System.Drawing.Size(1024,720);
        Controls.Add(view); view.Dock=DockStyle.Fill;
        timeout.Tick+=(s,e)=>Finish("FAIL | WebView2 inference timed out");
        Shown+=async (s,e)=>{
            timeout.Start();
            try{
                var options=new CoreWebView2EnvironmentOptions("--disable-background-networking --disable-component-update --disable-sync");
                string profile=Path.Combine(AppDomain.CurrentDomain.BaseDirectory,"profile");
                var environment=await CoreWebView2Environment.CreateAsync(null,profile,options);
                await view.EnsureCoreWebView2Async(environment);
                var web=view.CoreWebView2;
                var review=new ReviewBridge();
                web.SetVirtualHostNameToFolderMapping("vision.invalid",Path.GetFullPath("web"),CoreWebView2HostResourceAccessKind.DenyCors);
                web.WebMessageReceived+=(o,msg)=>{
                    if(msg.Source!="https://vision.invalid/index.html")return;
                    if(!msg.WebMessageAsJson.StartsWith("\"")){
                        try{review.Handle(web,msg.WebMessageAsJson);}
                        catch(Exception ex){Finish("FAIL | test catalog "+ex.Message);}
                        return;
                    }
                    string value=msg.TryGetWebMessageAsString();
                    BeginInvoke(new Action(()=>Finish(value)));
                };
                web.NavigationCompleted+=async (o,nav)=>{
                    if(!nav.IsSuccess){Finish("FAIL | local page did not load");return;}
                    try{await web.ExecuteScriptAsync(File.ReadAllText("tests/reviewUI.js")+"\n"+File.ReadAllText("tests/vision.js"));}
                    catch(Exception ex){Finish("FAIL | "+ex.Message);}
                };
                web.Navigate("https://vision.invalid/index.html");
            }catch(Exception ex){Finish("FAIL | "+ex.Message);}
        };
    }
}
