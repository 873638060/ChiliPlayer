package car.salt.player;

import android.content.Context;
import android.content.Intent;
import android.media.AudioManager;
import android.media.AudioManager.OnAudioFocusChangeListener;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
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

/** Deliver callbacks in a controlled order while exercising Deck's actual decisions. */
@RunWith(RobolectricTestRunner.class)
@LooperMode(LooperMode.Mode.PAUSED)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(sdk={23,28},shadows={PlaybackInterruptionTest.Audio.class})
public class PlaybackInterruptionTest {
    @Implements(SoftPlayer.class)
    public static class Audio {
        @RealObject private SoftPlayer player;
        private SoftPlayer.Prepared prepared;
        private SoftPlayer.Failed failed;
        private SoftPlayer.Complete complete;
        private boolean playing;
        private int position;
        static Audio current;
        static int opens,starts;
        static volatile boolean readable;
        @Implementation protected static void warmup(Context context){}
        @Implementation protected void __constructor__(Context context){current=this;}
        @Implementation protected void setWakeMode(Context context,int mode){}
        @Implementation protected void setDataSource(Context context,Uri uri){}
        @Implementation protected void setOnPreparedListener(SoftPlayer.Prepared listener){prepared=listener;}
        @Implementation protected void setOnErrorListener(SoftPlayer.Failed listener){failed=listener;}
        @Implementation protected void setOnCompletionListener(SoftPlayer.Complete listener){complete=listener;}
        @Implementation protected void prepareAsync(){
            opens++;
            new Handler(Looper.getMainLooper()).post(()->{
                if(readable)prepared.run(player);else failed.run(player,1,-1);
            });
        }
        @Implementation protected String failureReason(){return "测试卷未就绪";}
        @Implementation protected void setGain(double gain){}
        @Implementation protected boolean setDucking(boolean duck){return true;}
        @Implementation protected int getDuration(){return 30000;}
        @Implementation protected int getCurrentPosition(){return position;}
        @Implementation protected void seekTo(int ms){position=ms;}
        @Implementation protected boolean isPlaying(){return playing;}
        @Implementation protected void start(){playing=true;starts++;}
        @Implementation protected void pause(){playing=false;}
        @Implementation protected void release(){playing=false;}
        void end(){playing=false;complete.run(player);}
    }

    private ServiceController<Deck> controller;
    private Deck deck;
    private File volume;

    @Before public void setup()throws Exception{
        Audio.current=null;
        Audio.opens=Audio.starts=0;
        Audio.readable=true;
        controller=Robolectric.buildService(Deck.class).create();
        deck=controller.get();
        until(()->deck.restored);
        deck.mode=0;
        volume=new File(deck.getCacheDir(),"fixture-volume");
        assertTrue(volume.mkdirs());
    }
    @After public void teardown(){if(controller!=null)controller.destroy();}
    private void idle(){shadowOf(Looper.getMainLooper()).idle();}
    private void until(BooleanSupplier condition)throws Exception{
        for(int i=0;i<500;i++){
            idle();
            if(condition.getAsBoolean())return;
            Thread.sleep(5);
        }
        fail(deck.playbackStatus()+" opens="+Audio.opens+" starts="+Audio.starts);
    }
    private Object field(String name)throws Exception{
        Field f=Deck.class.getDeclaredField(name);
        f.setAccessible(true);
        return f.get(deck);
    }
    private Track track(String name)throws Exception{
        Uri uri=Uri.parse(new File(volume,"Music/"+name).toURI().toASCIIString());
        shadowOf(deck.getContentResolver()).registerInputStreamSupplier(uri,()->{
            if(!Audio.readable)throw new IllegalArgumentException("Offline volume");
            return new ByteArrayInputStream(new byte[]{1,2,3});
        });
        return new Track(new JSONObject().put("id",uri.toString()).put("title",name).put("duration",30000));
    }
    private void start()throws Exception{
        deck.replace(Arrays.asList(track("a.flac"),track("b.flac")),0);
        if(Audio.readable)until(deck::playing);
    }

