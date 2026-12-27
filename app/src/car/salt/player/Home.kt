package car.salt.player

import android.app.*
import android.content.*
import android.graphics.*
import android.graphics.drawable.*
import android.media.*
import android.net.Uri
import android.os.*
import android.provider.Settings
import android.view.*
import android.widget.*
import android.text.InputType
import android.text.TextUtils
import org.json.*
import java.util.*
import java.util.concurrent.*
import java.util.regex.*
import java.io.*

internal class Home : android.app.Activity() {
    private var INK: Int = 0
    private var MUTED: Int = 0
    private var ACCENT: Int = 0
    private var PAPER: Int = 0
    private var SOFT: Int = 0
    private var surface: Int = 0
    private var brand: Int = 0
    private var playerAccent: Int = 0
    private var onAccent: Int = 0
    private var selection: Int = 0
    private var lyricMuted: Int = 0
    private var dark: Boolean = false
    @JvmField val remoteUi = RemoteUi(this)
    @JvmField var remoteSeeking: Boolean = false

    private fun applyPalette(night: Boolean) {
        dark = night
        INK = (if (night) 0xffedf3f5.toInt() else 0xff202d33.toInt())
        MUTED = (if (night) 0xffbfced4.toInt() else 0xff465c66.toInt())
        ACCENT = getColor((if (night) R.color.accent_night else R.color.accent_day))
        brand = getColor(R.color.blue_grey)
        PAPER = getColor((if (night) R.color.paper_night else R.color.paper_day))
        SOFT = (if (night) 0xff304049.toInt() else 0xffdfe7eb.toInt())
        surface = (if (night) 0xff222d33.toInt() else Color.WHITE)
        playerAccent = (if (night) 0xff8fe1b3.toInt() else 0xff1d684c.toInt())
        onAccent = (if (night) 0xff113a30.toInt() else 0xfff2faf6.toInt())
        selection = (if (night) 0xff324e4b.toInt() else 0xffcbded8.toInt())
        lyricMuted = (if (night) 0xffb4c5cb.toInt() else 0xff455b66.toInt())
        setTheme((if (night) R.style.PlayerNight else R.style.PlayerDay))
    }

    private fun toggleTheme() {
        val prefs: SharedPreferences = getPreferences(0)
        if (themeMode() != 0) {
            saveThemeMode((if (dark) 1 else 2))
            return
        }
        val now: Calendar = Calendar.getInstance()
        val scheduled: Boolean = scheduledNight(now)
        val boundary: Long = nextBoundary(now)
        if (dark != scheduled) {
            prefs.edit().remove("themeUntil").apply()
            toast("已恢复按时间自动")
        } else {
            prefs.edit().putLong("themeUntil", boundary).apply()
            val end: Calendar = Calendar.getInstance()
            end.setTimeInMillis(boundary)
            val day: String = (if (now.get(Calendar.DAY_OF_YEAR) == end.get(Calendar.DAY_OF_YEAR)) "今天" else "明天")
            toast("已临时切换为" + ((if (dark) "明亮" else "暗夜")) + "，" + day + ((if (end.get(Calendar.HOUR_OF_DAY) == 7) " 07:00" else " 19:00")) + " 恢复自动")
        }
        refreshTheme()
    }

    fun themeMode(): Int {
        val prefs: SharedPreferences = getPreferences(0)
        return prefs.getInt("themeMode", (if (prefs.contains("dark")) ((if (prefs.getBoolean("dark", false)) 2 else 1)) else 0))
    }

    fun effectiveNight(): Boolean {
        val mode: Int = themeMode()
        if (mode != 0) {
            return mode == 2
        }
        val now: Calendar = Calendar.getInstance()
        val until: Long = getPreferences(0).getLong("themeUntil", 0L)
        val temporary: Boolean = until == nextBoundary(now)
        if (until != 0L && !temporary) {
            getPreferences(0).edit().remove("themeUntil").apply()
        }
        return (scheduledNight(now) xor temporary)
    }

    fun saveThemeMode(mode: Int) {
        getPreferences(0).edit().putInt("themeMode", mode).remove("themeUntil").apply()
        refreshTheme()
        if (page.equals("设置")) {
            render()
        }
    }
    @JvmField val themeBoundary = Runnable(this::refreshTheme)
    private var listeningForClock: Boolean = false
    private val clockChanged: BroadcastReceiver = object : BroadcastReceiver() {

        override fun onReceive(c: Context, intent: Intent) {
            if (uiActive && themeMode() == 0) {
                refreshTheme()
            }
        }
    }

    fun refreshTheme() {
        val night: Boolean = effectiveNight()
        if (night != dark) {
            applyPalette(night)
            render()
        }
        timer.removeCallbacks(themeBoundary)
        if (uiActive && themeMode() == 0) {
            val now: Calendar = Calendar.getInstance()
            timer.postDelayed(themeBoundary, nextBoundary(now) - now.getTimeInMillis())
        }
    }

    private fun topButton(tools: LinearLayout, kind: String, name: String, color: Int, click: Runnable) {
        val slot = FrameLayout(this)
        tools.addView(slot, LinearLayout.LayoutParams(0, dp(48f), 1f))
        val symbol = ImageView(this)
        symbol.setImageDrawable(Glyph(kind, color))
        slot.addView(symbol, FrameLayout.LayoutParams(dp(22f), dp(22f), Gravity.CENTER))
        slot.setTag(kind)
        slot.setContentDescription(name)
        slot.setFocusable(true)
        slot.setOnClickListener({ v -> click.run() })
    }
    @JvmField var miniCover: ImageView? = null
    @JvmField var playSymbol: ImageView? = null
    @JvmField var playIcon: View? = null
    @JvmField var miniDetail: TextView? = null
    private var miniProgress: android.graphics.drawable.ClipDrawable? = null
    private var lastPhoneTab: Int = -1
    private var departingPlayer: View? = null

