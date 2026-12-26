package car.salt.player;

import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** Runs with a desktop JVM and the actual JNI library, without an Android device. */
public final class QueueBridgeCheck {
    private static int checks;

    private static void check(int[] order, int cursor, int mode, boolean pending, int hash) {
        int index = order.length == 0 ? 0 : order[cursor];
        int manual = -1;
        if (order.length != 0) {
            if (cursor + 1 < order.length) manual = order[cursor + 1];
            else if (mode == 1 && cursor > 0) manual = order[new Random(hash).nextInt(cursor)];
            else manual = order[0];
        }
        int natural = mode == 2 && !pending && cursor >= 0 ? index : manual;
        int[] expected = {cursor, manual, natural};
        int[] original = order.clone();
        int[] actual = RustBridge.preview(order.length, index, mode, pending, hash, order);
        if (!Arrays.equals(actual, expected) || !Arrays.equals(original, order)) {
            throw new AssertionError("case " + checks + ": " + Arrays.toString(actual)
                    + " expected " + Arrays.toString(expected));
        }
        checks++;
    }

    public static void main(String[] args) throws Exception {
        System.loadLibrary("chili_core");
        if (RustBridge.protocolVersion() != 1) throw new AssertionError("protocol");
        check(new int[0], -1, 0, false, 0);
        Random random = new Random(87363);
        for (int size : new int[]{1, 2, 7, 17, 256, 2084, 2085}) {
            int[] order = new int[size];
            for (int i = 0; i < size; ++i) order[i] = i;
            for (int round = 0; round < 50; ++round) {
                for (int i = size - 1; i > 0; --i) {
                    int j = random.nextInt(i + 1);
                    int item = order[i];
                    order[i] = order[j];
                    order[j] = item;
                }
                int hash = round == 0 ? Integer.MIN_VALUE : random.nextInt();
                for (int mode = 0; mode < 3; ++mode) {
                    for (int cursor : new int[]{0, random.nextInt(size), size - 1}) {
                        check(order, cursor, mode, false, hash);
                        check(order, cursor, mode, true, hash);
                    }
                }
            }
        }
        if (RustBridge.preview(1, 0, 0, false, 0, null) != null
                || RustBridge.preview(2, 0, 0, false, 0, new int[]{0}) != null
                || RustBridge.preview(2, 0, 0, false, 0, new int[]{0, 0}) != null
                || RustBridge.preview(1, 1, 0, false, 0, new int[]{0}) != null) {
            throw new AssertionError("invalid snapshot accepted");
        }
        LinkedBlockingQueue<String> reports = new LinkedBlockingQueue<>();
        RustBridge bridge = new RustBridge(reports::add);
        try {
            bridge.compare(1, 2, false, 0, new int[]{0, 1}, 1, 0, 1);
            if (reports.poll(5, TimeUnit.SECONDS) == null || !bridge.enabled())
                throw new AssertionError("worker did not confirm preview");
            bridge.compare(1, 2, false, 0, new int[]{0, 1}, 1, 0, 0);
            if (reports.poll(5, TimeUnit.SECONDS) == null || bridge.enabled())
                throw new AssertionError("mismatch must disable comparison");
        } finally {
            bridge.close();
        }
        System.out.println("OK: " + checks + " queue previews, invalid inputs and worker fallback");
    }
}
