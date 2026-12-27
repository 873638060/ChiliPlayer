package car.salt.player

import android.content.Context
import com.un4seen.bass.BASS
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer

/** Progressive disk buffer. HTTPS uses Android's certificate and hostname validation. */
class NetworkAudio @Throws(IOException::class) constructor(context: Context, address: String) : BASS.BASS_FILEPROCS {
    private val file = File.createTempFile("softnet-", ".audio", context.cacheDir)
    private val reader = RandomAccessFile(file, "r")
    // The BASS callbacks wait on the same JVM monitor the download thread notifies.
    @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")
    private val monitor = Object()
    @Volatile private var connection: HttpURLConnection? = null
    @Volatile private var closed = false
    private var done = false
    private var headersReady = false
    private var failure: IOException? = null
    private var downloaded = 0L
    private var length = -1L
    private var position = 0L

    init {
        Thread({ download(address) }, "Soft audio download").start()
    }

    private fun connect(address: String): HttpURLConnection {
        var url = URL(address)
        repeat(6) {
            if (closed) throw InterruptedIOException()
            val current = url.openConnection() as HttpURLConnection
            connection = current
            current.connectTimeout = 15000
            current.readTimeout = 15000
            current.instanceFollowRedirects = false
            current.setRequestProperty("Accept-Encoding", "identity")
            val status = current.responseCode
            if (status == 200) return current
            if (status !in 300..399) throw IOException("HTTP $status")
            val location = current.getHeaderField("Location")
            current.disconnect()
            if (location == null) throw IOException("Missing redirect")
            val next = URL(url, location)
            if (next.protocol != "http" && next.protocol != "https") throw IOException("Invalid protocol")
            if (url.protocol == "https" && next.protocol != "https") throw IOException("HTTPS downgrade rejected")
            url = next
        }
        throw IOException("Too many redirects")
    }

    private fun download(address: String) {
        try {
            val current = connect(address)
            val size = current.getHeaderField("Content-Length")
            synchronized(monitor) {
                length = size?.toLongOrNull() ?: -1L
                headersReady = true
                monitor.notifyAll()
            }
            current.inputStream.use { input ->
                FileOutputStream(file).use { output ->
                    val data = ByteArray(65536)
                    while (!closed) {
                        val count = input.read(data)
                        if (count == -1) break
                        if (file.usableSpace < 8 * 1024 * 1024) throw IOException("Insufficient cache space")
                        output.write(data, 0, count)
                        synchronized(monitor) {
                            downloaded += count
                            monitor.notifyAll()
                        }
                    }
                }
            }
            synchronized(monitor) {
                if (!closed && length >= 0 && downloaded != length) throw EOFException("Truncated response")
                length = downloaded
                done = true
                monitor.notifyAll()
            }
        } catch (error: IOException) {
            synchronized(monitor) {
                failure = error
                monitor.notifyAll()
            }
        } finally {
            connection?.disconnect()
            if (closed) file.delete()
        }
    }

    private fun waitData() {
        if (closed) throw InterruptedIOException()
        failure?.let { throw it }
        try {
            monitor.wait(1000L)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            throw InterruptedIOException()
        }
    }

    override fun FILELENPROC(user: Any?): Long = synchronized(monitor) {
        try {
            while (!headersReady && !done) waitData()
            maxOf(0L, length)
        } catch (_: IOException) {
            0L
        }
    }

    override fun FILEREADPROC(buffer: ByteBuffer, requested: Int, user: Any?): Int = synchronized(monitor) {
        try {
            while (downloaded - position < requested && !done) waitData()
            if (closed || failure != null) return 0
            val count = minOf(requested.toLong(), downloaded - position).toInt()
            if (count <= 0) return 0
            val data = ByteArray(minOf(count, 65536))
            reader.seek(position)
            var remaining = count
            while (remaining > 0) {
                val part = minOf(remaining, data.size)
                reader.readFully(data, 0, part)
                buffer.put(data, 0, part)
                remaining -= part
            }
            position += count
            count
        } catch (error: IOException) {
            failure = error
            0
        }
    }

    override fun FILESEEKPROC(offset: Long, user: Any?): Boolean = synchronized(monitor) {
        if (closed || failure != null || offset < 0 || offset > downloaded) return false
        position = offset
        true
    }

    override fun FILECLOSEPROC(user: Any?) = close()

    fun failed(): Boolean = synchronized(monitor) { failure != null }

    fun cancel() {
        synchronized(monitor) {
            closed = true
            monitor.notifyAll()
        }
        connection?.let { Thread(it::disconnect, "Close audio connection").start() }
    }

    fun close() {
        cancel()
        synchronized(monitor) {
            try { reader.close() } catch (_: IOException) {}
            file.delete()
        }
    }
}
