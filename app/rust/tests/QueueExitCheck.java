package car.salt.player;

import java.io.File;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** Run each scenario in a fresh host JVM, sharing one dedicated marker directory. */
public final class QueueExitCheck {
    private static void expect(LinkedBlockingQueue<String> reports, String text) throws Exception {
        String report = reports.poll(5, TimeUnit.SECONDS);
        if (report == null || !report.contains(text))
            throw new AssertionError("Expected " + text + ", received " + report);
    }

    private static void assertClean(File marker) {
        // Reports are delivered only after leaving the protected JNI window.
        if (marker.exists()) throw new AssertionError("Stale marker " + marker);
    }

    private static void checkMarkerError(File marker, String reason) throws Exception {
        LinkedBlockingQueue<String> reports = new LinkedBlockingQueue<>();
        RustBridge bridge = new RustBridge(reports::add, () -> marker);
        try {
            bridge.compare(0, 0, false, 123, new int[]{0, 1}, 0, 1, 1);
            expect(reports, reason);
            if (bridge.enabled() || !reports.isEmpty()) throw new AssertionError("Marker error ignored");
        } finally {
            bridge.close();
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 2) throw new IllegalArgumentException("Expected scenario and directory");
        String scenario = args[0];
        File dir = new File(args[1]);
        if (!dir.isDirectory()) throw new AssertionError("Missing marker directory");
        File old = new File(dir, "chili-jni-44.pending");
        File next = new File(dir, "chili-jni-45.pending");
        if (next.exists()) throw new AssertionError("Unexpected new-version marker");
        switch (scenario) {
            case "exit":
                if (old.exists()) throw new AssertionError("Exit scenario needs a clean start");
                break;
            case "blocked":
            case "recovered":
                if (!old.isFile()) throw new AssertionError("Interrupted JNI call left no marker");
                break;
            case "normal-error": break;
            default: throw new IllegalArgumentException(scenario);
        }

        File marker = "exit".equals(scenario) || "blocked".equals(scenario) ? old : next;
        LinkedBlockingQueue<String> reports = new LinkedBlockingQueue<>();
        RustBridge bridge = new RustBridge(reports::add, () -> marker);
        try {
            bridge.compare(0, 0, false, 123, new int[]{0, 1}, 0, 1, 1);
            switch (scenario) {
                case "exit":
                    // Only the fixture's native handshake can produce the expected exit code.
                    String unexpected = reports.poll(5, TimeUnit.SECONDS);
                    throw new AssertionError("JNI fixture did not terminate the child JVM: " + unexpected);
                case "blocked":
                    expect(reports, "上次 JNI 调用未完成");
                    if (bridge.enabled()) throw new AssertionError("Same version retried JNI");
                    break;
                case "recovered":
                    expect(reports, "预览一致");
                    if (!bridge.enabled()) throw new AssertionError("New version still blocked");
                    assertClean(next);
                    // An ordinary result mismatch must not poison future launches either.
                    bridge.compare(0, 0, false, 123, new int[]{0, 1}, 0, 0, 1);
                    expect(reports, "预览不一致");
                    if (bridge.enabled()) throw new AssertionError("Mismatch was ignored");
                    assertClean(next);
                    break;
                case "normal-error":
                    expect(reports, "UnsatisfiedLinkError");
                    if (bridge.enabled()) throw new AssertionError("Missing library was ignored");
                    assertClean(next);
                    break;
            }
        } finally {
            bridge.close();
        }
        if ("blocked".equals(scenario) && !old.isFile())
            throw new AssertionError("Same version cleared the interrupted-call marker");
        if (!reports.isEmpty()) throw new AssertionError("Unexpected reports " + reports);
        if ("recovered".equals(scenario)) {
            // No directory creation or OS permission changes needed to exercise I/O faults.
            checkMarkerError(new File(dir, "absent/subdir.pending"), "IOException");
            File stuck = new File(dir, "stuck.pending") {
                @Override public boolean delete() { return false; }
            };
            checkMarkerError(stuck, "JNI 标记清理失败");
            if (!stuck.isFile()) throw new AssertionError("Expected uncleared marker");
            checkMarkerError(stuck, "上次 JNI 调用未完成");
            System.out.println("OK: marker creation and cleanup failures");
        }
        System.out.println("OK: JNI marker " + scenario);
    }
}
