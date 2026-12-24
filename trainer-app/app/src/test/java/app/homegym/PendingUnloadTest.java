package app.homegym;

import java.io.File;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicInteger;

import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;

public final class PendingUnloadTest {
    @Rule public final TemporaryFolder files=new TemporaryFolder();
    private final AtomicInteger syncs=new AtomicInteger();
    private final LiveSensors sensors=new LiveSensors();
    private final PendingUnload.Proof proof=new PendingUnload.Proof();

    private PendingUnload connection() {
        return new PendingUnload(files.getRoot(),directory->syncs.incrementAndGet());
    }

    @Test public void processRestartRequiresRecoveryBeforeAnotherEngagement() {
        PendingUnload original=connection();
        assertFalse(original.pending());
        assertTrue(original.mark());
        assertEquals(1,syncs.get());
        assertFalse(original.mark());
        PendingUnload recovered=connection();
        assertFalse(recovered.clearAfterRecovery());
        assertTrue(recovered.pending());
        assertFalse(recovered.mark());
        assertTrue(recovered.clearAfterRecovery());
        assertEquals(2,syncs.get());
        assertFalse(recovered.clearAfterRecovery());
        assertFalse(connection().pending());
        assertTrue(recovered.mark());
        assertTrue(connection().pending());
    }

    @Test public void lateCallbackCannotEraseAnotherConnectionsEngagement() {
        PendingUnload first=connection(), waiting=connection();
        assertFalse(waiting.pending());
        assertTrue(first.mark());
        assertTrue(waiting.pending());
        assertFalse(waiting.clearAfterRecovery());
        PendingUnload next=connection();
        assertTrue(next.pending());
        assertTrue(next.clearAfterRecovery());
        assertTrue(next.mark());
        assertTrue(first.pending());
        assertFalse(first.clearAfterRecovery());
        assertTrue(connection().pending());
        assertTrue(next.clearAfterRecovery());
    }

    @Test public void failedCommitNeverAuthorizesEngagementOrSilentClear() {
        PendingUnload failed=new PendingUnload(files.getRoot(),directory->{throw new IOException();});
        assertFalse(failed.mark());
        assertTrue(failed.pending());
        assertFalse(failed.clearAfterRecovery());
        PendingUnload other=new PendingUnload(files.getRoot(),directory->{throw new IOException();});
        assertTrue(other.pending());
        assertFalse(other.clearAfterRecovery());
        assertFalse(other.mark());
        assertTrue(connection().pending());
    }

    @Test public void missingStoreAndAmbiguousRecordsBlockAllWrites() throws Exception {
        File missing=new File(files.getRoot(),"missing");
        PendingUnload unavailable=new PendingUnload(missing,directory->{});
        assertTrue(unavailable.pending());
        assertFalse(unavailable.mark());
        assertFalse(unavailable.clearAfterRecovery());
        assertTrue(connection().mark());
        files.newFile("simulator-pending-unload-329cba93-dcf8-495a-a91a-e15feed1995b");
        PendingUnload ambiguous=connection();
        assertTrue(ambiguous.pending());
        assertFalse(ambiguous.clearAfterRecovery());
        assertFalse(ambiguous.mark());
    }

    private LiveSensors.Snapshot frame(long receipt,long stamp,Object... changes) throws Exception {
        JSONObject b=new JSONObject().put("control_mode",10).put("motor_linked",true)
                .put("is_cart_unlocked",false).put("is_racked",true).put("is_grounded",true)
                .put("position_motor_in",0).put("position_cable_left_in",0)
                .put("position_cable_right_in",0).put("speed_motor_ips",0)
                .put("motor_tension_lbs",0).put("base_weight_applied_lbs",42)
                .put("total_weight_applied_lbs",5);
        for(int i=0;i<changes.length;i+=2)b.put((String)changes[i],changes[i+1]);
        boolean accepted=sensors.accept(new JSONObject().put("msgtype",4132).put("pc_test",true)
                .put("timestampMcbMs",stamp).put("body",b),receipt);
        if(changes.length==0)assertTrue(accepted);
        return sensors.read(receipt);
    }

    private boolean idle(long time) throws Exception {
        return proof.accept(frame(time,time),time);
    }

    @Test public void proofIsPostRequestAndSingleUse() throws Exception {
        assertFalse(idle(10));
        proof.reset(100);
        assertFalse(idle(100));
        assertFalse(idle(200));
        assertFalse(idle(300));
        LiveSensors.Snapshot last=frame(400,400);
        assertTrue(proof.accept(last,400));
        assertFalse(proof.accept(last,400));
        assertFalse(idle(500));
        proof.reset(500);
        assertFalse(proof.accept(last,501));
        assertFalse(idle(600));
        assertFalse(idle(700));
        assertTrue(idle(800));
    }

    @Test public void bothClocksMustAdvanceAtLeastTwoHundredMilliseconds() throws Exception {
        proof.reset(0);
        assertFalse(proof.accept(frame(100,1000),100));
        assertFalse(proof.accept(frame(200,1100),200));
        assertFalse(proof.accept(frame(299,1200),299));
        assertTrue(proof.accept(frame(350,1300),350));
        proof.reset(350);
        assertFalse(proof.accept(frame(400,1400),400));
        assertFalse(proof.accept(frame(500,1500),500));
        assertFalse(proof.accept(frame(600,1599),600));
        assertTrue(proof.accept(frame(700,1600),700));
    }

    @Test public void duplicateSkippedAndStaleFramesBreakContinuity() throws Exception {
        proof.reset(0);
        assertFalse(idle(100));
        LiveSensors.Snapshot repeated=frame(200,200);
        assertFalse(proof.accept(repeated,200));
        assertFalse(proof.accept(repeated,201));
        assertFalse(idle(300));
        assertFalse(idle(400));
        frame(500,500,"is_racked",false);
        assertFalse(idle(600));
        assertFalse(idle(700));
        assertFalse(proof.accept(frame(800,800),800+LiveSensors.GAP_MS));
        assertFalse(idle(1200));
        assertFalse(idle(1300));
        assertTrue(idle(1400));
    }

    @Test public void rearmedSnapshotDoesNotHideClockGaps() throws Exception {
        proof.reset(0);
        assertFalse(idle(100));
        assertFalse(idle(200));
        assertFalse(proof.accept(frame(300,500),300));
        assertFalse(proof.accept(frame(400,600),400));
        assertFalse(proof.accept(frame(700,700),700));
        assertFalse(idle(800));
        assertTrue(idle(900));
    }

    @Test public void contradictoryFeedbackRequiresAnEntireNewIdleWindow() throws Exception {
        proof.reset(0);
        long t=0;
        for(Object[] changes:new Object[][]{
                {"motor_tension_lbs",4.5},{"position_cable_left_in",1},{"position_motor_in",1},
                {"position_cable_right_in",1},{"speed_motor_ips",-1},{"total_weight_applied_lbs",42},
                {"control_mode",11},{"is_racked",false},{"is_grounded",false},
                {"motor_linked",false},{"is_cart_unlocked",true},{"base_weight_applied_lbs",18}}) {
            assertFalse(idle(t+=100));
            assertFalse(idle(t+=100));
            t+=100;
            assertFalse(proof.accept(frame(t,t,changes),t));
        }
        assertFalse(idle(t+=100));
        assertFalse(idle(t+=100));
        assertTrue(idle(t+100));
    }
}
