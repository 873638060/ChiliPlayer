package car.salt.player

import android.app.AppOpsManager
import android.content.Context
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout

internal class PlaybackCapsule {
    private val deck: Deck
    private val windowContext: Context
    private val windows: WindowManager?
    private val appOps: android.app.AppOpsManager?
    private val permissionListener: android.app.AppOpsManager.OnOpChangedListener
    private val prefs: SharedPreferences
    private val windowType: Int
    private val target: Int
    private val gap: Int
    private val padding: Int
    private val slop: Int
    private var content: LinearLayout? = null
    private var coverView: ImageView? = null
    private var playButton: ImageButton? = null
    private var params: WindowManager.LayoutParams? = null
    private var lastCover: Bitmap? = null
    private var lastPlaying: Boolean = false
    private var dragging: Boolean = false
    private var closed: Boolean = false
    private var attachFailed: Boolean = false
    private var downX: Float = 0f
    private var downY: Float = 0f
    private var windowX: Int = 0
    private var windowY: Int = 0
    private var maxX: Int = 0
    private var maxY: Int = 0

    constructor(deck: Deck) {
        this.deck = deck
        prefs = deck.prefs()
        windowType = if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else WindowManager.LayoutParams.TYPE_PHONE
        if (Build.VERSION.SDK_INT >= 30) {
            val display: Display? = deck.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
            windowContext = (if (display == null) deck else deck.createDisplayContext(display).createWindowContext(windowType, null))
        } else {
            windowContext = deck
        }
        windows = (windowContext.getSystemService(Context.WINDOW_SERVICE) as? WindowManager)
        target = dp(48)
        gap = dp(6)
        padding = dp(7)
        slop = ViewConfiguration.get(windowContext).getScaledTouchSlop()
        val main = android.os.Handler(Looper.getMainLooper())
        permissionListener = android.app.AppOpsManager.OnOpChangedListener { op, pkg -> main.post({
            if (!closed) {
                deck.refreshCapsule()
            }
        }) }
        appOps = (deck.getSystemService(Context.APP_OPS_SERVICE) as? android.app.AppOpsManager)
        if (appOps != null) {
            appOps.startWatchingMode(AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW, deck.getPackageName(), permissionListener)
        }
    }

    fun show(cover: Bitmap?, playing: Boolean): Boolean {
        if (!Settings.canDrawOverlays(deck)) {
            hideView()
            attachFailed = false
            return false
        }
        if (windows == null || closed || attachFailed) {
            return false
        }
        if (content != null) {
            bind(cover, playing)
            return true
        }
        buildView()
        bind(cover, playing)
        try {
            windows.addView(content, params)
            return true
        } catch (e: WindowManager.BadTokenException) {
            Journal.event(deck, "播放胶囊显示失败 · " + e.javaClass.simpleName)
            hideView()
            attachFailed = true
            return false
        } catch (e: WindowManager.InvalidDisplayException) {
            Journal.event(deck, "播放胶囊显示失败 · " + e.javaClass.simpleName)
            hideView()
            attachFailed = true
            return false
        } catch (e: SecurityException) {
            Journal.event(deck, "播放胶囊显示失败 · " + e.javaClass.simpleName)
            hideView()
            attachFailed = true
            return false
        }
    }

