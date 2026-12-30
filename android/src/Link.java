package app.shizhen.lan;
import java.io.*;
import java.net.*;
import java.util.Base64;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.cert.*;
import javax.net.ssl.*;

// The QR carries a per-session certificate pin and capability. Nothing
// is trusted from the network before TLS authenticates that exact certificate.
final class Link implements Closeable {
    final String address, token, client;
    final boolean upload,home;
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
        home="SZ7".equals(parts[0]);upload=home||"SZ6".equals(parts[0]);
        if(parts.length!=5||(!parts[0].equals("SZ5")&&!upload)||!parts[1].matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}")||
           !parts[2].matches("[0-9]{1,5}")||!parts[3].matches("[a-zA-Z0-9_-]{43}")||!parts[4].matches("[a-zA-Z0-9_-]{43}"))throw new IOException("无效配对码");
        address=parts[1];port=Integer.parseInt(parts[2]);
        for(String s:address.split("\\."))if(Integer.parseInt(s)>255)throw new IOException("无效地址");
        InetAddress ip=InetAddress.getByName(address);
        if(!ip.isSiteLocalAddress()||port<1||port>65535)throw new IOException("请使用局域网地址");
        token=parts[4];pin=Base64.getUrlDecoder().decode(parts[3]);
        byte[] id=new byte[32];new SecureRandom().nextBytes(id);
        client=device!=null?device:Base64.getUrlEncoder().withoutPadding().encodeToString(id);
    }
    String connect() throws Exception {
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
        ssl.connect(new InetSocketAddress(address,port),7000);ssl.setSoTimeout(12000);
        ssl.startHandshake();
        in=new DataInputStream(ssl.getInputStream());out=new DataOutputStream(ssl.getOutputStream());
        return call((home?"HOME7 ":upload?"SEND6 ":"HELLO ")+token+" "+client);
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
    void disconnect(){
        Socket s=socket;socket=null;
        if(s!=null)try{s.close();}catch(IOException ignored){}
    }
    public void close(){closed=true;disconnect();}
}
