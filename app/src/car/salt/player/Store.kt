package car.salt.player

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/** Validated snapshots with a separate last-good recovery copy. */
object Store {
    private const val LIMIT = 64 * 1024 * 1024

    private fun contents(file: File): ByteArray = Library.bytes(AtomicFile(file).openRead(), LIMIT)

    private fun decode(file: File, bytes: ByteArray): Any {
        val value = JSONTokener(String(bytes, Charsets.UTF_8)).nextValue()
        if (value !is JSONObject && value !is JSONArray) throw IOException("数据格式错误")
        if (file.name == "deck-snapshot" || file.name == "deck-snapshot.good") {
            if (value !is JSONObject) throw IOException("播放队列格式错误")
            if (value.opt("revision") !is String || value.getString("revision").isEmpty()) {
                throw IOException("播放队列缺少修订号")
            }
            val tracks = value.getJSONArray("queue")
            for (i in 0 until tracks.length()) {
                if (tracks.optJSONObject(i) == null) throw IOException("播放队列曲目格式错误")
            }
        }
        return value
    }

    @JvmStatic
    @Throws(Exception::class)
    fun checkedJson(file: File): Any = decode(file, contents(file))

    @JvmStatic
    @Throws(Exception::class)
    fun checked(file: File): ByteArray = contents(file).also { decode(file, it) }

    @JvmStatic
    fun exists(file: File): Boolean = file.exists() || File("$file.bak").exists()

    private inline fun <T> recover(context: Context, name: String, read: (File) -> T): T? {
        val file = File(context.filesDir, name)
        val good = File(context.filesDir, "$name.good")
        if (!exists(file) && !exists(good)) return null
        return try {
            read(file)
        } catch (failure: Exception) {
            try {
                val value = read(good)
                Journal.event(context, "$name 读取异常，已恢复有效备份")
                value
            } catch (_: Exception) {
                Journal.event(context, "$name 读取失败，保留原文件 · ${failure.javaClass.simpleName}")
                throw IOException("$name 数据无法读取，原文件已保留", failure)
            }
        }
    }

    @JvmStatic
    @Synchronized
    @Throws(IOException::class)
    fun readJson(context: Context, name: String): Any? = recover(context, name, ::checkedJson)

    @JvmStatic
    @Synchronized
    @Throws(IOException::class)
    fun read(context: Context, name: String): ByteArray? = recover(context, name, ::checked)

    @JvmStatic
    @Throws(IOException::class)
    fun write(file: File, bytes: ByteArray) {
        val atomic = AtomicFile(file)
        val out = atomic.startWrite()
        try {
            out.write(bytes)
            atomic.finishWrite(out)
        } catch (error: IOException) {
            atomic.failWrite(out)
            throw error
        }
    }

    // The queue snapshot is authoritative. A checkpoint can replace its fields only as a unit.
    private fun positionNumber(value: Any?, limit: Int) {
        val number = when (value) {
            is Int -> value.toLong()
            is Long -> value
            else -> throw IOException("播放进度字段类型错误")
        }
        if (number < 0 || number > limit) throw IOException("播放进度字段越界")
    }

    private fun validatePosition(raw: Any?, revision: String?, size: Int): JSONObject? {
        if (raw !is JSONObject) throw IOException("播放进度格式错误")
        if (raw.opt("revision") !is String) throw IOException("播放进度缺少修订号")
        if (revision != null && revision != raw.optString("revision")) return null
        positionNumber(raw.opt("index"), maxOf(0, size - 1))
        positionNumber(raw.opt("mode"), 2)
        positionNumber(raw.opt("mark"), Int.MAX_VALUE)
        for (key in arrayOf("next", "history")) {
            if (!raw.has(key)) continue
            val indices = raw.getJSONArray(key)
            for (i in 0 until indices.length()) positionNumber(indices.get(i), size - 1)
        }
        return raw
    }

    @JvmStatic
    @Synchronized
    @Throws(IOException::class)
    fun readPosition(context: Context, revision: String?, size: Int): JSONObject? {
        val main = File(context.filesDir, "deck-position")
        val good = File("$main.good")
        if (!exists(main) && !exists(good)) return null
        return try {
            validatePosition(checkedJson(main), revision, size)
        } catch (primary: Exception) {
            try {
                val saved = validatePosition(checkedJson(good), revision, size)
                if (saved != null) Journal.event(context, "播放进度读取异常，已恢复同一队列的备份")
                saved
            } catch (_: Exception) {
                throw IOException("播放进度无法读取", primary)
            }
        }
    }

    // Preserve both unreadable originals before repairing progress. An I/O failure aborts repair.
    private fun preservePosition(file: File) {
        if (!exists(file)) return
        val bytes = contents(file)
        val copy = File.createTempFile("${file.name}.damaged-", ".bakdata", file.parentFile)
        FileOutputStream(copy).use { output ->
            output.write(bytes)
            output.fd.sync()
        }
        if (copy.length() != bytes.size.toLong()) throw IOException("原进度备份不完整")
    }

    private fun positionBytes(file: File, revision: String?, size: Int): ByteArray {
        val bytes = contents(file)
        val raw = JSONTokener(String(bytes, Charsets.UTF_8)).nextValue()
        // Old revisions may refer to a larger queue. Never promote an invalid primary.
        if (validatePosition(raw, revision, size) == null) validatePosition(raw, null, Int.MAX_VALUE)
        return bytes
    }

    @JvmStatic
    @Synchronized
    @Throws(IOException::class)
    fun savePosition(context: Context, revision: String?, size: Int, bytes: ByteArray) {
        if (bytes.size > LIMIT) throw IOException("播放进度数据超出保存上限")
        val main = File(context.filesDir, "deck-position")
        val good = File("$main.good")
        var old: ByteArray? = null
        if (exists(main) || exists(good)) {
            try {
                old = positionBytes(main, revision, size)
            } catch (_: Exception) {
                try {
                    old = positionBytes(good, revision, size)
                } catch (_: Exception) {
                    preservePosition(main)
                    preservePosition(good)
                    Journal.event(context, "已另存损坏的播放进度，重新建立进度记录")
                }
            }
        }
        savePair(main, good, old, bytes)
    }

    @JvmStatic
    @Synchronized
    @Throws(IOException::class)
    fun save(context: Context, name: String, bytes: ByteArray) {
        if (bytes.size > LIMIT) throw IOException("数据超出保存上限，保留旧快照")
        val file = File(context.filesDir, name)
        val good = File(context.filesDir, "$name.good")
        val old = read(context, name) // Refuse to overwrite an unreadable snapshot without recovery.
        savePair(file, good, old, bytes)
    }

    private fun savePair(file: File, good: File, old: ByteArray?, bytes: ByteArray) {
        if (old != null) write(good, old)
        write(file, bytes)
        if (old == null) write(good, bytes)
    }
}