    private fun buildView() {
        val width: Int = 3 * target + 2 * gap + 2 * padding
        val height: Int = dp(60)
        params = WindowManager.LayoutParams(width, height, windowType, (WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL), PixelFormat.TRANSLUCENT)
        params!!.gravity = (Gravity.TOP or Gravity.LEFT)
        params!!.setTitle("ChiliPlayer playback capsule")
        val display = Point()
        windows!!.getDefaultDisplay().getSize(display)
        maxX = Math.max(0, display.x - width)
        maxY = Math.max(0, display.y - height)
        params!!.x = (if (prefs.contains(POSITION_X)) clamp(Math.round(maxX * prefs.getFloat(POSITION_X, 1f)), maxX) else Math.max(0, maxX - dp(12)))
        params!!.y = clamp(Math.round(maxY * prefs.getFloat(POSITION_Y, 0.42f)), maxY)
        content = LinearLayout(windowContext)
        content!!.setOrientation(LinearLayout.HORIZONTAL)
        content!!.setLayoutDirection(View.LAYOUT_DIRECTION_LTR)
        content!!.setGravity(Gravity.CENTER_VERTICAL)
        content!!.setPadding(padding, 0, padding, 0)
        val background: android.graphics.drawable.GradientDrawable = rounded(0xff202d33.toInt(), height / 2f)
        background.setStroke(dp(1), 0xff50636b.toInt())
        content!!.setBackground(background)
        val dragArea = FrameLayout(windowContext)
        dragArea.setContentDescription("拖动悬浮播放胶囊")
        dragArea.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES)
        dragArea.setOnTouchListener({ view, event -> drag(event) })
        coverView = ImageView(windowContext)
        coverView!!.setScaleType(ImageView.ScaleType.CENTER_CROP)
        coverView!!.setOutlineProvider(object : ViewOutlineProvider() {

            override fun getOutline(view: View, outline: Outline) {
                outline.setOval(0, 0, view.getWidth(), view.getHeight())
            }
        })
        coverView!!.setClipToOutline(true)
        dragArea.addView(coverView, FrameLayout.LayoutParams(dp(42), dp(42), Gravity.CENTER))
        content!!.addView(dragArea, LinearLayout.LayoutParams(target, target))
        playButton = button(0xff344c57.toInt(), deck::toggle)
        val next: ImageButton = button(0xff202d33.toInt(), { deck.step(1, false) })
        next.setImageDrawable(Glyph("next", INK))
        next.setContentDescription("下一首")
    }

    private fun button(background: Int, action: Runnable): ImageButton {
        val button = ImageButton(windowContext)
        button.setScaleType(ImageView.ScaleType.FIT_CENTER)
        val inset: Int = (target - dp(24)) / 2
        button.setPadding(inset, inset, inset, inset)
        button.setBackground(android.graphics.drawable.RippleDrawable(ColorStateList.valueOf(0x50ffffff), rounded(background, target / 2f), rounded(0xffffffff.toInt(), target / 2f)))
        button.setOnClickListener({ v -> action.run() })
        val layout = LinearLayout.LayoutParams(target, target)
        layout.leftMargin = gap
        content!!.addView(button, layout)
        return button
    }

    private fun bind(cover: Bitmap?, playing: Boolean) {
        if (lastCover !== cover) {
            lastCover = cover
            coverView!!.setImageBitmap(cover)
        }
        if (playButton!!.getDrawable() == null || lastPlaying != playing) {
            lastPlaying = playing
            playButton!!.setImageDrawable(Glyph((if (playing) "pause" else "play"), INK))
            playButton!!.setContentDescription((if (playing) "暂停" else "播放"))
        }
    }

    private fun drag(event: MotionEvent): Boolean {
        if (content == null) {
            return false
        }
        when (event.getActionMasked()) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.getRawX()
                downY = event.getRawY()
                windowX = params!!.x
                windowY = params!!.y
                dragging = false
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (event.getPointerCount() != 1) {
                    return true
                }
                val dx: Float = event.getRawX() - downX
                val dy: Float = event.getRawY() - downY
                if (!dragging && dx * dx + dy * dy < slop * slop) {
                    return true
                }
                dragging = true
                params!!.x = clamp(windowX + Math.round(dx), maxX)
                params!!.y = clamp(windowY + Math.round(dy), maxY)
                try {
                    windows!!.updateViewLayout(content, params)
                } catch (e: IllegalArgumentException) {
                    hideView()
                    deck.refreshCapsule()
                } catch (e: SecurityException) {
                    hideView()
                    deck.refreshCapsule()
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragging) {
                    val position: SharedPreferences.Editor = prefs.edit()
                    if (maxX > 0) {
                        position.putFloat(POSITION_X, (params!!.x).toFloat() / maxX)
                    }
                    if (maxY > 0) {
                        position.putFloat(POSITION_Y, (params!!.y).toFloat() / maxY)
                    }
                    position.apply()
                    dragging = false
                }
                return true
            }
            else -> {
                return true
            }
        }
    }

    private fun dp(dimension: Int): Int {
        return Math.round(windowContext.getResources().getDisplayMetrics().density * dimension)
    }

    private fun hideView() {
        if (content == null) {
            return
        }
        try {
            windows!!.removeViewImmediate(content)
        } catch (ignored: IllegalArgumentException) {
        }
        content = null
        coverView = null
        playButton = null
        params = null
        lastCover = null
        dragging = false
    }

    fun hide() {
        hideView()
        attachFailed = false
    }

    fun close() {
        closed = true
        if (appOps != null) {
            appOps.stopWatchingMode(permissionListener)
        }
        hideView()
    }

    companion object {
        const val ENABLED = "playbackCapsule"
        private const val POSITION_X = "playbackCapsuleX"
        private const val POSITION_Y = "playbackCapsuleY"
        private const val INK: Int = 0xffedf3f5.toInt()

        @JvmStatic
        private fun clamp(value: Int, max: Int): Int {
            return Math.max(0, Math.min(value, max))
        }

        @JvmStatic
        private fun rounded(color: Int, radius: Float): android.graphics.drawable.GradientDrawable {
            val drawable = android.graphics.drawable.GradientDrawable()
            drawable.setColor(color)
            drawable.setCornerRadius(radius)
            return drawable
        }
    }
}
