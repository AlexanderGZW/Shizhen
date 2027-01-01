package app.shizhen.lan;

import android.content.ContentResolver;
import android.database.Cursor;
import android.graphics.*;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import java.io.*;
import java.time.*;
import java.time.format.*;
import java.util.*;
import java.util.regex.*;

// Read only explicitly selected trees. Use camera wall time without converting it to UTC.
final class GalleryImages {
    static final Pattern DATE=Pattern.compile("(?<!\\d)((?:19|20)\\d\\d)[-_:]?(\\d\\d)[-_:]?(\\d\\d)(?!\\d{7})(?:[ _T-]?(\\d\\d)[:-]?(\\d\\d)[:-]?(\\d\\d))?(?!\\d)");
    static final DateTimeFormatter FORMAT=DateTimeFormatter.ofPattern("uuuuMMddHHmmss",Locale.ROOT).withResolverStyle(ResolverStyle.STRICT);
    static String date(String name){
        if(name==null)return null;
        Matcher m=DATE.matcher(name);
        while(m.find()){
            String s=m.group(1)+m.group(2)+m.group(3)+(m.group(4)==null?"000000":m.group(4)+m.group(5)+m.group(6));
            try{LocalDateTime.parse(s,FORMAT);return s;}catch(DateTimeException ignored){}
        }
        return null;
    }
    private static void checkDirectory(Cursor c)throws IOException{
        Bundle flags=c.getExtras();
        if(flags!=null&&(flags.getBoolean(DocumentsContract.EXTRA_LOADING,false)||flags.get(DocumentsContract.EXTRA_ERROR)!=null))
            throw new IOException("目录尚未准备好，已保留原相册。请稍后重试。");
    }
    static GalleryStore.Refresh scan(GalleryStore store,ContentResolver resolver,Uri tree,Runnable check,java.util.function.IntConsumer progress)throws Exception{
        String key=tree.toString(),root=DocumentsContract.getTreeDocumentId(tree);
        String[] columns={Document.COLUMN_DOCUMENT_ID,Document.COLUMN_DISPLAY_NAME,Document.COLUMN_MIME_TYPE,Document.COLUMN_LAST_MODIFIED,Document.COLUMN_SIZE};
        ArrayDeque<String> todo=new ArrayDeque<>();todo.add(root);
        HashSet<String> seen=new HashSet<>();
        int count=0;
        store.begin();
        while(!todo.isEmpty()){
            check.run();
            String folder=todo.remove();
            if(!seen.add(folder))continue;
            if(seen.size()>5000)throw new IOException("子目录过多，请选择更小的目录");
            Uri dir=DocumentsContract.buildChildDocumentsUriUsingTree(tree,folder);
            try(Cursor c=resolver.query(dir,columns,null,null,null)){
                if(c==null)throw new IOException("无法读取目录，请重新授权");
                checkDirectory(c);
                int expected=c.getCount(),read=0;
                while(c.moveToNext()){
                    check.run();
                    read++;
                    String id=c.getString(0),name=c.getString(1);
                    if(id==null||id.isEmpty()||name==null||name.isEmpty())
                        throw new IOException("目录信息不完整，已保留原相册。请检查目录后重试。");
                    if(name.startsWith("."))continue;
                    if(Document.MIME_TYPE_DIR.equals(c.getString(2))){todo.add(id);continue;}
                    String ext=name.substring(name.lastIndexOf('.')+1).toLowerCase(Locale.ROOT);
                    if(!SendPhotos.ext.contains(ext))continue;
                    if(++count>50000)throw new IOException("超过 5 万张，请选择更小的目录");
                    if(count%25==0)progress.accept(count);
                    Uri uri=DocumentsContract.buildDocumentUriUsingTree(tree,id);
                    long modified=c.getLong(3),size=c.getLong(4);
                    String version=modified>0&&size>0?modified+":"+size+":"+name:"";
                    if(store.reuse(key,uri.toString(),version))continue;
                    String stamp=null;int kind=1;
                    try(InputStream in=resolver.openInputStream(uri)){
                        ExifInterface ex=new ExifInterface(in);
                        stamp=date(ex.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL));
                        if(stamp==null)stamp=date(ex.getAttribute(ExifInterface.TAG_DATETIME));
                    }catch(IOException|RuntimeException ignored){}
                    if(stamp==null){stamp=date(name);kind=2;}
                    if(stamp==null&&modified>0){
                        stamp=FORMAT.format(Instant.ofEpochMilli(modified).atZone(ZoneId.systemDefault()));kind=3;
                        if(stamp.length()!=14)stamp=null;
                    }
                    store.stage(uri.toString(),version,stamp==null?"00000000000000":stamp,stamp==null?0:kind,ext.toUpperCase(Locale.ROOT));
                }
                // Count every cursor row, including hidden files and folders.
                // moveToNext() can return false before the advertised end.
                checkDirectory(c);
                if(read!=expected||read!=c.getCount())
                    throw new IOException("目录读取中断，已保留原相册。请检查连接后重试。");
            }
        }
        check.run();
        String title=root.substring(Math.max(root.lastIndexOf('/'),root.lastIndexOf(':'))+1);
        return store.preview(key,title.isEmpty()?"本机照片":title,count);
    }
    static Bitmap decode(byte[] b){
        if(b==null||b.length>524288)return null;
        BitmapFactory.Options o=new BitmapFactory.Options();o.inJustDecodeBounds=true;
        BitmapFactory.decodeByteArray(b,0,b.length,o);
        if(o.outWidth<=0||o.outHeight<=0||o.outWidth>1024||o.outHeight>1024)return null;
        return BitmapFactory.decodeByteArray(b,0,b.length);
    }
    static Bitmap load(ContentResolver resolver,Uri uri,int side)throws IOException{
        if(Build.VERSION.SDK_INT>=29&&side<=448){
            try{return resolver.loadThumbnail(uri,new android.util.Size(side,side),null);}
            catch(IOException|RuntimeException ignored){}
        }
        BitmapFactory.Options o=new BitmapFactory.Options();o.inJustDecodeBounds=true;
        try(InputStream in=resolver.openInputStream(uri)){BitmapFactory.decodeStream(in,null,o);}
        int edge=Math.max(o.outWidth,o.outHeight);
        if(edge<=0||edge>100000)return null;
        o.inJustDecodeBounds=false;o.inSampleSize=1;
        while(edge/o.inSampleSize>side*1.4f)o.inSampleSize*=2;
        Bitmap image;
        try(InputStream in=resolver.openInputStream(uri)){image=BitmapFactory.decodeStream(in,null,o);}
        if(image==null)return null;
        int orientation=1;
        try(InputStream in=resolver.openInputStream(uri)){
            orientation=new ExifInterface(in).getAttributeInt(ExifInterface.TAG_ORIENTATION,1);
        }catch(IOException|RuntimeException ignored){}
        Matrix m=new Matrix();
        switch(orientation){
            case 2:m.setScale(-1,1);break;
            case 3:m.setRotate(180);break;
            case 4:m.setScale(1,-1);break;
            case 5:m.setRotate(90);m.postScale(-1,1);break;
            case 6:m.setRotate(90);break;
            case 7:m.setRotate(-90);m.postScale(-1,1);break;
            case 8:m.setRotate(-90);break;
            default:return image;
        }
        return Bitmap.createBitmap(image,0,0,image.getWidth(),image.getHeight(),m,true);
    }
    static String fingerprint(ContentResolver resolver,Uri uri)throws IOException{
        java.security.MessageDigest sha;
        try{sha=java.security.MessageDigest.getInstance("SHA-256");}
        catch(java.security.NoSuchAlgorithmException ex){throw new IOException(ex);}
        try(InputStream in=resolver.openInputStream(uri)){
            if(in==null)return null;
            byte[] buffer=new byte[65536];long total=0;
            for(int n;(n=in.read(buffer))!=-1;){
                total+=n;
                if(n==0||total>SendPhotos.MAX)return null;
                sha.update(buffer,0,n);
            }
        }
        StringBuilder hex=new StringBuilder(64);
        for(byte b:sha.digest()){hex.append(Character.forDigit((b>>4)&15,16)).append(Character.forDigit(b&15,16));}
        return hex.toString();
    }
    static byte[] compress(Bitmap b){
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        if(!b.compress(Bitmap.CompressFormat.JPEG,86,out))return null;
        return out.toByteArray();
    }
}
