package car.salt.player

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import com.un4seen.bass.BASS
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/** Native audio decoders. Android is only the PCM output device. */
internal class SoftPlayer(context: Context) {
    fun interface Prepared { fun run(player: SoftPlayer) }
    fun interface Complete { fun run(player: SoftPlayer) }
    fun interface Failed { fun run(player: SoftPlayer, what: Int, extra: Int): Boolean }

    companion object {
        @Volatile private var initialized = false
        private val sharedWorker = Executors.newSingleThreadExecutor()

        @Synchronized
        private fun init(context: Context) {
            if (initialized) return
            check(BASS.BASS_Init(-1, 44100, BASS.BASS_DEVICE_AUDIOTRACK)) {
                "PCM output init ${BASS.BASS_ErrorGetCode()}"
            }
            try {
                check(BASS.BASS_SetConfig(BASS.BASS_CONFIG_AM_DISABLE, 1)) { "Cannot disable OS codecs" }
                BASS.BASS_SetConfig(BASS.BASS_CONFIG_VIDEO, 0)
                for (lib in arrayOf("bass_aac", "bassflac", "bassalac", "bassape", "bassopus")) {
                    val path = "${context.applicationInfo.nativeLibraryDir}/lib$lib.so"
                    check(BASS.BASS_PluginLoad(path, 0) != 0) { "Audio plugin $lib error ${BASS.BASS_ErrorGetCode()}" }
                }
                initialized = true
            } finally {
                if (!initialized) {
                    BASS.BASS_PluginFree(0)
                    BASS.BASS_Free()
                }
            }
        }

        @JvmStatic
        fun warmup(context: Context?) {
            if (initialized || context == null) return
            val app = context.applicationContext
            sharedWorker.execute {
                try {
                    init(app)
                } catch (_: Throwable) {
                    // The real prepare reports any persistent initialization failure.
                }
            }
        }

        @JvmStatic
        fun monitorNeeded(playing: Boolean, online: Boolean, confirmed: Boolean): Boolean =
            playing && (online || !confirmed)

        @JvmStatic
        fun describeFormat(ctype: Int, freq: Int, chans: Int): String {
            val codec = when (ctype) {
                0x10900 -> "FLAC"
                0x10005 -> "MP3"
                0x10002 -> "OGG"
                0x10b00, 0x10b01 -> "AAC"
                0x10e00 -> "ALAC"
                0x10700 -> "APE"
                0x11200 -> "Opus"
                else -> if ((ctype and 0x40000) != 0) "WAV" else "PCM"
            }
            return buildString {
                append(codec)
                if (freq > 0) {
                    append(" · ")
                    if (freq % 1000 == 0) append(freq / 1000).append(" kHz")
                    else append(String.format(Locale.ROOT, "%.1f kHz", freq / 1000.0))
                }
                if (chans > 0) append(" · ").append(chans).append("ch")
            }
        }
    }

    private val context = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val blocks = AtomicInteger()
    @Volatile private var released = false
    @Volatile private var stream = 0
    @Volatile private var pendingSeek = -1
    private val seekTicket = AtomicInteger()
    private val playTicket = AtomicInteger()
    private var notified = false
    private var started = false
    private var errored = false
    private var logged = false
    @JvmField var requestAt = 0L
    private var initMs = 0L
    private var routeMs = 0L
    private var openMs = 0L
    private var streamMs = 0L
    private var reusedRoute = false
    @Volatile private var firstBlockAt = 0L
    @Volatile private var formatSpec = ""
    private var measuredVolume = -1
    private var prepared: Prepared? = null
    private var complete: Complete? = null
    private var failed: Failed? = null
    private var source: Uri? = null
    private var descriptor: ParcelFileDescriptor? = null
    @Volatile private var network: NetworkAudio? = null
    private var gain = 0.0
    private var wake: PowerManager.WakeLock? = null
    private var reason = "软解失败，尚未确定原因"

