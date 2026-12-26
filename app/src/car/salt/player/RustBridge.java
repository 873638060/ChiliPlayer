package car.salt.player;

import java.util.Arrays;
import java.util.Collection;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Read-only queue diagnostics. Neither the worker nor native code owns playback. */
final class RustBridge {
    interface Reporter { void log(String message); }

    static native int protocolVersion();
    static native int[] preview(int size, int index, int mode, boolean hasPending,
                                int revisionHash, int[] order);
    static native int[] transition(int op, int argument, int revisionHash, int[] before);
    static native int[] reorder(int op, int argument, int newSize, int revisionHash,
                                long seed, int[] before);

    static final int RESTORE=0, SELECT=1, NEXT=2, AUTO=3, PREVIOUS=4,
            INSERT=5, REMOVE=6, CLEAR=7, CYCLE=8, ENTER_SHUFFLE=9, NEXT_ROUND=10,
            AUTO_ROUND=11, REPLACE=12, SHUFFLE_ALL=13;
    private static final String[] NAMES={"恢复","选曲","下一首","自然续播","上一首",
            "插播","移出","清空","切换模式","切入随机","手动跨轮","自然跨轮","整批替换","随机播放整批"};
    static final int MAX_EDIT_SIZE=8192;

    // Each step is self-contained. A dropped observation cannot desync later steps.
    static final class Step {
        final int op, argument, revisionHash, newSize;
        final long seed;
        final int[] before;
        Step(int op, int argument, int revisionHash, int[] before) {
            this(op,argument,revisionHash,before,-1,0L);
        }
        Step(int op, int argument, int revisionHash, int[] before, int newSize, long seed) {
            this.op=op;
            this.argument=argument;
            this.revisionHash=revisionHash;
            this.before=before;
            this.newSize=newSize;
            this.seed=seed;
        }
        int[] replay() {
            return op>=ENTER_SHUFFLE
                    ? reorder(op,argument,newSize,revisionHash,seed,before)
                    : transition(op,argument,revisionHash,before);
        }
    }

    static int[] snapshot(int index, int mode, Collection<Integer> order,
                          Collection<Integer> pending, Collection<Integer> history) {
        if (order.size()>MAX_EDIT_SIZE || history.size()>256 || pending.size()>order.size())
            return null;
        int[] state = new int[5+order.size()+pending.size()+history.size()];
        state[0]=index;
        state[1]=mode;
        state[2]=order.size();
        state[3]=pending.size();
        state[4]=history.size();
        int i=5;
        for (int id : order) state[i++]=id;
        // Legacy positions can list the current track or duplicate pending IDs.
        // Skip unsupported edits without rewriting the save or disabling previews.
        boolean[] seen = pending.size()>1 ? new boolean[order.size()] : null;
        for (int id : pending) {
            if (id==index || id<0 || id>=order.size() || (seen!=null && seen[id])) return null;
            if (seen!=null) seen[id]=true;
            state[i++]=id;
        }
        for (int id : history) state[i++]=id;
        return state;
    }

    // A new snapshot supersedes queued observations during rapid track changes.
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(
            1, 1, 10, TimeUnit.SECONDS, new ArrayBlockingQueue<Runnable>(1),
            new ThreadPoolExecutor.DiscardOldestPolicy());
    private final Reporter reporter;
    private volatile boolean disabled;
    private boolean loaded, confirmed;
    private int confirmedOps;

    RustBridge(Reporter reporter) {
        this.reporter = reporter;
        worker.allowCoreThreadTimeOut(true);
    }

    boolean enabled() { return !disabled; }

    // order is an immutable snapshot, never the live Java queue.
    void compare(int index, int mode, boolean pending, int revisionHash, int[] order,
                 int cursor, int manual, int natural) {
        compare(index,mode,pending,revisionHash,order,cursor,manual,natural,null,null);
    }

    void compare(int index, int mode, boolean pending, int revisionHash, int[] order,
                 int cursor, int manual, int natural, Step step, int[] after) {
        if (disabled) return;
        worker.execute(() -> {
            if (disabled) return;
            try {
                if (!loaded) {
                    System.loadLibrary("chili_core");
                    int protocol = protocolVersion();
                    if (protocol != 3) {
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
                    return;
                }
                if (!confirmed && order.length > 0) {
                    confirmed = true;
                    reporter.log("Rust 队列预览一致，条数=" + order.length);
                }
                if (step != null && after != null && !disabled) {
                    int[] replay = step.replay();
                    if (disabled) return;
                    String name=NAMES[step.op];
                    if (!Arrays.equals(replay,after)) {
                        int at=0;
                        if (replay!=null) {
                            while (at<replay.length && at<after.length && replay[at]==after[at]) at++;
                        }
                        disable("Rust 队列变更不一致，已停用对照，操作="+name
                                +"，条数="+order.length+(replay==null?"，输入被拒绝":"，差异位置="+at));
                    } else if ((confirmedOps & (1 << step.op))==0) {
                        confirmedOps |= 1 << step.op;
                        reporter.log("Rust 队列变更一致，操作="+name+"，条数="+order.length);
                    }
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
