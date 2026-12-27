package car.salt.player;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.graphics.drawable.*;
import android.media.*;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.view.*;
import android.widget.*;
import android.text.InputType;
import android.text.TextUtils;
import org.json.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.*;

public final class Home extends Activity {
    private int INK,MUTED,ACCENT,PAPER,SOFT,surface,brand,playerAccent,onAccent,selection,lyricMuted;
    private boolean dark;
    final RemoteUi remoteUi=new RemoteUi(this);
    boolean remoteSeeking;
    private void applyPalette(boolean night){
        dark=night;
        INK=night?0xffedf3f5:0xff202d33;
        MUTED=night?0xffbfced4:0xff465c66;
        ACCENT=getColor(night?R.color.accent_night:R.color.accent_day);
        brand=getColor(R.color.blue_grey);
        PAPER=getColor(night?R.color.paper_night:R.color.paper_day);
        SOFT=night?0xff304049:0xffdfe7eb;
        surface=night?0xff222d33:Color.WHITE;
        playerAccent=night?0xff8fe1b3:0xff1d684c;
        onAccent=night?0xff113a30:0xfff2faf6;
        selection=night?0xff324e4b:0xffcbded8;
        lyricMuted=night?0xffb4c5cb:0xff455b66;
        setTheme(night?R.style.PlayerNight:R.style.PlayerDay);
    }
    private void toggleTheme(){
        SharedPreferences prefs=getPreferences(0);
        if(themeMode()!=0){
            saveThemeMode(dark?1:2);
            return;
        }
        Calendar now=Calendar.getInstance();
        boolean scheduled=scheduledNight(now);
        long boundary=nextBoundary(now);
        if(dark!=scheduled){
            prefs.edit().remove("themeUntil").apply();
            toast("已恢复按时间自动");
        }else{
            prefs.edit().putLong("themeUntil",boundary).apply();
            Calendar end=Calendar.getInstance();
            end.setTimeInMillis(boundary);
            String day=now.get(Calendar.DAY_OF_YEAR)==end.get(Calendar.DAY_OF_YEAR)?"今天":"明天";
            toast("已临时切换为"+(dark?"明亮":"暗夜")+"，"+day+
                (end.get(Calendar.HOUR_OF_DAY)==7?" 07:00":" 19:00")+" 恢复自动");
        }
        refreshTheme();
    }
    int themeMode(){
        SharedPreferences prefs=getPreferences(0);
        return prefs.getInt("themeMode",prefs.contains("dark")?(prefs.getBoolean("dark",false)?2:1):0);
    }
    static boolean scheduledNight(Calendar now){
        int hour=now.get(Calendar.HOUR_OF_DAY);
        return hour<7||hour>=19;
    }
    static long nextBoundary(Calendar now){
        Calendar end=(Calendar)now.clone();
        int hour=now.get(Calendar.HOUR_OF_DAY);
        if(hour>=19)end.add(Calendar.DATE,1);
        end.set(Calendar.HOUR_OF_DAY,hour<7||hour>=19?7:19);
        end.set(Calendar.MINUTE,0);end.set(Calendar.SECOND,0);end.set(Calendar.MILLISECOND,0);
        return end.getTimeInMillis();
    }
    boolean effectiveNight(){
        int mode=themeMode();
        if(mode!=0)return mode==2;
        Calendar now=Calendar.getInstance();
        long until=getPreferences(0).getLong("themeUntil",0);
        boolean temporary=until==nextBoundary(now);
        if(until!=0&&!temporary)getPreferences(0).edit().remove("themeUntil").apply();
        return scheduledNight(now)^temporary;
    }
    void saveThemeMode(int mode){
        getPreferences(0).edit().putInt("themeMode",mode).remove("themeUntil").apply();
        refreshTheme();
        if(page.equals("设置"))render();
    }
    final Runnable themeBoundary=this::refreshTheme;
    private boolean listeningForClock;
    private final BroadcastReceiver clockChanged=new BroadcastReceiver(){
        @Override public void onReceive(Context c,Intent intent){
            if(uiActive&&themeMode()==0)refreshTheme();
        }
    };
    void refreshTheme(){
        boolean night=effectiveNight();
        if(night!=dark){applyPalette(night);render();}
        timer.removeCallbacks(themeBoundary);
        if(uiActive&&themeMode()==0){
            Calendar now=Calendar.getInstance();
            timer.postDelayed(themeBoundary,nextBoundary(now)-now.getTimeInMillis());
        }
    }
    private void topButton(LinearLayout tools,String kind,String name,int color,Runnable click){
        FrameLayout slot=new FrameLayout(this);
        tools.addView(slot,new LinearLayout.LayoutParams(0,dp(48),1));
        ImageView symbol=new ImageView(this);symbol.setImageDrawable(new Glyph(kind,color));
        slot.addView(symbol,new FrameLayout.LayoutParams(dp(22),dp(22),Gravity.CENTER));
        slot.setTag(kind);slot.setContentDescription(name);slot.setFocusable(true);slot.setOnClickListener(v->click.run());
    }
    ImageView miniCover,playSymbol;
    View playIcon;
    TextView miniDetail;
    private ClipDrawable miniProgress;
    private int lastPhoneTab=-1;
    private View departingPlayer;
    private void phoneNavigation(){
        LinearLayout nav=row();body.addView(nav,-1,dp(52));
        topButton(nav,"songs","歌曲",ACCENT,()->{category="歌曲";group="";go("本地");});
        topButton(nav,"folder","文件夹",ACCENT,()->{category="文件夹";group="";go("本地");});
        topButton(nav,"scan","扫描音乐",ACCENT,()->go("扫描音乐"));
        topButton(nav,"server","服务器曲库",ACCENT,()->go("服务器"));
        topButton(nav,"settings","设置与日志",ACCENT,()->go("设置"));
        topButton(nav,"theme","切换明暗主题",ACCENT,this::toggleTheme);
        int previous=lastPhoneTab;
        int tab=page.equals("设置")?4:page.equals("服务器")?3:page.equals("扫描音乐")?2:category.equals("文件夹")?1:0;
        lastPhoneTab=tab;
        FrameLayout slot=(FrameLayout)nav.getChildAt(tab);
        slot.setSelected(true);slot.setClipChildren(false);
        View line=new View(this);line.setBackground(shape(playerAccent,2));
        slot.addView(line,new FrameLayout.LayoutParams(dp(20),dp(3),Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL));
        if(previous>=0&&previous!=tab&&uiActive){
            line.addOnLayoutChangeListener(new View.OnLayoutChangeListener(){
                @Override public void onLayoutChange(View v,int l,int t,int r,int b,int ol,int ot,int or,int ob){
                    v.removeOnLayoutChangeListener(this);
                    if(!uiActive||!v.isAttachedToWindow())return;
                    v.setTranslationX(nav.getChildAt(previous).getLeft()-slot.getLeft());
                    v.animate().translationX(0).setDuration(140).start();
                }
            });
        }
    }
    private void addMiniProgress(){
        miniProgress=new ClipDrawable(new ColorDrawable(playerAccent),Gravity.LEFT,ClipDrawable.HORIZONTAL);
        LayerDrawable background=new LayerDrawable(new Drawable[]{new ColorDrawable(surface),miniProgress});
        background.setLayerHeight(1,dp(2));background.setLayerGravity(1,Gravity.TOP|Gravity.FILL_HORIZONTAL);
        bar.setBackground(background);
    }
    ImageView icon(LinearLayout parent,String kind,String description,int color,Runnable run){
        ImageView v=new ImageView(this);v.setImageDrawable(new Glyph(kind,color));v.setContentDescription(description);pad(v,10,10);
        parent.addView(v,new LinearLayout.LayoutParams(dp(48),dp(48)));v.setFocusable(true);v.setOnClickListener(w->run.run());return v;
    }
    void navigation(LinearLayout rail,String name,int color,Runnable run,boolean active){
        LinearLayout r=row();pad(r,8,0);GradientDrawable bg=shape(active?SOFT:surface,0);float radius=dp(12);boolean first=name.equals("歌曲")||name.equals("扫描音乐");bg.setCornerRadii(first?new float[]{radius,radius,radius,radius,0,0,0,0}:new float[]{0,0,0,0,radius,radius,radius,radius});r.setBackground(bg);rail.addView(r,new LinearLayout.LayoutParams(-1,dp(55)));
        ImageView symbol=new ImageView(this);symbol.setImageDrawable(new Glyph(name.equals("文件夹")?"folder":name.equals("歌曲")?"songs":name.equals("扫描音乐")?"scan":"server",color));r.addView(symbol,new LinearLayout.LayoutParams(dp(23),dp(23)));
        TextView text=label(name,14,INK);pad(text,12,0);r.addView(text);r.setOnClickListener(v->run.run());
    }
    final ExecutorService io=Executors.newFixedThreadPool(3);
    final Handler timer=new Handler();
    Deck deck; boolean bound,scanning,libraryReady;boolean uiActive,seeking;
    static final Object scanLock=new Object();static final java.util.concurrent.atomic.AtomicInteger scanSerial=new java.util.concurrent.atomic.AtomicInteger();
    String libraryProblem="";boolean catalogComplete;ArrayList<Track> pendingCatalog;String pendingOwner="";boolean pendingComplete;
    String page="本地",category="歌曲",group="",query="",remoteTitle="",serverSearch="",serverNote="";
    volatile int request;int albumOffset;boolean remoteBusy,more;
    final ArrayList<Track> local=new ArrayList<>(),remote=new ArrayList<>(),visible=new ArrayList<>();
    JSONArray albums=new JSONArray();
    LinearLayout root,body,content,bar;TextView mini,play,clockText,lyricsText; SeekBar seek;
    ImageView art;Track rendered;
    final TreeMap<Integer,String> lines=new TreeMap<>();
    final ServiceConnection connection=new ServiceConnection(){
        public void onServiceConnected(ComponentName n,IBinder b){deck=((Deck.Link)b).service();deck.change=()->changed();deck.setHomeVisible(uiActive);render();changed();}
        public void onServiceDisconnected(ComponentName n){deck=null;render();}
    };
    public void onCreate(Bundle b){applyPalette(effectiveNight());super.onCreate(b);
        restoreUi();
        io.execute(()->{
            ArrayList<Track> loaded=new ArrayList<>();String problem="";
            try{loaded.addAll(Track.unpack(Library.load(this,"library")));}catch(Exception e){problem="本地曲库读取失败，原数据已保留";}
            CatalogStore.Snapshot snapshot=CatalogStore.load(this);final String warning=problem;
            ui(()->{resetSongOrder();local.addAll(loaded);remote.addAll(snapshot.songs);catalogLoaded=snapshot.found||!snapshot.error.isEmpty();catalogComplete=snapshot.complete;
                serverNote=!snapshot.error.isEmpty()?snapshot.error:snapshot.found&&!snapshot.complete?"曲库尚未读取完整，点击补全继续读取":"";
                libraryProblem=warning;libraryReady=true;if(warning.isEmpty())repairLegacyTitles(loaded);Journal.event(this,"恢复本地曲库 "+local.size()+" 首");render();releaseUnusedFolderGrants();});
        });
        if(b!=null){page=b.getString("page","本地");category=b.getString("category","歌曲");group=b.getString("group","");query=b.getString("query","");}
        render();bound=bindService(new Intent(this,Deck.class),connection,BIND_AUTO_CREATE);
        if(checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE)!=android.content.pm.PackageManager.PERMISSION_GRANTED)requestPermissions(new String[]{android.Manifest.permission.READ_EXTERNAL_STORAGE},90);}
    public void onRequestPermissionsResult(int requestCode,String[] permissions,int[] results){
        super.onRequestPermissionsResult(requestCode,permissions,results);
        if(requestCode==90){covers.evictAll();retryCoverAfter.evictAll();render();
            Journal.event(this,"存储读取权限 "+(results.length>0&&results[0]==0?"已授权":"未授权"));
            if(results.length>0&&results[0]==0&&deck!=null&&deck.current()!=null&&!deck.current().remote()&&!deck.message.isEmpty())deck.resumeTrack();
        }
    }
    protected void onSaveInstanceState(Bundle state){super.onSaveInstanceState(state);state.putString("page",page);state.putString("category",category);state.putString("group",group);state.putString("query",query);}
    void restoreUi(){try{JSONObject state=new JSONObject(getPreferences(0).getString("uiState","{}"));page=state.optString("page","本地");category=state.optString("category","歌曲");group=state.optString("group");query=state.optString("query");serverSearch=state.optString("serverSearch");returnPage=state.optString("returnPage","本地");JSONObject positions=state.optJSONObject("positions");if(positions!=null){Iterator<String> keys=positions.keys();while(keys.hasNext()){String key=keys.next();JSONArray value=positions.getJSONArray(key);listPositions.put(key,new int[]{value.getInt(0),value.getInt(1)});}}}catch(Exception e){Journal.event(this,"界面状态恢复失败");}}
    final Runnable saveUiLater=()->saveUiState();
    void scheduleUiSave(){timer.removeCallbacks(saveUiLater);timer.postDelayed(saveUiLater,350);}
    protected void onPause(){super.onPause();remoteUi.cancelHold();if(remoteSeeking){remoteSeeking=false;seeking=false;}saveUiState();}
    protected void onStart(){
        super.onStart();uiActive=true;
        if(!listeningForClock){
            IntentFilter f=new IntentFilter(Intent.ACTION_TIME_CHANGED);
            f.addAction(Intent.ACTION_TIMEZONE_CHANGED);f.addAction(Intent.ACTION_DATE_CHANGED);
            registerReceiver(clockChanged,f);listeningForClock=true;
        }
        refreshTheme();
        if(deck!=null){deck.setHomeVisible(true);changed();}
    }
    protected void onStop(){
        uiActive=false;
        if(listeningForClock){unregisterReceiver(clockChanged);listeningForClock=false;}
        if(deck!=null)deck.setHomeVisible(false);
        timer.removeCallbacks(themeBoundary);timer.removeCallbacks(tick);
        stopPageMotion();stopMotion();super.onStop();saveUiState();
    }

    void saveUiState(){if(!libraryReady)return;try{JSONObject state=new JSONObject().put("page",page).put("category",category).put("group",group).put("query",query).put("serverSearch",serverSearch).put("returnPage",returnPage);JSONObject positions=new JSONObject();for(Map.Entry<String,int[]> e:listPositions.entrySet())positions.put(e.getKey(),new JSONArray().put(e.getValue()[0]).put(e.getValue()[1]));state.put("positions",positions);getPreferences(0).edit().putString("uiState",state.toString()).apply();}catch(Exception e){Journal.event(this,"界面状态保存失败");}}
    private volatile boolean closingLibrary;
    private boolean staleLibraryWrite(int token){
        return closingLibrary||isFinishing()||isDestroyed()||scanSerial.get()!=token||Thread.currentThread().isInterrupted();
    }
    @Override public void finish(){
        closingLibrary=true;
        super.finish();
    }
    public void onDestroy(){remoteUi.cancelHold();closingLibrary=true;cancelPlayerLoads();timer.removeCallbacks(tick);timer.removeCallbacks(saveUiLater);if(deck!=null)deck.change=null;if(bound)unbindService(connection);io.shutdownNow();super.onDestroy();}
    int dp(float n){return Math.round(getResources().getDisplayMetrics().density*n);}
    LinearLayout col(){LinearLayout v=new LinearLayout(this);v.setOrientation(1);return v;}
    LinearLayout row(){LinearLayout v=new LinearLayout(this);v.setGravity(Gravity.CENTER_VERTICAL);return v;}
    void pad(View v,int a,int b){v.setPadding(dp(a),dp(b),dp(a),dp(b));}
    GradientDrawable shape(int color,int radius){GradientDrawable d=new GradientDrawable();d.setColor(color);d.setCornerRadius(dp(radius));return d;}
    TextView label(String s,int size,int color){TextView t=new TextView(this);t.setText(s);t.setTextSize(size);t.setTextColor(color);t.setGravity(Gravity.CENTER_VERTICAL);return t;}
    void fill(LinearLayout l,View v){boolean vertical=l.getOrientation()==1;l.addView(v,new LinearLayout.LayoutParams(vertical?-1:0,vertical?0:-2,1));}
    TextView action(LinearLayout l,String name,Runnable fn){TextView t=label(name,16,ACCENT);pad(t,12,6);t.setGravity(Gravity.CENTER);t.setMinHeight(dp(48));t.setMinWidth(dp(48));t.setFocusable(true);t.setOnClickListener(v->fn.run());l.addView(t);return t;}
    void selected(TextView t,boolean yes){if(yes){t.setBackground(shape(SOFT,14));t.setTypeface(Typeface.DEFAULT,Typeface.BOLD);}}
    void toast(String s){Toast.makeText(this,s,Toast.LENGTH_SHORT).show();}
    String detail(Track t){String artist=t.get("artist");return (artist.isEmpty()?"未知歌手":artist)+(t.get("album").isEmpty()?"":" · "+t.get("album"));}
    String returnPage="本地",lastPlaybackMessage="";
    void go(String s){
        boolean wasPlayer=page.equals("歌词")||page.equals("播放");
        boolean toPlayer=s.equals("播放")||s.equals("歌词");
        if(toPlayer&&!wasPlayer)returnPage=page;
        View old=wasPlayer!=toPlayer&&portrait()&&uiActive&&root!=null&&root.isAttachedToWindow()?root:null;
        page=s;render();scheduleUiSave();
        if(old!=null&&toPlayer){
            root.setAlpha(.6f);root.setTranslationY(dp(12));
            root.animate().alpha(1f).translationY(0).setDuration(180).start();
        }else if(old!=null){
            departingPlayer=old;
            root.getOverlay().add(old);
            old.animate().alpha(0f).translationY(dp(12)).setDuration(150)
                .withEndAction(()->{if(departingPlayer==old)removeDepartingPlayer();}).start();
        }
        if(s.equals("服务器")&&libraryReady&&!catalogLoaded&&hasAccount()&&!remoteBusy)loadAlbums(0);
    }
    private void removeDepartingPlayer(){
        root.getOverlay().remove(departingPlayer);
        departingPlayer=null;
    }
    private void stopPageMotion(){
        if(departingPlayer!=null){departingPlayer.animate().cancel();removeDepartingPlayer();}
        if(root!=null&&(root.getAlpha()!=1f||root.getTranslationY()!=0)){
            root.animate().cancel();root.setAlpha(1f);root.setTranslationY(0);
        }
    }
    boolean hasAccount(){return getSharedPreferences("account",0).contains("secret");}
    boolean portrait(){return getResources().getConfiguration().orientation==android.content.res.Configuration.ORIENTATION_PORTRAIT;}
    @Override public void onConfigurationChanged(android.content.res.Configuration config){
        super.onConfigurationChanged(config);
        render();
    }
    void windowLayout(){
        Window window=getWindow();
        if(Build.VERSION.SDK_INT>=28){
            WindowManager.LayoutParams params=window.getAttributes();
            params.layoutInDisplayCutoutMode=WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            window.setAttributes(params);
        }
        if(Build.VERSION.SDK_INT>=29){window.setStatusBarContrastEnforced(false);window.setNavigationBarContrastEnforced(false);}
        window.setStatusBarColor(Color.TRANSPARENT);window.setNavigationBarColor(Color.TRANSPARENT);
        window.getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN|View.SYSTEM_UI_FLAG_LAYOUT_STABLE|
            View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION|View.SYSTEM_UI_FLAG_HIDE_NAVIGATION|View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY|
            (dark?0:View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR));
        root.setOnApplyWindowInsetsListener((view,insets)->{
            int l=insets.getSystemWindowInsetLeft(),r=insets.getSystemWindowInsetRight();
            int top=insets.getSystemWindowInsetTop(),bottom=insets.getSystemWindowInsetBottom();
            if(Build.VERSION.SDK_INT>=28&&insets.getDisplayCutout()!=null){
                DisplayCutout cut=insets.getDisplayCutout();
                l=Math.max(l,cut.getSafeInsetLeft());r=Math.max(r,cut.getSafeInsetRight());
                top=Math.max(top,cut.getSafeInsetTop());bottom=Math.max(bottom,cut.getSafeInsetBottom());
            }
            view.setPadding(l,top,r,bottom);
            if(view==root)alignPlayerTop();
            return insets.consumeSystemWindowInsets();
        });
        root.requestApplyInsets();
    }
    void render(){playerTop=null;queuePanel=null;playerControls=null;playerMode=null;queueHint=null;stopMotion();remoteUi.remember();remoteSeeking=false;if(page.equals("队列")||page.equals("收藏"))page="本地";if(page.equals("播放"))page="歌词";seeking=false;seek=null;clockText=null;lyricsText=null;mini=null;miniDetail=null;miniCover=null;play=null;playIcon=null;art=null;rendered=null;
        if(!page.equals("歌词")||deck==null||deck.current()==null)queueOpen=false;
        stopPageMotion();cancelPlayerLoads();timer.removeCallbacks(tick);
        miniProgress=null;elapsedText=null;durationText=null;portraitHeader=null;locateButton=null;songEntries=null;
        if(!portrait()||page.equals("歌词"))lastPhoneTab=-1;
        lyricScroll=null;lyricMarker=null;metadataView=null;playerTitle=null;playerArtist=null;playerAlbum=null;
        playSymbol=null;songList=null;markedTrack=null;markedState=0;
        root=col();root.setBackgroundColor(PAPER);setContentView(root);windowLayout();
        if(page.equals("播放")||page.equals("歌词")){content=root;player();update();remoteUi.install(ACCENT);return;}
        body=portrait()?col():row();root.addView(body,new LinearLayout.LayoutParams(-1,0,1));
        if(portrait()){
            phoneNavigation();
        }else{
        ScrollView railScroll=new ScrollView(this);body.addView(railScroll,new LinearLayout.LayoutParams(0,-1,0.29f));
        LinearLayout rail=col();pad(rail,16,12);railScroll.addView(rail);
        LinearLayout tools=row();tools.setMinimumHeight(dp(52));tools.setBackground(shape(surface,14));rail.addView(tools);
        topButton(tools,"settings","设置与日志",ACCENT,()->go("设置"));
        topButton(tools,"theme",dark?"切换到明亮主题":"切换到暗色主题",ACCENT,this::toggleTheme);
        Space gap=new Space(this);rail.addView(gap,new LinearLayout.LayoutParams(1,dp(20)));
        String[] names={"歌曲","文件夹"};
        for(int i=0;i<names.length;i++){final String s=names[i];navigation(rail,s,ACCENT,()->{category=s;group="";go("本地");},page.equals("本地")&&category.equals(s));}
        Space gap2=new Space(this);rail.addView(gap2,new LinearLayout.LayoutParams(1,dp(18)));
        navigation(rail,"扫描音乐",ACCENT,()->go("扫描音乐"),page.equals("扫描音乐"));
        navigation(rail,"服务器曲库",ACCENT,()->go("服务器"),page.equals("服务器"));
        }
        content=col();pad(content,portrait()?12:18,4);body.addView(content,portrait()?new LinearLayout.LayoutParams(-1,0,1):new LinearLayout.LayoutParams(0,-1,0.71f));
        if(page.equals("播放")||page.equals("歌词"))player();
        else if(page.equals("服务器"))serverPage();
        else if(page.equals("本地"))localPage();
        else if(page.equals("设置"))settings();
        else if(page.equals("扫描音乐"))folderPage();
        else localPage();
        if(!page.equals("播放")&&!page.equals("歌词")){
            bar=row();bar.setBackgroundColor(surface);pad(bar,10,0);root.addView(bar,-1,dp(74));
            if(portrait())addMiniProgress();
            miniCover=icon(bar,"disc","展开播放器",brand,()->go("播放"));miniCover.setBackground(shape(SOFT,5));miniCover.setLayoutParams(new LinearLayout.LayoutParams(dp(48),dp(48)));
            mini=label("",16,INK);mini.setSingleLine();mini.setEllipsize(TextUtils.TruncateAt.END);LinearLayout miniText=col();pad(miniText,12,0);miniText.setMinimumHeight(dp(48));miniText.setGravity(Gravity.CENTER_VERTICAL);miniText.addView(mini);miniDetail=label("",12,MUTED);miniDetail.setSingleLine();miniDetail.setEllipsize(TextUtils.TruncateAt.END);miniText.addView(miniDetail);fill(bar,miniText);miniText.setOnClickListener(v->go("播放"));
        miniText.setOnTouchListener(new View.OnTouchListener(){
            float downX,downY;boolean swiped;
            public boolean onTouch(View v,MotionEvent e){
                int a=e.getActionMasked();
                if(a==MotionEvent.ACTION_DOWN){downX=e.getX();downY=e.getY();swiped=false;return false;}
                if(a==MotionEvent.ACTION_MOVE&&!swiped){
                    float dx=e.getX()-downX,dy=e.getY()-downY;
                    if(Math.abs(dx)>dp(48)&&Math.abs(dx)>Math.abs(dy)*1.5f){
                        swiped=true;
                        if(deck!=null)deck.step(dx<0?1:-1,false);
                        return true;
                    }
                }
                return swiped;
            }
        });
            playSymbol=icon(bar,"play","播放",INK,()->{if(deck!=null)deck.toggle();});playIcon=playSymbol;icon(bar,"next","下一首",INK,()->{if(deck!=null)deck.step(1,false);});}
        update();remoteUi.install(ACCENT);}
    LinearLayout header(String title){LinearLayout h=row();h.setMinimumHeight(dp(52));content.addView(h);TextView t=label(title,22,INK);t.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));t.setSingleLine();t.setEllipsize(TextUtils.TruncateAt.END);fill(h,t);return h;}
    String folderKey(Track t){return t.get("tree")+"\n"+t.get("folder");}
    String folderName(Track t){String folder=t.get("folder");return folder.isEmpty()||folder.equals("/")?"根目录":folder;}
    String folderRoot(Track t){try{return android.provider.DocumentsContract.getTreeDocumentId(Uri.parse(t.get("tree")));}catch(Exception e){return t.get("tree");}}
    String selectionScope="";
    String trackKey(Track t){return t.get("server")+"\n"+t.id();}
    void syncSelectionScope(){String key=page+"|"+category+"|"+group+"|"+query+"|"+serverSearch;if(!key.equals(selectionScope)){selectionScope=key;selecting=false;chosen.clear();}}
    ArrayList<Track> selectedTracks(List<Track> tracks){ArrayList<Track> result=new ArrayList<>();for(Track t:tracks)if(!selecting||chosen.contains(trackKey(t)))result.add(t);return result;}
    void shuffleTracks(List<Track> tracks){ArrayList<Track> scope=selectedTracks(tracks);if(deck==null||scope.isEmpty())return;selecting=false;chosen.clear();deck.shuffle(scope);go("播放");}
    void songTools(String heading,List<Track> tracks,boolean online){
        syncSelectionScope();
        TextView title=label(heading,26,INK);
        title.setTypeface(Typeface.DEFAULT,Typeface.BOLD);
        title.setSingleLine();title.setEllipsize(TextUtils.TruncateAt.END);
        int selectedCount=selecting?selectedTracks(tracks).size():0;
        String countText=tracks.size()+" 首";
        if(selecting)countText="已选 "+selectedCount+" 首";
        else if(!libraryReady)countText="恢复中…";
        else if(scanning&&!online)countText="读取中…";
        TextView count=label(countText,16,MUTED);
        count.setSingleLine();count.setContentDescription("当前歌曲数量");pad(count,8,0);
        final String fullCount=countText;
        final boolean compactable=portrait()&&!selecting&&fullCount.equals(tracks.size()+" 首");
        final int fullWidth=(int)Math.ceil(count.getPaint().measureText(fullCount))+2*dp(8);
        TextView shuffleText=label("随机播放",15,INK);
        shuffleText.setSingleLine();shuffleText.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
        shuffleText.setPadding(dp(6),0,0,0);
        LinearLayout names=new LinearLayout(this);
        names.setGravity(Gravity.BOTTOM);names.setBaselineAligned(true);
        if(!selecting)names.addView(title);
        names.addView(count);
        LinearLayout tools=new LinearLayout(this){
            @Override protected void onMeasure(int widthSpec,int heightSpec){
                int width=MeasureSpec.getSize(widthSpec);
                int titleSp=width<dp(440)?22:26;
                float titlePx=android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP,titleSp,getResources().getDisplayMetrics());
                if(Math.abs(title.getTextSize()-titlePx)>.01f)title.setTextSize(titleSp);
                int minTitle=(int)Math.ceil(title.getPaint().measureText("歌曲"));
                int countSpace=width-dp(48*4)-minTitle;
                if(compactable){
                    boolean compact=countSpace<fullWidth;
                    int left=dp(compact?4:8),right=dp(compact?2:8);
                    if(count.getPaddingLeft()!=left){
                        count.setPadding(left,0,right,0);count.setTextSize(compact?14:16);
                        count.setText(compact?String.valueOf(tracks.size()):fullCount);
                    }
                }
                int countWidth=(int)Math.ceil(count.getPaint().measureText(count.getText().toString()))+count.getPaddingLeft()+count.getPaddingRight();
                if(compactable){
                    count.setVisibility(countWidth>countSpace?GONE:VISIBLE);
                    if(count.getVisibility()==GONE)countWidth=0;
                }
                int available=width-countWidth-dp(48*3);
                int wideShuffle=dp(22+6+20)+(int)Math.ceil(shuffleText.getPaint().measureText("随机播放"));
                boolean fullLabel=!selecting&&available>=Math.max(dp(48),wideShuffle)+minTitle;
                shuffleText.setVisibility(fullLabel?VISIBLE:GONE);
                int titleLimit=Math.max(0,Math.min(width/3,available-(fullLabel?Math.max(dp(48),wideShuffle):dp(48))));
                if(title.getMaxWidth()!=titleLimit)title.setMaxWidth(titleLimit);
                super.onMeasure(widthSpec,heightSpec);
            }
        };
        tools.setBaselineAligned(false);tools.setGravity(Gravity.CENTER_VERTICAL);tools.setMinimumHeight(dp(52));
        if(selecting){
            HorizontalScrollView selectionScroll=new HorizontalScrollView(this);
            selectionScroll.setFillViewport(true);selectionScroll.setHorizontalScrollBarEnabled(false);
            content.addView(selectionScroll,-1,-2);selectionScroll.addView(tools,-2,-2);
        }else content.addView(tools);
        tools.addView(names,-2,-2);
        LinearLayout shuffle=row();shuffle.setGravity(Gravity.CENTER);
        GradientDrawable pill=shape(SOFT,15);
        pill.setStroke(dp(1),dark?0xff50646e:0xffc4d1d7);
        shuffle.setBackground(new InsetDrawable(pill,0,dp(5),0,dp(5)));pad(shuffle,10,0);
        shuffle.setContentDescription("随机播放");shuffle.setFocusable(true);shuffle.setMinimumWidth(dp(48));
        ImageView symbol=new ImageView(this);symbol.setImageDrawable(new Glyph("shuffle",INK));
        shuffle.addView(symbol,dp(22),dp(22));shuffle.addView(shuffleText);
        shuffle.setOnClickListener(v->shuffleTracks(tracks));
        shuffle.setEnabled(libraryReady&&(selecting?selectedCount>0:!tracks.isEmpty()));
        shuffle.setAlpha(shuffle.isEnabled()?1f:.35f);tools.addView(shuffle,-2,dp(48));
        fill(tools,new Space(this));
        if(selecting){
            action(tools,"全选",()->{for(Track t:tracks)chosen.add(trackKey(t));render();});
            TextView start=action(tools,"播放所选",()->{
                ArrayList<Track> result=selectedTracks(tracks);
                if(deck!=null&&!result.isEmpty()){selecting=false;chosen.clear();deck.replace(result,0);go("播放");}
            });
            start.setEnabled(selectedCount>0);start.setAlpha(start.isEnabled()?1f:.35f);
            action(tools,"取消",()->{selecting=false;chosen.clear();render();});
        }else{
            pad(icon(tools,"search",online?"搜索服务器歌曲":"搜索本地曲库",INK,()->askSearch(online)),13,13);
            pad(icon(tools,"sort","排序",INK,this::sortMenu),13,13);
            pad(icon(tools,"select","多选歌曲",INK,()->{selecting=true;render();}),13,13);
        }
    }
    private ArrayList<Track> sortedSongs;
    private int sortedBy=-1;
    private final Map<String,Integer> sortedLetters=new HashMap<>();
    private void resetSongOrder(){
        sortedSongs=null;sortedLetters.clear();
    }
    private ArrayList<Track> orderedSongs(){
        int sort=getPreferences(0).getInt("sort",0);
        if(sortedSongs==null||sortedBy!=sort||sortedSongs.size()!=local.size()){
            resetSongOrder();sortedBy=sort;
            sortedSongs=new ArrayList<>(local);
            sortTracks(sortedSongs);
        }
        return sortedSongs;
    }
    private final class FolderEntry {
        final String key,name,parent,letter;
        int count;
        long latest;
        FolderEntry(Track t,String key){
            this.key=key;
            String path=folderName(t);
            if(path.endsWith("/"))path=path.substring(0,path.length()-1);
            int split=path.lastIndexOf('/');
            name=path.substring(split+1);
            parent=folderRoot(t)+(split<0?"":"/"+path.substring(0,split));
            letter=initial(name);
        }
    }
    private void folderSortMenu(){
        String[] choices={"名称升序","名称降序","歌曲数量（多到少）","最近修改（新到旧）"};
        new AlertDialog.Builder(this).setTitle("文件夹排序").setSingleChoiceItems(choices,
                getPreferences(0).getInt("folderSort",0),(dialog,mode)->{
                    getPreferences(0).edit().putInt("folderSort",mode).apply();
                    dialog.dismiss();render();
                }).show();
    }
    private void showFolders(Collection<FolderEntry> folders){
        ArrayList<FolderEntry> entries=new ArrayList<>(folders);
        int mode=getPreferences(0).getInt("folderSort",0);
        java.text.Collator collator=java.text.Collator.getInstance(Locale.CHINA);
        Collections.sort(entries,(a,b)->{
            int cmp=mode==2?Integer.compare(b.count,a.count):mode==3?Long.compare(b.latest,a.latest):0;
            if(cmp!=0)return cmp;
            cmp=Integer.compare(INDEX.indexOf(a.letter),INDEX.indexOf(b.letter));
            if(cmp==0)cmp=collator.compare(a.name,b.name);
            if(cmp==0)cmp=a.key.compareTo(b.key);
            return mode==1?-cmp:cmp;
        });
        Map<String,Integer> positions=new HashMap<>();
        for(int i=0;i<entries.size();i++){
            String letter=entries.get(i).letter;
            if(!positions.containsKey(letter))positions.put(letter,i);
        }
        folderRows(entries,positions);
    }
    void localPage(){
        if(libraryReady&&category.equals("文件夹")&&!group.isEmpty()&&!group.contains("\n")){
            HashSet<String> candidates=new HashSet<>();for(Track t:local)if(t.get("folder").equals(group))candidates.add(folderKey(t));
            group=candidates.size()==1?candidates.iterator().next():"";
        }
        boolean folderList=category.equals("文件夹")&&group.isEmpty();
        boolean all=category.equals("歌曲")&&query.isEmpty();
        Map<String,FolderEntry> directories=new HashMap<>();
        ArrayList<Track> matches=all?orderedSongs():new ArrayList<>();String heading=category;
        String filter=query.toLowerCase(Locale.ROOT);
        if(!all)for(Track t:local){
            if(!filter.isEmpty()&&!(t.title()+detail(t)+t.get("file")).toLowerCase(Locale.ROOT).contains(filter))continue;
            if(folderList){
                String key=folderKey(t);
                FolderEntry entry=directories.get(key);
                if(entry==null){entry=new FolderEntry(t,key);directories.put(key,entry);}
                entry.count++;
                entry.latest=Math.max(entry.latest,t.data.optLong("mtime"));
            }
            else if(category.equals("歌曲")||folderKey(t).equals(group))matches.add(t);
        }
        if(!group.isEmpty())for(Track t:local)if(folderKey(t).equals(group)){heading=folderName(t);break;}
        if(folderList){
            LinearLayout h=header(heading);icon(h,"search","搜索本地曲库",INK,()->askSearch(false));
            icon(h,"sort","文件夹排序",INK,this::folderSortMenu);
            syncSelectionScope();content.addView(label(directories.size()+" 个文件夹",12,MUTED));
        }else{
            if(!all)sortTracks(matches);songTools(heading,matches,false);
            if(!group.isEmpty())action(content,"全部文件夹",()->{group="";render();});
        }
        if(!libraryProblem.isEmpty())content.addView(label(libraryProblem,13,ACCENT));
        if(!query.isEmpty())action(content,"清除搜索 · "+query,()->{query="";render();});
        if(folderList)showFolders(directories.values());
        else songs(matches);
        if(local.isEmpty()&&!scanning&&libraryReady)action(content,"选择音乐文件夹",this::pick);
    }
    interface Hit{void at(int i);}
    boolean selecting;
    final Map<String,Set<ImageView>> waitingCovers=new HashMap<>();
    final android.util.LruCache<String,Long> retryCoverAfter=new android.util.LruCache<>(1024);
    final HashSet<String> chosen=new HashSet<>();
    final android.util.LruCache<String,Bitmap> covers=new android.util.LruCache<String,Bitmap>(4*1024*1024){protected int sizeOf(String key,Bitmap b){return b.getByteCount();}};
    void sortMenu(){new AlertDialog.Builder(this).setTitle("歌曲排序").setSingleChoiceItems((page.equals("服务器")?new String[]{"歌曲名称","歌手","专辑"}:new String[]{"歌曲名称","歌手","专辑","文件名","最近修改"}),getPreferences(0).getInt(page.equals("服务器")?"serverSort":"sort",0),(d,n)->{getPreferences(0).edit().putInt(page.equals("服务器")?"serverSort":"sort",n).apply();d.dismiss();render();}).show();}
    void sortTracks(List<Track> tracks){
        int sort=getPreferences(0).getInt(page.equals("服务器")?"serverSort":"sort",0);java.text.Collator collator=java.text.Collator.getInstance(Locale.CHINA);
        if(sort==4){Collections.sort(tracks,(a,b)->Long.compare(b.data.optLong("mtime"),a.data.optLong("mtime")));return;}
        String key=new String[]{"title","artist","album","file"}[sort];
        Map<String,Integer> ranks=new HashMap<>();
        for(Track track:tracks){
            String value=track.get(key);
            if(!ranks.containsKey(value))ranks.put(value,indexRank(value));
        }
        Collections.sort(tracks,(a,b)->{
            String left=a.get(key),right=b.get(key);
            int result=Integer.compare(ranks.get(left),ranks.get(right));
            if(result==0)result=collator.compare(left,right);
            return result!=0?result:collator.compare(a.title(),b.title());
        });
    }
    static final String INDEX="0ABCDEFGHIJKLMNOPQRSTUVWXYZ#";
    static int indexRank(String title){return INDEX.indexOf(initial(title));}
    static String initial(String title){
        if(title.isEmpty())return "#";
        String first=title.substring(0,1).toUpperCase(Locale.ROOT);char letter=first.charAt(0);
        if(letter>='0'&&letter<='9')return "0";if(letter>='A'&&letter<='Z')return String.valueOf(letter);
        try{byte[] bytes=first.getBytes("GB2312");if(bytes.length!=2)return "#";int code=(bytes[0]&255)*256+(bytes[1]&255)-65536;
            int[] boundaries={-20319,-20284,-19776,-19219,-18711,-18527,-18240,-17923,-17418,-16475,-16213,-15641,-15166,-14923,-14915,-14631,-14150,-14091,-13319,-12839,-12557,-11848,-11056};
            String letters="ABCDEFGHJKLMNOPQRSTWXYZ";
            if(code<boundaries[0]||code>-10247)return "#";
            for(int i=boundaries.length-1;i>=0;i--)if(code>=boundaries[i])return letters.substring(i,i+1);
        }catch(Exception ignored){}return "#";
    }
    void thumbnail(ImageView view,Track track){
        String key=track==null?"":track.remote()?track.get("server")+"\n"+track.get("cover"):track.mediaKey();
        if(!key.equals(view.getTag())){
            view.setTag(key);pad(view,10,10);
            view.setImageDrawable(new Glyph("recordSmall",brand));
        }
        if(track==null||(track.remote()&&track.get("cover").isEmpty()))return;
        Bitmap cached=covers.get(key);
        if(cached!=null){
            if(!(view.getDrawable() instanceof BitmapDrawable)||((BitmapDrawable)view.getDrawable()).getBitmap()!=cached){pad(view,0,0);view.setImageBitmap(cached);}
            return;
        }
        Long retry=retryCoverAfter.get(key);
        if(retry!=null&&android.os.SystemClock.elapsedRealtime()<retry)return;
        Set<ImageView> listeners=waitingCovers.get(key);
        if(listeners!=null){listeners.add(view);return;}
        listeners=Collections.newSetFromMap(new WeakHashMap<ImageView,Boolean>());listeners.add(view);waitingCovers.put(key,listeners);
        io.execute(()->{
            Bitmap bitmap=null;try{bitmap=CoverArt.read(this,track,128);}catch(Exception ignored){}
            final Bitmap result=bitmap;
            ui(()->{Set<ImageView> targets=waitingCovers.remove(key);
                if(result==null){retryCoverAfter.put(key,android.os.SystemClock.elapsedRealtime()+60000);return;}
                covers.put(key,result);
                for(ImageView target:targets)if(key.equals(target.getTag())){pad(target,0,0);target.setImageBitmap(result);}
            });
        });
    }
    final Map<String,int[]> listPositions=new HashMap<>();
    private ListView songList;
    private Track markedTrack;
    private int markedState;
    private static final int UNMARKED=0,PLAYING=1,PAUSED=2,WAITING=3;
    private View locateButton;
    private List<Track> songEntries;

    private final class SongRow extends LinearLayout {
        final ImageView marker,cover;
        final TextView title,format,artist;
        Track track;
        int state=-1;
        android.animation.ValueAnimator tint;
        SongRow(){
            super(Home.this);setGravity(Gravity.CENTER_VERTICAL);
            pad(this,8,7);setMinimumHeight(dp(72));setDescendantFocusability(FOCUS_BLOCK_DESCENDANTS);
            marker=new ImageView(Home.this);
            cover=new ImageView(Home.this);cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
            cover.setBackground(shape(SOFT,5));
            LinearLayout text=col();
            if(portrait()){
                FrameLayout tile=new FrameLayout(Home.this);
                tile.addView(cover,-1,-1);
                marker.setBackground(shape(surface,10));pad(marker,3,3);
                tile.addView(marker,new FrameLayout.LayoutParams(dp(20),dp(20),Gravity.BOTTOM|Gravity.END));
                addView(tile,dp(48),dp(48));text.setPadding(dp(10),0,dp(6),0);
            }else{
                LinearLayout.LayoutParams mark=new LinearLayout.LayoutParams(dp(18),dp(18));
                mark.leftMargin=dp(3);mark.rightMargin=dp(7);addView(marker,mark);
                addView(cover,dp(48),dp(48));pad(text,12,0);
            }
            fill(this,text);
            title=label("",16,INK);title.setSingleLine();title.setEllipsize(TextUtils.TruncateAt.END);text.addView(title);
            LinearLayout tags=row();text.addView(tags);
            format=label("",10,ACCENT);pad(format,5,0);format.setBackground(shape(SOFT,4));tags.addView(format);
            artist=label("",12,MUTED);artist.setSingleLine();artist.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams meta=new LinearLayout.LayoutParams(-2,-2);meta.leftMargin=dp(8);tags.addView(artist,meta);
            icon(this,"addNext","下一首播放",ACCENT,()->{if(deck!=null){deck.insert(track);toast("已加入下一首");}});
        }
        void bind(Track entry){
            if(track!=entry){cancelTint();state=-1;}
            track=entry;thumbnail(cover,track);
            title.setText((selecting?(chosen.contains(trackKey(track))?"☑  ":"☐  "):"")+track.title());
            String file=track.get("file");int dot=file.lastIndexOf('.');
            String suffix=(dot>=0?file.substring(dot+1):track.get("format")).toUpperCase(Locale.ROOT);
            format.setText(suffix);format.setVisibility(suffix.isEmpty()?GONE:VISIBLE);artist.setText(detail(track));
            updateMarker();
        }
        void updateMarker(){
            int next=same(track,markedTrack)?markedState:UNMARKED;
            if(next==state)return;
            boolean fade=state==UNMARKED&&next!=UNMARKED&&uiActive&&isShown();
            cancelTint();state=next;
            if(fade){
                GradientDrawable bg=shape(PAPER,10);setBackground(bg);
                tint=android.animation.ValueAnimator.ofArgb(PAPER,selection);
                tint.setDuration(100);tint.addUpdateListener(a->bg.setColor((int)a.getAnimatedValue()));
                tint.start();
            }else setBackground(state==UNMARKED?null:shape(selection,10));
            marker.setVisibility(state==UNMARKED?INVISIBLE:VISIBLE);
            if(state==UNMARKED){marker.setContentDescription(null);return;}
            marker.setImageDrawable(new Glyph(state==PAUSED?"pause":"levels",state==WAITING?MUTED:playerAccent));
            marker.setContentDescription(state==PLAYING?"正在播放":state==PAUSED?"当前曲目，已暂停":"当前曲目，等待播放");
        }
        private void cancelTint(){if(tint!=null){tint.cancel();tint=null;}}
        @Override protected void onDetachedFromWindow(){if(tint!=null)tint.end();cancelTint();super.onDetachedFromWindow();}
    }
    private int currentTrackIndex(List<Track> entries){
        Track cur=deck==null?null:deck.current();
        if(cur==null||entries==null)return -1;
        for(int i=0;i<entries.size();i++)if(same(entries.get(i),cur))return i;
        return -1;
    }
    private void updateLocateButton(){
        if(locateButton==null||songList==null||songEntries==null)return;
        int pos=currentTrackIndex(songEntries);
        if(pos<0){locateButton.setVisibility(View.GONE);return;}
        int first=songList.getFirstVisiblePosition(),last=songList.getLastVisiblePosition();
        boolean visible=songList.getChildCount()>0&&pos>=first&&pos<=last;
        locateButton.setVisibility(visible?View.GONE:View.VISIBLE);
    }
    private void updateSongMarkers(Track current){
        if(songList==null)return;
        updateLocateButton();
        int state=UNMARKED;
        if(current!=null)state=deck.playing()?PLAYING:deck.want?WAITING:PAUSED;
        if(state==markedState&&(current==markedTrack||same(current,markedTrack)))return;
        markedState=state;markedTrack=current;
        for(int i=0;i<songList.getChildCount();i++)((SongRow)songList.getChildAt(i)).updateMarker();
    }
    void songs(List<Track> list){
        final ArrayList<Track> entries=new ArrayList<>(list);
        songEntries=entries;
        FrameLayout indexed=new FrameLayout(this);fill(content,indexed);
        if(portrait()){
            LinearLayout.LayoutParams margins=(LinearLayout.LayoutParams)indexed.getLayoutParams();
            // Draw the highlight into the outer gutter without moving covers or shrinking titles.
            content.setClipToPadding(false);
            margins.leftMargin=margins.rightMargin=-dp(8);
        }
        LinearLayout area=row();indexed.addView(area,new FrameLayout.LayoutParams(-1,-1));ListView lv=new ListView(this);lv.setDivider(new android.graphics.drawable.ColorDrawable(PAPER));lv.setDividerHeight(dp(6));area.addView(lv,new LinearLayout.LayoutParams(0,-1,1));
        songList=lv;
        lv.setAdapter(new BaseAdapter(){public int getCount(){return entries.size();}public Object getItem(int i){return entries.get(i);}public long getItemId(int i){return i;}
            public View getView(int i,View reused,ViewGroup parent){
                SongRow r=reused==null?new SongRow():(SongRow)reused;r.bind(entries.get(i));return r;
            }});
        lv.setOnItemClickListener((parent,v,i,id)->{Track t=entries.get(i);if(selecting){if(!chosen.remove(trackKey(t)))chosen.add(trackKey(t));render();return;}if(deck!=null)deck.replace(entries,i);});
        final String positionKey=page+"|"+category+"|"+group+"|"+query+"|"+serverSearch+"|"+getPreferences(0).getInt(page.equals("服务器")?"serverSort":"sort",0);
        int[] savedPosition=listPositions.get(positionKey);if(savedPosition!=null)lv.setSelectionFromTop(savedPosition[0]<entries.size()?savedPosition[0]:0,savedPosition[0]<entries.size()?savedPosition[1]:0);
        lv.setOnScrollListener(new AbsListView.OnScrollListener(){public void onScrollStateChanged(AbsListView v,int state){}public void onScroll(AbsListView v,int first,int count,int total){if(v.getChildCount()>0){if(listPositions.size()>64)listPositions.clear();listPositions.put(positionKey,new int[]{first,v.getChildAt(0).getTop()});scheduleUiSave();}updateLocateButton();}});
        lv.setOnItemLongClickListener((p,v,i,id)->{trackMenu(entries.get(i));return true;});
        ImageView locate=new ImageView(this);
        locate.setImageDrawable(new Glyph("levels",playerAccent));
        locate.setBackground(shape(surface,22));locate.setElevation(dp(4));pad(locate,11,11);
        locate.setContentDescription("定位当前播放");locate.setFocusable(true);locate.setVisibility(View.GONE);
        locate.setOnClickListener(v->{
            int pos=currentTrackIndex(entries);
            if(pos>=0){lv.setSelectionFromTop(pos,Math.max(0,lv.getHeight()/3));updateLocateButton();}
        });
        FrameLayout.LayoutParams locateParams=new FrameLayout.LayoutParams(dp(44),dp(44),Gravity.BOTTOM|Gravity.RIGHT);
        locateParams.rightMargin=dp(52);locateParams.bottomMargin=dp(14);
        indexed.addView(locate,locateParams);
        locateButton=locate;
        updateLocateButton();
        if(page.equals("本地")||page.equals("服务器")){
            // Index positions follow the active song order.
            int sort=getPreferences(0).getInt(page.equals("服务器")?"serverSort":"sort",0);
            String indexField=new String[]{"title","artist","album","file","title"}[sort];
            // Resolve only requested letters; long lists need no extra pass on page entry.
            Map<String,Integer> positions=list==sortedSongs?sortedLetters:new HashMap<>();
            addIndex(indexed,area,lv,"歌曲",letter->letterPosition(entries,indexField,letter,positions));
        }
    }
    private interface IndexLookup { int position(String letter); }
    private void addIndex(FrameLayout indexed,LinearLayout area,ListView lv,String kind,IndexLookup lookup){
            TextView bubble=label("",32,ACCENT);bubble.setGravity(Gravity.CENTER);bubble.setBackground(shape(surface,28));bubble.setElevation(dp(6));bubble.setVisibility(View.GONE);bubble.setContentDescription("当前索引提示");
            FrameLayout.LayoutParams bubbleParams=new FrameLayout.LayoutParams(dp(56),dp(56),Gravity.TOP|Gravity.RIGHT);bubbleParams.rightMargin=dp(40);indexed.addView(bubble,bubbleParams);
            final boolean phone=portrait();
            View alphabet=new View(this){
                final android.graphics.Paint pen=new android.graphics.Paint(1);
                protected void onDraw(android.graphics.Canvas canvas){
                    float step=getHeight()/(float)INDEX.length();
                    float x=getWidth()-dp(phone?("歌曲".equals(kind)?19:11):7);
                    pen.setTextAlign(android.graphics.Paint.Align.CENTER);
                    pen.setTextSize(Math.min(dp(phone?11:10),step*.76f));
                    float baseline=(pen.ascent()+pen.descent())/2;
                    int active=getTag()==null?-1:INDEX.indexOf(getTag().toString());
                    for(int i=0;i<INDEX.length();i++){
                        boolean selected=i==active;
                        float y=step*(i+.5f);
                        if(selected){
                            pen.setColor(playerAccent);canvas.drawCircle(x,y,Math.min(dp(10),step*.55f),pen);
                        }
                        pen.setColor(selected?onAccent:MUTED);pen.setFakeBoldText(selected);
                        canvas.drawText(INDEX,i,i+1,x,y-baseline,pen);
                    }
                }
            };alphabet.setContentDescription(kind+"首字母索引");alphabet.setFocusable(true);
            alphabet.setOnKeyListener((v,key,event)->{
                if(key==KeyEvent.KEYCODE_DPAD_UP||key==KeyEvent.KEYCODE_DPAD_DOWN){if(event.getAction()==KeyEvent.ACTION_DOWN){int n=v.getTag()==null?0:INDEX.indexOf(v.getTag().toString());n=Math.max(0,Math.min(INDEX.length()-1,n+(key==KeyEvent.KEYCODE_DPAD_DOWN?1:-1)));v.setTag(INDEX.substring(n,n+1));v.invalidate();}return true;}
                if(key==KeyEvent.KEYCODE_DPAD_CENTER||key==KeyEvent.KEYCODE_ENTER){
                    if(event.getAction()==KeyEvent.ACTION_UP){
                        String letter=v.getTag()==null?"0":v.getTag().toString();
                        int pos=lookup.position(letter);
                        if(pos>=0){lv.requestFocus();lv.setSelection(pos);}else toast("该字母下没有"+kind);
                    }
                    return true;
                }
                return false;
            });area.addView(alphabet,new LinearLayout.LayoutParams(dp(48),-1));
            alphabet.setOnTouchListener((v,event)->{
                int action=event.getActionMasked();
                if(action==MotionEvent.ACTION_DOWN){
                    bubble.animate().cancel();bubble.setAlpha(1f);bubble.setVisibility(View.VISIBLE);
                    v.getParent().requestDisallowInterceptTouchEvent(true);
                }
                if(action==MotionEvent.ACTION_DOWN||action==MotionEvent.ACTION_MOVE){
                    int letter=Math.min(INDEX.length()-1,Math.max(0,(int)(event.getY()*INDEX.length()/Math.max(1,v.getHeight()))));
                    String key=INDEX.substring(letter,letter+1);
                    if(action==MotionEvent.ACTION_DOWN||!key.equals(v.getTag())){
                        v.setTag(key);v.invalidate();bubble.setText(key);
                        int pos=lookup.position(key);
                        if(pos>=0)lv.setSelection(pos);
                    }
                    bubble.setTranslationY(Math.max(0,Math.min(indexed.getHeight()-dp(56),event.getY()-dp(28))));
                    return true;
                }
                if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL){
                    bubble.animate().alpha(0f).setDuration(100).withEndAction(()->bubble.setVisibility(View.GONE)).start();
                    v.setTag(null);v.invalidate();v.getParent().requestDisallowInterceptTouchEvent(false);
                    if(action==MotionEvent.ACTION_UP)v.performClick();return true;
                }
                return false;
            });
    }
    static int letterPosition(List<Track> tracks,String field,String letter,Map<String,Integer> cache){
        Integer hit=cache.get(letter);
        if(hit!=null)return hit;
        int pos=-1;
        for(int i=0;i<tracks.size();i++)if(letter.equals(initial(tracks.get(i).get(field)))){pos=i;break;}
        cache.put(letter,pos);return pos;
    }
    private void folderRows(List<FolderEntry> entries,Map<String,Integer> positions){
        FrameLayout indexed=new FrameLayout(this);fill(content,indexed);LinearLayout area=row();indexed.addView(area,new FrameLayout.LayoutParams(-1,-1));ListView lv=new ListView(this);lv.setDivider(new android.graphics.drawable.ColorDrawable(PAPER));lv.setDividerHeight(dp(6));area.addView(lv,new LinearLayout.LayoutParams(0,-1,1));
        if(!entries.isEmpty())addIndex(indexed,area,lv,"文件夹",letter->positions.containsKey(letter)?positions.get(letter):-1);
        Hit click=i->{group=entries.get(i).key;render();};
        lv.setAdapter(new BaseAdapter(){public int getCount(){return entries.size();}public Object getItem(int i){return entries.get(i).name;}public long getItemId(int i){return i;}
            public View getView(int i,View reuse,ViewGroup parent){LinearLayout r=(LinearLayout)reuse;
                if(r==null){r=row();pad(r,0,5);r.setMinimumHeight(dp(72));
                    ImageView thumbnail=new ImageView(Home.this);thumbnail.setImageDrawable(new Glyph("disc",brand));thumbnail.setBackground(shape(SOFT,5));pad(thumbnail,8,8);r.addView(thumbnail,new LinearLayout.LayoutParams(dp(48),dp(48)));
                    LinearLayout text=col();pad(text,12,0);for(int k=0;k<2;k++){TextView t=label("",k==0?16:12,k==0?INK:MUTED);t.setSingleLine();t.setEllipsize(TextUtils.TruncateAt.END);text.addView(t);}fill(r,text);
                    ImageView more=new ImageView(Home.this);more.setImageDrawable(new Glyph("chevron",MUTED));pad(more,12,12);r.addView(more,new LinearLayout.LayoutParams(dp(42),dp(44)));}
                r.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);LinearLayout text=(LinearLayout)r.getChildAt(1);FolderEntry entry=entries.get(i);
                ((TextView)text.getChildAt(0)).setText(entry.name);
                ((TextView)text.getChildAt(1)).setText(entry.count+" 首 · "+entry.parent);
                r.getChildAt(2).setOnClickListener(v->click.at(i));return r;}});
        lv.setOnItemClickListener((p,v,i,id)->click.at(i));
    }
    boolean same(Track a,Track b){return a!=null&&b!=null&&a.id().equals(b.id())&&a.get("server").equals(b.get("server"));}
    void trackMenu(Track t){new AlertDialog.Builder(this).setTitle(t.title()).setItems(new String[]{"下一首播放","歌曲信息"},(d,n)->{if(n==0){if(deck!=null){deck.insert(t);toast("已加入下一首");}}else showTrackInfo(t);}).show();}
    String trackInfoText(Track t){
        StringBuilder sb=new StringBuilder();
        sb.append("歌名：").append(t.title())
          .append("\n歌手：").append(t.get("artist"))
          .append("\n专辑：").append(t.get("album"))
          .append("\n来源：").append(t.remote()?"服务器曲库":"本地音乐");
        if(!t.remote())sb.append("\n文件：").append(t.get("file"));
        if(deck!=null&&same(t,deck.current())){
            String spec=deck.audioSpec();
            if(!spec.isEmpty())sb.append("\n规格：").append(spec);
            if(getSharedPreferences("deck",0).getBoolean("replayGain",false))
                sb.append("\nReplayGain：").append(String.format(Locale.ROOT,"%.2f dB",deck.appliedGainDb));
        }
        return sb.toString();
    }
    void showTrackInfo(Track t){new AlertDialog.Builder(this).setTitle("歌曲信息").setMessage(trackInfoText(t)).setPositiveButton("关闭",null).show();}
    boolean queueOpen;
    QueuePanel queuePanel;
    private ScrollView playerControls;
    private ImageView playerMode;
    private TextView queueHint;

    void toggleQueue(){
        if(deck==null||deck.current()==null){toast("当前播放队列为空");return;}
        queueOpen=!queueOpen;
        displayQueue();
    }
    private void displayQueue(){
        if(queuePanel==null){
            queuePanel=new QueuePanel();
            LinearLayout parent=(LinearLayout)lyricScroll.getParent();
            parent.addView(queuePanel,new LinearLayout.LayoutParams((LinearLayout.LayoutParams)lyricScroll.getLayoutParams()));
        }
        if(portraitHeader!=null){
            portraitHeader.showCoverOnly(portraitHeader.requestedCover);
            playerControls.setVisibility(queueOpen?View.GONE:View.VISIBLE);
            portraitHeader.setOnClickListener(queueOpen?v->queuePanel.locate():null);
            portraitHeader.setClickable(queueOpen);
        }
        lyricScroll.setVisibility(queueOpen||(portraitHeader!=null&&portraitHeader.coverOnly)?View.GONE:View.VISIBLE);
        queuePanel.setVisibility(queueOpen?View.VISIBLE:View.GONE);
        queueHint.setVisibility(queueOpen?View.VISIBLE:View.INVISIBLE);
        if(queueOpen)queuePanel.refresh(true);
    }
    private void swipeClose(View target){
        target.setOnTouchListener(new View.OnTouchListener(){
            float x,y;
            public boolean onTouch(View v,MotionEvent e){
                if(!queueOpen)return false;
                if(e.getActionMasked()==MotionEvent.ACTION_DOWN){x=e.getRawX();y=e.getRawY();}
                if(e.getActionMasked()==MotionEvent.ACTION_UP){
                    float dy=e.getRawY()-y;
                    if(dy>dp(42)&&dy>Math.abs(e.getRawX()-x))toggleQueue();
                    else if(Math.abs(dy)<dp(8))v.performClick();
                }
                return true;
            }
        });
    }
    final class QueuePanel extends LinearLayout {
        final ListView list=new ListView(Home.this);
        final TextView count=label("",13,MUTED),mode=label("",14,INK),preview=label("",13,MUTED);
        final BaseAdapter rows=new BaseAdapter(){
            public int getCount(){return deck.order.size();}
            public Track getItem(int i){return deck.queue.get(deck.order.get(i));}
            public long getItemId(int i){return deck.order.get(i);}
            public View getView(int i,View old,ViewGroup parent){
                LinearLayout item=old==null?row():(LinearLayout)old;
                if(old==null){
                    item.setGravity(Gravity.CENTER_VERTICAL);item.setMinimumHeight(dp(56));
                    LinearLayout labels=col();pad(labels,10,5);fill(item,labels);
                    for(int k=0;k<2;k++){
                        TextView line=label("",k==0?16:13,k==0?INK:MUTED);
                        line.setSingleLine();line.setEllipsize(TextUtils.TruncateAt.END);labels.addView(line);
                    }
                    TextView minus=label("−",23,MUTED);minus.setGravity(Gravity.CENTER);
                    item.addView(minus,dp(48),dp(48));
                }
                Track t=getItem(i);
                boolean active=deck.order.get(i)==deck.index;
                LinearLayout labels=(LinearLayout)item.getChildAt(0);
                TextView title=(TextView)labels.getChildAt(0);
                title.setText(t.title());title.setTypeface(Typeface.DEFAULT,active?Typeface.BOLD:Typeface.NORMAL);
                ((TextView)labels.getChildAt(1)).setText(detail(t));
                item.setBackground(active?shape(dark?0x338fe1b3:0x221d684c,12):null);
                View minus=item.getChildAt(1);minus.setContentDescription("移出队列 "+t.title());
                minus.setOnClickListener(v->{
                    int pos=list.getPositionForView(v);
                    if(pos>=0&&pos<getCount()&&getItem(pos)==t)deck.remove(deck.order.get(pos));
                });
                return item;
            }
        };
        String revision;
        int current=-1;
        long manualUntil;
        boolean scrolling;
        QueuePanel(){
            super(Home.this);setOrientation(VERTICAL);pad(this,portrait()?14:10,0);
            LinearLayout head=row();head.setGravity(Gravity.CENTER_VERTICAL);addView(head,-1,dp(48));
            count.setSingleLine();count.setGravity(Gravity.CENTER_VERTICAL);pad(count,6,0);fill(head,count);
            TextView title=label("播放队列",17,INK);title.setGravity(Gravity.CENTER);
            head.addView(title,-2,-1);swipeClose(title);
            TextView clear=label("清空",14,MUTED);clear.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
            clear.setPadding(0,0,dp(10),0);clear.setFocusable(true);
            head.addView(clear,new LinearLayout.LayoutParams(0,-1,1));
            clear.setOnClickListener(v->new AlertDialog.Builder(Home.this).setTitle("清空播放队列？")
                .setMessage("将停止播放，曲库和音乐文件会保留。").setNegativeButton("取消",null)
                .setPositiveButton("清空",(d,w)->{deck.clearQueue();go(returnPage);}).show());
            count.setOnClickListener(v->locate());
            rule();fill(this,list);rule();
            list.setDivider(null);list.setAdapter(rows);
            list.setOnItemClickListener((p,v,i,id)->{manualUntil=0;deck.select(deck.order.get(i));});
            list.setOnScrollListener(new AbsListView.OnScrollListener(){
                public void onScrollStateChanged(AbsListView v,int state){
                    scrolling=state!=SCROLL_STATE_IDLE;manualUntil=SystemClock.uptimeMillis()+5000;
                }
                public void onScroll(AbsListView v,int first,int visible,int total){}
            });
            LinearLayout foot=row();foot.setGravity(Gravity.CENTER_VERTICAL);addView(foot,-1,dp(52));
            mode.setGravity(Gravity.CENTER);mode.setBackground(shape(dark?0x18ffffff:0x12000000,20));
            pad(mode,12,0);mode.setFocusable(true);mode.setCompoundDrawablePadding(dp(6));
            mode.setOnClickListener(v->{manualUntil=0;deck.cycleMode();});
            foot.addView(mode,-2,dp(44));
            preview.setSingleLine();preview.setEllipsize(TextUtils.TruncateAt.END);pad(preview,8,0);fill(foot,preview);
        }
        void rule(){View line=new View(Home.this);line.setBackgroundColor(dark?0x22ffffff:0x22000000);addView(line,-1,1);}
        void locate(){manualUntil=0;list.setSelection(Math.max(0,deck.cursor()-(list.getHeight()>=dp(230)?2:1)));}
        void refresh(boolean force){
            if(deck==null||deck.current()==null||!queueOpen)return;
            if(!force&&current==deck.index&&deck.revision.equals(revision))return;
            boolean moved=current!=deck.index;
            current=deck.index;revision=deck.revision;
            int pos=deck.cursor();
            count.setText((pos+1)+" / "+deck.order.size());
            updateModeButton(playerMode);mode.setText(playerMode.getContentDescription());
            Drawable glyph=new Glyph(deck.mode==1?"shuffle":deck.mode==2?"repeatOne":"repeat",INK);
            glyph.setBounds(0,0,dp(18),dp(18));mode.setCompoundDrawables(glyph,null,null,null);
            preview.setText(pos+1==deck.order.size()?"下一首 · "+deck.queue.get(deck.nextIndex()).title():"");
            rows.notifyDataSetChanged();
            if(force||(moved&&!scrolling&&SystemClock.uptimeMillis()>=manualUntil))locate();
        }
    }
    void pick(){try{startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).putExtra("android.content.extra.SHOW_ADVANCED",true).putExtra("android.provider.extra.SHOW_ADVANCED",true).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION),1);}catch(ActivityNotFoundException e){
        if(checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE)!=android.content.pm.PackageManager.PERMISSION_GRANTED){requestPermissions(new String[]{android.Manifest.permission.READ_EXTERNAL_STORAGE},90);toast("授权后请重新选择文件夹");return;}
        FolderPicker.open(this);
    }catch(Exception e){toast("无法打开系统文件夹选择器");}}
    private static final int EXPORT_LOG=2;
    private static final int CAPSULE_PERMISSION=3;
    boolean logsExpanded;
    void settings(){
        LinearLayout h=header("设置与日志");
        action(h,"组件许可",()->{try{String notice=new String(Library.bytes(getAssets().open("licenses/NOTICE.txt"),32768),"UTF-8");new AlertDialog.Builder(this).setTitle("组件许可 · BASS").setMessage(notice).setPositiveButton("关闭",null).show();}catch(Exception ex){toast("许可文件读取失败");}});
        ScrollView settingScroll=new ScrollView(this);fill(content,settingScroll);
        LinearLayout cards=col();settingScroll.addView(cards);
        String[] modes={"按时间自动","固定明亮","固定暗夜"};
        TextView theme=action(cards,"外观主题  ·  "+modes[themeMode()],()->new AlertDialog.Builder(this)
            .setTitle("外观主题").setSingleChoiceItems(modes,themeMode(),(dialog,index)->{dialog.dismiss();saveThemeMode(index);}).show());
        theme.setGravity(Gravity.CENTER_VERTICAL);theme.setMinHeight(dp(60));theme.setTextSize(18);theme.setBackground(shape(surface,12));
        Space sectionGap=new Space(this);cards.addView(sectionGap,1,dp(10));
        LinearLayout sound=col();pad(sound,12,8);sound.setBackground(shape(surface,12));cards.addView(sound,new LinearLayout.LayoutParams(-1,-2));sound.addView(label("播放",13,MUTED));
        Switch gain=new Switch(this);gain.setText("ReplayGain · 单曲音量均衡");gain.setTextSize(18);gain.setTextColor(INK);gain.setMinHeight(dp(60));gain.setChecked(getSharedPreferences("deck",0).getBoolean("replayGain",false));sound.addView(gain);
        gain.setOnCheckedChangeListener((button,enabled)->{getSharedPreferences("deck",0).edit().putBoolean("replayGain",enabled).apply();if(deck!=null)deck.refreshGain();});
        Switch ambient=new Switch(this);ambient.setText("封面氛围底色");ambient.setTextSize(18);ambient.setTextColor(INK);ambient.setMinHeight(dp(60));ambient.setChecked(getSharedPreferences("deck",0).getBoolean("ambientCover",true));sound.addView(ambient);
        ambient.setOnCheckedChangeListener((button,enabled)->getSharedPreferences("deck",0).edit().putBoolean("ambientCover",enabled).apply());
        Switch capsule=new Switch(this);capsule.setText("悬浮播放胶囊");capsule.setTextSize(18);capsule.setTextColor(INK);capsule.setMinHeight(dp(60));sound.addView(capsule);
        capsule.setChecked(Settings.canDrawOverlays(this)&&getSharedPreferences("deck",0).getBoolean(PlaybackCapsule.ENABLED,false));
        capsule.setOnClickListener(v->{
            if(!capsule.isChecked()||Settings.canDrawOverlays(this)){saveCapsule(capsule.isChecked());return;}
            capsule.setChecked(false);
            saveCapsule(false);
            Intent permission=new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,Uri.parse("package:"+getPackageName()));
            try{startActivityForResult(permission,CAPSULE_PERMISSION);}
            catch(ActivityNotFoundException|SecurityException e){
                Journal.event(this,"无法打开悬浮窗授权 · "+e.getClass().getSimpleName());
                toast("车机未提供悬浮窗授权页面");
            }
        });
        Space gap=new Space(this);cards.addView(gap,new LinearLayout.LayoutParams(1,dp(12)));
        LinearLayout logTools=row();logTools.setBackground(shape(surface,12));cards.addView(logTools);logTools.setMinimumHeight(dp(60));TextView title=label("运行日志",18,INK);pad(title,12,0);fill(logTools,title);
        title.setOnLongClickListener(v->{queueStrategyDialog();return true;});
        action(logTools,logsExpanded?"收起":"查看",()->{logsExpanded=!logsExpanded;render();});
        if(logsExpanded)action(logTools,"刷新",this::render);
        action(logTools,"导出日志",this::pickLogDestination);
        if(!logsExpanded)return;
        ScrollView scroll=settingScroll;
        TextView preview=label("读取中…",14,INK);pad(preview,6,8);preview.setTextIsSelectable(true);cards.addView(preview);
        Journal.read(this,(text,ok)->ui(()->{
            if(!preview.isAttachedToWindow())return;
            if(!ok){preview.setText("日志读取失败，请重试");return;}
            int start=text.length();
            for(int n=0;n<120 && start>0;n++){start=text.lastIndexOf('\n',start-2)+1;}
            preview.setText(text.substring(start));scroll.post(()->scroll.fullScroll(View.FOCUS_DOWN));
        }));
    }
    private void queueStrategyDialog(){
        SharedPreferences prefs=getSharedPreferences("deck",MODE_PRIVATE);
        String[] modes={QueueStrategy.COMPARE,QueueStrategy.TRIAL,QueueStrategy.JAVA};
        String[] labels=new String[modes.length];
        String configured=QueueStrategy.configured(prefs);
        int selected=0;
        for(int i=0;i<modes.length;i++){
            labels[i]=QueueStrategy.label(modes[i]);
            if(configured.equals(modes[i]))selected=i;
        }
        new AlertDialog.Builder(this).setTitle("队列策略 · 下次播放服务启动时生效")
                .setSingleChoiceItems(labels,selected,null)
                .setNegativeButton("取消",null)
                .setPositiveButton("保存",(dialog,button)->{
                    int which=((AlertDialog)dialog).getListView().getCheckedItemPosition();
                    if(which<0||which>=modes.length)return;
                    prefs.edit().putString(QueueStrategy.KEY,modes[which]).apply();
                    toast("已保存，下次播放服务启动时生效");
                }).show();
    }
    void pickLogDestination(){
        String stamp=new java.text.SimpleDateFormat("yyyyMMdd-HHmmss",Locale.US).format(new Date());
        Intent picker=new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("text/plain").putExtra(Intent.EXTRA_TITLE,"轻椒音乐-运行日志-"+stamp+".txt")
                .putExtra("android.content.extra.SHOW_ADVANCED",true);
        try{startActivityForResult(picker,EXPORT_LOG);}
        catch(ActivityNotFoundException e){toast("车机缺少可保存文件的系统文件选择器");}
    }
    void exportLog(Uri destination){
        Journal.read(this,(text,ok)->ui(()->{
            if(!ok){toast("无法读取日志");return;}
            io.execute(()->{
                try{
                    SourceAccess.writeLog(this,destination,text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                }catch(Exception e){
                    Journal.event(this,"导出失败 · "+e.getClass().getSimpleName());
                    ui(()->toast("写入失败，请检查目标目录后重试"));return;
                }
                Journal.event(this,"日志已导出");ui(()->{toast("日志已保存到所选位置");if("设置".equals(page))render();});
            });
        }));
    }
    protected void onActivityResult(int code,int result,Intent data){super.onActivityResult(code,result,data);
        if(code==CAPSULE_PERMISSION){
            boolean allowed=Settings.canDrawOverlays(this);
            saveCapsule(allowed);
            if(!allowed)toast("授权在其他应用上层显示后即可开启");
            if("设置".equals(page))render();
            return;
        }
        if(code==EXPORT_LOG){if(result==RESULT_OK&&data!=null&&data.getData()!=null)exportLog(data.getData());return;}
        if(code==1&&result==RESULT_OK&&data!=null&&data.getData()!=null)scan(data.getData(),true);
    }
    private void saveCapsule(boolean enabled){
        getSharedPreferences("deck",0).edit().putBoolean(PlaybackCapsule.ENABLED,enabled).apply();
        if(deck!=null)deck.refreshCapsule();
    }
    Set<String> folders(){
        Set<String> saved=getPreferences(0).getStringSet("folders",null);
        if(saved!=null)return new TreeSet<>(saved);
        Set<String> result=new TreeSet<>();String old=getPreferences(0).getString("tree","");
        if(!old.isEmpty())result.add(old);return result;
    }
    private static final String REMOVED_GRANTS="removedFolderGrants";
    private String checkedGrantRevision;
    private Set<String> removedGrants(){
        return new HashSet<>(getPreferences(0).getStringSet(REMOVED_GRANTS,Collections.emptySet()));
    }
    void saveFolders(Set<String> dirs){
        Set<String> pending=removedGrants();
        pending.removeAll(dirs);
        getPreferences(0).edit().putStringSet("folders",new HashSet<>(dirs)).putStringSet(REMOVED_GRANTS,pending).apply();
    }
    // Only release a tree explicitly removed here. Other grants may belong to a different workflow.
    private void releaseUnusedFolderGrants(){
        if(closingLibrary||scanning||!libraryReady||!libraryProblem.isEmpty()||deck==null||!deck.restored
                ||Objects.equals(checkedGrantRevision,deck.revision))return;
        checkedGrantRevision=deck.revision;
        Set<String> unused=removedGrants();
        for(Iterator<String> it=unused.iterator();it.hasNext();){
            String dir=it.next();
            if(referencesFolder(deck.queue,dir)||referencesFolder(local,dir))it.remove();
        }
        if(unused.isEmpty())return;
        io.execute(()->{
            // Serialize release with the picker taking the same grant again.
            synchronized(scanLock){
                if(closingLibrary||Thread.currentThread().isInterrupted())return;
                Set<String> pending=removedGrants();
                unused.retainAll(pending);
                unused.removeAll(folders());
                if(unused.isEmpty())return;
                try{
                    ContentResolver resolver=getContentResolver();
                    for(UriPermission grant:new ArrayList<>(resolver.getPersistedUriPermissions())){
                        if(grant.isReadPermission()&&unused.contains(grant.getUri().toString())){
                            resolver.releasePersistableUriPermission(grant.getUri(),Intent.FLAG_GRANT_READ_URI_PERMISSION);
                            Journal.event(this,"已释放移除目录的持久读取授权");
                        }
                    }
                    pending.removeAll(unused);
                    getPreferences(0).edit().putStringSet(REMOVED_GRANTS,pending).apply();
                }catch(RuntimeException e){Journal.event(this,"目录读取授权释放待重试 · "+e.getClass().getSimpleName());}
            }
        });
    }
    private boolean referencesFolder(List<Track> tracks,String dir){
        for(Track track:tracks)if(belongs(track,dir))return true;
        return false;
    }
    void folderPage(){
        LinearLayout h=header("扫描音乐");action(h,scanning?"扫描中":"添加文件夹",()->{if(!scanning)pick();});
        ScrollView scroll=new ScrollView(this);fill(content,scroll);LinearLayout rows=col();scroll.addView(rows);
        if(folders().isEmpty())rows.addView(label("尚未选择文件夹",15,MUTED));
        for(String dir:folders()){
            LinearLayout line=row();rows.addView(line);Uri uri=Uri.parse(dir);
            String path="file".equals(uri.getScheme())?uri.getPath():android.provider.DocumentsContract.getTreeDocumentId(uri);
            TextView pathLabel=label(path,16,INK);pathLabel.setSingleLine();pathLabel.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            fill(line,pathLabel);action(line,"扫描",()->scan(uri));
            action(line,"移除",()->{if(!scanning)new AlertDialog.Builder(this).setMessage("从曲库移除 "+path+"？音乐文件会保留。").setPositiveButton("移除",(d,w)->removeFolder(dir)).setNegativeButton("取消",null).show();});
        }
    }
    boolean belongs(Track t,String dir){
        return dir.equals(t.get("tree"))||t.id().startsWith(dir+"/document/");
    }
    void removeFolder(String dir){
        if(scanning||!libraryReady||!libraryProblem.isEmpty()||!folders().contains(dir))return;
        ArrayList<Track> original=new ArrayList<>(local),kept=new ArrayList<>();
        for(Track t:original)if(!belongs(t,dir))kept.add(t);
        scanning=true;
        final int token=scanSerial.incrementAndGet();
        render();
        io.execute(()->{
            try{
                synchronized(scanLock){
                    if(staleLibraryWrite(token))return;
                    Library.save(this,"library",Track.pack(kept));
                    Set<String> dirs=folders(),pending=removedGrants();
                    dirs.remove(dir);
                    Uri tree=Uri.parse(dir);
                    if("content".equals(tree.getScheme())&&tree.getPathSegments().size()==2
                            &&"tree".equals(tree.getPathSegments().get(0)))pending.add(dir);
                    // Persist the removal and its deferred permission cleanup together, off the UI thread.
                    if(!getPreferences(0).edit().putStringSet("folders",dirs).putStringSet(REMOVED_GRANTS,pending).commit()){
                        dirs.add(dir);saveFolders(dirs);Library.save(this,"library",Track.pack(original));
                        throw new java.io.IOException("目录列表保存失败");
                    }
                }
                ui(()->{resetSongOrder();local.clear();local.addAll(kept);scanning=false;render();
                    checkedGrantRevision=null;releaseUnusedFolderGrants();});
            }catch(Exception e){ui(()->{scanning=false;toast("目录移除失败");render();});}
        });
    }
    private void repairLegacyTitles(List<Track> original){
        final int token=scanSerial.get();
        io.execute(()->{
            ArrayList<Track> repaired=new ArrayList<>(original);
            boolean changed=false;
            try{
                for(int i=0;i<original.size();i++){
                    if(staleLibraryWrite(token))return;
                    Track track=original.get(i);
                    String name=track.get("file");
                    if(track.data.has("titleSource")||name.lastIndexOf('.')<=0||!Library.fileTitle(track.title(),name))continue;
                    JSONObject replacement=Library.metadata(this,Uri.parse(track.id()),name,
                            track.data.optLong("size"),track.data.optLong("mtime"),track);
                    if("retry".equals(replacement.optString("titleSource")))continue;
                    JSONObject data=new JSONObject(track.data.toString());
                    for(String field:new String[]{"title","artist","album","duration","titleSource"}){
                        if(replacement.has(field))data.put(field,replacement.get(field));
                    }
                    repaired.set(i,new Track(data));changed=true;
                }
                if(!changed)return;
                synchronized(scanLock){
                    if(staleLibraryWrite(token))return;
                    Library.save(this,"library",Track.pack(repaired));
                }
                ui(()->{if(scanSerial.get()==token){resetSongOrder();local.clear();local.addAll(repaired);render();}});
            }catch(Exception e){Journal.event(this,"旧曲库标签修复待重试");}
        });
    }
    void scan(Uri tree){scan(tree,false);}
    private void scan(Uri tree,boolean takeGrant){
        if(scanning||!libraryReady)return;final int scanToken=scanSerial.incrementAndGet();String dir=tree.toString();
        ArrayList<Track> previous=new ArrayList<>(),kept=new ArrayList<>();
        for(Track t:local){if(belongs(t,dir))previous.add(t);else kept.add(t);}
        scanning=true;render();io.execute(()->{try{
            synchronized(scanLock){
                if(staleLibraryWrite(scanToken))return;
                if(takeGrant)try{getContentResolver().takePersistableUriPermission(tree,Intent.FLAG_GRANT_READ_URI_PERMISSION);}
                catch(RuntimeException e){
                    Journal.event(this,"目录授权失败 · "+e.getClass().getSimpleName());
                    ui(()->{scanning=false;render();toast("无法保存文件夹读取授权");});return;
                }
                Set<String> dirs=folders();dirs.add(dir);saveFolders(dirs);
            }
            kept.addAll(Library.scan(this,tree,previous));synchronized(scanLock){if(staleLibraryWrite(scanToken))return;Library.save(this,"library",Track.pack(kept));}
            ui(()->{resetSongOrder();local.clear();local.addAll(kept);scanning=false;render();toast("扫描完成");});
        }catch(Exception e){if(scanToken!=scanSerial.get())return;Journal.event(this,"扫描失败 · "+e.getClass().getSimpleName());ui(()->{scanning=false;render();
            if(e instanceof Library.EmptyFolder)new AlertDialog.Builder(this).setMessage("目录读取成功但没有音乐。请确认 U 盘已就绪；是否清理该目录的旧歌曲记录？").setNegativeButton("保留",null).setPositiveButton("清理记录",(d,w)->clearEmptyFolder(dir,scanToken)).show();
            else toast("目录暂不可读或保存失败，原曲库已保留");});}});
    }
    void clearEmptyFolder(String dir,int token){if(scanning||token!=scanSerial.get())return;ArrayList<Track> kept=new ArrayList<>();for(Track t:local)if(!belongs(t,dir))kept.add(t);scanning=true;io.execute(()->{try{synchronized(scanLock){if(staleLibraryWrite(token))return;Library.save(this,"library",Track.pack(kept));}ui(()->{resetSongOrder();local.clear();local.addAll(kept);scanning=false;render();});}catch(Exception e){ui(()->{scanning=false;toast("清理未保存，原记录已保留");render();});}});}
    void ui(Runnable fn){runOnUiThread(()->{if(!isFinishing()&&!isDestroyed())fn.run();});}
    private EditText inputField(){EditText field=new EditText(this);field.setMinHeight(dp(48));field.setTextSize(16);field.setSingleLine();return field;}
    void askSearch(boolean online){EditText field=inputField();field.setHint("歌曲或歌手");field.setText(online?serverSearch:query);
        new AlertDialog.Builder(this).setTitle(online?"搜索服务器曲库":"搜索本地曲库").setView(field).setPositiveButton("搜索",(d,w)->{String q=field.getText().toString().trim();
        if(online){serverSearch=q;render();}
        else{query=q;render();}}).setNegativeButton("取消",null).show();}
    boolean catalogLoaded;
    void serverPage(){
        if(!hasAccount()){
            LinearLayout h=header("服务器曲库");icon(h,"search","搜索服务器歌曲",INK,()->askSearch(true));
            action(h,"连接",this::account);return;
        }
        ArrayList<Track> matches=new ArrayList<>();
        String key=serverSearch.toLowerCase(Locale.ROOT);
        for(Track track:remote)if((track.title()+detail(track)).toLowerCase(Locale.ROOT).contains(key))matches.add(track);
        sortTracks(matches);
        songTools("服务器曲库",matches,true);
        LinearLayout operations=row();content.addView(operations);
        action(operations,"账号",this::account);
        if(!serverSearch.isEmpty())action(operations,"清除搜索",()->{serverSearch="";render();});
        action(operations,catalogComplete?"刷新曲库":"补全曲库",()->{if(!remoteBusy)loadAlbums(0);});
        if(pendingCatalog!=null)action(operations,"重试保存",this::retryCatalogSave);
        if(!serverNote.isEmpty())content.addView(label(serverNote,13,MUTED));
        songs(matches);
    }
    JSONObject callServer(Server server,String operation,String... params) throws Exception {
        try {
            JSONObject reply=server.call(operation,params);
            if(!operation.equals("getAlbum"))Journal.event(this,"Subsonic "+operation+" 成功");
            return reply;
        } catch(Exception ex) {
            String reason=ex instanceof Server.ReplyError?ex.getMessage():ex.getClass().getSimpleName();
            Journal.event(this,"Subsonic "+operation+" 失败 · "+reason);
            throw ex;
        }
    }
    void account(){LinearLayout fields=col();pad(fields,18,0);EditText addr=inputField(),user=inputField(),pw=inputField();
        SharedPreferences p=getSharedPreferences("account",0);addr.setSingleLine();user.setSingleLine();addr.setHint("https://服务器地址");addr.setText(p.getString("base",""));user.setHint("用户名");user.setText(p.getString("user",""));pw.setSingleLine();pw.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);pw.setHint("密码");fields.addView(addr);fields.addView(user);fields.addView(pw);
        ScrollView form=new ScrollView(this);form.addView(fields);
        new AlertDialog.Builder(this).setTitle("连接 Subsonic").setView(form).setNegativeButton("取消",null).setPositiveButton("验证并保存",(d,n)->{
            String a=addr.getText().toString(),u=user.getText().toString(),pass=pw.getText().toString();int token=++request;serverNote="正在验证账号…";remoteBusy=true;render();
            io.execute(()->{try{Server s=new Server(a,u,pass);callServer(s,"ping");ui(()->{if(token!=request)return;try{s.save(this);getSharedPreferences("account",0).edit().remove("catalogOwner").apply();albums=new JSONArray();pendingCatalog=null;remote.clear();serverSearch="";loadAlbums(0);}catch(Exception e){serverError(token,e);}});}catch(Exception e){ui(()->serverError(token,e));}});}).show();}
    void serverError(int token,Exception e){if(token!=request)return;remoteBusy=false;serverNote=networkError(e)+"；已有歌曲已保留，可重试读取"+(pendingCatalog!=null?"；部分数据尚未保存，请重试保存":"");if(page.equals("服务器"))render();}
    JSONArray albumBatch(Server server,int offset)throws Exception{
        try{return callServer(server,"getAlbumList2","type","alphabeticalByName","size","100","offset",String.valueOf(offset)).getJSONObject("albumList2").optJSONArray("album");}
        catch(Server.ReplyError ex){if(!ex.getMessage().equals("HTTP 404")&&!ex.getMessage().equals("HTTP 501"))throw ex;
            return callServer(server,"getAlbumList","type","alphabeticalByName","size","100","offset",String.valueOf(offset)).getJSONObject("albumList").optJSONArray("album");}
    }
    String networkError(Exception e){if(e instanceof java.net.UnknownHostException)return "服务器域名无法解析";if(e instanceof java.net.SocketTimeoutException)return "服务器响应超时";if(e instanceof java.net.ConnectException)return "无法连接服务器";if(e instanceof javax.net.ssl.SSLException)return "安全连接失败";if(e instanceof Server.ReplyError)return "服务器返回 "+e.getMessage();return "连接失败 · "+e.getClass().getSimpleName();}
    void retryCatalogSave(){if(pendingCatalog==null||remoteBusy)return;ArrayList<Track> songs=new ArrayList<>(pendingCatalog);String owner=pendingOwner;boolean complete=pendingComplete;int token=request;remoteBusy=true;io.execute(()->{try{CatalogStore.save(this,owner,songs,complete);ui(()->{if(token!=request)return;pendingCatalog=null;remoteBusy=false;serverNote=complete?"曲库已保存":"已保存，曲库尚未完整，可点击补全";render();});}catch(Exception e){ui(()->{if(token!=request)return;remoteBusy=false;serverNote="缓存仍无法保存，原缓存已保留";render();});}});}
    void loadAlbums(int ignored){
        final ArrayList<Track> previous=new ArrayList<>(remote);
        int token=++request;catalogLoaded=true;remoteBusy=true;serverNote="正在读取歌曲…";render();
        io.execute(()->{try{
            Server server=Server.load(this);
            LinkedHashMap<String,Track> catalog=new LinkedHashMap<>();
            HashSet<String> seenAlbums=new HashSet<>();
            ArrayList<Track> additions=new ArrayList<>();
            long publishedAt=0,savedAt=0;boolean checkpointFailed=false;
            int failures=0;
            for(int offset=0;;){
                if(request!=token||Thread.currentThread().isInterrupted())return;
                JSONArray batch=albumBatch(server,offset);
                if(batch==null||batch.length()==0)break;
                int before=seenAlbums.size();
                for(int i=0;i<batch.length();i++){
                    if(request!=token||Thread.currentThread().isInterrupted())return;
                    JSONObject album=batch.optJSONObject(i);
                    String id=album==null?"":album.optString("id","");
                    if(id.isEmpty()){failures++;continue;}
                    if(!seenAlbums.add(id))continue;
                    try{
                        JSONArray songs=callServer(server,"getAlbum","id",id).getJSONObject("album").optJSONArray("song");
                        for(Track track:server.tracks(songs)){
                            if(catalog.put(track.id(),track)==null)additions.add(track);
                        }
                    }catch(Exception ex){failures++;continue;}
                    long now=android.os.SystemClock.elapsedRealtime();
                    if(!catalog.isEmpty()&&(savedAt==0||now-savedAt>=1500)){
                        LinkedHashMap<String,Track> checkpoint=new LinkedHashMap<>();
                        for(Track old:previous)if(server.account().equals(old.get("server")))checkpoint.put(old.id(),old);
                        checkpoint.putAll(catalog);
                        try{CatalogStore.save(this,server.account(),checkpoint.values(),false);savedAt=now;checkpointFailed=false;}
                        catch(Exception ex){checkpointFailed=true;Journal.event(this,"服务器曲库分批保存失败 · "+ex.getClass().getSimpleName());ui(()->{if(token==request){pendingCatalog=new ArrayList<>(checkpoint.values());pendingOwner=server.account();pendingComplete=false;serverNote="读取中，但缓存保存失败；数据暂未保存";if(page.equals("服务器"))render();}});}
                    }
                    if(previous.isEmpty()&&!additions.isEmpty()&&(publishedAt==0||now-publishedAt>=1500)){
                        ArrayList<Track> chunk=new ArrayList<>(additions);
                        boolean first=publishedAt==0;final boolean unsaved=checkpointFailed;
                        ui(()->{if(token!=request)return;if(first)remote.clear();remote.addAll(chunk);
                            serverNote="已读取 "+remote.size()+" 首…"+(unsaved?" 缓存保存失败，尚未保存":"");if(page.equals("服务器"))render();});
                        additions.clear();publishedAt=now;
                    }
                }
                if(batch.length()<100||seenAlbums.size()==before)break;
                offset+=batch.length();
            }
            if(request!=token||Thread.currentThread().isInterrupted())return;
            if(failures>0)for(Track old:previous)if(!catalog.containsKey(old.id()))catalog.put(old.id(),old);
            boolean saved=false;
            if(failures==0||!catalog.isEmpty()){
                try{CatalogStore.save(this,server.account(),catalog.values(),failures==0);saved=true;
                    Journal.event(this,"服务器曲库已保存 "+catalog.size()+" 首");
                }catch(Exception ex){Journal.event(this,"服务器曲库缓存写入失败");}
            }
            final int skipped=failures;final boolean persisted=saved;
            ui(()->{if(token!=request)return;
                if(skipped==0||!catalog.isEmpty()){remote.clear();remote.addAll(catalog.values());}
                catalogLoaded=true;catalogComplete=skipped==0;remoteBusy=false;
                pendingCatalog=persisted?null:new ArrayList<>(catalog.values());pendingOwner=server.account();pendingComplete=catalogComplete;
                serverNote=skipped>0?skipped+" 张专辑未读到，可刷新重试":remote.isEmpty()?"暂无歌曲":"";
                if(!persisted)serverNote="缓存保存失败，当前歌曲尚未保存；请重试保存。 "+serverNote;
                if(page.equals("服务器"))render();});
        }catch(Exception ex){ui(()->serverError(token,ex));}});
    }
    private LinearLayout metadataView;
    private TextView playerTitle,playerArtist,playerAlbum;
    private TextView elapsedText,durationText;
    private PortraitHeader portraitHeader;
    /** The same cover and labels are reused for lyric and cover-only tracks. */
    private final class PortraitHeader extends LinearLayout {
        boolean coverOnly,requestedCover;
        PortraitHeader(){
            super(Home.this);
            setGravity(Gravity.CENTER);setPadding(dp(12),dp(4),dp(16),dp(4));
        }
        void showCoverOnly(boolean value){
            requestedCover=value;value=value&&!queueOpen;
            if(coverOnly==value)return;
            coverOnly=value;
            lyricScroll.setVisibility(value?GONE:VISIBLE);
            setOrientation(value?VERTICAL:HORIZONTAL);
            setLayoutParams(new LinearLayout.LayoutParams(-1,value?0:-2,value?1f:0f));
            setPadding(dp(value?16:12),dp(4),dp(16),dp(4));
            metadataView.setPadding(dp(value?0:8),dp(value?16:0),0,0);
            int gravity=value?Gravity.CENTER:Gravity.START|Gravity.CENTER_VERTICAL;
            playerTitle.setGravity(gravity);playerArtist.setGravity(gravity);playerAlbum.setGravity(gravity);
            if(!value)getChildAt(0).setLayoutParams(new LinearLayout.LayoutParams(dp(96),dp(92)));
        }
        @Override protected void onMeasure(int widthSpec,int heightSpec){
            if(coverOnly&&MeasureSpec.getMode(heightSpec)!=MeasureSpec.UNSPECIFIED){
                int width=MeasureSpec.getSize(widthSpec);
                int available=MeasureSpec.getSize(heightSpec)-getPaddingTop()-getPaddingBottom();
                View labels=getChildAt(1);
                measureChild(labels,widthSpec,MeasureSpec.makeMeasureSpec(0,MeasureSpec.UNSPECIFIED));
                int size=Math.min(Math.min(dp(230),width*63/100),Math.max(0,available-labels.getMeasuredHeight()));
                ViewGroup.LayoutParams params=getChildAt(0).getLayoutParams();
                params.width=size;params.height=size;
            }
            super.onMeasure(widthSpec,heightSpec);
        }
    }
    private View lyricMarker;
    private android.animation.ValueAnimator lyricMotion;
    private long lyricManualUntil;
    private int mediaRequest;
    private Future<?> coverLoad,wordsLoad;
    static int blendColor(int base,int accent,float ratio){
        float keep=1f-ratio;
        int r=Math.round(Color.red(base)*keep+Color.red(accent)*ratio);
        int g=Math.round(Color.green(base)*keep+Color.green(accent)*ratio);
        int b=Math.round(Color.blue(base)*keep+Color.blue(accent)*ratio);
        return Color.rgb(Math.max(0,Math.min(255,r)),Math.max(0,Math.min(255,g)),Math.max(0,Math.min(255,b)));
    }
    static int extractCoverColor(Bitmap cover){
        if(cover==null||cover.getWidth()<=0||cover.getHeight()<=0)return 0;
        int w=cover.getWidth(),h=cover.getHeight();
        long sr=0,sg=0,sb=0;int count=0;
        float[] hsv=new float[3];
        for(int y=0;y<8;y++){
            int py=Math.min(h-1,y*h/8+h/16);
            for(int x=0;x<8;x++){
                int px=Math.min(w-1,x*w/8+w/16);
                int pixel=cover.getPixel(px,py);
                if(Color.alpha(pixel)<200)continue;
                Color.colorToHSV(pixel,hsv);
                if(hsv[1]<0.14f||hsv[2]<0.12f||hsv[2]>0.95f)continue;
                sr+=Color.red(pixel);sg+=Color.green(pixel);sb+=Color.blue(pixel);count++;
            }
        }
        return count==0?0:Color.rgb((int)(sr/count),(int)(sg/count),(int)(sb/count));
    }
    private void applyPlayerBackground(Bitmap cover){
        if(root==null||!page.equals("歌词"))return;
        int[] base=dark?new int[]{0xff3b505b,0xff293941,PAPER}:new int[]{0xffd5e1e6,0xffe5edf0,PAPER};
        boolean ambient=getSharedPreferences("deck",0).getBoolean("ambientCover",true);
        int accent=ambient?extractCoverColor(cover):0;
        int[] colors=accent==0?base:new int[]{blendColor(base[0],accent,0.16f),blendColor(base[1],accent,0.12f),PAPER};
        root.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR,colors));
    }
    private void cancelPlayerLoads(){
        mediaRequest++;
        if(coverLoad!=null){coverLoad.cancel(true);coverLoad=null;}
        if(wordsLoad!=null){wordsLoad.cancel(true);wordsLoad=null;}
    }
    private void stopLyricMotion(){
        if(lyricMotion!=null){lyricMotion.cancel();lyricMotion=null;}
    }
    private void stopMotion(){
        stopLyricMotion();
        if(art!=null){art.animate().cancel();art.setAlpha(1f);}
        if(metadataView!=null){metadataView.animate().cancel();metadataView.setAlpha(1f);metadataView.setTranslationY(0);}
        if(lyricMarker!=null){lyricMarker.animate().cancel();lyricMarker.setAlpha(1f);}
    }
    private void bindPlayer(Track t,boolean animate){
        cancelPlayerLoads();stopMotion();rendered=t;
        seeking=false;remoteSeeking=false;seekJump=false;lyricManualUntil=0;
        applyPlayerBackground(null);
        playerTitle.setText(t.title());
        playerArtist.setText(t.get("artist").isEmpty()?"未知歌手":t.get("artist"));
        playerAlbum.setText(t.get("album"));
        playerAlbum.setVisibility(t.get("album").isEmpty()?View.GONE:View.VISIBLE);
        if(animate&&uiActive){
            metadataView.setTranslationY(dp(3));metadataView.setAlpha(.5f);
            metadataView.animate().alpha(1f).translationY(0).setDuration(140).start();
        }
        art.setImageDrawable(new Glyph("record",brand));
        activeLyric=null;lyricRanges.clear();lines.clear();
        lyricMarker.setVisibility(View.INVISIBLE);
        lyricScroll.scrollTo(0,0);
        lyricsText.setMovementMethod(null);
        lyricsText.setGravity(Gravity.CENTER);lyricsText.setTextSize(22);
        lyricsText.setTextColor(lyricMuted);pad(lyricsText,12,16);
        lyricsText.setText(portraitHeader==null?"暂无歌词":"");
        artworkAndLyrics(t);
    }
    private void pressEffect(ImageView symbol){
        android.animation.StateListAnimator press=new android.animation.StateListAnimator();
        press.addState(new int[]{android.R.attr.state_pressed},symbolScale(symbol,.94f,65));
        press.addState(new int[]{},symbolScale(symbol,1f,100));symbol.setStateListAnimator(press);
    }
    private LinearLayout playerTop;
    private void alignPlayerTop(){
        if(playerTop==null)return;
        int left=root.getPaddingLeft(),right=root.getPaddingRight();
        // Mirror the larger physical inset without adding a second gutter to a cutout.
        int edge=Math.max(dp(portrait()?16:24),Math.max(left,right));
        playerTop.setPadding(edge-left,dp(4),edge-right,0);
    }
    private void playerTopButton(String kind,String description,int color,Runnable action){
        ImageView button=icon(playerTop,kind,description,color,action);
        button.setLayoutParams(new LinearLayout.LayoutParams(dp(56),dp(56)));
        pad(button,14,14);
    }
    void player(){
        final int white=INK,muted=MUTED;
        applyPlayerBackground(null);
        Track t=deck==null?null:deck.current();rendered=t;
        playerTop=row();
        // Keep the original 48dp content origin. Only the touch targets extend into the gap.
        LinearLayout.LayoutParams strip=new LinearLayout.LayoutParams(-1,dp(4)+dp(56));
        strip.bottomMargin=dp(48)-strip.height;
        root.addView(playerTop,strip);playerTop.setTranslationZ(1f);alignPlayerTop();
        playerTopButton("back","返回曲库",white,()->{if(queueOpen)toggleQueue();else go(returnPage);});
        queueHint=label("下滑返回播放页",13,muted);queueHint.setGravity(Gravity.CENTER);
        queueHint.setVisibility(View.INVISIBLE);swipeClose(queueHint);
        playerTop.addView(queueHint,new LinearLayout.LayoutParams(0,dp(32),1));
        playerTopButton("queue","播放队列",muted,this::toggleQueue);
        if(t==null){root.addView(label("请先选择歌曲",18,white));return;}
        boolean upright=portrait();
        LinearLayout panel=upright?col():row();pad(panel,0,0);root.addView(panel,new LinearLayout.LayoutParams(-1,0,1));
        LinearLayout left=upright?new PortraitHeader():col();
        LinearLayout identity;
        if(upright){
            portraitHeader=(PortraitHeader)left;
            identity=left;
            panel.addView(left,-1,-2);
        }else{
            left.setGravity(Gravity.CENTER_VERTICAL);
            panel.addView(left,new LinearLayout.LayoutParams(0,-1,1));
            identity=row();identity.setGravity(Gravity.CENTER);pad(identity,24,4);
            left.addView(identity,new LinearLayout.LayoutParams(-1,dp(240)));
        }
        FrameLayout cover=new FrameLayout(this);
        identity.addView(cover,new LinearLayout.LayoutParams(dp(upright?96:248),upright?dp(92):-1));
        LinearLayout metadata=col();metadata.setGravity(Gravity.CENTER_VERTICAL);
        if(upright)metadata.setPadding(dp(8),0,0,0);else pad(metadata,12,0);
        identity.addView(metadata,new LinearLayout.LayoutParams(upright?-1:-2,upright?-2:-1));
        metadataView=metadata;
        art=new ImageView(this){
            private final Path circle=new Path();
            @Override public void draw(Canvas canvas){
                int saved=canvas.save();circle.reset();
                circle.addCircle(getWidth()/2f,getHeight()/2f,Math.min(getWidth(),getHeight())/2f,Path.Direction.CW);
                canvas.clipPath(circle);super.draw(canvas);canvas.restoreToCount(saved);
            }
        };
        art.setBackgroundColor(Color.TRANSPARENT);
        art.setOutlineProvider(new ViewOutlineProvider(){public void getOutline(View v,Outline outline){outline.setOval(0,0,v.getWidth(),v.getHeight());}});art.setClipToOutline(true);
        GradientDrawable rim=shape(Color.TRANSPARENT,0);rim.setShape(GradientDrawable.OVAL);
        rim.setStroke(Math.max(1,dp(1)),dark?0x55d8f5e5:0x99ffffff);art.setForeground(rim);
        art.setScaleType(ImageView.ScaleType.CENTER_CROP);
        FrameLayout.LayoutParams artParams=new FrameLayout.LayoutParams(1,1,Gravity.CENTER);
        cover.addView(art,artParams);art.setContentDescription("圆形专辑封面");
        cover.addOnLayoutChangeListener((v,l,tt,r,b,ol,ot,or,ob)->{
            int size=Math.max(1,Math.min(r-l,b-tt)-dp(12));
            if(artParams.width!=size){
                artParams.width=size;artParams.height=size;
                cover.getChildAt(0).setLayoutParams(artParams);
            }
        });
        ScrollView controlScroll=new ScrollView(this);playerControls=controlScroll;
        controlScroll.setFillViewport(true);
        LinearLayout.LayoutParams controlParams=new LinearLayout.LayoutParams(-1,-2);controlParams.topMargin=dp(upright?4:20);
        if(!upright)left.addView(controlScroll,controlParams);
        LinearLayout info=col();pad(info,upright?16:30,4);
        info.setGravity(Gravity.CENTER_VERTICAL);
        controlScroll.addView(info);
        lyricScroll=new ScrollView(this){
            @Override protected void onSizeChanged(int w,int h,int oldW,int oldH){
                super.onSizeChanged(w,h,oldW,oldH);
                setFadingEdgeLength(Math.round(h*.16f));
                if(this==lyricScroll&&!lyricRanges.isEmpty()&&activeLyric!=null){
                    lyricsText.setPadding(dp(12),h/2,dp(12),h/2);
                    centerLyric(activeLyric,false);
                }
            }
        };
        lyricScroll.setVerticalFadingEdgeEnabled(true);
        lyricScroll.setOnTouchListener(new View.OnTouchListener(){
            float downX,downY;boolean moved;
            final int slop=ViewConfiguration.get(Home.this).getScaledTouchSlop();
            public boolean onTouch(View view,MotionEvent event){
                int action=event.getActionMasked();
                if(action==MotionEvent.ACTION_DOWN){
                    downX=event.getX();downY=event.getY();moved=false;
                    stopLyricMotion();
                }else if(action==MotionEvent.ACTION_MOVE){
                    if(Math.abs(event.getX()-downX)>slop||Math.abs(event.getY()-downY)>slop){
                        moved=true;
                        lyricManualUntil=android.os.SystemClock.elapsedRealtime()+5000;
                    }
                }else if(action==MotionEvent.ACTION_UP&&!moved&&!lyricRanges.isEmpty()){
                    int stamp=lyricAtTouch(event.getX(),event.getY()+lyricScroll.getScrollY());
                    if(stamp>=0&&deck!=null){
                        lyricManualUntil=0;seekJump=true;deck.seek(stamp);
                        highlightLyric(stamp);updateProgress();
                    }
                }
                return false;
            }
        });
        lyricScroll.setVerticalScrollBarEnabled(false);
        lyricScroll.setFillViewport(true);
        LinearLayout.LayoutParams lyricParams=upright?new LinearLayout.LayoutParams(-1,0,1):new LinearLayout.LayoutParams(0,-1,1);
        lyricParams.topMargin=dp(10);lyricParams.bottomMargin=dp(10);
        panel.addView(lyricScroll,lyricParams);
        if(upright)panel.addView(controlScroll,controlParams);
        FrameLayout lyricPane=new FrameLayout(this);
        lyricScroll.addView(lyricPane,new ScrollView.LayoutParams(-1,-2));
        lyricsText=label("",22,lyricMuted);
        lyricPane.addView(lyricsText,new FrameLayout.LayoutParams(-1,-1));
        lyricMarker=new View(this);lyricMarker.setBackground(shape(playerAccent,2));
        lyricPane.addView(lyricMarker,new FrameLayout.LayoutParams(dp(24),dp(3),Gravity.TOP|Gravity.CENTER_HORIZONTAL));
        activeLyric=null;lyricRanges.clear();
        TextView title=label(t.title(),upright?22:24,white);title.setMaxLines(2);title.setEllipsize(TextUtils.TruncateAt.END);metadata.addView(title);
        TextView artist=label(t.get("artist").isEmpty()?"未知歌手":t.get("artist"),upright?14:13,upright?white:muted);artist.setMaxLines(upright?1:2);metadata.addView(artist);
        TextView album=label(t.get("album"),12,muted);album.setMaxLines(upright?1:2);album.setEllipsize(TextUtils.TruncateAt.END);metadata.addView(album);
        if(upright){
            title.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
            artist.setEllipsize(TextUtils.TruncateAt.END);artist.setPadding(0,dp(4),0,0);
            album.setPadding(0,dp(2),0,0);
        }
        playerTitle=title;playerArtist=artist;playerAlbum=album;
        if(!upright)left.addOnLayoutChangeListener((v,l,y,r,b,ol,oy,or,ob)->{
            int available=b-y;
            int size=Math.max(dp(64),Math.min((int)((r-l)*0.39f),(int)(available*0.38f)));
            int height=Math.max(dp(64),Math.min(size+dp(12),available-controlScroll.getHeight()-dp(28)));
            int textWidth=Math.max(dp(60),(r-l)-dp(72)-size);
            if(title.getMaxWidth()!=textWidth)title.setMaxWidth(textWidth);
            if(artist.getMaxWidth()!=textWidth)artist.setMaxWidth(textWidth);
            if(album.getMaxWidth()!=textWidth)album.setMaxWidth(textWidth);
            if(identity.getLayoutParams().height!=height){identity.getLayoutParams().height=height;identity.requestLayout();}
            if(cover.getLayoutParams().width!=size){cover.getLayoutParams().width=size;cover.requestLayout();}
        });
        seek=new SeekBar(this);seek.setContentDescription("播放进度");seek.setProgressTintList(android.content.res.ColorStateList.valueOf(playerAccent));seek.setThumbTintList(android.content.res.ColorStateList.valueOf(playerAccent));info.addView(seek,new LinearLayout.LayoutParams(-1,dp(48)));
        clockText=label("",12,muted);clockText.setSingleLine();clockText.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout clock=row();info.addView(clock);
        elapsedText=label("",12,muted);durationText=label("",12,muted);
        clock.addView(elapsedText);clockText.setGravity(Gravity.CENTER);pad(clockText,6,0);
        fill(clock,clockText);clock.addView(durationText);
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            int trackedRequest;
            public void onStartTrackingTouch(SeekBar s){trackedRequest=mediaRequest;remoteSeeking=false;seeking=true;}
            public void onStopTrackingTouch(SeekBar s){
                if(s!=seek)return;
                seeking=false;
                if(deck!=null&&trackedRequest==mediaRequest){seekJump=true;deck.seek(s.getProgress());}
                updateProgress();
            }
            public void onProgressChanged(SeekBar s,int p,boolean user){
                if(user&&s==seek&&trackedRequest==mediaRequest&&deck!=null)showClock(p,deck.duration(),"松手定位");
            }
        });
        seek.setOnKeyListener((v,key,event)->{
            if(key==KeyEvent.KEYCODE_DPAD_LEFT||key==KeyEvent.KEYCODE_DPAD_RIGHT){
                if(event.getAction()==KeyEvent.ACTION_DOWN&&deck!=null&&deck.duration()>0){
                    int position=remoteSeeking?seek.getProgress():deck.position();remoteSeeking=true;seeking=true;
                    seek.setProgress((int)Math.max(0,Math.min((long)deck.duration(),(long)position+(key==KeyEvent.KEYCODE_DPAD_RIGHT?10000:-10000))));
                    showClock(seek.getProgress(),deck.duration(),"确认定位，返回取消");
                }return true;
            }
            if((key==KeyEvent.KEYCODE_DPAD_CENTER||key==KeyEvent.KEYCODE_ENTER)&&remoteSeeking){if(event.getAction()==KeyEvent.ACTION_UP){int position=seek.getProgress();remoteSeeking=false;seeking=false;seekJump=true;if(deck!=null)deck.seek(position);update();}return true;}return false;
        });
        seek.setOnFocusChangeListener((v,focused)->{if(!focused&&remoteSeeking){remoteSeeking=false;seeking=false;update();}});
        LinearLayout controls=row();controls.setGravity(Gravity.CENTER);info.addView(controls);
        ImageView modeButton=icon(controls,"shuffle","循环模式",muted,()->{});pad(modeButton,13,13);updateModeButton(modeButton);modeButton.setOnClickListener(v->{deck.cycleMode();updateModeButton(modeButton);toast(modeButton.getContentDescription().toString());});
        ImageView previous=icon(controls,"previous","上一首",white,()->deck.step(-1,false));
        pad(previous,8,8);pressEffect(previous);
        FrameLayout mainPlay=new FrameLayout(this);
        controls.addView(mainPlay,dp(72),dp(64));
        mainPlay.setFocusable(true);mainPlay.setContentDescription("播放");mainPlay.setOnClickListener(v->deck.toggle());
        GradientDrawable circle=shape(playerAccent,0);circle.setShape(GradientDrawable.OVAL);
        LayerDrawable plate=new LayerDrawable(new Drawable[]{circle});
        plate.setLayerSize(0,dp(54),dp(54));plate.setLayerGravity(0,Gravity.CENTER);mainPlay.setBackground(plate);
        playIcon=mainPlay;playSymbol=new ImageView(this);
        mainPlay.addView(playSymbol,new FrameLayout.LayoutParams(dp(34),dp(34),Gravity.CENTER));
        playSymbol.setDuplicateParentStateEnabled(true);
        pressEffect(playSymbol);
        ImageView next=icon(controls,"next","下一首",white,()->deck.step(1,false));
        pad(next,8,8);pressEffect(next);
        pad(icon(controls,"info","歌曲信息",muted,()->{if(rendered!=null)showTrackInfo(rendered);}),13,13);
        Space bottom=new Space(this);root.addView(bottom,new LinearLayout.LayoutParams(1,dp(8)));playerMode=modeButton;bindPlayer(t,false);
        if(queueOpen)displayQueue();
    }
    private android.animation.Animator symbolScale(View symbol,float scale,long millis){
        return android.animation.ObjectAnimator.ofPropertyValuesHolder(symbol,
            android.animation.PropertyValuesHolder.ofFloat(View.SCALE_X,scale),
            android.animation.PropertyValuesHolder.ofFloat(View.SCALE_Y,scale)).setDuration(millis);
    }
    void updateModeButton(ImageView button){button.setImageDrawable(new Glyph(deck.mode==1?"shuffle":deck.mode==2?"repeatOne":"repeat",MUTED));button.setContentDescription(new String[]{"列表循环","随机播放","单曲循环"}[deck.mode]);}
    Track cachedPlayerTrack;
    Bitmap cachedPlayerCover;
    String cachedPlainLyrics="";
    TreeMap<Integer,String> cachedTimedLyrics;
    private void bindLyrics(TreeMap<Integer,String> parsed,String plain){
        lines.clear();lines.putAll(parsed);
        if(portraitHeader!=null)portraitHeader.showCoverOnly(parsed.isEmpty()&&plain.isEmpty());
        if(parsed.isEmpty()&&!plain.isEmpty()){
            lyricsText.setText(plain);
            lyricsText.setMovementMethod(android.text.method.ScrollingMovementMethod.getInstance());
        }
    }
    void artworkAndLyrics(Track t){
        if(cachedPlayerTrack==null||!t.mediaKey().equals(cachedPlayerTrack.mediaKey())||
                !t.get("lrc").equals(cachedPlayerTrack.get("lrc"))||!Objects.equals(CoverArt.key(t),CoverArt.key(cachedPlayerTrack))){
            cachedPlayerTrack=t;cachedPlayerCover=null;cachedTimedLyrics=null;cachedPlainLyrics="";
        }
        final int requestId=mediaRequest;
        if(cachedPlayerCover!=null){art.setImageBitmap(cachedPlayerCover);applyPlayerBackground(cachedPlayerCover);}
        else coverLoad=io.submit(()->{
            try{
                Bitmap cover=CoverArt.read(this,t,384);
                if(cover!=null)ui(()->{
                    if(mediaRequest!=requestId||art==null)return;
                    cachedPlayerCover=cover;art.setImageBitmap(cover);
                    applyPlayerBackground(cover);
                    if(uiActive){art.setAlpha(.4f);art.animate().alpha(1f).setDuration(140).start();}
                });
            }catch(Exception ignored){}
        });
        if(cachedTimedLyrics!=null){
            bindLyrics(cachedTimedLyrics,cachedPlainLyrics);return;
        }
        if(portraitHeader!=null&&!t.remote()&&t.get("lrc").isEmpty()){
            portraitHeader.showCoverOnly(true);return;
        }
        wordsLoad=io.submit(()->{try{
                byte[] bytes;
                if(!t.get("lrc").isEmpty())bytes=Library.bytes(SourceAccess.open(this,Uri.parse(t.get("lrc"))),1024*1024);
                else if(t.remote())bytes=BlobCache.get(this,"lyrics-v3|"+t.mediaKey()+"|"+(System.currentTimeMillis()/3600000),1024*1024,()->{
                    Server server=Server.load(this);if(!server.account().equals(t.get("server")))return null;
                    try{String structured=Lyrics.structured(callServer(server,"getLyricsBySongId","id",t.id()));if(!structured.trim().isEmpty())return structured.getBytes("UTF-8");}catch(Server.ReplyError unsupported){Journal.event(this,"同步歌词接口不可用，尝试传统歌词");}
                    JSONObject result=callServer(server,"getLyrics","artist",t.get("artist"),"title",t.title()).optJSONObject("lyrics");return (result==null?"":result.optString("value")).getBytes("UTF-8");
                });else bytes=new byte[0];
                if(Thread.currentThread().isInterrupted())return;
                String text=Lyrics.decode(bytes);TreeMap<Integer,String> parsed=Lyrics.parse(text);
                String plain=text.trim();ui(()->{if(mediaRequest!=requestId||lyricsText==null)return;
                    if(!plain.isEmpty()){cachedTimedLyrics=parsed;cachedPlainLyrics=plain;}
                    bindLyrics(parsed,plain);if(uiActive)updateProgress();});
        }catch(Exception ignored){
            if(!Thread.currentThread().isInterrupted())ui(()->{
                if(mediaRequest==requestId&&portraitHeader!=null)portraitHeader.showCoverOnly(true);
            });
        }});}
    void changed(){
        releaseUnusedFolderGrants();
        if(deck==null||!uiActive)return;
        Track current=deck.current();
        if(page.equals("歌词")&&current!=rendered){
            if(current==null||rendered==null)render();
            else{bindPlayer(current,true);update();}
        }else update();
        if(!deck.message.isEmpty()&&!deck.message.equals(lastPlaybackMessage))toast(deck.message);
        lastPlaybackMessage=deck.message;
    }
    String time(int ms){return String.format(Locale.ROOT,"%d:%02d",ms/60000,(ms/1000)%60);}
    void setChanged(TextView v,String value){if(v!=null&&!TextUtils.equals(v.getText(),value))v.setText(value);}
    String displayStatus(){
        if(deck==null)return "尚未选择歌曲";
        String raw=deck.playbackStatus();
        if("正在读取音频…".equals(raw)){
            long since=deck.loadingSince();
            if(since>0){
                long elapsed=android.os.SystemClock.elapsedRealtime()-since;
                if(elapsed>=0&&elapsed<200){
                    timer.removeCallbacks(statusRefresh);
                    timer.postDelayed(statusRefresh,200-elapsed);
                    return "正在播放";
                }
            }
        }
        return raw;
    }
    private final Runnable statusRefresh=()->{if(uiActive)update();};
    void update(){Track t=deck==null?null:deck.current();if(miniCover!=null)thumbnail(miniCover,t);setChanged(mini,t==null?"尚未播放":t.title());setChanged(miniDetail,t==null?"选择歌曲开始播放":displayStatus()+" · "+detail(t));setChanged(play,deck!=null&&deck.want?"暂停":"播放");
        if(queuePanel!=null)queuePanel.refresh(false);
        updateSongMarkers(t);
        if(playSymbol!=null){
            boolean active=deck!=null&&deck.want;String kind=active?"pause":"play";
            Drawable symbol=playSymbol.getDrawable();
            if(!(symbol instanceof Glyph)||!kind.equals(((Glyph)symbol).kind)){
                playSymbol.setImageDrawable(new Glyph(kind,seek==null?INK:onAccent));playIcon.setContentDescription(active?"暂停":"播放");
            }
        }
        updateProgress();
    }
    static int nextUpdate(int pos,Integer nextLine){
        int delay=1000-pos%1000;
        if(nextLine!=null&&nextLine>pos)delay=Math.min(delay,nextLine-pos);
        return Math.max(16,delay);
    }
    private void showClock(int position,int duration,String status){
        String total=duration>0?time(duration):"--:--";
        if(elapsedText==null){
            setChanged(clockText,time(position)+" / "+total+" · "+status);
        }else{
            setChanged(elapsedText,time(position));setChanged(durationText,total);
            setChanged(clockText,"正在播放".equals(status)?"":status);
        }
    }
    private void updateProgress(){
        timer.removeCallbacks(tick);
        if(deck==null)return;
        if(seek==null){
            if(miniProgress==null)return;
            int duration=deck.current()==null?0:deck.duration();
            int position=duration>0?Math.max(0,deck.position()):0;
            miniProgress.setLevel(duration>0?(int)Math.min(10000,10000L*position/duration):0);
            if(uiActive&&duration>0&&deck.advanceClock())timer.postDelayed(tick,1000);
            return;
        }
        int pos=deck.position(),duration=deck.duration();
        if(!seeking){
            seek.setEnabled(duration>0);seek.setMax(Math.max(1,duration));seek.setProgress(duration>0?pos:0);
            showClock(pos,duration,displayStatus());
        }
        if(!lines.isEmpty()){
            Integer cur=lines.floorKey(pos);
            highlightLyric(cur==null?-1:cur);
        }
        if(uiActive&&deck.advanceClock()){
            int delay=deck.playing()?nextUpdate(pos,lines.higherKey(pos)):1000;
            timer.postDelayed(tick,delay);
        }
    }
    ScrollView lyricScroll;
    Integer activeLyric;
    final Map<Integer,int[]> lyricRanges=new HashMap<>();
    final android.text.style.StyleSpan lyricBold=new android.text.style.StyleSpan(Typeface.BOLD);
    final android.text.style.TypefaceSpan lyricMedium=new android.text.style.TypefaceSpan("sans-serif-medium");
    final android.text.style.RelativeSizeSpan activeOriginalSize=new android.text.style.RelativeSizeSpan(22f/16f);
    final android.text.style.RelativeSizeSpan activeTranslationSize=new android.text.style.RelativeSizeSpan(19f/14f);
    android.text.style.ForegroundColorSpan lyricAccent;
    void highlightLyric(int stamp){
        if(activeLyric!=null&&activeLyric==stamp){seekJump=false;return;}
        TextView target=lyricsText;
        if(lyricRanges.isEmpty()){
            android.text.SpannableStringBuilder text=new android.text.SpannableStringBuilder();
            for(Map.Entry<Integer,String> row:lines.entrySet()){
                int start=text.length();String value=row.getValue();
                text.append(value);
                int split=value.indexOf('\n');
                int translation=split>=0&&split+1<value.length()?start+split+1:-1;
                if(translation>=0)text.setSpan(new android.text.style.RelativeSizeSpan(14f/16f),translation,text.length(),33);
                lyricRanges.put(row.getKey(),new int[]{start,text.length(),translation});
                if(!row.getKey().equals(lines.lastKey())){
                    text.append("\n\n");
                    text.setSpan(new android.text.style.AbsoluteSizeSpan(
                        Math.round(target.getResources().getDisplayMetrics().scaledDensity*16)+dp(4)),
                        text.length()-1,text.length(),33);
                }
            }
            int half=lyricScroll.getHeight()/2;
            target.setPadding(dp(12),half,dp(12),half);
            target.setGravity(Gravity.TOP|Gravity.CENTER_HORIZONTAL);
            target.setTextSize(16);
            target.setTextColor(lyricMuted);
            target.setText(text,TextView.BufferType.SPANNABLE);
            lyricAccent=new android.text.style.ForegroundColorSpan(INK);
        }
        android.text.Spannable text=(android.text.Spannable)target.getText();
        text.removeSpan(lyricBold);text.removeSpan(lyricMedium);text.removeSpan(lyricAccent);
        text.removeSpan(activeOriginalSize);text.removeSpan(activeTranslationSize);Integer previous=activeLyric;
        activeLyric=stamp;
        int[] range=lyricRanges.get(stamp);
        if(range==null||range[0]==range[1]){lyricMarker.setVisibility(View.INVISIBLE);centerLyric(stamp,false);seekJump=false;return;}
        int originalEnd=range[2]<0?range[1]:range[2]-1;
        if(originalEnd>range[0]){
            text.setSpan(lyricBold,range[0],originalEnd,33);
            text.setSpan(activeOriginalSize,range[0],originalEnd,33);
        }
        if(range[2]>=0){
            text.setSpan(lyricMedium,range[2],range[1],33);
            text.setSpan(activeTranslationSize,range[2],range[1],33);
        }
        text.setSpan(lyricAccent,range[0],range[1],33);
        boolean adjacent=previous!=null&&previous>=0&&Integer.valueOf(stamp).equals(lines.higherKey(previous));
        centerLyric(stamp,adjacent&&!seekJump);
        seekJump=false;
    }
    boolean seekJump;
    int lyricAtTouch(float x,float contentY){
        if(lyricsText==null||lyricRanges.isEmpty())return -1;
        android.text.Layout layout=lyricsText.getLayout();
        if(layout==null)return -1;
        int y=Math.round(contentY)-lyricsText.getPaddingTop();
        if(y<0||y>layout.getHeight())return -1;
        int line=layout.getLineForVertical(y);
        int offset=layout.getOffsetForHorizontal(line,Math.max(0,x-lyricsText.getPaddingLeft()));
        for(Map.Entry<Integer,int[]> e:lyricRanges.entrySet()){
            int[] r=e.getValue();
            if(offset>=r[0]&&offset<=r[1])return e.getKey();
        }
        return -1;
    }
    void centerLyric(int stamp,boolean animate){
        if(lyricManualUntil>0&&android.os.SystemClock.elapsedRealtime()<lyricManualUntil&&!seekJump)return;
        TextView target=lyricsText;
        int[] range=lyricRanges.get(stamp<0?lines.firstKey():stamp);
        if(range==null)return;
        ScrollView scroll=lyricScroll;
        int requestId=mediaRequest;
        stopLyricMotion();
        target.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener(){
            public boolean onPreDraw(){
                target.getViewTreeObserver().removeOnPreDrawListener(this);
                android.text.Layout layout=target.getLayout();
                if(layout!=null&&target==lyricsText&&requestId==mediaRequest&&activeLyric!=null&&activeLyric==stamp){
                    int first=layout.getLineTop(layout.getLineForOffset(range[0]));
                    int last=layout.getLineBottom(layout.getLineForOffset(Math.max(range[0],range[1]-1)));
                    int y=Math.max(0,target.getPaddingTop()+(first+last-scroll.getHeight())/2);
                    if(stamp>=0&&range[1]>range[0]){
                        lyricMarker.animate().cancel();lyricMarker.setTranslationY(target.getPaddingTop()+last+dp(2));
                        lyricMarker.setVisibility(View.VISIBLE);lyricMarker.setAlpha(1f);
                        if(animate&&uiActive){lyricMarker.setAlpha(0f);lyricMarker.animate().alpha(1f).setDuration(120).start();}
                    }
                    stopLyricMotion();
                    if(animate&&uiActive&&Math.abs(y-scroll.getScrollY())<scroll.getHeight()){
                        lyricMotion=android.animation.ValueAnimator.ofInt(scroll.getScrollY(),y);
                        lyricMotion.setDuration(170);
                        lyricMotion.setInterpolator(new android.view.animation.DecelerateInterpolator());
                        lyricMotion.addUpdateListener(a->scroll.scrollTo(0,(int)a.getAnimatedValue()));
                        lyricMotion.start();
                    }else scroll.scrollTo(0,y);
                }
                return true;
            }
        });
    }
    final Runnable tick=()->{if(uiActive)updateProgress();};
    @Override public boolean dispatchTouchEvent(MotionEvent event){if(event.getAction()==MotionEvent.ACTION_DOWN)remoteUi.touch();return super.dispatchTouchEvent(event);}
    @Override public boolean dispatchKeyEvent(KeyEvent event){if(root!=null&&remoteUi.key(event))return true;return super.dispatchKeyEvent(event);}
    public void onBackPressed(){if(queueOpen){toggleQueue();return;}if(remoteSeeking){remoteSeeking=false;seeking=false;update();return;}if(selecting){selecting=false;chosen.clear();render();return;}if(page.equals("服务器")&&!serverSearch.isEmpty()){serverSearch="";render();return;}if(page.equals("歌词"))go(returnPage);else if(page.equals("服务器")&&!remoteTitle.isEmpty())loadAlbums(albumOffset);else if(!page.equals("本地"))go("本地");else if(!query.isEmpty()){query="";render();}else if(!group.isEmpty()){group="";render();}else super.onBackPressed();}
}




