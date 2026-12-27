package car.salt.player;

import android.content.Context;
import android.os.Looper;
import java.io.File;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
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
import org.robolectric.annotation.Config;
import org.robolectric.annotation.ConscryptMode;
import org.robolectric.annotation.LooperMode;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Exercise Deck and the real files in a fresh simulated app directory. */
@RunWith(RobolectricTestRunner.class)
@LooperMode(LooperMode.Mode.PAUSED)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(sdk={23,28},shadows={QueueRestoreTest.NoAudio.class})
public class CheckpointRecoveryTest {
    private static final String SNAPSHOT="deck-snapshot", POSITION="deck-position";
    private static final String REV="fixture-revision";
    private static final List<Integer> ORDER=Arrays.asList(3,1,4,0,2);
    private static final List<Integer> HISTORY=Arrays.asList(3,2,3);
    private static final byte[] BAD_MAIN="{broken-main".getBytes(StandardCharsets.UTF_8);
    private static final byte[] BAD_COPY="{broken-backup".getBytes(StandardCharsets.UTF_8);
    private File dir;
    private ServiceController<Deck> service;
    private Deck deck;

    @Before public void setup(){
        Context app=RuntimeEnvironment.getApplication();
        dir=app.getFilesDir();
        assertFalse(app.getSharedPreferences("deck",0).contains(QueueStrategy.KEY));
    }

    private JSONObject snapshot()throws Exception{
        JSONArray tracks=new JSONArray();
        for(int i=0;i<5;i++)tracks.put(new JSONObject().put("id","content://checkpoint/"+i)
                .put("title","Track "+i).put("duration",30000));
        return new JSONObject().put("queue",tracks).put("order",new JSONArray(ORDER))
                .put("revision",REV).put("mode",0).put("index",1).put("mark",4711)
                .put("next",new JSONArray(Arrays.asList(4,0))).put("history",new JSONArray(HISTORY));
    }
    private JSONObject checkpoint()throws Exception{
        return new JSONObject().put("revision",REV).put("mode",0).put("index",4)
                .put("mark",8321).put("next",new JSONArray().put(0))
                .put("history",new JSONArray(Arrays.asList(3,1)));
    }
    private void write(String name,Object data)throws Exception{
        byte[] bytes=data instanceof byte[]?(byte[])data:data.toString().getBytes(StandardCharsets.UTF_8);
        Files.write(new File(dir,name).toPath(),bytes);
    }
    private void damagedPair(String name)throws Exception{
        write(name,BAD_MAIN);
        write(name+".good",BAD_COPY);
    }
    private void originalsIntact(String name)throws Exception{
        assertArrayEquals(BAD_MAIN,Files.readAllBytes(new File(dir,name).toPath()));
        assertArrayEquals(BAD_COPY,Files.readAllBytes(new File(dir,name+".good").toPath()));
    }
    private boolean containsBytes(File folder,byte[] target)throws Exception{
        File[] files=folder.listFiles();
        assertNotNull(files);
        for(File f:files){
            if(f.isDirectory()){
                if(containsBytes(f,target))return true;
            }else if(f.length()==target.length&&Arrays.equals(target,Files.readAllBytes(f.toPath())))return true;
        }
        return false;
    }
    private void start()throws Exception{
        service=Robolectric.buildService(Deck.class).create();
        deck=service.get();
        assertEquals(QueueStrategy.RUST,deck.queueStrategy());
        for(int i=0;i<1000;i++){
            shadowOf(Looper.getMainLooper()).idle();
            if(deck.restored)return;
            Thread.sleep(5);
        }
        fail("Queue restore timed out");
    }
    @After public void stop()throws Exception{
        if(service==null)return;
        service.destroy();
        service=null;
        // Wait for the final checkpoint, including if the test only inspected the files.
        Field writer=Deck.class.getDeclaredField("writer");
        writer.setAccessible(true);
        ((ExecutorService)writer.get(null)).submit(()->{}).get(10,TimeUnit.SECONDS);
    }
    private void assertSnapshot(int mark){
        assertEquals(REV,deck.revision);
        assertEquals(5,deck.queue.size());
        for(int i=0;i<5;i++)assertEquals("content://checkpoint/"+i,deck.queue.get(i).id());
        assertEquals(ORDER,deck.order);
        assertEquals(1,deck.index);
        assertEquals(0,deck.mode);
        assertEquals(mark,deck.position());
        assertEquals(Arrays.asList(4,0),new ArrayList<>(deck.explicitNext));
        assertEquals(HISTORY,new ArrayList<>(deck.history));
        assertEquals(4,deck.nextIndex());
        assertFalse(deck.playing());
    }

