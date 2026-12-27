package car.salt.player

import android.content.SharedPreferences

/** A setting takes effect at service creation. An older opt-out stays diagnostic-only. */
internal object QueueStrategy {
    const val KEY = "queueStrategy"
    const val RUST = "rust"
    const val COMPARE = "compare"

    @JvmStatic
    fun configured(prefs: SharedPreferences): String = try {
        when (prefs.getString(KEY, RUST)) {
            COMPARE, "java" -> COMPARE
            else -> RUST // Includes the former one-shot setting "trial".
        }
    } catch (_: ClassCastException) {
        RUST
    }

    @JvmStatic
    fun consume(prefs: SharedPreferences): String = configured(prefs)

    @JvmStatic
    fun label(value: String?): String = when (value) {
        COMPARE -> "Rust 对照（诊断）"
        else -> "Rust 选曲（默认）"
    }
}
