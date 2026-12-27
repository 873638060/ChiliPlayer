package car.salt.player;

import android.content.Context;
import android.content.Intent;
import android.os.Looper;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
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
import car.salt.player.PlaybackInterruptionTest.Audio;

/** Hold the restore job off the main thread until the first commands have arrived. */
@RunWith(RobolectricTestRunner.class)
@LooperMode(LooperMode.Mode.PAUSED)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(sdk={23,28},shadows={Audio.class})
public class QueueStartupTest {
    private final CountDownLatch release=new CountDownLatch(1);
    private ExecutorService writer;
    private ServiceController<Deck> controller;
    private Deck deck;
    private List<Track> tracks;

    private Track track(String name)throws Exception{
        return new Track(new JSONObject().put("id","content://startup.fixture/"+name)
                .put("title",name).put("duration",30000));
    }
    private void create(){
        controller=Robolectric.buildService(Deck.class).create();
        deck=controller.get();
    }
    @Before public void setup()throws Exception{
        Audio.current=null;
        Audio.opens=Audio.starts=0;
        Audio.readable=true;
        Context context=RuntimeEnvironment.getApplication();
        tracks=Arrays.asList(track("A"),track("B"),track("C"),track("D"));
        JSONObject saved=new JSONObject().put("queue",Track.pack(tracks))
                .put("order",new JSONArray(Arrays.asList(0,1,2,3))).put("index",0)
                .put("mark",4700).put("mode",0).put("revision","cold");
        Store.save(context,"deck-snapshot",saved.toString().getBytes(StandardCharsets.UTF_8));
        Field field=Deck.class.getDeclaredField("writer");
        field.setAccessible(true);
        writer=(ExecutorService)field.get(null);
        writer.execute(()->{
            try{release.await(15,TimeUnit.SECONDS);}
            catch(InterruptedException e){Thread.currentThread().interrupt();}
        });
        create();
        assertFalse(deck.restored);
    }
    @After public void stop()throws Exception{
        release.countDown();
        if(controller!=null)controller.destroy();
        writer.submit(()->{}).get(5,TimeUnit.SECONDS);
    }
    private void idle(){shadowOf(Looper.getMainLooper()).idle();}
    private void restored()throws Exception{
        release.countDown();
        writer.submit(()->{}).get(5,TimeUnit.SECONDS);
        idle();
        assertTrue(deck.restored);
    }
    private void command(String action){
        deck.onStartCommand(new Intent(deck,Deck.class).setAction(action),0,1);
    }
    private void restart()throws Exception{
        controller.destroy();
        create();
        restored();
    }
    private void started(String title,int mark){
        assertEquals(title,deck.current().title());
        assertEquals(mark,deck.position());
        assertTrue(deck.playing());
        assertEquals(1,Audio.opens);
        assertEquals(1,Audio.starts);
    }

    @Test public void notificationToggleResumesSavedPosition()throws Exception{
        command("toggle");
        restored();
        started("A",4700);
    }

    @Test public void partialQueueCannotTriggerStartupPlayback()throws Exception{
        byte[] partial=new JSONObject().put("queue",Track.pack(tracks)).put("index",1)
                .toString().getBytes(StandardCharsets.UTF_8);
        Store.write(new java.io.File(deck.getFilesDir(),"deck-snapshot"),partial);
        Store.write(new java.io.File(deck.getFilesDir(),"deck-snapshot.good"),partial);
        command("toggle");
        restored();
        assertNull(deck.current());
        assertFalse(deck.playing());
        assertEquals(0,Audio.opens);
        assertFalse(deck.message.isEmpty());
    }

    @Test public void notificationNextKeepsHistoryAndOpensOnlyLastTrack()throws Exception{
        command("next");command("next");
        restored();
        started("C",0);
        assertEquals(Arrays.asList(0,1),new ArrayList<>(deck.history));
        restart();
        assertEquals("C",deck.current().title());
        assertFalse(deck.playing());
    }

