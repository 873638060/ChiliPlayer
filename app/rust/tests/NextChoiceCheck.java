package car.salt.player;

import java.io.File;
import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Real JNI, with marker gates to control when pending and superseded work can finish. */
public final class NextChoiceCheck {
    private static final String REV="Aa";
    private static final int[] ORDER={0,2,1};

    private static void check(boolean ok,String message) {
        if (!ok) throw new AssertionError(message);
    }

    // No real file or sleeps. Pause the first and last calls on the single JNI worker.
    private static final class Gate extends File {
        final CountDownLatch[] entered={new CountDownLatch(1),new CountDownLatch(1)};
        final CountDownLatch[] resume={new CountDownLatch(1),new CountDownLatch(1)};
        int calls;
        Gate() { super("unused-host-test-marker"); }
        @Override public boolean createNewFile() throws IOException {
            int i=calls++;
            if (i>=entered.length) throw new IOException("Unexpected extra JNI call");
            entered[i].countDown();
            try {
                if (!resume[i].await(10,TimeUnit.SECONDS)) throw new IOException("Blocked consumer");
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException(interrupted);
            }
            return true;
        }
        @Override public boolean delete() { return true; }
    }

    private static int[] snapshot(int[] order,int... history) {
        int[] state=new int[5+order.length+history.length];
        state[1]=2;
        state[2]=order.length;
        state[4]=history.length;
        System.arraycopy(order,0,state,5,order.length);
        System.arraycopy(history,0,state,5+order.length,history.length);
        return state;
    }

    private static RustBridge.NextChoice submit(RustBridge bridge,int[] order,int... history) {
        int[] state=snapshot(order,history);
        RustBridge.Step step=new RustBridge.Step(RustBridge.RESTORE,0,REV.hashCode(),state);
        return bridge.compareForUse(REV,0,2,false,order,0,order[1],0,step,state);
    }

    private static int next(RustBridge bridge,RustBridge.NextChoice ticket,int[] order,boolean auto) {
        return bridge.verifiedNext(ticket,REV,0,2,false,order,0,auto);
    }

    private static int previous(RustBridge bridge,RustBridge.NextChoice ticket,int tail) {
        return bridge.verifiedPrevious(ticket,REV,0,2,false,ORDER,0,tail);
    }

    private static void awaitChoice(RustBridge bridge,RustBridge.NextChoice ticket) {
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(10);
        while (bridge.enabled() && next(bridge,ticket,ORDER,false)==-1 && System.nanoTime()<deadline)
            Thread.yield();
        check(next(bridge,ticket,ORDER,false)==2,"manual target");
        check(next(bridge,ticket,ORDER,true)==0,"repeat-one target");
    }

