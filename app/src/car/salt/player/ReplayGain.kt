package car.salt.player

import android.content.Context
import android.net.Uri
import org.json.JSONException
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.SequenceInputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.Locale

/** Bounded readers for ID3v2, FLAC, Ogg/Opus, APE and MP4 metadata. */
internal object ReplayGain {
    private const val MIB = 1024 * 1024
    private val unit = Regex("(?i)\\s*dB$")
    private val encodings = arrayOf(Charsets.ISO_8859_1, Charsets.UTF_16, Charsets.UTF_16BE, Charsets.UTF_8)

    // Preserve Java String.trim() semantics for existing titles and ReplayGain values.
    private fun String.trimTag() = trim { it <= ' ' }

    @JvmStatic
    fun number(value: String?): Double? {
        if (value == null) return null
        return try {
            value.trimTag().replaceFirst(unit, "").toDouble().takeIf { it.isFinite() }
        } catch (_: NumberFormatException) {
            null
        }
    }

    @JvmStatic
    fun db(tags: JSONObject?): Double {
        if (tags == null) return 0.0
        val track = number(tags.optString("trackGain", ""))
        val gain = track ?: number(tags.optString("albumGain", "")) ?: return 0.0
        val peak = number(tags.optString(if (track != null) "trackPeak" else "albumPeak", ""))
        var result = gain.coerceIn(-60.0, 20.0)
        if (peak != null && peak > 0) result = minOf(result, -20 * Math.log10(peak))
        return maxOf(-60.0, result)
    }

    @JvmStatic
    @Throws(JSONException::class)
    fun tag(tags: JSONObject, key: String, value: String?) {
        val field = when (key.trimTag().uppercase(Locale.ROOT)) {
            "REPLAYGAIN_TRACK_GAIN" -> "trackGain"
            "REPLAYGAIN_TRACK_PEAK" -> "trackPeak"
            "REPLAYGAIN_ALBUM_GAIN" -> "albumGain"
            "REPLAYGAIN_ALBUM_PEAK" -> "albumPeak"
            else -> return
        }
        val n = number(value) ?: return
        tags.put(field, n)
    }

    private fun Byte.unsigned() = toInt() and 255

    @JvmStatic
    fun integer(b: ByteArray, p: Int, sync: Boolean): Int {
        val shift = if (sync) 7 else 8
        val mask = if (sync) 127 else 255
        var n = 0
        for (i in 0 until 4) n = (n shl shift) or (b[p + i].toInt() and mask)
        return n
    }

    @JvmStatic
    fun little(b: ByteArray, p: Int): Int =
        b[p].unsigned() or (b[p + 1].unsigned() shl 8) or
            (b[p + 2].unsigned() shl 16) or (b[p + 3].unsigned() shl 24)

    @JvmStatic
    @Throws(IOException::class)
    fun skip(input: DataInputStream, n: Int) {
        var remaining = n
        while (remaining > 0) {
            val used = input.skipBytes(remaining)
            if (used == 0) input.readByte()
            remaining -= if (used == 0) 1 else used
        }
    }

    private fun skipBytes(input: InputStream, n: Int) {
        var remaining = n.toLong()
        while (remaining > 0) {
            val used = input.skip(remaining)
            if (used <= 0) readByte(input)
            remaining -= if (used <= 0) 1L else used
        }
    }

    private fun readFully(input: InputStream, buffer: ByteArray, start: Int = 0) {
        var offset = start
        while (offset < buffer.size) {
            val n = input.read(buffer, offset, buffer.size - offset)
            if (n < 0) throw EOFException()
            offset += n
        }
    }

    private fun readByte(input: InputStream): Int {
        val b = input.read()
        if (b < 0) throw EOFException()
        return b
    }

    @JvmStatic
    @Throws(Exception::class)
    fun read(context: Context, uri: Uri): JSONObject = SourceAccess.open(context, uri).use { input ->
        val tags = read(input)
        if (tags.length() == 0 && input is FileInputStream) {
            val channel = input.channel
            try {
                ape(channel, tags)
                if (tags.length() == 0) mp4(channel, 0, channel.size(), 0, tags)
            } catch (_: IOException) {
                // Non-seekable sources only support the stream readers.
            }
        }
        tags
    }

    @JvmStatic
    @Throws(IOException::class)
    fun at(channel: FileChannel, position: Long, size: Int): ByteArray {
        if (position < 0 || size < 0 || position > channel.size() - size) throw EOFException()
        val bytes = ByteArray(size)
        val buffer = ByteBuffer.wrap(bytes)
        channel.position(position)
        while (buffer.hasRemaining()) {
            if (channel.read(buffer) < 0) throw EOFException()
        }
        return bytes
    }