    @Test public void selectionAndInsertionUseTheOriginalListAndKeepOrder()throws Exception{
        List<Track> selection=new ArrayList<>(Arrays.asList(track("X"),track("Y")));
        deck.replace(selection,1);
        selection.clear();
        deck.insert(track("Z"));
        command("next");
        restored();
        started("Z",0);
        assertEquals(3,deck.queue.size());
        assertEquals("X",deck.queue.get(0).title());
        assertEquals("Y",deck.queue.get(1).title());
        assertTrue(deck.explicitNext.isEmpty());
        restart();
        assertEquals("Z",deck.current().title());
    }

    @Test public void laterPauseWinsWithoutEvenOpeningTheStream()throws Exception{
        deck.resumeTrack();
        deck.step(-1,false);
        deck.seek(12800);
        deck.pauseTrack();
        restored();
        assertEquals("D",deck.current().title());
        assertFalse(deck.want);
        assertEquals(0,Audio.opens);
        restart();
        assertEquals("D",deck.current().title());
        assertEquals(12800,deck.position());
        assertFalse(deck.playing());
    }

    @Test public void secondToggleCancelsPendingPlay()throws Exception{
        command("next");command("toggle");
        restored();
        assertEquals(1,deck.index);
        assertFalse(deck.want);
        assertEquals(0,Audio.opens);
    }

    @Test public void rapidStartupNavigationOpensOnce()throws Exception{
        for(int i=0;i<32;i++)command("next");
        restored();
        started("A",0);
        assertEquals(32,deck.history.size());
    }

    @Test public void overflowCancelsTheWholeBatchWithoutLosingTheOriginalQueue()throws Exception{
        deck.replace(Arrays.asList(track("X"),track("Y")),0);
        for(int i=0;i<64;i++)command("next");
        deck.pauseTrack();
        restored();
        assertEquals(4,deck.queue.size());
        assertEquals(4700,deck.position());
        assertEquals(0,Audio.opens);
        command("next");idle();
        started("B",0);
    }

    @Test public void startupEditsAndExplicitSelectionAreOrdered()throws Exception{
        deck.select(3);
        deck.remove(1);
        deck.seek(8000);
        deck.resumeTrack();
        restored();
        started("D",8000);
        assertEquals(2,deck.index);
        assertEquals(3,deck.queue.size());
    }

    @Test public void shutdownBeforeRestoreDiscardsAllStartupWork()throws Exception{
        command("next");
        deck.sendBroadcast(new Intent(Intent.ACTION_SHUTDOWN));
        idle();
        release.countDown();
        writer.submit(()->{}).get(5,TimeUnit.SECONDS);
        idle();
        restart();
        assertEquals(0,Audio.opens);
        assertEquals(0,deck.index);
        assertEquals(4700,deck.position());
    }

    @Test public void shutdownRejectsQueueEditsAndPreservesLastCheckpoint()throws Exception{
        restored();
        deck.resumeTrack();idle();
        deck.seek(13300);
        deck.sendBroadcast(new Intent(Intent.ACTION_SHUTDOWN));idle();
        deck.cycleMode();deck.replace(tracks,2);deck.shuffle(tracks);
        deck.insert(track("E"));deck.select(1);deck.remove(0);deck.clearQueue();
        command("next");command("toggle");deck.pauseTrack();
        restart();
        assertEquals("cold",deck.revision);
        assertEquals(0,deck.mode);
        assertEquals(4,deck.queue.size());
        assertEquals("A",deck.current().title());
        assertEquals(13300,deck.position());
        assertFalse(deck.playing());
        assertEquals(1,Audio.starts);
    }

    @Test public void staleReferencesCannotRewriteARecreatedService()throws Exception{
        restored();
        Deck stale=deck;
        restart();
        stale.replace(tracks,3);
        stale.clearQueue();
        restart();
        assertEquals(4,deck.queue.size());
        assertEquals(4700,deck.position());
        assertEquals("cold",deck.revision);
    }
}
