package app.shizhen.lan;
import java.io.*;
import java.net.*;
import java.util.Base64;
import java.util.Arrays;
import javax.crypto.Mac;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.cert.*;
import javax.net.ssl.*;

// The QR carries a per-session certificate pin and capability. Nothing
// is trusted from the network before TLS authenticates that exact certificate.
final class Link implements Closeable {
    String address;
    final String token, client;
    final boolean upload,home,staged,gallery,journey,restore;
    interface Route {void bind(Socket s)throws IOException;}
    Route route;
    final int port;
    final byte[] pin;
    private volatile Socket socket;
    private DataInputStream in;
    private DataOutputStream out;
    private volatile boolean closed;
    Link(String code) throws IOException {this(code,null);}
    Link(String code,String device) throws IOException {
        String[] parts=code.trim().split("\\|",-1);
        restore="SZ11".equals(parts[0]);journey="SZ10".equals(parts[0]);gallery=journey||"SZ9".equals(parts[0]);staged="SZ8".equals(parts[0]);home=staged||"SZ7".equals(parts[0]);upload=home||"SZ6".equals(parts[0]);
        if(parts.length!=5||(!parts[0].equals("SZ5")&&!upload&&!gallery&&!restore)||!parts[1].matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}")||
           !parts[2].matches("[0-9]{1,5}")||!parts[3].matches("[a-zA-Z0-9_-]{43}")||!parts[4].matches("[a-zA-Z0-9_-]{43}"))throw new IOException("无效配对码");
        address=parts[1];port=Integer.parseInt(parts[2]);
        for(String s:address.split("\\."))if(Integer.parseInt(s)>255)throw new IOException("无效地址");
        InetAddress ip=InetAddress.getByName(address);
        if(!ip.isSiteLocalAddress()||port<1||port>65535)throw new IOException("请使用局域网地址");
        token=parts[4];pin=Base64.getUrlDecoder().decode(parts[3]);
        byte[] id=new byte[32];new SecureRandom().nextBytes(id);
        client=device!=null?device:Base64.getUrlEncoder().withoutPadding().encodeToString(id);
    }
    String prepare()throws Exception{return handshake(staged);}
    String connect() throws Exception {return handshake(false);}
    String handshake(boolean preparing)throws Exception{
        disconnect();
        if(closed)throw new IOException();
        X509TrustManager trust=new X509TrustManager(){
            public X509Certificate[] getAcceptedIssuers(){return new X509Certificate[0];}
            public void checkClientTrusted(X509Certificate[] c,String a)throws CertificateException{throw new CertificateException();}
            public void checkServerTrusted(X509Certificate[] c,String a)throws CertificateException{
                if(c==null||c.length==0)throw new CertificateException();
                c[0].checkValidity();
                try{
                    if(!MessageDigest.isEqual(pin,MessageDigest.getInstance("SHA-256").digest(c[0].getEncoded())))throw new CertificateException("电脑证书不匹配");
                }catch(NoSuchAlgorithmException e){throw new CertificateException(e);}
            }
        };
        SSLContext context=SSLContext.getInstance("TLSv1.2");
        context.init(null,new TrustManager[]{trust},new SecureRandom());
        SSLSocket ssl=(SSLSocket)context.getSocketFactory().createSocket();
        socket=ssl;
        if(closed){disconnect();throw new IOException();}
        ssl.setEnabledProtocols(new String[]{"TLSv1.2"});
        if(route!=null)route.bind(ssl);
        ssl.connect(new InetSocketAddress(address,port),7000);ssl.setSoTimeout(home||restore?60000:12000);
        ssl.startHandshake();
        in=new DataInputStream(ssl.getInputStream());out=new DataOutputStream(ssl.getOutputStream());
        return call((restore?"RESTORE11 ":journey?"TRIP10 ":gallery?"ALBUM9 ":preparing?"PREP8 ":home?"HOME7 ":upload?"SEND6 ":"HELLO ")+token+" "+client);
    }
    String call(String message)throws IOException{
        return send(message,null,0);
    }
    String send(String message,byte[] payload,int n)throws IOException{
        if(closed||socket==null)throw new IOException();
        byte[] b=message.getBytes(StandardCharsets.US_ASCII);
        out.writeInt(b.length);out.write(b);
        if(payload!=null)out.write(payload,0,n);
        out.flush();
        int length=in.readInt();
        if(length<1||length>4194304)throw new IOException("响应大小异常");
        b=new byte[length];in.readFully(b);
        return new String(b,StandardCharsets.UTF_8);
    }
    interface DatagramRoute {void bind(java.net.DatagramSocket socket)throws IOException;}
    String discover(DatagramRoute route,String broadcast){
        try(java.net.DatagramSocket socket=new java.net.DatagramSocket(null)){
            route.bind(socket);
            socket.setBroadcast(true);socket.setSoTimeout(1400);
            byte[] q=new byte[40];
            new java.security.SecureRandom().nextBytes(q);
            System.arraycopy("SHIZHEN8".getBytes("US-ASCII"),0,q,0,8);
            Mac mac=Mac.getInstance("HmacSHA256");
            mac.init(new javax.crypto.spec.SecretKeySpec(token.getBytes("US-ASCII"),"HmacSHA256"));
            byte[] expected=mac.doFinal(q);
            socket.send(new java.net.DatagramPacket(q,q.length,java.net.InetAddress.getByName(broadcast),port));
            java.net.DatagramPacket pkt=new java.net.DatagramPacket(new byte[33],33);
            socket.receive(pkt);
            java.net.InetAddress ip=pkt.getAddress();
            if(!ip.isSiteLocalAddress())return null;
            if(pkt.getPort()==port&&pkt.getLength()==32&&
                java.security.MessageDigest.isEqual(expected,Arrays.copyOf(pkt.getData(),32)))return pkt.getAddress().getHostAddress();
        }catch(Exception ignored){}
        return null;
    }
    void disconnect(){
        Socket s=socket;socket=null;
        if(s!=null)try{s.close();}catch(IOException ignored){}
    }
    public void close(){closed=true;disconnect();}
}
