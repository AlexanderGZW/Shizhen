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
    verify(sender.call(cmd).contains("\"offset\":0"));
    verify(sender.send("BLOCK 0 524288",b,524288).contains("\"offset\":524288"));
    sender.disconnect();Thread.sleep(500);sender.connect();
    verify(sender.call(cmd).contains("\"offset\":524288"));
    verify(sender.send("BLOCK 524288 123",Arrays.copyOfRange(b,524288,b.length),123).contains("ok"));
    verify(sender.call("SEAL").contains("saved"));
    verify(sender.call(open("renamed.jpg",b)).contains("duplicate"));
    b=Arrays.copyOfRange(b,0,321);
    cmd=open("同名.jpg",b);
    verify(sender.call(cmd).contains("ready"));
    b[30]^=1;
    verify(sender.send("BLOCK 0 321",b,321).contains("ok"));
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
  public static void main(String[] args)throws Exception{
    Scanner input=new Scanner(System.in);
    String code=input.nextLine();String[] fields=code.split("\\|");
    if(code.startsWith("SZ10|")){
      deny(code.replace("SZ10|","SZ9|"));
      Link trip=new Link(code);
      verify(trip.connect().contains("\"protocol\":10"));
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
      for(String cmd:new String[]{"EDIT 0 F 0 1","MOMENTS 0","M 0 review keep","TILES 1","DATES -1","P 0","TILES 0 extra"}){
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
      verify(again.call("CHECK "+offer.split(" ")[1]+" 2048").contains("verified"));
      verify(again.call("CHECK "+offer.split(" ")[1]+" 2047").contains("missing"));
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