    @JvmStatic
    @Throws(Exception::class)
    fun ape(channel: FileChannel, tags: JSONObject) {
        var end = channel.size()
        if (end < 32) return
        if (end >= 128 && String(at(channel, end - 128, 3), Charsets.US_ASCII) == "TAG") end -= 128
        val footer = at(channel, end - 32, 32)
        if (String(footer, 0, 8, Charsets.US_ASCII) != "APETAGEX") return
        val size = little(footer, 12)
        val count = little(footer, 16)
        if (size !in 32..(4 * MIB) || count !in 0..4096) return
        val data = at(channel, end - size, size - 32)
        var p = 0
        for (i in 0 until count) {
            if (p + 8 > data.size) return
            val length = little(data, p)
            val flags = little(data, p + 4)
            p += 8
            val start = p
            while (p < data.size && data[p].toInt() != 0) p++
            if (p == data.size) return
            val key = String(data, start, p - start, Charsets.UTF_8)
            p++
            if (length < 0 || length > data.size - p) return
            if ((flags and 6) == 0) tag(tags, key, String(data, p, length, Charsets.UTF_8))
            p += length
        }
    }

    @JvmStatic
    @Throws(Exception::class)
    fun mp4(channel: FileChannel, start: Long, end: Long, depth: Int, tags: JSONObject) {
        if (depth > 8) return
        var count = 0
        var p = start
        while (p + 8 <= end && count++ < 10000) {
            val header = at(channel, p, 8)
            var length = integer(header, 0, false).toLong() and 0xffffffffL
            var prefix = 8
            val type = String(header, 4, 4, Charsets.ISO_8859_1)
            when (length) {
                1L -> {
                    length = ByteBuffer.wrap(at(channel, p + 8, 8)).long
                    prefix = 16
                }
                0L -> length = end - p
            }
            if (length < prefix || length > end - p) return
            val body = p + prefix
            val limit = p + length
            when (type) {
                "moov", "udta", "ilst" -> mp4(channel, body, limit, depth + 1, tags)
                "meta" -> if (body + 4 <= limit) mp4(channel, body + 4, limit, depth + 1, tags)
                "----" -> if (length <= MIB) mp4Tag(channel, body, limit, tags)
            }
            p = limit
        }
    }

    private fun mp4Tag(channel: FileChannel, body: Long, limit: Long, tags: JSONObject) {
        var name = ""
        var value = ""
        var q = body
        while (q + 8 <= limit) {
            val sub = at(channel, q, 8)
            val n = integer(sub, 0, false)
            if (n < 8 || n > limit - q) break
            when (String(sub, 4, 4, Charsets.US_ASCII)) {
                "name" -> if (n >= 12) name = String(at(channel, q + 12, n - 12), Charsets.UTF_8)
                "data" -> if (n >= 16) value = String(at(channel, q + 16, n - 16), Charsets.UTF_8)
            }
            q += n
        }
        tag(tags, name, value)
    }

    @JvmStatic
    @Throws(Exception::class)
    fun comments(data: ByteArray, p: Int, tags: JSONObject) = comments(data, p, tags, false)

    private fun comments(data: ByteArray, start: Int, tags: JSONObject, titles: Boolean) {
        if (start + 8 > data.size) return
        val vendor = little(data, start)
        var p = start + 4
        if (vendor < 0 || vendor > data.size - p - 4) return
        p += vendor
        val count = little(data, p)
        p += 4
        for (i in 0 until count) {
            if (p + 4 > data.size) return
            val n = little(data, p)
            p += 4
            if (n < 0 || n > data.size - p) return
            val text = String(data, p, n, Charsets.UTF_8)
            p += n
            val split = text.indexOf('=')
            if (split > 0) tag(tags, text.substring(0, split), text.substring(split + 1))
            if (titles && text.startsWith("TITLE=", ignoreCase = true)) {
                val title = text.substring(6).trimTag()
                if (title.isNotEmpty()) tags.put("title", title)
            }
        }
    }

