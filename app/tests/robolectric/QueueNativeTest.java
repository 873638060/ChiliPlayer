package car.salt.player;

import android.content.SharedPreferences;
import android.os.Build;
import android.os.Looper;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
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
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** One SDK per JVM. Deck and RustBridge must not be instrumented or shadowed. */
@RunWith(RobolectricTestRunner.class)
@LooperMode(LooperMode.Mode.PAUSED)
@ConscryptMode(ConscryptMode.Mode.OFF)
public abstract class QueueNativeTest {
    @Config(sdk=23,shadows={QueueFallbackTest.Audio.class,NativeEvents.class})
    public static final class Api23 extends QueueNativeTest { int sdk(){return 23;} }
    @Config(sdk=28,shadows={QueueFallbackTest.Audio.class,NativeEvents.class})
    public static final class Api28 extends QueueNativeTest { int sdk(){return 28;} }
    abstract int sdk();

    @Implements(Journal.class)
    public static class NativeEvents {
        // An asynchronous queue comparison may replace the last log immediately after step().
        static volatile boolean usedPrevious;
        @Implementation protected static void event(android.content.Context context,String message){
            QueueFallbackTest.Events.event(context,message);
            if(message.contains("已采用 Rust 上一首"))usedPrevious=true;
        }
    }

    private final List<Track> tracks=new ArrayList<>();
    private ServiceController<Deck> service;
    private SharedPreferences prefs;
    private Deck deck;
    private RustBridge bridge;

    @Before public void setUp()throws Exception{
        assertEquals(sdk(),Build.VERSION.SDK_INT);
        prefs=RuntimeEnvironment.getApplication().getSharedPreferences("deck",0);
        // Exercise the actual first-run default. No opt-in or strategy key is installed.
        assertFalse(prefs.contains(QueueStrategy.KEY));
        QueueFallbackTest.Events.last=null;
        NativeEvents.usedPrevious=false;
        QueueFallbackTest.Audio.started=null;
        fillTracks(7);
        start();
        assertEquals(QueueStrategy.RUST,deck.queueStrategy());
    }
    private void fillTracks(int size)throws Exception{
        for(int i=tracks.size();i<size;i++)tracks.add(new Track(new JSONObject().put("id","content://native.fixture/"+i)
                .put("title","Track "+i).put("duration",30000)));
    }
    private void start()throws Exception{
        service=Robolectric.buildService(Deck.class).create();
        deck=service.get();
        Field f=Deck.class.getDeclaredField("rust");
        f.setAccessible(true);
        bridge=(RustBridge)f.get(deck);
        until(()->deck.restored);
    }
    private void choose(String strategy){
        assertTrue(prefs.edit().putString(QueueStrategy.KEY,strategy).commit());
    }
    private void awaitDiagnosticRestore()throws Exception{
        assertEquals(QueueStrategy.COMPARE,deck.queueStrategy());
        until(()->QueueFallbackTest.Events.last!=null &&
                QueueFallbackTest.Events.last.contains("队列变更一致，操作=恢复"));
        assertTrue(bridge.enabled());
        assertFalse(deck.hasRustNext());
        assertEquals(0,deck.rustNextUses());
    }
    @After public void stop(){if(service!=null)service.destroy();service=null;}
    private void until(BooleanSupplier condition)throws Exception{
        for(int i=0;i<1000;i++){
            shadowOf(Looper.getMainLooper()).idle();
            if(condition.getAsBoolean())return;
            Thread.sleep(10);
        }
        fail("index="+deck.index+", uses="+deck.rustNextUses()+", bridge="+bridge.enabled()
                +", event="+QueueFallbackTest.Events.last);
    }
    private void playing(int source)throws Exception{
        until(deck::playing);
        assertEquals(source,deck.index);
        assertEquals(deck.current().id(),QueueFallbackTest.Audio.started);
    }
    private void prepared(int mode,int source)throws Exception{
        deck.mode=mode;
        deck.replace(tracks,source);
        playing(source);
        until(deck::hasRustNext);
        assertEquals(0,deck.rustNextUses());
    }
    private void advance(boolean natural,int expected)throws Exception{
        until(deck::hasRustNext);
        int before=deck.rustNextUses();
        deck.step(1,natural);
        playing(expected);
        assertEquals(before+1,deck.rustNextUses());
    }

    @Test public void manualAndAutomaticNextUseVerifiedDecisionsByDefault()throws Exception{
        prepared(0,0);
        advance(false,1);
        advance(true,2);
        deck.step(-1,false);
        playing(1);
        assertEquals(2,deck.rustNextUses());
    }

