package car.salt.player;

import android.app.AppOpsManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Outline;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Display;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewOutlineProvider;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;

/** Small touch-only overlay owned by the playback service. */
final class PlaybackCapsule {
    static final String ENABLED="playbackCapsule";
    private static final String POSITION_X="playbackCapsuleX",POSITION_Y="playbackCapsuleY";
    private static final int INK=0xffedf3f5;

    private final Deck deck;
    private final Context windowContext;
    private final WindowManager windows;
    private final AppOpsManager appOps;
    private final AppOpsManager.OnOpChangedListener permissionListener;
    private final SharedPreferences prefs;
    private final int windowType,target,gap,padding,slop;
    private LinearLayout content;
    private ImageView coverView;
    private ImageButton playButton;
    private WindowManager.LayoutParams params;
    private Bitmap lastCover;
    private boolean lastPlaying,dragging,closed,attachFailed;
    private float downX,downY;
    private int windowX,windowY,maxX,maxY;

    PlaybackCapsule(Deck deck){
        this.deck=deck;
        prefs=deck.prefs();
        windowType=Build.VERSION.SDK_INT>=26?WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY:WindowManager.LayoutParams.TYPE_PHONE;
        if(Build.VERSION.SDK_INT>=30){
            Display display=deck.getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
            windowContext=display==null?deck:deck.createDisplayContext(display).createWindowContext(windowType,null);
        }else windowContext=deck;
        windows=(WindowManager)windowContext.getSystemService(Context.WINDOW_SERVICE);
        target=dp(48);gap=dp(6);padding=dp(7);
        slop=ViewConfiguration.get(windowContext).getScaledTouchSlop();
        Handler main=new Handler(Looper.getMainLooper());
        permissionListener=(op,pkg)->main.post(()->{
            if(!closed)deck.refreshCapsule();
        });
        appOps=(AppOpsManager)deck.getSystemService(Context.APP_OPS_SERVICE);
        if(appOps!=null)appOps.startWatchingMode(AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW,deck.getPackageName(),permissionListener);
    }

    boolean show(Bitmap cover,boolean playing){
        if(!Settings.canDrawOverlays(deck)){
            hideView();
            attachFailed=false;
            return false;
        }
        if(windows==null||closed||attachFailed)return false;
        if(content!=null){
            bind(cover,playing);
            return true;
        }
        buildView();
        bind(cover,playing);
        try{
            windows.addView(content,params);
            return true;
        }catch(WindowManager.BadTokenException|WindowManager.InvalidDisplayException|SecurityException e){
            Journal.event(deck,"播放胶囊显示失败 · "+e.getClass().getSimpleName());
            hideView();
            attachFailed=true;
            return false;
        }
    }

    private void buildView(){
        int width=3*target+2*gap+2*padding,height=dp(60);
        params=new WindowManager.LayoutParams(width,height,windowType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE|WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,PixelFormat.TRANSLUCENT);
        params.gravity=Gravity.TOP|Gravity.LEFT;
        params.setTitle("ChiliPlayer playback capsule");
        Point display=new Point();
        windows.getDefaultDisplay().getSize(display);
        maxX=Math.max(0,display.x-width);
        maxY=Math.max(0,display.y-height);
        params.x=prefs.contains(POSITION_X)?clamp(Math.round(maxX*prefs.getFloat(POSITION_X,1)),maxX):Math.max(0,maxX-dp(12));
        params.y=clamp(Math.round(maxY*prefs.getFloat(POSITION_Y,0.42f)),maxY);

        content=new LinearLayout(windowContext);
        content.setOrientation(LinearLayout.HORIZONTAL);
        content.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        content.setGravity(Gravity.CENTER_VERTICAL);
        content.setPadding(padding,0,padding,0);
        GradientDrawable background=rounded(0xff202d33,height/2f);
        background.setStroke(dp(1),0xff50636b);
        content.setBackground(background);

        FrameLayout dragArea=new FrameLayout(windowContext);
        dragArea.setContentDescription("拖动悬浮播放胶囊");
        dragArea.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        dragArea.setOnTouchListener((view,event)->drag(event));
        coverView=new ImageView(windowContext);
        coverView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        coverView.setOutlineProvider(new ViewOutlineProvider(){
            @Override public void getOutline(View view,Outline outline){
                outline.setOval(0,0,view.getWidth(),view.getHeight());
            }
        });
        coverView.setClipToOutline(true);
        dragArea.addView(coverView,new FrameLayout.LayoutParams(dp(42),dp(42),Gravity.CENTER));
        content.addView(dragArea,new LinearLayout.LayoutParams(target,target));

        playButton=button(0xff344c57,deck::toggle);
        ImageButton next=button(0xff202d33,()->deck.step(1,false));
        next.setImageDrawable(new Glyph("next",INK));
        next.setContentDescription("下一首");
    }