    @JvmStatic
    @Throws(Exception::class)
    fun ogg(input: DataInputStream, tags: JSONObject) {
        val packet = ByteArrayOutputStream()
        var total = 0
        for (page in 0 until 128) {
            if (total >= 4 * MIB) return
            val head = ByteArray(27)
            input.readFully(head)
            if (String(head, 0, 4, Charsets.US_ASCII) != "OggS") return
            val lengths = ByteArray(head[26].unsigned())
            input.readFully(lengths)
            for (raw in lengths) {
                val length = raw.unsigned()
                val part = ByteArray(length)
                input.readFully(part)
                packet.write(part)
                total += length
                if (packet.size() > MIB) return
                if (length == 255) continue
                val data = packet.toByteArray()
                packet.reset()
                if (data.size >= 8 && String(data, 0, 8, Charsets.US_ASCII) == "OpusTags") {
                    comments(data, 8, tags)
                    return
                }
                if (data.size >= 7 && data[0].toInt() == 3 && String(data, 1, 6, Charsets.US_ASCII) == "vorbis") {
                    comments(data, 7, tags)
                    return
                }
            }
        }
    }

    @JvmStatic
    @Throws(Exception::class)
    fun read(source: InputStream): JSONObject = read(source, false)

    @JvmStatic
    @Throws(Exception::class)
    fun read(source: InputStream, titles: Boolean): JSONObject {
        val tags = JSONObject()
        val stream = if (source is FileInputStream) source else BufferedInputStream(source, 8192)
        val magic = ByteArray(4)
        readFully(stream, magic)
        val format = String(magic, Charsets.ISO_8859_1)
        when {
            format == "OggS" -> ogg(DataInputStream(SequenceInputStream(ByteArrayInputStream(magic), stream)), tags)
            format.startsWith("ID3") -> id3(stream, magic, titles, tags)
            format == "fLaC" -> flac(stream, titles, tags)
        }
        return tags
    }

    private fun id3(stream: InputStream, magic: ByteArray, titles: Boolean, tags: JSONObject) {
        val head = magic.copyOf(10)
        readFully(stream, head, 4)
        val version = head[3].unsigned()
        val size = integer(head, 6, true)
        val headerFlags = head[5].unsigned()
        if (version !in 3..4 || size !in 0..(16 * MIB) || (headerFlags and 128) != 0) return
        var consumed = 0
        if ((headerFlags and 64) != 0) {
            if (size < 4) return
            val ext = ByteArray(4)
            readFully(stream, ext)
            consumed += 4
            val extSize = integer(ext, 0, version == 4)
            val toSkip = if (version == 3) extSize else maxOf(0, extSize - 4)
            if (toSkip < 0 || toSkip > size - consumed) return
            skipBytes(stream, toSkip)
            consumed += toSkip
        }
        val frame = ByteArray(10)
        while (consumed + 10 <= size) {
            readFully(stream, frame)
            consumed += 10
            if (frame[0].toInt() == 0) break
            val id = String(frame, 0, 4, Charsets.ISO_8859_1)
            val len = integer(frame, 4, version == 4)
            if (len <= 0 || len > size - consumed) break
            if ((id == "TXXX" || (titles && id == "TIT2")) && frame[9].toInt() == 0 && len <= 65536) {
                val payload = ByteArray(len)
                readFully(stream, payload)
                readTextFrame(id, payload, tags)
            } else {
                skipBytes(stream, len)
            }
            consumed += len
        }
    }

    private fun readTextFrame(id: String, payload: ByteArray, tags: JSONObject) {
        val encoding = payload[0].unsigned()
        if (id == "TIT2" && encoding > 3) return
        val charset = encodings.getOrNull(encoding) ?: Charsets.ISO_8859_1
        val text = String(payload, 1, payload.size - 1, charset)
        if (id == "TIT2") {
            val title = text.replace("\u0000", "").trimTag()
            if (title.isNotEmpty()) tags.put("title", title)
            return
        }
        val zero = text.indexOf('\u0000')
        if (zero >= 0) {
            val value = text.substring(zero + 1).replace("\u0000", "").replace("\uFEFF", "")
            tag(tags, text.substring(0, zero), value)
        }
    }

    private fun flac(stream: InputStream, titles: Boolean, tags: JSONObject) {
        var total = 0
        var last = false
        while (!last && total < 32 * MIB) {
            val type = readByte(stream)
            last = (type and 128) != 0
            val size = (readByte(stream) shl 16) or (readByte(stream) shl 8) or readByte(stream)
            total += size
            if ((type and 127) != 4 || size > MIB) {
                skipBytes(stream, size)
                continue
            }
            val data = ByteArray(size)
            readFully(stream, data)
            comments(data, 0, tags, titles)
            break
        }
    }
}
