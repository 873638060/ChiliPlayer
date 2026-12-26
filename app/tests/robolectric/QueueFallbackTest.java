package car.salt.player;

import android.content.Context;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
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
        static volatile int missing;
        static volatile String last;
        @Implementation protected static void event(Context context,String message){
            if(message.contains("Rust")){
                last=message;
                if(message.contains("UnsatisfiedLinkError"))missing++;
            }
        }
    }
    @Implements(SoftPlayer.class)
    public static class Audio {
        @RealObject private SoftPlayer player;
        private SoftPlayer.Prepared prepared;
        private String id;
        private int position;
        private boolean playing;
        static String started;
        @Implementation protected static void warmup(Context context){}
        @Implementation protected void __constructor__(Context context){}
        @Implementation protected void setWakeMode(Context context,int mode){}
        @Implementation protected void setDataSource(Context context,Uri uri){id=uri.toString();}
        @Implementation protected void setOnPreparedListener(SoftPlayer.Prepared listener){prepared=listener;}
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

    @Before public void setUp()throws Exception{
        Events.missing=0;
        Events.last=null;
        Audio.started=null;
        for(int i:indices)tracks.add(new Track(new JSONObject().put("id","content://queue.fixture/"+i)
                .put("title","Track "+i).put("duration",30000)));
        start();
        Field random=Deck.class.getDeclaredField("random");
        random.setAccessible(true);
        ((Random)random.get(deck)).setSeed(8910L);
    }
    private void start()throws Exception{
        service=Robolectric.buildService(Deck.class).create();
        deck=service.get();
        Field field=Deck.class.getDeclaredField("rust");
        field.setAccessible(true);
        bridge=(RustBridge)field.get(deck);
        until(()->deck.restored);
    }
    @After public void stop(){if(service!=null)service.destroy();service=null;}
    private void until(BooleanSupplier condition)throws Exception{
        for(int i=0;i<500;i++){
            shadowOf(Looper.getMainLooper()).idle();
            if(condition.getAsBoolean())return;
            Thread.sleep(10);
        }
        fail("playing="+deck.playing()+", bridge="+bridge.enabled()+", failures="+Events.missing+", event="+Events.last);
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
        deck.mode=0;
        deck.replace(tracks,1);
        until(()->!bridge.enabled()&&Events.missing==1);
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
        deck.mode=0;
        deck.replace(tracks.subList(0,2),0);
        until(()->!bridge.enabled()&&Events.missing==1);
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
        until(()->!bridge.enabled()&&Events.missing==2);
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
}
