package car.salt.player;

import android.content.Context;
import android.net.Uri;
import android.os.*;
import java.io.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import com.un4seen.bass.BASS;

/** Native audio decoders; Android is only the PCM output device. */
final class SoftPlayer {
    interface Prepared {void run(SoftPlayer p);}
    interface Complete {void run(SoftPlayer p);}
    interface Failed {boolean run(SoftPlayer p,int what,int extra);}
    private static boolean initialized;
    private static final ExecutorService sharedWorker=Executors.newSingleThreadExecutor();
    private final Context context;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final AtomicInteger blocks=new AtomicInteger();
    private volatile boolean released;
    private volatile int stream;
    private volatile int pendingSeek=-1;
    private final AtomicInteger seekTicket=new AtomicInteger();
    private final AtomicInteger playTicket=new AtomicInteger();
    private boolean notified,started,errored,logged;
    long requestAt;
    private long initMs,routeMs,openMs,streamMs;
    private boolean reusedRoute;
    private volatile long firstBlockAt;
    private volatile String formatSpec="";
    private int measuredVolume=-1;
    private Prepared prepared;private Complete complete;private Failed failed;
    private Uri source;private ParcelFileDescriptor descriptor;
    private volatile NetworkAudio network;
    private double gain;
    private PowerManager.WakeLock wake;
    private String reason="软解失败，尚未确定原因";
    private final Runnable timeout=()->error("软解打开或缓冲超时",-110);
    private final BASS.DSPPROC counter=(handle,channel,buffer,length,user)->{
        if(length>0&&blocks.incrementAndGet()==1)firstBlockAt=SystemClock.elapsedRealtime();
    };
    private final BASS.SYNCPROC ended=(handle,channel,data,user)->{
        // A seek or pause may overtake this callback in the main queue.
        int seek=seekTicket.get(), play=playTicket.get();
        main.post(()->{
            if(seek!=seekTicket.get()||play!=playTicket.get()||pendingSeek>=0)return;
            deliverEnd();
        });
    };
    private void deliverEnd(){
        if(released||errored||!started)return;
        if(network!=null&&network.failed()){error("网络音频数据读取中断",-1);return;}
        started=false;unlock();if(complete!=null)complete.run(this);
    }
    SoftPlayer(Context context){this.context=context.getApplicationContext();}
    private static synchronized void init(Context c){
        if(initialized)return;
        if(!BASS.BASS_Init(-1,44100,BASS.BASS_DEVICE_AUDIOTRACK))throw new IllegalStateException("PCM output init "+BASS.BASS_ErrorGetCode());
        try{
            if(!BASS.BASS_SetConfig(BASS.BASS_CONFIG_AM_DISABLE,1))throw new IllegalStateException("Cannot disable OS codecs");
            BASS.BASS_SetConfig(BASS.BASS_CONFIG_VIDEO,0);
            for(String lib:new String[]{"bass_aac","bassflac","bassalac","bassape","bassopus"}){
                if(BASS.BASS_PluginLoad(c.getApplicationInfo().nativeLibraryDir+"/lib"+lib+".so",0)==0)throw new IllegalStateException("Audio plugin "+lib+" error "+BASS.BASS_ErrorGetCode());
            }
            initialized=true;
        }finally{if(!initialized){BASS.BASS_PluginFree(0);BASS.BASS_Free();}}
    }
    static void warmup(Context c){
        if(initialized||c==null)return;
        final Context app=c.getApplicationContext();
        sharedWorker.execute(()->{
            try{init(app);}catch(Throwable ignored){}
        });
    }
    void setAudioStreamType(int stream){}
    void setWakeMode(Context c,int mode){wake=((PowerManager)c.getSystemService(Context.POWER_SERVICE)).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"ChiliPlayer:SoftDecode");wake.setReferenceCounted(false);}
    void setOnPreparedListener(Prepared listener){prepared=listener;}
    void setOnCompletionListener(Complete listener){complete=listener;}
    void setOnErrorListener(Failed listener){failed=listener;}
    void setDataSource(String address)throws Exception{setDataSource(context,address.contains("://")?Uri.parse(address):Uri.fromFile(new File(address)));}
    void setDataSource(Context c,Uri uri)throws Exception{
        if(source!=null)throw new IllegalStateException("source already assigned");
        source=uri;
    }
    private boolean tryDescriptor(Uri candidate,SourceAccess.Attempt attempt){
        ParcelFileDescriptor opened=null;
        long startedAt=SystemClock.elapsedRealtime();
        try{
            opened=context.getContentResolver().openFileDescriptor(candidate,"r");
            if(opened==null)throw new FileNotFoundException();
            android.system.Os.lseek(opened.getFileDescriptor(),0,android.system.OsConstants.SEEK_CUR);
            if(attempt!=null)attempt.remember(context,candidate,true);
            descriptor=opened;
            return true;
        }catch(Exception ex){
            if(opened!=null)try{opened.close();}catch(IOException ignored){}
            if(attempt!=null)attempt.failed(candidate,opened==null?"打开":"定位",ex);
            return false;
        }finally{openMs+=SystemClock.elapsedRealtime()-startedAt;}
    }
    private void openDescriptor()throws Exception{
        long startedAt=SystemClock.elapsedRealtime();
        Uri recent=SourceAccess.lastVerified(source);
        routeMs=SystemClock.elapsedRealtime()-startedAt;
        if(recent!=null){
            if(tryDescriptor(recent,null)){reusedRoute=true;return;}
            SourceAccess.clearRoute(source);
        }
        if(released)return;
        startedAt=SystemClock.elapsedRealtime();
        SourceAccess.Attempt attempt=new SourceAccess.Attempt(context,source);
        routeMs+=SystemClock.elapsedRealtime()-startedAt;
        for(Uri candidate:attempt.candidates){
            if(released)return;
            if(tryDescriptor(candidate,attempt))return;
        }
        SourceAccess.Unavailable error=attempt.unavailable();
        Journal.event(context,"本地音频描述符不可用 · "+error.details);
        throw error;
    }
    String openingTimes(){
        return "引擎初始化="+initMs+"，路径解析="+routeMs+"，复用路径="+reusedRoute+
                "，描述符打开="+openMs+"，建流="+streamMs;
    }
    void prepareAsync(){
        if(source==null)throw new IllegalStateException("missing source");
        lock();main.postDelayed(timeout,30000);
        sharedWorker.execute(()->{
            try{
                if(released)return;
                long begin=SystemClock.elapsedRealtime();
                init(context);
                initMs=SystemClock.elapsedRealtime()-begin;
                if(released)return;
                if(!"http".equals(source.getScheme())&&!"https".equals(source.getScheme())){
                    try{openDescriptor();}catch(IOException unreadable){main.post(()->error(PlaybackFailure.exception(unreadable,"打开数据源"),-1));return;}
                }
                if(released)return;
                int flags=BASS.BASS_SAMPLE_FLOAT|BASS.BASS_ASYNCFILE;
                int opened;
                begin=SystemClock.elapsedRealtime();
                if(descriptor!=null)opened=BASS.BASS_StreamCreateFile(descriptor,0,0,flags);
                else {
                    NetworkAudio input=new NetworkAudio(context,source.toString());network=input;
                    if(released){input.close();return;}
                    boolean unknown=input.FILELENPROC(null)==0;
                    int system=unknown?BASS.STREAMFILE_BUFFER:BASS.STREAMFILE_NOBUFFER;
                    int networkFlags=unknown?BASS.BASS_SAMPLE_FLOAT|BASS.BASS_STREAM_BLOCK:flags;
                    opened=BASS.BASS_StreamCreateFileUser(system,networkFlags,input,null);
                }
                streamMs=SystemClock.elapsedRealtime()-begin;
                BASS.BASS_CHANNELINFO info=new BASS.BASS_CHANNELINFO();
                boolean hasInfo=opened!=0&&BASS.BASS_ChannelGetInfo(opened,info);
                if(descriptor!=null){
                    long statSize=-1;
                    try{statSize=descriptor.getStatSize();}catch(Exception ignored){}
                    String extra=(hasInfo?"ctype="+Integer.toHexString(info.ctype):"ctype=0")+(statSize>=0?"，大小="+statSize:"");
                    Journal.localStream(context,source,streamMs,requestAt,opened!=0,extra);
                }
                if(opened==0){int code=BASS.BASS_ErrorGetCode();main.post(()->error("音频打开失败：读取、编码或容器问题（BASS "+code+"）",code));return;}
                stream=opened;
                if(released)return;
                // AM_DISABLE may retain an AAC/ADTS OS fallback. Reject OS streams before playback.
                if(!hasInfo||info.ctype==BASS.BASS_CTYPE_STREAM_AM)throw new IOException("System codec rejected");
                formatSpec=describeFormat(info.ctype,info.freq,info.chans);
                if(BASS.BASS_ChannelSetDSP(opened,counter,null,0)==0||BASS.BASS_ChannelSetSync(opened,BASS.BASS_SYNC_END,0,ended,null)==0)throw new IOException("Audio callbacks unavailable");
                main.post(()->{
                    if(released||errored)return;
                    notified=true;main.removeCallbacks(timeout);
                    Journal.event(context,"引擎=BASS "+Integer.toHexString(BASS.BASS_GetVersion())+"；"+(android.os.Process.is64Bit()?"ARM64":"ARM32")+" 音频；拒绝系统解码；ctype="+Integer.toHexString(info.ctype)+" plugin="+info.plugin+"；采样率="+info.freq+" 声道="+info.chans+"；PCM/AudioTrack");
                    if(prepared!=null)prepared.run(this);
                });
            }catch(LinkageError ex){main.post(()->error("软解库加载失败 · "+ex.getClass().getSimpleName(),-1));}
            catch(Exception ex){main.post(()->error("软解初始化失败 · "+ex.getClass().getSimpleName(),-1));}
        });
    }
    void start(){
        if(released||!notified||errored)return;
        if(!started)playTicket.incrementAndGet();
        lock();applyGain();
        if(!BASS.BASS_ChannelPlay(stream,false)){error("PCM 播放启动失败",BASS.BASS_ErrorGetCode());return;}
        started=true;main.removeCallbacks(monitor);
        if(monitorNeeded(true,network!=null,logged))main.post(monitor);
    }
    void pause(){
        if(released)return;
        started=false;playTicket.incrementAndGet();main.removeCallbacks(monitor);
        if(stream!=0)BASS.BASS_ChannelPause(stream);
        unlock();
    }
    void seekTo(int position){
        if(released||stream==0)return;
        final int target=Math.max(0,position),ticket=seekTicket.incrementAndGet();
        pendingSeek=target;
        sharedWorker.execute(()->{
            if(released||ticket!=seekTicket.get())return;
            boolean ok=BASS.BASS_ChannelSetPosition(stream,BASS.BASS_ChannelSeconds2Bytes(stream,target/1000.0),BASS.BASS_POS_BYTE);
            main.post(()->{
                if(released||errored||ticket!=seekTicket.get())return;
                // END may have arrived while the worker was seeking. Resolve it from the
                // channel after positioning, before accepting events for the new position.
                seekTicket.incrementAndGet();
                pendingSeek=-1;
                if(!ok)Journal.event(context,"音频定位失败；当前数据尚不可定位");
                if(!started||BASS.BASS_ChannelIsActive(stream)!=BASS.BASS_ACTIVE_STOPPED)return;
                int duration=getDuration();
                if(ok&&target<duration&&getCurrentPosition()<duration)start();
                else deliverEnd();
            });
        });
    }
    boolean isPlaying(){return !released&&started&&BASS.BASS_ChannelIsActive(stream)==BASS.BASS_ACTIVE_PLAYING;}
    int getCurrentPosition(){return pendingSeek>=0?pendingSeek:millis(BASS.BASS_ChannelGetPosition(stream,BASS.BASS_POS_BYTE));}
    int getDuration(){return millis(BASS.BASS_ChannelGetLength(stream,BASS.BASS_POS_BYTE));}
    private int millis(long bytes){if(released||stream==0||bytes<0)return 0;return (int)Math.max(0,Math.min(Integer.MAX_VALUE,BASS.BASS_ChannelBytes2Seconds(stream,bytes)*1000));}
    void setGain(double db){gain=Double.isNaN(db)||Double.isInfinite(db)?0:Math.max(-60,Math.min(20,db));if(notified)applyGain();}
    boolean setDucking(boolean value){
        measuredVolume=-1;
        if(!notified||released||errored||!BASS.BASS_ChannelSetAttribute(stream,BASS.BASS_ATTRIB_VOL,value?0.2f:1f))return false;
        BASS.FloatValue volume=new BASS.FloatValue();
        if(BASS.BASS_ChannelGetAttribute(stream,BASS.BASS_ATTRIB_VOL,volume))measuredVolume=Math.round(volume.value*100);
        return true;
    }
    String volumeReading(){return measuredVolume<0||stream==0?"未取得":measuredVolume+"%";}
    private void applyGain(){if(!BASS.BASS_ChannelSetAttribute(stream,BASS.BASS_ATTRIB_VOLDSP,(float)Math.pow(10,gain/20)))throw new IllegalStateException("PCM gain unavailable");}
    static boolean monitorNeeded(boolean playing,boolean online,boolean confirmed){
        return playing&&(online||!confirmed);
    }
    private final Runnable monitor=new Runnable(){public void run(){
        if(released||errored)return;
        if(network!=null&&network.failed()){error("网络音频读取失败",-1);return;}
        if(!logged&&firstBlockAt>0){
            logged=true;
            Journal.event(context,"实际软件解码输出：PCM 音频块="+blocks.get()+"；BASS 原生 DSP 回调，首块耗时="+
                    (firstBlockAt-requestAt)+" ms，开机="+firstBlockAt+" ms");
        }
        if(monitorNeeded(started,network!=null,logged))main.postDelayed(this,250);
    }};
    static String describeFormat(int ctype,int freq,int chans){
        String codec;
        if(ctype==0x10900)codec="FLAC";
        else if(ctype==0x10005)codec="MP3";
        else if(ctype==0x10002)codec="OGG";
        else if(ctype==0x10b00||ctype==0x10b01)codec="AAC";
        else if(ctype==0x10e00)codec="ALAC";
        else if(ctype==0x10700)codec="APE";
        else if(ctype==0x11200)codec="Opus";
        else if((ctype&0x40000)!=0)codec="WAV";
        else codec="PCM";
        String rate=freq>0?(freq%1000==0?(freq/1000)+" kHz":String.format(java.util.Locale.ROOT,"%.1f kHz",freq/1000.0)):"";
        String ch=chans>0?chans+"ch":"";
        StringBuilder sb=new StringBuilder(codec);
        if(!rate.isEmpty())sb.append(" · ").append(rate);
        if(!ch.isEmpty())sb.append(" · ").append(ch);
        return sb.toString();
    }
    String audioSpec(){return formatSpec;}
    int decodedFrames(){return blocks.get();}
    String failureReason(){return reason;}
    private void lock(){if(wake!=null&&!wake.isHeld())wake.acquire();}
    private void unlock(){if(wake!=null&&wake.isHeld())wake.release();}
    private void error(String details,int code){if(released||errored)return;errored=true;started=false;reason=details;main.removeCallbacksAndMessages(null);unlock();Journal.event(context,details);if(failed!=null)failed.run(this,1,code);}
    void release(){
        if(released)return;released=true;main.removeCallbacksAndMessages(null);unlock();
        NetworkAudio input=network;if(input!=null)input.cancel();
        sharedWorker.execute(()->{if(stream!=0){BASS.BASS_StreamFree(stream);stream=0;}if(network!=null)network.close();if(descriptor!=null)try{descriptor.close();}catch(IOException ignored){}});
    }
}
