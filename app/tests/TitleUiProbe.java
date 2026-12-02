package car.salt.player;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.net.Uri;
import android.os.Bundle;
import android.text.Spanned;
import android.text.style.RelativeSizeSpan;
import java.io.*;
import java.util.*;

/** Dedicated emulator only. Seeds a pre-upgrade catalog, exercises startup repair and the lyric view. */
public class TitleUiProbe extends Probe {
    boolean includeSamples;
    public void onCreate(Bundle args){
        includeSamples="true".equals(args.getString("samples"));
        super.onCreate(args);
    }
    public void onStart(){
        Bundle result=new Bundle();
        try{
            Context c=getTargetContext();
            File root=new File(c.getExternalFilesDir(null),"title-ui");
            if(!root.isDirectory()&&!root.mkdirs())throw new IOException("create fixture directory");
            File song=new File(root,"999-test.mp3");
            try(InputStream in=getContext().getAssets().open("01 Drive.mp3");OutputStream out=new FileOutputStream(song)){
                out.write(Library.bytes(in,1024*1024));
            }
            try(OutputStream out=new FileOutputStream(new File(root,"999-test.lrc"))){
                out.write("[00:00]清晨\n[00:00]Morning light\n[00:10]On the road\n[00:10]在路上".getBytes("UTF-8"));
            }
            ArrayList<Track> old=Library.scan(c,Uri.fromFile(root),Collections.emptyList());
            for(Track track:old){
                String name=track.get("file");
                track.data.put("title",name.endsWith(".flac")?name:name.substring(0,name.lastIndexOf('.')));track.data.remove("titleSource");
            }
            Library.save(c,"library",Track.pack(old));
            h=(Home)startActivitySync(new Intent(c,Home.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            waitMain(()->h.libraryReady&&h.deck!=null&&h.deck.restored&&h.local.size()==old.size()&&repaired(h.local),"old filename entries repaired on launch");
            Track demo=null;
            HashSet<String> titles=new HashSet<>();
            for(Track track:h.local){titles.add(track.title());if(track.title().equals("01 Drive"))demo=track;}
            check(demo!=null,"MP3 title restored from embedded metadata");
            if(includeSamples)check(titles.contains("宏愿")&&titles.contains("小白"),"both supplied FLAC titles restored");
            Track current=demo;
            runOnMainSync(()->{h.deck.replace(Collections.singletonList(current),0);h.go("歌词");});
            waitMain(()->h.deck.playing()&&h.lyricsText!=null&&h.lyricsText.getText().toString().contains("Morning light\n清晨"),"original rendered above Chinese");
            runOnMainSync(()->h.deck.pauseTrack());
            final Throwable[] failure={null};
            runOnMainSync(()->{try{
                Spanned words=(Spanned)h.lyricsText.getText();
                int inactiveTranslations=0;
                for(RelativeSizeSpan span:words.getSpans(0,words.length(),RelativeSizeSpan.class))
                    if(Math.abs(span.getSizeChange()-14f/16f)<.001f)inactiveTranslations++;
                check(inactiveTranslations==2&&words.getSpanStart(h.activeOriginalSize)>=0&&words.getSpanStart(h.activeTranslationSize)>=0,"both translations and the current lyric pair have independent sizes");
                int expectedAlpha=h.getPreferences(0).getBoolean("dark",false)?148:158;
                check(android.graphics.Color.alpha(h.lyricsText.getCurrentTextColor())==expectedAlpha,"inactive lyric opacity follows theme");
                Bitmap picture=Bitmap.createBitmap(h.root.getWidth(),h.root.getHeight(),Bitmap.Config.ARGB_8888);
                try(OutputStream out=new FileOutputStream(new File(c.getExternalFilesDir(null),"bilingual.png"))){
                    h.root.draw(new Canvas(picture));picture.compress(Bitmap.CompressFormat.PNG,100,out);
                }finally{picture.recycle();}
            }catch(Throwable err){failure[0]=err;}});
            if(failure[0]!=null)throw failure[0];
            checkStreaming(c);
            if(includeSamples)for(Track track:h.local)if(!track.id().equals(current.id())){
                runOnMainSync(()->h.deck.replace(Collections.singletonList(track),0));
                waitMain(()->h.deck.playing()&&h.deck.position()>0,track.title()+" plays");
            }
            runOnMainSync(()->h.deck.pauseTrack());
            result.putString("result",log.toString());finish(Activity.RESULT_OK,result);
        }catch(Throwable err){result.putString("result",log+android.util.Log.getStackTraceString(err));finish(Activity.RESULT_CANCELED,result);}
    }
    void checkStreaming(Context c)throws Exception{
        byte[] mp3;
        try(InputStream in=getContext().getAssets().open("01 Drive.mp3")){mp3=Library.bytes(in,1024*1024);}
        try(java.net.ServerSocket socket=new java.net.ServerSocket(0,1,java.net.InetAddress.getByName("127.0.0.1"))){
            java.util.concurrent.CountDownLatch decoded=new java.util.concurrent.CountDownLatch(1);
            Thread sender=new Thread(()->{
                try(java.net.Socket client=socket.accept()){
                    BufferedReader request=new BufferedReader(new InputStreamReader(client.getInputStream(),"US-ASCII"));
                    for(String line;(line=request.readLine())!=null&&!line.isEmpty();){}
                    OutputStream out=client.getOutputStream();
                    out.write("HTTP/1.0 200 OK\r\nContent-Type: audio/mpeg\r\nConnection: close\r\n\r\n".getBytes("US-ASCII"));
                    out.write(mp3,0,mp3.length-1024);out.flush();
                    decoded.await(30,java.util.concurrent.TimeUnit.SECONDS);
                    out.write(mp3,mp3.length-1024,1024);
                }catch(Exception ignored){}
            });
            sender.start();
            SoftPlayer net=new SoftPlayer(c);
            try{
                net.setOnPreparedListener(p->p.start());
                net.setDataSource("http://127.0.0.1:"+socket.getLocalPort()+"/song");
                runOnMainSync(()->net.prepareAsync());
                waitMain(()->net.decodedFrames()>0,"unknown-length MP3 produces PCM before final bytes");
            }finally{decoded.countDown();runOnMainSync(()->net.release());sender.join(2000);}
        }
    }
    boolean repaired(List<Track> tracks){
        for(Track t:tracks)if(!"tag".equals(t.get("titleSource")))return false;
        return true;
    }
}
