package car.salt.player;

import android.content.Context;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.ConscryptMode;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.annotation.LooperMode;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Exercise Home's real rendering and catalog import without starting the audio service or making HTTP requests. */
@RunWith(RobolectricTestRunner.class)
@LooperMode(LooperMode.Mode.PAUSED)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(sdk={23,28},shadows={HomeNullabilityTest.Account.class,HomeNullabilityTest.Replies.class})
public class HomeNullabilityTest {
    private static final String BASE="https://fixture.invalid";
    private static final String USER="fixture";
    private Home home;

    // Kotlin calls Server.Companion.load directly. Leave the Android keystore out of this fixture.
    @Implements(Server.Companion.class)
    public static class Account {
        @Implementation protected Server load(Context context)throws Exception{
            return new Server(BASE,USER,"unused");
        }
    }

    @Implements(Server.class)
    public static class Replies {
        static volatile boolean legacy,includeAlbum;
        static volatile int listCalls,albumCalls;

        @Implementation protected JSONObject call(String action,String[] params)throws Exception{
            if("getAlbumList2".equals(action)||"getAlbumList".equals(action)){
                listCalls++;
                if(legacy&&"getAlbumList2".equals(action))throw new Server.ReplyError("HTTP 404");
                JSONObject page=new JSONObject();
                if(includeAlbum)page.put("album",new JSONArray().put(new JSONObject().put("id","empty")));
                return new JSONObject().put("getAlbumList2".equals(action)?"albumList2":"albumList",page);
            }
            if("getAlbum".equals(action)){
                albumCalls++;
                return new JSONObject().put("album",new JSONObject().put("id","empty"));
            }
            throw new IllegalArgumentException(action);
        }
    }

    @Before public void setUp(){
        Replies.legacy=Replies.includeAlbum=false;
        Replies.listCalls=Replies.albumCalls=0;
        home=Robolectric.buildActivity(Home.class).get();
        home.setTheme(android.R.style.Theme_Material_Light_NoActionBar);
        home.libraryReady=true;
    }

    @After public void tearDown(){
        home.io.shutdownNow();
        home.timer.removeCallbacksAndMessages(null);
    }

    private boolean containsText(View view,String text){
        if(view instanceof TextView&&text.contentEquals(((TextView)view).getText()))return true;
        if(view instanceof ViewGroup){
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++){
                if(containsText(group.getChildAt(i),text))return true;
            }
        }
        return false;
    }

    @Test public void firstEmptyLibraryAndUnboundPlayerShowPlaceholders(){
        home.render();
        assertEquals("尚未播放",home.mini.getText().toString());
        assertTrue(containsText(home.root,"选择音乐文件夹"));
        home.go("播放");
        assertTrue(containsText(home.root,"请先选择歌曲"));
        assertNull(home.rendered);
        assertNull(home.seek);
    }

    @Test public void firstPlayerRenderInstallsIconBeforeArtworkArrives()throws Exception{
        Deck deck=Robolectric.buildService(Deck.class).get();
        home.deck=deck;
        deck.restored=true;
        Track t=new Track(new JSONObject().put("id","content://home.fixture/one").put("title","One"));
        deck.queue.add(t);
        deck.order.add(0);
        // A brand-new player ImageView has no drawable when update() runs for the first time.
        home.go("播放");
        assertSame(t,home.rendered);
        assertNotNull(home.art.getDrawable());
        assertNotNull(home.playSymbol.getDrawable());
        assertEquals("播放",home.playIcon.getContentDescription().toString());
        deck.want=true;
        home.update();
        assertEquals("暂停",home.playIcon.getContentDescription().toString());
    }

    private void importEmptyCatalog()throws Exception{
        // Only the simulated app's owner fields are needed by CatalogStore.save.
        assertTrue(home.getSharedPreferences("account",0).edit()
                .putString("base",BASE).putString("user",USER).commit());
        home.loadAlbums(0);
        for(int i=0;i<500&&home.remoteBusy;i++){
            shadowOf(Looper.getMainLooper()).idle();
            if(home.remoteBusy)Thread.sleep(10);
        }
        assertFalse("Import did not finish",home.remoteBusy);
        assertTrue(home.serverNote,home.catalogComplete);
        assertEquals("暂无歌曲",home.serverNote);
        assertTrue(home.remote.isEmpty());
        assertNull(home.pendingCatalog);
        CatalogStore.Snapshot saved=CatalogStore.load(home);
        assertTrue(saved.error,saved.found);
        assertTrue(saved.complete);
        assertTrue(saved.songs.isEmpty());
    }

    @Test public void missingAlbumArrayEndsPagination()throws Exception{
        importEmptyCatalog();
        assertEquals(1,Replies.listCalls);
        assertEquals(0,Replies.albumCalls);
    }

    @Test public void legacyPageWithoutAlbumArrayAlsoEndsPagination()throws Exception{
        Replies.legacy=true;
        importEmptyCatalog();
        assertEquals(2,Replies.listCalls);
        assertEquals(0,Replies.albumCalls);
    }

    @Test public void albumWithoutSongArrayIsEmptyAndComplete()throws Exception{
        Replies.includeAlbum=true;
        importEmptyCatalog();
        assertEquals(1,Replies.listCalls);
        assertEquals(1,Replies.albumCalls);
    }
}
