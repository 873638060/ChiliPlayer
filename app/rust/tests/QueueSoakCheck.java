package car.salt.player;

import java.io.File;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Random;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** Desktop JNI soak. Run in its own JVM with -Xmx96m and -Xcheck:jni. */
public final class QueueSoakCheck {
    private static final int SIZE = 2084, ROUNDS = 8, HISTORY = 256;
    private static final long SEED = 0x53414c545f4d32L;
    private final Random seeds = new Random(SEED);
    private final ArrayDeque<Integer> played = new ArrayDeque<>();
    private final int[] order = new int[SIZE];
    private int[] state = new int[5];
    private int cursor, revision;
    private int previews, advances, restores, inserts, previous, manualWraps, autoWraps, evictions;

    private AssertionError error(String detail) {
        return new AssertionError("seed=" + SEED + " advance=" + advances + " cursor=" + cursor
                + " revision=" + revision + " " + detail);
    }

    // Java's shuffle and a bounded record of songs actually visited are the oracle.
    // Navigation never takes an expected index, cursor or history from native output.
    private void shuffle(Random random, int first) {
        ArrayList<Integer> ids = new ArrayList<>(SIZE);
        for (int i = 0; i < SIZE; i++) ids.add(i);
        Collections.shuffle(ids, random);
        Collections.swap(ids, 0, ids.indexOf(first));
        for (int i = 0; i < SIZE; i++) order[i] = ids.get(i);
        cursor = 0;
        revision = seeds.nextInt();
    }

    private void accept(int[] result, boolean pending) {
        int count = pending ? 1 : 0;
        if (result == null || result == state || result.length != 5 + SIZE + count + played.size()
                || result[0] != order[cursor] || result[1] != 1 || result[2] != SIZE
                || result[3] != count || result[4] != played.size())
            throw error("invalid snapshot header or alias");
        int at = 5;
        for (int id : order) {
            if (result[at++] != id) throw error("order entry " + (at - 6));
        }
        if (pending && result[at++] != order[cursor + 1]) throw error("pending");
        for (int id : played) {
            if (result[at++] != id) throw error("history entry " + (at - 6 - SIZE - count));
        }
        state = result;
    }

    private void restore(boolean pending) {
        accept(RustBridge.transition(RustBridge.RESTORE, 0, revision, state), pending);
        restores++;
    }

    private void promote() {
        int from = cursor + 2 + seeds.nextInt(SIZE - cursor - 2);
        int id = order[from];
        System.arraycopy(order, cursor + 1, order, cursor + 2, from - cursor - 1);
        order[cursor + 1] = id;
        accept(RustBridge.transition(RustBridge.INSERT, id, revision, state), true);
        revision = seeds.nextInt();
        inserts++;
        restore(true);
    }

    private void advance(boolean auto, boolean pending) {
        boolean wrap = cursor == SIZE - 1;
        int next = wrap ? order[new Random(revision).nextInt(cursor)] : order[cursor + 1];
        int[] targets = RustBridge.preview(SIZE, order[cursor], 1, pending, revision, order);
        if (targets == null || targets.length != 3 || targets[0] != cursor
                || targets[1] != next || targets[2] != next) throw error("preview");
        previews++;
        if (played.size() == HISTORY) {
            played.removeFirst();
            evictions++;
        }
        played.addLast(order[cursor]);
        if (wrap) {
            long seed = seeds.nextLong();
            int op = auto ? RustBridge.AUTO_ROUND : RustBridge.NEXT_ROUND;
            int[] result = RustBridge.reorder(op, 0, SIZE, revision, seed, state);
            shuffle(new Random(seed), next);
            accept(result, false);
            if (auto) autoWraps++; else manualWraps++;
        } else {
            cursor++;
            int op = auto ? RustBridge.AUTO : RustBridge.NEXT;
            accept(RustBridge.transition(op, 0, revision, state), false);
        }
        advances++;
    }