    private val timeout = Runnable { error("软解打开或缓冲超时", -110) }
    private val counter = BASS.DSPPROC { _, _, _, length, _ ->
        if (length > 0 && blocks.incrementAndGet() == 1) firstBlockAt = SystemClock.elapsedRealtime()
    }
    private val ended = BASS.SYNCPROC { _, _, _, _ ->
        // A seek or pause may overtake this callback in the main queue.
        val seek = seekTicket.get()
        val play = playTicket.get()
        main.post {
            if (seek != seekTicket.get() || play != playTicket.get() || pendingSeek >= 0) return@post
            deliverEnd()
        }
    }

    private fun deliverEnd() {
        if (released || errored || !started) return
        if (network?.failed() == true) {
            error("网络音频数据读取中断", -1)
            return
        }
        started = false
        unlock()
        complete?.run(this)
    }

    fun setAudioStreamType(stream: Int) {}

    fun setWakeMode(context: Context, mode: Int) {
        val manager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        wake = manager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ChiliPlayer:SoftDecode").apply {
            setReferenceCounted(false)
        }
    }

    fun setOnPreparedListener(listener: Prepared?) { prepared = listener }
    fun setOnCompletionListener(listener: Complete?) { complete = listener }
    fun setOnErrorListener(listener: Failed?) { failed = listener }

    @Throws(Exception::class)
    fun setDataSource(address: String) {
        setDataSource(context, if (address.contains("://")) Uri.parse(address) else Uri.fromFile(File(address)))
    }

    @Throws(Exception::class)
    fun setDataSource(context: Context, uri: Uri) {
        check(source == null) { "source already assigned" }
        source = uri
    }

    private fun tryDescriptor(candidate: Uri, attempt: SourceAccess.Attempt?): Boolean {
        var opened: ParcelFileDescriptor? = null
        val startedAt = SystemClock.elapsedRealtime()
        try {
            opened = context.contentResolver.openFileDescriptor(candidate, "r") ?: throw FileNotFoundException()
            Os.lseek(opened.fileDescriptor, 0, OsConstants.SEEK_CUR)
            attempt?.remember(context, candidate, true)
            descriptor = opened
            return true
        } catch (ex: Exception) {
            try { opened?.close() } catch (_: IOException) {}
            attempt?.failed(candidate, if (opened == null) "打开" else "定位", ex)
            return false
        } finally {
            openMs += SystemClock.elapsedRealtime() - startedAt
        }
    }

    private fun openDescriptor(source: Uri) {
        var startedAt = SystemClock.elapsedRealtime()
        val recent = SourceAccess.lastVerified(source)
        routeMs = SystemClock.elapsedRealtime() - startedAt
        if (recent != null) {
            if (tryDescriptor(recent, null)) {
                reusedRoute = true
                return
            }
            SourceAccess.clearRoute(source)
        }
        if (released) return
        startedAt = SystemClock.elapsedRealtime()
        val attempt = SourceAccess.Attempt(context, source)
        routeMs += SystemClock.elapsedRealtime() - startedAt
        for (candidate in attempt.candidates) {
            if (released || tryDescriptor(candidate, attempt)) return
        }
        val failure = attempt.unavailable()
        Journal.event(context, "本地音频描述符不可用 · ${failure.details}")
        throw failure
    }

    fun openingTimes(): String =
        "引擎初始化=$initMs，路径解析=$routeMs，复用路径=$reusedRoute，描述符打开=$openMs，建流=$streamMs"

    fun prepareAsync() {
        val uri = checkNotNull(source) { "missing source" }
        lock()
        main.postDelayed(timeout, 30000)
        sharedWorker.execute {
            try {
                prepare(uri)
            } catch (ex: LinkageError) {
                main.post { error("软解库加载失败 · ${ex.javaClass.simpleName}", -1) }
            } catch (ex: Exception) {
                main.post { error("软解初始化失败 · ${ex.javaClass.simpleName}", -1) }
            }
        }
    }

    private fun prepare(uri: Uri) {
        if (released) return
        var begin = SystemClock.elapsedRealtime()
        init(context)
        initMs = SystemClock.elapsedRealtime() - begin
        if (released) return
        if (uri.scheme != "http" && uri.scheme != "https") {
            try {
                openDescriptor(uri)
            } catch (unreadable: IOException) {
                main.post { error(PlaybackFailure.exception(unreadable, "打开数据源"), -1) }
                return
            }
        }
        if (released) return
        val flags = BASS.BASS_SAMPLE_FLOAT or BASS.BASS_ASYNCFILE
        begin = SystemClock.elapsedRealtime()
        val file = descriptor
        val opened = if (file != null) {
            BASS.BASS_StreamCreateFile(file, 0, 0, flags)
        } else {
            val input = NetworkAudio(context, uri.toString())
            network = input
            if (released) {
                input.close()
                return
            }
            val unknown = input.FILELENPROC(null) == 0L
            val system = if (unknown) BASS.STREAMFILE_BUFFER else BASS.STREAMFILE_NOBUFFER
            val networkFlags = if (unknown) BASS.BASS_SAMPLE_FLOAT or BASS.BASS_STREAM_BLOCK else flags
            BASS.BASS_StreamCreateFileUser(system, networkFlags, input, null)
        }
        streamMs = SystemClock.elapsedRealtime() - begin
        val info = BASS.BASS_CHANNELINFO()
        val hasInfo = opened != 0 && BASS.BASS_ChannelGetInfo(opened, info)
        if (file != null) {
            val statSize = try { file.statSize } catch (_: Exception) { -1L }
            val type = if (hasInfo) Integer.toHexString(info.ctype) else "0"
            val extra = "ctype=$type" + if (statSize >= 0) "，大小=$statSize" else ""
            Journal.localStream(context, uri, streamMs, requestAt, opened != 0, extra)
        }
        if (opened == 0) {
            val code = BASS.BASS_ErrorGetCode()
            main.post { error("音频打开失败：读取、编码或容器问题（BASS $code）", code) }
            return
        }
        stream = opened
        if (released) return
        // AM_DISABLE may retain an AAC/ADTS OS fallback. Reject OS streams before playback.
        if (!hasInfo || info.ctype == BASS.BASS_CTYPE_STREAM_AM) throw IOException("System codec rejected")
        formatSpec = describeFormat(info.ctype, info.freq, info.chans)
        if (BASS.BASS_ChannelSetDSP(opened, counter, null, 0) == 0 ||
            BASS.BASS_ChannelSetSync(opened, BASS.BASS_SYNC_END, 0, ended, null) == 0
        ) throw IOException("Audio callbacks unavailable")
        main.post {
            if (released || errored) return@post
            notified = true
            main.removeCallbacks(timeout)
            val arch = if (Process.is64Bit()) "ARM64" else "ARM32"
            Journal.event(context, "引擎=BASS ${Integer.toHexString(BASS.BASS_GetVersion())}；$arch 音频；拒绝系统解码；" +
                "ctype=${Integer.toHexString(info.ctype)} plugin=${info.plugin}；采样率=${info.freq} 声道=${info.chans}；PCM/AudioTrack")
            prepared?.run(this)
        }
    }

    fun start() {
        if (released || !notified || errored) return
        if (!started) playTicket.incrementAndGet()
        lock()
        applyGain()
        if (!BASS.BASS_ChannelPlay(stream, false)) {
            error("PCM 播放启动失败", BASS.BASS_ErrorGetCode())
            return
        }
        started = true
        main.removeCallbacks(monitor)
        if (monitorNeeded(true, network != null, logged)) main.post(monitor)
    }

    fun pause() {
        if (released) return
        started = false
        playTicket.incrementAndGet()
        main.removeCallbacks(monitor)
        if (stream != 0) BASS.BASS_ChannelPause(stream)
        unlock()
    }

    fun seekTo(position: Int) {
        if (released || stream == 0) return
        val target = maxOf(0, position)
        val ticket = seekTicket.incrementAndGet()
        pendingSeek = target
        sharedWorker.execute {
            if (released || ticket != seekTicket.get()) return@execute
            val ok = BASS.BASS_ChannelSetPosition(
                stream, BASS.BASS_ChannelSeconds2Bytes(stream, target / 1000.0), BASS.BASS_POS_BYTE
            )
            main.post {
                if (released || errored || ticket != seekTicket.get()) return@post
                // An END may have arrived during the seek. Resolve it from the channel
                // before accepting callbacks for the new position.
                seekTicket.incrementAndGet()
                pendingSeek = -1
                if (!ok) Journal.event(context, "音频定位失败；当前数据尚不可定位")
                if (!started || BASS.BASS_ChannelIsActive(stream) != BASS.BASS_ACTIVE_STOPPED) return@post
                val duration = getDuration()
                if (ok && target < duration && getCurrentPosition() < duration) start() else deliverEnd()
            }
        }
    }

    fun isPlaying(): Boolean = !released && started && BASS.BASS_ChannelIsActive(stream) == BASS.BASS_ACTIVE_PLAYING

    fun getCurrentPosition(): Int {
        val pending = pendingSeek
        return if (pending >= 0) pending else millis(BASS.BASS_ChannelGetPosition(stream, BASS.BASS_POS_BYTE))
    }

    fun getDuration(): Int = millis(BASS.BASS_ChannelGetLength(stream, BASS.BASS_POS_BYTE))

    private fun millis(bytes: Long): Int {
        if (released || stream == 0 || bytes < 0) return 0
        return (BASS.BASS_ChannelBytes2Seconds(stream, bytes) * 1000).coerceIn(0.0, Int.MAX_VALUE.toDouble()).toInt()
    }

    fun setGain(db: Double) {
        gain = if (db.isFinite()) db.coerceIn(-60.0, 20.0) else 0.0
        if (notified) applyGain()
    }

    fun setDucking(value: Boolean): Boolean {
        measuredVolume = -1
        if (!notified || released || errored ||
            !BASS.BASS_ChannelSetAttribute(stream, BASS.BASS_ATTRIB_VOL, if (value) 0.2f else 1f)
        ) return false
        val volume = BASS.FloatValue()
        if (BASS.BASS_ChannelGetAttribute(stream, BASS.BASS_ATTRIB_VOL, volume)) {
            measuredVolume = Math.round(volume.value * 100)
        }
        return true
    }

    fun volumeReading(): String = if (measuredVolume < 0 || stream == 0) "未取得" else "$measuredVolume%"

    private fun applyGain() {
        val ratio = Math.pow(10.0, gain / 20).toFloat()
        check(BASS.BASS_ChannelSetAttribute(stream, BASS.BASS_ATTRIB_VOLDSP, ratio)) { "PCM gain unavailable" }
    }

    private val monitor: Runnable = object : Runnable {
        override fun run() {
            if (released || errored) return
            if (network?.failed() == true) {
                error("网络音频读取失败", -1)
                return
            }
            if (!logged && firstBlockAt > 0) {
                logged = true
                Journal.event(context, "实际软件解码输出：PCM 音频块=${blocks.get()}；BASS 原生 DSP 回调，" +
                    "首块耗时=${firstBlockAt - requestAt} ms，开机=$firstBlockAt ms")
            }
            if (monitorNeeded(started, network != null, logged)) main.postDelayed(this, 250)
        }
    }

    fun audioSpec(): String = formatSpec
    fun decodedFrames(): Int = blocks.get()
    fun failureReason(): String = reason

    private fun lock() {
        val current = wake ?: return
        if (!current.isHeld) current.acquire()
    }

    private fun unlock() {
        val current = wake ?: return
        if (current.isHeld) current.release()
    }

    private fun error(details: String, code: Int) {
        if (released || errored) return
        errored = true
        started = false
        reason = details
        main.removeCallbacksAndMessages(null)
        unlock()
        Journal.event(context, details)
        failed?.run(this, 1, code)
    }

    fun release() {
        if (released) return
        released = true
        main.removeCallbacksAndMessages(null)
        unlock()
        network?.cancel()
        sharedWorker.execute {
            if (stream != 0) {
                BASS.BASS_StreamFree(stream)
                stream = 0
            }
            network?.close()
            try { descriptor?.close() } catch (_: IOException) {}
        }
    }
}
