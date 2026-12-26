package car.salt.player;

/** Java playback decision. JNI protocol 4 replays these inputs without touching the player. */
final class PlaybackEnd {
    static final int CURRENT=1, WANT=2, FOCUS_PAUSED=4, LOCAL=8, CLOSED=16, READY=32;
    static final int UNKNOWN=-1, UNREADABLE=0, READABLE=1;
    static final int IGNORE=0, ADVANCE=1, PROBE=2, PRESERVE=3;
    private static final int TOLERANCE_MS=5000;

    private PlaybackEnd() {}

    static int decide(int flags, int position, int duration, int availability) {
        if ((flags & ~(CURRENT|WANT|FOCUS_PAUSED|LOCAL|CLOSED|READY))!=0
                || availability<UNKNOWN || availability>READABLE) return -1;
        if ((flags & CURRENT)==0 || (flags & WANT)==0 || (flags & READY)==0
                || (flags & (FOCUS_PAUSED|CLOSED))!=0) return IGNORE;
        if ((flags & LOCAL)!=0 && position>=0 && (long)duration-position>TOLERANCE_MS) {
            if (availability==UNKNOWN) return PROBE;
            if (availability==UNREADABLE) return PRESERVE;
        }
        return ADVANCE;
    }
}
