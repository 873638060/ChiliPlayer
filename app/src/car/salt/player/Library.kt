package car.salt.player

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.util.ArrayDeque
import java.util.Locale

object Library {
    @JvmStatic
    @Throws(IOException::class)
    fun bytes(input: InputStream, limit: Int): ByteArray = input.use { stream ->
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = stream.read(buffer)
            if (count == -1) break
            if (out.size() + count > limit) throw IOException("文件超过读取上限")
            out.write(buffer, 0, count)
        }
        out.toByteArray()
    }

    @JvmStatic
    @Throws(IOException::class)
    fun load(context: Context, name: String): JSONArray = when (val value = Store.readJson(context, name)) {
        null -> JSONArray()
        is JSONArray -> value
        else -> throw IOException("$name 数据格式错误")
    }

    @JvmStatic
    fun read(context: Context, name: String): JSONArray = try {
        load(context, name)
    } catch (error: IOException) {
        Journal.event(context, error.message)
        JSONArray()
    }

    @JvmStatic
    @Throws(IOException::class)
    fun save(context: Context, name: String, contents: JSONArray) {
        Store.save(context, name, contents.toString().toByteArray(Charsets.UTF_8))
    }

    class EmptyFolder : IOException("目录读取成功但没有歌曲")

    @JvmField val COL = arrayOf(
        Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
        Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED
    )

    private class Dir(val id: String, val path: String)
    private val supported = Regex(".*\\.(mp3|flac|wav|ape|ogg|m4a|aac|opus)")

    private fun checkCancelled() {
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
    }

    private fun addFolder(found: ArrayList<Track>, tracks: List<Track>, lyrics: Map<String, String>) {
        for (track in tracks) {
            val stem = track["file"].substringBeforeLast('.').lowercase(Locale.ROOT)
            track.data.put("lrc", lyrics[stem])
            found.add(track)
        }
    }

    private fun finish(found: ArrayList<Track>, previous: List<Track>): ArrayList<Track> {
        if (found.isEmpty() && previous.isNotEmpty()) throw EmptyFolder()
        found.sortWith { a, b -> a.title().compareTo(b.title(), ignoreCase = true) }
        return found
    }

    @JvmStatic
    @Throws(Exception::class)
    fun scan(context: Context, tree: Uri, previous: List<Track>): ArrayList<Track> {
        if (tree.scheme == "file") return scanFiles(context, tree, previous)
        val resolver = context.contentResolver
        val old = previous.associateBy { it.id() }
        val found = ArrayList<Track>()
        val dirs = ArrayDeque<Dir>()
        val visited = HashSet<String>()
        dirs.add(Dir(DocumentsContract.getTreeDocumentId(tree), ""))
        while (dirs.isNotEmpty()) {
            checkCancelled()
            val dir = dirs.removeFirst()
            if (!visited.add(dir.id)) continue
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, dir.id)
            val lyrics = HashMap<String, String>()
            val here = ArrayList<Track>()
            resolver.query(children, COL, null, null, null).use { rows ->
                if (rows == null || rows.extras.getBoolean("loading") || rows.extras.containsKey("error")) {
                    throw IOException("目录尚未就绪")
                }
                while (rows.moveToNext()) {
                    checkCancelled()
                    val doc = rows.getString(0)
                    val name = rows.getString(1) ?: continue
                    val mime = rows.getString(2)
                    if (mime == Document.MIME_TYPE_DIR) {
                        dirs.add(Dir(doc, "${dir.path}$name/"))
                        continue
                    }
                    val uri = DocumentsContract.buildDocumentUriUsingTree(tree, doc)
                    val id = uri.toString()
                    val lower = name.lowercase(Locale.ROOT)
                    if (lower.endsWith(".lrc")) {
                        lyrics[lower.dropLast(4)] = id
                        continue
                    }
                    if (!lower.matches(supported)) continue
                    val size = rows.getLong(3)
                    val mtime = rows.getLong(4)
                    val data = metadata(context, uri, name, size, mtime, old[id])
                    data.put("id", id).put("file", name).put("folder", dir.path.ifEmpty { "/" })
                        .put("size", size).put("mtime", mtime)
                        .put("documentId", doc).put("tree", tree.toString())
                    val colon = doc.indexOf(':')
                    if (tree.authority == "com.android.externalstorage.documents" && colon > 0) {
                        data.put("volume", doc.substring(0, colon)).put("relativePath", doc.substring(colon + 1))
                    }
                    here.add(Track(data))
                }
            }
            addFolder(found, here, lyrics)
        }
        return finish(found, previous)
    }

    @JvmStatic
    @Throws(Exception::class)
    fun scanFiles(context: Context, tree: Uri, previous: List<Track>): ArrayList<Track> {
        val root = File(tree.path ?: throw IOException("目录不存在")).canonicalFile
        if (!root.isDirectory) throw IOException("目录不存在")
        val prefix = root.path + File.separator
        val old = previous.associateBy { it.id() }
        val pending = ArrayDeque<File>()
        pending.add(root)
        val visited = HashSet<String>()
        val found = ArrayList<Track>()
        while (pending.isNotEmpty()) {
            checkCancelled()
            val dir = pending.removeFirst().canonicalFile
            if (dir != root && !dir.path.startsWith(prefix)) continue
            if (!visited.add(dir.path)) continue
            val files = dir.listFiles() ?: throw IOException("目录暂不可读")
            val lyrics = HashMap<String, String>()
            val here = ArrayList<Track>()
            for (entry in files) {
                checkCancelled()
                if (entry.isHidden) continue
                val file = entry.canonicalFile
                if (!file.path.startsWith(prefix)) continue
                if (file.isDirectory) {
                    pending.add(file)
                    continue
                }
                val name = file.name
                val lower = name.lowercase(Locale.ROOT)
                val uri = Uri.fromFile(file)
                val id = uri.toString()
                if (lower.endsWith(".lrc")) {
                    lyrics[lower.dropLast(4)] = id
                    continue
                }
                if (!lower.matches(supported)) continue
                val cached = old[id]
                if (!file.canRead()) {
                    if (cached != null) here.add(Track(JSONObject(cached.data.toString())))
                    continue
                }
                val size = file.length()
                val mtime = file.lastModified()
                val data = metadata(context, uri, name, size, mtime, cached)
                val folder = if (dir == root) "/" else dir.path.substring(prefix.length) + "/"
                data.put("id", id).put("file", name).put("folder", folder)
                    .put("tree", tree.toString()).put("size", size).put("mtime", mtime)
                here.add(Track(data))
            }
            addFolder(found, here, lyrics)
        }
        return finish(found, previous)
    }

    @JvmStatic
    fun fileTitle(title: String, name: String): Boolean {
        val dot = name.lastIndexOf('.')
        return title == name || (dot > 0 && title == name.substring(0, dot))
    }

    @JvmStatic
    @Throws(Exception::class)
    fun metadata(context: Context, uri: Uri, name: String, size: Long, mtime: Long, cached: Track?): JSONObject {
        val stem = name.substringBeforeLast('.')
        val same = cached != null && mtime != 0L &&
            cached.data.optLong("mtime") == mtime && cached.data.optLong("size") == size
        val data = if (same) JSONObject(cached.data.toString()) else JSONObject()
        if (same && data.has("titleSource") && data.optString("titleSource") != "retry") return data
        if (same && !data.has("titleSource") && cached.title().isNotEmpty() && !fileTitle(cached.title(), name)) {
            data.put("titleSource", "tag")
            return data
        }

        var readOk = false
        data.remove("title")
        val meta = MediaMetadataRetriever()
        try {
            SourceAccess.metadata(context, meta, uri)
            tag(data, meta, "title", MediaMetadataRetriever.METADATA_KEY_TITLE)
            tag(data, meta, "artist", MediaMetadataRetriever.METADATA_KEY_ARTIST)
            tag(data, meta, "album", MediaMetadataRetriever.METADATA_KEY_ALBUM)
            tag(data, meta, "duration", MediaMetadataRetriever.METADATA_KEY_DURATION)
            readOk = true
        } catch (_: Exception) {
            // Fall back to the embedded MP3/FLAC title or retry on the next scan.
        } finally {
            try { meta.release() } catch (_: Exception) {}
        }
        var title = data.optString("title").trim { it <= ' ' }
        val lower = name.lowercase(Locale.ROOT)
        if ((title.isEmpty() || fileTitle(title, name)) && (lower.endsWith(".mp3") || lower.endsWith(".flac"))) {
            try {
                SourceAccess.open(context, uri).use { stream ->
                    val embedded = ReplayGain.read(stream, true).optString("title").trim { it <= ' ' }
                    if (embedded.isNotEmpty()) {
                        title = embedded
                        readOk = true
                    } else if (fileTitle(title, name)) title = ""
                }
            } catch (_: IOException) {
                readOk = false
            }
        }
        data.put("title", title.ifEmpty { stem })
        data.put("titleSource", when {
            !readOk && (title.isEmpty() || fileTitle(title, name)) -> "retry"
            title.isEmpty() -> "filename"
            else -> "tag"
        })
        return data
    }

    @JvmStatic
    @Throws(JSONException::class)
    fun tag(data: JSONObject, meta: MediaMetadataRetriever, key: String, field: Int) {
        val value = meta.extractMetadata(field)
        if (!value.isNullOrEmpty()) data.put(key, value)
    }
}
