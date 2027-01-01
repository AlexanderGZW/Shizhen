using System.Collections.Generic;
using System.Web.Script.Serialization;
using Microsoft.Web.WebView2.Core;

// Deterministic catalog responses for the real WebView UI. The first edit of
// A loses to a phone edit while the independent edit of C is still undoable.
sealed class ReviewBridge {
    readonly JavaScriptSerializer json = new JavaScriptSerializer();
    readonly Dictionary<string,string> marks = new Dictionary<string,string> {
        {"a",""}, {"b",""}, {"c",""}
    };
    bool conflict = true;
    string[] Row(string id, int sample, char digest) {
        var src = new {id, name=id+".jpg", size=128, sample, time=1700000000000L};
        var meta = new {hash=new string(digest,64), faces=new object[0], width=1024, height=768, sharp=18};
        return new[]{json.Serialize(src),json.Serialize(meta),"qa","QA",marks[id],"0","0","0","0","2"};
    }
    public void Handle(CoreWebView2 web, string message) {
        var m = json.Deserialize<Dictionary<string,string>>(message);
        if(m["cmd"]!="db")return;
        object result = null;
        string error = null;
        switch(m["op"]) {
            case "info":
                result = new {legacy=true, stats=new[]{0,0}, albums=new[]{new[]{"qa","QA","3"}}};
                break;
            case "list":
                result = new[]{Row("a",5,'a'), Row("b",5,'a'), Row("c",9,'b')};
                break;
            case "homeInfo": result = new {active=false,paired=false,paused=false}; break;
            case "markOf": result = marks[m["id"]]; break;
            case "mark":
                string id=m["id"];
                if(id=="a" && conflict) {
                    conflict=false;
                    marks[id]="reject";
                    web.PostWebMessageAsJson(json.Serialize(new {type="sync",action="remote",id,mark=marks[id]}));
                }
                if(m["before"]!=marks[id])error="simulated phone conflict";
                else marks[id]=m["value"];
                break;
            default: throw new System.InvalidOperationException(m["op"]);
        }
        web.PostWebMessageAsJson(json.Serialize(new {type="db",seq=m["seq"],result,error}));
    }
}
