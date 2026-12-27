package car.salt.player

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.DocumentsContract
import android.util.LruCache
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap

internal object SourceAccess {
    private const val EXTERNAL_DOCUMENTS = "com.android.externalstorage.documents"
    private val recent = LruCache<String, Uri>(256)
    private val volumePreference = ConcurrentHashMap<String, String>()

    enum class Problem { WAIT_FOR_VOLUME, AUTHORIZATION, FILE_MISSING, UNKNOWN }

    class Unavailable(attempt: Attempt) : IOException("本地来源无法打开", attempt.last) {
        private val paths = attempt.paths
        @JvmField val errors = attempt.errors.joinToString("/")
        @JvmField val details = paths.describe() + "，候选=" + attempt.results.joinToString("；")
        @JvmField val problem = paths.problem(attempt)

        fun matches(mount: StorageRoutes.Mount?): Boolean {
            if (paths.volume.isNotEmpty()) {
                return mount != null && (mount.matches(paths.volume) || paths.roots.containsKey(mount.root))
            }
            val file = paths.file ?: return true
            return mount != null && mount.contains(file.path)
        }
    }

    @JvmStatic
    fun remember(original: Uri, resolved: Uri) {
        recent.put(original.toString(), resolved)
    }

    @JvmStatic
    fun clearRoutes() {
        recent.evictAll()
        volumePreference.clear()
    }

    @JvmStatic
    fun clearRoute(original: Uri) {
        recent.remove(original.toString())
    }

    // A tag read can supply the route for the same document. A failed fast open
    // must still fall back to fresh volume and permission resolution.
    @JvmStatic
    fun lastVerified(original: Uri): Uri? {
        if (original.scheme != "content") return null
        val route = recent.get(original.toString()) ?: return null
        if (route.scheme == "file") {
            try {
                val file = File(route.path ?: return null)
                if (file.canonicalFile != file) return null
            } catch (_: IOException) {
                return null
            } catch (_: SecurityException) {
                return null
            }
        }
        return route
    }

    private fun routeKind(label: String?): String {
        if (label == null) return ""
        val hash = label.indexOf('#')
        return if (hash > 0) label.substring(0, hash) else label
    }

    internal class Paths(val original: Uri) {
        val choices = LinkedHashMap<Uri, String>()
        val roots = LinkedHashMap<File, String>()
        val files = LinkedHashMap<File, String>()
        val file = if (original.scheme == "file") original.path?.let { File(it) } else null
        var volume = ""
        var grant = "不适用"

        init {
            choices[original] = if (original.scheme == "content") "原始文档" else "原始路径"
        }

        fun add(uri: Uri, label: String) {
            if (!choices.containsKey(uri)) choices[uri] = label
        }

        fun ordered(): List<Uri> {
            val result = ArrayList(choices.keys)
            val kind = if (volume.isEmpty()) null else volumePreference[volume.lowercase(Locale.ROOT)]
            if (!kind.isNullOrEmpty()) {
                val (promoted, rest) = result.partition { routeKind(choices[it]) == kind }
                if (promoted.isNotEmpty()) {
                    result.clear()
                    result.addAll(promoted)
                    result.addAll(rest)
                }
            }
            val preferred = recent.get(original.toString())
            if (preferred != null && result.remove(preferred)) result.add(0, preferred)
            return result
        }

        fun describe(): String {
            val states = LinkedHashSet(roots.values)
            if (file != null) states.add(StorageRoutes.state(file))
            states.remove("")
            val mounted = if (states.isEmpty()) "未知" else states.joinToString("/")
            return "存储卷=${StorageRoutes.volumeLabel(volume)}，挂载=$mounted，目录读取授权=$grant"
        }

