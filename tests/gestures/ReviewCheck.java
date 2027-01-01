package app.shizhen.lan;

import android.graphics.Bitmap;
import android.util.Base64;
import android.view.View;
import android.view.ViewGroup;
import java.io.*;
import java.lang.reflect.Field;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import org.json.*;

// The instrumentation APK has no network permission. Supply framed replies
// on memory streams and run the real page parser, UI and mark commands.
final class ReviewCheck {
    final GestureTest test;
    final Review ui;
    final ByteArrayOutputStream requests=new ByteArrayOutputStream();
    ReviewCheck(GestureTest test){this.test=test;ui=test.ui;}
    static void run(GestureTest test)throws Exception{new ReviewCheck(test).exercise();}
    static void set(Link link,String field,Object value)throws Exception{
        Field f=Link.class.getDeclaredField(field);
        f.setAccessible(true);
        f.set(link,value);
    }
    void connect(String... frames)throws Exception{
        String placeholder=Base64.encodeToString(new byte[32],Base64.URL_SAFE|Base64.NO_WRAP|Base64.NO_PADDING);
        Link link=new Link("SZ5|192.168.0.1|1|"+placeholder+"|"+placeholder);
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        DataOutputStream wire=new DataOutputStream(bytes);
        for(String frame:frames){
            byte[] b=frame.getBytes(StandardCharsets.UTF_8);
            wire.writeInt(b.length);
            wire.write(b);
        }
        set(link,"socket",new Socket());
        set(link,"in",new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())));
        set(link,"out",new DataOutputStream(requests));
        test.main(()->{
            ui.disconnect();ui.foreground=false;
            ui.link=link;ui.linked=true;ui.start=ui.count=0;ui.total=13;ui.selected=-1;
            ui.load(true);
            return null;
        });
        settle();
    }
    static String page(int offset,int count,String mark)throws Exception{
        JSONArray items=new JSONArray();
        for(int i=0;i<count;i++){
            Bitmap image=Bitmap.createBitmap(3,3,Bitmap.Config.ARGB_8888);
            image.eraseColor(0xff008000+offset+i);
            ByteArrayOutputStream bytes=new ByteArrayOutputStream();
            image.compress(Bitmap.CompressFormat.PNG,100,bytes);
            image.recycle();
            items.put(new JSONObject().put("index",offset+i).put("mark",i==0?mark:"")
                .put("initial","keep").put("thumb",Base64.encodeToString(bytes.toByteArray(),Base64.NO_WRAP)));
        }
        return new JSONObject().put("items",items).toString();
    }
    void settle()throws Exception{
        ui.worker.submit(()->{}).get();
        test.waitForIdleSync();
    }
    void open(int i){
        ViewGroup grid=(ViewGroup)ui.root.getChildAt(2);
        ((ViewGroup)grid.getChildAt(i/3)).getChildAt(i%3).performClick();
    }
    void commands(String... expected)throws Exception{
        DataInputStream in=new DataInputStream(new ByteArrayInputStream(requests.toByteArray()));
        for(String command:expected){
            byte[] message=new byte[in.readInt()];
            in.readFully(message);
            test.expect(command.equals(new String(message,StandardCharsets.US_ASCII)),"wrong command "+command);
        }
        test.expect(in.available()==0,"unexpected command");
        requests.reset();
    }
    void exercise()throws Exception{
        String first=page(0,12,""),last=page(12,1,"");
        connect(first,last,first,"{\"ok\":true,\"mark\":\"reject\"}");
        test.main(()->{
            open(11);
            ui.move(1);
            ui.onBackPressed();
            test.expect(ui.start==0&&ui.count==12&&ui.selected==-1,
                "in flight grid shows "+(ui.start+1)+".."+(ui.start+ui.count)+" of "+ui.total);
            return null;
        });
        settle();
        test.main(()->{
            test.expect(ui.start==12&&ui.count==1&&ui.selected==-1&&ui.thumbs[0].getPixel(0,0)==0xff00800c,
                "wrong last page");
            test.expect(ui.thumbs[1]==null&&ui.marks[1]==null,"short last page retained first page");
            open(0);
            ui.move(-1);
            ((ViewGroup)ui.root.getChildAt(0)).getChildAt(1).performClick();
            test.expect(ui.start==12&&ui.selected==-1,"toolbar back changed offset before reply");
            return null;
        });
        settle();
        View reject=test.main(()->{
            open(0);
            View button=((ViewGroup)ui.root.getChildAt(4)).getChildAt(2);
            button.performClick();
            ui.onBackPressed();
            open(1);
            return button;
        });
        settle();
        test.main(()->{
            String shown=ui.connection.getText().toString();
            test.expect(ui.selected==1&&"reject".equals(ui.marks[0])&&shown.contains("已入选"),
                "ack for 1 replaced 2: "+shown);
            reject.performClick();
            test.expect(!ui.busy,"obsolete action marked another photo");
            return null;
        });
        commands("P 0","P 12","P 0","M 0 - reject");
        connect(first,last,page(12,1,"review"),"{\"ok\":true,\"mark\":\"\"}",first);
        test.main(()->{open(11);ui.move(1);return null;});
        settle();
        test.main(()->{
            test.expect(ui.selected==0&&ui.start==12&&ui.header.getText().toString().equals("13 / 13"),"13 not selected");
            ui.load(false);
            return null;
        });
        settle();
        test.main(()->{
            test.expect("review".equals(ui.status(0))&&ui.thumbs[0].getPixel(0,0)==0xff00800c,"poll lost image");
            ui.root.getChildAt(5).performClick();
            return null;
        });
        settle();
        test.main(()->{
            test.expect(ui.connection.getText().toString().contains("初筛")&&"keep".equals(ui.status(0)),"reset");
            ui.move(-1);
            return null;
        });
        settle();
        test.main(()->{
            test.expect(ui.selected==11&&ui.start==0&&ui.thumbs[11].getPixel(0,0)==0xff00800b,"12 not restored");
            return null;
        });
        commands("P 0","P 12","S 12","M 12 review -","P 0");
        for(String invalid:new String[]{page(0,11,"reject"),page(0,12,"other"),
                first.replace("\"keep\"","\"reject\""),first.replace("\"index\":1,","\"index\":0,")}){
            connect(first,invalid);
            test.main(()->{ui.load(false);return null;});
            settle();
            test.main(()->{
                test.expect(!ui.linked&&ui.count==12&&"".equals(ui.marks[0])&&"keep".equals(ui.initial[0]),
                    "published incomplete or inconsistent status page");
                return null;
            });
            commands("P 0","S 0");
        }
        connect(first,last,page(0,11,"reject"));
        test.main(()->{open(11);ui.move(1);return null;});
        settle();
        test.main(()->{ui.move(-1);return null;});
        settle();
        test.main(()->{
            test.expect(!ui.linked&&ui.start==12&&ui.count==1&&ui.selected==0,"published short page of thumbnails");
            return null;
        });
        commands("P 0","P 12","P 0");
        connect(first,last);
        test.main(()->{open(11);ui.move(1);ui.home("");return null;});
        settle();
        test.main(()->{
            test.expect(!ui.linked&&ui.link==null&&ui.thumbs[0]==null&&ui.header.getText().toString().contains("手机选片"),
                "late reply replaced home screen");
            ui.foreground=true;
            return null;
        });
        if(test.failures.length()!=0)throw new AssertionError(test.failures.toString());
    }
}