    private ImageButton button(int background,Runnable action){
        ImageButton button=new ImageButton(windowContext);
        button.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int inset=(target-dp(24))/2;
        button.setPadding(inset,inset,inset,inset);
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x50ffffff),
                rounded(background,target/2f),rounded(0xffffffff,target/2f)));
        button.setOnClickListener(v->action.run());
        LinearLayout.LayoutParams layout=new LinearLayout.LayoutParams(target,target);
        layout.leftMargin=gap;
        content.addView(button,layout);
        return button;
    }

    private void bind(Bitmap cover,boolean playing){
        if(lastCover!=cover){
            lastCover=cover;
            coverView.setImageBitmap(cover);
        }
        if(playButton.getDrawable()==null||lastPlaying!=playing){
            lastPlaying=playing;
            playButton.setImageDrawable(new Glyph(playing?"pause":"play",INK));
            playButton.setContentDescription(playing?"暂停":"播放");
        }
    }

    private boolean drag(MotionEvent event){
        if(content==null)return false;
        switch(event.getActionMasked()){
            case MotionEvent.ACTION_DOWN:
                downX=event.getRawX();downY=event.getRawY();
                windowX=params.x;windowY=params.y;dragging=false;
                return true;
            case MotionEvent.ACTION_MOVE:
                if(event.getPointerCount()!=1)return true;
                float dx=event.getRawX()-downX,dy=event.getRawY()-downY;
                if(!dragging && dx*dx+dy*dy<slop*slop)return true;
                dragging=true;
                params.x=clamp(windowX+Math.round(dx),maxX);
                params.y=clamp(windowY+Math.round(dy),maxY);
                try{windows.updateViewLayout(content,params);}
                catch(IllegalArgumentException|SecurityException e){
                    hideView();
                    deck.refreshCapsule();
                }
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if(dragging){
                    SharedPreferences.Editor position=prefs.edit();
                    if(maxX>0)position.putFloat(POSITION_X,(float)params.x/maxX);
                    if(maxY>0)position.putFloat(POSITION_Y,(float)params.y/maxY);
                    position.apply();
                    dragging=false;
                }
                return true;
            default:
                return true;
        }
    }

    private int dp(int dimension){return Math.round(windowContext.getResources().getDisplayMetrics().density*dimension);}
    private static int clamp(int value,int max){return Math.max(0,Math.min(value,max));}
    private static GradientDrawable rounded(int color,float radius){
        GradientDrawable drawable=new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(radius);
        return drawable;
    }

    private void hideView(){
        if(content==null)return;
        try{windows.removeViewImmediate(content);}catch(IllegalArgumentException ignored){}
        content=null;coverView=null;playButton=null;params=null;lastCover=null;dragging=false;
    }

    void hide(){
        hideView();
        attachFailed=false;
    }

    void close(){
        closed=true;
        if(appOps!=null)appOps.stopWatchingMode(permissionListener);
        hideView();
    }
}
