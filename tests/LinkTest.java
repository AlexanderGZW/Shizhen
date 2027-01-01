package app.shizhen.lan;
import java.io.*;
import java.util.*;
public class LinkTest{
  static String open(String name,byte[] b)throws Exception{
    byte[] hash=java.security.MessageDigest.getInstance("SHA-256").digest(b);
    StringBuilder text=new StringBuilder();
    for(byte x:hash)text.append(String.format("%02x",x));
    return "OPEN "+text+" "+b.length+" 1500000000000 "+Base64.getEncoder().encodeToString(name.getBytes("UTF-8"));
  }
  static void upload(String code)throws Exception{
    Link sender=new Link(code);
    verify(sender.connect().contains("\"protocol\":6"));
    byte[] b=new byte[524288+123];new Random(41).nextBytes(b);
    b[0]=(byte)255;b[1]=(byte)216;b[2]=(byte)255;
    String cmd=open("同名.jpg",b);
    verify(sender.call(open("../escape.jpg",b)).contains("type"));
    verify(sender.call(open("file.exe",b)).contains("type"));
    // A local read failure can leave a file open. The next healthy file
    // must be accepted on the same connection without losing this prefix.
    verify(sender.call(open("同名.jpg",Arrays.copyOf(b,321))).contains("\"offset\":0"));
    verify(sender.send("BLOCK 0 16",b,16).contains("\"offset\":16"));
    verify(sender.call(cmd).contains("\"offset\":0"));
    verify(sender.send("BLOCK 0 524288",b,524288).contains("\"offset\":524288"));
    sender.disconnect();Thread.sleep(500);sender.connect();
    verify(sender.call(cmd).contains("\"offset\":524288"));
    verify(sender.send("BLOCK 524288 123",Arrays.copyOfRange(b,524288,b.length),123).contains("ok"));
    verify(sender.call("SEAL").contains("saved"));
    verify(sender.call(open("renamed.jpg",b)).contains("duplicate"));
    b=Arrays.copyOfRange(b,0,321);
    cmd=open("同名.jpg",b);
    verify(sender.call(cmd).contains("\"offset\":16"));
    b[30]^=1;
    verify(sender.send("BLOCK 16 305",Arrays.copyOfRange(b,16,321),305).contains("ok"));
    verify(sender.call("SEAL").contains("hash"));
    b[30]^=1;
    verify(sender.call(cmd).contains("\"offset\":0"));
    verify(sender.send("BLOCK 0 321",b,321).contains("ok"));
    verify(sender.call("SEAL").contains("saved"));
    verify(sender.call("DONE").contains("\"saved\":2"));
    sender.close();
    System.out.println("received");
  }
  static void verify(boolean result)throws IOException{if(!result)throw new IOException("protocol mismatch");}
  static void deny(String code)throws Exception{
    Link invalid=new Link(code);boolean denied=false;
    try{invalid.connect();}catch(IOException e){denied=true;}finally{invalid.close();}
    verify(denied);
  }
  static void protectedTrip(Link trip,Scanner input)throws Exception{
    long rev=Long.parseLong(input.nextLine());
    String rows=trip.call("MOMENTS 0");
    // Use exactly the legacy edit command, without relying on new UI checks.
    for(int slot:new int[]{1,2})for(int val:new int[]{1,0}){
      String answer=trip.call("EDIT "+slot+" P "+rev+" "+val);
      if(answer.contains("\"ok\":true")){
        System.out.println("accepted restricted EDIT "+slot+" P "+val);
        return;
      }
      verify(answer.contains("\"ok\":false")&&answer.contains("\"blocked\":true")
        &&answer.contains("\"rev\":"+rev)&&answer.contains("\"selected\":0"));
    }
    String[] initial=rows.split("\\},\\{");
    verify(initial.length==4&&initial[0].contains("\"canPin\":true")&&initial[0].contains("\"p\":\"1\""));
    for(int i:new int[]{1,2})verify(initial[i].contains("\"canPin\":false")&&initial[i].contains("\"p\":\"0\"")
      &&initial[i].contains("\"reason\":0"));
    verify(initial[3].contains("\"canPin\":true")&&initial[3].contains("\"reason\":0"));
    verify(!rows.contains("abc123")&&!rows.contains("partial15")&&!rows.contains("preview15"));
    verify(trip.call("CHANGES "+rev).contains("\"items\":[]"));
    System.out.println("blocked");
    verify(input.nextLine().equals("suspended"));
    verify(trip.call("EDIT 3 P 0 1").contains("\"blocked\":true"));
    for(int i:new int[]{1,2})verify(trip.call("EDIT "+i+" F 0 1").contains("\"ok\":true"));
    trip.disconnect();
    trip.connect();
    String delta=trip.call("CHANGES "+rev);
    verify(delta.contains("\"slot\":1")&&delta.contains("\"slot\":2")&&!delta.contains("\"p\":\"1\"")
      &&delta.contains("\"canPin\":false")&&!delta.contains("\"canPin\":true"));
    String[] again=trip.call("MOMENTS 0").split("\\},\\{");
    verify(again.length==4&&again[0].contains("\"p\":\"1\"")&&again[2].contains("\"f\":\"1\"")&&again[2].contains("\"p\":\"0\""));
    verify(again[3].contains("\"canPin\":false"));
    trip.call("CLOSE");trip.close();System.out.println("protected");
  }
  public static void main(String[] args)throws Exception{
    Scanner input=new Scanner(System.in);
    String code=input.nextLine();String[] fields=code.split("\\|");
    if(code.equals("identity16")){
      // Relay the three authorized responses to the in-process assertions.
      for(int protocol=9;protocol<=11;protocol++){
        Link link=new Link(input.nextLine());
        try{
          String hello=link.connect();
          verify(hello.contains("\"protocol\":"+protocol));
          if(protocol!=11)System.out.println(hello);
          if(protocol==10)System.out.println(link.call("MOMENTS 0"));
          if(protocol==11)System.out.println(link.call("LIST 0"));
          link.call("CLOSE");
        }finally{link.close();}
      }
      return;
    }
    if(!code.startsWith("SZ11|"))deny("SZ11"+code.substring(code.indexOf('|')));
    if(code.startsWith("SZ11|")){
      deny(code.replace("SZ11|","SZ10|"));
      Link r=new Link(code);
      verify(r.connect().contains("\"protocol\":11"));
      String list=r.call("LIST 0");
      verify(list.contains("recovery.jpg")&&!list.contains("ShizhenSync-")&&!list.contains("privatePhoto"));
      deny(code);
      byte[] data=new byte[524288+123];
      for(int i=0;i<data.length;i++)data[i]=(byte)(i%251);
      String hash=open("recovery.jpg",data).split(" ")[1];
      for(String cmd:new String[]{"LIST -1","READ 0","FETCH 1 0 "+hash,"FETCH 0 -1 "+hash,"FETCH 0 999999 "+hash,"FETCH 0 0 bogus","EDIT 0 F 0 1"}){
        try{r.call(cmd);throw new AssertionError("invalid restore command");}catch(IOException expected){}
        r.connect();
      }
      for(int offset:new int[]{1,65535,65537,data.length-1,data.length}){
        byte[] digest=java.security.MessageDigest.getInstance("SHA-256").digest(Arrays.copyOf(data,offset));
        verify(r.call("FETCH 0 "+offset+" "+hash).contains("\"prefix\":\""+Base64.getEncoder().encodeToString(digest)+"\""));
      }
      verify(r.call("FETCH 0 0 "+hash).contains("ready"));
      byte[] head=Arrays.copyOf(data,524288),tail=Arrays.copyOfRange(data,524288,data.length);
      String first=r.call("READ 0");
      String prefix=Base64.getEncoder().encodeToString(java.security.MessageDigest.getInstance("SHA-256").digest(head));
      verify(first.contains("\"block\":\""+Base64.getEncoder().encodeToString(head)+"\"")&&first.contains("\"check\":\""+prefix+"\""));
      r.disconnect();r.connect();
      verify(r.call("FETCH 0 524288 "+hash).contains("\"prefix\":\""+prefix+"\""));
      verify(r.call("READ 524288").contains("\"block\":\""+Base64.getEncoder().encodeToString(tail)+"\""));
      r.disconnect();
      System.out.println("resumed");verify(input.nextLine().equals("modified"));
      r.connect();
      verify(r.call("FETCH 0 0 "+hash).contains("changed"));
      verify(r.call("CLOSE").contains("closed"));r.close();
      System.out.println("verified");return;
    }
    if(code.startsWith("SZ10|")){
      deny(code.replace("SZ10|","SZ9|"));
      Link trip=new Link(code);
      String hello=trip.connect();
      verify(hello.contains("\"protocol\":10"));
      if(hello.contains("\"count\":4")){protectedTrip(trip,input);return;}
      String rows=trip.call("MOMENTS 0");
      verify(rows.contains("\"reason\":5")&&rows.contains("\"group\":2")&&!rows.contains("abc123")&&!rows.contains("privatePhoto"));
      verify(trip.call("EDIT 0 F 0 1").contains("\"ok\":true"));
      verify(trip.call("EDIT 0 F 0 1").contains("\"ok\":true"));
      verify(trip.call("EDIT 0 P 0 1").contains("\"ok\":true"));
      System.out.println("favorite");
      String rev=input.nextLine();
      String delta=trip.call("CHANGES 0");
      verify(delta.contains("\"f\":\"0\"")&&delta.contains("\"slot\":0"));
      verify(trip.call("CHANGES "+rev).contains("\"items\":[]"));
      verify(trip.call("EDIT 0 F 0 1").contains("\"ok\":false"));
      verify(trip.call("EDIT 0 P 0 0").contains("\"ok\":false"));
      try{trip.call("EDIT 1 F 0 1");throw new AssertionError("out of range");}catch(IOException expected){}
      trip.connect();trip.call("CLOSE");trip.close();System.out.println("trip");return;
    }
    if(code.startsWith("SZ9|")){
      deny(code.replace("SZ9|","SZ5|"));
      Link album=new Link(code);
      verify(album.connect().contains("\"protocol\":9"));
      String dates=album.call("DATES 0"),tiles=album.call("TILES 0");
      verify(dates.contains("20240301123500:1:CR2")&&tiles.contains("YWJj"));
      verify(!(dates+tiles).contains("abc123")&&!(dates+tiles).contains("privatePhoto"));
      deny(code);
      for(String cmd:new String[]{"LIST 0","READ 0","EDIT 0 F 0 1","MOMENTS 0","M 0 review keep","TILES 1","DATES -1","P 0","TILES 0 extra"}){
        try{album.call(cmd);throw new AssertionError("out of scope");}catch(IOException expected){}
        album.connect();
      }
      verify(album.call("CLOSE").contains("closed"));album.close();
      deny(code);System.out.println("album");return;
    }
    if(code.startsWith("SZ8|")){
      deny(code.replace("SZ8|","SZ9|"));
      deny(code.replace("SZ8|","SZ10|"));
      Link home=new Link(code);verify(home.prepare().contains("pending"));home.disconnect();
      System.out.println("reserved");verify(input.nextLine().equals("confirm"));
      verify(home.connect().contains("\"protocol\":7"));
      byte[] item=new byte[2048];item[0]=-1;item[1]=-40;item[2]=-1;
      String offer=open("backup.jpg",item);
      verify(home.call(offer).contains("ready"));
      verify(home.send("BLOCK 0 2048",item,item.length).contains("ok"));
      verify(home.call("SEAL").contains("saved"));
      verify(home.call("DONE").contains("done"));home.disconnect();
      System.out.println("restart");verify(input.nextLine().equals("restored"));
      deny(code);
      Link again=new Link(code,home.client);
      again.address="127.0.0.2";
      try{again.connect();throw new AssertionError("old endpoint active");}catch(IOException offline){}
      again.disconnect();
      String replacement=again.discover(socket->{},"127.0.0.1");
      verify("127.0.0.1".equals(replacement));again.address=replacement;
      System.out.println("discovered");
      verify(again.connect().contains("\"protocol\":7"));
      verify(again.call(offer).contains("duplicate"));
      String check="CHECK "+offer.split(" ")[1]+" 2048";
      verify(again.call(check).contains("verified"));
      verify(again.call("CHECK "+offer.split(" ")[1]+" 2047").contains("missing"));
      // With identical metadata, only the bytes on the phone have changed.
      // Send the new digest alone. No OPEN/BLOCK/SEAL during verification.
      byte[] edited=item.clone();edited[1023]^=1;
      String editedCheck="CHECK "+open("backup.jpg",edited).split(" ")[1]+" 2048";
      verify(again.call(editedCheck).contains("missing"));
      System.out.println("phone-edited");verify(input.nextLine().equals("desktop-edited"));
      // The PC receipt and size index still point to this path and the old
      // digest. Checking the old phone bytes must now fail on the same link.
      verify(again.call(check).contains("missing"));
      System.out.println("replacement-detected");verify(input.nextLine().equals("desktop-restored"));
      verify(again.call(check).contains("verified"));
      verify(again.call(editedCheck).contains("missing"));
      System.out.println("lock-test");verify(input.nextLine().equals("locked"));
      verify(again.call(check).contains("storage"));
      verify(again.call(offer).contains("storage"));
      System.out.println("retry-later");verify(input.nextLine().equals("unlocked"));
      verify(again.call(check).contains("verified"));
      verify(again.call(offer).contains("duplicate"));
      verify(again.call("DONE").contains("done"));again.close();
      System.out.println("paired");verify(input.nextLine().equals("closed"));
      try{again=new Link(code,home.client);again.connect();throw new AssertionError("still listening");}
      catch(IOException expected){}
      System.out.println("unpaired");return;
    }
    if(code.startsWith("SZ6|")){upload(code);return;}
    Link session=new Link(code);
    verify(session.connect().contains("\"protocol\":5"));
    String page=session.call("P 0");
    verify(page.contains("\"thumb\":\"YWJj\"")&&!page.contains("privatePhoto")&&!page.contains("abc123"));
    verify(session.call("M 0 - keep").contains("\"ok\":true"));
    System.out.println("marked");verify(input.nextLine().equals("continue"));
    verify(session.call("M 0 keep reject").contains("\"ok\":false"));
    verify(session.call("S 0").contains("\"mark\":\"review\""));
    session.disconnect();session.connect();
    verify(session.call("M 0 review -").contains("\"ok\":true"));
    deny(code);
    deny(code.replace(fields[3],"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"));
    deny(code.replace(fields[4],"BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB"));
    System.out.println("revoke");verify(input.nextLine().equals("stopped"));
    try{session.call("P 0");throw new AssertionError("not revoked");}catch(IOException e){}
    session.close();System.out.println("passed");
  }
}
