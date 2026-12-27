package car.salt.player;

import android.content.Context;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import java.io.File;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.function.BooleanSupplier;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Run without chili_core on the host library path. Deck and RustBridge are real. */
@RunWith(RobolectricTestRunner.class)
@LooperMode(LooperMode.Mode.PAUSED)
@ConscryptMode(ConscryptMode.Mode.OFF)
// Only instrument the two shadows. Instrumenting RustBridge itself can stub native methods.
@Config(sdk={23,28},
        shadows={QueueFallbackTest.Audio.class,QueueFallbackTest.Events.class})
public class QueueFallbackTest {
    @Implements(Journal.class)
    public static class Events {
        static volatile int missing,interrupted;
        static volatile String last;
        @Implementation protected static void event(Context context,String message){
            if(message.contains("Rust")||message.contains("上次 JNI 调用未完成")){
                last=message;
                if(message.contains("UnsatisfiedLinkError"))missing++;
                if(message.contains("上次 JNI 调用未完成"))interrupted++;
            }
        }
    }
    @Implements(SoftPlayer.class)
    public static class Audio {
        @RealObject private SoftPlayer player;
        private SoftPlayer.Prepared prepared;
        private SoftPlayer.Complete complete;
        private String id;
        private int position;
        private boolean playing;
        static String started;
        static Audio current;
        @Implementation protected static void warmup(Context context){}
        @Implementation protected void __constructor__(Context context){current=this;}
        @Implementation protected void setWakeMode(Context context,int mode){}
        @Implementation protected void setDataSource(Context context,Uri uri){id=uri.toString();}
        @Implementation protected void setOnPreparedListener(SoftPlayer.Prepared listener){prepared=listener;}
        @Implementation protected void setOnCompletionListener(SoftPlayer.Complete listener){complete=listener;}
        void finish(){position=30000;playing=false;complete.run(player);}
        @Implementation protected void prepareAsync(){new Handler(Looper.getMainLooper()).post(()->prepared.run(player));}
        @Implementation protected void setGain(double gain){}
        @Implementation protected boolean setDucking(boolean duck){return true;}
        @Implementation protected int getDuration(){return 30000;}
        @Implementation protected int getCurrentPosition(){return position;}
        @Implementation protected void seekTo(int ms){position=ms;}
        @Implementation protected boolean isPlaying(){return playing;}
        @Implementation protected void start(){playing=true;started=id;}
        @Implementation protected void pause(){playing=false;}
        @Implementation protected void release(){playing=false;}
    }

    private final List<Track> tracks=new ArrayList<>();
    private final List<Integer> indices=Arrays.asList(0,1,2,3,4,5,6);
    private final Random seeds=new Random(8910L);
    private ServiceController<Deck> service;
    private Deck deck;
    private RustBridge bridge;
    private int versionCode;
    private File pending;

    @Before public void setUp()throws Exception{
        Events.missing=Events.interrupted=0;
        Events.last=null;
        Audio.started=null;
        Context context=RuntimeEnvironment.getApplication();
        versionCode=context.getPackageManager().getPackageInfo(context.getPackageName(),0).versionCode;
        pending=marker(versionCode);
        assertFalse(pending.exists());
        for(int i:indices)tracks.add(new Track(new JSONObject().put("id","content://queue.fixture/"+i)
                .put("title","Track "+i).put("duration",30000)));
    }
    private File marker(int code){
        return new File(RuntimeEnvironment.getApplication().getNoBackupFilesDir(),"chili-jni-"+code+".pending");
    }
    private void start()throws Exception{
        service=Robolectric.buildService(Deck.class).create();
        deck=service.get();
        Field field=Deck.class.getDeclaredField("rust");
        field.setAccessible(true);
        bridge=(RustBridge)field.get(deck);
        until(()->deck.restored);
        Field random=Deck.class.getDeclaredField("random");
        random.setAccessible(true);
        ((Random)random.get(deck)).setSeed(8910L);
    }
    @After public void stop(){if(service!=null)service.destroy();service=null;}
    private void until(BooleanSupplier condition)throws Exception{
        for(int i=0;i<500;i++){
            shadowOf(Looper.getMainLooper()).idle();
            if(condition.getAsBoolean())return;
            Thread.sleep(10);
        }
        fail("playing="+deck.playing()+", bridge="+bridge.enabled()+", failures="+Events.missing
                +", interrupted="+Events.interrupted+", marker="+pending.exists()+", event="+Events.last);
    }
    private void missingLibrary(int attempt)throws Exception{
        until(()->!bridge.enabled()&&Events.missing==attempt&&!pending.exists());
        assertEquals(0,Events.interrupted);
    }
    private void playing(int index)throws Exception{
        until(deck::playing);
        assertEquals(index,deck.index);
        assertEquals(tracks.get(index).id(),Audio.started);
    }
    private void shuffledRound(int first){
        assertEquals(1,deck.mode);
        assertEquals(0,deck.cursor());
        Random round=new Random(seeds.nextLong());
        if(first<0)first=round.nextInt(indices.size());
        List<Integer> expected=new ArrayList<>(indices);
        Collections.shuffle(expected,round);
        Collections.swap(expected,0,expected.indexOf(first));
        assertEquals(expected,deck.order);
    }

