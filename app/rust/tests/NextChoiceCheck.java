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

    private static int[] snapshot(int[] order) {
        return new int[]{0,2,3,0,0,order[0],order[1],order[2]};
    }

    private static RustBridge.NextChoice submit(RustBridge bridge,int[] order) {
        int[] state=snapshot(order);
        RustBridge.Step step=new RustBridge.Step(RustBridge.RESTORE,0,REV.hashCode(),state);
        return bridge.compareForUse(REV,0,2,false,order,0,order[1],0,step,state);
    }

    private static int next(RustBridge bridge,RustBridge.NextChoice ticket,int[] order,boolean auto) {
        return bridge.verifiedNext(ticket,REV,0,2,false,order,0,auto);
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
            gate.resume[1].countDown();
            awaitChoice(b,latest);
            check(next(b,dropped,ORDER,false)==-1,"discarded request acquired a result");
            check(REV.hashCode()=="BB".hashCode(),"revision collision fixture");
            check(b.verifiedNext(latest,"BB",0,2,false,ORDER,0,false)==-1,"hash collision");
            check(b.verifiedNext(latest,new String(REV),0,2,false,ORDER,0,false)==2,"revision value");
            check(next(b,latest,ORDER.clone(),false)==-1,"order identity");
            check(b.verifiedNext(latest,REV,1,2,false,ORDER,0,false)==-1,"index");
            check(b.verifiedNext(latest,REV,0,0,false,ORDER,0,true)==-1,"mode");
            check(b.verifiedNext(latest,REV,0,2,true,ORDER,0,true)==-1,"pending");
            check(b.verifiedNext(latest,REV,0,2,false,ORDER,1,false)==-1,"cursor");
        } finally {
            for (CountDownLatch latch:gate.resume) latch.countDown();
            b.close();
        }
        check(next(b,latest,ORDER,false)==-1,"closed service reused result");
    }

    private static void mismatch(boolean preview) throws Exception {
        CountDownLatch disabled=new CountDownLatch(1);
        RustBridge b=new RustBridge(message->{if(message.contains("不一致"))disabled.countDown();});
        try {
            RustBridge.NextChoice good=submit(b,ORDER);
            awaitChoice(b,good);
            int[] before=snapshot(ORDER);
            RustBridge.Step step=new RustBridge.Step(RustBridge.RESTORE,0,REV.hashCode(),before);
            int[] after=preview?before:snapshot(new int[]{0,1,2});
            RustBridge.NextChoice bad=b.compareForUse(REV,0,2,false,ORDER,0,preview?1:2,0,step,after);
            check(disabled.await(10,TimeUnit.SECONDS) && !b.enabled(),"mismatch did not disable");
            check(next(b,bad,ORDER,false)==-1 && next(b,good,ORDER,true)==-1,"disabled cache hit");
        } finally {
            b.close();
        }
    }

    public static void main(String[] args) throws Exception {
        isolation();
        mismatch(true);
        mismatch(false);
        System.out.println("OK: verified next choice, 2049 coalesced requests, stale keys, mismatches and close");
    }
}
