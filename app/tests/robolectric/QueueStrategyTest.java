package car.salt.player;

import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.BooleanSupplier;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.*;
import org.robolectric.shadows.ShadowAlertDialog;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** The default runner has no host JNI library. Only the audio device is simulated. */
@RunWith(RobolectricTestRunner.class)
@LooperMode(LooperMode.Mode.PAUSED)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(sdk={23,28},shadows={QueueFallbackTest.Audio.class})
public class QueueStrategyTest {
    private SharedPreferences prefs;
    private ServiceController<Deck> service;
    private Deck deck;
    private RustBridge bridge;
    private final List<Track> tracks=new ArrayList<>();

    @Before public void setup()throws Exception{
        prefs=RuntimeEnvironment.getApplication().getSharedPreferences("deck",0);
        QueueFallbackTest.Audio.started=null;
        for(int i=0;i<3;i++)tracks.add(new Track(new JSONObject()
                .put("id","content://strategy.fixture/"+i).put("title","Track "+i).put("duration",30000)));
    }
    private void choose(String value){
        assertTrue(prefs.edit().putString(QueueStrategy.KEY,value).commit());
    }
    private View logTitle(View view){
        if(view instanceof TextView && "运行日志".contentEquals(((TextView)view).getText()))return view;
        if(view instanceof ViewGroup){
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++){
                View title=logTitle(group.getChildAt(i));
                if(title!=null)return title;
            }
        }
        return null;
    }
    @Test public void longPressDialogRequiresSaveAndLeavesLiveServiceAlone()throws Exception{
        start(QueueStrategy.RUST);
        Intent intent=new Intent(deck,Deck.class);
        shadowOf(deck.getApplication()).setUnbindServiceCallsOnServiceDisconnected(false);
        shadowOf(deck.getApplication()).setComponentNameAndServiceForBindServiceForIntent(
                intent,new ComponentName(deck,Deck.class),deck.onBind(intent));
        ActivityController<Home> activity=Robolectric.buildActivity(Home.class).setup();
        try{
            Home home=activity.get();
            home.go("设置");
            View title=logTitle(home.root);
            assertNotNull(title);
            assertTrue(title.performLongClick());
            AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();
            assertEquals(2,dialog.getListView().getCount());
            assertEquals(QueueStrategy.label(QueueStrategy.RUST),dialog.getListView().getItemAtPosition(0));
            assertEquals(QueueStrategy.label(QueueStrategy.COMPARE),dialog.getListView().getItemAtPosition(1));
            assertEquals(0,dialog.getListView().getCheckedItemPosition());
            dialog.getListView().setItemChecked(1,true);
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals(QueueStrategy.RUST,QueueStrategy.configured(prefs));
            assertTrue(logTitle(home.root).performLongClick());
            dialog=ShadowAlertDialog.getLatestAlertDialog();
            dialog.getListView().setItemChecked(1,true);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals(QueueStrategy.COMPARE,QueueStrategy.configured(prefs));
            assertEquals(QueueStrategy.RUST,deck.queueStrategy());
        }finally{activity.pause().stop().destroy();}
        stop();start(QueueStrategy.COMPARE);
    }
    private void until(BooleanSupplier condition)throws Exception{
        for(int i=0;i<500;i++){
            shadowOf(Looper.getMainLooper()).idle();
            if(condition.getAsBoolean())return;
            Thread.sleep(10);
        }
        fail("strategy="+deck.queueStrategy()+", playing="+deck.playing()+", bridge="+bridge.enabled());
    }
    private void start(String expected)throws Exception{
        assertEquals(expected,QueueStrategy.configured(prefs));
        service=Robolectric.buildService(Deck.class).create();
        deck=service.get();
        assertEquals(expected,deck.queueStrategy());
        Field field=Deck.class.getDeclaredField("rust");
        field.setAccessible(true);
        bridge=(RustBridge)field.get(deck);
        assertEquals(expected,QueueStrategy.configured(prefs));
        until(()->deck.restored);
    }
    @After public void stop(){
        if(service!=null)service.destroy();
        service=null;
    }
    private void playing(int index)throws Exception{
        until(deck::playing);
        assertEquals(index,deck.index);
        assertEquals(tracks.get(index).id(),QueueFallbackTest.Audio.started);
        assertFalse(deck.hasRustNext());
        assertEquals(0,deck.rustNextUses());
    }
    private void playInOrder()throws Exception{
        deck.mode=0;
        deck.replace(tracks,0);
        until(()->!bridge.enabled());
        playing(0);
        deck.step(1,true);playing(1);
        deck.step(-1,false);playing(0);
        deck.step(1,false);playing(1);
    }

    @Test public void missingAndMalformedSettingsUseRustWithoutRewritingPreferences()throws Exception{
        assertEquals("rust",QueueStrategy.RUST);
        assertEquals("compare",QueueStrategy.COMPARE);
        assertFalse(prefs.contains(QueueStrategy.KEY));
        start(QueueStrategy.RUST);stop();
        assertFalse(prefs.contains(QueueStrategy.KEY));
        choose("unknown-strategy");
        start(QueueStrategy.RUST);stop();
        assertEquals("unknown-strategy",prefs.getString(QueueStrategy.KEY,null));
        assertTrue(prefs.edit().putInt(QueueStrategy.KEY,42).commit());
        start(QueueStrategy.RUST);
        assertEquals(42,prefs.getInt(QueueStrategy.KEY,-1));
    }

    @Test public void readingLegacyChoicesDoesNotRequireAWritableEditor(){
        ClassLoader loader=SharedPreferences.class.getClassLoader();
        for(String legacy:new String[]{"trial","java"}){
            SharedPreferences readOnly=(SharedPreferences)Proxy.newProxyInstance(
                    loader,new Class<?>[]{SharedPreferences.class},(proxy,method,args)->{
                        if(!"getString".equals(method.getName()))throw new AssertionError(method);
                        assertEquals(QueueStrategy.KEY,args[0]);
                        return legacy;
                    });
            String expected="trial".equals(legacy)?QueueStrategy.RUST:QueueStrategy.COMPARE;
            assertEquals(expected,QueueStrategy.configured(readOnly));
            assertEquals(expected,QueueStrategy.consume(readOnly));
        }
    }

    @Test public void legacyChoicesPersistAndOnlyChangePlaybackAfterRestart()throws Exception{
        choose("java");
        start(QueueStrategy.COMPARE);playInOrder();stop();
        start(QueueStrategy.COMPARE);
        choose("trial");
        assertEquals(QueueStrategy.COMPARE,deck.queueStrategy());
        until(()->!bridge.enabled());
        deck.step(1,false);playing(2);
        stop();start(QueueStrategy.RUST);
        deck.step(-1,false);playing(1);
        stop();start(QueueStrategy.RUST);
        deck.step(1,true);playing(2);
    }

    @Test public void missingJniKeepsDefaultAndRestoresKotlinCheckpoint()throws Exception{
        assertFalse(prefs.contains(QueueStrategy.KEY));
        start(QueueStrategy.RUST);
        playInOrder();
        deck.seek(6789);deck.pauseTrack();
        stop();start(QueueStrategy.RUST);
        until(()->!bridge.enabled());
        assertFalse(deck.playing());
        assertEquals(6789,deck.position());
        assertEquals(1,deck.index);
        assertEquals(Arrays.asList(0,1,2),deck.order);
        deck.step(-1,false);playing(0);
        deck.step(1,true);playing(1);
    }

    @Test public void rustAndComparisonCannotBypassInterruptedCallMarker()throws Exception{
        Context c=RuntimeEnvironment.getApplication();
        int code=c.getPackageManager().getPackageInfo(c.getPackageName(),0).versionCode;
        File marker=new File(c.getNoBackupFilesDir(),"chili-jni-"+code+".pending");
        assertTrue(marker.createNewFile());
        choose(QueueStrategy.RUST);
        start(QueueStrategy.RUST);playInOrder();stop();
        assertEquals(QueueStrategy.RUST,prefs.getString(QueueStrategy.KEY,null));
        choose(QueueStrategy.COMPARE);
        start(QueueStrategy.COMPARE);
        until(()->!bridge.enabled());
        assertTrue(marker.isFile());
        assertEquals(0L,marker.length());
        deck.step(1,true);playing(2);
    }
}