    private static void isolation() throws Exception {
        Gate gate=new Gate();
        RustBridge b=new RustBridge(message->{},()->gate);
        RustBridge.NextChoice latest;
        try {
            int[] oldOrder={0,1,2};
            RustBridge.NextChoice old=submit(b,oldOrder);
            check(gate.entered[0].await(10,TimeUnit.SECONDS),"worker did not start");
            check(next(b,old,oldOrder,false)==-1,"unfinished request");
            RustBridge.NextChoice dropped=submit(b,ORDER);
            for(int i=0;i<2048;i++) submit(b,ORDER);
            latest=submit(b,ORDER);
            gate.resume[0].countDown();
            check(gate.entered[1].await(10,TimeUnit.SECONDS),"last request did not start");
            check(next(b,old,ORDER,false)==-1,"old result crossed queue identity");
            check(next(b,latest,ORDER,false)==-1,"old completion published into newer ticket");
            check(previous(b,latest,-1)==-1,"unfinished previous request");
            gate.resume[1].countDown();
            awaitChoice(b,latest);
            check(next(b,dropped,ORDER,false)==-1,"discarded request acquired a result");
            check(previous(b,dropped,-1)==-1,"discarded previous request acquired a result");
            check(previous(b,latest,-1)==1,"first track must wrap to last with no history");
            check(previous(b,latest,1)==-1,"missing history mistaken for matching last track");
            check(REV.hashCode()=="BB".hashCode(),"revision collision fixture");
            check(b.verifiedNext(latest,"BB",0,2,false,ORDER,0,false)==-1,"hash collision");
            check(b.verifiedNext(latest,new String(REV),0,2,false,ORDER,0,false)==2,"revision value");
            check(next(b,latest,ORDER.clone(),false)==-1,"order identity");
            check(b.verifiedNext(latest,REV,1,2,false,ORDER,0,false)==-1,"index");
            check(b.verifiedNext(latest,REV,0,0,false,ORDER,0,true)==-1,"mode");
            check(b.verifiedNext(latest,REV,0,2,true,ORDER,0,true)==-1,"pending");
            check(b.verifiedNext(latest,REV,0,2,false,ORDER,1,false)==-1,"cursor");
            check(b.verifiedPrevious(latest,"BB",0,2,false,ORDER,0,-1)==-1,"previous revision collision");
            check(b.verifiedPrevious(latest,REV,0,2,false,ORDER.clone(),0,-1)==-1,"previous order identity");
            check(b.verifiedPrevious(latest,REV,1,2,false,ORDER,0,-1)==-1,"previous index");
            check(b.verifiedPrevious(latest,REV,0,0,false,ORDER,0,-1)==-1,"previous mode");
            check(b.verifiedPrevious(latest,REV,0,2,true,ORDER,0,-1)==-1,"previous pending");
            check(b.verifiedPrevious(latest,REV,0,2,false,ORDER,1,-1)==-1,"previous cursor");
        } finally {
            for (CountDownLatch latch:gate.resume) latch.countDown();
            b.close();
        }
        check(next(b,latest,ORDER,false)==-1,"closed service reused result");
        check(previous(b,latest,-1)==-1,"closed service reused previous result");
    }

    private static void historyPriority() {
        RustBridge bridge=new RustBridge(message->{});
        try {
            RustBridge.NextChoice first=submit(bridge,ORDER,1,2);
            awaitChoice(bridge,first);
            check(previous(bridge,first,2)==2,"history tail must override wrap");
            check(previous(bridge,first,1)==-1,"history head accepted as tail");
            check(previous(bridge,first,-1)==-1,"history disappeared");
            // Same revision, order, cursor and mode. Only the saved history changed.
            RustBridge.NextChoice same=submit(bridge,ORDER,2,0);
            awaitChoice(bridge,same);
            check(previous(bridge,first,2)==-1,"superseded previous ticket");
            check(previous(bridge,same,2)==-1,"stale history tail");
            check(previous(bridge,same,0)==0,"history can point to the current track");
        } finally {
            bridge.close();
        }
    }

    private static void mismatch(int[] wrongSnapshot,int historyTail) throws Exception {
        CountDownLatch disabled=new CountDownLatch(1);
        RustBridge b=new RustBridge(message->{if(message.contains("不一致"))disabled.countDown();});
        try {
            RustBridge.NextChoice good=submit(b,ORDER);
            awaitChoice(b,good);
            int[] before=snapshot(ORDER);
            RustBridge.Step step=new RustBridge.Step(RustBridge.RESTORE,0,REV.hashCode(),before);
            boolean preview=wrongSnapshot==null;
            int[] after=preview?before:wrongSnapshot;
            RustBridge.NextChoice bad=b.compareForUse(REV,0,2,false,ORDER,0,preview?1:2,0,step,after);
            check(disabled.await(10,TimeUnit.SECONDS) && !b.enabled(),"mismatch did not disable");
            check(next(b,bad,ORDER,false)==-1 && next(b,good,ORDER,true)==-1,"disabled cache hit");
            check(previous(b,bad,historyTail)==-1 && previous(b,good,-1)==-1,"mismatch authorized previous");
        } finally {
            b.close();
        }
    }

    public static void main(String[] args) throws Exception {
        isolation();
        historyPriority();
        mismatch(null,-1); // Wrong preview.
        mismatch(snapshot(new int[]{0,1,2}),-1); // Wrong order in the replayed snapshot.
        mismatch(snapshot(ORDER,2),2); // Preview and order match, but RESTORE cannot add history.
        System.out.println("OK: verified next choice, 2049 coalesced requests, stale keys, mismatches and close; previous wrap and history");
    }
}
