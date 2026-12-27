package car.salt.player;

import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** Exercises the real worker in separate JVMs, without switches in the Android app. */
public final class QueueFaultCheck {
    private static void expect(LinkedBlockingQueue<String> events, String text) throws Exception {
        String actual = events.poll(5, TimeUnit.SECONDS);
        if (actual == null || !actual.contains(text)) {
            throw new AssertionError("Expected " + text + ", received " + actual);
        }
    }

    private static void replace(RustBridge bridge, boolean wrongOrder) {
        int[] empty = {0,0,0,0,0};
        RustBridge.Step step = new RustBridge.Step(RustBridge.REPLACE,0,123,empty,3,0L);
        int[] order = wrongOrder ? new int[]{0,2,1} : new int[]{0,1,2};
        int[] after = {0,0,3,0,0,0,order[1],order[2]};
        // The preview of this observation matches. Only the full replay can catch the error.
        bridge.compare(0,0,false,456,order,0,order[1],order[1],step,after);
    }

    public static void main(String[] args) throws Exception {
        String scenario = args[0];
        LinkedBlockingQueue<String> events = new LinkedBlockingQueue<>();
        RustBridge bridge = new RustBridge(events::add);
        try {
            replace(bridge,true);
            switch (scenario) {
                case "missing": expect(events,"UnsatisfiedLinkError"); break;
                case "protocol2": expect(events,"协议不匹配，版本=2"); break;
                case "protocol4": expect(events,"协议不匹配，版本=4"); break;
                case "mismatch":
                    expect(events,"预览一致");
                    expect(events,"变更不一致");
                    break;
                default: throw new AssertionError(scenario);
            }
            if (bridge.enabled()) throw new AssertionError("worker still enabled");
            replace(bridge,false);
        } finally {
            bridge.close();
        }
        if (!events.isEmpty()) throw new AssertionError("unexpected reports " + events);
        if ("mismatch".equals(scenario)) {
            RustBridge restarted = new RustBridge(events::add);
            try {
                replace(restarted,false);
                expect(events,"预览一致");
                expect(events,"变更一致");
                if (!restarted.enabled()) throw new AssertionError("disabled across service lifetime");
            } finally {
                restarted.close();
            }
        }
        System.out.println("OK: worker " + scenario);
    }
}
