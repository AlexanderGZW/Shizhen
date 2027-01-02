package app.shizhen.lan;

import android.content.Context;
import android.app.AlertDialog;
import android.view.*;
import android.widget.TextView;
import java.io.FileOutputStream;
import java.util.*;
import org.json.JSONObject;
import static app.shizhen.lan.RestoreFiles.*;

final class WantedCheck {
    static String key(int n){return String.format(Locale.ROOT,"%043d",n);}
    static Item copy(int n,String hash)throws Exception{
        return new Item(new JSONObject().put("reference",key(n)).put("hash",hash)
            .put("name","same.jpg").put("size",128),n);
    }
    static void require(boolean ok,String why){if(!ok)throw new AssertionError(why);}
    static TextView find(View v,String text){
        if(v instanceof TextView&&((TextView)v).getText().toString().equals(text))return (TextView)v;
        if(v instanceof ViewGroup){
            ViewGroup group=(ViewGroup)v;
            for(int i=0;i<group.getChildCount();i++){
                TextView match=find(group.getChildAt(i),text);
                if(match!=null)return match;
            }
        }
        return null;
    }
    static void flush(GestureTest test)throws Exception{
        test.waitForIdleSync();
        RestoreCenter.lane.submit(()->{}).get();
        test.waitForIdleSync();
    }
    static void tap(GestureTest test,String text)throws Exception{
        test.main(()->{
            TextView button=find(test.ui.root,text);
            require(button!=null&&button.performClick(),"missing button "+text);
            return null;
        });
        flush(test);
    }
    static void run(GestureTest test)throws Exception{
        Context c=test.getTargetContext();
        flush(test);
        tap(test,"加入原片恢复清单   ＋");
        require(test.main(()->find(test.ui.root,"已加入恢复清单   ·   撤回")!=null),"gallery request action");
        RestoreCenter center=new RestoreCenter(test.ui,null);
        String hash=String.format(Locale.ROOT,"%064d",42);
        try(RestoreFiles files=new RestoreFiles(c)){
            require(files.wanted(JourneyCheck.B)!=null,"missing gallery request");
            files.discard();
            for(int i=0;i<35;i++)files.request(key(i),i<2?"same label":"trip-"+i);
            files.db.execSQL("UPDATE wanted SET updated=123456789");
            Requests first=new Requests(files,0),last=new Requests(files,999);
            Set<String> unique=new HashSet<>();
            for(Wanted w:first.entries)unique.add(w.ref);
            for(Wanted w:last.entries)unique.add(w.ref);
            require(first.entries.size()==20&&last.entries.size()==15&&last.page==1&&unique.size()==35,"incomplete pages");
            require(first.entries.get(0).ref.equals(key(34))&&last.entries.get(14).ref.equals(key(0)),"unstable ties");
            Wanted stale=files.wanted(key(4));
            files.request(key(4),stale.label);
            files.db.execSQL("UPDATE wanted SET updated=? WHERE ref=?",new Object[]{stale.updated,stale.ref});
            require(!files.withdraw(stale)&&files.wantedCount()==35,"stale dialog removed a new request");
            Item other=copy(44,hash),requested=copy(12,hash);
            files.save(requested,"paused","QA");
            files.spool.mkdirs();
            try(FileOutputStream out=new FileOutputStream(files.part(hash))){out.write(new byte[32]);}
            RestoreCenter.prepare(Arrays.asList(other,requested),files.keys(PENDING),
                files.keys("SELECT ref FROM wanted"),files.checkpoints());
            require(!other.selected&&requested.selected&&requested.saved==32,"duplicate automatic selection");
            RestoreCenter.selectPending(Collections.singletonList(other));
            require(other.selected&&requested.selected,"hidden explicit selection changed");
            RestoreCenter.selectPending(Arrays.asList(other,requested));
            require(!other.selected&&requested.selected,"pending button selected copy");
            Item same=copy(11,hash);
            RestoreCenter.prepare(Arrays.asList(requested,same,other),files.keys(PENDING),
                files.keys("SELECT ref FROM wanted"),files.checkpoints());
            require(requested.selected&&same.selected&&!other.selected,"lost explicit requests");
            Item third=copy(45,hash);
            RestoreCenter.prepare(Arrays.asList(other,third),files.keys(PENDING),Collections.emptySet(),files.checkpoints());
            require(other.selected&&!third.selected,"multiple implicit resumes");
            RestoreCenter.clearFinished(Arrays.asList(other,third),Collections.singleton(hash));
            RestoreCenter.selectPending(Arrays.asList(other,third));
            require(!other.selected&&!third.selected&&third.saved==0,"finished checkpoint reselected another path");
        }
        test.main(()->{test.ui.home("");test.ui.restore=center;center.history();return null;});
        flush(test);
        tap(test,"待授权清单 · 35");
        tap(test,"下一页");
        require(test.main(()->find(test.ui.root,"same label")!=null),"missing old request");
        for(int choice:new int[]{AlertDialog.BUTTON_NEGATIVE,AlertDialog.BUTTON_POSITIVE}){
            try(RestoreFiles files=new RestoreFiles(c)){
                Wanted item=files.wanted(key(0));
                AlertDialog dialog=test.main(()->RestoreCenter.confirmWithdraw(test.ui,item,()->center.requests(1)));
                test.waitForIdleSync();
                test.main(()->{dialog.getButton(choice).performClick();return null;});
                flush(test);
                boolean cancel=choice==AlertDialog.BUTTON_NEGATIVE;
                require(files.wantedCount()==(cancel?35:34)&&(files.wanted(key(0))!=null)==cancel,"wrong withdrawal");
                require(files.wanted(key(1))!=null&&files.keys(PENDING).contains(hash)&&files.part(hash).length()==32,
                    "unrelated request or resume lost");
            }
        }
        tap(test,"上一页");
        test.main(()->{center.back();return null;});
        flush(test);
        require(test.main(()->find(test.ui.root,"待授权清单 · 34")!=null),"history count stale");
        try(RestoreFiles files=new RestoreFiles(c)){files.discard();}
    }
}