        fun problem(attempt: Attempt): Problem {
            val direct = if (file == null) "" else StorageRoutes.state(file)
            val ready = StorageRoutes.mounted(direct) || roots.values.any { StorageRoutes.mounted(it) }
            val unmounted = StorageRoutes.unavailable(direct) || roots.values.any { StorageRoutes.unavailable(it) }
            if (unmounted && !ready) return Problem.WAIT_FOR_VOLUME
            if ((attempt.errors.size == 1 && "SecurityException" in attempt.errors) ||
                (ready && grant == "未找到匹配" && attempt.treeDenied)
            ) return Problem.AUTHORIZATION
            if ("FileNotFoundException" in attempt.errors) {
                if (file != null && missingInReadableFolder(file)) return Problem.FILE_MISSING
                if (grant == "存在匹配记录") {
                    for ((candidate, state) in files) {
                        if (StorageRoutes.mounted(state) && missingInReadableFolder(candidate)) return Problem.FILE_MISSING
                    }
                }
            }
            return Problem.UNKNOWN
        }
    }

    class Attempt(context: Context, original: Uri) {
        internal val paths = resolve(context, original)
        @JvmField val candidates = paths.ordered()
        @JvmField val errors: MutableSet<String> = LinkedHashSet()
        internal val results = ArrayList<String>()
        internal var last: Exception? = null
            private set
        internal var treeDenied = false
            private set

        fun failed(uri: Uri, phase: String, exception: Exception) {
            val type = if (exception is SecurityException) "SecurityException" else exception.javaClass.simpleName
            errors.add(type)
            results.add("${paths.choices[uri]}/$phase/$type")
            val segments = uri.pathSegments
            if (exception is SecurityException && segments.size >= 2 && segments[0] == "tree") treeDenied = true
            last = exception
        }

        fun remember(context: Context, uri: Uri, log: Boolean) {
            SourceAccess.remember(paths.original, uri)
            if (paths.volume.isNotEmpty()) {
                val kind = routeKind(paths.choices[uri])
                if (kind.isNotEmpty()) volumePreference[paths.volume.lowercase(Locale.ROOT)] = kind
            }
            if (log && results.isNotEmpty()) {
                Journal.event(context, "本地路径恢复，采用=${paths.choices[uri]}，${paths.describe()}，已尝试=" +
                    results.joinToString("；"))
            }
        }

        fun unavailable(): Unavailable {
            clearRoute(paths.original)
            if (paths.volume.isNotEmpty()) volumePreference.remove(paths.volume.lowercase(Locale.ROOT))
            return Unavailable(this)
        }
    }

    private fun resolve(context: Context, original: Uri): Paths {
        val paths = Paths(original)
        if (original.scheme != "content") return paths
        val doc = try {
            DocumentsContract.getDocumentId(original)
        } catch (_: IllegalArgumentException) {
            return paths
        } ?: return paths
        val savedTree = try {
            DocumentsContract.getTreeDocumentId(original)
        } catch (_: IllegalArgumentException) {
            ""
        }
        paths.grant = "未找到匹配"
        try {
            for (grant in context.contentResolver.persistedUriPermissions) {
                if (!grant.isReadPermission || original.authority != grant.uri.authority) continue
                try {
                    val root = DocumentsContract.getTreeDocumentId(grant.uri)
                    if (root == savedTree || doc == root || doc.startsWith(if (root.endsWith(':')) root else "$root/")) {
                        paths.grant = "存在匹配记录"
                        paths.add(DocumentsContract.buildDocumentUriUsingTree(grant.uri, doc), "当前授权树")
                    }
                } catch (_: IllegalArgumentException) {}
            }
        } catch (_: RuntimeException) {
            paths.grant = "查询失败"
        }
        val authority = original.authority ?: return paths
        paths.add(DocumentsContract.buildDocumentUri(authority, doc), "独立文档")
        val colon = doc.indexOf(':')
        if (authority == EXTERNAL_DOCUMENTS && colon > 0) {
            paths.volume = doc.substring(0, colon)
            val relative = doc.substring(colon + 1)
            paths.roots.putAll(StorageRoutes.roots(context, paths.volume))
            for ((root, state) in paths.roots) {
                try {
                    val base = root.canonicalFile
                    val file = File(base, relative).canonicalFile
                    if (file.path.startsWith(base.path + File.separator)) {
                        paths.files[file] = state
                        paths.add(Uri.fromFile(file), "卷内路径#${paths.files.size}")
                    }
                } catch (_: IOException) {
                } catch (_: SecurityException) {}
            }
        }
        return paths
    }