    @Test public void rustPreviousPopsActualHistoryThenWrapsWithoutHistory()throws Exception{
        prepared(0,0);
        // Neither history entry is the previous item in the displayed order.
        deck.select(4);playing(4);
        deck.select(2);playing(2);
        assertEquals(Arrays.asList(0,4),new ArrayList<>(deck.history));
        until(deck::hasRustNext);
        assertFalse(NativeEvents.usedPrevious);
        deck.step(-1,false);playing(4);
        assertTrue("Missing Rust previous-track adoption event",NativeEvents.usedPrevious);
        assertEquals(Arrays.asList(0),new ArrayList<>(deck.history));
        until(deck::hasRustNext);
        deck.step(-1,false);playing(0);
        assertTrue(deck.history.isEmpty());
        assertEquals(0,deck.cursor());
        until(deck::hasRustNext);
        deck.step(-1,false);playing(tracks.size()-1);
        assertTrue(deck.history.isEmpty());
        assertEquals(tracks.size()-1,deck.cursor());
        assertEquals(0,deck.rustNextUses());
        assertTrue(bridge.enabled());
    }

    @Test public void defaultSurvivesRestartAndExplicitRustIsPersistent()throws Exception{
        prepared(0,0);
        advance(false,1);
        deck.pauseTrack();
        stop();
        assertFalse(prefs.contains(QueueStrategy.KEY));
        start();
        assertEquals(QueueStrategy.RUST,deck.queueStrategy());
        advance(true,2);
        deck.pauseTrack();
        stop();
        choose(QueueStrategy.RUST);
        start();
        assertEquals(QueueStrategy.RUST,deck.queueStrategy());
        advance(false,3);
        deck.pauseTrack();
        stop();start();
        assertEquals(QueueStrategy.RUST,prefs.getString(QueueStrategy.KEY,null));
        assertEquals(QueueStrategy.RUST,deck.queueStrategy());
        advance(true,4);
    }

    @Test public void duplicateEndCallbackAdvancesJustOnce()throws Exception{
        prepared(0,0);
        QueueFallbackTest.Audio old=QueueFallbackTest.Audio.current;
        old.finish();
        playing(1);
        until(deck::hasRustNext);
        old.finish();
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(1,deck.index);
        assertEquals(1,deck.rustNextUses());
        assertEquals(Arrays.asList(0),new ArrayList<>(deck.history));
        assertTrue(deck.playing());
    }

    @Test public void diagnosticModeComparesButNeverConsumesNativeDecisions()throws Exception{
        prepared(0,0);
        choose(QueueStrategy.COMPARE);
        assertEquals(QueueStrategy.RUST,deck.queueStrategy());
        advance(false,1);
        deck.pauseTrack();
        stop();
        QueueFallbackTest.Events.last=null;
        start();
        awaitDiagnosticRestore();
        deck.step(1,false);
        playing(2);
        assertEquals(0,deck.rustNextUses());
        QueueFallbackTest.Audio.current.finish();
        playing(3);
        assertTrue(bridge.enabled());
        assertFalse(deck.hasRustNext());
        assertEquals(0,deck.rustNextUses());
    }

    @Test public void legacyPreferencesSelectComparisonOrPersistentRust()throws Exception{
        prepared(0,0);
        deck.pauseTrack();
        stop();
        choose("java");
        QueueFallbackTest.Events.last=null;
        start();
        awaitDiagnosticRestore();
        deck.step(1,false);
        playing(1);
        assertEquals(0,deck.rustNextUses());
        deck.pauseTrack();
        stop();
        choose("trial");
        start();
        assertEquals(QueueStrategy.RUST,deck.queueStrategy());
        advance(true,2);
        deck.pauseTrack();
        stop();start();
        assertEquals(QueueStrategy.RUST,deck.queueStrategy());
        advance(false,3);
    }

    @Test public void repeatOneHonorsPendingTrackThenRepeats()throws Exception{
        prepared(2,0);
        advance(true,0);
        deck.insert(tracks.get(5));
        advance(true,5);
        assertTrue(deck.explicitNext.isEmpty());
        advance(true,5);
        advance(false,1);
    }

    @Test public void shuffledBoundaryMatchesPreview()throws Exception{
        prepared(1,0);
        List<Integer> order=new ArrayList<>(deck.order);
        for(int i=1;i<order.size();i++)advance(false,order.get(i));
        int next=order.get(new Random(deck.revision.hashCode()).nextInt(order.size()-1));
        assertEquals(next,deck.nextIndex());
        advance(true,next);
        assertEquals(0,deck.cursor());
        assertEquals(order.get(order.size()-1),deck.history.peekLast());
    }

