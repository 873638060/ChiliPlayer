package car.salt.player

import org.json.JSONArray
import org.json.JSONObject

class Track(@JvmField val data: JSONObject) {
    operator fun get(key: String): String = data.optString(key, "")
    fun id(): String = get("id")
    fun title(): String = get("title")
    fun remote(): Boolean = get("server").isNotEmpty()

    fun mediaKey(): String = if (remote()) {
        "${get("server")}|${id()}"
    } else {
        "${id()}|${get("size")}|${get("mtime")}"
    }

    companion object {
        @JvmStatic
        fun pack(list: List<Track>): JSONArray {
            val array = JSONArray()
            for (track in list) array.put(track.data)
            return array
        }

        @JvmStatic
        fun unpack(array: JSONArray?): ArrayList<Track> {
            val list = ArrayList<Track>()
            if (array != null) {
                for (i in 0 until array.length()) {
                    val data = array.optJSONObject(i) ?: continue
                    list.add(Track(data))
                }
            }
            return list
        }
    }
}
