package car.salt.player;

import android.os.Looper;
import com.un4seen.bass.BASS;
import java.lang.reflect.Field;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.ConscryptMode;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.annotation.LooperMode;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Dispatch the real END listener on a paused looper without opening a native stream. */
@RunWith(RobolectricTestRunner.class)
@LooperMode(LooperMode.Mode.PAUSED)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(sdk={23,28},shadows={SoftPlayerEndTest.Channel.class})
public class SoftPlayerEndTest {
    @Implements(BASS.class)
    public static class Channel {
        static CountDownLatch entered,proceed;
        static boolean success;
        static int restarts;
        @Implementation protected static void __staticInitializer__(){}
        @Implementation protected static long BASS_ChannelSeconds2Bytes(int id,double sec){return (long)(sec*1000);}
        @Implementation protected static double BASS_ChannelBytes2Seconds(int id,long pos){return pos/1000.0;}
        @Implementation protected static boolean BASS_ChannelSetPosition(int id,long pos,int mode){
            entered.countDown();
            try { return proceed.await(5,TimeUnit.SECONDS)&&success; }
            catch(InterruptedException e){Thread.currentThread().interrupt();return false;}
        }
        @Implementation protected static int BASS_ChannelIsActive(int id){return BASS.BASS_ACTIVE_STOPPED;}
        @Implementation protected static long BASS_ChannelGetLength(int id,int mode){return 30000;}
        @Implementation protected static long BASS_ChannelGetPosition(int id,int mode){return 8000;}
        @Implementation protected static boolean BASS_ChannelSetAttribute(int id,int attr,float value){return true;}
        @Implementation protected static boolean BASS_ChannelPlay(int id,boolean restart){restarts++;return true;}
        @Implementation protected static boolean BASS_ChannelPause(int id){return true;}
    }
    private SoftPlayer player;
    private BASS.SYNCPROC end;
    private int completions;

    private Field field(String name) throws Exception {
        Field f=SoftPlayer.class.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    @Before public void setUp() throws Exception {
        player=new SoftPlayer(RuntimeEnvironment.getApplication());
        player.setOnCompletionListener(p -> completions++);
        end=(BASS.SYNCPROC)field("ended").get(player);
        field("started").setBoolean(player,true);
    }

    @Test public void pauseAndResumeInvalidateQueuedEnd() throws Exception {
        end.SYNCPROC(0,0,0,null);
        player.pause();
        field("started").setBoolean(player,true);
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(0,completions);
        assertTrue(field("started").getBoolean(player));
        end.SYNCPROC(0,0,0,null);
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(1,completions);
    }

    @Test public void queuedEndBeforeSeekCannotEndNewPosition() throws Exception {
        end.SYNCPROC(0,0,0,null);
        // Advance the seek counter as seekTo would, without calling BASS.
        ((AtomicInteger)field("seekTicket").get(player)).incrementAndGet();
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(0,completions);
        assertTrue(field("started").getBoolean(player));
    }

    @Test public void duplicateEndIsDeliveredOnce() {
        end.SYNCPROC(0,0,0,null);
        end.SYNCPROC(0,0,0,null);
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(1,completions);
    }

    private void endWhileSeeking(boolean success,boolean pause) throws Exception {
        Channel.entered=new CountDownLatch(1);
        Channel.proceed=new CountDownLatch(1);
        Channel.success=success;
        Channel.restarts=0;
        field("stream").setInt(player,1);
        field("logged").setBoolean(player,true);
        field("notified").setBoolean(player,true);
        player.seekTo(8000);
        try {
            assertTrue(Channel.entered.await(5,TimeUnit.SECONDS));
            end.SYNCPROC(0,1,0,null);
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals(0,completions);
            if(pause)player.pause();
        } finally {
            Channel.proceed.countDown();
        }
        ((ExecutorService)field("sharedWorker").get(null)).submit(()->{}).get(5,TimeUnit.SECONDS);
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(success&&!pause?1:0,Channel.restarts);
        assertEquals(!success&&!pause?1:0,completions);
    }
    @Test public void successfulSeekRestartsStoppedChannel() throws Exception {endWhileSeeking(true,false);}
    @Test public void failedSeekRetainsGenuineEnd() throws Exception {endWhileSeeking(false,false);}
    @Test public void pauseDuringSeekPreventsRestart() throws Exception {endWhileSeeking(true,true);}
}
