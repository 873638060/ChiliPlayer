package car.salt.player;

import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.Collection;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Background checks and optional verified next-track choices. No playback or storage commands. */
final class RustBridge {
    interface Reporter { void log(String message); }
    interface Marker { File file() throws Exception; }
    // Service recreation may overlap a previous worker finishing its last call.
    private static final Object NATIVE_LOCK = new Object();
    private static final int PROTOCOL = 4;

    static native int protocolVersion();
    static native int completionAction(int flags, int position, int duration, int availability);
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
    private final Marker marker;
    private File pending;
    private volatile boolean disabled;
    private boolean loaded, confirmed;
    private int confirmedOps, confirmedEnds;
    private static final String[] END_NAMES={"忽略","续播","检查来源","保留进度"};

    // Owned by one submission. The worker cannot overwrite a newer request with a late result.
    static final class NextChoice {
        private final String revision;
        private final int index, mode, cursor;
        private final boolean pending;
        private final int[] order;
        private volatile int[] approved;

        private NextChoice(String revision,int index,int mode,boolean pending,int[] order,int cursor) {
            this.revision=revision;
            this.index=index;
            this.mode=mode;
            this.pending=pending;
            this.order=order;
            this.cursor=cursor;
        }
    }
    private volatile NextChoice latest;

    RustBridge(Reporter reporter) {
        this(reporter,null);
    }

    RustBridge(Reporter reporter, Marker marker) {
        this.reporter = reporter;
        this.marker = marker;
        worker.allowCoreThreadTimeOut(true);
    }

    boolean enabled() { return !disabled; }

    private interface Observation { void run() throws Exception; }

    private void submit(Observation observation) {
        if (disabled) return;
        worker.execute(() -> {
            if (disabled) return;
            try {
                observation.run();
            } catch (LinkageError | Exception e) {
                disable("Rust 队列对照不可用 · " + e.getClass().getSimpleName());
            }
        });
    }

    // All JNI entry points share the same version-specific interruption marker.
    private <T> T guarded(java.util.concurrent.Callable<T> action) throws Exception {
        int protocol=PROTOCOL;
        T value=null;
        synchronized (NATIVE_LOCK) {
            if (disabled) return null;
            if (marker!=null && pending==null) pending=marker.file();
            if (marker!=null && pending==null) throw new IOException("Missing JNI marker");
            if (pending!=null && !pending.createNewFile()) {
                disable("上次 JNI 调用未完成，本版本停用 Rust 队列对照，继续使用 Java");
                return null;
            }
            try {
                if (!loaded) {
                    System.loadLibrary("chili_core");
                    protocol=protocolVersion();
                    loaded=protocol==PROTOCOL;
                }
                if (loaded && !disabled) value=action.call();
            } finally {
                if (pending!=null && !pending.delete())
                    disable("JNI 标记清理失败，停用 Rust 队列对照");
            }
        }
        if (!loaded) disable("Rust 队列对照协议不匹配，版本=" + protocol);
        return disabled ? null : value;
    }

    void compareEnd(int flags, int position, int duration, int availability, int expected) {
        if (disabled) return;
        submit(() -> {
            Integer actual=guarded(() -> completionAction(flags,position,duration,availability));
            if (actual==null) return;
            if (actual!=expected || expected<0 || expected>=END_NAMES.length) {
                disable("Rust 曲尾决策不一致，已停用对照，Java="+expected+"，Rust="+actual);
            } else if ((confirmedEnds & (1 << expected))==0) {
                confirmedEnds |= 1 << expected;
                reporter.log("Rust 曲尾决策一致，操作="+END_NAMES[expected]);
            }
        });
    }

    // order is an immutable snapshot, never the live Java queue.
    void compare(int index, int mode, boolean pending, int revisionHash, int[] order,
                 int cursor, int manual, int natural) {
        compare(index,mode,pending,revisionHash,order,cursor,manual,natural,null,null);
    }

    void compare(int index, int mode, boolean pendingFlag, int revisionHash, int[] order,
                 int cursor, int manual, int natural, Step step, int[] after) {
        latest=null;
        compare(index,mode,pendingFlag,revisionHash,order,cursor,manual,natural,step,after,null);
    }

    NextChoice compareForUse(String revision,int index,int mode,boolean pending,int[] order,
                             int cursor,int manual,int natural,Step step,int[] after) {
        NextChoice choice=new NextChoice(revision,index,mode,pending,order,cursor);
        latest=choice;
        compare(index,mode,pending,revision.hashCode(),order,cursor,manual,natural,step,after,choice);
        return choice;
    }

    // The playback thread never waits for a worker, loads a library or reads a marker.
    int verifiedNext(NextChoice choice,String revision,int index,int mode,boolean pending,
                     int[] order,int cursor,boolean finished) {
        if (choice==null || disabled || choice!=latest || choice.order!=order
                || choice.index!=index || choice.mode!=mode || choice.pending!=pending
                || choice.cursor!=cursor || !choice.revision.equals(revision)) return -1;
        int[] result=choice.approved;
        if (result==null || result[0]!=cursor || cursor<0 || cursor>=order.length
                || order[cursor]!=index) return -1;
        int next=result[finished?2:1];
        return next>=0 && next<order.length && !disabled && choice==latest ? next : -1;
    }

    private void compare(int index,int mode,boolean pendingFlag,int revisionHash,int[] order,
                         int cursor,int manual,int natural,Step step,int[] after,NextChoice choice) {
        if (disabled) return;
        submit(() -> {
            int[] expected = {cursor, manual, natural};
            int[][] result=guarded(() -> {
                int[] preview=preview(order.length,index,mode,pendingFlag,revisionHash,order);
                int[] replay=step!=null && after!=null && !disabled && Arrays.equals(expected,preview)
                        ? step.replay() : null;
                return new int[][]{preview,replay};
            });
            if (result==null) return;
            int[] actual=result[0], replay=result[1];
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
                String name=NAMES[step.op];
                if (!Arrays.equals(replay,after)) {
                    int at=0;
                    if (replay!=null) {
                        while (at<replay.length && at<after.length && replay[at]==after[at]) at++;
                    }
                    disable("Rust 队列变更不一致，已停用对照，操作="+name
                            +"，条数="+order.length+(replay==null?"，输入被拒绝":"，差异位置="+at));
                } else {
                    if (choice!=null && choice==latest && !disabled) choice.approved=actual;
                    if ((confirmedOps & (1 << step.op))==0) {
                        confirmedOps |= 1 << step.op;
                        reporter.log("Rust 队列变更一致，操作="+name+"，条数="+order.length);
                    }
                }
            }
        });
    }

    private void disable(String reason) {
        if (disabled) return;
        disabled = true;
        latest=null;
        reporter.log(reason);
    }

    void close() {
        disabled = true;
        latest=null;
        worker.shutdownNow();
    }
}
