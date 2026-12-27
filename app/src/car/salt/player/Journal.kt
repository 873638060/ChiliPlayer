package car.salt.player

import android.content.Context
import android.net.Uri
import android.os.Build
import android.util.Log
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Executors

/** Bounded, app-private history. Callers supply event descriptions, never raw request data. */
object Journal {
    private const val LIMIT = 128 * 1024
    private val worker = Executors.newSingleThreadExecutor()
    private val formatter = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS Z", Locale.US)

    fun interface Reader {
        fun accept(snapshot: String, success: Boolean)
    }

    @JvmStatic
    fun event(context: Context, message: String?) {
        enqueue(context, message, null)
    }

    @JvmStatic
    fun eventSync(context: Context, message: String?) {
        writeEntry(context.filesDir, Date(), message, null, context)
    }

    @JvmStatic
    @JvmOverloads
    fun localStream(
        context: Context, source: Uri?, elapsed: Long, requestAt: Long, opened: Boolean, extra: String? = ""
    ) {
        if (elapsed < 300) return
        val suffix = if (extra.isNullOrEmpty()) "" else "，$extra"
        enqueue(context, "本地建流缓慢，建流=$elapsed ms，请求时开机=$requestAt ms，建流成功=$opened$suffix，建流后存储快照：", source)
    }

    private fun enqueue(context: Context, message: String?, source: Uri?) {
        val dir = context.filesDir
        val time = Date()
        worker.execute { writeEntry(dir, time, message, source, context) }
    }

    @Synchronized
    private fun writeEntry(dir: File, time: Date, message: String?, source: Uri?, context: Context) {
        try {
            val current = File(dir, "events.txt")
            val previous = File(dir, "events.previous.txt")
            formatter.timeZone = TimeZone.getDefault()
            val stamp = formatter.format(time)
            val detail = if (source == null) "" else try {
                SourceAccess.storageSnapshot(context, source)
            } catch (_: RuntimeException) {
                "存储状态查询失败"
            }
            val entry = "$stamp  $message$detail\n".toByteArray(Charsets.UTF_8)
            if (current.length() + entry.size > LIMIT) {
                if (previous.exists() && !previous.delete()) throw IOException("rotate")
                if (!current.renameTo(previous)) throw IOException("rotate")
            }
            FileOutputStream(current, true).use { it.write(entry) }
        } catch (error: IOException) {
            Log.w("NewSalt", "日志写入失败", error)
        }
    }

    @JvmStatic
    fun version(context: Context): String = try {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "未知"
    } catch (_: Exception) {
        "未知"
    }

    @JvmStatic
    fun read(context: Context, reader: Reader) {
        val dir = context.filesDir
        worker.execute {
            val text = StringBuilder("轻椒音乐 ${version(context)} · Android ${Build.VERSION.RELEASE}" +
                " · API ${Build.VERSION.SDK_INT}（导出环境）\n以下按写入顺序排列，首个会话标记前的历史版本未确认。\n")
            val session = Regex("(?m)^(.{29}  播放服务创建，版本=([^，\\r\\n]+)，会话=([^， ·\\r\\n]+))")
            try {
                for (name in arrayOf("events.previous.txt", "events.txt")) {
                    val file = File(dir, name)
                    if (!file.exists()) continue
                    val history = String(Library.bytes(FileInputStream(file), LIMIT), Charsets.UTF_8)
                    text.append(history.replace(session, "\n──── 轻椒音乐 $2 · 会话 $3 ────\n$1"))
                }
            } catch (_: IOException) {
                reader.accept("", false)
                return@execute
            }
            reader.accept(text.toString(), true)
        }
    }
}
