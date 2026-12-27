package car.salt.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.media.MediaMetadataRetriever
import android.net.Uri
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

internal object CoverArt {
    private const val MAX_BYTES: Int = 4 * 1024 * 1024
    private val playerCovers: android.util.LruCache<String, Bitmap> = object : android.util.LruCache<String, Bitmap>(768 * 1024) {

        override fun sizeOf(key: String, b: Bitmap): Int {
            return b.getByteCount()
        }
    }

    @JvmStatic
    fun key(track: Track): String? {
        if (track.remote()) {
            val cover: String = track.get("cover")
            return (if (cover.isEmpty()) null else track.get("server") + "|" + cover)
        }
        return track.mediaKey()
    }

    @JvmStatic
    @Throws(Exception::class)
    fun read(context: Context, track: Track, limit: Int): Bitmap? {
        val key: String? = key(track)
        if (key == null) {
            return null
        }
        val blobKey: String = "cover|" + key
        synchronized(BlobCache.lockFor(blobKey)) {
            if (Thread.currentThread().isInterrupted()) {
                return null
            }
            var image: Bitmap? = (if (limit <= 384) playerCovers.get(key) else null)
            if (image == null) {
                val data: ByteArray? = BlobCache.get(context, blobKey, MAX_BYTES, { bytes(context, track) })
                if (Thread.currentThread().isInterrupted()) {
                    return null
                }
                val shared: Boolean = limit >= 256 && limit <= 384
                image = decode(data, (if (shared) 384 else limit))
                if (image != null && shared) {
                    playerCovers.put(key, image)
                }
            }
            if (image == null) {
                return null
            }
            val longest: Int = Math.max(image.getWidth(), image.getHeight())
            if (longest <= limit) {
                return image
            }
            return Bitmap.createScaledBitmap(image, Math.max(1, image.getWidth() * limit / longest), Math.max(1, image.getHeight() * limit / longest), true)
        }
    }

    @JvmStatic
    private fun decode(data: ByteArray?, limit: Int): Bitmap? {
        if (data == null) {
            return null
        }
        val options = BitmapFactory.Options()
        options.inJustDecodeBounds = true
        BitmapFactory.decodeByteArray(data, 0, data.size, options)
        options.inSampleSize = 1
        while (Math.max(options.outWidth, options.outHeight) / options.inSampleSize > limit) {
            options.inSampleSize *= 2
        }
        options.inJustDecodeBounds = false
        return BitmapFactory.decodeByteArray(data, 0, data.size, options)
    }

    @JvmStatic
    @Throws(Exception::class)
    private fun bytes(context: Context, track: Track): ByteArray? {
        if (!track.remote()) {
            val reader = android.media.MediaMetadataRetriever()
            try {
                SourceAccess.metadata(context, reader, Uri.parse(track.id()))
                return reader.getEmbeddedPicture()
            } finally {
                reader.release()
            }
        }
        val server: Server = Server.load(context)
        if (!server.account().equals(track.get("server"))) {
            return null
        }
        val url = java.net.URL(server.url("getCoverArt", "id", track.get("cover"), "size", "384"))
        val connection: java.net.HttpURLConnection = (url.openConnection() as java.net.HttpURLConnection)
        try {
            connection.setInstanceFollowRedirects(false)
            connection.setConnectTimeout(5000)
            connection.setReadTimeout(7000)
            val status: Int = connection.getResponseCode()
            if (status == 404) {
                return null
            }
            if (status != 200) {
                throw IOException("Cover HTTP " + status)
            }
            return Library.bytes(connection.getInputStream(), MAX_BYTES)
        } finally {
            connection.disconnect()
        }
    }

    @JvmStatic
    fun placeholder(context: Context): Bitmap {
        val image: Bitmap = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
        image.eraseColor(context.getColor(R.color.paper_day))
        val record = Glyph("record", context.getColor(R.color.blue_grey))
        record.setBounds(0, 0, image.getWidth(), image.getHeight())
        record.draw(Canvas(image))
        return image
    }
}