    private fun missingInReadableFolder(file: File): Boolean {
        val parent = file.parentFile ?: return false
        return try {
            if (!parent.isDirectory || file.exists()) return false
            parent.list { _, name -> file.name.equals(name, ignoreCase = true) }?.isEmpty() == true
        } catch (_: SecurityException) {
            false
        }
    }

    @JvmStatic
    fun storageSnapshot(context: Context, original: Uri): String = resolve(context, original).describe()

    @JvmStatic
    fun candidates(context: Context, original: Uri): List<Uri> = resolve(context, original).ordered()

    @JvmStatic
    fun matchesMount(context: Context, original: Uri?, mount: StorageRoutes.Mount?): Boolean {
        if (original == null || mount == null) return false
        val paths = resolve(context, original)
        if (paths.volume.isNotEmpty()) return mount.matches(paths.volume) || paths.roots.containsKey(mount.root)
        return mount.contains(paths.file?.path)
    }

    @JvmStatic
    fun isReadable(context: Context, original: Uri?): Boolean {
        if (original == null) return false
        return try {
            open(context, original).use { true }
        } catch (_: IOException) {
            false
        } catch (_: RuntimeException) {
            false
        }
    }

    @JvmStatic
    @Throws(IOException::class)
    fun metadata(context: Context, reader: MediaMetadataRetriever, original: Uri) {
        for (uri in candidates(context, original)) {
            try {
                if (uri.scheme == "file") reader.setDataSource(uri.path) else reader.setDataSource(context, uri)
                return
            } catch (_: Exception) {}
        }
        throw IOException("无法读取音频元数据")
    }

    @JvmStatic
    @Throws(IOException::class)
    fun open(context: Context, original: Uri): InputStream = open(context, original, false)

    private fun open(context: Context, original: Uri, logRecovery: Boolean): InputStream {
        val attempt = Attempt(context, original)
        for (uri in attempt.candidates) {
            try {
                val stream = context.contentResolver.openInputStream(uri) ?: throw FileNotFoundException()
                attempt.remember(context, uri, logRecovery)
                return stream
            } catch (ex: Exception) {
                if (ex !is IOException && ex !is SecurityException && ex !is IllegalArgumentException) throw ex
                attempt.failed(uri, "读流", ex)
            }
        }
        throw attempt.unavailable()
    }

    /** Convert non-seekable document pipes to a seekable, private file for older decoders. */
    @JvmStatic
    @Throws(Exception::class)
    fun cache(context: Context, uri: Uri, cancelled: Callable<Boolean>): File {
        var file: File? = null
        var complete = false
        try {
            val copy = open(context, uri, true).use { input ->
                val target = File.createTempFile("playing-", ".audio", context.cacheDir)
                file = target
                FileOutputStream(target).use { output ->
                    val buffer = ByteArray(65536)
                    while (true) {
                        val count = input.read(buffer)
                        if (count == -1) break
                        if (cancelled.call()) throw InterruptedIOException()
                        if (target.usableSpace < 4 * 1024 * 1024) throw IOException("可用存储空间不足")
                        output.write(buffer, 0, count)
                    }
                }
                target
            }
            complete = true
            return copy
        } finally {
            if (!complete) file?.delete()
        }
    }

    @JvmStatic
    @Throws(IOException::class)
    fun writeLog(context: Context, destination: Uri, data: ByteArray) {
        var failure = IOException("无法写入目标文件")
        for (mode in arrayOf("wt", "w")) {
            try {
                val stream = context.contentResolver.openOutputStream(destination, mode) ?: throw IOException("目标不可写")
                stream.use { it.write(data) }
                return
            } catch (ex: Exception) {
                if (ex !is IOException && ex !is IllegalArgumentException) throw ex
                failure = IOException("无法写入目标文件", ex)
            }
        }
        throw failure
    }
}
