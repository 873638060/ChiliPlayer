package car.salt.player;

import android.content.Intent;
import android.content.UriPermission;
import android.net.Uri;
import android.os.Looper;
import android.provider.DocumentsContract;
import java.io.File;
import java.util.Arrays;
import java.util.HashSet;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.ConscryptMode;
import org.robolectric.annotation.LooperMode;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@LooperMode(LooperMode.Mode.PAUSED)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(sdk={23,28},instrumentedPackages={"car.salt.player"})
public class FolderGrantTest {
    private static final int READ=Intent.FLAG_GRANT_READ_URI_PERMISSION;
    private static final int WRITE=Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
    private final Uri first=DocumentsContract.buildTreeDocumentUri("test.music","primary:Music");
    private final Uri other=DocumentsContract.buildTreeDocumentUri("test.music","primary:Music2");
    private Home home;

    @Before public void setUp()throws Exception{
        home=Robolectric.buildActivity(Home.class).get();
        home.setTheme(android.R.style.Theme_Material_Light_NoActionBar);
        home.libraryReady=true;
        home.deck=Robolectric.buildService(Deck.class).get();
        home.deck.restored=true;
        home.page="扫描音乐";
        addFolders();
        home.local.add(track(first));
        home.local.add(track(other));
    }
    @After public void tearDown(){
        home.io.shutdownNow();
        home.timer.removeCallbacksAndMessages(null);
    }
    private void addFolders(){
        home.saveFolders(new HashSet<>(Arrays.asList(first.toString(),other.toString())));
        home.getContentResolver().takePersistableUriPermission(first,READ);
        home.getContentResolver().takePersistableUriPermission(other,READ);
    }
    private Track track(Uri uri)throws Exception{
        String doc=DocumentsContract.getTreeDocumentId(uri)+"/silence.flac";
        return new Track(new JSONObject().put("tree",uri.toString())
                .put("id",DocumentsContract.buildDocumentUriUsingTree(uri,doc).toString()));
    }
    private int modes(Uri uri){
        synchronized(Home.scanLock){
            for(UriPermission grant:home.getContentResolver().getPersistedUriPermissions())
                if(grant.getUri().equals(uri))return (grant.isReadPermission()?READ:0)|(grant.isWritePermission()?WRITE:0);
            return 0;
        }
    }
    private void until(BooleanSupplier condition)throws Exception{
        for(int i=0;i<500;i++){
            shadowOf(Looper.getMainLooper()).idle();
            if(condition.getAsBoolean())return;
            Thread.sleep(10);
        }
        fail("Timed out waiting for folder operation");
    }
    private void remove()throws Exception{
        home.removeFolder(first.toString());
        until(()->!home.scanning);
    }
    private void clearQueue(){
        home.deck.queue.clear();
        home.deck.revision=UUID.randomUUID().toString();
        home.changed();
    }
    @Test public void removesOnlySelectedTreeReadGrantAndLibraryRows()throws Exception{
        home.getContentResolver().takePersistableUriPermission(first,WRITE);
        home.deck.queue.add(track(other));
        remove();
        until(()->modes(first)==WRITE);
        assertEquals(READ,modes(other));
        assertTrue(home.folders().contains(other.toString()));
        assertFalse(home.folders().contains(first.toString()));
        assertEquals(1,home.local.size());
        assertEquals(other.toString(),Library.load(home,"library").getJSONObject(0).getString("tree"));
    }
    @Test public void keepsLegacyQueuedDocumentUntilQueueChanges()throws Exception{
        Track legacy=track(first);
        legacy.data.remove("tree");
        home.deck.queue.add(legacy);
        remove();
        assertEquals(READ,modes(first));
        clearQueue();
        until(()->modes(first)==0);
        assertEquals(READ,modes(other));
    }
    @Test public void readdingFolderCancelsDeferredRelease()throws Exception{
        home.deck.queue.add(track(first));
        remove();
        addFolders();
        clearQueue();
        assertEquals(READ,modes(first));
        assertTrue(home.folders().contains(first.toString()));
    }
    @Test public void waitsForRestoredQueueBeforeRelease()throws Exception{
        home.deck.restored=false;
        remove();
        assertEquals(READ,modes(first));
        home.deck.restored=true;
        home.changed();
        until(()->modes(first)==0);
    }
    @Test public void revokedGrantDoesNotPreventRemovingFolder()throws Exception{
        home.getContentResolver().releasePersistableUriPermission(first,READ);
        remove();
        assertFalse(home.folders().contains(first.toString()));
        assertEquals(READ,modes(other));
    }
    @Test public void failedLibraryWritePreservesFolderAndPermission()throws Exception{
        Store.write(new File(home.getFilesDir(),"library"),new byte[]{'!'});
        remove();
        assertTrue(home.folders().contains(first.toString()));
        assertEquals(2,home.local.size());
        assertEquals(READ,modes(first));
    }
}
