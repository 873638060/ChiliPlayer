package car.salt.player;

import android.content.Context;
import android.os.Looper;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.ConscryptMode;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.annotation.LooperMode;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@LooperMode(LooperMode.Mode.PAUSED)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(sdk={23,28},instrumentedPackages={"car.salt.player"},shadows={QueueRestoreTest.NoAudio.class})
public class QueueRestoreTest {
    @Implements(SoftPlayer.class)
    public static class NoAudio {
        @Implementation protected static void warmup(Context context) {}
    }

    private ServiceController<Deck> controller;
    private Deck deck;

    @Before public void startService() throws Exception {
        controller=Robolectric.buildService(Deck.class).create();
        deck=controller.get();
        for(int i=0;i<1000;i++){
            shadowOf(Looper.getMainLooper()).idle();
            if(deck.restored)return;
            Thread.sleep(10);
        }
        fail("Queue restore timed out");
    }

    @After public void stopService(){
        if(controller!=null)controller.destroy();
        controller=null;
    }

    @Test public void sevenTracksSurviveServiceRestart() throws Exception {
        roundTrip(7);
    }

    @Test public void fullLibrarySurvivesServiceRestart() throws Exception {
        roundTrip(2084);
    }

    private void roundTrip(int size) throws Exception {
        assertTrue(deck.queue.isEmpty());
        List<Integer> order=new ArrayList<>();
        for(int i=0;i<size;i++){
            order.add(i);
            deck.queue.add(new Track(new JSONObject().put("id","content://queue.fixture/"+i)
                    .put("title","Track "+i).put("duration",225000)));
        }
        Collections.shuffle(order,new Random(88000L+size));
        int current=order.get(2), first=order.get(size-1), second=order.get(size-2);
        List<Integer> history=Arrays.asList(order.get(0),order.get(1),order.get(0),order.get(1));
        deck.mode=1;
        deck.index=current;
        deck.history.addAll(history);
        deck.restoreOrder(new JSONArray(order));
        // Promote upcoming songs, keeping the original library size and source indices.
        deck.insert(deck.queue.get(first));
        deck.insert(deck.queue.get(second));
        order.subList(size-2,size).clear();
        order.addAll(3,Arrays.asList(second,first));
        assertEquals(order,deck.order);
        assertEquals(second,deck.nextIndex());
        String revision=deck.revision;
        deck.seek(189609);

        // Deck serializes writes and the following restore on the same writer.
        stopService();
        startService();
        JSONObject snapshot=(JSONObject)Store.readJson(deck,"deck-snapshot");
        JSONObject checkpoint=(JSONObject)Store.readJson(deck,"deck-position");
        assertEquals(revision,snapshot.getString("revision"));
        assertEquals(revision,checkpoint.getString("revision"));
        assertEquals(0,snapshot.getInt("mark"));
        assertEquals(189609,checkpoint.getInt("mark"));

        assertEquals(revision,deck.revision);
        assertEquals(size,deck.queue.size());
        for(int i=0;i<size;i++)assertEquals("content://queue.fixture/"+i,deck.queue.get(i).id());
        assertEquals(order,deck.order);
        assertEquals(history,new ArrayList<>(deck.history));
        assertEquals(Arrays.asList(second,first),new ArrayList<>(deck.explicitNext));
        assertEquals(current,deck.index);
        assertEquals(2,deck.cursor());
        assertEquals(1,deck.mode);
        assertEquals(second,deck.nextIndex());
        assertEquals(189609,deck.position());
        assertFalse(deck.playing());
    }
}