    @Test public void unreadablePositionPairPreservesOrderAndAllowsNewProgress()throws Exception{
        write(SNAPSHOT,snapshot());
        damagedPair(POSITION);
        start();
        originalsIntact(POSITION);
        assertSnapshot(4711);
        deck.seek(17953);
        stop();
        start();
        assertSnapshot(17953);
        assertTrue("lost main bytes",containsBytes(dir,BAD_MAIN));
        assertTrue("lost backup bytes",containsBytes(dir,BAD_COPY));
    }

    @Test public void unreadablePositionUsesMatchingGoodCopy()throws Exception{
        write(SNAPSHOT,snapshot());
        write(POSITION,BAD_MAIN);
        write(POSITION+".good",checkpoint());
        start();
        assertEquals(REV,deck.revision);
        assertEquals(ORDER,deck.order);
        assertEquals(4,deck.index);
        assertEquals(8321,deck.position());
        assertEquals(Arrays.asList(0),new ArrayList<>(deck.explicitNext));
        assertEquals(Arrays.asList(3,1),new ArrayList<>(deck.history));
    }

    @Test public void anotherRevisionCannotReplaceSnapshotPosition()throws Exception{
        write(SNAPSHOT,snapshot());
        write(POSITION,checkpoint().put("revision","older-revision"));
        start();
        assertSnapshot(4711);
    }

    @Test public void arrayCannotReplaceSnapshotPosition()throws Exception{
        write(SNAPSHOT,snapshot());
        write(POSITION,new JSONArray());
        start();
        assertSnapshot(4711);
    }

    @Test public void wrongFieldTypesCannotPartiallyReplaceSnapshot()throws Exception{
        write(SNAPSHOT,snapshot());
        write(POSITION,checkpoint().put("mark","unavailable").put("next",new JSONObject()));
        start();
        assertSnapshot(4711);
    }

    @Test public void invalidIndexCannotDisplaceAUsableBackupOnSave()throws Exception{
        write(SNAPSHOT,snapshot());
        write(POSITION,checkpoint().put("index",5));
        write(POSITION+".good",checkpoint());
        start();
        assertEquals(4,deck.index);
        assertEquals(8321,deck.position());
        deck.seek(13321);
        // Wait for this one write without triggering the onDestroy checkpoint.
        Field writer=Deck.class.getDeclaredField("writer");
        writer.setAccessible(true);
        ((ExecutorService)writer.get(null)).submit(()->{}).get(10,TimeUnit.SECONDS);
        JSONObject backup=(JSONObject)Store.checkedJson(new File(dir,POSITION+".good"));
        assertEquals(4,backup.getInt("index"));
        assertEquals(8321,backup.getInt("mark"));
    }

    @Test public void malformedJsonObjectsArePreservedBeforeRepair()throws Exception{
        write(SNAPSHOT,snapshot());
        byte[] badIndex=checkpoint().put("index",-1).toString().getBytes(StandardCharsets.UTF_8);
        byte[] badHistory=checkpoint().put("history","broken").toString().getBytes(StandardCharsets.UTF_8);
        write(POSITION,badIndex);
        write(POSITION+".good",badHistory);
        start();
        assertSnapshot(4711);
        deck.seek(3107);
        stop();start();
        assertSnapshot(3107);
        assertTrue(containsBytes(dir,badIndex));
        assertTrue(containsBytes(dir,badHistory));
    }

    @Test public void unreadableQueuePairIsNeverOverwrittenWithAnEmptyList()throws Exception{
        damagedPair(SNAPSHOT);
        write(POSITION,checkpoint());
        start();
        assertTrue(deck.queue.isEmpty());
        assertNull(deck.current());
        originalsIntact(SNAPSHOT);
        deck.cycleMode();
        stop();
        originalsIntact(SNAPSHOT);
        JSONObject original=(JSONObject)Store.checkedJson(new File(dir,POSITION));
        assertEquals(REV,original.getString("revision"));
        assertEquals(8321,original.getInt("mark"));
    }

    @Test public void legacyPendingFiltersCurrentAndDuplicatesButKeepsRepeatedHistory()throws Exception{
        JSONObject legacy=snapshot().put("next",new JSONArray(Arrays.asList(4,4,1,3,4)));
        legacy.remove("order");
        write(SNAPSHOT,legacy);
        start();
        assertEquals(Arrays.asList(4,3),new ArrayList<>(deck.explicitNext));
        assertEquals(Arrays.asList(0,1,4,3,2),deck.order);
        assertEquals(HISTORY,new ArrayList<>(deck.history));
        assertEquals(4,deck.nextIndex());
    }
}
