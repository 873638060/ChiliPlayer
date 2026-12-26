package car.salt.player;

import java.util.Arrays;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Read-only queue diagnostics. Neither the worker nor native code owns playback. */
final class RustBridge {
    interface Reporter { void log(String message); }

    static native int protocolVersion();
    static native int[] preview(int size, int index, int mode, boolean hasPending,
                                int revisionHash, int[] order);

    // A new snapshot supersedes queued observations during rapid track changes.
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(
            1, 1, 10, TimeUnit.SECONDS, new ArrayBlockingQueue<Runnable>(1),
            new ThreadPoolExecutor.DiscardOldestPolicy());
    private final Reporter reporter;
    private volatile boolean disabled;
    private boolean loaded, confirmed;

    RustBridge(Reporter reporter) {
        this.reporter = reporter;
        worker.allowCoreThreadTimeOut(true);
    }

    boolean enabled() { return !disabled; }

    // order is an immutable snapshot, never the live Java queue.
    void compare(int index, int mode, boolean pending, int revisionHash, int[] order,
                 int cursor, int manual, int natural) {
        if (disabled) return;
        worker.execute(() -> {
            if (disabled) return;
            try {
                if (!loaded) {
                    System.loadLibrary("chili_core");
                    int protocol = protocolVersion();
                    if (protocol != 1) {
                        disable("Rust 队列对照协议不匹配，版本=" + protocol);
                        return;
                    }
                    loaded = true;
                }
                int[] actual = preview(order.length, index, mode, pending, revisionHash, order);
                if (disabled) return;
                int[] expected = {cursor, manual, natural};
                if (!Arrays.equals(expected, actual)) {
                    disable("Rust 队列预览不一致，已停用对照，条数=" + order.length
                            + "，模式=" + mode + "，Java=" + Arrays.toString(expected)
                            + "，Rust=" + Arrays.toString(actual));
                } else if (!confirmed && order.length > 0) {
                    confirmed = true;
                    reporter.log("Rust 队列预览一致，条数=" + order.length);
                }
            } catch (LinkageError | RuntimeException e) {
                disable("Rust 队列对照不可用 · " + e.getClass().getSimpleName());
            }
        });
    }

    private void disable(String reason) {
        if (disabled) return;
        disabled = true;
        reporter.log(reason);
    }

    void close() {
        disabled = true;
        worker.shutdownNow();
    }
}
