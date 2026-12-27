package car.salt.player

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.os.Parcelable
import android.os.storage.StorageManager
import android.os.storage.StorageVolume
import java.io.File
import java.util.Locale

/** Roots reported by Android for the specific volume requested by the saved document. */
internal object StorageRoutes {
    class Mount(@JvmField val root: File, @JvmField val id: String, @JvmField val state: String) {
        fun matches(volume: String): Boolean =
            volume.equals(id, ignoreCase = true) || volume.equals(root.name, ignoreCase = true)

        fun contains(path: String?): Boolean =
            path != null && (root.path == path || path.startsWith(root.path + File.separator))

        fun label(): String = volumeLabel(id.ifEmpty { root.name })
    }

    private val broadcasts = LinkedHashMap<File, Mount>()
    private val safeVolume = Regex("[A-Za-z0-9_-]+")
    private val numericState = Regex("[0-9]+")

    @JvmStatic
    @Suppress("DEPRECATION")
    fun observe(intent: Intent): Mount? {
        val root = File(intent.data?.path ?: return null)
        if (!root.isAbsolute || root.parent == null) return null
        var id = ""
        if (Build.VERSION.SDK_INT >= 24) {
            try {
                val volume = intent.getParcelableExtra<Parcelable>(StorageVolume.EXTRA_STORAGE_VOLUME)
                if (volume is StorageVolume) id = if (volume.isPrimary) "primary" else volume.uuid.orEmpty()
            } catch (_: RuntimeException) {}
        }
        val state = when (intent.action) {
            Intent.ACTION_MEDIA_MOUNTED -> Environment.MEDIA_MOUNTED
            Intent.ACTION_MEDIA_BAD_REMOVAL -> Environment.MEDIA_BAD_REMOVAL
            Intent.ACTION_MEDIA_EJECT -> Environment.MEDIA_EJECTING
            Intent.ACTION_MEDIA_REMOVED -> Environment.MEDIA_REMOVED
            else -> Environment.MEDIA_UNMOUNTED
        }
        val mount = Mount(root, id, state)
        synchronized(broadcasts) {
            if (mounted(state) && id.isNotEmpty()) {
                val previous = broadcasts.values.iterator()
                while (previous.hasNext()) {
                    if (previous.next().id.equals(id, ignoreCase = true)) previous.remove()
                }
            }
            broadcasts.remove(root)
            broadcasts[root] = mount
            if (broadcasts.size > 16) broadcasts.remove(broadcasts.keys.first())
        }
        return mount
    }

    @JvmStatic
    @Suppress("DEPRECATION")
    fun roots(context: Context, volume: String): Map<File, String> {
        val roots = LinkedHashMap<File, String>()
        val recent = synchronized(broadcasts) { ArrayList(broadcasts.values) }
        for (mount in recent.asReversed()) {
            if (mount.matches(volume)) roots[mount.root] = mount.state
        }
        val manager = context.getSystemService(StorageManager::class.java)
        if (manager != null) {
            if (Build.VERSION.SDK_INT >= 24) {
                try {
                    for (item in manager.storageVolumes) addVolume(roots, volume, item)
                } catch (_: RuntimeException) {}
            }
            for (method in arrayOf("getVolumeList", "getVolumes")) {
                when (val values = invoke(manager, method)) {
                    is Array<*> -> for (item in values) addVolume(roots, volume, item)
                    is Iterable<*> -> for (item in values) addVolume(roots, volume, item)
                }
            }
        }
        if (volume.equals("primary", ignoreCase = true)) {
            addRoot(roots, Environment.getExternalStorageDirectory(), "")
        } else if (safeVolume.matches(volume)) {
            val fallback = File("/storage", volume)
            try {
                addRoot(roots, fallback, if (fallback.isDirectory) "" else Environment.MEDIA_UNKNOWN)
            } catch (_: SecurityException) {
                addRoot(roots, fallback, Environment.MEDIA_UNKNOWN)
            }
        }
        return roots
    }

    private fun addVolume(roots: MutableMap<File, String>, volume: String, item: Any?) {
        if (item == null) return
        val directory = if (Build.VERSION.SDK_INT >= 30 && item is StorageVolume) item.directory else null
        val root = when (val path = directory ?: invoke(item, "getPathFile") ?: invoke(item, "getPath")) {
            is File -> path
            is String -> File(path)
            else -> return
        }
        if ((invoke(item, "isPrimary") == true && volume.equals("primary", ignoreCase = true)) ||
            volume.equals(root.name, ignoreCase = true) ||
            volume.equals(value(item, "getUuid"), ignoreCase = true) ||
            volume.equals(value(item, "getFsUuid"), ignoreCase = true)
        ) {
            addRoot(roots, root, value(item, "getState"))
        }
    }

    private fun addRoot(roots: MutableMap<File, String>, root: File?, reportedState: String) {
        if (root == null || !root.isAbsolute || root.parent == null) return
        val reported = if (reportedState.isEmpty() || numericState.matches(reportedState)) state(root) else reportedState
        val existing = roots[root]
        if (existing == null || existing == Environment.MEDIA_UNKNOWN) roots[root] = reported
    }

    @JvmStatic
    fun mounted(state: String?): Boolean =
        state == Environment.MEDIA_MOUNTED || state == Environment.MEDIA_MOUNTED_READ_ONLY

    @JvmStatic
    fun unavailable(state: String): Boolean = when (state) {
        Environment.MEDIA_UNMOUNTED, Environment.MEDIA_REMOVED, Environment.MEDIA_BAD_REMOVAL,
        Environment.MEDIA_CHECKING, Environment.MEDIA_EJECTING, Environment.MEDIA_UNMOUNTABLE,
        Environment.MEDIA_NOFS, Environment.MEDIA_SHARED -> true
        else -> false
    }

    @JvmStatic
    fun state(file: File): String = try {
        Environment.getExternalStorageState(file).orEmpty()
    } catch (_: RuntimeException) {
        Environment.MEDIA_UNKNOWN
    }

    @JvmStatic
    fun volumeLabel(volume: String): String = when {
        volume.isEmpty() -> "未知"
        volume.equals("primary", ignoreCase = true) -> "主存储"
        else -> "卷#" + Integer.toHexString(volume.lowercase(Locale.ROOT).hashCode())
    }

    private fun invoke(target: Any, method: String): Any? = try {
        target.javaClass.getMethod(method).invoke(target)
    } catch (_: Exception) {
        null
    }

    private fun value(target: Any, method: String): String = invoke(target, method)?.toString().orEmpty()
}
