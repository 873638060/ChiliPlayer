package car.salt.player

/** JNI protocol 4 replays the same inputs without touching the player. */
internal object PlaybackEnd {
    const val CURRENT = 1
    const val WANT = 2
    const val FOCUS_PAUSED = 4
    const val LOCAL = 8
    const val CLOSED = 16
    const val READY = 32

    const val UNKNOWN = -1
    const val UNREADABLE = 0
    const val READABLE = 1

    const val IGNORE = 0
    const val ADVANCE = 1
    const val PROBE = 2
    const val PRESERVE = 3

    private const val TOLERANCE_MS = 5000
    private const val REQUIRED = CURRENT or WANT or READY
    private const val BLOCKED = FOCUS_PAUSED or CLOSED
    private const val ALL_FLAGS = REQUIRED or BLOCKED or LOCAL

    @JvmStatic
    fun decide(flags: Int, position: Int, duration: Int, availability: Int): Int {
        if ((flags and ALL_FLAGS.inv()) != 0 || availability !in UNKNOWN..READABLE) return -1
        if ((flags and REQUIRED) != REQUIRED || (flags and BLOCKED) != 0) return IGNORE
        if ((flags and LOCAL) != 0 && position >= 0 && duration.toLong() - position > TOLERANCE_MS) {
            if (availability == UNKNOWN) return PROBE
            if (availability == UNREADABLE) return PRESERVE
        }
        return ADVANCE
    }
}
