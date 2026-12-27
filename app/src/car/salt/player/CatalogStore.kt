package car.salt.player

import android.content.Context
import org.json.JSONObject
import java.io.IOException

object CatalogStore {
    class Snapshot {
        @JvmField val songs = ArrayList<Track>()
        @JvmField var found = false
        @JvmField var complete = false
        @JvmField var error = ""
    }

    @JvmStatic
    fun owner(context: Context): String {
        val prefs = context.getSharedPreferences("account", 0)
        return "${prefs.getString("base", "")}\n${prefs.getString("user", "")}"
    }

    @JvmStatic
    fun load(context: Context): Snapshot {
        val result = Snapshot()
        val account = owner(context)
        try {
            val data = Store.readJson(context, "server-catalog-v2")
            if (data is JSONObject && account == data.getString("owner")) {
                result.songs.addAll(Track.unpack(data.getJSONArray("songs")))
                result.complete = data.optBoolean("complete")
                result.found = true
            }
            if (!result.found && account == context.getSharedPreferences("account", 0).getString("catalogOwner", "")) {
                result.songs.addAll(Track.unpack(Library.load(context, "server-catalog")))
                result.found = true
                result.complete = true
                try {
                    save(context, account, result.songs, true)
                } catch (_: Exception) {
                    result.error = "旧曲库已恢复，但迁移保存失败"
                }
            }
            Journal.event(context, "服务器缓存恢复 ${result.songs.size} 首；完整=${result.complete}")
        } catch (error: Exception) {
            result.error = "服务器缓存读取失败，原文件已保留"
            Journal.event(context, "${result.error} · ${error.javaClass.simpleName}")
        }
        return result
    }

    @JvmStatic
    fun restore(context: Context): ArrayList<Track> = load(context).songs

    @JvmStatic
    @Synchronized
    @Throws(Exception::class)
    fun save(context: Context, owner: String, songs: Collection<Track>, complete: Boolean) {
        if (owner != owner(context)) throw IOException("账号已切换，已取消保存")
        val data = JSONObject().put("owner", owner).put("complete", complete)
            .put("songs", Track.pack(ArrayList(songs)))
        Store.save(context, "server-catalog-v2", data.toString().toByteArray(Charsets.UTF_8))
    }
}
