package car.salt.player

import android.content.Context
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.security.KeyStore
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class Server @Throws(Exception::class) constructor(address: String, user: String, @JvmField val secret: String) {
    @JvmField val base: String
    @JvmField val user: String

    init {
        val trimmed = address.trim { it <= ' ' }
        val uri = URI(trimmed)
        if ((!uri.scheme.equals("https", ignoreCase = true) && !uri.scheme.equals("http", ignoreCase = true)) ||
            uri.host == null || uri.userInfo != null || uri.query != null || uri.fragment != null) {
            throw Exception("请输入完整的 HTTP 或 HTTPS 服务器地址")
        }
        base = trimmed.trimEnd('/')
        this.user = user.trim { it <= ' ' }
        if (this.user.isEmpty() || secret.isEmpty()) throw Exception("请输入账号和密码")
    }

    fun account(): String = "$base\n$user"

    companion object {
        @JvmStatic
        @Throws(Exception::class)
        fun key(): SecretKey {
            val store = KeyStore.getInstance("AndroidKeyStore")
            store.load(null)
            val alias = "car.salt.server"
            if (store.containsAlias(alias)) return store.getKey(alias, null) as SecretKey
            val generator = KeyGenerator.getInstance("AES", "AndroidKeyStore")
            val purposes = KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            generator.init(KeyGenParameterSpec.Builder(alias, purposes)
                .setBlockModes("GCM").setEncryptionPaddings("NoPadding").build())
            return generator.generateKey()
        }

        @JvmStatic
        fun enc(value: ByteArray): String = Base64.encodeToString(value, Base64.NO_WRAP)

        @JvmStatic
        @Throws(Exception::class)
        fun load(context: Context): Server {
            val prefs = context.getSharedPreferences("account", 0)
            if (!prefs.contains("secret")) throw Exception("请连接服务器")
            val box = Cipher.getInstance("AES/GCM/NoPadding")
            val iv = Base64.decode(prefs.getString("iv", ""), Base64.DEFAULT)
            box.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
            val bytes = box.doFinal(Base64.decode(prefs.getString("secret", ""), Base64.DEFAULT))
            return Server(prefs.getString("base", "").orEmpty(), prefs.getString("user", "").orEmpty(),
                String(bytes, Charsets.UTF_8))
        }
    }

    @Throws(Exception::class)
    fun save(context: Context) {
        val box = Cipher.getInstance("AES/GCM/NoPadding")
        box.init(Cipher.ENCRYPT_MODE, key())
        context.getSharedPreferences("account", 0).edit()
            .putString("base", base).putString("user", user)
            .putString("secret", enc(box.doFinal(secret.toByteArray(Charsets.UTF_8))))
            .putString("iv", enc(box.iv)).commit()
    }

    @Throws(Exception::class)
    fun url(action: String, vararg params: String): String {
        val salt = UUID.randomUUID().toString().replace("-", "")
        val digest = MessageDigest.getInstance("MD5").digest((secret + salt).toByteArray(Charsets.UTF_8))
        val token = buildString {
            for (byte in digest) append(String.format(Locale.US, "%02x", byte.toInt() and 255))
        }
        val builder = Uri.parse("$base/rest/$action.view").buildUpon()
            .appendQueryParameter("u", user).appendQueryParameter("s", salt)
            .appendQueryParameter("t", token).appendQueryParameter("v", "1.16.1")
            .appendQueryParameter("c", "NewSaltCar").appendQueryParameter("f", "json")
        for (i in params.indices step 2) builder.appendQueryParameter(params[i], params[i + 1])
        return builder.build().toString()
    }

    class ReplyError(safeCode: String) : Exception(safeCode)

    @Throws(Exception::class)
    fun call(action: String, vararg params: String): JSONObject {
        val connection = URL(url(action, *params)).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 9000
            connection.readTimeout = 15000
            connection.instanceFollowRedirects = false
            val status = connection.responseCode
            if (status != 200) throw ReplyError("HTTP $status")
            val bytes = Library.bytes(connection.inputStream, 8 * 1024 * 1024)
            val reply = JSONObject(String(bytes, Charsets.UTF_8)).getJSONObject("subsonic-response")
            if (reply.optString("status") != "ok") {
                throw ReplyError("协议错误 ${reply.optJSONObject("error")?.optInt("code") ?: 0}")
            }
            return reply
        } finally {
            connection.disconnect()
        }
    }

    @Throws(Exception::class)
    fun tracks(array: JSONArray?): ArrayList<Track> {
        val out = ArrayList<Track>()
        if (array == null) return out
        for (i in 0 until array.length()) {
            val song = array.optJSONObject(i) ?: continue
            if (song.optString("id", "").isEmpty()) continue
            val duration = (song.optDouble("duration", 0.0) * 1000).coerceIn(0.0, Int.MAX_VALUE.toDouble())
            val data = JSONObject().put("server", account()).put("id", song.getString("id"))
                .put("title", song.optString("title")).put("artist", song.optString("artist"))
                .put("album", song.optString("album")).put("cover", song.optString("coverArt"))
                .put("duration", duration).put("format", song.optString("suffix"))
            song.optJSONObject("replayGain")?.let { data.put("replayGain", it) }
            out.add(Track(data))
        }
        return out
    }

    @Throws(Exception::class)
    fun stream(track: Track): String {
        if (account() != track["server"]) throw Exception("请切回这首歌所属的服务器账号")
        return url("stream", "id", track.id())
    }
}
