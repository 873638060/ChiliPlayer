package car.salt.player;

import android.content.Context;
import android.util.AtomicFile;
import java.io.*;
import org.json.*;

/** Validated snapshots with a separate last-good recovery copy. */
final class Store {
    private static Object decode(File file,byte[] bytes)throws Exception{
        Object value=new JSONTokener(new String(bytes,"UTF-8")).nextValue();
        if(!(value instanceof JSONObject)&&!(value instanceof JSONArray))throw new IOException("数据格式错误");
        String name=file.getName();
        if(name.equals("deck-snapshot")||name.equals("deck-snapshot.good")){
            if(!(value instanceof JSONObject))throw new IOException("播放队列格式错误");
            JSONObject snapshot=(JSONObject)value;
            if(!(snapshot.opt("revision") instanceof String)||snapshot.getString("revision").isEmpty())
                throw new IOException("播放队列缺少修订号");
            JSONArray tracks=snapshot.getJSONArray("queue");
            for(int i=0;i<tracks.length();i++){
                if(tracks.optJSONObject(i)==null)throw new IOException("播放队列曲目格式错误");
            }
        }
        return value;
    }
    static Object checkedJson(File file)throws Exception{
        byte[] bytes=Library.bytes(new AtomicFile(file).openRead(),64*1024*1024);
        return decode(file,bytes);
    }
    static byte[] checked(File file)throws Exception{
        byte[] bytes=Library.bytes(new AtomicFile(file).openRead(),64*1024*1024);
        decode(file,bytes);
        return bytes;
    }
    static boolean exists(File file){return file.exists()||new File(file+".bak").exists();}
    static synchronized Object readJson(Context c,String name)throws IOException{
        File file=new File(c.getFilesDir(),name),good=new File(c.getFilesDir(),name+".good");
        if(!exists(file)&&!exists(good))return null;
        try{return checkedJson(file);}catch(Exception failure){
            try{Object value=checkedJson(good);Journal.event(c,name+" 读取异常，已恢复有效备份");return value;}
            catch(Exception second){Journal.event(c,name+" 读取失败，保留原文件 · "+failure.getClass().getSimpleName());throw new IOException(name+" 数据无法读取，原文件已保留",failure);}
        }
    }
    static synchronized byte[] read(Context c,String name)throws IOException{
        File file=new File(c.getFilesDir(),name),good=new File(c.getFilesDir(),name+".good");
        if(!exists(file)&&!exists(good))return null;
        try{return checked(file);}catch(Exception failure){
            try{byte[] bytes=checked(good);Journal.event(c,name+" 读取异常，已恢复有效备份");return bytes;}
            catch(Exception second){Journal.event(c,name+" 读取失败，保留原文件 · "+failure.getClass().getSimpleName());throw new IOException(name+" 数据无法读取，原文件已保留",failure);}
        }
    }
    static void write(File file,byte[] bytes)throws IOException{
        AtomicFile atomic=new AtomicFile(file);FileOutputStream out=atomic.startWrite();
        try{out.write(bytes);atomic.finishWrite(out);}catch(IOException e){atomic.failWrite(out);throw e;}
    }

    // The queue snapshot is authoritative. A checkpoint can replace its fields only as a unit.
    private static void positionNumber(Object value,int limit)throws IOException{
        if(!(value instanceof Integer||value instanceof Long))throw new IOException("播放进度字段类型错误");
        long n=((Number)value).longValue();
        if(n<0||n>limit)throw new IOException("播放进度字段越界");
    }
    private static JSONObject validatePosition(Object raw,String revision,int size)throws Exception{
        if(!(raw instanceof JSONObject))throw new IOException("播放进度格式错误");
        JSONObject value=(JSONObject)raw;
        if(!(value.opt("revision") instanceof String))throw new IOException("播放进度缺少修订号");
        if(revision!=null&&!revision.equals(value.optString("revision")))return null;
        positionNumber(value.opt("index"),Math.max(0,size-1));
        positionNumber(value.opt("mode"),2);
        positionNumber(value.opt("mark"),Integer.MAX_VALUE);
        for(String key:new String[]{"next","history"}){
            if(!value.has(key))continue;
            JSONArray indices=value.getJSONArray(key);
            for(int i=0;i<indices.length();i++)positionNumber(indices.get(i),size-1);
        }
        return value;
    }
    static synchronized JSONObject readPosition(Context c,String revision,int size)throws IOException{
        File main=new File(c.getFilesDir(),"deck-position"),good=new File(main+".good");
        if(!exists(main)&&!exists(good))return null;
        try{return validatePosition(checkedJson(main),revision,size);}catch(Exception primary){
            try{
                JSONObject saved=validatePosition(checkedJson(good),revision,size);
                if(saved!=null)Journal.event(c,"播放进度读取异常，已恢复同一队列的备份");
                return saved;
            }catch(Exception fallback){throw new IOException("播放进度无法读取",primary);}
        }
    }

    // Preserve both unreadable originals before repairing progress. Never repair a library or
    // a queue snapshot by writing empty data over it. An I/O failure aborts the replacement.
    private static void preservePosition(File file)throws IOException{
        if(!exists(file))return;
        byte[] bytes=Library.bytes(new AtomicFile(file).openRead(),64*1024*1024);
        File copy=File.createTempFile(file.getName()+".damaged-",".bakdata",file.getParentFile());
        try(FileOutputStream out=new FileOutputStream(copy)){
            out.write(bytes);
            out.getFD().sync();
        }
        if(copy.length()!=bytes.length)throw new IOException("原进度备份不完整");
    }
    private static byte[] positionBytes(File file,String revision,int size)throws Exception{
        byte[] bytes=Library.bytes(new AtomicFile(file).openRead(),64*1024*1024);
        Object raw=new JSONTokener(new String(bytes,"UTF-8")).nextValue();
        // Old revisions may refer to a larger queue. Never promote an invalid primary over
        // a working backup when repairing a checkpoint for the current queue.
        if(validatePosition(raw,revision,size)==null)validatePosition(raw,null,Integer.MAX_VALUE);
        return bytes;
    }
    static synchronized void savePosition(Context c,String revision,int size,byte[] bytes)throws IOException{
        if(bytes.length>64*1024*1024)throw new IOException("播放进度数据超出保存上限");
        File main=new File(c.getFilesDir(),"deck-position"),good=new File(main+".good");
        byte[] old=null;
        if(exists(main)||exists(good)){
            try{old=positionBytes(main,revision,size);}
            catch(Exception primary){
                try{old=positionBytes(good,revision,size);}
                catch(Exception fallback){
                    preservePosition(main);
                    preservePosition(good);
                    Journal.event(c,"已另存损坏的播放进度，重新建立进度记录");
                }
            }
        }
        savePair(main,good,old,bytes);
    }
    static synchronized void save(Context c,String name,byte[] bytes)throws IOException{
        if(bytes.length>64*1024*1024)throw new IOException("数据超出保存上限，保留旧快照");
        File file=new File(c.getFilesDir(),name),good=new File(c.getFilesDir(),name+".good");
        byte[] old=read(c,name); // Refuse to overwrite an unreadable snapshot without recovery.
        savePair(file,good,old,bytes);
    }
    private static void savePair(File file,File good,byte[] old,byte[] bytes)throws IOException{
        if(old!=null)write(good,old);
        write(file,bytes);
        if(old==null)write(good,bytes);
    }
}
