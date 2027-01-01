package app.shizhen.lan;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import java.io.IOException;
import java.util.*;
import org.json.*;
import static app.shizhen.lan.GalleryStore.*;

// A separate instrumentation database exercises the actual SQLite merge
// and offline edit queue. No network or access to the user's photo library.
final class JourneyCheck {
    static final String KEY="trip-qa";
    static final String A=token('a'), B=token('b'), OLD=token('o'), NEW=token('n');
    static String token(char c){
        char[] value=new char[43];
        Arrays.fill(value,c);
        return new String(value);
    }
    final GalleryStore store;
    final List<String> failures=new ArrayList<>();
    JourneyCheck(GalleryStore db){store=db;}
    void expect(boolean ok,String message){if(!ok)failures.add(message);}
    void sync(String cluster,Boolean canPin,boolean stalePin)throws Exception{
        Journey.begin(store.db());
        store.begin();
        for(int slot=0;slot<2;slot++){
            String ref=slot==0?A:B;
            JSONObject row=new JSONObject().put("key",ref).put("group",1).put("cluster",cluster)
                .put("reason",slot==0?3:0).put("f",0).put("fv",0).put("pv",4)
                .put("p",(slot==1)==stalePin?1:0);
            if(canPin!=null)row.put("canPin",slot==0||canPin);
            Journey.stage(store.db(),row,slot);
            store.stage(ref,"v1","2025081710350"+slot,1,"JPG");
        }
        store.publish(KEY,"QA");
    }
    Album album(){
        for(Album a:store.albums())if(a.key.equals(KEY))return a;
        throw new AssertionError("trip album missing");
    }
    Photo photo(String ref){
        for(Photo p:store.page(KEY,0,0,false))if(ref.equals(p.ref))return p;
        throw new AssertionError("photo missing");
    }
    void primary(String label){
        List<Photo> picks=store.page(KEY,0,1,false);
        List<Photo> covers=store.page(KEY,0,2,false);
        expect(picks.size()==1&&A.equals(picks.get(0).ref),label+" replaced pick");
        expect(covers.size()==1&&A.equals(covers.get(0).ref),label+" replaced cover");
    }
    void reset(){
        store.db().execSQL("DELETE FROM edits WHERE album=?",new Object[]{KEY});
    }
    void exercise()throws Exception{
        try(SQLiteDatabase v2=SQLiteDatabase.create(null)){
            v2.execSQL(GalleryStore.PHOTOS);
            v2.execSQL("ALTER TABLE photos ADD COLUMN p INTEGER NOT NULL DEFAULT 0");
            v2.execSQL("INSERT INTO photos(album,ref,version,stamp,p) VALUES('legacy','a','v1','20240101120000',1)");
            store.onUpgrade(v2,2,3);
            expect(Journey.number(v2,"SELECT COUNT(*) FROM photos WHERE album=? AND p=1 AND pinBlocked=0","legacy")==1,
                "migration changed a legacy pin");
        }
        sync(OLD,null,false);
        Photo stale=photo(B);
        expect(stale.canPin,"legacy snapshot blocked");
        sync(OLD,false,false);
        expect(!Journey.edit(store,album(),stale,true),"stale tap accepted");
        expect(!Journey.edit(store,album(),photo(B),true),"preview pin accepted");
        primary("preview");
        expect(album().pending==0,"queued preview pin");
        reset();
        sync(OLD,false,true);
        primary("old invalid pin");
        sync(OLD,true,false);
        Journey.edit(store,album(),photo(B),true);
        Journey.edit(store,album(),photo(B),false);
        expect(photo(B).pick&&photo(B).favorite&&album().pending==2,"offline edits");
        sync(NEW,true,false);
        primary("regrouped offline edit");
        expect(photo(B).favorite&&album().pending==2,"lost regrouped edits");
        List<String> messages=new ArrayList<>();
        Journey.Edit conflict=Journey.send(store,msg->{
            messages.add(msg);
            return "{\"ok\":true,\"rev\":5}";
        },KEY,()->{});
        expect(messages.equals(Collections.singletonList("EDIT 1 F 0 1")),"favorite blocked by regrouping");
        expect(conflict!=null&&conflict.regrouped()&&album().pending==1,"lost regrouping conflict");
        sync(OLD,false,false);
        primary("downgraded offline edit");
        expect(!photo(B).canPin&&album().pending==1,"lost downgraded edit");
        conflict=Journey.send(store,msg->{throw new AssertionError("sent blocked edit");},KEY,()->{});
        expect(conflict!=null&&conflict.blocked,"missing restriction");
        sync(OLD,null,false);
        expect(!photo(B).canPin,"old peer bypassed known restriction");
        sync(OLD,true,false);
        Journey.send(store,msg->{
            messages.add(msg);
            return "{\"ok\":false,\"blocked\":true,\"rev\":6,\"selected\":0}";
        },KEY,()->{});
        expect(messages.size()==2&&messages.get(1).equals("EDIT 1 P 4 1"),"lost original version");
        primary("late server rejection");
        expect(!photo(B).canPin&&album().pending==1,"rejection lost queue");
        sync(OLD,true,false);
        expect(photo(B).canPin&&photo(B).pick,"verified again");
        try{
            Journey.send(store,msg->{throw new IOException("offline");},KEY,()->{});
            failures.add("missing disconnect");
        }catch(IOException expected){}
        expect(album().pending==1,"disconnect lost edit");
        expect(Journey.send(store,msg->"{\"ok\":true,\"rev\":7}",KEY,()->{})==null&&album().pending==0,
            "reconnect did not acknowledge");
        JSONArray delta=new JSONArray().put(new JSONObject().put("slot",1).put("f",1).put("fv",9)
            .put("p",1).put("pv",8).put("canPin",false));
        Journey.changes(store,KEY,delta);
        primary("downgraded delta");
        expect(!photo(B).canPin&&photo(B).favorite,"delta lost favorite");
        try{
            Journey.changes(store,KEY,new JSONArray().put(delta.getJSONObject(0).put("canPin","true")));
            failures.add("accepted invalid flag");
        }catch(IOException expected){}
        sync(OLD,false,false);
        if(!failures.isEmpty())throw new AssertionError(failures.toString());
    }
    static void detail(GestureTest test)throws Exception{
        Gallery gallery=test.gallery;
        test.main(()->{gallery.open(KEY,0);return null;});
        gallery.worker.submit(()->{}).get();
        test.waitForIdleSync();
        test.main(()->{gallery.detail(0);return null;});
        for(int i=0;i<3;i++){
            gallery.worker.submit(()->{}).get();
            test.waitForIdleSync();
        }
        test.main(()->{
            test.expect(gallery.recommendation.getText().toString().contains("核验原片"),"missing preview explanation");
            test.expect(gallery.actions.getChildCount()==2,"blocked pin control");
            gallery.actions.getChildAt(0).performClick();
            return null;
        });
        gallery.worker.submit(()->{}).get();
        test.waitForIdleSync();
        Photo preview=gallery.worker.submit(()->gallery.item(gallery.epoch,KEY,0)).get();
        test.expect(B.equals(preview.ref)&&preview.favorite&&!preview.pick,"preview favorite in UI");
    }
    static void run(Context context)throws Exception{
        try(GalleryStore store=new GalleryStore(context)){new JourneyCheck(store).exercise();}
    }
}