    @Test public void releasedPlayerCannotAdvanceNewSelection()throws Exception{
        start();
        Audio old=Audio.current;
        deck.select(1);until(deck::playing);
        deck.seek(12500);
        old.end();idle();
        assertEquals(1,deck.index);
        assertEquals(12500,deck.position());
        assertEquals(2,Audio.starts);
        assertTrue(deck.playing());
    }
    private void lateEndDuringPause(boolean transientLoss)throws Exception{
        start();
        deck.seek(29990);
        Audio old=Audio.current;
        if(transientLoss)deck.focusChanged(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT);
        else deck.pauseTrack();
        old.end();idle();
        assertEquals(0,deck.index);
        assertEquals(29990,deck.mark);
        assertEquals(transientLoss,deck.want);
        assertFalse(deck.playing());
        assertEquals(1,Audio.starts);
        if(transientLoss)deck.focusChanged(AudioManager.AUDIOFOCUS_GAIN);
        else deck.resumeTrack();
        until(deck::playing);
        Audio.current.end();
        until(()->deck.index==1&&deck.playing());
        assertEquals(3,Audio.starts);
    }
    @Test public void lateEndAfterPauseCannotRestartPlayback()throws Exception{lateEndDuringPause(false);}
    @Test public void lateEndDuringTransientLossCannotRetakeFocus()throws Exception{lateEndDuringPause(true);}

    private void pendingRead(boolean seek)throws Exception{
        start();
        deck.seek(8000);
        Audio.current.end();
        // Let the serial reader post its decision without dispatching it on the main looper.
        ((ExecutorService)field("reader")).submit(()->{}).get(5,TimeUnit.SECONDS);
        if(seek)deck.seek(17500);
        else {deck.pauseTrack();deck.resumeTrack();}
        until(deck::playing);
        assertEquals(0,deck.index);
        assertEquals(seek?17500:8000,deck.mark);
        assertEquals(deck.mark,deck.position());
        assertTrue(deck.playing());
        assertEquals(2,Audio.starts);
    }
    @Test public void seekSupersedesPendingSourceCheck()throws Exception{pendingRead(true);}
    @Test public void pauseAndResumeSupersedePendingSourceCheck()throws Exception{pendingRead(false);}

    @Test public void focusLossAndSeekWhileCheckingDoNotStartBeforeGain()throws Exception{
        start();
        deck.seek(8000);
        Audio.current.end();
        ((ExecutorService)field("reader")).submit(()->{}).get(5,TimeUnit.SECONDS);
        deck.focusChanged(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT);
        deck.seek(17000);
        idle();
        assertFalse(deck.playing());
        assertEquals(1,Audio.starts);
        deck.focusChanged(AudioManager.AUDIOFOCUS_GAIN);
        until(deck::playing);
        assertEquals(0,deck.index);
        assertEquals(17000,deck.position());
        assertEquals(2,Audio.starts);
    }

    @Test public void shutdownFreezesLastPositionDespiteLateMediaCommands()throws Exception{
        start();
        deck.seek(17400);
        deck.sendBroadcast(new Intent(Intent.ACTION_SHUTDOWN));
        idle();
        deck.step(1,false);
        deck.seek(400);
        deck.resumeTrack();
        idle();
        assertEquals(0,deck.index);
        assertEquals(17400,deck.mark);
        assertEquals(1,Audio.starts);
        assertFalse(deck.playing());
    }

    @Test public void onlyCurrentFocusRequestCanPauseNewPlayback()throws Exception{
        start();
        OnAudioFocusChangeListener old=(OnAudioFocusChangeListener)field("focusListener");
        old.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS);
        deck.pauseTrack();deck.resumeTrack();
        old.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS);
        idle();
        assertTrue(deck.playing());
        assertEquals(2,Audio.starts);
        ((OnAudioFocusChangeListener)field("focusListener")).onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS);
        idle();
        assertFalse(deck.playing());
        assertFalse(deck.want);
    }

    private void lateMount(boolean shutdown)throws Exception{
        Audio.readable=false;
        start();
        for(int delay:new int[]{300,700,1500}){
            until(()->deck.playbackStatus().contains("等待存储就绪"));
            shadowOf(Looper.getMainLooper()).idleFor(delay,TimeUnit.MILLISECONDS);
        }
        until(()->!deck.want);
        assertEquals(4,Audio.opens);
        if(shutdown){deck.sendBroadcast(new Intent(Intent.ACTION_SHUTDOWN));idle();}
        Audio.readable=true;
        Uri root=Uri.parse(volume.toURI().toASCIIString());
        for(int i=0;i<2;i++){
            deck.sendBroadcast(new Intent(Intent.ACTION_MEDIA_MOUNTED,root));
            idle();
        }
        shadowOf(Looper.getMainLooper()).idleFor(3000,TimeUnit.MILLISECONDS);
        assertEquals(shutdown?4:5,Audio.opens);
        assertEquals(shutdown?0:1,Audio.starts);
        assertEquals(!shutdown,deck.playing());
        assertEquals(!shutdown,deck.want);
        assertEquals(0,deck.index);
    }
    @Test public void shutdownCancelsLateMountAfterRetries()throws Exception{lateMount(true);}
    @Test public void lateMountWithoutShutdownRestartsOnce()throws Exception{lateMount(false);}
}