    private void playRounds() {
        long seed = seeds.nextLong();
        Random first = new Random(seed);
        shuffle(first, first.nextInt(SIZE));
        accept(RustBridge.reorder(RustBridge.SHUFFLE_ALL, 0, SIZE, 0, seed, state), false);
        for (int round = 0; round < ROUNDS; round++) {
            for (int pos = 0; pos < SIZE; pos++) {
                if (pos != cursor) throw error("round position");
                if (pos % 113 == 0 || pos == SIZE - 1) restore(false);
                if (pos > 0 && pos % 97 == 0) {
                    if (played.removeLast() != order[--cursor]) throw error("previous song");
                    accept(RustBridge.transition(RustBridge.PREVIOUS, 0, revision, state), false);
                    previous++;
                    advance(false, false);
                }
                boolean promote = pos % 131 == 0 && pos + 2 < SIZE;
                if (promote) promote();
                advance(pos == SIZE - 1 ? round % 2 == 1 : seeds.nextBoolean(), promote);
            }
            restore(false);
            if (cursor != 0 || played.size() != HISTORY) throw error("lost round history");
        }
        if (autoWraps < 4 || manualWraps < 4 || evictions == 0) throw error("insufficient coverage");
        System.out.println("OK: seed=" + SEED + " size=" + SIZE + " previews=" + previews
                + " advances=" + advances + " manualWraps=" + manualWraps + " autoWraps=" + autoWraps
                + " previous=" + previous + " inserts=" + inserts + " restores=" + restores
                + " historyEvictions=" + evictions);
    }

    private void checkWorker(File marker) throws Exception {
        int submitted = 0, confirmed = 0, closes = 0;
        for (int lifetime = 0; lifetime < 8; lifetime++) {
            LinkedBlockingQueue<String> reports = new LinkedBlockingQueue<>();
            RustBridge bridge = new RustBridge(reports::add, () -> marker);
            try {
                for (int i = 0; i < SIZE; i++) {
                    int p = i % (SIZE - 1);
                    bridge.compare(order[p], 1, false, revision, order, p, order[p + 1], order[p + 1]);
                    submitted++;
                }
                // Only this last observation has a step. Its unique success report
                // proves it ran, even if all the preceding previews were coalesced.
                RustBridge.Step last = new RustBridge.Step(RustBridge.RESTORE, 0, revision, state);
                bridge.compare(order[0], 1, false, revision, order, 0, order[1], order[1], last, state);
                submitted++;
                String preview = reports.poll(5, TimeUnit.SECONDS);
                String replay = reports.poll(5, TimeUnit.SECONDS);
                if (preview == null || !preview.contains("预览一致") || replay == null
                        || !replay.contains("变更一致，操作=恢复") || !bridge.enabled())
                    throw error("worker " + lifetime + " " + preview + " " + replay);
                confirmed++;
                // Close with another burst in flight. These previews have no new
                // success reports, so they never inflate the confirmed step count.
                for (int p = 0; p < 256; p++) {
                    bridge.compare(order[p], 1, false, revision, order, p, order[p + 1], order[p + 1]);
                    submitted++;
                }
            } finally {
                bridge.close();
            }
            bridge.compare(order[0], 1, false, revision, order, -1, -1, -1);
            if (bridge.enabled() || !reports.isEmpty()) throw error("worker after close " + reports);
            closes++;
        }
        // A fresh service must be able to use the same marker immediately after a busy close.
        LinkedBlockingQueue<String> reports = new LinkedBlockingQueue<>();
        RustBridge replacement = new RustBridge(reports::add, () -> marker);
        try {
            replacement.compare(order[0], 1, false, revision, order, 0, order[1], order[1]);
            String preview = reports.poll(5, TimeUnit.SECONDS);
            if (preview == null || !preview.contains("预览一致") || marker.exists())
                throw error("after last close " + preview);
        } finally {
            replacement.close();
        }
        System.out.println("OK: worker submissions=" + submitted + " confirmedFinalReplays="
                + confirmed + " closes=" + closes + " sharedMarkerReused=true (coalesced previews not counted as completed)");
    }

    public static void main(String[] args) throws Exception {
        System.loadLibrary("chili_core");
        if (RustBridge.protocolVersion() != 4) throw new AssertionError("protocol");
        QueueSoakCheck soak = new QueueSoakCheck();
        soak.playRounds();
        soak.checkWorker(new File(args[0], "worker.pending"));
    }
}
