package car.salt.player

import java.nio.*
import java.nio.charset.*
import java.util.*
import java.util.regex.*
import org.json.*

internal object Lyrics {

    @JvmStatic
    fun decode(bytes: ByteArray?): String {
        if (bytes == null) {
            return ""
        }
        if (bytes.size >= 2 && ((bytes[0] == (0xff).toByte() && bytes[1] == (0xfe).toByte()) || (bytes[0] == (0xfe).toByte() && bytes[1] == (0xff).toByte()))) {
            return String(bytes, Charset.forName("UTF-16"))
        }
        try {
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString().replace("\uFEFF", "")
        } catch (e: java.nio.charset.CharacterCodingException) {
            return String(bytes, Charset.forName("GB18030"))
        }
    }

    @JvmStatic
    fun parse(text: String): TreeMap<Int, String> {
        val parsed = TreeMap<Int, String>()
        var offset: Long = 0L
        val adjustment: Matcher = Pattern.compile("(?i)\\[offset:([+-]?\\d+)\\]").matcher(text)
        while (adjustment.find()) {
            try {
                offset = adjustment.group(1)!!.toLong()
            } catch (ignored: Exception) {
            }
        }
        val pat: Pattern = Pattern.compile("\\[(\\d{1,6}):(\\d{2})(?:[.:](\\d{1,3}))?\\]")
        val stamps = ArrayList<Int>()
        for (line in text.split("\n")) {
            val m: Matcher = pat.matcher(line)
            val word: String = pat.matcher(line).replaceAll("").trim { it <= ' ' }
            if (m.find()) {
                stamps.clear()
                do {
                    val fraction: String = ((if (m.group(3) == null) "" else m.group(3))) + "000"
                    val time: Long = (m.group(1)!!.toLong() * 60 + m.group(2)!!.toInt()) * 1000 + Integer.parseInt(fraction.substring(0, 3)) - offset
                    val stamp: Int = (Math.max(0L, Math.min((Integer.MAX_VALUE).toLong(), time))).toInt()
                    stamps.add(stamp)
                    mergeLine(parsed, stamp, word)
                } while (m.find())
            } else if (word.isNotEmpty() && !word.startsWith("[")) {
                for (stamp in stamps) {
                    mergeLine(parsed, stamp, word)
                }
            } else {
                stamps.clear()
            }
        }
        return parsed
    }

    @JvmStatic
    private fun hanOnlyLanguage(value: String): Boolean {
        var han: Boolean = false
        for (i in 0 until value.length) {
            val c: Char = value[i]
            if (c.code in 0x3400..0x9fff) {
                han = true
            } else if (Character.isLetter(c)) {
                return false
            }
        }
        return han
    }

    @JvmStatic
    private fun mergeLine(result: TreeMap<Int, String>, time: Int, word: String) {
        val old: String? = result.get(time)
        if (old == null || old.isEmpty()) {
            result.put(time, word)
            return
        }
        if (word.isEmpty() || old.split("\n").contains(word)) {
            return
        }
        result.put(time, (if (hanOnlyLanguage(old) && !hanOnlyLanguage(word)) word + "\n" + old else old + "\n" + word))
    }

    @JvmStatic
    fun structured(reply: JSONObject): String {
        val list: JSONObject? = reply.optJSONObject("lyricsList")
        val all: JSONArray? = (if (list == null) null else list.optJSONArray("structuredLyrics"))
        if (all == null) {
            return ""
        }
        var original: JSONObject? = null
        var chinese: JSONObject? = null
        for (i in 0 until all.length()) {
            val track: JSONObject? = all.optJSONObject(i)
            if (track == null || track.optJSONArray("line") == null || track.optJSONArray("line")!!.length() == 0) {
                continue
            }
            val lang: String = track.optString("lang").lowercase(Locale.ROOT)
            if (lang.matches(Regex("(zh|zho|chi|cmn)([-_].*)?"))) {
                if (chinese == null || (!chinese.optBoolean("synced") && track.optBoolean("synced"))) {
                    chinese = track
                }
            } else if (original == null || (!original.optBoolean("synced") && track.optBoolean("synced"))) {
                original = track
            }
        }
        if (original == null) {
            original = chinese
            chinese = null
        }
        if (original == null) {
            return ""
        }
        val rows = original.getJSONArray("line")
        val translations: MutableMap<Long, String> = HashMap<Long, String>()
        if (chinese != null && original.optBoolean("synced") && chinese.optBoolean("synced")) {
            val entries = chinese.getJSONArray("line")
            for (i in 0 until entries.length()) {
                val row: JSONObject? = entries.optJSONObject(i)
                if (row != null && row.has("start")) {
                    translations.put(row.optLong("start") - chinese.optLong("offset"), row.optString("value"))
                }
            }
        }
        val out = StringBuilder()
        for (i in 0 until rows.length()) {
            val row: JSONObject? = rows.optJSONObject(i)
            if (row == null) {
                continue
            }
            var prefix: String = ""
            var translation: String? = null
            if (original.optBoolean("synced") && row.has("start")) {
                var time: Long = row.optLong("start") - original.optLong("offset")
                translation = translations.get(time)
                time = Math.max(0L, time)
                prefix = String.format(Locale.ROOT, "[%02d:%02d.%03d]", time / 60000, time / 1000 % 60, time % 1000)
            } else if (chinese != null && !original.optBoolean("synced") && !chinese.optBoolean("synced") && chinese.optJSONArray("line")!!.length() == rows.length()) {
                val second: JSONObject? = chinese.optJSONArray("line")!!.optJSONObject(i)
                if (second != null) {
                    translation = second.optString("value")
                }
            }
            val value: String = row.optString("value")
            out.append(prefix).append(value).append('\n')
            if (translation != null && !translation.isEmpty() && !translation.equals(value)) {
                out.append(prefix).append(translation).append('\n')
            }
        }
        return out.toString()
    }
}
