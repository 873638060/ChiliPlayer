package car.salt.player;

import android.app.*;
import android.content.*;
import android.graphics.Bitmap;
import android.media.*;
import android.media.session.*;
import android.net.Uri;
import android.os.*;
import java.util.*;
import org.json.*;

public final class Deck extends Service {
    final ArrayList<Track> queue=new ArrayList<>();
    int index,mode=1,mark;boolean restored;String revision=UUID.randomUUID().toString();
    private static final java.util.concurrent.ExecutorService writer=java.util.concurrent.Executors.newSingleThreadExecutor();
    boolean ready,want;
    String playbackProblem="";
    String message="";
    private SoftPlayer audio;
    final ArrayDeque<Integer> explicitNext=new ArrayDeque<>(),history=new ArrayDeque<>();
    private AudioManager audioManager;
    private boolean hasFocus,focusPaused,ducked,destroyed;
    private AudioManager.OnAudioFocusChangeListener focusListener;
    private final BroadcastReceiver noisy=new BroadcastReceiver(){public void onReceive(Context c,Intent i){if(AudioManager.ACTION_AUDIO_BECOMING_NOISY.equals(i.getAction()))pauseTrack();}};

    private final android.util.LruCache<String,JSONObject> gainCache=new android.util.LruCache<>(2048);
    private static final int DISK_GAIN_LIMIT=4096;
    private LinkedHashMap<String,JSONObject> diskGainCache;
    private boolean gainPending;
    private SoftPlayer preparedPlayer;
    private Track preparedTrack;
    private java.io.File preparedCopy;
    private static volatile boolean crashLoggerInstalled;
    private long requestAt,gainMs,duckAt=-1;
    private String gainSource="关闭";
    private static final String PROCESS=android.os.Process.myPid()+"-"+SystemClock.elapsedRealtime();
    private final String serviceId=PROCESS+"/"+SystemClock.elapsedRealtime();
    private boolean closed;
    private final Set<java.io.File> shutdownVolumes=new HashSet<>();
    double appliedGainDb;
    private final java.util.concurrent.ExecutorService reader=java.util.concurrent.Executors.newSingleThreadExecutor();
    private volatile int generation;
    private java.io.File cached;
    private boolean copied;
    private boolean loading;
    private Runnable prepareTimeout;
    private static final int[] STORAGE_RETRY_MS={300,1000,2500};
    private static final long STORAGE_MOUNT_WINDOW_MS=90000;
    // Do not invalidate in-progress preparation or ReplayGain work when seeking or pausing.
    private int completionEpoch;
    private boolean probingEnd;
    private long storageFailureAt=-1;
    private int storageAttempts;
    private boolean storageRetryPending;
    private long waitForMountUntil;
    private SourceAccess.Unavailable pendingStorageSource;
    private final Runnable storageRetryTask=()->retryStorage(false);
    private final BroadcastReceiver shutdown=new BroadcastReceiver(){public void onReceive(Context c,Intent i){
        if(!Intent.ACTION_SHUTDOWN.equals(i.getAction()))return;
        if(want||ready||loading)pauseForStorageInterruption("","系统关机，已暂停并保留进度 ");
        else cancelStorageRetry();
        closeSession("系统关机");
    }};
    private final BroadcastReceiver storage=new BroadcastReceiver(){public void onReceive(Context c,Intent i){
        SourceAccess.clearRoutes();
        StorageRoutes.Mount mount=StorageRoutes.observe(i);
        if(mount==null)return;
        boolean matches=pendingStorageSource!=null&&pendingStorageSource.matches(mount);
        if(closed&&pendingStorageSource==null&&StorageRoutes.unavailable(mount.state)){
            if(shutdownVolumes.add(mount.root))playbackEvent("关机后存储事件合并，"+mount.label()+"，首次="+mount.state);
        }else{
            shutdownVolumes.remove(mount.root);
            playbackEvent("存储事件："+mount.state+"，"+mount.label()+"，恢复请求="+(pendingStorageSource==null?"无":matches?"匹配":"其他卷"));
        }
        if(matches&&StorageRoutes.mounted(mount.state)){retryStorage(true);return;}
        Track track=current();
        if(StorageRoutes.unavailable(mount.state)&&!storageRetryPending&&(want||ready||loading)
                &&track!=null&&!track.remote()&&SourceAccess.matchesMount(Deck.this,Uri.parse(track.id()),mount)){
            pauseForStorageInterruption("存储卷已卸载，已保留播放进度","存储卷卸载，已暂停并保留进度 ");
        }
    }};
    private MediaSession session;
    private final java.util.concurrent.ExecutorService artworkReader=java.util.concurrent.Executors.newSingleThreadExecutor();
    private java.util.concurrent.Future<?> artworkTask;
    private String artworkKey;
    private int artworkRequest;
    private long retryArtworkAfter;
    private boolean retriedArtwork;
    private Bitmap artwork,defaultArtwork,publishedArtwork;
    private Track publishedTrack;
    private MediaMetadata publishedMetadata;
    private boolean notificationShown,notificationPlaying;
    private boolean homeVisible,capsuleKeepsForeground;
    private PlaybackCapsule capsule;
    private final Handler clock=new Handler();
    private final Runnable retryArtwork=()->{if(!destroyed && want)updateArtwork(current());};
    Runnable change;
    private final Random random=new Random();
    private final RustBridge rust=new RustBridge(this::playbackEvent,()->{
        // Resolved lazily on the diagnostics worker, after Service attachment.
        int version=getPackageManager().getPackageInfo(getPackageName(),0).versionCode;
        java.io.File dir=getNoBackupFilesDir();
        if(dir==null)throw new java.io.IOException("No private directory");
        return new java.io.File(dir,"chili-jni-"+version+".pending");
    });
    private String observedRevision;
    private int[] observedOrder;
    private int observedIndex,observedMode;
    private boolean observedPending;
    private String strategy=QueueStrategy.COMPARE;
    private RustBridge.NextChoice nextChoice;
    private int rustUses;
    private boolean loggedManual,loggedNatural,loggedMiss;
    private boolean checkpointScheduled;
    private boolean queueReadFailed;
    private final Runnable checkpoint=()->{
        checkpointScheduled=false;
        if(advanceClock()&&playing())saveMark();
        scheduleCheckpoint();
    };
    private void scheduleCheckpoint(){
        boolean needed=!destroyed&&advanceClock();
        if(needed==checkpointScheduled)return;
        if(needed)clock.postDelayed(checkpoint,3000);
        else clock.removeCallbacks(checkpoint);
        checkpointScheduled=needed;
    }
    final class Link extends Binder {Deck service(){return Deck.this;}}
    public IBinder onBind(Intent i){return new Link();}
    SharedPreferences prefs(){return getSharedPreferences("deck",0);}
    private static void installCrashLogger(Context c){
        if(crashLoggerInstalled)return;
        crashLoggerInstalled=true;
        final Context app=c.getApplicationContext();
        final Thread.UncaughtExceptionHandler previous=Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread,error)->{
            try{
                String where="未知";
                StackTraceElement[] stack=error==null?null:error.getStackTrace();
                if(stack!=null&&stack.length>0){
                    StackTraceElement top=stack[0];
                    where=top.getClassName()+"."+top.getMethodName()+":"+top.getLineNumber();
                }
                Journal.eventSync(app,"进程未捕获异常，线程="+(thread==null?"未知":thread.getName())
                        +"，异常="+(error==null?"未知":error.getClass().getSimpleName())
                        +"，位置="+where+" · 开机="+SystemClock.elapsedRealtime()+" ms");
            }catch(Throwable ignored){}
            if(previous!=null)previous.uncaughtException(thread,error);
        });
    }
    private void openSession(){
        String previous=prefs().getString("serviceId","");
        boolean pending=prefs().getBoolean("serviceDucked",false);
        prefs().edit().putString("serviceId",serviceId).remove("serviceDucked").commit();
        playbackEvent("播放服务创建，版本="+Journal.version(this)+"，会话="+serviceId+
                (previous.isEmpty()?"":"，上次未记录正常结束="+previous+"，上次降音未结束="+pending));
    }
    private void closeSession(String reason){
        if(closed)return;
        closed=true;
        startup.clear();
        rust.close();
        nextChoice=null;
        observedOrder=null;
        playbackEvent("播放服务结束，原因="+reason+"，会话="+serviceId+"，进度="+mark+" ms");
        if(serviceId.equals(prefs().getString("serviceId","")))
            prefs().edit().remove("serviceId").remove("serviceDucked").commit();
    }
    private final Runnable duckCheck=()->{
        if(duckAt>=0&&ducked&&!destroyed)playbackEvent("音频焦点：降音已持续 10 秒，播放中="+playing()+
                "，引擎回读="+(audio==null?"未就绪":audio.volumeReading()));
    };
    private void finishDuck(String reason){
        if(duckAt<0)return;
        clock.removeCallbacks(duckCheck);
        playbackEvent("音频焦点：降音持续 "+(SystemClock.elapsedRealtime()-duckAt)+" ms，结束原因="+reason);
        duckAt=-1;
        prefs().edit().remove("serviceDucked").commit();
    }
    public void onCreate(){super.onCreate();
        installCrashLogger(this);
        strategy=QueueStrategy.consume(prefs());
        if(QueueStrategy.JAVA.equals(strategy))rust.close();
        openSession();
        playbackEvent("队列策略："+QueueStrategy.label(strategy));
        audioManager=(AudioManager)getSystemService(AUDIO_SERVICE);
        registerReceiver(noisy,new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY));
        registerReceiver(shutdown,new IntentFilter(Intent.ACTION_SHUTDOWN));
        IntentFilter filter=new IntentFilter(Intent.ACTION_MEDIA_MOUNTED);
        filter.addAction(Intent.ACTION_MEDIA_UNMOUNTED);filter.addAction(Intent.ACTION_MEDIA_EJECT);
        filter.addAction(Intent.ACTION_MEDIA_REMOVED);filter.addAction(Intent.ACTION_MEDIA_BAD_REMOVAL);
        filter.addDataScheme("file");registerReceiver(storage,filter);
        java.io.File[] stale=getCacheDir().listFiles((dir,name)->(name.startsWith("playing-")||name.startsWith("softnet-")));if(stale!=null)for(java.io.File file:stale)file.delete();
        writer.execute(()->{ArrayList<Track> loaded=new ArrayList<>();int selected=0,position=0,playMode=1;String rev=UUID.randomUUID().toString(),error="";JSONArray next=new JSONArray(),past=new JSONArray(),sequence=null;
            try{Object raw=Store.readJson(this,"deck-snapshot");
                if(!(raw instanceof JSONObject)){loaded.addAll(Track.unpack(Library.load(this,"queue")));selected=prefs().getInt("index",0);position=prefs().getInt("mark",0);playMode=prefs().getInt("mode",1);}
                else{JSONObject state=(JSONObject)raw;loaded.addAll(Track.unpack(state.getJSONArray("queue")));sequence=state.optJSONArray("order");rev=state.getString("revision");selected=state.optInt("index");position=state.optInt("mark");playMode=state.optInt("mode",1);next=state.optJSONArray("next");past=state.optJSONArray("history");
                    // A checkpoint is optional. Its failure must not discard a valid queue order.
                    try{
                        JSONObject saved=Store.readPosition(this,rev,loaded.size());
                        if(saved!=null){
                            selected=saved.getInt("index");
                            position=saved.getInt("mark");
                            playMode=saved.getInt("mode");
                            if(saved.has("next"))next=saved.getJSONArray("next");
                            if(saved.has("history"))past=saved.getJSONArray("history");
                        }
                    }catch(java.io.IOException e){
                        Journal.event(this,"播放进度异常，沿用队列快照中的进度和顺序");
                    }
                }
            }catch(Exception e){error="播放记录读取失败，已保留原文件";Journal.event(this,error+" · "+e.getClass().getSimpleName());}
            final int n=selected,p=position,m=playMode;final String r=rev,warning=error;final JSONArray pending=next,previous=past,savedOrder=sequence;
            clock.post(()->{
                if(destroyed||closed)return;
                queueReadFailed=!warning.isEmpty();
                if(queueReadFailed){
                    loaded.clear();
                    startup.clear();
                }
                queue.addAll(loaded);
                index=Math.max(0,Math.min(n,queue.size()-1));
                mark=Math.max(0,p);
                mode=Math.max(0,Math.min(2,m));
                revision=r;
                restoreIndices(explicitNext,pending);
                restoreIndices(history,previous);
                restored=true;
                if(queueReadFailed)resetOrder(mode==1,index);
                else restoreOrder(savedOrder);
                message=warning;
                Journal.event(this,"恢复播放队列 "+queue.size()+" 首，进度 "+mark+" ms");
                SoftPlayer.warmup(this);
                drainStartup();
            });
        });
        session=new MediaSession(this,"NewSaltCar");session.setFlags(3);
        session.setCallback(new MediaSession.Callback(){
            public void onPlay(){resumeTrack();}public void onPause(){pauseTrack();}public void onSkipToNext(){step(1,false);}
            public void onSkipToPrevious(){step(-1,false);}public void onSeekTo(long p){seek((int)p);}
            public void onStop(){pauseTrack();}
        });session.setActive(true);state();
    }
    public int onStartCommand(Intent i,int flags,int id){
        if(i!=null){String a=i.getAction();if("toggle".equals(a))toggle();if("next".equals(a))step(1,false);}
        return START_NOT_STICKY;
    }
    // Main looper only. Never replay a truncated sequence against the wrong queue.
    private final ArrayDeque<Runnable> startup=new ArrayDeque<>();
    private boolean overflow,replaying,savePending,listPending;
    private String startupTrigger;
    private boolean defer(Runnable command){
        if(closed||destroyed)return true;
        if(restored)return false;
        if(!overflow){
            if(startup.size()<32)startup.addLast(command);
            else{
                startup.clear();
                overflow=true;
                playbackEvent("恢复前操作过多，已取消待处理指令");
            }
        }
        return true;
    }
    private void drainStartup(){
        if(startup.isEmpty()){state();return;}
        // Apply edits in arrival order, but take focus and open only the final track.
        replaying=true;
        try{while(!startup.isEmpty())startup.removeFirst().run();}
        finally{replaying=false;}
        if(savePending)persist(listPending);
        invalidateOrder();
        if(want){
            want=false;
            resumeTrack(startupTrigger);
        }else state();
    }
    Track current(){return index>=0&&index<queue.size()?queue.get(index):null;}
    boolean playing(){return ready&&audio!=null&&audio.isPlaying();}
    String audioSpec(){return ready&&audio!=null?audio.audioSpec():"";}
    long loadingSince(){return requestAt;}
    int softwareFrames(){return audio==null?0:audio.decodedFrames();}
    int position(){return ready&&!probingEnd?audio.getCurrentPosition():mark;}
    int duration(){int actual=ready?Math.max(0,audio.getDuration()):0;return actual>0?actual:current()==null?0:Math.max(0,current().data.optInt("duration",0));}
    void restoreIndices(ArrayDeque<Integer> target,JSONArray values){
        if(values==null)return;
        boolean pending=target==explicitNext;
        HashSet<Integer> seen=pending?new HashSet<>():null;
        for(int i=0;i<values.length();i++){
            int value=values.optInt(i,-1);
            if(value<0||value>=queue.size())continue;
            if(pending&&(value==index||!seen.add(value)))continue;
            target.add(value);
            if(!pending&&target.size()>256)target.removeFirst();
        }
    }
    JSONObject positionState()throws Exception{return new JSONObject().put("revision",revision).put("index",index).put("mark",mark).put("mode",mode).put("next",new JSONArray(explicitNext)).put("history",new JSONArray(history));}
    void seek(int p){
        if(defer(()->seek(p)))return;
        completionEpoch++;
        mark=Math.max(0,p);
        if(ready&&!probingEnd)audio.seekTo(mark);
        persist(false);
        // END has stopped this stream. Reopen at the new mark only with play intent and focus.
        if(probingEnd&&want&&!focusPaused)resumeTrack("中断后定位");
        else state();
    }
    void saveMark(){if(closed||destroyed)return;mark=position();persist(false);}
    void persist(boolean list){
        if(!restored||closed||destroyed||queueReadFailed)return;
        if(replaying){savePending=true;listPending|=list;return;}
        final String rev=revision;
        final int idx=index,mk=mark,md=mode,size=queue.size();
        final ArrayList<Integer> nextCopy=new ArrayList<>(explicitNext);
        final ArrayList<Integer> histCopy=new ArrayList<>(history);
        final ArrayList<Integer> orderCopy=list?new ArrayList<>(order):null;
        final ArrayList<Track> queueCopy=list?new ArrayList<>(queue):null;
        writer.execute(()->{
            try{
                JSONObject snapshot=new JSONObject().put("revision",rev).put("index",idx).put("mark",mk).put("mode",md)
                        .put("next",new JSONArray(nextCopy)).put("history",new JSONArray(histCopy));
                if(queueCopy!=null)snapshot.put("queue",Track.pack(queueCopy)).put("order",new JSONArray(orderCopy));
                byte[] data=snapshot.toString().getBytes("UTF-8");
                if(list)Store.save(this,"deck-snapshot",data);
                else Store.savePosition(this,rev,size,data);
            }catch(Exception e){
                Journal.event(this,"播放记录保存失败 · "+e.getClass().getSimpleName());
                clock.post(()->{if(!destroyed){message="播放记录尚未保存，请检查存储空间";state();}});
            }
        });
    }
    private void invalidateOrder(){
        observedOrder=null;
        nextChoice=null;
    }
    void saveList(){if(closed||destroyed)return;invalidateOrder();revision=UUID.randomUUID().toString();persist(true);}
    // queue stays in source order. All navigation and display use these source indices.
    final ArrayList<Integer> order=new ArrayList<>();
    private void resetOrder(boolean shuffle,int first){
        resetOrder(shuffle,first,random);
    }
    private void resetOrder(boolean shuffle,int first,Random generator){
        invalidateOrder();
        order.clear();
        for(int i=0;i<queue.size();i++)order.add(i);
        if(shuffle&&!order.isEmpty()){
            Collections.shuffle(order,generator);
            Collections.swap(order,0,order.indexOf(first));
        }
        placePending();
    }
    private void placePending(){
        if(explicitNext.isEmpty())return;
        explicitNext.removeFirstOccurrence(index);
        order.removeAll(new HashSet<>(explicitNext));
        order.addAll(order.indexOf(index)+1,explicitNext);
    }
    void restoreOrder(JSONArray saved){
        invalidateOrder();
        order.clear();
        if(saved!=null&&saved.length()==queue.size()){
            boolean[] seen=new boolean[queue.size()];
            for(int i=0;i<saved.length();i++){
                int n=saved.optInt(i,-1);
                if(n<0||n>=seen.length||seen[n])break;
                seen[n]=true;order.add(n);
            }
        }
        if(order.size()!=queue.size()){
            resetOrder(mode==1,index);
            saveList();
        }
    }
    int cursor(){
        if(order.size()!=queue.size())resetOrder(mode==1,index);
        return order.indexOf(index);
    }
    void cycleMode(){
        if(defer(this::cycleMode))return;
        long seed=mode==0?random.nextLong():0L;
        RustBridge.Step step=mode==0
                ?beforeEdit(RustBridge.ENTER_SHUFFLE,0,queue.size(),seed)
                :beforeEdit(RustBridge.CYCLE,0);
        mode=(mode+1)%3;
        if(mode!=2)resetOrder(mode==1,index,mode==1?new Random(seed):random);
        mark=position();saveList();afterEdit(step);state();
    }
    void shuffle(List<Track> tracks){
        replace(tracks,0,true);
    }
    void replace(List<Track> tracks,int selected){
        replace(tracks,selected,false);
    }
    private void replace(List<Track> tracks,int selected,boolean shuffleAll){
        if(closed||destroyed||tracks.isEmpty())return;
        if(!restored){
            if(overflow)return;
            List<Track> selection=new ArrayList<>(tracks);
            defer(()->replace(selection,selected,shuffleAll));
            return;
        }
        // Use one independent stream per shuffle, whether diagnostics run or not.
        // Random play draws the starting item before Fisher-Yates uses that stream.
        boolean shuffled=shuffleAll||mode==1;
        long seed=shuffled?random.nextLong():0L;
        Random generator=shuffled?new Random(seed):random;
        int first=shuffleAll?generator.nextInt(tracks.size()):Math.max(0,Math.min(selected,tracks.size()-1));
        RustBridge.Step step=beforeEdit(shuffleAll?RustBridge.SHUFFLE_ALL:RustBridge.REPLACE,
                shuffleAll?0:first,tracks.size(),seed);
        if(shuffleAll)mode=1;
        release();queue.clear();queue.addAll(tracks);explicitNext.clear();history.clear();
        index=first;mark=0;
        resetOrder(shuffled,index,generator);saveList();afterEdit(step);resumeTrack("手动选曲");
    }
    void shift(ArrayDeque<Integer> values,int at,int delta){
        ArrayDeque<Integer> copy=new ArrayDeque<>(values);values.clear();
        for(int n:copy){if(delta<0&&n==at)continue;values.add(n>=at?n+delta:n);}
    }
    void insert(Track t){
        if(defer(()->insert(t)))return;
        int pos=cursor(),at=-1,from=-1;
        String key=t.mediaKey();
        for(int i=pos+1;i<order.size();i++){
            if(queue.get(order.get(i)).mediaKey().equals(key)){from=i;at=order.get(i);break;}
        }
        // Match media on the host. Only the matched source index crosses JNI.
        RustBridge.Step step=beforeEdit(RustBridge.INSERT,at);
        if(from>=0)order.remove(from);
        if(at<0){
            at=index+1;
            if(queue.isEmpty())at=0;
            shift(explicitNext,at,1);shift(history,at,1);
            for(int i=0;i<order.size();i++)if(order.get(i)>=at)order.set(i,order.get(i)+1);
            queue.add(at,t);
        }
        order.add(pos+1,at);
        if(pos>=0){explicitNext.removeFirstOccurrence(at);explicitNext.addFirst(at);}
        mark=position();saveList();afterEdit(step);state();
    }
    private void stopQueue(){
        release();mark=0;want=false;abandonFocus();stopForeground(true);notificationShown=false;
    }
    void clearQueue(){
        if(defer(this::clearQueue))return;
        RustBridge.Step step=beforeEdit(RustBridge.CLEAR,0);
        stopQueue();queue.clear();order.clear();explicitNext.clear();history.clear();index=0;
        saveList();afterEdit(step);state();
    }
    void remove(int n){
        if(defer(()->remove(n))||n<0||n>=queue.size())return;
        RustBridge.Step step=beforeEdit(RustBridge.REMOVE,n);
        int pos=cursor();mark=position();
        queue.remove(n);order.remove(Integer.valueOf(n));
        for(int i=0;i<order.size();i++)if(order.get(i)>n)order.set(i,order.get(i)-1);
        shift(explicitNext,n,-1);shift(history,n,-1);
        if(n==index){
            stopQueue();index=order.isEmpty()?0:order.get(pos%order.size());
            explicitNext.removeFirstOccurrence(index);
        }else if(n<index)index--;
        saveList();afterEdit(step);state();
    }
    void select(int n){select(n,"手动选曲",RustBridge.SELECT);}
    private void select(int n,String trigger,int op){
        if(defer(()->select(n,trigger,op))||n<0||n>=queue.size())return;
        RustBridge.Step step=beforeEdit(op,n);
        if(n!=index){history.addLast(index);while(history.size()>256)history.removeFirst();}
        activate(n,trigger,step);
    }
    private void activate(int n,String trigger,RustBridge.Step step){
        release();index=n;mark=0;
        explicitNext.removeFirstOccurrence(n);
        if(!explicitNext.isEmpty()){placePending();saveList();}else saveMark();
        afterEdit(step);
        resumeTrack(trigger);
    }
    int nextIndex(){return nextIndex(cursor(),false);}
    private int nextIndex(int pos,boolean finished){
        if(pos<0)return -1;
        if(finished&&mode==2&&explicitNext.isEmpty())return index;
        if(pos+1<order.size())return order.get(pos+1);
        // Stable round boundary preview, including across process restarts.
        if(mode==1&&pos>0)return order.get(new Random(revision.hashCode()).nextInt(pos));
        return order.get(0);
    }
    private RustBridge.Step beforeEdit(int op,int arg){
        return beforeEdit(op,arg,-1,0L);
    }
    private RustBridge.Step beforeEdit(int op,int arg,int newSize,long seed){
        if(replaying||!rust.enabled()||destroyed||order.size()!=queue.size()||newSize>RustBridge.MAX_EDIT_SIZE)return null;
        if(op==RustBridge.INSERT&&arg<0&&order.size()>=RustBridge.MAX_EDIT_SIZE)return null;
        int[] before=RustBridge.snapshot(index,mode,order,explicitNext,history);
        return before==null?null:new RustBridge.Step(op,arg,revision.hashCode(),before,newSize,seed);
    }
    private void afterEdit(RustBridge.Step step){
        if(step!=null)compareQueue(step);
    }
    // A progress update never copies the queue. Restore checks the normalized
    // state after Java has read and reconciled its two persisted records.
    private void compareQueue(RustBridge.Step step){
        if(!restored||destroyed||!rust.enabled()||order.size()!=queue.size()||order.size()>1_000_000){
            nextChoice=null;
            return;
        }
        if(step==null&&observedOrder==null&&!order.isEmpty())step=beforeEdit(RustBridge.RESTORE,0);
        boolean pending=!explicitNext.isEmpty();
        if(observedOrder==null||observedOrder.length!=order.size()||!revision.equals(observedRevision)){
            int[] copy=new int[order.size()];
            for(int i=0;i<copy.length;i++)copy[i]=order.get(i);
            observedOrder=copy;
            observedRevision=revision;
        }else if(step==null&&index==observedIndex&&mode==observedMode&&pending==observedPending)return;
        observedIndex=index;
        observedMode=mode;
        observedPending=pending;
        int pos=order.indexOf(index);
        int manual=nextIndex(pos,false),natural=nextIndex(pos,true);
        int[] after=step==null?null:RustBridge.snapshot(index,mode,order,explicitNext,history);
        if(QueueStrategy.TRIAL.equals(strategy)&&after!=null&&pos>=0){
            nextChoice=rust.compareForUse(revision,index,mode,pending,observedOrder,
                    pos,manual,natural,step,after);
        }else{
            nextChoice=null;
            rust.compare(index,mode,pending,revision.hashCode(),observedOrder,
                    pos,manual,natural,step,after);
        }
    }
    String queueStrategy(){return strategy;}
    int rustNextUses(){return rustUses;}
    boolean hasRustNext(){return verifiedNext(order.indexOf(index),false)>=0;}
    private int verifiedNext(int pos,boolean finished){
        if(!QueueStrategy.TRIAL.equals(strategy)||closed||destroyed||nextChoice==null
                ||observedOrder==null||observedOrder.length!=order.size()||order.size()!=queue.size())return -1;
        return rust.verifiedNext(nextChoice,revision,index,mode,!explicitNext.isEmpty(),observedOrder,pos,finished);
    }
    private int chooseNext(int pos,boolean finished){
        if(!QueueStrategy.TRIAL.equals(strategy))return nextIndex(pos,finished);
        int next=verifiedNext(pos,finished);
        if(next<0){
            if(!loggedMiss){
                loggedMiss=true;
                playbackEvent("下一首由 Java 计算，"+(rust.enabled()?"当前队列尚无已核对结果":"Rust 已停用"));
            }
            return nextIndex(pos,finished);
        }
        rustUses++;
        if(finished?!loggedNatural:!loggedManual){
            playbackEvent("已采用 Rust 下一首，触发="+(finished?"自动续播":"手动切歌"));
            if(finished)loggedNatural=true;else loggedManual=true;
        }
        return next;
    }
    void step(int delta,boolean finished){
        if(finished&&!restored)return;
        if(defer(()->step(delta,finished))||queue.isEmpty())return;
        int pos=cursor();
        if(delta<0){
            RustBridge.Step step=beforeEdit(RustBridge.PREVIOUS,0);
            int previous=history.isEmpty()?order.get((pos+order.size()-1)%order.size()):history.removeLast();
            if(mode==1&&previous!=index&&order.indexOf(previous)!=pos-1){
                order.remove(Integer.valueOf(previous));order.add(order.indexOf(index),previous);saveList();
            }
            activate(previous,"手动切歌",step);return;
        }
        int next=chooseNext(pos,finished);
        if(mode==1&&pos==order.size()-1&&order.size()>1){
            // The previous revision picks the first track. The new seed orders the rest.
            long seed=random.nextLong();
            RustBridge.Step step=explicitNext.isEmpty()?beforeEdit(
                    finished?RustBridge.AUTO_ROUND:RustBridge.NEXT_ROUND,0,queue.size(),seed):null;
            resetOrder(true,next,new Random(seed));
            history.addLast(index);while(history.size()>256)history.removeFirst();
            release();index=next;mark=0;saveList();afterEdit(step);resumeTrack(finished?"自动续播":"手动切歌");return;
        }
        select(next,finished?"自动续播":"手动切歌",finished?RustBridge.AUTO:RustBridge.NEXT);
    }
    void toggle(){if(defer(this::toggle))return;if(want)pauseTrack();else resumeTrack();}
    void pauseTrack(){
        if(defer(this::pauseTrack))return;
        if(replaying){want=false;saveMark();return;}
        completionEpoch++;
        if(storageFailureAt>=0){release();message="";}
        else cancelStorageRetry();
        want=false;if(audio!=null)audio.pause();saveMark();abandonFocus();Journal.event(this,"暂停播放，进度 "+mark+" ms");
        if(!capsuleKeepsForeground)stopForeground(false);
        state();
    }
    private void playbackEvent(String event){
        Journal.event(this,event+" · 开机="+SystemClock.elapsedRealtime()+" ms");
    }
    private boolean takeFocus(){
        if(hasFocus&&!focusPaused)return true;
        if(focusListener!=null)abandonFocus();
        AudioManager.OnAudioFocusChangeListener request=new AudioManager.OnAudioFocusChangeListener(){
            @Override public void onAudioFocusChange(int change){
                clock.post(()->{if(focusListener==this)focusChanged(change);});
            }
        };
        int result=audioManager.requestAudioFocus(request,AudioManager.STREAM_MUSIC,AudioManager.AUDIOFOCUS_GAIN);
        playbackEvent("音频焦点：申请媒体播放，结果="+(result==AudioManager.AUDIOFOCUS_REQUEST_GRANTED?"获准":"未获准"));
        if(result!=AudioManager.AUDIOFOCUS_REQUEST_GRANTED)return false;
        focusListener=request;
        finishDuck("重新申请获准");
        hasFocus=true;focusPaused=false;ducked=false;return true;
    }
    private void abandonFocus(){
        finishDuck("释放焦点");
        if(hasFocus||focusPaused||ducked)playbackEvent("音频焦点：释放");
        hasFocus=false;focusPaused=false;ducked=false;
        AudioManager.OnAudioFocusChangeListener previous=focusListener;
        focusListener=null;
        if(previous!=null)audioManager.abandonAudioFocus(previous);
        if(audio!=null)audio.setDucking(false);
    }
    private void applyFocusVolume(boolean lower){
        if(audio==null||!ready){
            if(lower)playbackEvent("音频焦点：已标记降音，等待音频就绪");
            return;
        }
        if(audio.setDucking(lower))playbackEvent("音频焦点："+(lower?"已应用降音，音乐通道增益 20%":"已恢复音乐通道增益至 100%")+"，引擎回读="+audio.volumeReading());
        else playbackEvent("音频焦点："+(lower?"降音未应用":"音量恢复未应用"));
    }
    void focusChanged(int change){
        if(destroyed||(!hasFocus&&!want))return;
        if(change==AudioManager.AUDIOFOCUS_LOSS){
            playbackEvent("音频焦点：丢失，暂停播放");
            pauseTrack();return;
        }
        if(change==AudioManager.AUDIOFOCUS_LOSS_TRANSIENT){
            completionEpoch++;
            boolean wasPlaying=playing();
            focusPaused=true;if(audio!=null)audio.pause();saveMark();
            playbackEvent("音频焦点：临时丢失，"+(wasPlaying&&!playing()?"音乐已暂停":"等待恢复后播放"));
        }else if(change==AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK){
            playbackEvent("音频焦点：收到可降音通知");
            if(duckAt<0){
                duckAt=SystemClock.elapsedRealtime();
                prefs().edit().putBoolean("serviceDucked",true).commit();
                clock.postDelayed(duckCheck,10000);
            }
            ducked=true;applyFocusVolume(true);
        }else if(change==AudioManager.AUDIOFOCUS_GAIN){
            boolean wasPaused=focusPaused;
            playbackEvent("音频焦点：恢复");
            hasFocus=true;focusPaused=false;
            if(ducked)applyFocusVolume(false);
            finishDuck("焦点恢复");
            ducked=false;
            if(want&&ready){
                if(probingEnd){
                    if(wasPaused)resumeTrack("中断后恢复焦点");
                    else state();
                    return;
                }
                audio.start();
                if(wasPaused)playbackEvent("音频焦点："+(playing()?"音乐已恢复播放":"恢复播放后引擎尚未进入播放状态"));
            }
        }else playbackEvent("音频焦点：收到其他变化 "+change);
        state();
    }
    String playbackStatus(){if(!message.isEmpty())return message;if(current()==null)return "尚未选择歌曲";if(!want)return "已暂停";if(focusPaused)return "等待其他音频结束";if(!ready)return "正在读取音频…";return playing()?(ducked?"正在播放 · 暂时降低音量":"正在播放"):"正在缓冲…";}
    void resumeTrack(){resumeTrack("播放或续播");}
    boolean advanceClock(){return want&&ready&&!focusPaused;}
    private void resumeTrack(String trigger){
        if(defer(()->resumeTrack(trigger))||storageRetryPending)return;
        Track track=current();if(track==null)return;
        if(replaying){want=true;startupTrigger=trigger;return;}
        if(!want)cancelStorageRetry();
        startTrack(track,trigger);
    }
    private void startTrack(Track track,String trigger){
        if(!takeFocus()){want=false;cancelStorageRetry();message="其他应用正在使用音频，请稍后重试";state();return;}
        if(probingEnd)release();
        if(explicitNext.removeFirstOccurrence(index))persist(false);
        if(!ready&&audio==null&&!loading)requestAt=SystemClock.elapsedRealtime();
        playbackProblem="";playbackEvent((track.remote()?"服务器":"本地")+"播放请求，队列第 "+(index+1)+" 首，触发="+trigger+"，标题="+track.title().replaceAll("[\\r\\n]"," "));
        want=true;message="";startService(new Intent(this,Deck.class));
        if(ready){audio.setDucking(ducked);audio.start();state();return;}if(audio!=null||loading){state();return;}
        prepare(track);
    }
    private void cancelStorageRetry(){
        clock.removeCallbacks(storageRetryTask);
        storageRetryPending=false;storageFailureAt=-1;storageAttempts=0;waitForMountUntil=0;
        pendingStorageSource=null;
    }
    private void retryStorage(boolean mounted){
        Track track=current();
        if(destroyed||closed||track==null||track.remote())return;
        boolean lateMount=mounted&&SystemClock.elapsedRealtime()<waitForMountUntil;
        if(!storageRetryPending&&!lateMount)return;
        clock.removeCallbacks(storageRetryTask);
        storageRetryPending=false;waitForMountUntil=0;pendingStorageSource=null;
        storageAttempts=lateMount?STORAGE_RETRY_MS.length+1:storageAttempts+1;
        SourceAccess.clearRoute(Uri.parse(track.id()));
        playbackEvent("本地来源重试，队列第 "+(index+1)+" 首，第 "+storageAttempts+" 次，触发="+(mounted?"存储挂载":"短延时"));
        if(lateMount)startTrack(track,"存储挂载重试");
        else prepare(track);
    }
    private void sourceUnavailable(SourceAccess.Unavailable error){
        loading=false;copied=false;
        playbackEvent("本地来源打开失败，队列第 "+(index+1)+" 首，"+error.details);
        if(!want){
            release();message="";state();return;
        }
        if(error.problem==SourceAccess.Problem.AUTHORIZATION){
            failed("本地存储访问被拒绝，请检查音乐目录授权或重新授权原目录");return;
        }
        if(error.problem==SourceAccess.Problem.FILE_MISSING){
            failed("音乐目录可读，但找不到这首歌，请检查文件是否仍在原位置");return;
        }
        long now=SystemClock.elapsedRealtime();
        if(storageFailureAt<0)storageFailureAt=now;
        if(storageAttempts>=STORAGE_RETRY_MS.length){
            long mountDeadline=storageAttempts==STORAGE_RETRY_MS.length?storageFailureAt+STORAGE_MOUNT_WINDOW_MS:0;
            failed(error.problem==SourceAccess.Problem.WAIT_FOR_VOLUME
                    ?"音乐所在存储卷尚未就绪，挂载后可重试"
                    :"本地文件暂不可读，请检查存储是否就绪或文件是否仍在原位置，再重试");
            waitForMountUntil=mountDeadline;
            if(mountDeadline>0)pendingStorageSource=error;
            return;
        }
        storageRetryPending=true;pendingStorageSource=error;
        message="正在等待存储就绪…";
        long delay=Math.max(0,storageFailureAt+STORAGE_RETRY_MS[storageAttempts]-now);
        playbackEvent("本地来源暂不可读，"+delay+" ms 后重试");
        clock.postDelayed(storageRetryTask,delay);
        state();
    }
    String gainKey(Track track){return track.id()+"|"+track.get("mtime")+"|"+track.get("size");}
    void prepare(Track track){
        String key=gainKey(track);
        boolean useGain=prefs().getBoolean("replayGain",false);
        gainMs=0;
        gainSource=useGain?(track.remote()?"服务器":"内存"):"关闭";
        gainPending=false;
        preparedPlayer=null;preparedTrack=null;preparedCopy=null;
        if(useGain&&!track.remote()&&gainCache.get(key)==null){
            loading=true;gainPending=true;final int token=generation;
            boolean reusable=track.data.optLong("mtime")>0&&track.data.optLong("size")>0;
            reader.execute(()->{
                if(token!=generation)return;
                long start=SystemClock.elapsedRealtime();
                JSONObject saved=reusable?readSavedGain(key):null;
                JSONObject tags=saved!=null?saved:readGain(Uri.parse(track.id()),"预读");
                long cost=SystemClock.elapsedRealtime()-start;
                clock.post(()->{
                    if(token!=generation)return;
                    gainMs=cost;
                    gainSource=saved!=null?"缓存":tags!=null?"文件":"待补读";
                    gainPending=false;
                    if(tags!=null)gainCache.put(key,tags);
                    if(preparedPlayer!=null&&preparedPlayer==audio){
                        SoftPlayer p=preparedPlayer;Track t=preparedTrack;java.io.File copy=preparedCopy;
                        preparedPlayer=null;preparedTrack=null;preparedCopy=null;
                        finishPrepared(p,t,copy);
                    }
                });
                if(reusable&&saved==null&&tags!=null&&token==generation)saveGain(key,tags);
            });
        }
        openPlayer(track,null);
    }
    private JSONObject readGain(Uri uri,String stage){
        try{return ReplayGain.read(this,uri);}
        catch(Exception ex){
            String errors=ex instanceof SourceAccess.Unavailable?((SourceAccess.Unavailable)ex).errors:ex.getClass().getSimpleName();
            Journal.event(this,"ReplayGain "+stage+"失败 · "+errors);
            return null;
        }
    }
    private void ensureDiskGainCache(){
        if(diskGainCache!=null)return;
        diskGainCache=new LinkedHashMap<String,JSONObject>(256,0.75f,true){
            @Override protected boolean removeEldestEntry(Map.Entry<String,JSONObject> eldest){return size()>DISK_GAIN_LIMIT;}
        };
        java.io.File file=new java.io.File(getFilesDir(),"gain-cache-v2.json");
        if(!file.exists())return;
        try{
            byte[] bytes=Library.bytes(new android.util.AtomicFile(file).openRead(),8*1024*1024);
            JSONArray entries=new JSONArray(new String(bytes,"UTF-8"));
            for(int i=0;i<entries.length();i++){
                JSONObject item=entries.optJSONObject(i);
                if(item==null)continue;
                String k=item.optString("k","");
                JSONObject t=item.optJSONObject("t");
                if(!k.isEmpty()&&t!=null)diskGainCache.put(k,t);
            }
        }catch(Exception ignored){}
    }
    private void writeDiskGainCache(){
        if(diskGainCache==null)return;
        try{
            JSONArray entries=new JSONArray();
            for(Map.Entry<String,JSONObject> e:diskGainCache.entrySet())
                entries.put(new JSONObject().put("k",e.getKey()).put("t",e.getValue()));
            Store.write(new java.io.File(getFilesDir(),"gain-cache-v2.json"),entries.toString().getBytes("UTF-8"));
        }catch(Exception ignored){}
    }
    private String gainSlot(String key){return "g"+(key.hashCode()&255);}
    private JSONObject readLegacySavedGain(String key){
        String record=getSharedPreferences("gain-v1",0).getString(gainSlot(key),null);
        if(record==null)return null;
        try{
            JSONObject entry=new JSONObject(record);
            return key.equals(entry.optString("key"))?entry.optJSONObject("tags"):null;
        }catch(JSONException invalid){return null;}
    }
    private JSONObject readSavedGain(String key){
        ensureDiskGainCache();
        JSONObject found=diskGainCache.get(key);
        if(found!=null)return found;
        JSONObject legacy=readLegacySavedGain(key);
        if(legacy!=null){
            diskGainCache.put(key,legacy);
            writeDiskGainCache();
        }
        return legacy;
    }
    private void saveGain(String key,JSONObject tags){
        ensureDiskGainCache();
        diskGainCache.put(key,tags);
        writeDiskGainCache();
    }
    private void finishPrepared(SoftPlayer p,Track track,java.io.File localCopy){
        if(audio!=p)return;
        if(prepareTimeout!=null)clock.removeCallbacks(prepareTimeout);
        loading=false;
        ready=true;
        if(storageAttempts>0)playbackEvent("本地来源重试成功，队列第 "+(index+1)+" 首，第 "+storageAttempts+" 次");
        cancelStorageRetry();message="";
        if(localCopy!=null)Journal.event(this,"兼容路径播放成功：原路径读取或解码兼容问题已绕过");
        try{
            int actual=p.getDuration(),old=track.data.optInt("duration",0);
            if(actual>0&&(old<=0||Math.abs(actual-old)>1000)){track.data.put("duration",actual);saveList();}
        }catch(Exception ignored){}
        refreshGain();
        if(ducked)applyFocusVolume(true);
        playbackEvent("音频已就绪，时长 "+p.getDuration()+" ms，准备耗时="+(SystemClock.elapsedRealtime()-requestAt)+
                " ms，分段毫秒：ReplayGain="+gainMs+"("+gainSource+")，"+p.openingTimes());
        if(mark>0)p.seekTo(mark);
        if(want&&!focusPaused)p.start();else p.pause();
        state();
    }
    private void openPlayer(Track track,java.io.File localCopy){
        try{SoftPlayer player=new SoftPlayer(this);audio=player;
            player.requestAt=requestAt;
            player.setAudioStreamType(AudioManager.STREAM_MUSIC);
            player.setWakeMode(this,PowerManager.PARTIAL_WAKE_LOCK);
            player.setOnPreparedListener(p->{
                if(audio!=p)return;
                if(gainPending){
                    preparedPlayer=p;preparedTrack=track;preparedCopy=localCopy;
                    return;
                }
                finishPrepared(p,track,localCopy);
            });
            player.setOnCompletionListener(this::completed);
            player.setOnErrorListener((p,w,x)->{if(p==audio){playbackProblem=p.failureReason();Journal.event(this,"播放失败分类="+playbackProblem+"，阶段=prepare/play，输入="+(localCopy==null?"原始来源":"已复制本地文件")+"，what="+w+" extra="+x);fallback(track);}return true;});
            if(track.remote())player.setDataSource(Server.load(this).stream(track));
            else if(localCopy!=null)player.setDataSource(localCopy.getAbsolutePath());
            else player.setDataSource(this,Uri.parse(track.id()));
            prepareTimeout=()->{if(audio==player&&!ready)failed("读取或播放准备超时");};clock.postDelayed(prepareTimeout,30000);
            player.prepareAsync();state();
        }catch(LinkageError e){Journal.event(this,"软解库加载失败 · "+e.getClass().getSimpleName());failed("软解库与设备架构不兼容");}catch(Exception e){playbackProblem=PlaybackFailure.exception(e,"打开数据源");Journal.event(this,"播放失败分类="+playbackProblem+"，阶段=打开数据源，异常="+e.getClass().getSimpleName());fallback(track);}
    }
    void fallback(Track track){
        if(track.remote()||copied){failed(playbackProblem.isEmpty()?"播放失败，原因尚未确定，请查看日志":playbackProblem);return;}
        if(ready)try{saveMark();}catch(Exception ignored){}
        releaseAudio();copied=true;loading=true;final int token=generation;
        message="正在兼容读取文件…";state();
        reader.execute(()->{
            if(token!=generation)return;
            String stage="兼容文件复制";
            try{
                java.io.File original=SourceAccess.cache(this,Uri.parse(track.id()),()->token!=generation);
                clock.post(()->{
                    if(token!=generation){original.delete();return;}
                    loading=false;cached=original;message="";
                    Journal.event(this,"兼容文件复制成功：已复制 "+original.length()+" 字节，开始解码");
                    openPlayer(track,original);
                });
            }catch(SourceAccess.Unavailable ex){
                clock.post(()->{if(token==generation)sourceUnavailable(ex);});
            }catch(Exception ex){
                String reason=PlaybackFailure.exception(ex,stage);
                clock.post(()->{
                    if(token!=generation)return;
                    Journal.event(this,"播放失败分类="+reason+"，阶段="+stage+"，异常="+ex.getClass().getSimpleName());
                    failed(reason);
                });
            }
        });
    }
    private void pauseForStorageInterruption(String statusMessage,String logPrefix){
        if(ready){
            int pos=position();
            if(pos>0||mark==0)mark=pos;
            persist(false);
        }
        release();want=false;abandonFocus();stopForeground(true);notificationShown=false;
        message=statusMessage;
        Track track=current();
        playbackEvent(logPrefix+mark+" ms"+(track==null?"":"，标题="+track.title()));
        state();
    }
    private int endDecision(boolean current,boolean local,int pos,int dur,int availability){
        int flags=(current?PlaybackEnd.CURRENT:0)|(want?PlaybackEnd.WANT:0)
                |(focusPaused?PlaybackEnd.FOCUS_PAUSED:0)|(local?PlaybackEnd.LOCAL:0)
                |(closed||destroyed?PlaybackEnd.CLOSED:0)|(ready?PlaybackEnd.READY:0);
        int action=PlaybackEnd.decide(flags,pos,dur,availability);
        rust.compareEnd(flags,pos,dur,availability,action);
        return action;
    }
    private void completed(SoftPlayer p){
        if(p!=audio||destroyed||closed||!ready)return;
        Track track=current();
        int pos=p.getCurrentPosition(),dur=duration();
        int action=endDecision(track!=null,track!=null&&!track.remote(),pos,dur,PlaybackEnd.UNKNOWN);
        if(action==PlaybackEnd.PROBE){
            final int savedPos=pos>0?pos:mark,token=++completionEpoch;
            final Uri uri=Uri.parse(track.id());
            probingEnd=true;mark=savedPos;persist(false);
            reader.execute(()->{
                boolean readable=SourceAccess.isReadable(Deck.this,uri);
                clock.post(()->{
                    if(destroyed||closed)return;
                    int result=endDecision(token==completionEpoch&&audio==p&&current()==track,
                            true,pos,dur,readable?PlaybackEnd.READABLE:PlaybackEnd.UNREADABLE);
                    if(result==PlaybackEnd.PRESERVE){
                        mark=savedPos;persist(false);
                        release();want=false;abandonFocus();stopForeground(true);notificationShown=false;
                        message="存储读取中断，已保留当前进度";
                        playbackEvent("本地播放提前中断（"+savedPos+"/"+dur+" ms），来源不可读，已保留进度未切歌，标题="+track.title());
                        state();
                        return;
                    }
                    if(result!=PlaybackEnd.ADVANCE)return;
                    playbackEvent("本地音频提前结束（"+savedPos+"/"+dur+" ms），来源仍可读，继续下一首");
                    step(1,true);
                });
            });
            return;
        }
        if(action==PlaybackEnd.ADVANCE)step(1,true);
    }
    private void failed(String reason){if(ready)try{saveMark();}catch(Exception ignored){}release();want=false;abandonFocus();
        Journal.event(this,"播放最终失败："+reason);message=reason;stopForeground(true);notificationShown=false;state();}
    void release(){cancelStorageRetry();releaseAudio();}
    private void releaseAudio(){probingEnd=false;if(prepareTimeout!=null){clock.removeCallbacks(prepareTimeout);prepareTimeout=null;}appliedGainDb=0;releaseGain();generation++;gainPending=false;preparedPlayer=null;preparedTrack=null;preparedCopy=null;loading=false;copied=false;ready=false;if(audio!=null){audio.release();audio=null;}if(cached!=null){cached.delete();cached=null;}}
    void releaseGain(){}
    void refreshGain(){
        if(audio==null||!ready)return;
        Track track=current();final SoftPlayer player=audio;
        if(!prefs().getBoolean("replayGain",false)||track==null){applyGain(player,null);return;}
        JSONObject remote=track.data.optJSONObject("replayGain");
        if(track.remote()){applyGain(player,remote);return;}
        String key=gainKey(track);
        JSONObject memory=gainCache.get(key);
        if(memory!=null){applyGain(player,memory);return;}
        applyGain(player,null);
        Uri source=cached!=null?Uri.fromFile(cached):Uri.parse(track.id());
        int token=generation;
        reader.execute(()->{
            if(token!=generation)return;
            JSONObject tags=readGain(source,"补读");
            if(tags==null)return;
            clock.post(()->{
                if(audio!=player)return;
                gainCache.put(key,tags);
                if(prefs().getBoolean("replayGain",false))applyGain(player,tags);
            });
        });
    }
    void applyGain(SoftPlayer player,JSONObject tags){
        if(player!=audio||!ready)return;releaseGain();double gain=ReplayGain.db(tags);appliedGainDb=gain;
        try{player.setGain(gain);Journal.event(this,"ReplayGain PCM 增益 "+String.format(java.util.Locale.ROOT,"%.2f dB",gain));}
        catch(Exception ex){appliedGainDb=0;player.setGain(0);Journal.event(this,"ReplayGain 不可用 · "+ex.getClass().getSimpleName());}
    }
    PendingIntent command(String a,int code){return PendingIntent.getService(this,code,new Intent(this,Deck.class).setAction(a),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);}
    private void updateArtwork(Track track){
        String key=track==null?null:CoverArt.key(track);
        if(!Objects.equals(artworkKey,key)){
            artworkRequest++;
            if(artworkTask!=null)artworkTask.cancel(true);
            clock.removeCallbacks(retryArtwork);
            artworkTask=null;
            artworkKey=key;
            artwork=null;
            retryArtworkAfter=0;
            retriedArtwork=false;
        }
        if(key==null || artworkTask!=null || artwork!=null || SystemClock.elapsedRealtime()<retryArtworkAfter)return;
        final int request=++artworkRequest;
        artworkTask=artworkReader.submit(()->{
            Bitmap image;
            boolean failed=false;
            try{image=CoverArt.read(this,track,256);}
            catch(Exception ignored){image=null;failed=true;}
            final Bitmap result=image;
            final boolean retry=failed;
            clock.post(()->{
                if(destroyed || request!=artworkRequest)return;
                artworkTask=null;
                artwork=result;
                if(result==null){
                    retryArtworkAfter=retry?SystemClock.elapsedRealtime()+15000:Long.MAX_VALUE;
                    if(retry && want && !retriedArtwork){
                        retriedArtwork=true;
                        clock.postDelayed(retryArtwork,15000);
                    }
                    return;
                }
                publishMedia(current());
            });
        });
    }
    void state(){
        if(replaying)return;
        scheduleCheckpoint();
        compareQueue(null);
        Track t=current();
        long actions=PlaybackState.ACTION_PLAY|PlaybackState.ACTION_PAUSE|PlaybackState.ACTION_PLAY_PAUSE|PlaybackState.ACTION_SKIP_TO_NEXT|PlaybackState.ACTION_SKIP_TO_PREVIOUS|PlaybackState.ACTION_SEEK_TO;
        int s=t==null?PlaybackState.STATE_STOPPED:playing()?PlaybackState.STATE_PLAYING:want&&!focusPaused?PlaybackState.STATE_BUFFERING:PlaybackState.STATE_PAUSED;
        session.setPlaybackState(new PlaybackState.Builder().setActions(actions).setState(s,position(),playing()?1f:0f).build());
        updateArtwork(t);
        publishMedia(t);
        if(change!=null)change.run();
    }
    void setHomeVisible(boolean visible){
        homeVisible=visible;
        if(capsule!=null||prefs().getBoolean(PlaybackCapsule.ENABLED,false))refreshCapsule();
    }
    void refreshCapsule(){
        if(!destroyed)publishMedia(current());
    }
    @Override public void onConfigurationChanged(android.content.res.Configuration config){
        super.onConfigurationChanged(config);
        if(capsule!=null){
            closeCapsule();
            refreshCapsule();
        }
    }
    private void closeCapsule(){
        if(capsule!=null){capsule.close();capsule=null;}
    }
    private boolean showCapsule(Bitmap cover){
        if(!prefs().getBoolean(PlaybackCapsule.ENABLED,false)){
            closeCapsule();
            return false;
        }
        if(homeVisible||!(want||ready||notificationShown)){
            if(capsule!=null)capsule.hide();
            return false;
        }
        if(capsule==null)capsule=new PlaybackCapsule(this);
        return capsule.show(cover,want);
    }
    private void publishMedia(Track t){
        NotificationManager nm=(NotificationManager)getSystemService(NOTIFICATION_SERVICE);
        if(t==null){
            closeCapsule();
            if(capsuleKeepsForeground)stopForeground(true);
            capsuleKeepsForeground=false;
            session.setMetadata(null);
            publishedTrack=null;publishedMetadata=null;publishedArtwork=null;
            notificationShown=false;nm.cancel(7);
            return;
        }
        if(defaultArtwork==null)defaultArtwork=CoverArt.placeholder(this);
        Bitmap cover=artwork!=null?artwork:defaultArtwork;
        boolean keepForeground=showCapsule(cover);
        boolean foregroundChanged=capsuleKeepsForeground!=keepForeground;
        if(capsuleKeepsForeground&&!keepForeground&&!want)stopForeground(false);
        capsuleKeepsForeground=keepForeground;
        int length=duration();
        String title=t.title(),artist=t.get("artist"),album=t.get("album");
        boolean changed=publishedTrack!=t || publishedArtwork!=cover
                || publishedMetadata.getLong(MediaMetadata.METADATA_KEY_DURATION)!=length
                || !title.equals(publishedMetadata.getString(MediaMetadata.METADATA_KEY_TITLE))
                || !artist.equals(publishedMetadata.getString(MediaMetadata.METADATA_KEY_ARTIST))
                || !album.equals(publishedMetadata.getString(MediaMetadata.METADATA_KEY_ALBUM));
        if(changed){
            publishedMetadata=new MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE,title)
                    .putString(MediaMetadata.METADATA_KEY_ARTIST,artist).putString(MediaMetadata.METADATA_KEY_ALBUM,album)
                    .putLong(MediaMetadata.METADATA_KEY_DURATION,length)
                    .putBitmap(MediaMetadata.METADATA_KEY_ART,cover).putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART,cover).build();
            session.setMetadata(publishedMetadata);
            publishedTrack=t;publishedArtwork=cover;
        }
        if(!want && !ready && !notificationShown && !keepForeground)return;
        if(!changed && notificationShown && notificationPlaying==want && !foregroundChanged)return;
        Notification.Builder b;
        if(Build.VERSION.SDK_INT>=26){nm.createNotificationChannel(new NotificationChannel("music","音乐播放",NotificationManager.IMPORTANCE_LOW));b=new Notification.Builder(this,"music");}else b=new Notification.Builder(this);
        Notification n=b.setSmallIcon(android.R.drawable.ic_media_play).setLargeIcon(cover).setOnlyAlertOnce(true)
              .setContentTitle(title).setContentText(artist)
              .setContentIntent(PendingIntent.getActivity(this,0,new Intent(this,Home.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT))
              .addAction(want?android.R.drawable.ic_media_pause:android.R.drawable.ic_media_play,want?"暂停":"播放",command("toggle",1))
              .addAction(android.R.drawable.ic_media_next,"下一首",command("next",2))
              .setStyle(new Notification.MediaStyle().setMediaSession(session.getSessionToken()).setShowActionsInCompactView(0,1)).build();
        if(want||keepForeground)startForeground(7,n);else nm.notify(7,n);
        notificationShown=true;notificationPlaying=want;
    }
    @Override public void onTrimMemory(int level){
        super.onTrimMemory(level);
        if(level>=ComponentCallbacks2.TRIM_MEMORY_BACKGROUND){
            playbackEvent("后台内存回收提示，trim="+level+"，播放中="+playing()+"，降音="+ducked);
        }else if(level>=ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW&&level<ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN){
            playbackEvent("系统内存紧张，trim="+level+"，播放中="+playing()+"，降音="+ducked);
        }
    }
    @Override public void onLowMemory(){
        super.onLowMemory();
        playbackEvent("系统低内存警告，播放中="+playing()+"，降音="+ducked);
    }
    @Override public void onTaskRemoved(Intent rootIntent){
        super.onTaskRemoved(rootIntent);
        playbackEvent("任务卡片被移除，播放中="+playing()+"，降音="+ducked);
    }
    public void onDestroy(){saveMark();destroyed=true;closeCapsule();artworkReader.shutdownNow();unregisterReceiver(storage);unregisterReceiver(shutdown);unregisterReceiver(noisy);clock.removeCallbacksAndMessages(null);release();abandonFocus();closeSession("服务销毁");reader.shutdownNow();session.release();stopForeground(true);super.onDestroy();}
}

