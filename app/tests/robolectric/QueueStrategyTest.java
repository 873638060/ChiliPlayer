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
        start(QueueStrategy.COMPARE);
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
            assertEquals(0,dialog.getListView().getCheckedItemPosition());
            dialog.getListView().setItemChecked(1,true);
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals(QueueStrategy.COMPARE,QueueStrategy.configured(prefs));
            assertTrue(logTitle(home.root).performLongClick());
            dialog=ShadowAlertDialog.getLatestAlertDialog();
            dialog.getListView().setItemChecked(1,true);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals(QueueStrategy.TRIAL,QueueStrategy.configured(prefs));
            assertEquals(QueueStrategy.COMPARE,deck.queueStrategy());
        }finally{activity.pause().stop().destroy();}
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
        service=Robolectric.buildService(Deck.class).create();
        deck=service.get();
        assertEquals(expected,deck.queueStrategy());
        Field field=Deck.class.getDeclaredField("rust");
        field.setAccessible(true);
        bridge=(RustBridge)field.get(deck);
        if(QueueStrategy.JAVA.equals(expected))assertFalse(bridge.enabled());
        if(QueueStrategy.TRIAL.equals(expected))
            assertEquals(QueueStrategy.COMPARE,prefs.getString(QueueStrategy.KEY,QueueStrategy.COMPARE));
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

    @Test public void defaultAndMalformedSettingsUseComparison()throws Exception{
        start(QueueStrategy.COMPARE);stop();
        choose("unknown-strategy");
        start(QueueStrategy.COMPARE);stop();
        assertTrue(prefs.edit().putInt(QueueStrategy.KEY,42).commit());
        start(QueueStrategy.COMPARE);
    }

    @Test public void failedTrialRemovalCannotEnableRust(){
        ClassLoader loader=SharedPreferences.class.getClassLoader();
        SharedPreferences.Editor editor=(SharedPreferences.Editor)Proxy.newProxyInstance(
                loader,new Class<?>[]{SharedPreferences.Editor.class},(proxy,method,args)->{
                    if("remove".equals(method.getName())){
                        assertEquals(QueueStrategy.KEY,args[0]);
                        return proxy;
                    }
                    if("commit".equals(method.getName()))return false;
                    throw new AssertionError(method);
                });
        SharedPreferences failing=(SharedPreferences)Proxy.newProxyInstance(
                loader,new Class<?>[]{SharedPreferences.class},(proxy,method,args)->{
                    if("getString".equals(method.getName()))return QueueStrategy.TRIAL;
                    if("edit".equals(method.getName()))return editor;
                    throw new AssertionError(method);
                });
        assertEquals(QueueStrategy.COMPARE,QueueStrategy.consume(failing));
    }

    @Test public void javaOnlyPersistsUntilAChangeTakesEffectAtRestart()throws Exception{
        choose(QueueStrategy.JAVA);
        start(QueueStrategy.JAVA);playInOrder();stop();
        start(QueueStrategy.JAVA);
        choose(QueueStrategy.TRIAL);
        assertEquals(QueueStrategy.JAVA,deck.queueStrategy());
        assertFalse(bridge.enabled());
        deck.step(1,false);playing(2);
        stop();start(QueueStrategy.TRIAL);
    }

    @Test public void missingJniConsumesTrialAndKeepsJavaCheckpoint()throws Exception{
        choose(QueueStrategy.TRIAL);
        start(QueueStrategy.TRIAL);
        playInOrder();
        deck.seek(6789);deck.pauseTrack();
        stop();start(QueueStrategy.COMPARE);
        assertFalse(deck.playing());
        assertEquals(6789,deck.position());
        assertEquals(1,deck.index);
        assertEquals(Arrays.asList(0,1,2),deck.order);
        deck.step(-1,false);playing(0);
        deck.step(1,true);playing(1);
    }

    @Test public void trialCannotBypassInterruptedCallMarker()throws Exception{
        Context c=RuntimeEnvironment.getApplication();
        int code=c.getPackageManager().getPackageInfo(c.getPackageName(),0).versionCode;
        File marker=new File(c.getNoBackupFilesDir(),"chili-jni-"+code+".pending");
        assertTrue(marker.createNewFile());
        choose(QueueStrategy.TRIAL);
        start(QueueStrategy.TRIAL);playInOrder();stop();
        start(QueueStrategy.COMPARE);
        until(()->!bridge.enabled());
        assertTrue(marker.isFile());
        assertEquals(0L,marker.length());
        deck.step(1,true);playing(2);
    }
}