    private fun phoneNavigation() {
        val nav: LinearLayout = row()
        body!!.addView(nav, -1, dp(52f))
        topButton(nav, "songs", "歌曲", ACCENT, {
            category = "歌曲"
            group = ""
            go("本地")
        })
        topButton(nav, "folder", "文件夹", ACCENT, {
            category = "文件夹"
            group = ""
            go("本地")
        })
        topButton(nav, "scan", "扫描音乐", ACCENT, { go("扫描音乐") })
        topButton(nav, "server", "服务器曲库", ACCENT, { go("服务器") })
        topButton(nav, "settings", "设置与日志", ACCENT, { go("设置") })
        topButton(nav, "theme", "切换明暗主题", ACCENT, this::toggleTheme)
        val previous: Int = lastPhoneTab
        val tab: Int = (if (page.equals("设置")) 4 else (if (page.equals("服务器")) 3 else (if (page.equals("扫描音乐")) 2 else (if (category.equals("文件夹")) 1 else 0))))
        lastPhoneTab = tab
        val slot: FrameLayout = (nav.getChildAt(tab) as FrameLayout)
        slot.setSelected(true)
        slot.setClipChildren(false)
        val line = View(this)
        line.setBackground(shape(playerAccent, 2))
        slot.addView(line, FrameLayout.LayoutParams(dp(20f), dp(3f), (Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)))
        if (previous >= 0 && previous != tab && uiActive) {
            line.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {

                override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int) {
                    v.removeOnLayoutChangeListener(this)
                    if (!uiActive || !v.isAttachedToWindow()) {
                        return
                    }
                    v.setTranslationX((nav.getChildAt(previous).getLeft() - slot.getLeft()).toFloat())
                    v.animate().translationX(0f).setDuration(140L).start()
                }
            })
        }
    }

    private fun addMiniProgress() {
        miniProgress = android.graphics.drawable.ClipDrawable(android.graphics.drawable.ColorDrawable(playerAccent), Gravity.LEFT, ClipDrawable.HORIZONTAL)
        val background = android.graphics.drawable.LayerDrawable(arrayOf(android.graphics.drawable.ColorDrawable(surface), miniProgress))
        background.setLayerHeight(1, dp(2f))
        background.setLayerGravity(1, (Gravity.TOP or Gravity.FILL_HORIZONTAL))
        bar!!.setBackground(background)
    }

    fun icon(parent: LinearLayout, kind: String, description: String, color: Int, run: Runnable): ImageView {
        val v = ImageView(this)
        v.setImageDrawable(Glyph(kind, color))
        v.setContentDescription(description)
        pad(v, 10, 10)
        parent.addView(v, LinearLayout.LayoutParams(dp(48f), dp(48f)))
        v.setFocusable(true)
        v.setOnClickListener({ w -> run.run() })
        return v
    }

    fun navigation(rail: LinearLayout, name: String, color: Int, run: Runnable, active: Boolean) {
        val r: LinearLayout = row()
        pad(r, 8, 0)
        val bg: android.graphics.drawable.GradientDrawable = shape((if (active) SOFT else surface), 0)
        val radius: Float = (dp(12f)).toFloat()
        val first: Boolean = name.equals("歌曲") || name.equals("扫描音乐")
        bg.setCornerRadii((if (first) floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f) else floatArrayOf(0f, 0f, 0f, 0f, radius, radius, radius, radius)))
        r.setBackground(bg)
        rail.addView(r, LinearLayout.LayoutParams(-1, dp(55f)))
        val symbol = ImageView(this)
        symbol.setImageDrawable(Glyph((if (name.equals("文件夹")) "folder" else (if (name.equals("歌曲")) "songs" else (if (name.equals("扫描音乐")) "scan" else "server"))), color))
        r.addView(symbol, LinearLayout.LayoutParams(dp(23f), dp(23f)))
        val text: TextView = label(name, 14, INK)
        pad(text, 12, 0)
        r.addView(text)
        r.setOnClickListener({ v -> run.run() })
    }
    @JvmField val io: java.util.concurrent.ExecutorService = Executors.newFixedThreadPool(3)
    @JvmField val timer = android.os.Handler()
    @JvmField var deck: Deck? = null
    @JvmField var bound: Boolean = false
    @JvmField var scanning: Boolean = false
    @JvmField var libraryReady: Boolean = false
    @JvmField var uiActive: Boolean = false
    @JvmField var seeking: Boolean = false
    @JvmField var libraryProblem: String = ""
    @JvmField var catalogComplete: Boolean = false
    @JvmField var pendingCatalog: ArrayList<Track>? = null
    @JvmField var pendingOwner: String = ""
    @JvmField var pendingComplete: Boolean = false
    @JvmField var page: String = "本地"
    @JvmField var category: String = "歌曲"
    @JvmField var group: String = ""
    @JvmField var query: String = ""
    @JvmField var remoteTitle: String = ""
    @JvmField var serverSearch: String = ""
    @JvmField var serverNote: String = ""
    @JvmField @Volatile var request: Int = 0
    @JvmField var albumOffset: Int = 0
    @JvmField var remoteBusy: Boolean = false
    @JvmField var more: Boolean = false
    @JvmField val local = ArrayList<Track>()
    @JvmField val remote = ArrayList<Track>()
    @JvmField val visible = ArrayList<Track>()
    @JvmField var albums: JSONArray = JSONArray()
    @JvmField var root: LinearLayout? = null
    @JvmField var body: LinearLayout? = null
    @JvmField var content: LinearLayout? = null
    @JvmField var bar: LinearLayout? = null
    @JvmField var mini: TextView? = null
    @JvmField var play: TextView? = null
    @JvmField var clockText: TextView? = null
    @JvmField var lyricsText: TextView? = null
    @JvmField var seek: SeekBar? = null
    @JvmField var art: ImageView? = null
    @JvmField var rendered: Track? = null
    @JvmField val lines = TreeMap<Int, String>()
    @JvmField val connection: ServiceConnection = object : ServiceConnection {

        override fun onServiceConnected(n: ComponentName, b: android.os.IBinder) {
            deck = ((b as Deck.Link)).service()
            deck!!.change = Runnable { changed() }
            deck!!.setHomeVisible(uiActive)
            render()
            changed()
        }

        override fun onServiceDisconnected(n: ComponentName) {
            deck = null
            render()
        }
    }

    override fun onCreate(b: android.os.Bundle?) {
        applyPalette(effectiveNight())
        super.onCreate(b)
        restoreUi()
        io.execute({
            val loaded = ArrayList<Track>()
            var problem: String = ""
            try {
                loaded.addAll(Track.unpack(Library.load(this, "library")))
            } catch (e: Exception) {
                problem = "本地曲库读取失败，原数据已保留"
            }
            val snapshot: CatalogStore.Snapshot = CatalogStore.load(this)
            val warning: String = problem
            ui({
                resetSongOrder()
                local.addAll(loaded)
                remote.addAll(snapshot.songs)
                catalogLoaded = snapshot.found || !snapshot.error.isEmpty()
                catalogComplete = snapshot.complete
                serverNote = (if (snapshot.error.isNotEmpty()) snapshot.error else (if (snapshot.found && !snapshot.complete) "曲库尚未读取完整，点击补全继续读取" else ""))
                libraryProblem = warning
                libraryReady = true
                if (warning.isEmpty()) {
                    repairLegacyTitles(loaded)
                }
                Journal.event(this, "恢复本地曲库 " + local.size + " 首")
                render()
                releaseUnusedFolderGrants()
            })
        })
        if (b != null) {
            page = b.getString("page", "本地")
            category = b.getString("category", "歌曲")
            group = b.getString("group", "")
            query = b.getString("query", "")
        }
        render()
        bound = bindService(Intent(this, Deck::class.java), connection, BIND_AUTO_CREATE)
        if (checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.READ_EXTERNAL_STORAGE), 90)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, results: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, results)
        if (requestCode == 90) {
            covers.evictAll()
            retryCoverAfter.evictAll()
            render()
            Journal.event(this, "存储读取权限 " + ((if (results.size > 0 && results[0] == 0) "已授权" else "未授权")))
            if (results.size > 0 && results[0] == 0 && deck != null && deck!!.current() != null && !deck!!.current()!!.remote() && !deck!!.message.isEmpty()) {
                deck!!.resumeTrack()
            }
        }
    }

    override fun onSaveInstanceState(state: android.os.Bundle) {
        super.onSaveInstanceState(state)
        state.putString("page", page)
        state.putString("category", category)
        state.putString("group", group)
        state.putString("query", query)
    }

    fun restoreUi() {
        try {
            val state = JSONObject(getPreferences(0).getString("uiState", "{}") ?: "{}")
            page = state.optString("page", "本地")
            category = state.optString("category", "歌曲")
            group = state.optString("group")
            query = state.optString("query")
            serverSearch = state.optString("serverSearch")
            returnPage = state.optString("returnPage", "本地")
            val positions: JSONObject? = state.optJSONObject("positions")
            if (positions != null) {
                val keys: MutableIterator<String> = positions.keys()
                while (keys.hasNext()) {
                    val key: String = keys.next()
                    val value: JSONArray = positions.getJSONArray(key)
                    listPositions.put(key, intArrayOf(value.getInt(0), value.getInt(1)))
                }
            }
        } catch (e: Exception) {
            Journal.event(this, "界面状态恢复失败")
        }
    }
    @JvmField val saveUiLater: Runnable = Runnable { saveUiState() }

    fun scheduleUiSave() {
        timer.removeCallbacks(saveUiLater)
        timer.postDelayed(saveUiLater, 350L)
    }

    override fun onPause() {
        super.onPause()
        remoteUi.cancelHold()
        if (remoteSeeking) {
            remoteSeeking = false
            seeking = false
        }
        saveUiState()
    }

    override fun onStart() {
        super.onStart()
        uiActive = true
        if (!listeningForClock) {
            val f = IntentFilter(Intent.ACTION_TIME_CHANGED)
            f.addAction(Intent.ACTION_TIMEZONE_CHANGED)
            f.addAction(Intent.ACTION_DATE_CHANGED)
            registerReceiver(clockChanged, f)
            listeningForClock = true
        }
        refreshTheme()
        if (deck != null) {
            deck!!.setHomeVisible(true)
            changed()
        }
    }

    override fun onStop() {
        uiActive = false
        if (listeningForClock) {
            unregisterReceiver(clockChanged)
            listeningForClock = false
        }
        if (deck != null) {
            deck!!.setHomeVisible(false)
        }
        timer.removeCallbacks(themeBoundary)
        timer.removeCallbacks(tick)
        stopPageMotion()
        stopMotion()
        super.onStop()
        saveUiState()
    }

    fun saveUiState() {
        if (!libraryReady) {
            return
        }
        try {
            val state = JSONObject().put("page", page).put("category", category).put("group", group).put("query", query).put("serverSearch", serverSearch).put("returnPage", returnPage)
            val positions = JSONObject()
            for (e in listPositions.entries) {
                positions.put(e.key, JSONArray().put(e.value[0]).put(e.value[1]))
            }
            state.put("positions", positions)
            getPreferences(0).edit().putString("uiState", state.toString()).apply()
        } catch (e: Exception) {
            Journal.event(this, "界面状态保存失败")
        }
    }
    private @Volatile var closingLibrary: Boolean = false

    private fun staleLibraryWrite(token: Int): Boolean {
        return closingLibrary || isFinishing() || isDestroyed() || scanSerial.get() != token || Thread.currentThread().isInterrupted()
    }

    override fun finish() {
        closingLibrary = true
        super.finish()
    }

    override fun onDestroy() {
        remoteUi.cancelHold()
        closingLibrary = true
        cancelPlayerLoads()
        timer.removeCallbacks(tick)
        timer.removeCallbacks(saveUiLater)
        if (deck != null) {
            deck!!.change = null
        }
        if (bound) {
            unbindService(connection)
        }
        io.shutdownNow()
        super.onDestroy()
    }

    fun dp(n: Float): Int {
        return Math.round(getResources().getDisplayMetrics().density * n)
    }

    fun col(): LinearLayout {
        val v = LinearLayout(this)
        v.setOrientation(1)
        return v
    }

    fun row(): LinearLayout {
        val v = LinearLayout(this)
        v.setGravity(Gravity.CENTER_VERTICAL)
        return v
    }

    fun pad(v: View, a: Int, b: Int) {
        v.setPadding(dp((a).toFloat()), dp((b).toFloat()), dp((a).toFloat()), dp((b).toFloat()))
    }

    fun shape(color: Int, radius: Int): android.graphics.drawable.GradientDrawable {
        val d = android.graphics.drawable.GradientDrawable()
        d.setColor(color)
        d.setCornerRadius((dp((radius).toFloat())).toFloat())
        return d
    }

    fun label(s: String, size: Int, color: Int): TextView {
        val t = TextView(this)
        t.setText(s)
        t.setTextSize((size).toFloat())
        t.setTextColor(color)
        t.setGravity(Gravity.CENTER_VERTICAL)
        return t
    }

    fun fill(l: LinearLayout, v: View) {
        val vertical: Boolean = l.getOrientation() == 1
        l.addView(v, LinearLayout.LayoutParams((if (vertical) -1 else 0), (if (vertical) 0 else -2), 1f))
    }

    fun action(l: LinearLayout, name: String, fn: Runnable): TextView {
        val t: TextView = label(name, 16, ACCENT)
        pad(t, 12, 6)
        t.setGravity(Gravity.CENTER)
        t.setMinHeight(dp(48f))
        t.setMinWidth(dp(48f))
        t.setFocusable(true)
        t.setOnClickListener({ v -> fn.run() })
        l.addView(t)
        return t
    }

    fun selected(t: TextView, yes: Boolean) {
        if (yes) {
            t.setBackground(shape(SOFT, 14))
            t.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        }
    }

    fun toast(s: String) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
    }

    fun detail(t: Track): String {
        val artist: String = t.get("artist")
        return ((if (artist.isEmpty()) "未知歌手" else artist)) + ((if (t.get("album").isEmpty()) "" else " · " + t.get("album")))
    }
    @JvmField var returnPage: String = "本地"
    @JvmField var lastPlaybackMessage: String = ""

    fun go(s: String) {
        val wasPlayer: Boolean = page.equals("歌词") || page.equals("播放")
        val toPlayer: Boolean = s.equals("播放") || s.equals("歌词")
        if (toPlayer && !wasPlayer) {
            returnPage = page
        }
        val old: View? = (if (wasPlayer != toPlayer && portrait() && uiActive && root != null && root!!.isAttachedToWindow()) root else null)
        page = s
        render()
        scheduleUiSave()
        if (old != null && toPlayer) {
            root!!.setAlpha(0.6f)
            root!!.setTranslationY((dp(12f)).toFloat())
            root!!.animate().alpha(1f).translationY(0f).setDuration(180L).start()
        } else if (old != null) {
            departingPlayer = old
            root!!.getOverlay().add(old)
            old.animate().alpha(0f).translationY((dp(12f)).toFloat()).setDuration(150L).withEndAction({
                if (departingPlayer === old) {
                    removeDepartingPlayer()
                }
            }).start()
        }
        if (s.equals("服务器") && libraryReady && !catalogLoaded && hasAccount() && !remoteBusy) {
            loadAlbums(0)
        }
    }

    private fun removeDepartingPlayer() {
        root!!.getOverlay().remove(departingPlayer!!)
        departingPlayer = null
    }

    private fun stopPageMotion() {
        if (departingPlayer != null) {
            departingPlayer!!.animate().cancel()
            removeDepartingPlayer()
        }
        if (root != null && (root!!.getAlpha() != 1f || root!!.getTranslationY() != 0f)) {
            root!!.animate().cancel()
            root!!.setAlpha(1f)
            root!!.setTranslationY(0f)
        }
    }

    fun hasAccount(): Boolean {
        return getSharedPreferences("account", 0).contains("secret")
    }

    fun portrait(): Boolean {
        return getResources().getConfiguration().orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT
    }

    override fun onConfigurationChanged(config: android.content.res.Configuration) {
        super.onConfigurationChanged(config)
        render()
    }

    fun windowLayout() {
        val window: Window = getWindow()
        if (Build.VERSION.SDK_INT >= 28) {
            val params: WindowManager.LayoutParams = window.getAttributes()
            params.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            window.setAttributes(params)
        }
        if (Build.VERSION.SDK_INT >= 29) {
            window.setStatusBarContrastEnforced(false)
            window.setNavigationBarContrastEnforced(false)
        }
        window.setStatusBarColor(Color.TRANSPARENT)
        window.setNavigationBarColor(Color.TRANSPARENT)
        window.getDecorView().setSystemUiVisibility((((((View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_STABLE) or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION) or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION) or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY) or ((if (dark) 0 else View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR))))
        root!!.setOnApplyWindowInsetsListener(action16@ { view, insets ->
            var l: Int = insets.getSystemWindowInsetLeft()
            var r: Int = insets.getSystemWindowInsetRight()
            var top: Int = insets.getSystemWindowInsetTop()
            var bottom: Int = insets.getSystemWindowInsetBottom()
            val cut = if (Build.VERSION.SDK_INT >= 28) insets.displayCutout else null
            if (Build.VERSION.SDK_INT >= 28 && cut != null) {
                l = Math.max(l, cut.getSafeInsetLeft())
                r = Math.max(r, cut.getSafeInsetRight())
                top = Math.max(top, cut.getSafeInsetTop())
                bottom = Math.max(bottom, cut.getSafeInsetBottom())
            }
            view.setPadding(l, top, r, bottom)
            if (view === root) {
                alignPlayerTop()
            }
            return@action16 insets.consumeSystemWindowInsets()
        })
        root!!.requestApplyInsets()
    }

    fun render() {
        playerTop = null
        queuePanel = null
        playerControls = null
        playerMode = null
        queueHint = null
        stopMotion()
        remoteUi.remember()
        remoteSeeking = false
        if (page.equals("队列") || page.equals("收藏")) {
            page = "本地"
        }
        if (page.equals("播放")) {
            page = "歌词"
        }
        seeking = false
        seek = null
        clockText = null
        lyricsText = null
        mini = null
        miniDetail = null
        miniCover = null
        play = null
        playIcon = null
        art = null
        rendered = null
        if (!page.equals("歌词") || deck == null || deck!!.current() == null) {
            queueOpen = false
        }
        stopPageMotion()
        cancelPlayerLoads()
        timer.removeCallbacks(tick)
        miniProgress = null
        elapsedText = null
        durationText = null
        portraitHeader = null
        locateButton = null
        songEntries = null
        if (!portrait() || page.equals("歌词")) {
            lastPhoneTab = -1
        }
        lyricScroll = null
        lyricMarker = null
        metadataView = null
        playerTitle = null
        playerArtist = null
        playerAlbum = null
        playSymbol = null
        songList = null
        markedTrack = null
        markedState = 0
        root = col()
        root!!.setBackgroundColor(PAPER)
        setContentView(root)
        windowLayout()
        if (page.equals("播放") || page.equals("歌词")) {
            content = root
            player()
            update()
            remoteUi.install(ACCENT)
            return
        }
        body = (if (portrait()) col() else row())
        root!!.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        if (portrait()) {
            phoneNavigation()
        } else {
            val railScroll = ScrollView(this)
            body!!.addView(railScroll, LinearLayout.LayoutParams(0, -1, 0.29f))
            val rail: LinearLayout = col()
            pad(rail, 16, 12)
            railScroll.addView(rail)
            val tools: LinearLayout = row()
            tools.setMinimumHeight(dp(52f))
            tools.setBackground(shape(surface, 14))
            rail.addView(tools)
            topButton(tools, "settings", "设置与日志", ACCENT, { go("设置") })
            topButton(tools, "theme", (if (dark) "切换到明亮主题" else "切换到暗色主题"), ACCENT, this::toggleTheme)
            val gap = Space(this)
            rail.addView(gap, LinearLayout.LayoutParams(1, dp(20f)))
            val names: Array<String> = arrayOf("歌曲", "文件夹")
            for (i in 0 until names.size) {
                val s: String = names[i]
                navigation(rail, s, ACCENT, {
                    category = s
                    group = ""
                    go("本地")
                }, page.equals("本地") && category.equals(s))
            }
            val gap2 = Space(this)
            rail.addView(gap2, LinearLayout.LayoutParams(1, dp(18f)))
            navigation(rail, "扫描音乐", ACCENT, { go("扫描音乐") }, page.equals("扫描音乐"))
            navigation(rail, "服务器曲库", ACCENT, { go("服务器") }, page.equals("服务器"))
        }
        content = col()
        pad(content!!, (if (portrait()) 12 else 18), 4)
        body!!.addView(content, (if (portrait()) LinearLayout.LayoutParams(-1, 0, 1f) else LinearLayout.LayoutParams(0, -1, 0.71f)))
        if (page.equals("播放") || page.equals("歌词")) {
            player()
        } else if (page.equals("服务器")) {
            serverPage()
        } else if (page.equals("本地")) {
            localPage()
        } else if (page.equals("设置")) {
            settings()
        } else if (page.equals("扫描音乐")) {
            folderPage()
        } else {
            localPage()
        }
        if (!page.equals("播放") && !page.equals("歌词")) {
            bar = row()
            bar!!.setBackgroundColor(surface)
            pad(bar!!, 10, 0)
            root!!.addView(bar, -1, dp(74f))
            if (portrait()) {
                addMiniProgress()
            }
            miniCover = icon(bar!!, "disc", "展开播放器", brand, { go("播放") })
            miniCover!!.setBackground(shape(SOFT, 5))
            miniCover!!.setLayoutParams(LinearLayout.LayoutParams(dp(48f), dp(48f)))
            mini = label("", 16, INK)
            mini!!.setSingleLine()
            mini!!.setEllipsize(TextUtils.TruncateAt.END)
            val miniText: LinearLayout = col()
            pad(miniText, 12, 0)
            miniText.setMinimumHeight(dp(48f))
            miniText.setGravity(Gravity.CENTER_VERTICAL)
            miniText.addView(mini)
            miniDetail = label("", 12, MUTED)
            miniDetail!!.setSingleLine()
            miniDetail!!.setEllipsize(TextUtils.TruncateAt.END)
            miniText.addView(miniDetail)
            fill(bar!!, miniText)
            miniText.setOnClickListener({ v -> go("播放") })
            miniText.setOnTouchListener(object : View.OnTouchListener {
                @JvmField var downX: Float = 0f
                @JvmField var downY: Float = 0f
                @JvmField var swiped: Boolean = false

                override fun onTouch(v: View, e: MotionEvent): Boolean {
                    val a: Int = e.getActionMasked()
                    if (a == MotionEvent.ACTION_DOWN) {
                        downX = e.getX()
                        downY = e.getY()
                        swiped = false
                        return false
                    }
                    if (a == MotionEvent.ACTION_MOVE && !swiped) {
                        val dx: Float = e.getX() - downX
                        val dy: Float = e.getY() - downY
                        if (Math.abs(dx) > dp(48f) && Math.abs(dx) > Math.abs(dy) * 1.5f) {
                            swiped = true
                            if (deck != null) {
                                deck!!.step((if (dx < 0) 1 else -1), false)
                            }
                            return true
                        }
                    }
                    return swiped
                }
            })
            playSymbol = icon(bar!!, "play", "播放", INK, {
                if (deck != null) {
                    deck!!.toggle()
                }
            })
            playIcon = playSymbol
            icon(bar!!, "next", "下一首", INK, {
                if (deck != null) {
                    deck!!.step(1, false)
                }
            })
        }
        update()
        remoteUi.install(ACCENT)
    }

    fun header(title: String): LinearLayout {
        val h: LinearLayout = row()
        h.setMinimumHeight(dp(52f))
        content!!.addView(h)
        val t: TextView = label(title, 22, INK)
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL))
        t.setSingleLine()
        t.setEllipsize(TextUtils.TruncateAt.END)
        fill(h, t)
        return h
    }

    fun folderKey(t: Track): String {
        return t.get("tree") + "\n" + t.get("folder")
    }

    fun folderName(t: Track): String {
        val folder: String = t.get("folder")
        return (if (folder.isEmpty() || folder.equals("/")) "根目录" else folder)
    }

    fun folderRoot(t: Track): String {
        try {
            return android.provider.DocumentsContract.getTreeDocumentId(Uri.parse(t.get("tree")))
        } catch (e: Exception) {
            return t.get("tree")
        }
    }
    @JvmField var selectionScope: String = ""

    fun trackKey(t: Track): String {
        return t.get("server") + "\n" + t.id()
    }

    fun syncSelectionScope() {
        val key: String = page + "|" + category + "|" + group + "|" + query + "|" + serverSearch
        if (!key.equals(selectionScope)) {
            selectionScope = key
            selecting = false
            chosen.clear()
        }
    }

    fun selectedTracks(tracks: List<Track>): ArrayList<Track> {
        val result = ArrayList<Track>()
        for (t in tracks) {
            if (!selecting || chosen.contains(trackKey(t))) {
                result.add(t)
            }
        }
        return result
    }

    fun shuffleTracks(tracks: List<Track>) {
        val scope: ArrayList<Track> = selectedTracks(tracks)
        if (deck == null || scope.isEmpty()) {
            return
        }
        selecting = false
        chosen.clear()
        deck!!.shuffle(scope)
        go("播放")
    }

    fun songTools(heading: String, tracks: List<Track>, online: Boolean) {
        syncSelectionScope()
        val title: TextView = label(heading, 26, INK)
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        title.setSingleLine()
        title.setEllipsize(TextUtils.TruncateAt.END)
        val selectedCount: Int = (if (selecting) selectedTracks(tracks).size else 0)
        var countText: String = (tracks.size).toString() + " 首"
        if (selecting) {
            countText = "已选 " + selectedCount + " 首"
        } else if (!libraryReady) {
            countText = "恢复中…"
        } else if (scanning && !online) {
            countText = "读取中…"
        }
        val count: TextView = label(countText, 16, MUTED)
        count.setSingleLine()
        count.setContentDescription("当前歌曲数量")
        pad(count, 8, 0)
        val fullCount: String = countText
        val compactable: Boolean = portrait() && !selecting && fullCount.equals((tracks.size).toString() + " 首")
        val fullWidth: Int = (Math.ceil((count.getPaint().measureText(fullCount)).toDouble())).toInt() + 2 * dp(8f)
        val shuffleText: TextView = label("随机播放", 15, INK)
        shuffleText.setSingleLine()
        shuffleText.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL))
        shuffleText.setPadding(dp(6f), 0, 0, 0)
        val names = LinearLayout(this)
        names.setGravity(Gravity.BOTTOM)
        names.setBaselineAligned(true)
        if (!selecting) {
            names.addView(title)
        }
        names.addView(count)
        val tools: LinearLayout = object : LinearLayout(this) {

            override fun onMeasure(widthSpec: Int, heightSpec: Int) {
                val width: Int = View.MeasureSpec.getSize(widthSpec)
                val titleSp: Int = (if (width < dp(440f)) 22 else 26)
                val titlePx: Float = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, (titleSp).toFloat(), getResources().getDisplayMetrics())
                if (Math.abs(title.getTextSize() - titlePx) > 0.01f) {
                    title.setTextSize((titleSp).toFloat())
                }
                val minTitle: Int = (Math.ceil((title.getPaint().measureText("歌曲")).toDouble())).toInt()
                val countSpace: Int = width - dp((48 * 4).toFloat()) - minTitle
                if (compactable) {
                    val compact: Boolean = countSpace < fullWidth
                    val left: Int = dp(((if (compact) 4 else 8)).toFloat())
                    val right: Int = dp(((if (compact) 2 else 8)).toFloat())
                    if (count.getPaddingLeft() != left) {
                        count.setPadding(left, 0, right, 0)
                        count.setTextSize(((if (compact) 14 else 16)).toFloat())
                        count.setText((if (compact) java.lang.String.valueOf(tracks.size) else fullCount))
                    }
                }
                var countWidth: Int = (Math.ceil((count.getPaint().measureText(count.getText().toString())).toDouble())).toInt() + count.getPaddingLeft() + count.getPaddingRight()
                if (compactable) {
                    count.setVisibility((if (countWidth > countSpace) GONE else VISIBLE))
                    if (count.getVisibility() == GONE) {
                        countWidth = 0
                    }
                }
                val available: Int = width - countWidth - dp((48 * 3).toFloat())
                val wideShuffle: Int = dp((22 + 6 + 20).toFloat()) + (Math.ceil((shuffleText.getPaint().measureText("随机播放")).toDouble())).toInt()
                val fullLabel: Boolean = !selecting && available >= Math.max(dp(48f), wideShuffle) + minTitle
                shuffleText.setVisibility((if (fullLabel) VISIBLE else GONE))
                val titleLimit: Int = Math.max(0, Math.min(width / 3, available - ((if (fullLabel) Math.max(dp(48f), wideShuffle) else dp(48f)))))
                if (title.getMaxWidth() != titleLimit) {
                    title.setMaxWidth(titleLimit)
                }
                super.onMeasure(widthSpec, heightSpec)
            }
        }
        tools.setBaselineAligned(false)
        tools.setGravity(Gravity.CENTER_VERTICAL)
        tools.setMinimumHeight(dp(52f))
        if (selecting) {
            val selectionScroll = HorizontalScrollView(this)
            selectionScroll.setFillViewport(true)
            selectionScroll.setHorizontalScrollBarEnabled(false)
            content!!.addView(selectionScroll, -1, -2)
            selectionScroll.addView(tools, -2, -2)
        } else {
            content!!.addView(tools)
        }
        tools.addView(names, -2, -2)
        val shuffle: LinearLayout = row()
        shuffle.setGravity(Gravity.CENTER)
        val pill: android.graphics.drawable.GradientDrawable = shape(SOFT, 15)
        pill.setStroke(dp(1f), (if (dark) 0xff50646e.toInt() else 0xffc4d1d7.toInt()))
        shuffle.setBackground(android.graphics.drawable.InsetDrawable(pill, 0, dp(5f), 0, dp(5f)))
        pad(shuffle, 10, 0)
        shuffle.setContentDescription("随机播放")
        shuffle.setFocusable(true)
        shuffle.setMinimumWidth(dp(48f))
        val symbol = ImageView(this)
        symbol.setImageDrawable(Glyph("shuffle", INK))
        shuffle.addView(symbol, dp(22f), dp(22f))
        shuffle.addView(shuffleText)
        shuffle.setOnClickListener({ v -> shuffleTracks(tracks) })
        shuffle.setEnabled(libraryReady && ((if (selecting) selectedCount > 0 else !tracks.isEmpty())))
        shuffle.setAlpha((if (shuffle.isEnabled()) 1f else 0.35f))
        tools.addView(shuffle, -2, dp(48f))
        fill(tools, Space(this))
        if (selecting) {
            action(tools, "全选", {
                for (t in tracks) {
                    chosen.add(trackKey(t))
                }
                render()
            })
            val start: TextView = action(tools, "播放所选", {
                val result: ArrayList<Track> = selectedTracks(tracks)
                if (deck != null && !result.isEmpty()) {
                    selecting = false
                    chosen.clear()
                    deck!!.replace(result, 0)
                    go("播放")
                }
            })
            start.setEnabled(selectedCount > 0)
            start.setAlpha((if (start.isEnabled()) 1f else 0.35f))
            action(tools, "取消", {
                selecting = false
                chosen.clear()
                render()
            })
        } else {
            pad(icon(tools, "search", (if (online) "搜索服务器歌曲" else "搜索本地曲库"), INK, { askSearch(online) }), 13, 13)
            pad(icon(tools, "sort", "排序", INK, this::sortMenu), 13, 13)
            pad(icon(tools, "select", "多选歌曲", INK, {
                selecting = true
                render()
            }), 13, 13)
        }
    }
    private var sortedSongs: ArrayList<Track>? = null
    private var sortedBy: Int = -1
    private val sortedLetters: MutableMap<String, Int> = HashMap<String, Int>()

    private fun resetSongOrder() {
        sortedSongs = null
        sortedLetters.clear()
    }

    private fun orderedSongs(): ArrayList<Track> {
        val sort: Int = getPreferences(0).getInt("sort", 0)
        if (sortedSongs == null || sortedBy != sort || sortedSongs!!.size != local.size) {
            resetSongOrder()
            sortedBy = sort
            sortedSongs = ArrayList<Track>(local)
            sortTracks(sortedSongs!!)
        }
        return sortedSongs!!
    }

    private inner class FolderEntry {
        @JvmField val key: String
        @JvmField val name: String
        @JvmField val parent: String
        @JvmField val letter: String
        @JvmField var count: Int = 0
        @JvmField var latest: Long = 0L

        constructor(t: Track, key: String) {
            this.key = key
            var path: String = folderName(t)
            if (path.endsWith("/")) {
                path = path.substring(0, path.length - 1)
            }
            val split: Int = path.lastIndexOf('/')
            name = path.substring(split + 1)
            parent = folderRoot(t) + ((if (split < 0) "" else "/" + path.substring(0, split)))
            letter = initial(name)
        }
    }

    private fun folderSortMenu() {
        val choices: Array<String> = arrayOf("名称升序", "名称降序", "歌曲数量（多到少）", "最近修改（新到旧）")
        AlertDialog.Builder(this).setTitle("文件夹排序").setSingleChoiceItems(choices, getPreferences(0).getInt("folderSort", 0), { dialog, mode ->
            getPreferences(0).edit().putInt("folderSort", mode).apply()
            dialog.dismiss()
            render()
        }).show()
    }

    private fun showFolders(folders: Collection<Home.FolderEntry>) {
        val entries = ArrayList<Home.FolderEntry>(folders)
        val mode: Int = getPreferences(0).getInt("folderSort", 0)
        val collator: java.text.Collator = java.text.Collator.getInstance(Locale.CHINA)
        Collections.sort(entries, action33@ { a, b ->
            var cmp: Int = (if (mode == 2) Integer.compare(b.count, a.count) else (if (mode == 3) java.lang.Long.compare(b.latest, a.latest) else 0))
            if (cmp != 0) {
                return@action33 cmp
            }
            cmp = Integer.compare(INDEX.indexOf(a.letter), INDEX.indexOf(b.letter))
            if (cmp == 0) {
                cmp = collator.compare(a.name, b.name)
            }
            if (cmp == 0) {
                cmp = a.key.compareTo(b.key)
            }
            return@action33 (if (mode == 1) -cmp else cmp)
        })
        val positions: MutableMap<String, Int> = HashMap<String, Int>()
        for (i in 0 until entries.size) {
            val letter: String = entries.get(i).letter
            if (!positions.containsKey(letter)) {
                positions.put(letter, i)
            }
        }
        folderRows(entries, positions)
    }

    fun localPage() {
        if (libraryReady && category.equals("文件夹") && !group.isEmpty() && !group.contains("\n")) {
            val candidates = HashSet<String>()
            for (t in local) {
                if (t.get("folder").equals(group)) {
                    candidates.add(folderKey(t))
                }
            }
            group = (if (candidates.size == 1) candidates.iterator().next() else "")
        }
        val folderList: Boolean = category.equals("文件夹") && group.isEmpty()
        val all: Boolean = category.equals("歌曲") && query.isEmpty()
        val directories: MutableMap<String, Home.FolderEntry> = HashMap<String, Home.FolderEntry>()
        val matches: ArrayList<Track> = (if (all) orderedSongs() else ArrayList<Track>())
        var heading: String = category
        val filter: String = query.lowercase(Locale.ROOT)
        if (!all) {
            for (t in local) {
                if (filter.isNotEmpty() && !(t.title() + detail(t) + t.get("file")).lowercase(Locale.ROOT).contains(filter)) {
                    continue
                }
                if (folderList) {
                    val key: String = folderKey(t)
                    var entry: Home.FolderEntry? = directories.get(key)
                    if (entry == null) {
                        entry = FolderEntry(t, key)
                        directories.put(key, entry)
                    }
                    entry.count++
                    entry.latest = Math.max(entry.latest, t.data.optLong("mtime"))
                } else if (category.equals("歌曲") || folderKey(t).equals(group)) {
                    matches.add(t)
                }
            }
        }
        if (group.isNotEmpty()) {
            for (t in local) {
                if (folderKey(t).equals(group)) {
                    heading = folderName(t)
                    break
                }
            }
        }
        if (folderList) {
            val h: LinearLayout = header(heading)
            icon(h, "search", "搜索本地曲库", INK, { askSearch(false) })
            icon(h, "sort", "文件夹排序", INK, this::folderSortMenu)
            syncSelectionScope()
            content!!.addView(label((directories.size).toString() + " 个文件夹", 12, MUTED))
        } else {
            if (!all) {
                sortTracks(matches)
            }
            songTools(heading, matches, false)
            if (group.isNotEmpty()) {
                action(content!!, "全部文件夹", {
                    group = ""
                    render()
                })
            }
        }
        if (libraryProblem.isNotEmpty()) {
            content!!.addView(label(libraryProblem, 13, ACCENT))
        }
        if (query.isNotEmpty()) {
            action(content!!, "清除搜索 · " + query, {
                query = ""
                render()
            })
        }
        if (folderList) {
            showFolders(directories.values)
        } else {
            songs(matches)
        }
        if (local.isEmpty() && !scanning && libraryReady) {
            action(content!!, "选择音乐文件夹", this::pick)
        }
    }

    fun interface Hit {

        fun at(i: Int)
    }
    @JvmField var selecting: Boolean = false
    @JvmField val waitingCovers: MutableMap<String, MutableSet<ImageView>> = HashMap<String, MutableSet<ImageView>>()
    @JvmField val retryCoverAfter = android.util.LruCache<String, Long>(1024)
    @JvmField val chosen = HashSet<String>()
    @JvmField val covers: android.util.LruCache<String, Bitmap> = object : android.util.LruCache<String, Bitmap>(4 * 1024 * 1024) {

        override fun sizeOf(key: String, b: Bitmap): Int {
            return b.getByteCount()
        }
    }

    fun sortMenu() {
        AlertDialog.Builder(this).setTitle("歌曲排序").setSingleChoiceItems(((if (page.equals("服务器")) arrayOf("歌曲名称", "歌手", "专辑") else arrayOf("歌曲名称", "歌手", "专辑", "文件名", "最近修改"))), getPreferences(0).getInt((if (page.equals("服务器")) "serverSort" else "sort"), 0), { d, n ->
            getPreferences(0).edit().putInt((if (page.equals("服务器")) "serverSort" else "sort"), n).apply()
            d.dismiss()
            render()
        }).show()
    }

    fun sortTracks(tracks: List<Track>) {
        val sort: Int = getPreferences(0).getInt((if (page.equals("服务器")) "serverSort" else "sort"), 0)
        val collator: java.text.Collator = java.text.Collator.getInstance(Locale.CHINA)
        if (sort == 4) {
            Collections.sort(tracks, { a, b -> java.lang.Long.compare(b.data.optLong("mtime"), a.data.optLong("mtime")) })
            return
        }
        val key: String = arrayOf("title", "artist", "album", "file")[sort]
        val ranks: MutableMap<String, Int> = HashMap<String, Int>()
        for (track in tracks) {
            val value: String = track.get(key)
            if (!ranks.containsKey(value)) {
                ranks.put(value, indexRank(value))
            }
        }
        Collections.sort(tracks, action40@ { a, b ->
            val left: String = a.get(key)
            val right: String = b.get(key)
            var result: Int = Integer.compare(ranks.getValue(left), ranks.getValue(right))
            if (result == 0) {
                result = collator.compare(left, right)
            }
            return@action40 (if (result != 0) result else collator.compare(a.title(), b.title()))
        })
    }

    fun thumbnail(view: ImageView, track: Track?) {
        val key: String = (if (track == null) "" else (if (track.remote()) track.get("server") + "\n" + track.get("cover") else track.mediaKey()))
        if (!key.equals(view.getTag())) {
            view.setTag(key)
            pad(view, 10, 10)
            view.setImageDrawable(Glyph("recordSmall", brand))
        }
        if (track == null || (track.remote() && track.get("cover").isEmpty())) {
            return
        }
        val cached: Bitmap? = covers.get(key)
        if (cached != null) {
            if (!(view.getDrawable() is android.graphics.drawable.BitmapDrawable) || ((view.getDrawable() as android.graphics.drawable.BitmapDrawable)).getBitmap() !== cached) {
                pad(view, 0, 0)
                view.setImageBitmap(cached)
            }
            return
        }
        val retry: Long? = retryCoverAfter.get(key)
        if (retry != null && android.os.SystemClock.elapsedRealtime() < retry) {
            return
        }
        var listeners: MutableSet<ImageView>? = waitingCovers.get(key)
        if (listeners != null) {
            listeners.add(view)
            return
        }
        listeners = Collections.newSetFromMap(WeakHashMap<ImageView, Boolean>())
        listeners!!.add(view)
        waitingCovers.put(key, listeners)
        io.execute({
            var bitmap: Bitmap? = null
            try {
                bitmap = CoverArt.read(this, track, 128)
            } catch (ignored: Exception) {
            }
            val result: Bitmap? = bitmap
            ui(action42@ {
                val targets: MutableSet<ImageView> = waitingCovers.remove(key) ?: return@action42
                if (result == null) {
                    retryCoverAfter.put(key, android.os.SystemClock.elapsedRealtime() + 60000)
                    return@action42
                }
                covers.put(key, result)
                for (target in targets) {
                    if (key.equals(target.getTag())) {
                        pad(target, 0, 0)
                        target.setImageBitmap(result)
                    }
                }
            })
        })
    }
    @JvmField val listPositions: MutableMap<String, IntArray> = HashMap<String, IntArray>()
    private var songList: ListView? = null
    private var markedTrack: Track? = null
    private var markedState: Int = 0
    private var locateButton: View? = null
    private var songEntries: List<Track>? = null

    private inner class SongRow : LinearLayout {
        @JvmField val marker: ImageView
        @JvmField val cover: ImageView
        @JvmField val title: TextView
        @JvmField val format: TextView
        @JvmField val artist: TextView
        @JvmField var track: Track? = null
        @JvmField var state: Int = -1
        @JvmField var tint: android.animation.ValueAnimator? = null

        constructor() : super(this@Home) {
            setGravity(Gravity.CENTER_VERTICAL)
            pad(this, 8, 7)
            setMinimumHeight(dp(72f))
            setDescendantFocusability(FOCUS_BLOCK_DESCENDANTS)
            marker = ImageView(this@Home)
            cover = ImageView(this@Home)
            cover.setScaleType(ImageView.ScaleType.CENTER_CROP)
            cover.setBackground(shape(SOFT, 5))
            val text: LinearLayout = col()
            if (portrait()) {
                val tile = FrameLayout(this@Home)
                tile.addView(cover, -1, -1)
                marker.setBackground(shape(surface, 10))
                pad(marker, 3, 3)
                tile.addView(marker, FrameLayout.LayoutParams(dp(20f), dp(20f), (Gravity.BOTTOM or Gravity.END)))
                addView(tile, dp(48f), dp(48f))
                text.setPadding(dp(10f), 0, dp(6f), 0)
            } else {
                val mark = LinearLayout.LayoutParams(dp(18f), dp(18f))
                mark.leftMargin = dp(3f)
                mark.rightMargin = dp(7f)
                addView(marker, mark)
                addView(cover, dp(48f), dp(48f))
                pad(text, 12, 0)
            }
            fill(this, text)
            title = label("", 16, INK)
            title.setSingleLine()
            title.setEllipsize(TextUtils.TruncateAt.END)
            text.addView(title)
            val tags: LinearLayout = row()
            text.addView(tags)
            format = label("", 10, ACCENT)
            pad(format, 5, 0)
            format.setBackground(shape(SOFT, 4))
            tags.addView(format)
            artist = label("", 12, MUTED)
            artist.setSingleLine()
            artist.setEllipsize(TextUtils.TruncateAt.END)
            val meta = LinearLayout.LayoutParams(-2, -2)
            meta.leftMargin = dp(8f)
            tags.addView(artist, meta)
            icon(this, "addNext", "下一首播放", ACCENT, {
                if (deck != null) {
                    track?.let { deck?.insert(it) }
                    toast("已加入下一首")
                }
            })
        }

        fun bind(entry: Track) {
            if (track !== entry) {
                cancelTint()
                state = -1
            }
            track = entry
            thumbnail(cover, track)
            title.setText(((if (selecting) ((if (chosen.contains(trackKey(track!!))) "☑  " else "☐  ")) else "")) + track!!.title())
            val file: String = track!!.get("file")
            val dot: Int = file.lastIndexOf('.')
            val suffix: String = ((if (dot >= 0) file.substring(dot + 1) else track!!.get("format"))).uppercase(Locale.ROOT)
            format.setText(suffix)
            format.setVisibility((if (suffix.isEmpty()) GONE else VISIBLE))
            artist.setText(detail(track!!))
            updateMarker()
        }

        fun updateMarker() {
            val next: Int = (if (same(track, markedTrack)) markedState else UNMARKED)
            if (next == state) {
                return
            }
            val fade: Boolean = state == UNMARKED && next != UNMARKED && uiActive && isShown()
            cancelTint()
            state = next
            if (fade) {
                val bg: android.graphics.drawable.GradientDrawable = shape(PAPER, 10)
                setBackground(bg)
                tint = android.animation.ValueAnimator.ofArgb(PAPER, selection)
                tint!!.setDuration(100L)
                tint!!.addUpdateListener({ a -> bg.setColor((a.animatedValue as Int)) })
                tint!!.start()
            } else {
                setBackground((if (state == UNMARKED) null else shape(selection, 10)))
            }
            marker.setVisibility((if (state == UNMARKED) INVISIBLE else VISIBLE))
            if (state == UNMARKED) {
                marker.setContentDescription(null)
                return
            }
            marker.setImageDrawable(Glyph((if (state == PAUSED) "pause" else "levels"), (if (state == WAITING) MUTED else playerAccent)))
            marker.setContentDescription((if (state == PLAYING) "正在播放" else (if (state == PAUSED) "当前曲目，已暂停" else "当前曲目，等待播放")))
        }

        private fun cancelTint() {
            if (tint != null) {
                tint!!.cancel()
                tint = null
            }
        }

        override fun onDetachedFromWindow() {
            if (tint != null) {
                tint!!.end()
            }
            cancelTint()
            super.onDetachedFromWindow()
        }
    }

    private fun currentTrackIndex(entries: List<Track>?): Int {
        val cur: Track? = (if (deck == null) null else deck!!.current())
        if (cur == null || entries == null) {
            return -1
        }
        for (i in 0 until entries.size) {
            if (same(entries.get(i), cur)) {
                return i
            }
        }
        return -1
    }

    private fun updateLocateButton() {
        if (locateButton == null || songList == null || songEntries == null) {
            return
        }
        val pos: Int = currentTrackIndex(songEntries)
        if (pos < 0) {
            locateButton!!.setVisibility(View.GONE)
            return
        }
        val first: Int = songList!!.getFirstVisiblePosition()
        val last: Int = songList!!.getLastVisiblePosition()
        val visible: Boolean = songList!!.getChildCount() > 0 && pos >= first && pos <= last
        locateButton!!.setVisibility((if (visible) View.GONE else View.VISIBLE))
    }

    private fun updateSongMarkers(current: Track?) {
        if (songList == null) {
            return
        }
        updateLocateButton()
        var state: Int = UNMARKED
        if (current != null) {
            state = (if (deck!!.playing()) PLAYING else (if (deck!!.want) WAITING else PAUSED))
        }
        if (state == markedState && (current === markedTrack || same(current, markedTrack))) {
            return
        }
        markedState = state
        markedTrack = current
        for (i in 0 until songList!!.getChildCount()) {;
            ((songList!!.getChildAt(i) as Home.SongRow)).updateMarker()
        }
    }

    fun songs(list: List<Track>) {
        val entries = ArrayList<Track>(list)
        songEntries = entries
        val indexed = FrameLayout(this)
        fill(content!!, indexed)
        if (portrait()) {
            val margins: LinearLayout.LayoutParams = (indexed.getLayoutParams() as LinearLayout.LayoutParams)
            content!!.setClipToPadding(false)
            margins.leftMargin = -dp(8f)
        margins.rightMargin = margins.leftMargin
        }
        val area: LinearLayout = row()
        indexed.addView(area, FrameLayout.LayoutParams(-1, -1))
        val lv = ListView(this)
        lv.setDivider(android.graphics.drawable.ColorDrawable(PAPER))
        lv.setDividerHeight(dp(6f))
        area.addView(lv, LinearLayout.LayoutParams(0, -1, 1f))
        songList = lv
        lv.setAdapter(object : BaseAdapter() {

            override fun getCount(): Int {
                return entries.size
            }

            override fun getItem(i: Int): Any {
                return entries.get(i)
            }

            override fun getItemId(i: Int): Long {
                return i.toLong()
            }

            override fun getView(i: Int, reused: View?, parent: ViewGroup): View {
                val r: Home.SongRow = (if (reused == null) SongRow() else (reused as Home.SongRow))
                r.bind(entries.get(i))
                return r
            }
        })
        lv.setOnItemClickListener(action45@ { parent, v, i, id ->
            val t: Track = entries.get(i)
            if (selecting) {
                if (!chosen.remove(trackKey(t))) {
                    chosen.add(trackKey(t))
                }
                render()
                return@action45
            }
            if (deck != null) {
                deck!!.replace(entries, i)
            }
        })
        val positionKey: String = page + "|" + category + "|" + group + "|" + query + "|" + serverSearch + "|" + getPreferences(0).getInt((if (page.equals("服务器")) "serverSort" else "sort"), 0)
        val savedPosition: IntArray? = listPositions.get(positionKey)
        if (savedPosition != null) {
            lv.setSelectionFromTop((if (savedPosition[0] < entries.size) savedPosition[0] else 0), (if (savedPosition[0] < entries.size) savedPosition[1] else 0))
        }
        lv.setOnScrollListener(object : AbsListView.OnScrollListener {

            override fun onScrollStateChanged(v: AbsListView, state: Int) {
            }

            override fun onScroll(v: AbsListView, first: Int, count: Int, total: Int) {
                if (v.getChildCount() > 0) {
                    if (listPositions.size > 64) {
                        listPositions.clear()
                    }
                    listPositions.put(positionKey, intArrayOf(first, v.getChildAt(0).getTop()))
                    scheduleUiSave()
                }
                updateLocateButton()
            }
        })
        lv.setOnItemLongClickListener(action46@ { p, v, i, id ->
            trackMenu(entries.get(i))
            return@action46 true
        })
        val locate = ImageView(this)
        locate.setImageDrawable(Glyph("levels", playerAccent))
        locate.setBackground(shape(surface, 22))
        locate.setElevation((dp(4f)).toFloat())
        pad(locate, 11, 11)
        locate.setContentDescription("定位当前播放")
        locate.setFocusable(true)
        locate.setVisibility(View.GONE)
        locate.setOnClickListener({ v ->
            val pos: Int = currentTrackIndex(entries)
            if (pos >= 0) {
                lv.setSelectionFromTop(pos, Math.max(0, lv.getHeight() / 3))
                updateLocateButton()
            }
        })
        val locateParams = FrameLayout.LayoutParams(dp(44f), dp(44f), (Gravity.BOTTOM or Gravity.RIGHT))
        locateParams.rightMargin = dp(52f)
        locateParams.bottomMargin = dp(14f)
        indexed.addView(locate, locateParams)
        locateButton = locate
        updateLocateButton()
        if (page.equals("本地") || page.equals("服务器")) {
            val sort: Int = getPreferences(0).getInt((if (page.equals("服务器")) "serverSort" else "sort"), 0)
            val indexField: String = arrayOf("title", "artist", "album", "file", "title")[sort]
            val positions: MutableMap<String, Int> = (if (list === sortedSongs) sortedLetters else HashMap<String, Int>())
            addIndex(indexed, area, lv, "歌曲", { letter -> letterPosition(entries, indexField, letter, positions) })
        }
    }

    private fun interface IndexLookup {

        fun position(letter: String): Int
    }

    private fun addIndex(indexed: FrameLayout, area: LinearLayout, lv: ListView, kind: String, lookup: Home.IndexLookup) {
        val bubble: TextView = label("", 32, ACCENT)
        bubble.setGravity(Gravity.CENTER)
        bubble.setBackground(shape(surface, 28))
        bubble.setElevation((dp(6f)).toFloat())
        bubble.setVisibility(View.GONE)
        bubble.setContentDescription("当前索引提示")
        val bubbleParams = FrameLayout.LayoutParams(dp(56f), dp(56f), (Gravity.TOP or Gravity.RIGHT))
        bubbleParams.rightMargin = dp(40f)
        indexed.addView(bubble, bubbleParams)
        val phone: Boolean = portrait()
        val alphabet: View = object : View(this) {
            @JvmField val pen = Paint(1)

            override fun onDraw(canvas: Canvas) {
                val step: Float = getHeight() / (INDEX.length).toFloat()
                val x: Float = (getWidth() - dp(((if (phone) ((if ("歌曲".equals(kind)) 19 else 11)) else 7)).toFloat())).toFloat()
                pen.setTextAlign(android.graphics.Paint.Align.CENTER)
                pen.setTextSize(Math.min((dp(((if (phone) 11 else 10)).toFloat())).toFloat(), step * 0.76f))
                val baseline: Float = (pen.ascent() + pen.descent()) / 2
                val active: Int = (if (getTag() == null) -1 else INDEX.indexOf(getTag()!!.toString()))
                for (i in 0 until INDEX.length) {
                    val selected: Boolean = i == active
                    val y: Float = step * (i + 0.5f)
                    if (selected) {
                        pen.setColor(playerAccent)
                        canvas.drawCircle(x, y, Math.min((dp(10f)).toFloat(), step * 0.55f), pen)
                    }
                    pen.setColor((if (selected) onAccent else MUTED))
                    pen.setFakeBoldText(selected)
                    canvas.drawText(INDEX, i, i + 1, x, y - baseline, pen)
                }
            }
        }
        alphabet.setContentDescription(kind + "首字母索引")
        alphabet.setFocusable(true)
        alphabet.setOnKeyListener(action49@ { v, key, event ->
            if (key == KeyEvent.KEYCODE_DPAD_UP || key == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (event.getAction() == KeyEvent.ACTION_DOWN) {
                    var n: Int = (if (v.getTag() == null) 0 else INDEX.indexOf(v.getTag()!!.toString()))
                    n = Math.max(0, Math.min(INDEX.length - 1, n + ((if (key == KeyEvent.KEYCODE_DPAD_DOWN) 1 else -1))))
                    v.setTag(INDEX.substring(n, n + 1))
                    v.invalidate()
                }
                return@action49 true
            }
            if (key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER) {
                if (event.getAction() == KeyEvent.ACTION_UP) {
                    val letter: String = (if (v.getTag() == null) "0" else v.getTag()!!.toString())
                    val pos: Int = lookup.position(letter)
                    if (pos >= 0) {
                        lv.requestFocus()
                        lv.setSelection(pos)
                    } else {
                        toast("该字母下没有" + kind)
                    }
                }
                return@action49 true
            }
            return@action49 false
        })
        area.addView(alphabet, LinearLayout.LayoutParams(dp(48f), -1))
        alphabet.setOnTouchListener(action50@ { v, event ->
            val action: Int = event.getActionMasked()
            if (action == MotionEvent.ACTION_DOWN) {
                bubble.animate().cancel()
                bubble.setAlpha(1f)
                bubble.setVisibility(View.VISIBLE)
                v.getParent().requestDisallowInterceptTouchEvent(true)
            }
            if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE) {
                val letter: Int = Math.min(INDEX.length - 1, Math.max(0, ((event.getY() * INDEX.length / Math.max(1, v.getHeight()))).toInt()))
                val key: String = INDEX.substring(letter, letter + 1)
                if (action == MotionEvent.ACTION_DOWN || !key.equals(v.getTag())) {
                    v.setTag(key)
                    v.invalidate()
                    bubble.setText(key)
                    val pos: Int = lookup.position(key)
                    if (pos >= 0) {
                        lv.setSelection(pos)
                    }
                }
                bubble.setTranslationY(Math.max(0f, Math.min((indexed.getHeight() - dp(56f)).toFloat(), event.getY() - dp(28f))))
                return@action50 true
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                bubble.animate().alpha(0f).setDuration(100L).withEndAction({ bubble.setVisibility(View.GONE) }).start()
                v.setTag(null)
                v.invalidate()
                v.getParent().requestDisallowInterceptTouchEvent(false)
                if (action == MotionEvent.ACTION_UP) {
                    v.performClick()
                }
                return@action50 true
            }
            return@action50 false
        })
    }

    private fun folderRows(entries: List<Home.FolderEntry>, positions: MutableMap<String, Int>) {
        val indexed = FrameLayout(this)
        fill(content!!, indexed)
        val area: LinearLayout = row()
        indexed.addView(area, FrameLayout.LayoutParams(-1, -1))
        val lv = ListView(this)
        lv.setDivider(android.graphics.drawable.ColorDrawable(PAPER))
        lv.setDividerHeight(dp(6f))
        area.addView(lv, LinearLayout.LayoutParams(0, -1, 1f))
        if (entries.isNotEmpty()) {
            addIndex(indexed, area, lv, "文件夹", { letter -> (if (positions.containsKey(letter)) positions.getValue(letter) else -1) })
        }
        val click: Home.Hit = Home.Hit { i ->
            group = entries.get(i).key
            render()
        }
        lv.setAdapter(object : BaseAdapter() {

            override fun getCount(): Int {
                return entries.size
            }

            override fun getItem(i: Int): Any {
                return entries.get(i).name
            }

            override fun getItemId(i: Int): Long {
                return i.toLong()
            }

            override fun getView(i: Int, reuse: View?, parent: ViewGroup): View {
                var r: LinearLayout? = (reuse as LinearLayout?)
                if (r == null) {
                    r = row()
                    pad(r, 0, 5)
                    r.setMinimumHeight(dp(72f))
                    val thumbnail = ImageView(this@Home)
                    thumbnail.setImageDrawable(Glyph("disc", brand))
                    thumbnail.setBackground(shape(SOFT, 5))
                    pad(thumbnail, 8, 8)
                    r.addView(thumbnail, LinearLayout.LayoutParams(dp(48f), dp(48f)))
                    val text: LinearLayout = col()
                    pad(text, 12, 0)
                    for (k in 0 until 2) {
                        val t: TextView = label("", (if (k == 0) 16 else 12), (if (k == 0) INK else MUTED))
                        t.setSingleLine()
                        t.setEllipsize(TextUtils.TruncateAt.END)
                        text.addView(t)
                    }
                    fill(r, text)
                    val more = ImageView(this@Home)
                    more.setImageDrawable(Glyph("chevron", MUTED))
                    pad(more, 12, 12)
                    r.addView(more, LinearLayout.LayoutParams(dp(42f), dp(44f)))
                }
                r.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS)
                val text: LinearLayout = (r.getChildAt(1) as LinearLayout)
                val entry: Home.FolderEntry = entries.get(i);
                ((text.getChildAt(0) as TextView)).setText(entry.name);
                ((text.getChildAt(1) as TextView)).setText((entry.count).toString() + " 首 · " + entry.parent)
                r.getChildAt(2).setOnClickListener({ v -> click.at(i) })
                return r
            }
        })
        lv.setOnItemClickListener({ p, v, i, id -> click.at(i) })
    }

    fun same(a: Track?, b: Track?): Boolean {
        return a != null && b != null && a.id().equals(b.id()) && a.get("server").equals(b.get("server"))
    }

    fun trackMenu(t: Track) {
        AlertDialog.Builder(this).setTitle(t.title()).setItems(arrayOf("下一首播放", "歌曲信息"), { d, n ->
            if (n == 0) {
                if (deck != null) {
                    deck!!.insert(t)
                    toast("已加入下一首")
                }
            } else {
                showTrackInfo(t)
            }
        }).show()
    }

    fun trackInfoText(t: Track): String {
        val sb = StringBuilder()
        sb.append("歌名：").append(t.title()).append("\n歌手：").append(t.get("artist")).append("\n专辑：").append(t.get("album")).append("\n来源：").append((if (t.remote()) "服务器曲库" else "本地音乐"))
        if (!t.remote()) {
            sb.append("\n文件：").append(t.get("file"))
        }
        if (deck != null && same(t, deck!!.current())) {
            val spec: String = deck!!.audioSpec()
            if (spec.isNotEmpty()) {
                sb.append("\n规格：").append(spec)
            }
            if (getSharedPreferences("deck", 0).getBoolean("replayGain", false)) {
                sb.append("\nReplayGain：").append(String.format(Locale.ROOT, "%.2f dB", deck!!.appliedGainDb))
            }
        }
        return sb.toString()
    }

    fun showTrackInfo(t: Track) {
        AlertDialog.Builder(this).setTitle("歌曲信息").setMessage(trackInfoText(t)).setPositiveButton("关闭", null).show()
    }
    @JvmField var queueOpen: Boolean = false
    @JvmField var queuePanel: Home.QueuePanel? = null
    private var playerControls: ScrollView? = null
    private var playerMode: ImageView? = null
    private var queueHint: TextView? = null

    fun toggleQueue() {
        if (deck == null || deck!!.current() == null) {
            toast("当前播放队列为空")
            return
        }
        queueOpen = !queueOpen
        displayQueue()
    }

    private fun displayQueue() {
        if (queuePanel == null) {
            queuePanel = QueuePanel()
            val parent: LinearLayout = (lyricScroll!!.getParent() as LinearLayout)
            parent.addView(queuePanel, LinearLayout.LayoutParams((lyricScroll!!.getLayoutParams() as LinearLayout.LayoutParams)))
        }
        if (portraitHeader != null) {
            portraitHeader!!.showCoverOnly(portraitHeader!!.requestedCover)
            playerControls!!.setVisibility((if (queueOpen) View.GONE else View.VISIBLE))
            portraitHeader!!.setOnClickListener((if (queueOpen) View.OnClickListener { v -> queuePanel!!.locate() } else null))
            portraitHeader!!.setClickable(queueOpen)
        }
        lyricScroll!!.setVisibility((if (queueOpen || (portraitHeader != null && portraitHeader!!.coverOnly)) View.GONE else View.VISIBLE))
        queuePanel!!.setVisibility((if (queueOpen) View.VISIBLE else View.GONE))
        queueHint!!.setVisibility((if (queueOpen) View.VISIBLE else View.INVISIBLE))
        if (queueOpen) {
            queuePanel!!.refresh(true)
        }
    }

    private fun swipeClose(target: View) {
        target.setOnTouchListener(object : View.OnTouchListener {
            @JvmField var x: Float = 0f
            @JvmField var y: Float = 0f

            override fun onTouch(v: View, e: MotionEvent): Boolean {
                if (!queueOpen) {
                    return false
                }
                if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
                    x = e.getRawX()
                    y = e.getRawY()
                }
                if (e.getActionMasked() == MotionEvent.ACTION_UP) {
                    val dy: Float = e.getRawY() - y
                    if (dy > dp(42f) && dy > Math.abs(e.getRawX() - x)) {
                        toggleQueue()
                    } else if (Math.abs(dy) < dp(8f)) {
                        v.performClick()
                    }
                }
                return true
            }
        })
    }

    inner class QueuePanel : LinearLayout {
        @JvmField val list = ListView(this@Home)
        @JvmField val count: TextView = label("", 13, MUTED)
        @JvmField val mode: TextView = label("", 14, INK)
        @JvmField val preview: TextView = label("", 13, MUTED)
        @JvmField val rows: BaseAdapter = object : BaseAdapter() {

            override fun getCount(): Int {
                return deck!!.order.size
            }

            override fun getItem(i: Int): Track {
                return deck!!.queue.get(deck!!.order.get(i))
            }

            override fun getItemId(i: Int): Long {
                return deck!!.order.get(i).toLong()
            }

            override fun getView(i: Int, old: View?, parent: ViewGroup): View {
                val item: LinearLayout = (if (old == null) row() else (old as LinearLayout))
                if (old == null) {
                    item.setGravity(Gravity.CENTER_VERTICAL)
                    item.setMinimumHeight(dp(56f))
                    val labels: LinearLayout = col()
                    pad(labels, 10, 5)
                    fill(item, labels)
                    for (k in 0 until 2) {
                        val line: TextView = label("", (if (k == 0) 16 else 13), (if (k == 0) INK else MUTED))
                        line.setSingleLine()
                        line.setEllipsize(TextUtils.TruncateAt.END)
                        labels.addView(line)
                    }
                    val minus: TextView = label("−", 23, MUTED)
                    minus.setGravity(Gravity.CENTER)
                    item.addView(minus, dp(48f), dp(48f))
                }
                val t: Track = getItem(i)
                val active: Boolean = deck!!.order.get(i) == deck!!.index
                val labels: LinearLayout = (item.getChildAt(0) as LinearLayout)
                val title: TextView = (labels.getChildAt(0) as TextView)
                title.setText(t.title())
                title.setTypeface(Typeface.DEFAULT, (if (active) Typeface.BOLD else Typeface.NORMAL));
                ((labels.getChildAt(1) as TextView)).setText(detail(t))
                item.setBackground((if (active) shape((if (dark) 0x338fe1b3 else 0x221d684c), 12) else null))
                val minus: View = item.getChildAt(1)
                minus.setContentDescription("移出队列 " + t.title())
                minus.setOnClickListener({ v ->
                    val pos: Int = list.getPositionForView(v)
                    if (pos >= 0 && pos < getCount() && getItem(pos) === t) {
                        deck!!.remove(deck!!.order.get(pos))
                    }
                })
                return item
            }
        }
        @JvmField var revision: String? = null
        @JvmField var current: Int = -1
        @JvmField var manualUntil: Long = 0L
        @JvmField var scrolling: Boolean = false

        constructor() : super(this@Home) {
            setOrientation(VERTICAL)
            pad(this, (if (portrait()) 14 else 10), 0)
            val head: LinearLayout = row()
            head.setGravity(Gravity.CENTER_VERTICAL)
            addView(head, -1, dp(48f))
            count.setSingleLine()
            count.setGravity(Gravity.CENTER_VERTICAL)
            pad(count, 6, 0)
            fill(head, count)
            val title: TextView = label("播放队列", 17, INK)
            title.setGravity(Gravity.CENTER)
            head.addView(title, -2, -1)
            swipeClose(title)
            val clear: TextView = label("清空", 14, MUTED)
            clear.setGravity((Gravity.END or Gravity.CENTER_VERTICAL))
            clear.setPadding(0, 0, dp(10f), 0)
            clear.setFocusable(true)
            head.addView(clear, LinearLayout.LayoutParams(0, -1, 1f))
            clear.setOnClickListener({ v -> AlertDialog.Builder(this@Home).setTitle("清空播放队列？").setMessage("将停止播放，曲库和音乐文件会保留。").setNegativeButton("取消", null).setPositiveButton("清空", { d, w ->
                deck!!.clearQueue()
                go(returnPage)
            }).show() })
            count.setOnClickListener({ v -> locate() })
            rule()
            fill(this, list)
            rule()
            list.setDivider(null)
            list.setAdapter(rows)
            list.setOnItemClickListener({ p, v, i, id ->
                manualUntil = 0L
                deck!!.select(deck!!.order.get(i))
            })
            list.setOnScrollListener(object : AbsListView.OnScrollListener {

                override fun onScrollStateChanged(v: AbsListView, state: Int) {
                    scrolling = state != AbsListView.OnScrollListener.SCROLL_STATE_IDLE
                    manualUntil = SystemClock.uptimeMillis() + 5000
                }

                override fun onScroll(v: AbsListView, first: Int, visible: Int, total: Int) {
                }
            })
            val foot: LinearLayout = row()
            foot.setGravity(Gravity.CENTER_VERTICAL)
            addView(foot, -1, dp(52f))
            mode.setGravity(Gravity.CENTER)
            mode.setBackground(shape((if (dark) 0x18ffffff else 0x12000000), 20))
            pad(mode, 12, 0)
            mode.setFocusable(true)
            mode.setCompoundDrawablePadding(dp(6f))
            mode.setOnClickListener({ v ->
                manualUntil = 0L
                deck!!.cycleMode()
            })
            foot.addView(mode, -2, dp(44f))
            preview.setSingleLine()
            preview.setEllipsize(TextUtils.TruncateAt.END)
            pad(preview, 8, 0)
            fill(foot, preview)
        }

        fun rule() {
            val line = View(this@Home)
            line.setBackgroundColor((if (dark) 0x22ffffff else 0x22000000))
            addView(line, -1, 1)
        }

        fun locate() {
            manualUntil = 0L
            list.setSelection(Math.max(0, deck!!.cursor() - ((if (list.getHeight() >= dp(230f)) 2 else 1))))
        }

        fun refresh(force: Boolean) {
            if (deck == null || deck!!.current() == null || !queueOpen) {
                return
            }
            if (!force && current == deck!!.index && deck!!.revision.equals(revision)) {
                return
            }
            val moved: Boolean = current != deck!!.index
            current = deck!!.index
            revision = deck!!.revision
            val pos: Int = deck!!.cursor()
            count.setText(((pos + 1)).toString() + " / " + deck!!.order.size)
            updateModeButton(playerMode!!)
            mode.setText(playerMode!!.getContentDescription())
            val glyph: android.graphics.drawable.Drawable = Glyph((if (deck!!.mode == 1) "shuffle" else (if (deck!!.mode == 2) "repeatOne" else "repeat")), INK)
            glyph.setBounds(0, 0, dp(18f), dp(18f))
            mode.setCompoundDrawables(glyph, null, null, null)
            preview.setText((if (pos + 1 == deck!!.order.size) "下一首 · " + deck!!.queue.get(deck!!.nextIndex()).title() else ""))
            rows.notifyDataSetChanged()
            if (force || (moved && !scrolling && SystemClock.uptimeMillis() >= manualUntil)) {
                locate()
            }
        }
    }

    fun pick() {
        try {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).putExtra("android.content.extra.SHOW_ADVANCED", true).putExtra("android.provider.extra.SHOW_ADVANCED", true).addFlags((Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)), 1)
        } catch (e: ActivityNotFoundException) {
            if (checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(android.Manifest.permission.READ_EXTERNAL_STORAGE), 90)
                toast("授权后请重新选择文件夹")
                return
            }
            FolderPicker.open(this)
        } catch (e: Exception) {
            toast("无法打开系统文件夹选择器")
        }
    }
    @JvmField var logsExpanded: Boolean = false

    fun settings() {
        val h: LinearLayout = header("设置与日志")
        action(h, "组件许可", {
            try {
                val notice = String(Library.bytes(getAssets().open("licenses/NOTICE.txt"), 32768), Charsets.UTF_8)
                AlertDialog.Builder(this).setTitle("组件许可 · BASS").setMessage(notice).setPositiveButton("关闭", null).show()
            } catch (ex: Exception) {
                toast("许可文件读取失败")
            }
        })
        val settingScroll = ScrollView(this)
        fill(content!!, settingScroll)
        val cards: LinearLayout = col()
        settingScroll.addView(cards)
        val modes: Array<String> = arrayOf("按时间自动", "固定明亮", "固定暗夜")
        val theme: TextView = action(cards, "外观主题  ·  " + modes[themeMode()], { AlertDialog.Builder(this).setTitle("外观主题").setSingleChoiceItems(modes, themeMode(), { dialog, index ->
            dialog.dismiss()
            saveThemeMode(index)
        }).show() })
        theme.setGravity(Gravity.CENTER_VERTICAL)
        theme.setMinHeight(dp(60f))
        theme.setTextSize(18f)
        theme.setBackground(shape(surface, 12))
        val sectionGap = Space(this)
        cards.addView(sectionGap, 1, dp(10f))
        val sound: LinearLayout = col()
        pad(sound, 12, 8)
        sound.setBackground(shape(surface, 12))
        cards.addView(sound, LinearLayout.LayoutParams(-1, -2))
        sound.addView(label("播放", 13, MUTED))
        val gain = Switch(this)
        gain.setText("ReplayGain · 单曲音量均衡")
        gain.setTextSize(18f)
        gain.setTextColor(INK)
        gain.setMinHeight(dp(60f))
        gain.setChecked(getSharedPreferences("deck", 0).getBoolean("replayGain", false))
        sound.addView(gain)
        gain.setOnCheckedChangeListener({ button, enabled ->
            getSharedPreferences("deck", 0).edit().putBoolean("replayGain", enabled).apply()
            if (deck != null) {
                deck!!.refreshGain()
            }
        })
        val ambient = Switch(this)
        ambient.setText("封面氛围底色")
        ambient.setTextSize(18f)
        ambient.setTextColor(INK)
        ambient.setMinHeight(dp(60f))
        ambient.setChecked(getSharedPreferences("deck", 0).getBoolean("ambientCover", true))
        sound.addView(ambient)
        ambient.setOnCheckedChangeListener({ button, enabled -> getSharedPreferences("deck", 0).edit().putBoolean("ambientCover", enabled).apply() })
        val capsule = Switch(this)
        capsule.setText("悬浮播放胶囊")
        capsule.setTextSize(18f)
        capsule.setTextColor(INK)
        capsule.setMinHeight(dp(60f))
        sound.addView(capsule)
        capsule.setChecked(Settings.canDrawOverlays(this) && getSharedPreferences("deck", 0).getBoolean(PlaybackCapsule.ENABLED, false))
        capsule.setOnClickListener(action73@ { v ->
            if (!capsule.isChecked() || Settings.canDrawOverlays(this)) {
                saveCapsule(capsule.isChecked())
                return@action73
            }
            capsule.setChecked(false)
            saveCapsule(false)
            val permission = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName()))
            try {
                startActivityForResult(permission, CAPSULE_PERMISSION)
            } catch (e: ActivityNotFoundException) {
                Journal.event(this, "无法打开悬浮窗授权 · " + e.javaClass.simpleName)
                toast("车机未提供悬浮窗授权页面")
            } catch (e: SecurityException) {
                Journal.event(this, "无法打开悬浮窗授权 · " + e.javaClass.simpleName)
                toast("车机未提供悬浮窗授权页面")
            }
        })
        val gap = Space(this)
        cards.addView(gap, LinearLayout.LayoutParams(1, dp(12f)))
        val logTools: LinearLayout = row()
        logTools.setBackground(shape(surface, 12))
        cards.addView(logTools)
        logTools.setMinimumHeight(dp(60f))
        val title: TextView = label("运行日志", 18, INK)
        pad(title, 12, 0)
        fill(logTools, title)
        title.setOnLongClickListener(action74@ { v ->
            queueStrategyDialog()
            return@action74 true
        })
        action(logTools, (if (logsExpanded) "收起" else "查看"), {
            logsExpanded = !logsExpanded
            render()
        })
        if (logsExpanded) {
            action(logTools, "刷新", this::render)
        }
        action(logTools, "导出日志", this::pickLogDestination)
        if (!logsExpanded) {
            return
        }
        val scroll: ScrollView = settingScroll
        val preview: TextView = label("读取中…", 14, INK)
        pad(preview, 6, 8)
        preview.setTextIsSelectable(true)
        cards.addView(preview)
        Journal.read(this, { text, ok -> ui(action77@ {
            if (!preview.isAttachedToWindow()) {
                return@action77
            }
            if (!ok) {
                preview.setText("日志读取失败，请重试")
                return@action77
            }
            var start: Int = text.length
            var remaining = 120
            while (start > 0 && remaining-- > 0) {
                start = text.lastIndexOf('\n', start - 2) + 1
            }
            preview.setText(text.substring(start))
            scroll.post({ scroll.fullScroll(View.FOCUS_DOWN) })
        }) })
    }

    // Persist the next service choice without changing the running service.
    private fun queueStrategyDialog() {
        val prefs: SharedPreferences = getSharedPreferences("deck", MODE_PRIVATE)
        val modes = arrayOf(QueueStrategy.RUST, QueueStrategy.COMPARE)
        val labels = Array(modes.size) { QueueStrategy.label(modes[it]) }
        val configured: String = QueueStrategy.configured(prefs)
        var selected: Int = 0
        for (i in 0 until modes.size) {
            if (configured.equals(modes[i])) {
                selected = i
            }
        }
        AlertDialog.Builder(this).setTitle("队列策略 · 下次播放服务启动时生效").setSingleChoiceItems(labels, selected, null).setNegativeButton("取消", null).setPositiveButton("保存", action79@ { dialog, button ->
            val which: Int = ((dialog as AlertDialog)).getListView().getCheckedItemPosition()
            if (which < 0 || which >= modes.size) {
                return@action79
            }
            prefs.edit().putString(QueueStrategy.KEY, modes[which]).apply()
            toast("已保存，下次播放服务启动时生效")
        }).show()
    }

    fun pickLogDestination() {
        val stamp: String = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val picker = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("text/plain").putExtra(Intent.EXTRA_TITLE, "轻椒音乐-运行日志-" + stamp + ".txt").putExtra("android.content.extra.SHOW_ADVANCED", true)
        try {
            startActivityForResult(picker, EXPORT_LOG)
        } catch (e: ActivityNotFoundException) {
            toast("车机缺少可保存文件的系统文件选择器")
        }
    }

    fun exportLog(destination: android.net.Uri) {
        Journal.read(this, { text, ok -> ui(action82@ {
            if (!ok) {
                toast("无法读取日志")
                return@action82
            }
            io.execute(action83@ {
                try {
                    SourceAccess.writeLog(this, destination, text.toByteArray(Charsets.UTF_8))
                } catch (e: Exception) {
                    Journal.event(this, "导出失败 · " + e.javaClass.simpleName)
                    ui({ toast("写入失败，请检查目标目录后重试") })
                    return@action83
                }
                Journal.event(this, "日志已导出")
                ui({
                    toast("日志已保存到所选位置")
                    if ("设置".equals(page)) {
                        render()
                    }
                })
            })
        }) })
    }

    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        super.onActivityResult(code, result, data)
        if (code == CAPSULE_PERMISSION) {
            val allowed: Boolean = Settings.canDrawOverlays(this)
            saveCapsule(allowed)
            if (!allowed) {
                toast("授权在其他应用上层显示后即可开启")
            }
            if ("设置".equals(page)) {
                render()
            }
            return
        }
        if (code == EXPORT_LOG) {
            if (result == RESULT_OK && data != null && data.getData() != null) {
                exportLog(data.data!!)
            }
            return
        }
        if (code == 1 && result == RESULT_OK && data != null && data.getData() != null) {
            scan(data.data!!, true)
        }
    }

    private fun saveCapsule(enabled: Boolean) {
        getSharedPreferences("deck", 0).edit().putBoolean(PlaybackCapsule.ENABLED, enabled).apply()
        if (deck != null) {
            deck!!.refreshCapsule()
        }
    }

    fun folders(): MutableSet<String> {
        val saved: MutableSet<String>? = getPreferences(0).getStringSet("folders", null)
        if (saved != null) {
            return TreeSet<String>(saved)
        }
        val result: MutableSet<String> = TreeSet<String>()
        val old: String = getPreferences(0).getString("tree", "").orEmpty()
        if (old.isNotEmpty()) {
            result.add(old)
        }
        return result
    }
    private var checkedGrantRevision: String? = null

    private fun removedGrants(): MutableSet<String> {
        return HashSet<String>(getPreferences(0).getStringSet(REMOVED_GRANTS, null).orEmpty())
    }

    fun saveFolders(dirs: MutableSet<String>) {
        val pending: MutableSet<String> = removedGrants()
        pending.removeAll(dirs)
        getPreferences(0).edit().putStringSet("folders", HashSet<String>(dirs)).putStringSet(REMOVED_GRANTS, pending).apply()
    }

    private fun releaseUnusedFolderGrants() {
        if (closingLibrary || scanning || !libraryReady || !libraryProblem.isEmpty() || deck == null || !deck!!.restored || Objects.equals(checkedGrantRevision, deck!!.revision)) {
            return
        }
        checkedGrantRevision = deck!!.revision
        val unused: MutableSet<String> = removedGrants()
        val it: MutableIterator<String> = unused.iterator()
        while (it.hasNext()) {
            val dir: String = it.next()
            if (referencesFolder(deck!!.queue, dir) || referencesFolder(local, dir)) {
                it.remove()
            }
        }
        if (unused.isEmpty()) {
            return
        }
        io.execute(action86@ {
            synchronized(scanLock) {
                if (closingLibrary || Thread.currentThread().isInterrupted()) {
                    return@action86
                }
                val pending: MutableSet<String> = removedGrants()
                unused.retainAll(pending)
                unused.removeAll(folders())
                if (unused.isEmpty()) {
                    return@action86
                }
                try {
                    val resolver: ContentResolver = getContentResolver()
                    for (grant in ArrayList<UriPermission>(resolver.getPersistedUriPermissions())) {
                        if (grant.isReadPermission() && unused.contains(grant.getUri().toString())) {
                            resolver.releasePersistableUriPermission(grant.getUri(), Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            Journal.event(this, "已释放移除目录的持久读取授权")
                        }
                    }
                    pending.removeAll(unused)
                    getPreferences(0).edit().putStringSet(REMOVED_GRANTS, pending).apply()
                } catch (e: RuntimeException) {
                    Journal.event(this, "目录读取授权释放待重试 · " + e.javaClass.simpleName)
                }
            }
        })
    }

    private fun referencesFolder(tracks: List<Track>, dir: String): Boolean {
        for (track in tracks) {
            if (belongs(track, dir)) {
                return true
            }
        }
        return false
    }

    fun folderPage() {
        val h: LinearLayout = header("扫描音乐")
        action(h, (if (scanning) "扫描中" else "添加文件夹"), {
            if (!scanning) {
                pick()
            }
        })
        val scroll = ScrollView(this)
        fill(content!!, scroll)
        val rows: LinearLayout = col()
        scroll.addView(rows)
        if (folders().isEmpty()) {
            rows.addView(label("尚未选择文件夹", 15, MUTED))
        }
        for (dir in folders()) {
            val line: LinearLayout = row()
            rows.addView(line)
            val uri: android.net.Uri = Uri.parse(dir)
            val path: String = (if ("file".equals(uri.getScheme())) uri.path.orEmpty() else android.provider.DocumentsContract.getTreeDocumentId(uri))
            val pathLabel: TextView = label(path, 16, INK)
            pathLabel.setSingleLine()
            pathLabel.setEllipsize(TextUtils.TruncateAt.MIDDLE)
            fill(line, pathLabel)
            action(line, "扫描", { scan(uri) })
            action(line, "移除", {
                if (!scanning) {
                    AlertDialog.Builder(this).setMessage("从曲库移除 " + path + "？音乐文件会保留。").setPositiveButton("移除", { d, w -> removeFolder(dir) }).setNegativeButton("取消", null).show()
                }
            })
        }
    }

    fun belongs(t: Track, dir: String): Boolean {
        return dir.equals(t.get("tree")) || t.id().startsWith(dir + "/document/")
    }

    fun removeFolder(dir: String) {
        if (scanning || !libraryReady || !libraryProblem.isEmpty() || !folders().contains(dir)) {
            return
        }
        val original = ArrayList<Track>(local)
        val kept = ArrayList<Track>()
        for (t in original) {
            if (!belongs(t, dir)) {
                kept.add(t)
            }
        }
        scanning = true
        val token: Int = scanSerial.incrementAndGet()
        render()
        io.execute(action94@ {
            try {
                synchronized(scanLock) {
                    if (staleLibraryWrite(token)) {
                        return@action94
                    }
                    Library.save(this, "library", Track.pack(kept))
                    val dirs: MutableSet<String> = folders()
                    val pending: MutableSet<String> = removedGrants()
                    dirs.remove(dir)
                    val tree: android.net.Uri = Uri.parse(dir)
                    if ("content".equals(tree.getScheme()) && tree.getPathSegments().size == 2 && "tree".equals(tree.getPathSegments().get(0))) {
                        pending.add(dir)
                    }
                    if (!getPreferences(0).edit().putStringSet("folders", dirs).putStringSet(REMOVED_GRANTS, pending).commit()) {
                        dirs.add(dir)
                        saveFolders(dirs)
                        Library.save(this, "library", Track.pack(original))
                        throw IOException("目录列表保存失败")
                    }
                }
                ui({
                    resetSongOrder()
                    local.clear()
                    local.addAll(kept)
                    scanning = false
                    render()
                    checkedGrantRevision = null
                    releaseUnusedFolderGrants()
                })
            } catch (e: Exception) {
                ui({
                    scanning = false
                    toast("目录移除失败")
                    render()
                })
            }
        })
    }

    private fun repairLegacyTitles(original: List<Track>) {
        val token: Int = scanSerial.get()
        io.execute(action97@ {
            val repaired = ArrayList<Track>(original)
            var changed: Boolean = false
            try {
                for (i in 0 until original.size) {
                    if (staleLibraryWrite(token)) {
                        return@action97
                    }
                    val track: Track = original.get(i)
                    val name: String = track.get("file")
                    if (track.data.has("titleSource") || name.lastIndexOf('.') <= 0 || !Library.fileTitle(track.title(), name)) {
                        continue
                    }
                    val replacement: JSONObject = Library.metadata(this, Uri.parse(track.id()), name, track.data.optLong("size"), track.data.optLong("mtime"), track)
                    if ("retry".equals(replacement.optString("titleSource"))) {
                        continue
                    }
                    val data = JSONObject(track.data.toString())
                    for (field in arrayOf("title", "artist", "album", "duration", "titleSource")) {
                        if (replacement.has(field)) {
                            data.put(field, replacement.get(field))
                        }
                    }
                    repaired.set(i, Track(data))
                    changed = true
                }
                if (!changed) {
                    return@action97
                }
                synchronized(scanLock) {
                    if (staleLibraryWrite(token)) {
                        return@action97
                    }
                    Library.save(this, "library", Track.pack(repaired))
                }
                ui({
                    if (scanSerial.get() == token) {
                        resetSongOrder()
                        local.clear()
                        local.addAll(repaired)
                        render()
                    }
                })
            } catch (e: Exception) {
                Journal.event(this, "旧曲库标签修复待重试")
            }
        })
    }

    fun scan(tree: android.net.Uri) {
        scan(tree, false)
    }

    private fun scan(tree: android.net.Uri, takeGrant: Boolean) {
        if (scanning || !libraryReady) {
            return
        }
        val scanToken: Int = scanSerial.incrementAndGet()
        val dir: String = tree.toString()
        val previous = ArrayList<Track>()
        val kept = ArrayList<Track>()
        for (t in local) {
            if (belongs(t, dir)) {
                previous.add(t)
            } else {
                kept.add(t)
            }
        }
        scanning = true
        render()
        io.execute(action99@ {
            try {
                synchronized(scanLock) {
                    if (staleLibraryWrite(scanToken)) {
                        return@action99
                    }
                    if (takeGrant) {
                        try {
                            getContentResolver().takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        } catch (e: RuntimeException) {
                            Journal.event(this, "目录授权失败 · " + e.javaClass.simpleName)
                            ui({
                                scanning = false
                                render()
                                toast("无法保存文件夹读取授权")
                            })
                            return@action99
                        }
                    }
                    val dirs: MutableSet<String> = folders()
                    dirs.add(dir)
                    saveFolders(dirs)
                }
                kept.addAll(Library.scan(this, tree, previous))
                synchronized(scanLock) {
                    if (staleLibraryWrite(scanToken)) {
                        return@action99
                    }
                    Library.save(this, "library", Track.pack(kept))
                }
                ui({
                    resetSongOrder()
                    local.clear()
                    local.addAll(kept)
                    scanning = false
                    render()
                    toast("扫描完成")
                })
            } catch (e: Exception) {
                if (scanToken != scanSerial.get()) {
                    return@action99
                }
                Journal.event(this, "扫描失败 · " + e.javaClass.simpleName)
                ui({
                    scanning = false
                    render()
                    if (e is Library.EmptyFolder) {
                        AlertDialog.Builder(this).setMessage("目录读取成功但没有音乐。请确认 U 盘已就绪；是否清理该目录的旧歌曲记录？").setNegativeButton("保留", null).setPositiveButton("清理记录", { d, w -> clearEmptyFolder(dir, scanToken) }).show()
                    } else {
                        toast("目录暂不可读或保存失败，原曲库已保留")
                    }
                })
            }
        })
    }

    fun clearEmptyFolder(dir: String, token: Int) {
        if (scanning || token != scanSerial.get()) {
            return
        }
        val kept = ArrayList<Track>()
        for (t in local) {
            if (!belongs(t, dir)) {
                kept.add(t)
            }
        }
        scanning = true
        io.execute(action105@ {
            try {
                synchronized(scanLock) {
                    if (staleLibraryWrite(token)) {
                        return@action105
                    }
                    Library.save(this, "library", Track.pack(kept))
                }
                ui({
                    resetSongOrder()
                    local.clear()
                    local.addAll(kept)
                    scanning = false
                    render()
                })
            } catch (e: Exception) {
                ui({
                    scanning = false
                    toast("清理未保存，原记录已保留")
                    render()
                })
            }
        })
    }

    fun ui(fn: Runnable) {
        runOnUiThread({
            if (!isFinishing() && !isDestroyed()) {
                fn.run()
            }
        })
    }

    private fun inputField(): EditText {
        val field = EditText(this)
        field.setMinHeight(dp(48f))
        field.setTextSize(16f)
        field.setSingleLine()
        return field
    }

    fun askSearch(online: Boolean) {
        val field: EditText = inputField()
        field.setHint("歌曲或歌手")
        field.setText((if (online) serverSearch else query))
        AlertDialog.Builder(this).setTitle((if (online) "搜索服务器曲库" else "搜索本地曲库")).setView(field).setPositiveButton("搜索", { d, w ->
            val q: String = field.getText().toString().trim { it <= ' ' }
            if (online) {
                serverSearch = q
                render()
            } else {
                query = q
                render()
            }
        }).setNegativeButton("取消", null).show()
    }
    @JvmField var catalogLoaded: Boolean = false

    fun serverPage() {
        if (!hasAccount()) {
            val h: LinearLayout = header("服务器曲库")
            icon(h, "search", "搜索服务器歌曲", INK, { askSearch(true) })
            action(h, "连接", this::account)
            return
        }
        val matches = ArrayList<Track>()
        val key: String = serverSearch.lowercase(Locale.ROOT)
        for (track in remote) {
            if ((track.title() + detail(track)).lowercase(Locale.ROOT).contains(key)) {
                matches.add(track)
            }
        }
        sortTracks(matches)
        songTools("服务器曲库", matches, true)
        val operations: LinearLayout = row()
        content!!.addView(operations)
        action(operations, "账号", this::account)
        if (serverSearch.isNotEmpty()) {
            action(operations, "清除搜索", {
                serverSearch = ""
                render()
            })
        }
        action(operations, (if (catalogComplete) "刷新曲库" else "补全曲库"), {
            if (!remoteBusy) {
                loadAlbums(0)
            }
        })
        if (pendingCatalog != null) {
            action(operations, "重试保存", this::retryCatalogSave)
        }
        if (serverNote.isNotEmpty()) {
            content!!.addView(label(serverNote, 13, MUTED))
        }
        songs(matches)
    }

    @Throws(Exception::class)
    fun callServer(server: Server, operation: String, vararg params: String): JSONObject {
        try {
            val reply: JSONObject = server.call(operation, *params)
            if (!operation.equals("getAlbum")) {
                Journal.event(this, "Subsonic " + operation + " 成功")
            }
            return reply
        } catch (ex: Exception) {
            val reason: String = (if (ex is Server.ReplyError) (ex.message ?: "") else ex.javaClass.simpleName)
            Journal.event(this, "Subsonic " + operation + " 失败 · " + reason)
            throw ex
        }
    }

    fun account() {
        val fields: LinearLayout = col()
        pad(fields, 18, 0)
        val addr: EditText = inputField()
        val user: EditText = inputField()
        val pw: EditText = inputField()
        val p: SharedPreferences = getSharedPreferences("account", 0)
        addr.setSingleLine()
        user.setSingleLine()
        addr.setHint("https://服务器地址")
        addr.setText(p.getString("base", ""))
        user.setHint("用户名")
        user.setText(p.getString("user", ""))
        pw.setSingleLine()
        pw.setInputType((InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD))
        pw.setHint("密码")
        fields.addView(addr)
        fields.addView(user)
        fields.addView(pw)
        val form = ScrollView(this)
        form.addView(fields)
        AlertDialog.Builder(this).setTitle("连接 Subsonic").setView(form).setNegativeButton("取消", null).setPositiveButton("验证并保存", { d, n ->
            val a: String = addr.getText().toString()
            val u: String = user.getText().toString()
            val pass: String = pw.getText().toString()
            val token: Int = ++request
            serverNote = "正在验证账号…"
            remoteBusy = true
            render()
            io.execute({
                try {
                    val s = Server(a, u, pass)
                    callServer(s, "ping")
                    ui(action118@ {
                        if (token != request) {
                            return@action118
                        }
                        try {
                            s.save(this)
                            getSharedPreferences("account", 0).edit().remove("catalogOwner").apply()
                            albums = JSONArray()
                            pendingCatalog = null
                            remote.clear()
                            serverSearch = ""
                            loadAlbums(0)
                        } catch (e: Exception) {
                            serverError(token, e)
                        }
                    })
                } catch (e: Exception) {
                    ui({ serverError(token, e) })
                }
            })
        }).show()
    }

    fun serverError(token: Int, e: Exception) {
        if (token != request) {
            return
        }
        remoteBusy = false
        serverNote = networkError(e) + "；已有歌曲已保留，可重试读取" + ((if (pendingCatalog != null) "；部分数据尚未保存，请重试保存" else ""))
        if (page.equals("服务器")) {
            render()
        }
    }

    @Throws(Exception::class)
    // Both server APIs may omit the album array on the last page.
    fun albumBatch(server: Server, offset: Int): JSONArray? {
        try {
            return callServer(server, "getAlbumList2", "type", "alphabeticalByName", "size", "100", "offset", offset.toString()).getJSONObject("albumList2").optJSONArray("album")
        } catch (ex: Server.ReplyError) {
            if (!ex.message.equals("HTTP 404") && !ex.message.equals("HTTP 501")) {
                throw ex
            }
            return callServer(server, "getAlbumList", "type", "alphabeticalByName", "size", "100", "offset", offset.toString()).getJSONObject("albumList").optJSONArray("album")
        }
    }

    fun networkError(e: Exception): String {
        if (e is java.net.UnknownHostException) {
            return "服务器域名无法解析"
        }
        if (e is java.net.SocketTimeoutException) {
            return "服务器响应超时"
        }
        if (e is java.net.ConnectException) {
            return "无法连接服务器"
        }
        if (e is javax.net.ssl.SSLException) {
            return "安全连接失败"
        }
        if (e is Server.ReplyError) {
            return "服务器返回 " + e.message
        }
        return "连接失败 · " + e.javaClass.simpleName
    }

    // Snapshot the pending batch before handing it to the I/O executor.
    fun retryCatalogSave() {
        val pending = pendingCatalog ?: return
        if (remoteBusy) {
            return
        }
        val songs = ArrayList(pending)
        val owner: String = pendingOwner
        val complete: Boolean = pendingComplete
        val token: Int = request
        remoteBusy = true
        io.execute({
            try {
                CatalogStore.save(this, owner, songs, complete)
                ui(action125@ {
                    if (token != request) {
                        return@action125
                    }
                    pendingCatalog = null
                    remoteBusy = false
                    serverNote = (if (complete) "曲库已保存" else "已保存，曲库尚未完整，可点击补全")
                    render()
                })
            } catch (e: Exception) {
                ui(action126@ {
                    if (token != request) {
                        return@action126
                    }
                    remoteBusy = false
                    serverNote = "缓存仍无法保存，原缓存已保留"
                    render()
                })
            }
        })
    }

    fun loadAlbums(ignored: Int) {
        val previous = ArrayList<Track>(remote)
        val token: Int = ++request
        catalogLoaded = true
        remoteBusy = true
        serverNote = "正在读取歌曲…"
        render()
        io.execute(action127@ {
            try {
                val server: Server = Server.load(this)
                val catalog = LinkedHashMap<String, Track>()
                val seenAlbums = HashSet<String>()
                val additions = ArrayList<Track>()
                var publishedAt: Long = 0L
                var savedAt: Long = 0L
                var checkpointFailed: Boolean = false
                var failures: Int = 0
                var offset: Int = 0
                while (true) {
                    if (request != token || Thread.currentThread().isInterrupted()) {
                        return@action127
                    }
                    val batch: JSONArray? = albumBatch(server, offset)
                    if (batch == null || batch.length() == 0) {
                        break
                    }
                    val before: Int = seenAlbums.size
                    for (i in 0 until batch.length()) {
                        if (request != token || Thread.currentThread().isInterrupted()) {
                            return@action127
                        }
                        val album: JSONObject? = batch.optJSONObject(i)
                        val id: String = (if (album == null) "" else album.optString("id", ""))
                        if (id.isEmpty()) {
                            failures++
                            continue
                        }
                        if (!seenAlbums.add(id)) {
                            continue
                        }
                        try {
                            val songs: JSONArray? = callServer(server, "getAlbum", "id", id).getJSONObject("album").optJSONArray("song")
                            for (track in server.tracks(songs)) {
                                if (catalog.put(track.id(), track) == null) {
                                    additions.add(track)
                                }
                            }
                        } catch (ex: Exception) {
                            failures++
                            continue
                        }
                        val now: Long = android.os.SystemClock.elapsedRealtime()
                        if (catalog.isNotEmpty() && (savedAt == 0L || now - savedAt >= 1500)) {
                            val checkpoint = LinkedHashMap<String, Track>()
                            for (old in previous) {
                                if (server.account().equals(old.get("server"))) {
                                    checkpoint.put(old.id(), old)
                                }
                            }
                            checkpoint.putAll(catalog)
                            try {
                                CatalogStore.save(this, server.account(), checkpoint.values, false)
                                savedAt = now
                                checkpointFailed = false
                            } catch (ex: Exception) {
                                checkpointFailed = true
                                Journal.event(this, "服务器曲库分批保存失败 · " + ex.javaClass.simpleName)
                                ui({
                                    if (token == request) {
                                        pendingCatalog = ArrayList<Track>(checkpoint.values)
                                        pendingOwner = server.account()
                                        pendingComplete = false
                                        serverNote = "读取中，但缓存保存失败；数据暂未保存"
                                        if (page.equals("服务器")) {
                                            render()
                                        }
                                    }
                                })
                            }
                        }
                        if (previous.isEmpty() && !additions.isEmpty() && (publishedAt == 0L || now - publishedAt >= 1500)) {
                            val chunk = ArrayList<Track>(additions)
                            val first: Boolean = publishedAt == 0L
                            val unsaved: Boolean = checkpointFailed
                            ui(action129@ {
                                if (token != request) {
                                    return@action129
                                }
                                if (first) {
                                    remote.clear()
                                }
                                remote.addAll(chunk)
                                serverNote = "已读取 " + remote.size + " 首…" + ((if (unsaved) " 缓存保存失败，尚未保存" else ""))
                                if (page.equals("服务器")) {
                                    render()
                                }
                            })
                            additions.clear()
                            publishedAt = now
                        }
                    }
                    if (batch.length() < 100 || seenAlbums.size == before) {
                        break
                    }
                    offset += batch.length()
                }
                if (request != token || Thread.currentThread().isInterrupted()) {
                    return@action127
                }
                if (failures > 0) {
                    for (old in previous) {
                        if (!catalog.containsKey(old.id())) {
                            catalog.put(old.id(), old)
                        }
                    }
                }
                var saved: Boolean = false
                if (failures == 0 || !catalog.isEmpty()) {
                    try {
                        CatalogStore.save(this, server.account(), catalog.values, failures == 0)
                        saved = true
                        Journal.event(this, "服务器曲库已保存 " + catalog.size + " 首")
                    } catch (ex: Exception) {
                        Journal.event(this, "服务器曲库缓存写入失败")
                    }
                }
                val skipped: Int = failures
                val persisted: Boolean = saved
                ui(action130@ {
                    if (token != request) {
                        return@action130
                    }
                    if (skipped == 0 || !catalog.isEmpty()) {
                        remote.clear()
                        remote.addAll(catalog.values)
                    }
                    catalogLoaded = true
                    catalogComplete = skipped == 0
                    remoteBusy = false
                    pendingCatalog = (if (persisted) null else ArrayList<Track>(catalog.values))
                    pendingOwner = server.account()
                    pendingComplete = catalogComplete
                    serverNote = (if (skipped > 0) (skipped).toString() + " 张专辑未读到，可刷新重试" else (if (remote.isEmpty()) "暂无歌曲" else ""))
                    if (!persisted) {
                        serverNote = "缓存保存失败，当前歌曲尚未保存；请重试保存。 " + serverNote
                    }
                    if (page.equals("服务器")) {
                        render()
                    }
                })
            } catch (ex: Exception) {
                ui({ serverError(token, ex) })
            }
        })
    }
    private var metadataView: LinearLayout? = null
    private var playerTitle: TextView? = null
    private var playerArtist: TextView? = null
    private var playerAlbum: TextView? = null
    private var elapsedText: TextView? = null
    private var durationText: TextView? = null
    private var portraitHeader: Home.PortraitHeader? = null

    private inner class PortraitHeader : LinearLayout {
        @JvmField var coverOnly: Boolean = false
        @JvmField var requestedCover: Boolean = false

        constructor() : super(this@Home) {
            setGravity(Gravity.CENTER)
            setPadding(dp(12f), dp(4f), dp(16f), dp(4f))
        }

        fun showCoverOnly(value: Boolean) {
            var value = value
            requestedCover = value
            value = value && !queueOpen
            if (coverOnly == value) {
                return
            }
            coverOnly = value
            lyricScroll!!.setVisibility((if (value) GONE else VISIBLE))
            setOrientation((if (value) VERTICAL else HORIZONTAL))
            setLayoutParams(LinearLayout.LayoutParams(-1, (if (value) 0 else -2), (if (value) 1f else 0f)))
            setPadding(dp(((if (value) 16 else 12)).toFloat()), dp(4f), dp(16f), dp(4f))
            metadataView!!.setPadding(dp(((if (value) 0 else 8)).toFloat()), dp(((if (value) 16 else 0)).toFloat()), 0, 0)
            val gravity: Int = (if (value) Gravity.CENTER else (Gravity.START or Gravity.CENTER_VERTICAL))
            playerTitle!!.setGravity(gravity)
            playerArtist!!.setGravity(gravity)
            playerAlbum!!.setGravity(gravity)
            if (!value) {
                getChildAt(0).setLayoutParams(LinearLayout.LayoutParams(dp(96f), dp(92f)))
            }
        }

        override fun onMeasure(widthSpec: Int, heightSpec: Int) {
            if (coverOnly && View.MeasureSpec.getMode(heightSpec) != View.MeasureSpec.UNSPECIFIED) {
                val width: Int = View.MeasureSpec.getSize(widthSpec)
                val available: Int = View.MeasureSpec.getSize(heightSpec) - getPaddingTop() - getPaddingBottom()
                val labels: View = getChildAt(1)
                measureChild(labels, widthSpec, View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                val size: Int = Math.min(Math.min(dp(230f), width * 63 / 100), Math.max(0, available - labels.getMeasuredHeight()))
                val params: ViewGroup.LayoutParams = getChildAt(0).getLayoutParams()
                params.width = size
                params.height = size
            }
            super.onMeasure(widthSpec, heightSpec)
        }
    }
    private var lyricMarker: View? = null
    private var lyricMotion: android.animation.ValueAnimator? = null
    private var lyricManualUntil: Long = 0L
    private var mediaRequest: Int = 0
    private var coverLoad: Future<*>? = null
    private var wordsLoad: Future<*>? = null

    private fun applyPlayerBackground(cover: Bitmap?) {
        if (root == null || !page.equals("歌词")) {
            return
        }
        val base: IntArray = (if (dark) intArrayOf(0xff3b505b.toInt(), 0xff293941.toInt(), PAPER) else intArrayOf(0xffd5e1e6.toInt(), 0xffe5edf0.toInt(), PAPER))
        val ambient: Boolean = getSharedPreferences("deck", 0).getBoolean("ambientCover", true)
        val accent: Int = (if (ambient) extractCoverColor(cover) else 0)
        val colors: IntArray = (if (accent == 0) base else intArrayOf(blendColor(base[0], accent, 0.16f), blendColor(base[1], accent, 0.12f), PAPER))
        root!!.setBackground(android.graphics.drawable.GradientDrawable(GradientDrawable.Orientation.TL_BR, colors))
    }

    private fun cancelPlayerLoads() {
        mediaRequest++
        if (coverLoad != null) {
            coverLoad!!.cancel(true)
            coverLoad = null
        }
        if (wordsLoad != null) {
            wordsLoad!!.cancel(true)
            wordsLoad = null
        }
    }

    private fun stopLyricMotion() {
        if (lyricMotion != null) {
            lyricMotion!!.cancel()
            lyricMotion = null
        }
    }

    private fun stopMotion() {
        stopLyricMotion()
        if (art != null) {
            art!!.animate().cancel()
            art!!.setAlpha(1f)
        }
        if (metadataView != null) {
            metadataView!!.animate().cancel()
            metadataView!!.setAlpha(1f)
            metadataView!!.setTranslationY(0f)
        }
        if (lyricMarker != null) {
            lyricMarker!!.animate().cancel()
            lyricMarker!!.setAlpha(1f)
        }
    }

    private fun bindPlayer(t: Track, animate: Boolean) {
        cancelPlayerLoads()
        stopMotion()
        rendered = t
        seeking = false
        remoteSeeking = false
        seekJump = false
        lyricManualUntil = 0L
        applyPlayerBackground(null)
        playerTitle!!.setText(t.title())
        playerArtist!!.setText((if (t.get("artist").isEmpty()) "未知歌手" else t.get("artist")))
        playerAlbum!!.setText(t.get("album"))
        playerAlbum!!.setVisibility((if (t.get("album").isEmpty()) View.GONE else View.VISIBLE))
        if (animate && uiActive) {
            metadataView!!.setTranslationY((dp(3f)).toFloat())
            metadataView!!.setAlpha(0.5f)
            metadataView!!.animate().alpha(1f).translationY(0f).setDuration(140L).start()
        }
        art!!.setImageDrawable(Glyph("record", brand))
        activeLyric = null
        lyricRanges.clear()
        lines.clear()
        lyricMarker!!.setVisibility(View.INVISIBLE)
        lyricScroll!!.scrollTo(0, 0)
        lyricsText!!.setMovementMethod(null)
        lyricsText!!.setGravity(Gravity.CENTER)
        lyricsText!!.setTextSize(22f)
        lyricsText!!.setTextColor(lyricMuted)
        pad(lyricsText!!, 12, 16)
        lyricsText!!.setText((if (portraitHeader == null) "暂无歌词" else ""))
        artworkAndLyrics(t)
    }

    private fun pressEffect(symbol: ImageView) {
        val press = android.animation.StateListAnimator()
        press.addState(intArrayOf(android.R.attr.state_pressed), symbolScale(symbol, 0.94f, 65L))
        press.addState(intArrayOf(), symbolScale(symbol, 1f, 100L))
        symbol.setStateListAnimator(press)
    }
    private var playerTop: LinearLayout? = null

    private fun alignPlayerTop() {
        if (playerTop == null) {
            return
        }
        val left: Int = root!!.getPaddingLeft()
        val right: Int = root!!.getPaddingRight()
        val edge: Int = Math.max(dp(((if (portrait()) 16 else 24)).toFloat()), Math.max(left, right))
        playerTop!!.setPadding(edge - left, dp(4f), edge - right, 0)
    }

    private fun playerTopButton(kind: String, description: String, color: Int, action: Runnable) {
        val button: ImageView = icon(playerTop!!, kind, description, color, action)
        button.setLayoutParams(LinearLayout.LayoutParams(dp(56f), dp(56f)))
        pad(button, 14, 14)
    }

    fun player() {
        val white: Int = INK
        val muted: Int = MUTED
        applyPlayerBackground(null)
        val t: Track? = (if (deck == null) null else deck!!.current())
        rendered = t
        playerTop = row()
        val strip = LinearLayout.LayoutParams(-1, dp(4f) + dp(56f))
        strip.bottomMargin = dp(48f) - strip.height
        root!!.addView(playerTop, strip)
        playerTop!!.setTranslationZ(1f)
        alignPlayerTop()
        playerTopButton("back", "返回曲库", white, {
            if (queueOpen) {
                toggleQueue()
            } else {
                go(returnPage)
            }
        })
        queueHint = label("下滑返回播放页", 13, muted)
        queueHint!!.setGravity(Gravity.CENTER)
        queueHint!!.setVisibility(View.INVISIBLE)
        swipeClose(queueHint!!)
        playerTop!!.addView(queueHint, LinearLayout.LayoutParams(0, dp(32f), 1f))
        playerTopButton("queue", "播放队列", muted, this::toggleQueue)
        if (t == null) {
            root!!.addView(label("请先选择歌曲", 18, white))
            return
        }
        val upright: Boolean = portrait()
        val panel: LinearLayout = (if (upright) col() else row())
        pad(panel, 0, 0)
        root!!.addView(panel, LinearLayout.LayoutParams(-1, 0, 1f))
        val left: LinearLayout = (if (upright) PortraitHeader() else col())
        var identity: LinearLayout
        if (upright) {
            portraitHeader = (left as Home.PortraitHeader)
            identity = left
            panel.addView(left, -1, -2)
        } else {
            left.setGravity(Gravity.CENTER_VERTICAL)
            panel.addView(left, LinearLayout.LayoutParams(0, -1, 1f))
            identity = row()
            identity.setGravity(Gravity.CENTER)
            pad(identity, 24, 4)
            left.addView(identity, LinearLayout.LayoutParams(-1, dp(240f)))
        }
        val cover = FrameLayout(this)
        identity.addView(cover, LinearLayout.LayoutParams(dp(((if (upright) 96 else 248)).toFloat()), (if (upright) dp(92f) else -1)))
        val metadata: LinearLayout = col()
        metadata.setGravity(Gravity.CENTER_VERTICAL)
        if (upright) {
            metadata.setPadding(dp(8f), 0, 0, 0)
        } else {
            pad(metadata, 12, 0)
        }
        identity.addView(metadata, LinearLayout.LayoutParams((if (upright) -1 else -2), (if (upright) -2 else -1)))
        metadataView = metadata
        art = object : ImageView(this) {
            private val circle = Path()

            override fun draw(canvas: Canvas) {
                val saved: Int = canvas.save()
                circle.reset()
                circle.addCircle(getWidth() / 2f, getHeight() / 2f, Math.min(getWidth(), getHeight()) / 2f, Path.Direction.CW)
                canvas.clipPath(circle)
                super.draw(canvas)
                canvas.restoreToCount(saved)
            }
        }
        art!!.setBackgroundColor(Color.TRANSPARENT)
        art!!.setOutlineProvider(object : ViewOutlineProvider() {

            override fun getOutline(v: View, outline: Outline) {
                outline.setOval(0, 0, v.getWidth(), v.getHeight())
            }
        })
        art!!.setClipToOutline(true)
        val rim: android.graphics.drawable.GradientDrawable = shape(Color.TRANSPARENT, 0)
        rim.setShape(GradientDrawable.OVAL)
        rim.setStroke(Math.max(1, dp(1f)), (if (dark) 0x55d8f5e5 else 0x99ffffff.toInt()))
        art!!.setForeground(rim)
        art!!.setScaleType(ImageView.ScaleType.CENTER_CROP)
        val artParams = FrameLayout.LayoutParams(1, 1, Gravity.CENTER)
        cover.addView(art, artParams)
        art!!.setContentDescription("圆形专辑封面")
        cover.addOnLayoutChangeListener({ v, l, tt, r, b, ol, ot, or, ob ->
            val size: Int = Math.max(1, Math.min(r - l, b - tt) - dp(12f))
            if (artParams.width != size) {
                artParams.width = size
                artParams.height = size
                cover.getChildAt(0).setLayoutParams(artParams)
            }
        })
        val controlScroll = ScrollView(this)
        playerControls = controlScroll
        controlScroll.setFillViewport(true)
        val controlParams = LinearLayout.LayoutParams(-1, -2)
        controlParams.topMargin = dp(((if (upright) 4 else 20)).toFloat())
        if (!upright) {
            left.addView(controlScroll, controlParams)
        }
        val info: LinearLayout = col()
        pad(info, (if (upright) 16 else 30), 4)
        info.setGravity(Gravity.CENTER_VERTICAL)
        controlScroll.addView(info)
        lyricScroll = object : ScrollView(this) {

            override fun onSizeChanged(w: Int, h: Int, oldW: Int, oldH: Int) {
                super.onSizeChanged(w, h, oldW, oldH)
                setFadingEdgeLength(Math.round(h * 0.16f))
                if (this === lyricScroll && !lyricRanges.isEmpty() && activeLyric != null) {
                    lyricsText!!.setPadding(dp(12f), h / 2, dp(12f), h / 2)
                    centerLyric(activeLyric!!, false)
                }
            }
        }
        lyricScroll!!.setVerticalFadingEdgeEnabled(true)
        lyricScroll!!.setOnTouchListener(object : View.OnTouchListener {
            @JvmField var downX: Float = 0f
            @JvmField var downY: Float = 0f
            @JvmField var moved: Boolean = false
            @JvmField val slop: Int = ViewConfiguration.get(this@Home).getScaledTouchSlop()

            override fun onTouch(view: View, event: MotionEvent): Boolean {
                val action: Int = event.getActionMasked()
                if (action == MotionEvent.ACTION_DOWN) {
                    downX = event.getX()
                    downY = event.getY()
                    moved = false
                    stopLyricMotion()
                } else if (action == MotionEvent.ACTION_MOVE) {
                    if (Math.abs(event.getX() - downX) > slop || Math.abs(event.getY() - downY) > slop) {
                        moved = true
                        lyricManualUntil = android.os.SystemClock.elapsedRealtime() + 5000
                    }
                } else if (action == MotionEvent.ACTION_UP && !moved && !lyricRanges.isEmpty()) {
                    val stamp: Int = lyricAtTouch(event.getX(), event.getY() + lyricScroll!!.getScrollY())
                    if (stamp >= 0 && deck != null) {
                        lyricManualUntil = 0L
                        seekJump = true
                        deck!!.seek(stamp)
                        highlightLyric(stamp)
                        updateProgress()
                    }
                }
                return false
            }
        })
        lyricScroll!!.setVerticalScrollBarEnabled(false)
        lyricScroll!!.setFillViewport(true)
        val lyricParams: LinearLayout.LayoutParams = (if (upright) LinearLayout.LayoutParams(-1, 0, 1f) else LinearLayout.LayoutParams(0, -1, 1f))
        lyricParams.topMargin = dp(10f)
        lyricParams.bottomMargin = dp(10f)
        panel.addView(lyricScroll, lyricParams)
        if (upright) {
            panel.addView(controlScroll, controlParams)
        }
        val lyricPane = FrameLayout(this)
        lyricScroll!!.addView(lyricPane, FrameLayout.LayoutParams(-1, -2))
        lyricsText = label("", 22, lyricMuted)
        lyricPane.addView(lyricsText, FrameLayout.LayoutParams(-1, -1))
        lyricMarker = View(this)
        lyricMarker!!.setBackground(shape(playerAccent, 2))
        lyricPane.addView(lyricMarker, FrameLayout.LayoutParams(dp(24f), dp(3f), (Gravity.TOP or Gravity.CENTER_HORIZONTAL)))
        activeLyric = null
        lyricRanges.clear()
        val title: TextView = label(t.title(), (if (upright) 22 else 24), white)
        title.setMaxLines(2)
        title.setEllipsize(TextUtils.TruncateAt.END)
        metadata.addView(title)
        val artist: TextView = label((if (t.get("artist").isEmpty()) "未知歌手" else t.get("artist")), (if (upright) 14 else 13), (if (upright) white else muted))
        artist.setMaxLines((if (upright) 1 else 2))
        metadata.addView(artist)
        val album: TextView = label(t.get("album"), 12, muted)
        album.setMaxLines((if (upright) 1 else 2))
        album.setEllipsize(TextUtils.TruncateAt.END)
        metadata.addView(album)
        if (upright) {
            title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL))
            artist.setEllipsize(TextUtils.TruncateAt.END)
            artist.setPadding(0, dp(4f), 0, 0)
            album.setPadding(0, dp(2f), 0, 0)
        }
        playerTitle = title
        playerArtist = artist
        playerAlbum = album
        if (!upright) {
            left.addOnLayoutChangeListener({ v, l, y, r, b, ol, oy, or, ob ->
                val available: Int = b - y
                val size: Int = Math.max(dp(64f), Math.min((((r - l) * 0.39f)).toInt(), ((available * 0.38f)).toInt()))
                val height: Int = Math.max(dp(64f), Math.min(size + dp(12f), available - controlScroll.getHeight() - dp(28f)))
                val textWidth: Int = Math.max(dp(60f), (r - l) - dp(72f) - size)
                if (title.getMaxWidth() != textWidth) {
                    title.setMaxWidth(textWidth)
                }
                if (artist.getMaxWidth() != textWidth) {
                    artist.setMaxWidth(textWidth)
                }
                if (album.getMaxWidth() != textWidth) {
                    album.setMaxWidth(textWidth)
                }
                if (identity.getLayoutParams().height != height) {
                    identity.getLayoutParams().height = height
                    identity.requestLayout()
                }
                if (cover.getLayoutParams().width != size) {
                    cover.getLayoutParams().width = size
                    cover.requestLayout()
                }
            })
        }
        seek = SeekBar(this)
        seek!!.setContentDescription("播放进度")
        seek!!.setProgressTintList(android.content.res.ColorStateList.valueOf(playerAccent))
        seek!!.setThumbTintList(android.content.res.ColorStateList.valueOf(playerAccent))
        info.addView(seek, LinearLayout.LayoutParams(-1, dp(48f)))
        clockText = label("", 12, muted)
        clockText!!.setSingleLine()
        clockText!!.setEllipsize(TextUtils.TruncateAt.END)
        val clock: LinearLayout = row()
        info.addView(clock)
        elapsedText = label("", 12, muted)
        durationText = label("", 12, muted)
        clock.addView(elapsedText)
        clockText!!.setGravity(Gravity.CENTER)
        pad(clockText!!, 6, 0)
        fill(clock, clockText!!)
        clock.addView(durationText)
        seek!!.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            @JvmField var trackedRequest: Int = 0

            override fun onStartTrackingTouch(s: SeekBar) {
                trackedRequest = mediaRequest
                remoteSeeking = false
                seeking = true
            }

            override fun onStopTrackingTouch(s: SeekBar) {
                if (s !== seek) {
                    return
                }
                seeking = false
                if (deck != null && trackedRequest == mediaRequest) {
                    seekJump = true
                    deck!!.seek(s.getProgress())
                }
                updateProgress()
            }

            override fun onProgressChanged(s: SeekBar, p: Int, user: Boolean) {
                if (user && s === seek && trackedRequest == mediaRequest && deck != null) {
                    showClock(p, deck!!.duration(), "松手定位")
                }
            }
        })
        seek!!.setOnKeyListener(action135@ { v, key, event ->
            if (key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (event.getAction() == KeyEvent.ACTION_DOWN && deck != null && deck!!.duration() > 0) {
                    val position: Int = (if (remoteSeeking) seek!!.getProgress() else deck!!.position())
                    remoteSeeking = true
                    seeking = true
                    seek!!.setProgress((Math.max(0L, Math.min((deck!!.duration()).toLong(), (position).toLong() + ((if (key == KeyEvent.KEYCODE_DPAD_RIGHT) 10000 else -10000))))).toInt())
                    showClock(seek!!.getProgress(), deck!!.duration(), "确认定位，返回取消")
                }
                return@action135 true
            }
            if ((key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER) && remoteSeeking) {
                if (event.getAction() == KeyEvent.ACTION_UP) {
                    val position: Int = seek!!.getProgress()
                    remoteSeeking = false
                    seeking = false
                    seekJump = true
                    if (deck != null) {
                        deck!!.seek(position)
                    }
                    update()
                }
                return@action135 true
            }
            return@action135 false
        })
        seek!!.setOnFocusChangeListener({ v, focused ->
            if (!focused && remoteSeeking) {
                remoteSeeking = false
                seeking = false
                update()
            }
        })
        val controls: LinearLayout = row()
        controls.setGravity(Gravity.CENTER)
        info.addView(controls)
        val modeButton: ImageView = icon(controls, "shuffle", "循环模式", muted, {
        })
        pad(modeButton, 13, 13)
        updateModeButton(modeButton)
        modeButton.setOnClickListener({ v ->
            deck!!.cycleMode()
            updateModeButton(modeButton)
            toast(modeButton.getContentDescription()!!.toString())
        })
        val previous: ImageView = icon(controls, "previous", "上一首", white, { deck!!.step(-1, false) })
        pad(previous, 8, 8)
        pressEffect(previous)
        val mainPlay = FrameLayout(this)
        controls.addView(mainPlay, dp(72f), dp(64f))
        mainPlay.setFocusable(true)
        mainPlay.setContentDescription("播放")
        mainPlay.setOnClickListener({ v -> deck!!.toggle() })
        val circle: android.graphics.drawable.GradientDrawable = shape(playerAccent, 0)
        circle.setShape(GradientDrawable.OVAL)
        val plate = android.graphics.drawable.LayerDrawable(arrayOf(circle))
        plate.setLayerSize(0, dp(54f), dp(54f))
        plate.setLayerGravity(0, Gravity.CENTER)
        mainPlay.setBackground(plate)
        playIcon = mainPlay
        playSymbol = ImageView(this)
        mainPlay.addView(playSymbol, FrameLayout.LayoutParams(dp(34f), dp(34f), Gravity.CENTER))
        playSymbol!!.setDuplicateParentStateEnabled(true)
        pressEffect(playSymbol!!)
        val next: ImageView = icon(controls, "next", "下一首", white, { deck!!.step(1, false) })
        pad(next, 8, 8)
        pressEffect(next)
        pad(icon(controls, "info", "歌曲信息", muted, {
            if (rendered != null) {
                showTrackInfo(rendered!!)
            }
        }), 13, 13)
        val bottom = Space(this)
        root!!.addView(bottom, LinearLayout.LayoutParams(1, dp(8f)))
        playerMode = modeButton
        bindPlayer(t, false)
        if (queueOpen) {
            displayQueue()
        }
    }

    private fun symbolScale(symbol: View, scale: Float, millis: Long): android.animation.Animator {
        return android.animation.ObjectAnimator.ofPropertyValuesHolder(symbol, android.animation.PropertyValuesHolder.ofFloat(View.SCALE_X, scale), android.animation.PropertyValuesHolder.ofFloat(View.SCALE_Y, scale)).setDuration(millis)
    }

    fun updateModeButton(button: ImageView) {
        button.setImageDrawable(Glyph((if (deck!!.mode == 1) "shuffle" else (if (deck!!.mode == 2) "repeatOne" else "repeat")), MUTED))
        button.setContentDescription(arrayOf("列表循环", "随机播放", "单曲循环")[deck!!.mode])
    }
    @JvmField var cachedPlayerTrack: Track? = null
    @JvmField var cachedPlayerCover: Bitmap? = null
    @JvmField var cachedPlainLyrics: String = ""
    @JvmField var cachedTimedLyrics: TreeMap<Int, String>? = null

    private fun bindLyrics(parsed: TreeMap<Int, String>, plain: String) {
        lines.clear()
        lines.putAll(parsed)
        if (portraitHeader != null) {
            portraitHeader!!.showCoverOnly(parsed.isEmpty() && plain.isEmpty())
        }
        if (parsed.isEmpty() && !plain.isEmpty()) {
            lyricsText!!.setText(plain)
            lyricsText!!.setMovementMethod(android.text.method.ScrollingMovementMethod.getInstance())
        }
    }

    fun artworkAndLyrics(t: Track) {
        if (cachedPlayerTrack == null || !t.mediaKey().equals(cachedPlayerTrack!!.mediaKey()) || !t.get("lrc").equals(cachedPlayerTrack!!.get("lrc")) || !Objects.equals(CoverArt.key(t), CoverArt.key(cachedPlayerTrack!!))) {
            cachedPlayerTrack = t
            cachedPlayerCover = null
            cachedTimedLyrics = null
            cachedPlainLyrics = ""
        }
        val requestId: Int = mediaRequest
        if (cachedPlayerCover != null) {
            art!!.setImageBitmap(cachedPlayerCover)
            applyPlayerBackground(cachedPlayerCover)
        } else {
            coverLoad = io.submit({
                try {
                    val cover: Bitmap? = CoverArt.read(this, t, 384)
                    if (cover != null) {
                        ui(action144@ {
                            if (mediaRequest != requestId || art == null) {
                                return@action144
                            }
                            cachedPlayerCover = cover
                            art!!.setImageBitmap(cover)
                            applyPlayerBackground(cover)
                            if (uiActive) {
                                art!!.setAlpha(0.4f)
                                art!!.animate().alpha(1f).setDuration(140L).start()
                            }
                        })
                    }
                } catch (ignored: Exception) {
                }
            })
        }
        if (cachedTimedLyrics != null) {
            bindLyrics(cachedTimedLyrics!!, cachedPlainLyrics)
            return
        }
        if (portraitHeader != null && !t.remote() && t.get("lrc").isEmpty()) {
            portraitHeader!!.showCoverOnly(true)
            return
        }
        wordsLoad = io.submit(action145@ {
            try {
                var bytes: ByteArray?
                if (!t.get("lrc").isEmpty()) {
                    bytes = Library.bytes(SourceAccess.open(this, Uri.parse(t.get("lrc"))), 1024 * 1024)
                } else if (t.remote()) {
                    bytes = BlobCache.get(this, "lyrics-v3|" + t.mediaKey() + "|" + (System.currentTimeMillis() / 3600000), 1024 * 1024, action146@ {
                        val server: Server = Server.load(this)
                        if (!server.account().equals(t.get("server"))) {
                            return@action146 null
                        }
                        try {
                            val structured: String = Lyrics.structured(callServer(server, "getLyricsBySongId", "id", t.id()))
                            if (!structured.trim { it <= ' ' }.isEmpty()) {
                                return@action146 structured.toByteArray(Charsets.UTF_8)
                            }
                        } catch (unsupported: Server.ReplyError) {
                            Journal.event(this, "同步歌词接口不可用，尝试传统歌词")
                        }
                        val result: JSONObject? = callServer(server, "getLyrics", "artist", t.get("artist"), "title", t.title()).optJSONObject("lyrics")
                        return@action146 ((if (result == null) "" else result.optString("value"))).toByteArray(Charsets.UTF_8)
                    })
                } else {
                    bytes = ByteArray(0)
                }
                if (Thread.currentThread().isInterrupted()) {
                    return@action145
                }
                val text: String = Lyrics.decode(bytes)
                val parsed: TreeMap<Int, String> = Lyrics.parse(text)
                val plain: String = text.trim { it <= ' ' }
                ui(action147@ {
                    if (mediaRequest != requestId || lyricsText == null) {
                        return@action147
                    }
                    if (plain.isNotEmpty()) {
                        cachedTimedLyrics = parsed
                        cachedPlainLyrics = plain
                    }
                    bindLyrics(parsed, plain)
                    if (uiActive) {
                        updateProgress()
                    }
                })
            } catch (ignored: Exception) {
                if (!Thread.currentThread().isInterrupted()) {
                    ui({
                        if (mediaRequest == requestId && portraitHeader != null) {
                            portraitHeader!!.showCoverOnly(true)
                        }
                    })
                }
            }
        })
    }

    fun changed() {
        releaseUnusedFolderGrants()
        if (deck == null || !uiActive) {
            return
        }
        val current: Track? = deck!!.current()
        if (page.equals("歌词") && current !== rendered) {
            if (current == null || rendered == null) {
                render()
            } else {
                bindPlayer(current, true)
                update()
            }
        } else {
            update()
        }
        if (!deck!!.message.isEmpty() && !deck!!.message.equals(lastPlaybackMessage)) {
            toast(deck!!.message)
        }
        lastPlaybackMessage = deck!!.message
    }

    fun time(ms: Int): String {
        return String.format(Locale.ROOT, "%d:%02d", ms / 60000, (ms / 1000) % 60)
    }

    fun setChanged(v: TextView?, value: String) {
        if (v != null && !TextUtils.equals(v.getText(), value)) {
            v.setText(value)
        }
    }

    fun displayStatus(): String {
        if (deck == null) {
            return "尚未选择歌曲"
        }
        val raw: String = deck!!.playbackStatus()
        if ("正在读取音频…".equals(raw)) {
            val since: Long = deck!!.loadingSince()
            if (since > 0) {
                val elapsed: Long = android.os.SystemClock.elapsedRealtime() - since
                if (elapsed >= 0 && elapsed < 200) {
                    timer.removeCallbacks(statusRefresh)
                    timer.postDelayed(statusRefresh, 200 - elapsed)
                    return "正在播放"
                }
            }
        }
        return raw
    }
    private val statusRefresh: Runnable = Runnable {
        if (uiActive) {
            update()
        }
    }

    fun update() {
        val t: Track? = (if (deck == null) null else deck!!.current())
        if (miniCover != null) {
            thumbnail(miniCover!!, t)
        }
        setChanged(mini, (if (t == null) "尚未播放" else t.title()))
        setChanged(miniDetail, (if (t == null) "选择歌曲开始播放" else displayStatus() + " · " + detail(t)))
        setChanged(play, (if (deck != null && deck!!.want) "暂停" else "播放"))
        if (queuePanel != null) {
            queuePanel!!.refresh(false)
        }
        updateSongMarkers(t)
        if (playSymbol != null) {
            val active: Boolean = deck != null && deck!!.want
            val kind: String = if (active) "pause" else "play"
            val symbol = playSymbol?.drawable
            if (symbol !is Glyph || kind != symbol.kind) {
                playSymbol!!.setImageDrawable(Glyph(kind, (if (seek == null) INK else onAccent)))
                playIcon!!.setContentDescription((if (active) "暂停" else "播放"))
            }
        }
        updateProgress()
    }

    private fun showClock(position: Int, duration: Int, status: String) {
        val total: String = (if (duration > 0) time(duration) else "--:--")
        if (elapsedText == null) {
            setChanged(clockText, time(position) + " / " + total + " · " + status)
        } else {
            setChanged(elapsedText, time(position))
            setChanged(durationText, total)
            setChanged(clockText, (if ("正在播放".equals(status)) "" else status))
        }
    }

    private fun updateProgress() {
        timer.removeCallbacks(tick)
        if (deck == null) {
            return
        }
        if (seek == null) {
            if (miniProgress == null) {
                return
            }
            val duration: Int = (if (deck!!.current() == null) 0 else deck!!.duration())
            val position: Int = (if (duration > 0) Math.max(0, deck!!.position()) else 0)
            miniProgress!!.setLevel((if (duration > 0) (Math.min(10000L, 10000L * position / duration)).toInt() else 0))
            if (uiActive && duration > 0 && deck!!.advanceClock()) {
                timer.postDelayed(tick, 1000L)
            }
            return
        }
        val pos: Int = deck!!.position()
        val duration: Int = deck!!.duration()
        if (!seeking) {
            seek!!.setEnabled(duration > 0)
            seek!!.setMax(Math.max(1, duration))
            seek!!.setProgress((if (duration > 0) pos else 0))
            showClock(pos, duration, displayStatus())
        }
        if (lines.isNotEmpty()) {
            val cur: Int? = lines.floorKey(pos)
            highlightLyric((if (cur == null) -1 else cur))
        }
        if (uiActive && deck!!.advanceClock()) {
            val delay: Int = (if (deck!!.playing()) nextUpdate(pos, lines.higherKey(pos)) else 1000)
            timer.postDelayed(tick, (delay).toLong())
        }
    }
    @JvmField var lyricScroll: ScrollView? = null
    @JvmField var activeLyric: Int? = null
    @JvmField val lyricRanges: MutableMap<Int, IntArray> = HashMap<Int, IntArray>()
    @JvmField val lyricBold = android.text.style.StyleSpan(Typeface.BOLD)
    @JvmField val lyricMedium = android.text.style.TypefaceSpan("sans-serif-medium")
    @JvmField val activeOriginalSize = android.text.style.RelativeSizeSpan(22f / 16f)
    @JvmField val activeTranslationSize = android.text.style.RelativeSizeSpan(19f / 14f)
    @JvmField var lyricAccent: android.text.style.ForegroundColorSpan? = null

    fun highlightLyric(stamp: Int) {
        if (activeLyric != null && activeLyric == stamp) {
            seekJump = false
            return
        }
        val target: TextView = lyricsText!!
        if (lyricRanges.isEmpty()) {
            val text = android.text.SpannableStringBuilder()
            for (row in lines.entries) {
                val start: Int = text.length
                val value: String = row.value
                text.append(value)
                val split: Int = value.indexOf('\n')
                val translation: Int = (if (split >= 0 && split + 1 < value.length) start + split + 1 else -1)
                if (translation >= 0) {
                    text.setSpan(android.text.style.RelativeSizeSpan(14f / 16f), translation, text.length, 33)
                }
                lyricRanges.put(row.key, intArrayOf(start, text.length, translation))
                if (!row.key.equals(lines.lastKey())) {
                    text.append("\n\n")
                    text.setSpan(android.text.style.AbsoluteSizeSpan(Math.round(target.getResources().getDisplayMetrics().scaledDensity * 16) + dp(4f)), text.length - 1, text.length, 33)
                }
            }
            val half: Int = lyricScroll!!.getHeight() / 2
            target.setPadding(dp(12f), half, dp(12f), half)
            target.setGravity((Gravity.TOP or Gravity.CENTER_HORIZONTAL))
            target.setTextSize(16f)
            target.setTextColor(lyricMuted)
            target.setText(text, TextView.BufferType.SPANNABLE)
            lyricAccent = android.text.style.ForegroundColorSpan(INK)
        }
        val text: android.text.Spannable = (target.getText() as android.text.Spannable)
        text.removeSpan(lyricBold)
        text.removeSpan(lyricMedium)
        text.removeSpan(lyricAccent)
        text.removeSpan(activeOriginalSize)
        text.removeSpan(activeTranslationSize)
        val previous: Int? = activeLyric
        activeLyric = stamp
        val range: IntArray? = lyricRanges.get(stamp)
        if (range == null || range[0] == range[1]) {
            lyricMarker!!.setVisibility(View.INVISIBLE)
            centerLyric(stamp, false)
            seekJump = false
            return
        }
        val originalEnd: Int = (if (range[2] < 0) range[1] else range[2] - 1)
        if (originalEnd > range[0]) {
            text.setSpan(lyricBold, range[0], originalEnd, 33)
            text.setSpan(activeOriginalSize, range[0], originalEnd, 33)
        }
        if (range[2] >= 0) {
            text.setSpan(lyricMedium, range[2], range[1], 33)
            text.setSpan(activeTranslationSize, range[2], range[1], 33)
        }
        text.setSpan(lyricAccent, range[0], range[1], 33)
        val adjacent: Boolean = previous != null && previous >= 0 && Integer.valueOf(stamp).equals(lines.higherKey(previous))
        centerLyric(stamp, adjacent && !seekJump)
        seekJump = false
    }
    @JvmField var seekJump: Boolean = false

    fun lyricAtTouch(x: Float, contentY: Float): Int {
        if (lyricsText == null || lyricRanges.isEmpty()) {
            return -1
        }
        val layout: android.text.Layout? = lyricsText!!.getLayout()
        if (layout == null) {
            return -1
        }
        val y: Int = Math.round(contentY) - lyricsText!!.getPaddingTop()
        if (y < 0 || y > layout.getHeight()) {
            return -1
        }
        val line: Int = layout.getLineForVertical(y)
        val offset: Int = layout.getOffsetForHorizontal(line, Math.max(0f, x - lyricsText!!.getPaddingLeft()))
        for (e in lyricRanges.entries) {
            val r: IntArray = e.value
            if (offset >= r[0] && offset <= r[1]) {
                return e.key
            }
        }
        return -1
    }

    fun centerLyric(stamp: Int, animate: Boolean) {
        if (lyricManualUntil > 0 && android.os.SystemClock.elapsedRealtime() < lyricManualUntil && !seekJump) {
            return
        }
        val target: TextView = lyricsText!!
        val range: IntArray? = lyricRanges.get((if (stamp < 0) lines.firstKey() else stamp))
        if (range == null) {
            return
        }
        val scroll: ScrollView = lyricScroll!!
        val requestId: Int = mediaRequest
        stopLyricMotion()
        target.getViewTreeObserver().addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {

            override fun onPreDraw(): Boolean {
                target.getViewTreeObserver().removeOnPreDrawListener(this)
                val layout: android.text.Layout? = target.getLayout()
                if (layout != null && target === lyricsText && requestId == mediaRequest && activeLyric != null && activeLyric == stamp) {
                    val first: Int = layout.getLineTop(layout.getLineForOffset(range[0]))
                    val last: Int = layout.getLineBottom(layout.getLineForOffset(Math.max(range[0], range[1] - 1)))
                    val y: Int = Math.max(0, target.getPaddingTop() + (first + last - scroll.getHeight()) / 2)
                    if (stamp >= 0 && range[1] > range[0]) {
                        lyricMarker!!.animate().cancel()
                        lyricMarker!!.setTranslationY((target.getPaddingTop() + last + dp(2f)).toFloat())
                        lyricMarker!!.setVisibility(View.VISIBLE)
                        lyricMarker!!.setAlpha(1f)
                        if (animate && uiActive) {
                            lyricMarker!!.setAlpha(0f)
                            lyricMarker!!.animate().alpha(1f).setDuration(120L).start()
                        }
                    }
                    stopLyricMotion()
                    if (animate && uiActive && Math.abs(y - scroll.getScrollY()) < scroll.getHeight()) {
                        lyricMotion = android.animation.ValueAnimator.ofInt(scroll.getScrollY(), y)
                        lyricMotion!!.setDuration(170L)
                        lyricMotion!!.setInterpolator(android.view.animation.DecelerateInterpolator())
                        lyricMotion!!.addUpdateListener({ a -> scroll.scrollTo(0, (a.animatedValue as Int)) })
                        lyricMotion!!.start()
                    } else {
                        scroll.scrollTo(0, y)
                    }
                }
                return true
            }
        })
    }
    @JvmField val tick: Runnable = Runnable {
        if (uiActive) {
            updateProgress()
        }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.getAction() == MotionEvent.ACTION_DOWN) {
            remoteUi.touch()
        }
        return super.dispatchTouchEvent(event)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (root != null && remoteUi.key(event)) {
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onBackPressed() {
        if (queueOpen) {
            toggleQueue()
            return
        }
        if (remoteSeeking) {
            remoteSeeking = false
            seeking = false
            update()
            return
        }
        if (selecting) {
            selecting = false
            chosen.clear()
            render()
            return
        }
        if (page.equals("服务器") && !serverSearch.isEmpty()) {
            serverSearch = ""
            render()
            return
        }
        if (page.equals("歌词")) {
            go(returnPage)
        } else if (page.equals("服务器") && !remoteTitle.isEmpty()) {
            loadAlbums(albumOffset)
        } else if (!page.equals("本地")) {
            go("本地")
        } else if (query.isNotEmpty()) {
            query = ""
            render()
        } else if (group.isNotEmpty()) {
            group = ""
            render()
        } else {
            super.onBackPressed()
        }
    }

    companion object {

        @JvmStatic
        fun scheduledNight(now: Calendar): Boolean {
            val hour: Int = now.get(Calendar.HOUR_OF_DAY)
            return hour < 7 || hour >= 19
        }

        @JvmStatic
        fun nextBoundary(now: Calendar): Long {
            val end: Calendar = (now.clone() as Calendar)
            val hour: Int = now.get(Calendar.HOUR_OF_DAY)
            if (hour >= 19) {
                end.add(Calendar.DATE, 1)
            }
            end.set(Calendar.HOUR_OF_DAY, (if (hour < 7 || hour >= 19) 7 else 19))
            end.set(Calendar.MINUTE, 0)
            end.set(Calendar.SECOND, 0)
            end.set(Calendar.MILLISECOND, 0)
            return end.getTimeInMillis()
        }
        @JvmField val scanLock = Any()
        @JvmField val scanSerial = java.util.concurrent.atomic.AtomicInteger()
        const val INDEX = "0ABCDEFGHIJKLMNOPQRSTUVWXYZ#"

        @JvmStatic
        fun indexRank(title: String): Int {
            return INDEX.indexOf(initial(title))
        }

        @JvmStatic
        fun initial(title: String): String {
            if (title.isEmpty()) {
                return "#"
            }
            val first: String = title.substring(0, 1).uppercase(Locale.ROOT)
            val letter: Char = first[0]
            if (letter >= '0' && letter <= '9') {
                return "0"
            }
            if (letter >= 'A' && letter <= 'Z') {
                return java.lang.String.valueOf(letter)
            }
            try {
                val bytes: ByteArray = first.toByteArray(charset("GB2312"))
                if (bytes.size != 2) {
                    return "#"
                }
                val code: Int = ((bytes[0].toInt() and 255)) * 256 + ((bytes[1].toInt() and 255)) - 65536
                val boundaries: IntArray = intArrayOf(-20319, -20284, -19776, -19219, -18711, -18527, -18240, -17923, -17418, -16475, -16213, -15641, -15166, -14923, -14915, -14631, -14150, -14091, -13319, -12839, -12557, -11848, -11056)
                val letters = "ABCDEFGHJKLMNOPQRSTWXYZ"
                if (code < boundaries[0] || code > -10247) {
                    return "#"
                }
                for (i in boundaries.size - 1 downTo 0) {
                    if (code >= boundaries[i]) {
                        return letters.substring(i, i + 1)
                    }
                }
            } catch (ignored: Exception) {
            }
            return "#"
        }
        private const val UNMARKED = 0
        private const val PLAYING = 1
        private const val PAUSED = 2
        private const val WAITING = 3

        @JvmStatic
        fun letterPosition(tracks: List<Track>, field: String, letter: String, cache: MutableMap<String, Int>): Int {
            val hit: Int? = cache.get(letter)
            if (hit != null) {
                return hit
            }
            var pos: Int = -1
            for (i in 0 until tracks.size) {
                if (letter.equals(initial(tracks.get(i).get(field)))) {
                    pos = i
                    break
                }
            }
            cache.put(letter, pos)
            return pos
        }
        private const val EXPORT_LOG = 2
        private const val CAPSULE_PERMISSION = 3
        private const val REMOVED_GRANTS = "removedFolderGrants"

        @JvmStatic
        fun blendColor(base: Int, accent: Int, ratio: Float): Int {
            val keep: Float = 1f - ratio
            val r: Int = Math.round(Color.red(base) * keep + Color.red(accent) * ratio)
            val g: Int = Math.round(Color.green(base) * keep + Color.green(accent) * ratio)
            val b: Int = Math.round(Color.blue(base) * keep + Color.blue(accent) * ratio)
            return Color.rgb(Math.max(0, Math.min(255, r)), Math.max(0, Math.min(255, g)), Math.max(0, Math.min(255, b)))
        }

        @JvmStatic
        fun extractCoverColor(cover: Bitmap?): Int {
            if (cover == null || cover.getWidth() <= 0 || cover.getHeight() <= 0) {
                return 0
            }
            val w: Int = cover.getWidth()
            val h: Int = cover.getHeight()
            var sr: Long = 0L
            var sg: Long = 0L
            var sb: Long = 0L
            var count: Int = 0
            val hsv = FloatArray(3)
            for (y in 0 until 8) {
                val py: Int = Math.min(h - 1, y * h / 8 + h / 16)
                for (x in 0 until 8) {
                    val px: Int = Math.min(w - 1, x * w / 8 + w / 16)
                    val pixel: Int = cover.getPixel(px, py)
                    if (Color.alpha(pixel) < 200) {
                        continue
                    }
                    Color.colorToHSV(pixel, hsv)
                    if (hsv[1] < 0.14f || hsv[2] < 0.12f || hsv[2] > 0.95f) {
                        continue
                    }
                    sr += Color.red(pixel)
                    sg += Color.green(pixel)
                    sb += Color.blue(pixel)
                    count++
                }
            }
            return (if (count == 0) 0 else Color.rgb(((sr / count)).toInt(), ((sg / count)).toInt(), ((sb / count)).toInt()))
        }

        @JvmStatic
        fun nextUpdate(pos: Int, nextLine: Int?): Int {
            var delay: Int = 1000 - pos % 1000
            if (nextLine != null && nextLine > pos) {
                delay = Math.min(delay, nextLine - pos)
            }
            return Math.max(16, delay)
        }
    }
}
