package app.shizhen.lan;

import android.app.*;
import android.content.Intent;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.*;
import android.widget.*;
import java.util.concurrent.FutureTask;
import java.util.concurrent.Callable;

// This APK uses its own application ID and DB. No storage or LAN permission.
public final class GestureTest extends Instrumentation {
    Review ui;
    Gallery gallery;
    long down;
    final StringBuilder failures=new StringBuilder();
    boolean prepare;
    @Override public void onCreate(Bundle args){
        super.onCreate(args);
        prepare=args!=null&&"prepare".equals(args.getString("directory"));
        start();
    }
    <T> T main(Callable<T> body)throws Exception{
        FutureTask<T> task=new FutureTask<>(body);
        runOnMainSync(task);
        return task.get();
    }
    void expect(boolean pass,String message){
        if(!pass)failures.append(message).append(" | ");
    }
    @Override public void onStart(){
        Bundle result=new Bundle();
        try{
            if(prepare){
                DirectoryCheck.prepare(getTargetContext());
                result.putString("stream","PASS | directory interrupted at row 300");
                finish(Activity.RESULT_OK,result);
                return;
            }
            DirectoryCheck.verify(getTargetContext());
            DirectoryCheck.checkBackupSource(getTargetContext());
            DirectoryCheck.gallery(getTargetContext());
            JourneyCheck.run(getTargetContext());
            ui=(Review)startActivitySync(new Intent().setClassName(getTargetContext(),Review.class.getName())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            ReviewCheck.run(this);
            main(()->{
                ui.getSharedPreferences("gallery_layout",0).edit().putInt("grid",4).apply();
                gallery=ui.gallery=new Gallery(ui);
                return null;
            });
            gallery.db.begin();
            for(int i=0;i<480;i++)gallery.db.stage("test"+i,"1","20250502110000",1,"JPG");
            gallery.db.publish("test","Test");
            main(()->{gallery.open("test",0);return null;});
            for(int i=0;i<120&&!main(()->gallery.list!=null&&gallery.list.getChildCount()>3);i++)SystemClock.sleep(50);
            waitForIdleSync();
            gridCheck();
            detailCheck();
            editCheck();
            refreshCheck();
            JourneyCheck.detail(this);
            if(failures.length()>0)throw new AssertionError(failures.toString());
            BackupQueueCheck.run(getTargetContext());
            try{WantedCheck.run(this);}catch(AssertionError e){expect(false,e.getMessage());}
            try{RestoreCheck.run(getTargetContext());}catch(AssertionError e){expect(false,e.getMessage());}
            if(failures.length()>0)throw new AssertionError(failures.toString());
            result.putString("stream","PASS | Android grid, gestures, cache, favorites, local read failures, backup retries, directory rollback on restart, incomplete listings, refresh impact, rollback and both dialog choices\nPASS | Android review page boundaries, status refresh, delayed acknowledgements and disconnect\nPASS | Android restore directory checks, duplicate verification, interrupted publish and backup isolation\nPASS | Android travel pins, preview UI, offline conflicts, independent favorites, downgrade and reconnect\nPASS | Android travel identity, tile invalidation, stale taps, offline edits, RAW and restore requests\nPASS | Android idle backup sample, same-size replacement, local read failure, restart, limits and explicit repair\nPASS | Android restore request pages, stale and canceled withdrawals, progress isolation, single resume and locked candidates");
            finish(Activity.RESULT_OK,result);
        }catch(Throwable ex){
            result.putString("stream","FAIL | "+android.util.Log.getStackTraceString(ex));
            finish(Activity.RESULT_CANCELED,result);
        }
    }
    void chooseRefresh(String source,int button)throws Exception{
        GalleryStore.Refresh plan=gallery.worker.submit(()->DirectoryCheck.scan(gallery.db,ui,source)).get();
        AlertDialog prompt=main(()->gallery.confirmRefresh(gallery.epoch,plan));
        waitForIdleSync();
        main(()->{
            TextView msg=prompt.findViewById(android.R.id.message);
            expect(msg!=null&&msg.getText().toString().contains("1 个收藏")&&
                msg.getText().toString().contains(plan.missing+" 张未找到"),"missing impact in dialog");
            prompt.getButton(button).performClick();
            return null;
        });
        // Button callbacks post database work, then the album is opened asynchronously.
        for(int i=0;i<3;i++){
            waitForIdleSync();
            gallery.worker.submit(()->{}).get();
        }
        waitForIdleSync();
    }
    void refreshCheck()throws Exception{
        String key=DirectoryCheck.KEY;
        long last=gallery.worker.submit(()->gallery.db.page(key,0,3,false).get(0).id).get();
        chooseRefresh("empty",AlertDialog.BUTTON_NEGATIVE);
        gallery.worker.submit(()->DirectoryCheck.retained(gallery.db,last,"keep button")).get();
        expect(main(()->gallery.library),"keep button failed to return to library");
        chooseRefresh("shrunk",AlertDialog.BUTTON_POSITIVE);
        expect(gallery.worker.submit(()->DirectoryCheck.count(gallery.db,key)==300&&
            !gallery.db.cached(last)&&gallery.db.page(key,0,3,false).isEmpty()&&
            DirectoryCheck.count(gallery.db,"test")==480).get(),"apply button changed wrong records");
        expect(main(()->gallery.visible==300&&key.equals(gallery.album.key)),"updated timeline not shown");
    }
    // Dispatch genuine multi-pointer MotionEvents to the app's view tree.
    void touch(View v,int action,int count,float x,float y,float half)throws Exception{
        long now=SystemClock.uptimeMillis();
        if(action==MotionEvent.ACTION_DOWN)down=now;
        MotionEvent.PointerProperties[] properties=new MotionEvent.PointerProperties[count];
        MotionEvent.PointerCoords[] coords=new MotionEvent.PointerCoords[count];
        for(int i=0;i<count;i++){
            properties[i]=new MotionEvent.PointerProperties();
            properties[i].id=i;properties[i].toolType=MotionEvent.TOOL_TYPE_FINGER;
            coords[i]=new MotionEvent.PointerCoords();
            coords[i].pressure=1;coords[i].x=x;coords[i].y=y+(i==0?-half:half);
        }
        MotionEvent e=MotionEvent.obtain(down,now,action,count,properties,coords,0,0,1,1,0,0,InputDevice.SOURCE_TOUCHSCREEN,0);
        try{main(()->v.dispatchTouchEvent(e));}finally{e.recycle();}
        SystemClock.sleep(16);
    }
    void spread(View v,float x,float y,float radius)throws Exception{
        touch(v,MotionEvent.ACTION_DOWN,1,x,y,20);
        touch(v,MotionEvent.ACTION_POINTER_DOWN|256,2,x,y,20);
        for(int i=1;i<=12;i++)
            touch(v,MotionEvent.ACTION_MOVE,2,x,y,20+(radius-20)*i/12);
    }
    void lift(View v,float x,float y,float radius)throws Exception{
        touch(v,MotionEvent.ACTION_POINTER_UP|256,2,x,y,radius);
        touch(v,MotionEvent.ACTION_UP,1,x,y,radius);
        SystemClock.sleep(120);
        waitForIdleSync();
    }
    void gridCheck()throws Exception{
        ListView grid=main(()->gallery.list);
        int w=main(grid::getWidth);
        float x=w*0.84f;
        float y=main(()->grid.getChildAt(2).getTop()+grid.getChildAt(2).getHeight()*0.65f);
        float radius=Math.min(y-5,w*0.40f);
        spread(grid,x,y,radius);
        lift(grid,x,y,radius);
        main(()->{
            expect(gallery.columns==3&&gallery.selected<0,"columns="+gallery.columns+" selection="+gallery.selected);
            expect(ui.getSharedPreferences("gallery_layout",0).getInt("grid",0)==3,"grid preference not saved");
            // Photo 8 was under the fingers. It moves from row 2 to row 3.
            ListView next=gallery.list;
            int row=next.pointToPosition(5,Math.round(y));
            expect(row==3,"photo 8 moved away from pinch, got row "+row);
            View line=next.getChildAt(row-next.getFirstVisiblePosition());
            if(line!=null)expect(Math.abs((y-line.getTop())/line.getHeight()-.65f)<.04f,"row focal offset changed");
            return null;
        });
    }
    void detailCheck()throws Exception{
        main(()->{gallery.detail(17);return null;});
        waitForIdleSync();
        FrameLayout box=main(()->(FrameLayout)ui.root.getChildAt(2));
        ImageView photo=main(()->(ImageView)box.getChildAt(1));
        float x=main(()->box.getWidth()/2f),y=main(()->box.getHeight()/2f);
        float radius=Math.min(x,y)*.68f;
        main(()->{gallery.zoomAt(photo,2,x,y);return null;});
        touch(box,MotionEvent.ACTION_DOWN,1,x,y,radius);
        touch(box,MotionEvent.ACTION_POINTER_DOWN|256,2,x,y,radius);
        for(int i=1;i<=6;i++)touch(box,MotionEvent.ACTION_MOVE,2,x+i*9,y,radius);
        float parallel=main(photo::getTranslationX);
        expect(Math.abs(parallel-54)<3,"same-span pan moved "+parallel+" instead of 54");
        lift(box,x+54,y,radius);
        main(()->{gallery.zoomAt(photo,1,x,y);gallery.zoomAt(photo,2,x,y);return null;});
        spread(box,x,y,radius);
        float initial=main(photo::getTranslationX);
        for(int i=1;i<=6;i++)touch(box,MotionEvent.ACTION_MOVE,2,x+i*9,y,radius);
        float moved=main(photo::getTranslationX)-initial;
        expect(Math.abs(moved-54)<3,"two-finger pan moved "+moved+" instead of 54");
        lift(box,x+54,y,radius);
        expect(main(()->gallery.selected==17),"pinch switched photo");
        // Simulate lifting one finger and moving the other quickly at 1x.
        main(()->{gallery.zoomAt(photo,1,x,y);return null;});
        touch(box,MotionEvent.ACTION_DOWN,1,x,y,45);
        touch(box,MotionEvent.ACTION_POINTER_DOWN|256,2,x,y,45);
        touch(box,MotionEvent.ACTION_POINTER_UP|256,2,x,y,45);
        touch(box,MotionEvent.ACTION_MOVE,1,x*.55f,y,45);
        touch(box,MotionEvent.ACTION_UP,1,x*.15f,y,45);
        expect(main(()->gallery.selected==17),"residual touch switched photo");
        Object previous=gallery.worker.submit(()->gallery.item(gallery.epoch,"test",17)).get();
        main(()->{gallery.detail(18);return null;});
        Object next=gallery.worker.submit(()->gallery.item(gallery.epoch,"test",17)).get();
        expect(previous==next,"same timeline page was fetched twice");
    }
    void editCheck()throws Exception{
        GalleryStore.Photo before=gallery.worker.submit(()->gallery.item(gallery.epoch,"test",18)).get();
        expect(!before.favorite,"initial fixture already favorited");
        main(()->{gallery.change(before,false,18);return null;});
        gallery.worker.submit(()->{}).get();
        waitForIdleSync();
        GalleryStore.Photo after=gallery.worker.submit(()->gallery.item(gallery.epoch,"test",18)).get();
        expect(after.favorite&&after.id==before.id&&after!=before,"favorite left a stale page");
        main(()->{gallery.open("test",3);return null;});
        gallery.worker.submit(()->{}).get();
        waitForIdleSync();
        GalleryStore.Photo only=gallery.worker.submit(()->gallery.item(gallery.epoch,"test",0)).get();
        expect(main(()->gallery.visible==1)&&only.id==before.id,"favorites reused all-photos page");
        main(()->{gallery.open("test",0);return null;});
        gallery.worker.submit(()->{}).get();
        waitForIdleSync();
        GalleryStore.Photo first=gallery.worker.submit(()->gallery.item(gallery.epoch,"test",0)).get();
        expect(main(()->gallery.visible==480)&&first.id!=only.id,"all-photos reused favorites page");
    }
}
