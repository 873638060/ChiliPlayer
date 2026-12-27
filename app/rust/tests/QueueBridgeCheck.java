package car.salt.player;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Random;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** Shared checks for the desktop JVM and an Android emulator, using the actual JNI library. */
public final class QueueBridgeCheck {
    private static int checks, navigations;
    private static int transitions, rejected, reorders, rejectedReorders;
    private static final int RESTORE = 0, SELECT = 1, NEXT = 2, AUTO = 3, PREVIOUS = 4,
            INSERT = 5, REMOVE = 6, CLEAR = 7, CYCLE = 8;
    private static final int ENTER_SHUFFLE = 9, WRAP_NEXT = 10, WRAP_AUTO = 11,
            REPLACE = 12, SHUFFLE_ALL = 13;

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
        int previous = order.length == 0 ? -1 : order[cursor == 0 ? order.length - 1 : cursor - 1];
        checkNavigation(order, original, index, mode, pending, hash, -1,
                new int[]{cursor, manual, natural, previous});
        if (order.length != 0) {
            // A repeated history entry is valid, even with a distinct preceding track.
            int history = pending ? index : order[(cursor + 1) % order.length];
            checkNavigation(order, original, index, mode, pending, hash, history,
                    new int[]{cursor, manual, natural, history});
        }
        checks++;
    }

    private static void checkNavigation(int[] order, int[] original, int index, int mode,
                                        boolean pending, int hash, int history, int[] expected) {
        int[] actual = RustBridge.navigation(order.length, index, mode, pending, hash, order, history);
        if (!Arrays.equals(actual, expected) || !Arrays.equals(order, original)) {
            throw new AssertionError("navigation " + navigations + " history=" + history
                    + " actual=" + Arrays.toString(actual) + " expected=" + Arrays.toString(expected));
        }
        navigations++;
    }

    private static void rejectInvalidNavigation() {
        for (int tail : new int[]{Integer.MIN_VALUE, -2, 2, Integer.MAX_VALUE}) {
            if (RustBridge.navigation(2, 0, 1, false, 0, new int[]{1, 0}, tail) != null)
                throw new AssertionError("invalid history accepted: " + tail);
        }
        if (RustBridge.navigation(0, 0, 0, false, 0, new int[0], 0) != null
                || RustBridge.navigation(1, 0, 0, false, 0, null, -1) != null
                || RustBridge.navigation(2, 0, 0, false, 0, new int[]{0}, -1) != null
                || RustBridge.navigation(2, 0, 0, false, 0, new int[]{0, 0}, 1) != null
                || RustBridge.navigation(1, -1, 0, false, 0, new int[]{0}, -1) != null
                || RustBridge.navigation(1, 1, 0, false, 0, new int[]{0}, -1) != null
                || RustBridge.navigation(1, 0, 3, false, 0, new int[]{0}, -1) != null) {
            throw new AssertionError("invalid navigation accepted");
        }
    }

    private static void transition(int op, int arg, int[] before, int[] expected) {
        int[] input = before == null ? null : before.clone();
        int[] actual = RustBridge.transition(op, arg, 31 * transitions + rejected, input);
        if (!Arrays.equals(before, input) || !Arrays.equals(expected, actual)) {
            throw new AssertionError("transition " + transitions + "/" + rejected
                    + " op=" + op + " arg=" + arg + " before=" + Arrays.toString(before)
                    + " expected=" + Arrays.toString(expected) + " actual=" + Arrays.toString(actual));
        }
        if (expected == null) rejected++;
        else transitions++;
    }

    private static void reorder(int op, int arg, int size, int hash, long seed,
                                int[] before, int[] expected) {
        int[] input = before == null ? null : before.clone();
        int[] actual = RustBridge.reorder(op, arg, size, hash, seed, input);
        if (!Arrays.equals(before, input) || !Arrays.equals(expected, actual)) {
            int at = 0;
            if (expected != null && actual != null)
                while (at < expected.length && at < actual.length && expected[at] == actual[at]) at++;
            throw new AssertionError("reorder " + reorders + "/" + rejectedReorders
                    + " op=" + op + " arg=" + arg + " size=" + size + " hash=" + hash
                    + " seed=" + seed + " offset=" + at + " inputChanged=" + !Arrays.equals(before, input));
        }
        if (expected == null) rejectedReorders++;
        else reorders++;
    }

    // Model Deck using stable track identities. Only serialization derives source indices,
    // so insertion/removal tests do not copy the native index-shifting algorithm.
    private static final class Model {
        final List<Object> source = new ArrayList<>(), order = new ArrayList<>();
        final List<Object> pending = new ArrayList<>(), history = new ArrayList<>();
        Object current;
        int mode;

        Model(int size, int mode, Random random) {
            this.mode = mode;
            for (int i = 0; i < size; i++) source.add(new Object());
            order.addAll(source);
            if (mode == 1) Collections.shuffle(order, random);
            current = size == 0 ? null : order.get(0);
        }

        int[] snapshot() {
            int[] state = new int[5 + order.size() + pending.size() + history.size()];
            IdentityHashMap<Object,Integer> indices = new IdentityHashMap<>(source.size());
            for (int i = 0; i < source.size(); i++) indices.put(source.get(i), i);
            state[0] = current == null ? 0 : indices.get(current);
            state[1] = mode;
            state[2] = source.size();
            state[3] = pending.size();
            state[4] = history.size();
            int i = 5;
            for (List<Object> list : Arrays.asList(order, pending, history))
                for (Object song : list) state[i++] = indices.get(song);
            return state;
        }

        void placePending() {
            pending.remove(current);
            order.removeAll(pending);
            order.addAll(order.indexOf(current) + 1, pending);
        }

        void reordered(int op, int arg, int size, int hash, long seed) {
            int[] before = snapshot();
            Random random = new Random(seed);
            if (op == ENTER_SHUFFLE) {
                mode = 1;
            } else if (op == WRAP_NEXT || op == WRAP_AUTO) {
                // The old revision selects the next track independently of the new shuffle.
                history.add(current);
                if (history.size() > 256) history.remove(0);
                current = order.get(new Random(hash).nextInt(order.size() - 1));
            } else if (op == REPLACE || op == SHUFFLE_ALL) {
                source.clear();
                for (int i = 0; i < size; i++) source.add(new Object());
                pending.clear();
                history.clear();
                if (op == SHUFFLE_ALL) mode = 1;
                current = source.get(op == SHUFFLE_ALL ? random.nextInt(size) : arg);
            } else throw new AssertionError(op);
            order.clear();
            order.addAll(source);
            if (mode == 1 && size > 0) {
                Collections.shuffle(order, random);
                Collections.swap(order, 0, order.indexOf(current));
            }
            placePending();
            reorder(op, arg, size, hash, seed, before, snapshot());
        }

        void step(int op, int arg) {
            int[] before = snapshot();
            int pos = order.indexOf(current);
            if (op == SELECT || op == NEXT || op == AUTO) {
                Object target = op == SELECT ? source.get(arg) : order.get((pos + 1) % order.size());
                if (op == AUTO && mode == 2 && pending.isEmpty()) target = current;
                if (target != current) {
                    history.add(current);
                    if (history.size() > 256) history.remove(0);
                }
                current = target;
                placePending();
            } else if (op == PREVIOUS) {
                Object target = history.isEmpty() ? order.get((pos + order.size() - 1) % order.size())
                        : history.remove(history.size() - 1);
                if (mode == 1 && target != current && order.indexOf(target) != pos - 1) {
                    order.remove(target);
                    order.add(order.indexOf(current), target);
                }
                current = target;
                placePending();
            } else if (op == INSERT) {
                Object song = arg < 0 ? new Object() : source.get(arg);
                if (arg < 0) source.add(source.indexOf(current) + 1, song);
                else order.remove(song);
                order.add(pos + 1, song);
                if (current == null) current = song;
                else {
                    pending.remove(song);
                    pending.add(0, song);
                }
            } else if (op == REMOVE) {
                Object song = source.remove(arg);
                order.remove(song);
                pending.remove(song);
                // Collection.removeIf is missing on API 23. Compare song identities as before.
                for (int i=history.size()-1;i>=0;i--) if (history.get(i)==song) history.remove(i);
                if (song == current) {
                    current = order.isEmpty() ? null : order.get(pos % order.size());
                    pending.remove(current);
                }
            } else if (op == CLEAR) {
                source.clear();
                order.clear();
                history.clear();
                pending.clear();
                current = null;
            } else if (op == CYCLE) {
                mode = (mode + 1) % 3;
                if (mode == 0) {
                    order.clear();
                    order.addAll(source);
                    placePending();
                }
            } else if (op != RESTORE) throw new AssertionError(op);
            transition(op, arg, before, snapshot());
        }
    }

    private static void checkTransitions() {
        Random random = new Random(42089);
        Model q = new Model(7, 2, random);
        q.step(SELECT, 4);
        q.step(INSERT, 6);
        q.step(REMOVE, 1);
        q.step(RESTORE, 0);
        q.step(AUTO, 0); // A pending track overrides repeat-one.
        q.step(AUTO, 0);
        q.step(PREVIOUS, 0);
        q.step(INSERT, -1);
        q.step(REMOVE, 3); // Remove current while a new insertion is pending.
        q.step(CYCLE, 0);
        for (int i = 0; i < 260; i++) q.step(NEXT, 0);
        for (int i = 0; i < 257; i++) q.step(PREVIOUS, 0);
        q.step(CLEAR, 0);
        q.step(INSERT, -1);
        q.step(REMOVE, 0);

        for (int round = 0; round < 48; round++) {
            q = new Model(1 + random.nextInt(32), round % 3, random);
            for (int i = 0; i < 100; i++) {
                int n = q.order.size(), pos = q.order.indexOf(q.current);
                int op = n == 0 ? INSERT : random.nextInt(9);
                if (op == CLEAR && i < 95) op = SELECT;
                if (op == CYCLE && q.mode == 0) op = PREVIOUS;
                if ((op == NEXT || op == AUTO) && q.mode == 1 && pos == n - 1 && n > 1)
                    op = PREVIOUS; // Java generates a fresh shuffle here.
                int arg = n == 0 ? -1 : random.nextInt(n);
                if (op == INSERT && n > 0 && q.order.indexOf(q.source.get(arg)) <= pos) arg = -1;
                q.step(op, arg);
            }
        }

        int[] full = new int[5 + 8192];
        full[2] = 8192;
        for (int i = 0; i < full[2]; i++) full[5 + i] = i;
        transition(RESTORE, 0, full, full);
        transition(INSERT, -1, full, null);
        int[] longHistory = new int[6 + 257];
        longHistory[2] = 1;
        longHistory[4] = 257;
        for (int[] invalid : new int[][]{null, {}, {1,0,0,0,0}, {0,3,0,0,0},
                {0,0,Integer.MAX_VALUE,0,0}, {0,0,1,-1,0}, {0,0,2,0,0,0}, {0,0,1,0,0,0,1},
                {0,0,2,0,0,0,0}, {1,0,2,1,0,0,1,1}, {0,0,3,2,0,0,1,2,1,1},
                {0,0,1,0,1,0,-1}, {0,0,1,0,1,0,1}, longHistory})
            transition(RESTORE, 0, invalid, null);
        for (int op : new int[]{NEXT, AUTO, PREVIOUS, CYCLE, 9})
            transition(op, 0, new int[5], null);
        int[] end = {1,1,2,0,0,0,1};
        for (int op : new int[]{NEXT, AUTO, INSERT}) transition(op, 0, end, null);
        for (int op : new int[]{SELECT, REMOVE, INSERT}) transition(op, 2, end, null);
    }

    private static void checkReorders() {
        long[] seeds = {0L, 1L << 40, -1L, Long.MIN_VALUE, Long.MAX_VALUE, -0x123456789abL};
        int[] hashes = {Integer.MIN_VALUE, Integer.MIN_VALUE, -37, 0, 97, Integer.MAX_VALUE};
        for (int n : new int[]{0, 1, 2, 7, 17, 2084, 8192}) {
            for (int i = 0; i < seeds.length; i++) {
                long seed = seeds[i];
                int hash = hashes[i];
                Random fixture = new Random(4400L + n);
                Model q = new Model(n, 0, fixture);
                if (n >= 7) {
                    q.current = q.source.get(2);
                    q.history.addAll(q.source.subList(0, 2));
                    q.pending.add(q.source.get(n - 1));
                    q.pending.add(q.source.get(n - 2));
                    q.placePending();
                }
                q.reordered(ENTER_SHUFFLE, -1, n, hash, seed);
                if (n == 0) continue;
                if (n > 1) {
                    for (int op : new int[]{WRAP_NEXT, WRAP_AUTO}) {
                        q = new Model(n, 1, fixture);
                        q.current = q.order.get(n - 1);
                        int past = i % 3 == 0 ? 0 : 254 + i % 3;
                        for (int j = 0; j < past; j++) q.history.add(q.order.get(j % n));
                        q.reordered(op, Integer.MAX_VALUE, n, hash, seed);
                    }
                }
                for (int mode = 0; mode < 3; mode++) {
                    for (int op : new int[]{REPLACE, SHUFFLE_ALL}) {
                        q = new Model(i == 0 ? 0 : 7, mode, fixture);
                        if (!q.source.isEmpty()) {
                            q.pending.add(q.order.get(1));
                            q.history.add(q.order.get(4));
                        }
                        int arg = op == SHUFFLE_ALL ? -1 : i % 2 == 0 ? n - 1 : n / 2;
                        q.reordered(op, arg, n, hash, seed);
                    }
                }
            }
        }
        int[] empty = new int[5], end = {1,1,2,0,0,0,1};
        for (int op : new int[]{WRAP_NEXT, WRAP_AUTO}) {
            reorder(op, 0, 0, 0, 0, empty, null);
            reorder(op, 0, 1, 0, 0, new int[]{0,1,1,0,0,0}, null);
            reorder(op, 0, 2, 0, 0, new int[]{1,0,2,0,0,0,1}, null);
            reorder(op, 0, 2, 0, 0, new int[]{0,1,2,0,0,0,1}, null);
            reorder(op, 0, 2, 0, 0, new int[]{1,1,2,1,0,0,1,0}, null);
            reorder(op, 0, 3, 0, 0, end, null);
        }
        reorder(ENTER_SHUFFLE, 0, 2, 0, 0, end, null);
        reorder(ENTER_SHUFFLE, 0, 1, 0, 0, empty, null);
        for (int op : new int[]{REPLACE, SHUFFLE_ALL}) {
            for (int n : new int[]{-1, 0, 8193, Integer.MAX_VALUE})
                reorder(op, 0, n, 0, 0, end, null);
            for (int[] bad : new int[][]{null, {}, {0,0,2,0,0,0,0}, {0,1,1,1,0,0,0}})
                reorder(op, 0, 7, 0, 0, bad, null);
        }
        reorder(REPLACE, -1, 7, 0, 0, end, null);
        reorder(REPLACE, 7, 7, 0, 0, end, null);
        reorder(CYCLE, 0, 2, 0, 0, end, null);
        reorder(14, 0, 2, 0, 0, end, null);
    }

    private static void checkStepWorker() throws Exception {
        for (java.util.List<Integer> legacy : Arrays.asList(Arrays.asList(0),Arrays.asList(1,1))) {
            if (RustBridge.snapshot(0,0,Arrays.asList(0,1,2),legacy,Arrays.asList(1,1))!=null)
                throw new AssertionError("invalid legacy pending must skip replay");
        }
        LinkedBlockingQueue<String> reports = new LinkedBlockingQueue<>();
        RustBridge bridge = new RustBridge(reports::add);
        try {
            int[] order = {0,1};
            RustBridge.Step step = new RustBridge.Step(RustBridge.NEXT,0,9,
                    new int[]{0,0,2,0,0,0,1});
            int[] expected = RustBridge.snapshot(1,0,Arrays.asList(0,1),
                    java.util.Collections.emptyList(),Arrays.asList(0));
            bridge.compare(1,0,false,9,order,1,0,0,step,expected);
            if (reports.poll(5,TimeUnit.SECONDS)==null || reports.poll(5,TimeUnit.SECONDS)==null
                    || !bridge.enabled()) throw new AssertionError("worker did not replay next");
            // Preview still matches, only the expected playback history is wrong.
            int[] bad = expected.clone();
            bad[bad.length-1]=1;
            bridge.compare(1,0,false,9,order,1,0,0,step,bad);
            if (reports.poll(5,TimeUnit.SECONDS)==null || bridge.enabled())
                throw new AssertionError("history mismatch must disable diagnostics");
        } finally {
            bridge.close();
        }
    }

    private static void checkCompletion() throws Exception {
        int checks=0;
        int[] positions={Integer.MIN_VALUE,-1,0,1,14999,15000,20000,Integer.MAX_VALUE};
        int[] durations={Integer.MIN_VALUE,0,5000,5001,20000,Integer.MAX_VALUE};
        for(int flags=0;flags<64;flags++) {
            for(int availability=-1;availability<=1;availability++) {
                for(int pos:positions) for(int duration:durations) {
                    int java=PlaybackEnd.decide(flags,pos,duration,availability);
                    int rust=RustBridge.completionAction(flags,pos,duration,availability);
                    if(java!=rust || java<0 || java>3)
                        throw new AssertionError("end "+flags+" "+pos+" "+duration+" "+availability);
                    checks++;
                }
            }
        }
        for(int[] invalid:new int[][]{{-1,0},{64,1},{43,2},{43,-2}}) {
            if(RustBridge.completionAction(invalid[0],100,10000,invalid[1])!=-1
                    || PlaybackEnd.decide(invalid[0],100,10000,invalid[1])!=-1)
                throw new AssertionError("invalid completion input");
        }
        LinkedBlockingQueue<String> reports=new LinkedBlockingQueue<>();
        RustBridge bridge=new RustBridge(reports::add);
        try {
            String[] labels={"忽略","续播","检查来源","保留进度"};
            int[] states={PlaybackEnd.CURRENT|PlaybackEnd.READY,43,43,43};
            int[] source={-1,1,-1,0};
            for(int i=0;i<labels.length;i++){
                bridge.compareEnd(states[i],1000,20000,source[i],i);
                String report=reports.poll(5,TimeUnit.SECONDS);
                if(report==null || !report.contains("曲尾决策一致，操作="+labels[i]))
                    throw new AssertionError("end worker "+report);
            }
            bridge.compareEnd(43,1000,20000,0,PlaybackEnd.ADVANCE);
            String mismatch=reports.poll(5,TimeUnit.SECONDS);
            if(mismatch==null || !mismatch.contains("曲尾决策不一致") || bridge.enabled())
                throw new AssertionError("end mismatch ignored");
        } finally {
            bridge.close();
        }
        System.out.println("OK: "+checks+" completion decisions, 4 rejected inputs, worker fallback");
    }

    public static void main(String[] args) throws Exception {
        System.loadLibrary("chili_core");
        if (RustBridge.protocolVersion() != 5) throw new AssertionError("protocol");
        checkCompletion();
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
        rejectInvalidNavigation();
        checkTransitions();
        checkReorders();
        checkStepWorker();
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
        System.out.println("OK: " + checks + " queue previews, " + navigations + " navigations, "
                + transitions + " transitions, "
                + rejected + " rejected transitions, " + reorders + " reorders, "
                + rejectedReorders + " rejected reorders, invalid previews and worker fallback");
    }
}