    @Test public void fullLibraryRestoresWithPendingSongsAcrossStrategies()throws Exception{
        fillTracks(2084);
        prepared(1,42);
        advance(false,deck.order.get(1));
        int first=deck.order.get(2083),second=deck.order.get(2082);
        deck.insert(tracks.get(first));
        deck.insert(tracks.get(second));
        until(deck::hasRustNext);
        List<Integer> order=new ArrayList<>(deck.order);
        String revision=deck.revision;
        deck.seek(18091);
        deck.pauseTrack();
        stop();
        choose(QueueStrategy.COMPARE);
        QueueFallbackTest.Events.last=null;
        start();
        awaitDiagnosticRestore();
        assertEquals(18091,deck.position());
        assertEquals(revision,deck.revision);
        assertEquals(order,deck.order);
        assertEquals(Arrays.asList(second,first),new ArrayList<>(deck.explicitNext));
        deck.step(1,true);
        playing(second);
        assertEquals(0,deck.rustNextUses());
        deck.pauseTrack();
        stop();
        choose(QueueStrategy.RUST);
        start();
        assertEquals(QueueStrategy.RUST,deck.queueStrategy());
        assertEquals(order,deck.order);
        assertEquals(second,deck.index);
        advance(false,first);
        assertTrue(deck.explicitNext.isEmpty());
    }

    @Test public void exceedingReplayLimitFallsBackUntilOrderFitsAgain()throws Exception{
        fillTracks(RustBridge.MAX_EDIT_SIZE);
        prepared(0,0);
        Track extra=new Track(new JSONObject().put("id","content://native.fixture/extra")
                .put("title","Extra").put("duration",30000));
        deck.insert(extra);
        assertEquals(RustBridge.MAX_EDIT_SIZE+1,deck.queue.size());
        assertFalse(deck.hasRustNext());
        deck.step(1,false);
        playing(1);
        assertEquals(extra.id(),deck.current().id());
        assertEquals(0,deck.rustNextUses());
        deck.remove(deck.queue.size()-1);
        assertEquals(RustBridge.MAX_EDIT_SIZE,deck.queue.size());
        advance(true,2);
    }

    @Test public void staleChoiceCannotSurviveRemovalWhileWorkerIsBusy()throws Exception{
        prepared(0,0);
        Field f=RustBridge.class.getDeclaredField("worker");
        f.setAccessible(true);
        CountDownLatch entered=new CountDownLatch(1),released=new CountDownLatch(1);
        ((ExecutorService)f.get(bridge)).execute(()->{
            entered.countDown();
            try{released.await();}catch(InterruptedException ex){Thread.currentThread().interrupt();}
        });
        try{
            assertTrue(entered.await(10,TimeUnit.SECONDS));
            deck.remove(1);
            assertFalse(deck.hasRustNext());
            deck.step(1,false);
            playing(1);
            assertEquals(tracks.get(2).id(),deck.current().id());
            assertEquals(0,deck.rustNextUses());
        }finally{released.countDown();}
        advance(false,2);
    }

    @Test public void closedBridgeFallsBackToKotlinAndRustResumesAfterRestart()throws Exception{
        prepared(0,0);
        advance(false,1);
        until(deck::hasRustNext);
        bridge.close();
        assertFalse(deck.hasRustNext());
        deck.step(1,true);
        playing(2);
        assertEquals(1,deck.rustNextUses());
        deck.insert(tracks.get(6));
        deck.seek(6137);
        deck.pauseTrack();
        List<Integer> order=new ArrayList<>(deck.order);
        stop();start();
        assertFalse(deck.playing());
        assertEquals(6137,deck.position());
        assertEquals(2,deck.index);
        assertEquals(order,deck.order);
        assertEquals(Arrays.asList(6),new ArrayList<>(deck.explicitNext));
        assertEquals(QueueStrategy.RUST,deck.queueStrategy());
        assertEquals(0,deck.rustNextUses());
        advance(false,6);
    }

    @Test public void realMismatchDisablesEarlierSuccessfulChoice()throws Exception{
        prepared(0,0);
        advance(false,1);
        until(deck::hasRustNext);
        // Local source was unreadable. A deliberately wrong expected action must disable the bridge.
        bridge.compareEnd(43,1000,20000,0,PlaybackEnd.ADVANCE);
        until(()->!bridge.enabled());
        assertFalse(deck.hasRustNext());
        deck.step(1,false);
        playing(2);
        assertEquals(1,deck.rustNextUses());
        deck.seek(9731);
        deck.pauseTrack();
        stop();start();
        assertFalse(deck.playing());
        assertEquals(2,deck.index);
        assertEquals(9731,deck.position());
    }
}
