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
    readonly List<string> requests = new List<string>();
    string[] Row(string id, int sample, char digest) {
        var src = new {id, name=id+".jpg", size=128, sample, time=1700000000000L};
        var meta = new {hash=new string(digest,64), faces=new object[0], width=1024, height=768, sharp=18};
        return new[]{json.Serialize(src),json.Serialize(meta),"qa","QA",marks[id],"0","0","0","0","2"};
    }
    // The built-in sample album has fixed group boundaries. Synthetic EXIF
    // times exercise real regrouping without accessing any user photos.
    string[] SceneRow(string id, int minutes, bool preview=false) {
        var morning = new System.DateTime(2025,6,16,9,0,0,System.DateTimeKind.Local);
        long time = (long)(morning.ToUniversalTime()-new System.DateTime(1970,1,1)).TotalMilliseconds+minutes*60000L;
        var src = new {id, name=id+".jpg", size=128, time, modified=time+172800000L};
        var meta = new {hash=new string(id[0],64), preview, exif=true, loc=new[]{30,120},
            faces=new object[0], width=1024, height=768, sharp=18};
        return new[]{json.Serialize(src),json.Serialize(meta),"sc","Scenes","","0","0","0","0",preview?"1":"2"};
    }
    public void Handle(CoreWebView2 web, string message) {
        var m = json.Deserialize<Dictionary<string,string>>(message);
        if(m["cmd"]!="db")return;
        object result = null;
        string error = null;
        switch(m["op"]) {
            case "info":
                result = new {legacy=true, stats=new[]{0,0}, albums=new[]{new[]{"qa","QA","3"},new[]{"sc","Scenes","4"}}};
                break;
            case "list":
                result = m["key"]=="sc"
                    ? new[]{SceneRow("d",0),SceneRow("e",90),SceneRow("aa",95,true),SceneRow("f",1440)}
                    : new[]{Row("a",5,'a'), Row("b",5,'a'), Row("c",9,'b')};
                break;
            case "homeInfo": result = new {active=false,paired=false,paused=false}; break;
            case "nets": result = new[]{new {ip="127.0.0.1",label="QA"}}; break;
            case "qaRequests": result=requests.ToArray(); break;
            case "storyEdit":
                bool first=m["id"]=="d";
                if(m["field"]!="P"||m["value"]!="1"||m["rev"]!="0"||m["members"]!=(first?"d,e,aa":"e,aa"))
                    throw new System.Exception("incorrect scene pin request "+m["members"]+" rev "+m["rev"]);
                result=new {ok=true, field="P",value="1",id=m["id"],rev=first?1:2,
                    members=m["members"].Split(','),pinVersions=first?new[]{1,0,0}:new[]{2,0}};
                break;
            case "qaInvalid":
                web.PostWebMessageAsJson(json.Serialize(new {type="sourceChanged",id=m["id"],digest=new string(m["id"][0],64)}));
                break;
            case "qaSwap":
                foreach(string item in new[]{"a","b"}){
                    marks[item]=item=="a"?"reject":"keep";
                    web.PostWebMessageAsJson(json.Serialize(new {type="sync",action="remote",id=item,mark=marks[item]}));
                }
                break;
            case "copyOriginals":case "share":case "gallery":case "restorePhone":
                // Capture exactly the IDs the page would send. No copying,
                // network listener, authorization code or filesystem dialogs.
                requests.Add(m["op"]+"="+m["ids"]);
                error="QA recorded";
                break;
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