    @Test public void javaStillPlaysInOrderAndChangesModes()throws Exception{
        start();
        deck.mode=0;
        deck.replace(tracks,1);
        missingLibrary(1);
        playing(1);
        deck.step(1,true);playing(2);
        deck.step(-1,false);playing(1);
        deck.cycleMode();shuffledRound(1);playing(1);
        deck.cycleMode();deck.step(1,true);playing(1);
        deck.cycleMode();assertEquals(indices,deck.order);
        deck.step(1,false);playing(2);
        assertEquals(1,Events.missing);
    }

    @Test public void shuffledReplacementBoundaryAndPromotionSurviveRestart()throws Exception{
        start();
        deck.mode=0;
        deck.replace(tracks.subList(0,2),0);
        missingLibrary(1);
        playing(0);
        deck.shuffle(tracks);
        shuffledRound(-1);playing(deck.order.get(0));
        List<Integer> round=new ArrayList<>(deck.order);
        for(int i=1;i<round.size();i++){deck.step(1,true);playing(round.get(i));}
        int last=deck.index,next=round.get(new Random(deck.revision.hashCode()).nextInt(round.size()-1));
        assertEquals(next,deck.nextIndex());
        assertNotEquals(last,next);
        deck.step(1,true);playing(next);shuffledRound(next);
        assertEquals(Integer.valueOf(last),deck.history.peekLast());
        int promoted=deck.order.get(6);
        deck.insert(tracks.get(promoted));
        assertEquals(7,deck.queue.size());
        assertEquals(promoted,deck.nextIndex());
        deck.seek(2345);deck.pauseTrack();
        List<Integer> saved=new ArrayList<>(deck.order),history=new ArrayList<>(deck.history);
        stop();start();
        missingLibrary(2);
        assertFalse(deck.playing());
        assertEquals(2345,deck.position());
        assertEquals(next,deck.index);
        assertEquals(saved,deck.order);
        assertEquals(history,new ArrayList<>(deck.history));
        assertEquals(Arrays.asList(promoted),new ArrayList<>(deck.explicitNext));
        deck.step(1,false);playing(promoted);
        assertTrue(deck.explicitNext.isEmpty());
        deck.step(-1,false);playing(next);
    }

    @Test public void interruptedJniSkipsLoadingAndKeepsJavaCheckpointAcrossRestarts()throws Exception{
        // Seed the no-backup directory before constructing Deck, including when versionCode is 0.
        assertTrue(pending.createNewFile());
        start();
        deck.mode=0;
        deck.replace(tracks,1);
        until(()->!bridge.enabled()&&Events.interrupted==1);
        assertEquals(0,Events.missing);
        playing(1);
        deck.step(1,true);playing(2);
        deck.insert(tracks.get(5));
        deck.seek(4321);deck.pauseTrack();
        List<Integer> saved=new ArrayList<>(deck.order);
        stop();
        assertTrue(pending.isFile());
        start();
        until(()->!bridge.enabled()&&Events.interrupted==2);
        assertFalse(deck.playing());
        assertEquals(4321,deck.position());
        assertEquals(2,deck.index);
        assertEquals(saved,deck.order);
        assertEquals(5,deck.nextIndex());
        deck.step(1,false);playing(5);
        assertEquals(0,Events.missing);
        assertTrue(pending.isFile());
        assertEquals(0L,pending.length());
    }

    @Test public void differentVersionMarkerAllowsLoadAndMissingLibraryLeavesNoMarker()throws Exception{
        assertTrue(marker(versionCode>0?versionCode-1:1).createNewFile());
        start();
        deck.mode=0;
        deck.replace(tracks,0);
        missingLibrary(1);
        playing(0);
        deck.step(1,false);playing(1);
        stop();
        assertFalse(pending.exists());
    }
}
