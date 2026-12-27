package car.salt.player;

import android.content.SharedPreferences;

/** Selection is fixed for a service lifetime. Only an explicit trial can consume Rust output. */
final class QueueStrategy {
    static final String KEY="queueStrategy";
    static final String COMPARE="compare", TRIAL="trial", JAVA="java";

    private QueueStrategy() {}

    static String configured(SharedPreferences prefs) {
        try {
            String value=prefs.getString(KEY,COMPARE);
            if(JAVA.equals(value)||TRIAL.equals(value))return value;
        } catch(ClassCastException ignored) {
            // Unknown settings from an older build must not enable a trial.
        }
        return COMPARE;
    }

    static String consume(SharedPreferences prefs) {
        String value=configured(prefs);
        if(!TRIAL.equals(value))return value;
        // Clear the one-shot request before the first JNI call, including after a process exit.
        return prefs.edit().remove(KEY).commit()?TRIAL:COMPARE;
    }

    static String label(String value) {
        if(TRIAL.equals(value))return "试用 Rust 下一首（限一次服务）";
        if(JAVA.equals(value))return "仅用 Java";
        return "Java 播放，Rust 对照（默认）";
    }
}
