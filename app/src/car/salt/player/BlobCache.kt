package car.salt.player

import android.content.Context
import android.util.AtomicFile
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale

/** Account-scoped, bounded private cache. Same-key requests share one fetch. */
object BlobCache {
    fun interface Loader {
        @Throws(Exception::class)
        fun load(): ByteArray?
    }

    @JvmField val locks = Array(16) { Any() }
    private val cacheName = Regex("[0-9a-f]{64}")

    @JvmStatic
    @Throws(Exception::class)
    fun hash(key: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
        return buildString(64) {
            for (byte in digest) append(String.format(Locale.ROOT, "%02x", byte.toInt() and 255))
        }
    }

    @JvmStatic
    fun lockFor(key: String): Any = locks[(key.hashCode() and Int.MAX_VALUE) % locks.size]

    @JvmStatic
    @Throws(Exception::class)
    fun get(context: Context, key: String, limit: Int, loader: Loader): ByteArray? {
        synchronized(lockFor(key)) {
            val dir = File(context.cacheDir, "media-blobs")
            dir.mkdirs()
            val target = File(dir, hash(key))
            val file = AtomicFile(target)
            try {
                val bytes = Library.bytes(file.openRead(), limit)
                target.setLastModified(System.currentTimeMillis())
                return bytes
            } catch (_: IOException) {
                // Missing or incomplete entries are fetched again.
            }

            val bytes = loader.load() ?: return null
            if (bytes.isEmpty() || bytes.size > limit) return null
            var out: FileOutputStream? = null
            try {
                out = file.startWrite()
                out.write(bytes)
                file.finishWrite(out)
            } catch (_: IOException) {
                if (out != null) file.failWrite(out)
                Journal.event(context, "媒体缓存写入失败")
            }
            trim(dir)
            return bytes
        }
    }

    @JvmStatic
    @Synchronized
    fun trim(dir: File) {
        val files = dir.listFiles { _, name -> name.matches(cacheName) } ?: return
        files.sortBy { it.lastModified() }
        var size = files.sumOf { it.length() }
        var count = files.size
        for (file in files) {
            if (size <= 32L * 1024 * 1024 && count <= 512) break
            val length = file.length()
            if (file.delete()) {
                size -= length
                count--
            }
        }
    }
}
