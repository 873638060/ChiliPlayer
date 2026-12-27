@file:Suppress("DEPRECATION") // Keep the API 23 focus, notification and service paths.

package car.salt.player

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Bitmap
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.util.AtomicFile
import android.util.LruCache
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.ArrayDeque
import java.util.Collections
import java.util.Locale
import java.util.Random
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.Future
import kotlin.math.abs

internal class Deck : Service() {
    private companion object {
        // Serial across service instances so a new restore follows all outstanding saves.
        val writer = Executors.newSingleThreadExecutor()
        const val DISK_GAIN_LIMIT = 4096
        val STORAGE_RETRY_MS = intArrayOf(300, 1000, 2500)
        const val STORAGE_MOUNT_WINDOW_MS = 90_000L
        val PROCESS = "${Process.myPid()}-${SystemClock.elapsedRealtime()}"
        @Volatile var crashLoggerInstalled = false

        fun installCrashLogger(context: Context) {
            if (crashLoggerInstalled) return
            crashLoggerInstalled = true
            val app = context.applicationContext
            val previous = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, error ->
                try {
                    val top = error.stackTrace.firstOrNull()
                    val where = if (top == null) "未知" else "${top.className}.${top.methodName}:${top.lineNumber}"
                    Journal.eventSync(app, "进程未捕获异常，线程=${thread.name}，异常=${error.javaClass.simpleName}" +
                        "，位置=$where · 开机=${SystemClock.elapsedRealtime()} ms")
                } catch (_: Throwable) {
                    // Never mask the original crash.
                }
                previous?.uncaughtException(thread, error)
            }
        }
    }

    @JvmField val queue = ArrayList<Track>()
    @JvmField var index = 0
    @JvmField var mode = 1
    @JvmField var mark = 0
    @JvmField var restored = false
    @JvmField var revision = UUID.randomUUID().toString()
    @JvmField var ready = false
    @JvmField var want = false
    @JvmField var playbackProblem = ""
    @JvmField var message = ""
    @JvmField val explicitNext = ArrayDeque<Int>()
    @JvmField val history = ArrayDeque<Int>()
    @JvmField var appliedGainDb = 0.0
    @JvmField var change: Runnable? = null

    private var audio: SoftPlayer? = null
    private lateinit var audioManager: AudioManager
    private var hasFocus = false
    private var focusPaused = false
    private var ducked = false
    private var destroyed = false
    private var focusListener: AudioManager.OnAudioFocusChangeListener? = null
    private val gainCache = LruCache<String, JSONObject>(2048)
    private var diskGainCache: LinkedHashMap<String, JSONObject>? = null
    private var gainPending = false
    private var preparedPlayer: SoftPlayer? = null
    private var preparedTrack: Track? = null
    private var preparedCopy: File? = null
    private var requestAt = 0L
    private var gainMs = 0L
    private var duckAt = -1L
    private var gainSource = "关闭"
    private val serviceId = "$PROCESS/${SystemClock.elapsedRealtime()}"
    private var closed = false
    private val shutdownVolumes = HashSet<File>()
    private val reader = Executors.newSingleThreadExecutor()
    @Volatile private var generation = 0
    private var cached: File? = null
    private var copied = false
    private var loading = false
    private var prepareTimeout: Runnable? = null

    // Seeking or pausing invalidates a completion probe, but leaves preparation and gain reads intact.
    private var completionEpoch = 0
    private var probingEnd = false
    private var storageFailureAt = -1L
    private var storageAttempts = 0
    private var storageRetryPending = false
    private var waitForMountUntil = 0L
    private var pendingStorageSource: SourceAccess.Unavailable? = null
    private val storageRetryTask = Runnable { retryStorage(false) }

    private val noisy = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) pauseTrack()
        }
    }
    private val shutdown = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != Intent.ACTION_SHUTDOWN) return
            if (want || ready || loading) pauseForStorageInterruption("", "系统关机，已暂停并保留进度 ")
            else cancelStorageRetry()
            closeSession("系统关机")
        }
    }
    private val storage = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            SourceAccess.clearRoutes()
            val mount = StorageRoutes.observe(intent) ?: return
            val pending = pendingStorageSource
            val matches = pending?.matches(mount) == true
            if (closed && pending == null && StorageRoutes.unavailable(mount.state)) {
                if (shutdownVolumes.add(mount.root)) {
                    playbackEvent("关机后存储事件合并，${mount.label()}，首次=${mount.state}")
                }
            } else {
                shutdownVolumes.remove(mount.root)
                val match = if (pending == null) "无" else if (matches) "匹配" else "其他卷"
                playbackEvent("存储事件：${mount.state}，${mount.label()}，恢复请求=$match")
            }
            if (matches && StorageRoutes.mounted(mount.state)) {
                retryStorage(true)
                return
            }
            val track = current() ?: return
            if (StorageRoutes.unavailable(mount.state) && !storageRetryPending && (want || ready || loading)
                && !track.remote() && SourceAccess.matchesMount(this@Deck, Uri.parse(track.id()), mount)) {
                pauseForStorageInterruption("存储卷已卸载，已保留播放进度", "存储卷卸载，已暂停并保留进度 ")
            }
        }
    }

    private lateinit var session: MediaSession
    private val artworkReader = Executors.newSingleThreadExecutor()
    private var artworkTask: Future<*>? = null
    private var artworkKey: String? = null
    private var artworkRequest = 0
    private var retryArtworkAfter = 0L
    private var retriedArtwork = false
    private var artwork: Bitmap? = null
    private var defaultArtwork: Bitmap? = null
    private var publishedArtwork: Bitmap? = null
    private var publishedTrack: Track? = null
    private var publishedMetadata: MediaMetadata? = null
    private var notificationShown = false
    private var notificationPlaying = false
    private var homeVisible = false
    private var capsuleKeepsForeground = false
    private var capsule: PlaybackCapsule? = null
    private val clock = Handler(Looper.getMainLooper())
    private val retryArtwork = Runnable { if (!destroyed && want) updateArtwork(current()) }
    private val random = Random()
    private val rust = RustBridge(::playbackEvent) {
        // Resolved lazily on the diagnostics worker, after Service attachment.
        val version = packageManager.getPackageInfo(packageName, 0).versionCode
        val dir = noBackupFilesDir ?: throw IOException("No private directory")
        File(dir, "chili-jni-$version.pending")
    }
    private var observedRevision: String? = null
    private var observedOrder: IntArray? = null
    private var observedIndex = 0
    private var observedMode = 0
    private var observedPending = false
    private var strategy = QueueStrategy.RUST
    private var nextChoice: RustBridge.NextChoice? = null
    private var rustUses = 0
    private var loggedPrevious = false
    private var loggedManual = false
    private var loggedNatural = false
    private var loggedMiss = false
    private var checkpointScheduled = false
    private var queueReadFailed = false
    private val checkpoint = Runnable {
        checkpointScheduled = false
        if (advanceClock() && playing()) saveMark()
        scheduleCheckpoint()
    }

    private fun scheduleCheckpoint() {
        val needed = !destroyed && advanceClock()
        if (needed == checkpointScheduled) return
        if (needed) clock.postDelayed(checkpoint, 3000)
        else clock.removeCallbacks(checkpoint)
        checkpointScheduled = needed
    }

    inner class Link : Binder() {
        fun service(): Deck = this@Deck
    }

    override fun onBind(intent: Intent?): IBinder = Link()

    fun prefs(): SharedPreferences = getSharedPreferences("deck", 0)

    private fun openSession() {
        val previous = prefs().getString("serviceId", "").orEmpty()
        val pending = prefs().getBoolean("serviceDucked", false)
        prefs().edit().putString("serviceId", serviceId).remove("serviceDucked").commit()
        playbackEvent("播放服务创建，版本=${Journal.version(this)}，会话=$serviceId" +
            if (previous.isEmpty()) "" else "，上次未记录正常结束=$previous，上次降音未结束=$pending")
    }

    private fun closeSession(reason: String) {
        if (closed) return
        closed = true
        startup.clear()
        rust.close()
        nextChoice = null
        observedOrder = null
        playbackEvent("播放服务结束，原因=$reason，会话=$serviceId，进度=$mark ms")
        if (serviceId == prefs().getString("serviceId", "")) {
            prefs().edit().remove("serviceId").remove("serviceDucked").commit()
        }
    }

    private val duckCheck = Runnable {
        if (duckAt >= 0 && ducked && !destroyed) {
            playbackEvent("音频焦点：降音已持续 10 秒，播放中=${playing()}，引擎回读=${audio?.volumeReading() ?: "未就绪"}")
        }
    }

    private fun finishDuck(reason: String) {
        if (duckAt < 0) return
        clock.removeCallbacks(duckCheck)
        playbackEvent("音频焦点：降音持续 ${SystemClock.elapsedRealtime() - duckAt} ms，结束原因=$reason")
        duckAt = -1
        prefs().edit().remove("serviceDucked").commit()
    }

    override fun onCreate() {
        super.onCreate()
        installCrashLogger(this)
        strategy = QueueStrategy.consume(prefs())
        openSession()
        playbackEvent("队列策略：${QueueStrategy.label(strategy)}")
        audioManager = getSystemService(AUDIO_SERVICE) as AudioManager
        registerReceiver(noisy, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        registerReceiver(shutdown, IntentFilter(Intent.ACTION_SHUTDOWN))
        val filter = IntentFilter(Intent.ACTION_MEDIA_MOUNTED)
        filter.addAction(Intent.ACTION_MEDIA_UNMOUNTED)
        filter.addAction(Intent.ACTION_MEDIA_EJECT)
        filter.addAction(Intent.ACTION_MEDIA_REMOVED)
        filter.addAction(Intent.ACTION_MEDIA_BAD_REMOVAL)
        filter.addDataScheme("file")
        registerReceiver(storage, filter)
        cacheDir.listFiles { _, name -> name.startsWith("playing-") || name.startsWith("softnet-") }
            ?.forEach { it.delete() }

        writer.execute { restoreQueue() }
        session = MediaSession(this, "NewSaltCar")
        session.setFlags(3)
        session.setCallback(object : MediaSession.Callback() {
            override fun onPlay() = resumeTrack()
            override fun onPause() = pauseTrack()
            override fun onSkipToNext() = step(1, false)
            override fun onSkipToPrevious() = step(-1, false)
            override fun onSeekTo(pos: Long) = seek(pos.toInt())
            override fun onStop() = pauseTrack()
        })
        session.isActive = true
        state()
    }

    private fun restoreQueue() {
        val loaded = ArrayList<Track>()
        var selected = 0
        var position = 0
        var playMode = 1
        var rev = UUID.randomUUID().toString()
        var warning = ""
        var next: JSONArray? = null
        var past: JSONArray? = null
        var sequence: JSONArray? = null
        try {
            val snapshot = Store.readJson(this, "deck-snapshot")
            if (snapshot !is JSONObject) {
                loaded.addAll(Track.unpack(Library.load(this, "queue")))
                selected = prefs().getInt("index", 0)
                position = prefs().getInt("mark", 0)
                playMode = prefs().getInt("mode", 1)
            } else {
                loaded.addAll(Track.unpack(snapshot.getJSONArray("queue")))
                sequence = snapshot.optJSONArray("order")
                rev = snapshot.getString("revision")
                selected = snapshot.optInt("index")
                position = snapshot.optInt("mark")
                playMode = snapshot.optInt("mode", 1)
                next = snapshot.optJSONArray("next")
                past = snapshot.optJSONArray("history")
                // A checkpoint is optional. Its failure must not discard a valid queue order.
                try {
                    val saved = Store.readPosition(this, rev, loaded.size)
                    if (saved != null) {
                        selected = saved.getInt("index")
                        position = saved.getInt("mark")
                        playMode = saved.getInt("mode")
                        if (saved.has("next")) next = saved.getJSONArray("next")
                        if (saved.has("history")) past = saved.getJSONArray("history")
                    }
                } catch (_: IOException) {
                    Journal.event(this, "播放进度异常，沿用队列快照中的进度和顺序")
                }
            }
        } catch (e: Exception) {
            warning = "播放记录读取失败，已保留原文件"
            Journal.event(this, "$warning · ${e.javaClass.simpleName}")
        }
        clock.post {
            if (destroyed || closed) return@post
            queueReadFailed = warning.isNotEmpty()
            if (queueReadFailed) {
                loaded.clear()
                startup.clear()
            }
            queue.addAll(loaded)
            index = selected.coerceAtMost(queue.lastIndex).coerceAtLeast(0)
            mark = position.coerceAtLeast(0)
            mode = playMode.coerceIn(0, 2)
            revision = rev
            restoreIndices(explicitNext, next)
            restoreIndices(history, past)
            restored = true
            if (queueReadFailed) resetOrder(mode == 1, index)
            else restoreOrder(sequence)
            message = warning
            Journal.event(this, "恢复播放队列 ${queue.size} 首，进度 $mark ms")
            SoftPlayer.warmup(this)
            drainStartup()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            "toggle" -> toggle()
            "next" -> step(1, false)
        }
        return START_NOT_STICKY
    }

    // Main looper only. Never replay a truncated sequence against the wrong queue.
    private val startup = ArrayDeque<Runnable>()
    private var overflow = false
    private var replaying = false
    private var savePending = false
    private var listPending = false
    private var startupTrigger = ""

    private fun defer(command: Runnable): Boolean {
        if (closed || destroyed) return true
        if (restored) return false
        if (!overflow) {
            if (startup.size < 32) startup.addLast(command)
            else {
                startup.clear()
                overflow = true
                playbackEvent("恢复前操作过多，已取消待处理指令")
            }
        }
        return true
    }

    private fun drainStartup() {
        if (startup.isEmpty()) {
            state()
            return
        }
        // Apply edits in arrival order, but take focus and open only the final track.
        replaying = true
        try {
            while (startup.isNotEmpty()) startup.removeFirst().run()
        } finally {
            replaying = false
        }
        if (savePending) persist(listPending)
        invalidateOrder()
        if (want) {
            want = false
            resumeTrack(startupTrigger)
        } else state()
    }

    fun current(): Track? = queue.getOrNull(index)
    fun playing() = ready && audio?.isPlaying() == true
    fun audioSpec() = if (ready) audio?.audioSpec().orEmpty() else ""
    fun loadingSince() = requestAt
    fun softwareFrames() = audio?.decodedFrames() ?: 0
    fun position() = if (ready && !probingEnd) audio?.getCurrentPosition() ?: mark else mark

    fun duration(): Int {
        val actual = if (ready) audio?.getDuration() ?: 0 else 0
        return if (actual > 0) actual else (current()?.data?.optInt("duration", 0) ?: 0).coerceAtLeast(0)
    }

    fun restoreIndices(target: ArrayDeque<Int>, values: JSONArray?) {
        if (values == null) return
        val seen = if (target === explicitNext) HashSet<Int>() else null
        for (i in 0 until values.length()) {
            val value = values.optInt(i, -1)
            if (value !in queue.indices) continue
            if (seen != null && (value == index || !seen.add(value))) continue
            target.add(value)
            if (seen == null && target.size > 256) target.removeFirst()
        }
    }

    @Throws(Exception::class)
    fun positionState(): JSONObject = JSONObject()
        .put("revision", revision).put("index", index).put("mark", mark).put("mode", mode)
        .put("next", JSONArray(explicitNext)).put("history", JSONArray(history))

    fun seek(p: Int) {
        if (defer { seek(p) }) return
        completionEpoch++
        mark = p.coerceAtLeast(0)
        if (ready && !probingEnd) audio?.seekTo(mark)
        persist(false)
        // END has stopped this stream. Reopen at the new mark only with play intent and focus.
        if (probingEnd && want && !focusPaused) resumeTrack("中断后定位")
        else state()
    }

    fun saveMark() {
        if (closed || destroyed) return
        mark = position()
        persist(false)
    }

    fun persist(list: Boolean) {
        if (!restored || closed || destroyed || queueReadFailed) return
        if (replaying) {
            savePending = true
            listPending = listPending || list
            return
        }
        val rev = revision
        val idx = index
        val mk = mark
        val md = mode
        val size = queue.size
        val nextCopy = ArrayList(explicitNext)
        val histCopy = ArrayList(history)
        val orderCopy = if (list) ArrayList(order) else null
        val queueCopy = if (list) ArrayList(queue) else null
        writer.execute {
            try {
                val snapshot = JSONObject().put("revision", rev).put("index", idx).put("mark", mk).put("mode", md)
                    .put("next", JSONArray(nextCopy)).put("history", JSONArray(histCopy))
                if (queueCopy != null) snapshot.put("queue", Track.pack(queueCopy)).put("order", JSONArray(orderCopy))
                val data = snapshot.toString().toByteArray(Charsets.UTF_8)
                if (list) Store.save(this, "deck-snapshot", data)
                else Store.savePosition(this, rev, size, data)
            } catch (e: Exception) {
                Journal.event(this, "播放记录保存失败 · ${e.javaClass.simpleName}")
                clock.post {
                    if (!destroyed) {
                        message = "播放记录尚未保存，请检查存储空间"
                        state()
                    }
                }
            }
        }
    }

    private fun invalidateOrder() {
        observedOrder = null
        nextChoice = null
    }

    fun saveList() {
        if (closed || destroyed) return
        invalidateOrder()
        revision = UUID.randomUUID().toString()
        persist(true)
    }

    // queue stays in source order. All navigation and display use these source indices.
    @JvmField val order = ArrayList<Int>()

    private fun resetOrder(shuffle: Boolean, first: Int, generator: Random = random) {
        invalidateOrder()
        order.clear()
        for (i in queue.indices) order.add(i)
        if (shuffle && order.isNotEmpty()) {
            Collections.shuffle(order, generator)
            Collections.swap(order, 0, order.indexOf(first))
        }
        placePending()
    }

    private fun placePending() {
        if (explicitNext.isEmpty()) return
        explicitNext.removeFirstOccurrence(index)
        order.removeAll(HashSet(explicitNext))
        order.addAll(order.indexOf(index) + 1, explicitNext)
    }

    fun restoreOrder(saved: JSONArray?) {
        invalidateOrder()
        order.clear()
        if (saved != null && saved.length() == queue.size) {
            val seen = BooleanArray(queue.size)
            for (i in 0 until saved.length()) {
                val n = saved.optInt(i, -1)
                if (n !in seen.indices || seen[n]) break
                seen[n] = true
                order.add(n)
            }
        }
        if (order.size != queue.size) {
            resetOrder(mode == 1, index)
            saveList()
        }
    }

    fun cursor(): Int {
        if (order.size != queue.size) resetOrder(mode == 1, index)
        return order.indexOf(index)
    }

    fun cycleMode() {
        if (defer(::cycleMode)) return
        val seed = if (mode == 0) random.nextLong() else 0L
        val edit = if (mode == 0) beforeEdit(RustBridge.ENTER_SHUFFLE, 0, queue.size, seed)
                   else beforeEdit(RustBridge.CYCLE, 0)
        mode = (mode + 1) % 3
        if (mode != 2) resetOrder(mode == 1, index, if (mode == 1) Random(seed) else random)
        mark = position()
        saveList()
        afterEdit(edit)
        state()
    }

    fun shuffle(tracks: List<Track>) = replace(tracks, 0, true)

    fun replace(tracks: List<Track>, selected: Int) = replace(tracks, selected, false)

    private fun replace(tracks: List<Track>, selected: Int, shuffleAll: Boolean) {
        if (closed || destroyed || tracks.isEmpty()) return
        if (!restored) {
            if (overflow) return
            val selection = ArrayList(tracks)
            defer { replace(selection, selected, shuffleAll) }
            return
        }
        // Use one independent stream per shuffle, whether diagnostics run or not.
        // Random play draws the starting item before Fisher-Yates uses that stream.
        val shuffled = shuffleAll || mode == 1
        val seed = if (shuffled) random.nextLong() else 0L
        val generator = if (shuffled) Random(seed) else random
        val first = if (shuffleAll) generator.nextInt(tracks.size) else selected.coerceIn(tracks.indices)
        val edit = beforeEdit(if (shuffleAll) RustBridge.SHUFFLE_ALL else RustBridge.REPLACE,
            if (shuffleAll) 0 else first, tracks.size, seed)
        if (shuffleAll) mode = 1
        release()
        queue.clear()
        queue.addAll(tracks)
        explicitNext.clear()
        history.clear()
        index = first
        mark = 0
        resetOrder(shuffled, index, generator)
        saveList()
        afterEdit(edit)
        resumeTrack("手动选曲")
    }

    fun shift(values: ArrayDeque<Int>, at: Int, delta: Int) {
        val copy = ArrayDeque(values)
        values.clear()
        for (n in copy) {
            if (delta < 0 && n == at) continue
            values.add(if (n >= at) n + delta else n)
        }
    }

    fun insert(t: Track) {
        if (defer { insert(t) }) return
        val pos = cursor()
        var at = -1
        var from = -1
        val key = t.mediaKey()
        for (i in pos + 1 until order.size) {
            if (queue[order[i]].mediaKey() == key) {
                from = i
                at = order[i]
                break
            }
        }
        // Match media on the host. Only the matched source index crosses JNI.
        val edit = beforeEdit(RustBridge.INSERT, at)
        if (from >= 0) order.removeAt(from)
        if (at < 0) {
            at = if (queue.isEmpty()) 0 else index + 1
            shift(explicitNext, at, 1)
            shift(history, at, 1)
            for (i in order.indices) if (order[i] >= at) order[i]++
            queue.add(at, t)
        }
        order.add(pos + 1, at)
        if (pos >= 0) {
            explicitNext.removeFirstOccurrence(at)
            explicitNext.addFirst(at)
        }
        mark = position()
        saveList()
        afterEdit(edit)
        state()
    }

    private fun stopQueue() {
        release()
        mark = 0
        want = false
        abandonFocus()
        stopForeground(true)
        notificationShown = false
    }

    fun clearQueue() {
        if (defer(::clearQueue)) return
        val edit = beforeEdit(RustBridge.CLEAR, 0)
        stopQueue()
        queue.clear()
        order.clear()
        explicitNext.clear()
        history.clear()
        index = 0
        saveList()
        afterEdit(edit)
        state()
    }

    fun remove(n: Int) {
        if (defer { remove(n) } || n !in queue.indices) return
        val edit = beforeEdit(RustBridge.REMOVE, n)
        val pos = cursor()
        mark = position()
        queue.removeAt(n)
        order.remove(n)
        for (i in order.indices) if (order[i] > n) order[i]--
        shift(explicitNext, n, -1)
        shift(history, n, -1)
        if (n == index) {
            stopQueue()
            index = if (order.isEmpty()) 0 else order[pos % order.size]
            explicitNext.removeFirstOccurrence(index)
        } else if (n < index) index--
        saveList()
        afterEdit(edit)
        state()
    }

    fun select(n: Int) = select(n, "手动选曲", RustBridge.SELECT)

    private fun select(n: Int, trigger: String, op: Int) {
        if (defer { select(n, trigger, op) } || n !in queue.indices) return
        val edit = beforeEdit(op, n)
        if (n != index) recordHistory()
        activate(n, trigger, edit)
    }

    private fun recordHistory() {
        history.addLast(index)
        while (history.size > 256) history.removeFirst()
    }

    private fun activate(n: Int, trigger: String, edit: RustBridge.Step?) {
        release()
        index = n
        mark = 0
        explicitNext.removeFirstOccurrence(n)
        if (explicitNext.isNotEmpty()) {
            placePending()
            saveList()
        } else saveMark()
        afterEdit(edit)
        resumeTrack(trigger)
    }

    fun nextIndex(): Int {
        val pos = cursor()
        val candidate = verifiedNext(pos, false)
        return if (candidate >= 0) candidate else nextIndex(pos, false)
    }

    private fun nextIndex(pos: Int, finished: Boolean): Int {
        if (pos < 0) return -1
        if (finished && mode == 2 && explicitNext.isEmpty()) return index
        if (pos + 1 < order.size) return order[pos + 1]
        // Stable round boundary preview, including across process restarts.
        if (mode == 1 && pos > 0) return order[Random(revision.hashCode().toLong()).nextInt(pos)]
        return order[0]
    }

    private fun beforeEdit(op: Int, arg: Int, newSize: Int = -1, seed: Long = 0L): RustBridge.Step? {
        if (replaying || !rust.enabled() || destroyed || order.size != queue.size
            || newSize > RustBridge.MAX_EDIT_SIZE) return null
        if (op == RustBridge.INSERT && arg < 0 && order.size >= RustBridge.MAX_EDIT_SIZE) return null
        val before = RustBridge.snapshot(index, mode, order, explicitNext, history) ?: return null
        return RustBridge.Step(op, arg, revision.hashCode(), before, newSize, seed)
    }

    private fun afterEdit(edit: RustBridge.Step?) {
        if (edit != null) compareQueue(edit)
    }

    // A progress update never copies the queue. Restore checks both reconciled records.
    private fun compareQueue(edit: RustBridge.Step?) {
        if (!restored || destroyed || !rust.enabled() || order.size != queue.size || order.size > 1_000_000) {
            nextChoice = null
            return
        }
        val step = if (edit == null && observedOrder == null && order.isNotEmpty())
            beforeEdit(RustBridge.RESTORE, 0) else edit
        val pending = explicitNext.isNotEmpty()
        if (observedOrder?.size != order.size || revision != observedRevision) {
            observedOrder = order.toIntArray()
            observedRevision = revision
        } else if (step == null && index == observedIndex && mode == observedMode && pending == observedPending) {
            return
        }
        observedIndex = index
        observedMode = mode
        observedPending = pending
        val pos = order.indexOf(index)
        val manual = nextIndex(pos, false)
        val natural = nextIndex(pos, true)
        val after = if (step == null) null else RustBridge.snapshot(index, mode, order, explicitNext, history)
        if (strategy == QueueStrategy.RUST && after != null && pos >= 0) {
            nextChoice = rust.compareForUse(revision, index, mode, pending, observedOrder,
                pos, manual, natural, step, after)
        } else {
            nextChoice = null
            rust.compare(index, mode, pending, revision.hashCode(), observedOrder,
                pos, manual, natural, step, after)
        }
    }

    fun queueStrategy() = strategy
    fun rustNextUses() = rustUses
    fun hasRustNext() = verifiedNext(order.indexOf(index), false) >= 0

    private fun verifiedNext(pos: Int, finished: Boolean): Int {
        if (strategy != QueueStrategy.RUST || closed || destroyed || nextChoice == null
            || observedOrder?.size != order.size || order.size != queue.size) return -1
        return rust.verifiedNext(nextChoice, revision, index, mode, explicitNext.isNotEmpty(), observedOrder, pos, finished)
    }

    private fun chooseNext(pos: Int, finished: Boolean): Int {
        if (strategy != QueueStrategy.RUST) return nextIndex(pos, finished)
        val next = verifiedNext(pos, finished)
        if (next < 0) {
            if (!loggedMiss) {
                loggedMiss = true
                playbackEvent("下一首由 Kotlin 计算，" + if (rust.enabled()) "当前队列尚无已核对结果" else "Rust 已停用")
            }
            return nextIndex(pos, finished)
        }
        rustUses++
        if (if (finished) !loggedNatural else !loggedManual) {
            playbackEvent("已采用 Rust 下一首，触发=" + if (finished) "自动续播" else "手动切歌")
            if (finished) loggedNatural = true else loggedManual = true
        }
        return next
    }

    fun step(delta: Int, finished: Boolean) {
        if (finished && !restored) return
        if (defer { step(delta, finished) } || queue.isEmpty()) return
        val pos = cursor()
        if (delta < 0) {
            val edit = beforeEdit(RustBridge.PREVIOUS, 0)
            // Read the history exactly once before consuming it. A read-only preview never pops it.
            val tail = history.peekLast() ?: -1
            val candidate = if (strategy == QueueStrategy.RUST && !closed && !destroyed &&
                observedOrder?.size == order.size && order.size == queue.size
            ) rust.verifiedPrevious(nextChoice, revision, index, mode, explicitNext.isNotEmpty(),
                observedOrder, pos, tail) else -1
            val previous = when {
                candidate >= 0 -> candidate
                tail >= 0 -> tail
                else -> order[(pos + order.size - 1) % order.size]
            }
            if (history.isNotEmpty()) history.removeLast()
            if (candidate >= 0 && !loggedPrevious) {
                loggedPrevious = true
                playbackEvent("已采用 Rust 上一首")
            }
            if (mode == 1 && previous != index && order.indexOf(previous) != pos - 1) {
                order.remove(previous)
                order.add(order.indexOf(index), previous)
                saveList()
            }
            activate(previous, "手动切歌", edit)
            return
        }
        val next = chooseNext(pos, finished)
        val trigger = if (finished) "自动续播" else "手动切歌"
        if (mode == 1 && pos == order.lastIndex && order.size > 1) {
            // The previous revision picks the first track. The new seed orders the rest.
            val seed = random.nextLong()
            val edit = if (explicitNext.isEmpty()) beforeEdit(
                if (finished) RustBridge.AUTO_ROUND else RustBridge.NEXT_ROUND, 0, queue.size, seed
            ) else null
            resetOrder(true, next, Random(seed))
            recordHistory()
            release()
            index = next
            mark = 0
            saveList()
            afterEdit(edit)
            resumeTrack(trigger)
            return
        }
        select(next, trigger, if (finished) RustBridge.AUTO else RustBridge.NEXT)
    }

    fun toggle() {
        if (defer(::toggle)) return
        if (want) pauseTrack() else resumeTrack()
    }

    fun pauseTrack() {
        if (defer(::pauseTrack)) return
        if (replaying) {
            want = false
            saveMark()
            return
        }
        completionEpoch++
        if (storageFailureAt >= 0) {
            release()
            message = ""
        } else cancelStorageRetry()
        want = false
        audio?.pause()
        saveMark()
        abandonFocus()
        Journal.event(this, "暂停播放，进度 $mark ms")
        if (!capsuleKeepsForeground) stopForeground(false)
        state()
    }

    private fun playbackEvent(event: String) {
        Journal.event(this, "$event · 开机=${SystemClock.elapsedRealtime()} ms")
    }

    private fun takeFocus(): Boolean {
        if (hasFocus && !focusPaused) return true
        if (focusListener != null) abandonFocus()
        val request = object : AudioManager.OnAudioFocusChangeListener {
            override fun onAudioFocusChange(change: Int) {
                clock.post { if (focusListener === this) focusChanged(change) }
            }
        }
        val result = audioManager.requestAudioFocus(request, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
        val granted = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        playbackEvent("音频焦点：申请媒体播放，结果=" + if (granted) "获准" else "未获准")
        if (!granted) return false
        focusListener = request
        finishDuck("重新申请获准")
        hasFocus = true
        focusPaused = false
        ducked = false
        return true
    }

    private fun abandonFocus() {
        finishDuck("释放焦点")
        if (hasFocus || focusPaused || ducked) playbackEvent("音频焦点：释放")
        hasFocus = false
        focusPaused = false
        ducked = false
        val previous = focusListener
        focusListener = null
        if (previous != null) audioManager.abandonAudioFocus(previous)
        audio?.setDucking(false)
    }

    private fun applyFocusVolume(lower: Boolean) {
        val player = audio
        if (player == null || !ready) {
            if (lower) playbackEvent("音频焦点：已标记降音，等待音频就绪")
            return
        }
        if (player.setDucking(lower)) {
            val status = if (lower) "已应用降音，音乐通道增益 20%" else "已恢复音乐通道增益至 100%"
            playbackEvent("音频焦点：$status，引擎回读=${player.volumeReading()}")
        } else playbackEvent("音频焦点：" + if (lower) "降音未应用" else "音量恢复未应用")
    }

    fun focusChanged(change: Int) {
        if (destroyed || (!hasFocus && !want)) return
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS -> {
                playbackEvent("音频焦点：丢失，暂停播放")
                pauseTrack()
                return
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                completionEpoch++
                val wasPlaying = playing()
                focusPaused = true
                audio?.pause()
                saveMark()
                playbackEvent("音频焦点：临时丢失，" + if (wasPlaying && !playing()) "音乐已暂停" else "等待恢复后播放")
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                playbackEvent("音频焦点：收到可降音通知")
                if (duckAt < 0) {
                    duckAt = SystemClock.elapsedRealtime()
                    prefs().edit().putBoolean("serviceDucked", true).commit()
                    clock.postDelayed(duckCheck, 10_000)
                }
                ducked = true
                applyFocusVolume(true)
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                val wasPaused = focusPaused
                playbackEvent("音频焦点：恢复")
                hasFocus = true
                focusPaused = false
                if (ducked) applyFocusVolume(false)
                finishDuck("焦点恢复")
                ducked = false
                if (want && ready) {
                    if (probingEnd) {
                        if (wasPaused) resumeTrack("中断后恢复焦点") else state()
                        return
                    }
                    audio?.start()
                    if (wasPaused) {
                        playbackEvent("音频焦点：" + if (playing()) "音乐已恢复播放" else "恢复播放后引擎尚未进入播放状态")
                    }
                }
            }
            else -> playbackEvent("音频焦点：收到其他变化 $change")
        }
        state()
    }

    fun playbackStatus(): String = when {
        message.isNotEmpty() -> message
        current() == null -> "尚未选择歌曲"
        !want -> "已暂停"
        focusPaused -> "等待其他音频结束"
        !ready -> "正在读取音频…"
        !playing() -> "正在缓冲…"
        ducked -> "正在播放 · 暂时降低音量"
        else -> "正在播放"
    }

    fun resumeTrack() = resumeTrack("播放或续播")
    fun advanceClock() = want && ready && !focusPaused

    private fun resumeTrack(trigger: String) {
        if (defer { resumeTrack(trigger) } || storageRetryPending) return
        val track = current() ?: return
        if (replaying) {
            want = true
            startupTrigger = trigger
            return
        }
        if (!want) cancelStorageRetry()
        startTrack(track, trigger)
    }

    private fun startTrack(track: Track, trigger: String) {
        if (!takeFocus()) {
            want = false
            cancelStorageRetry()
            message = "其他应用正在使用音频，请稍后重试"
            state()
            return
        }
        if (probingEnd) release()
        if (explicitNext.removeFirstOccurrence(index)) persist(false)
        if (!ready && audio == null && !loading) requestAt = SystemClock.elapsedRealtime()
        playbackProblem = ""
        val source = if (track.remote()) "服务器" else "本地"
        val title = track.title().replace('\r', ' ').replace('\n', ' ')
        playbackEvent("${source}播放请求，队列第 ${index + 1} 首，触发=$trigger，标题=$title")
        want = true
        message = ""
        startService(Intent(this, Deck::class.java))
        if (ready) {
            audio?.setDucking(ducked)
            audio?.start()
            state()
            return
        }
        if (audio != null || loading) {
            state()
            return
        }
        prepare(track)
    }

    private fun cancelStorageRetry() {
        clock.removeCallbacks(storageRetryTask)
        storageRetryPending = false
        storageFailureAt = -1
        storageAttempts = 0
        waitForMountUntil = 0
        pendingStorageSource = null
    }

    private fun retryStorage(mounted: Boolean) {
        val track = current() ?: return
        if (destroyed || closed || track.remote()) return
        val lateMount = mounted && SystemClock.elapsedRealtime() < waitForMountUntil
        if (!storageRetryPending && !lateMount) return
        clock.removeCallbacks(storageRetryTask)
        storageRetryPending = false
        waitForMountUntil = 0
        pendingStorageSource = null
        storageAttempts = if (lateMount) STORAGE_RETRY_MS.size + 1 else storageAttempts + 1
        SourceAccess.clearRoute(Uri.parse(track.id()))
        playbackEvent("本地来源重试，队列第 ${index + 1} 首，第 $storageAttempts 次，触发=" +
            if (mounted) "存储挂载" else "短延时")
        if (lateMount) startTrack(track, "存储挂载重试") else prepare(track)
    }

    private fun sourceUnavailable(error: SourceAccess.Unavailable) {
        loading = false
        copied = false
        playbackEvent("本地来源打开失败，队列第 ${index + 1} 首，${error.details}")
        if (!want) {
            release()
            message = ""
            state()
            return
        }
        if (error.problem == SourceAccess.Problem.AUTHORIZATION) {
            failed("本地存储访问被拒绝，请检查音乐目录授权或重新授权原目录")
            return
        }
        if (error.problem == SourceAccess.Problem.FILE_MISSING) {
            failed("音乐目录可读，但找不到这首歌，请检查文件是否仍在原位置")
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (storageFailureAt < 0) storageFailureAt = now
        if (storageAttempts >= STORAGE_RETRY_MS.size) {
            val deadline = if (storageAttempts == STORAGE_RETRY_MS.size) storageFailureAt + STORAGE_MOUNT_WINDOW_MS else 0L
            failed(if (error.problem == SourceAccess.Problem.WAIT_FOR_VOLUME)
                "音乐所在存储卷尚未就绪，挂载后可重试"
                else "本地文件暂不可读，请检查存储是否就绪或文件是否仍在原位置，再重试")
            waitForMountUntil = deadline
            if (deadline > 0) pendingStorageSource = error
            return
        }
        storageRetryPending = true
        pendingStorageSource = error
        message = "正在等待存储就绪…"
        val delay = (storageFailureAt + STORAGE_RETRY_MS[storageAttempts] - now).coerceAtLeast(0L)
        playbackEvent("本地来源暂不可读，$delay ms 后重试")
        clock.postDelayed(storageRetryTask, delay)
        state()
    }

    fun gainKey(track: Track) = "${track.id()}|${track.get("mtime")}|${track.get("size")}"

    fun prepare(track: Track) {
        val key = gainKey(track)
        val useGain = prefs().getBoolean("replayGain", false)
        gainMs = 0
        gainSource = if (!useGain) "关闭" else if (track.remote()) "服务器" else "内存"
        gainPending = false
        clearPrepared()
        if (useGain && !track.remote() && gainCache.get(key) == null) {
            loading = true
            gainPending = true
            val token = generation
            val reusable = track.data.optLong("mtime") > 0 && track.data.optLong("size") > 0
            reader.execute {
                if (token != generation) return@execute
                val start = SystemClock.elapsedRealtime()
                val saved = if (reusable) readSavedGain(key) else null
                val tags = saved ?: readGain(Uri.parse(track.id()), "预读")
                val cost = SystemClock.elapsedRealtime() - start
                clock.post {
                    if (token != generation) return@post
                    gainMs = cost
                    gainSource = if (saved != null) "缓存" else if (tags != null) "文件" else "待补读"
                    gainPending = false
                    if (tags != null) gainCache.put(key, tags)
                    val player = preparedPlayer
                    val song = preparedTrack
                    if (player != null && player === audio && song != null) {
                        val copy = preparedCopy
                        clearPrepared()
                        finishPrepared(player, song, copy)
                    }
                }
                if (reusable && saved == null && tags != null && token == generation) saveGain(key, tags)
            }
        }
        openPlayer(track, null)
    }

    private fun clearPrepared() {
        preparedPlayer = null
        preparedTrack = null
        preparedCopy = null
    }

    private fun readGain(uri: Uri, stage: String): JSONObject? {
        return try {
            ReplayGain.read(this, uri)
        } catch (ex: Exception) {
            val errors = if (ex is SourceAccess.Unavailable) ex.errors else ex.javaClass.simpleName
            Journal.event(this, "ReplayGain ${stage}失败 · $errors")
            null
        }
    }

    // Called only by the serial reader.
    private fun ensureDiskGainCache(): LinkedHashMap<String, JSONObject> {
        diskGainCache?.let { return it }
        val cache = object : LinkedHashMap<String, JSONObject>(256, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, JSONObject>?): Boolean =
                size > DISK_GAIN_LIMIT
        }
        diskGainCache = cache
        val file = File(filesDir, "gain-cache-v2.json")
        if (!file.exists()) return cache
        try {
            val bytes = Library.bytes(AtomicFile(file).openRead(), 8 * 1024 * 1024)
            val entries = JSONArray(String(bytes, Charsets.UTF_8))
            for (i in 0 until entries.length()) {
                val item = entries.optJSONObject(i) ?: continue
                val key = item.optString("k", "")
                val tags = item.optJSONObject("t")
                if (key.isNotEmpty() && tags != null) cache[key] = tags
            }
        } catch (_: Exception) {}
        return cache
    }

    private fun writeDiskGainCache() {
        val cache = diskGainCache ?: return
        try {
            val entries = JSONArray()
            for ((key, tags) in cache) entries.put(JSONObject().put("k", key).put("t", tags))
            Store.write(File(filesDir, "gain-cache-v2.json"), entries.toString().toByteArray(Charsets.UTF_8))
        } catch (_: Exception) {}
    }

    private fun gainSlot(key: String) = "g${key.hashCode() and 255}"

    private fun readLegacySavedGain(key: String): JSONObject? {
        val record = getSharedPreferences("gain-v1", 0).getString(gainSlot(key), null) ?: return null
        return try {
            val entry = JSONObject(record)
            if (key == entry.optString("key")) entry.optJSONObject("tags") else null
        } catch (_: JSONException) {
            null
        }
    }

    private fun readSavedGain(key: String): JSONObject? {
        val cache = ensureDiskGainCache()
        cache[key]?.let { return it }
        val legacy = readLegacySavedGain(key) ?: return null
        cache[key] = legacy
        writeDiskGainCache()
        return legacy
    }

    private fun saveGain(key: String, tags: JSONObject) {
        ensureDiskGainCache()[key] = tags
        writeDiskGainCache()
    }

    private fun finishPrepared(p: SoftPlayer, track: Track, localCopy: File?) {
        if (audio !== p) return
        prepareTimeout?.let { clock.removeCallbacks(it) }
        loading = false
        ready = true
        if (storageAttempts > 0) playbackEvent("本地来源重试成功，队列第 ${index + 1} 首，第 $storageAttempts 次")
        cancelStorageRetry()
        message = ""
        if (localCopy != null) Journal.event(this, "兼容路径播放成功：原路径读取或解码兼容问题已绕过")
        try {
            val actual = p.getDuration()
            val old = track.data.optInt("duration", 0)
            if (actual > 0 && (old <= 0 || abs(actual - old) > 1000)) {
                track.data.put("duration", actual)
                saveList()
            }
        } catch (_: Exception) {}
        refreshGain()
        if (ducked) applyFocusVolume(true)
        playbackEvent("音频已就绪，时长 ${p.getDuration()} ms，准备耗时=${SystemClock.elapsedRealtime() - requestAt}" +
            " ms，分段毫秒：ReplayGain=$gainMs($gainSource)，${p.openingTimes()}")
        if (mark > 0) p.seekTo(mark)
        if (want && !focusPaused) p.start() else p.pause()
        state()
    }

    private fun openPlayer(track: Track, localCopy: File?) {
        try {
            val player = SoftPlayer(this)
            audio = player
            player.requestAt = requestAt
            player.setAudioStreamType(AudioManager.STREAM_MUSIC)
            player.setWakeMode(this, PowerManager.PARTIAL_WAKE_LOCK)
            player.setOnPreparedListener { p ->
                if (audio !== p) return@setOnPreparedListener
                if (gainPending) {
                    preparedPlayer = p
                    preparedTrack = track
                    preparedCopy = localCopy
                    return@setOnPreparedListener
                }
                finishPrepared(p, track, localCopy)
            }
            player.setOnCompletionListener(::completed)
            player.setOnErrorListener { p, what, extra ->
                if (p === audio) {
                    playbackProblem = p.failureReason()
                    val input = if (localCopy == null) "原始来源" else "已复制本地文件"
                    Journal.event(this, "播放失败分类=$playbackProblem，阶段=prepare/play，输入=$input，what=$what extra=$extra")
                    fallback(track)
                }
                true
            }
            when {
                track.remote() -> player.setDataSource(Server.load(this).stream(track))
                localCopy != null -> player.setDataSource(localCopy.absolutePath)
                else -> player.setDataSource(this, Uri.parse(track.id()))
            }
            val timeout = Runnable { if (audio === player && !ready) failed("读取或播放准备超时") }
            prepareTimeout = timeout
            clock.postDelayed(timeout, 30_000)
            player.prepareAsync()
            state()
        } catch (e: LinkageError) {
            Journal.event(this, "软解库加载失败 · ${e.javaClass.simpleName}")
            failed("软解库与设备架构不兼容")
        } catch (e: Exception) {
            playbackProblem = PlaybackFailure.exception(e, "打开数据源")
            Journal.event(this, "播放失败分类=$playbackProblem，阶段=打开数据源，异常=${e.javaClass.simpleName}")
            fallback(track)
        }
    }

    fun fallback(track: Track) {
        if (track.remote() || copied) {
            failed(playbackProblem.ifEmpty { "播放失败，原因尚未确定，请查看日志" })
            return
        }
        if (ready) try { saveMark() } catch (_: Exception) {}
        releaseAudio()
        copied = true
        loading = true
        val token = generation
        message = "正在兼容读取文件…"
        state()
        reader.execute {
            if (token != generation) return@execute
            val stage = "兼容文件复制"
            try {
                val original = SourceAccess.cache(this, Uri.parse(track.id())) { token != generation }
                clock.post {
                    if (token != generation) {
                        original.delete()
                        return@post
                    }
                    loading = false
                    cached = original
                    message = ""
                    Journal.event(this, "兼容文件复制成功：已复制 ${original.length()} 字节，开始解码")
                    openPlayer(track, original)
                }
            } catch (ex: SourceAccess.Unavailable) {
                clock.post { if (token == generation) sourceUnavailable(ex) }
            } catch (ex: Exception) {
                val reason = PlaybackFailure.exception(ex, stage)
                clock.post {
                    if (token != generation) return@post
                    Journal.event(this, "播放失败分类=$reason，阶段=$stage，异常=${ex.javaClass.simpleName}")
                    failed(reason)
                }
            }
        }
    }

    private fun pauseForStorageInterruption(statusMessage: String, logPrefix: String) {
        if (ready) {
            val pos = position()
            if (pos > 0 || mark == 0) mark = pos
            persist(false)
        }
        release()
        want = false
        abandonFocus()
        stopForeground(true)
        notificationShown = false
        message = statusMessage
        val track = current()
        playbackEvent("$logPrefix$mark ms" + if (track == null) "" else "，标题=${track.title()}")
        state()
    }

    private fun endDecision(current: Boolean, local: Boolean, pos: Int, dur: Int, availability: Int): Int {
        var flags = 0
        if (current) flags = flags or PlaybackEnd.CURRENT
        if (want) flags = flags or PlaybackEnd.WANT
        if (focusPaused) flags = flags or PlaybackEnd.FOCUS_PAUSED
        if (local) flags = flags or PlaybackEnd.LOCAL
        if (closed || destroyed) flags = flags or PlaybackEnd.CLOSED
        if (ready) flags = flags or PlaybackEnd.READY
        val action = PlaybackEnd.decide(flags, pos, dur, availability)
        rust.compareEnd(flags, pos, dur, availability, action)
        return action
    }

    private fun completed(p: SoftPlayer) {
        if (p !== audio || destroyed || closed || !ready) return
        val track = current()
        val pos = p.getCurrentPosition()
        val dur = duration()
        val action = endDecision(track != null, track != null && !track.remote(), pos, dur, PlaybackEnd.UNKNOWN)
        if (action == PlaybackEnd.PROBE && track != null) {
            val savedPos = if (pos > 0) pos else mark
            val token = ++completionEpoch
            val uri = Uri.parse(track.id())
            probingEnd = true
            mark = savedPos
            persist(false)
            reader.execute {
                val readable = SourceAccess.isReadable(this, uri)
                clock.post {
                    if (destroyed || closed) return@post
                    val result = endDecision(token == completionEpoch && audio === p && current() === track,
                        true, pos, dur, if (readable) PlaybackEnd.READABLE else PlaybackEnd.UNREADABLE)
                    if (result == PlaybackEnd.PRESERVE) {
                        mark = savedPos
                        persist(false)
                        release()
                        want = false
                        abandonFocus()
                        stopForeground(true)
                        notificationShown = false
                        message = "存储读取中断，已保留当前进度"
                        playbackEvent("本地播放提前中断（$savedPos/$dur ms），来源不可读，已保留进度未切歌，标题=${track.title()}")
                        state()
                        return@post
                    }
                    if (result != PlaybackEnd.ADVANCE) return@post
                    playbackEvent("本地音频提前结束（$savedPos/$dur ms），来源仍可读，继续下一首")
                    step(1, true)
                }
            }
            return
        }
        if (action == PlaybackEnd.ADVANCE) step(1, true)
    }

    private fun failed(reason: String) {
        if (ready) try { saveMark() } catch (_: Exception) {}
        release()
        want = false
        abandonFocus()
        Journal.event(this, "播放最终失败：$reason")
        message = reason
        stopForeground(true)
        notificationShown = false
        state()
    }

    fun release() {
        cancelStorageRetry()
        releaseAudio()
    }

    private fun releaseAudio() {
        probingEnd = false
        prepareTimeout?.let { clock.removeCallbacks(it) }
        prepareTimeout = null
        appliedGainDb = 0.0
        releaseGain()
        generation++
        gainPending = false
        clearPrepared()
        loading = false
        copied = false
        ready = false
        audio?.release()
        audio = null
        cached?.delete()
        cached = null
    }

    fun releaseGain() {}

    fun refreshGain() {
        val player = audio ?: return
        if (!ready) return
        val track = current()
        if (!prefs().getBoolean("replayGain", false) || track == null) {
            applyGain(player, null)
            return
        }
        if (track.remote()) {
            applyGain(player, track.data.optJSONObject("replayGain"))
            return
        }
        val key = gainKey(track)
        val memory = gainCache.get(key)
        if (memory != null) {
            applyGain(player, memory)
            return
        }
        applyGain(player, null)
        val source = cached?.let { Uri.fromFile(it) } ?: Uri.parse(track.id())
        val token = generation
        reader.execute {
            if (token != generation) return@execute
            val tags = readGain(source, "补读") ?: return@execute
            clock.post {
                if (audio !== player) return@post
                gainCache.put(key, tags)
                if (prefs().getBoolean("replayGain", false)) applyGain(player, tags)
            }
        }
    }

    fun applyGain(player: SoftPlayer, tags: JSONObject?) {
        if (player !== audio || !ready) return
        releaseGain()
        val gain = ReplayGain.db(tags)
        appliedGainDb = gain
        try {
            player.setGain(gain)
            Journal.event(this, "ReplayGain PCM 增益 " + String.format(Locale.ROOT, "%.2f dB", gain))
        } catch (ex: Exception) {
            appliedGainDb = 0.0
            player.setGain(0.0)
            Journal.event(this, "ReplayGain 不可用 · ${ex.javaClass.simpleName}")
        }
    }

    fun command(action: String, code: Int): PendingIntent = PendingIntent.getService(
        this, code, Intent(this, Deck::class.java).setAction(action),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun updateArtwork(track: Track?) {
        val key = if (track == null) null else CoverArt.key(track)
        if (artworkKey != key) {
            artworkRequest++
            artworkTask?.cancel(true)
            clock.removeCallbacks(retryArtwork)
            artworkTask = null
            artworkKey = key
            artwork = null
            retryArtworkAfter = 0
            retriedArtwork = false
        }
        if (track == null || key == null || artworkTask != null || artwork != null ||
            SystemClock.elapsedRealtime() < retryArtworkAfter) return
        val request = ++artworkRequest
        artworkTask = artworkReader.submit {
            var retry = false
            val result = try {
                CoverArt.read(this, track, 256)
            } catch (_: Exception) {
                retry = true
                null
            }
            clock.post {
                if (destroyed || request != artworkRequest) return@post
                artworkTask = null
                artwork = result
                if (result == null) {
                    retryArtworkAfter = if (retry) SystemClock.elapsedRealtime() + 15_000 else Long.MAX_VALUE
                    if (retry && want && !retriedArtwork) {
                        retriedArtwork = true
                        clock.postDelayed(retryArtwork, 15_000)
                    }
                    return@post
                }
                publishMedia(current())
            }
        }
    }

    fun state() {
        if (replaying) return
        scheduleCheckpoint()
        compareQueue(null)
        val track = current()
        val actions = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
            PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_SKIP_TO_NEXT or
            PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_SEEK_TO
        val status = when {
            track == null -> PlaybackState.STATE_STOPPED
            playing() -> PlaybackState.STATE_PLAYING
            want && !focusPaused -> PlaybackState.STATE_BUFFERING
            else -> PlaybackState.STATE_PAUSED
        }
        session.setPlaybackState(PlaybackState.Builder().setActions(actions)
            .setState(status, position().toLong(), if (playing()) 1f else 0f).build())
        updateArtwork(track)
        publishMedia(track)
        change?.run()
    }

    fun setHomeVisible(visible: Boolean) {
        homeVisible = visible
        if (capsule != null || prefs().getBoolean(PlaybackCapsule.ENABLED, false)) refreshCapsule()
    }

    fun refreshCapsule() {
        if (!destroyed) publishMedia(current())
    }

    override fun onConfigurationChanged(config: Configuration) {
        super.onConfigurationChanged(config)
        if (capsule != null) {
            closeCapsule()
            refreshCapsule()
        }
    }

    private fun closeCapsule() {
        capsule?.close()
        capsule = null
    }

    private fun showCapsule(cover: Bitmap): Boolean {
        if (!prefs().getBoolean(PlaybackCapsule.ENABLED, false)) {
            closeCapsule()
            return false
        }
        if (homeVisible || !(want || ready || notificationShown)) {
            capsule?.hide()
            return false
        }
        val overlay = capsule ?: PlaybackCapsule(this).also { capsule = it }
        return overlay.show(cover, want)
    }

    private fun publishMedia(t: Track?) {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (t == null) {
            closeCapsule()
            if (capsuleKeepsForeground) stopForeground(true)
            capsuleKeepsForeground = false
            session.setMetadata(null)
            publishedTrack = null
            publishedMetadata = null
            publishedArtwork = null
            notificationShown = false
            nm.cancel(7)
            return
        }
        val placeholder = defaultArtwork ?: CoverArt.placeholder(this).also { defaultArtwork = it }
        val cover = artwork ?: placeholder
        val keepForeground = showCapsule(cover)
        val foregroundChanged = capsuleKeepsForeground != keepForeground
        if (capsuleKeepsForeground && !keepForeground && !want) stopForeground(false)
        capsuleKeepsForeground = keepForeground
        val length = duration().toLong()
        val title = t.title()
        val artist = t.get("artist")
        val album = t.get("album")
        val metadata = publishedMetadata
        val changed = publishedTrack !== t || publishedArtwork !== cover || metadata == null
            || metadata.getLong(MediaMetadata.METADATA_KEY_DURATION) != length
            || metadata.getString(MediaMetadata.METADATA_KEY_TITLE) != title
            || metadata.getString(MediaMetadata.METADATA_KEY_ARTIST) != artist
            || metadata.getString(MediaMetadata.METADATA_KEY_ALBUM) != album
        if (changed) {
            publishedMetadata = MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, artist)
                .putString(MediaMetadata.METADATA_KEY_ALBUM, album)
                .putLong(MediaMetadata.METADATA_KEY_DURATION, length)
                .putBitmap(MediaMetadata.METADATA_KEY_ART, cover)
                .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, cover)
                .build()
            session.setMetadata(publishedMetadata)
            publishedTrack = t
            publishedArtwork = cover
        }
        if (!want && !ready && !notificationShown && !keepForeground) return
        if (!changed && notificationShown && notificationPlaying == want && !foregroundChanged) return
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel("music", "音乐播放", NotificationManager.IMPORTANCE_LOW))
            Notification.Builder(this, "music")
        } else Notification.Builder(this)
        val notification = builder.setSmallIcon(android.R.drawable.ic_media_play)
            .setLargeIcon(cover)
            .setOnlyAlertOnce(true)
            .setContentTitle(title)
            .setContentText(artist)
            .setContentIntent(PendingIntent.getActivity(
                this, 0, Intent(this, Home::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            ))
            .addAction(if (want) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                if (want) "暂停" else "播放", command("toggle", 1))
            .addAction(android.R.drawable.ic_media_next, "下一首", command("next", 2))
            .setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(0, 1))
            .build()
        if (want || keepForeground) startForeground(7, notification)
        else nm.notify(7, notification)
        notificationShown = true
        notificationPlaying = want
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
            playbackEvent("后台内存回收提示，trim=$level，播放中=${playing()}，降音=$ducked")
        } else if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW && level < ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            playbackEvent("系统内存紧张，trim=$level，播放中=${playing()}，降音=$ducked")
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        playbackEvent("系统低内存警告，播放中=${playing()}，降音=$ducked")
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        playbackEvent("任务卡片被移除，播放中=${playing()}，降音=$ducked")
    }

    override fun onDestroy() {
        saveMark()
        destroyed = true
        closeCapsule()
        artworkReader.shutdownNow()
        unregisterReceiver(storage)
        unregisterReceiver(shutdown)
        unregisterReceiver(noisy)
        clock.removeCallbacksAndMessages(null)
        release()
        abandonFocus()
        closeSession("服务销毁")
        reader.shutdownNow()
        session.release()
        stopForeground(true)
        super.onDestroy()
    }
}
