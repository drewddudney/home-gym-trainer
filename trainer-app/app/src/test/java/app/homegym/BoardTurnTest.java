package app.homegym;

import org.json.JSONObject;
import org.junit.Test;

import static app.homegym.BoardTurn.Phase.*;
import static app.homegym.BoardTurn.Request.*;
import static org.junit.Assert.*;

/** Simulated service callbacks arrive once per 100 ms, independent of UI actions. */
public final class BoardTurnTest {
    private final BoardTurn turn=new BoardTurn(42);
    private final LiveSensors stream=new LiveSensors();
    private long time;

    private BoardTurn.Request sample(boolean rack,int base,int total,int right) throws Exception {
        time+=100;
        JSONObject body=new JSONObject().put("control_mode",10).put("motor_linked",true)
                .put("is_cart_unlocked",false).put("is_racked",rack).put("is_grounded",true)
                .put("position_motor_in",0).put("position_cable_left_in",0)
                .put("position_cable_right_in",right).put("speed_motor_ips",0)
                .put("motor_tension_lbs",0).put("base_weight_applied_lbs",base)
                .put("total_weight_applied_lbs",total);
        assertTrue(stream.accept(new JSONObject().put("msgtype",4132).put("pc_test",true)
                .put("timestampMcbMs",time).put("body",body),time));
        return turn.sample(stream.read(time),time);
    }

    private BoardTurn.Request sample(boolean rack) throws Exception {
        return sample(rack,42,rack?5:42,0);
    }

    private void requestProfile() throws Exception {
        assertEquals(NONE,sample(true));
        assertEquals(NONE,sample(true));
        assertEquals(BoardTurn.Request.PROFILE,sample(true));
        assertEquals(BoardTurn.Phase.PROFILE,turn.phase);
    }

    private void ready() throws Exception {
        requestProfile();
        turn.echo(42,10,2,time+1);
        sample(true);
        assertEquals(READY,turn.phase);
    }

    private void engage() {
        assertEquals(ENGAGE,turn.press(READY,stream.read(time),time));
    }

    private void active() throws Exception {
        ready();
        engage();
        sample(false);
        assertEquals(ACTIVE,turn.phase);
    }

    @Test public void cachedSnapshotExpiresBeforeEngageTapIsProcessed() throws Exception {
        ready();
        LiveSensors.Snapshot cached=stream.read(time);
        assertEquals(NONE,turn.press(READY,cached,time+LiveSensors.GAP_MS));
        assertEquals(READY,turn.phase);
    }

    @Test public void staleSignalDoesNotSuppressOff() throws Exception {
        active();
        long later=time+LiveSensors.GAP_MS;
        assertEquals(RACK,turn.press(ACTIVE,stream.read(later),later));
        assertEquals(STOPPING,turn.phase);
        assertFalse(turn.canFinish(stream.read(later)));
    }

    @Test public void oldActivationCannotConfirmSecondFastStop() throws Exception {
        active();
        sample(true); // accessory racked before the first rep
        assertEquals(READY,turn.phase);
        engage();
        assertEquals(RACK,turn.press(STARTING,stream.read(time),time));
        sample(true); // no observed activation during the second attempt
        assertEquals(FAILED,turn.phase);
        assertFalse(turn.canFinish(stream.read(time)));
        assertEquals(NONE,turn.press(READY,stream.read(time),time));
    }

    @Test public void ignoredStopAndLateDockNeverUnlockAnotherTurn() throws Exception {
        active();
        assertEquals(RACK,turn.press(ACTIVE,stream.read(time),time));
        for(int i=0;i<14;i++)sample(false);
        assertEquals(STOPPING,turn.phase);
        sample(true); // delayed callback at the deadline, before the watchdog tick
        assertEquals(FAILED,turn.phase);
        sample(true);
        assertEquals(FAILED,turn.phase);
        assertFalse(turn.canFinish(stream.read(time)));
    }

    @Test public void lateProfileReadbackCannotHideTimeout() throws Exception {
        requestProfile();
        for(int i=0;i<14;i++)sample(true);
        turn.echo(42,10,2,time+1);
        sample(true);
        assertEquals(FAILED,turn.phase);
    }

    @Test public void delayedEngagementRequestsStopAndLatchesFailure() throws Exception {
        ready();
        engage();
        for(int i=0;i<14;i++)sample(true);
        assertEquals(RACK,sample(false));
        assertEquals(FAILED,turn.phase);
    }

    @Test public void unexpectedAppliedWeightOnStartRequestsImmediateStop() throws Exception {
        ready();
        engage();
        assertEquals(RACK,sample(false,42,11,0));
        assertEquals(FAILED,turn.phase);
    }

    @Test public void changedPartnerProfileWhileStoppingInvalidatesTurn() throws Exception {
        active();
        assertEquals(RACK,turn.press(ACTIVE,stream.read(time),time));
        sample(false,11,11,0);
        sample(true);
        assertEquals(FAILED,turn.phase);
    }

    @Test public void rackFlagWithExtendedCableDoesNotMeanIdle() throws Exception {
        active();
        sample(true,42,5,8);
        assertEquals(FAILED,turn.phase);
        assertFalse(turn.canFinish(stream.read(time)));
    }
}
