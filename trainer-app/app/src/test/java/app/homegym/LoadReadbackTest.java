package app.homegym;

import org.json.JSONObject;
import org.junit.Test;

import static app.homegym.LoadReadback.State.*;
import static org.junit.Assert.*;

public final class LoadReadbackTest {
    private static final class Feed {
        final LiveSensors stream=new LiveSensors();
        final LoadReadback check;
        final float target;
        long board=20000,now=5000;

        Feed(int tenths){
            target=tenths/10f;
            check=new LoadReadback(tenths,board,now);
        }

        JSONObject next(boolean rack) throws Exception {
            board+=20;
            now+=20;
            return new JSONObject().put("msgtype",4132).put("timestamp-mcb",board)
                    .put("body",new JSONObject().put("motor_linked",true).put("is_cart_unlocked",false)
                            .put("control_mode",10).put("is_racked",rack).put("is_grounded",true)
                            .put("speed_motor_ips",0).put("speed_cable_left_ips",0).put("speed_cable_right_ips",0)
                            .put("position_motor_in",0).put("position_cable_left_in",0).put("position_cable_right_in",0)
                            .put("motor_tension_lbs",4.6).put("base_weight_applied_lbs",target)
                            .put("total_weight_applied_lbs",rack?5:target).put("rack_weight_applied_lbs",rack?5-target:0)
                            .put("spotter_mode",0).put("rom_weight_mode",0).put("spotted_weight_applied_lbs",0)
                            .put("ramp_weight_applied_lbs",0).put("ecc_weight_applied_lbs",0).put("rom_weight_applied_lbs",0));
        }

        LoadReadback.State feed(JSONObject row){
            assertTrue(stream.accept(row,now));
            return check.sample(row,stream.read(now),now);
        }

        void dock() throws Exception {
            for(int i=0;i<25;i++)assertEquals(WAITING,feed(next(true)));
            assertEquals(RACKED,feed(next(true)));
            assertFalse(check.cycleComplete(now));
        }
    }

    @Test public void perSideTargetAndTwoSeparateIdleWindowsAreRequired() throws Exception {
        for(int tenths:new int[]{50,110,385,420,1000}){
            Feed f=new Feed(tenths);
            f.dock();
            // An unracked but still grounded sample is not weight-off.
            assertEquals(APPLIED,f.feed(f.next(false)));
            JSONObject moving=f.next(false);
            moving.getJSONObject("body").put("is_grounded",false).put("position_motor_in",4)
                    .put("position_cable_right_in",4).put("position_cable_left_in",4)
                    .put("speed_motor_ips",12).put("motor_tension_lbs",f.target);
            assertEquals(APPLIED,f.feed(moving));
            for(int i=0;i<25;i++){
                assertEquals(RETURNING,f.feed(f.next(true)));
                assertFalse(f.check.cycleComplete(f.now));
            }
            assertEquals(RACKED,f.feed(f.next(true)));
            assertTrue(f.check.cycleComplete(f.now));
            assertEquals(UNKNOWN,f.feed(f.next(false)));
            assertFalse(f.check.cycleComplete(f.now));
        }
    }

    @Test public void lateMatchingBaseCannotRescueWrongPartnerOrModifier() throws Exception {
        Object[][] contradictions={
                {"base_weight_applied_lbs",11},{"base_weight_applied_lbs",42.00000001},
                {"total_weight_applied_lbs",84},{"total_weight_applied_lbs",5},
                {"rack_weight_applied_lbs",-37},{"control_mode",12},{"spotter_mode",2},
                {"ecc_weight_applied_lbs",1},{"ramp_weight_applied_lbs",0.1},
                {"rom_weight_mode",2},{"rom_weight_applied_lbs",1},
                {"spotted_weight_applied_lbs",-1},{"spotter_mode","0"},{"rom_weight_mode",JSONObject.NULL}
        };
        for(Object[] change:contradictions){
            Feed f=new Feed(420);
            f.dock();
            assertEquals(APPLIED,f.feed(f.next(false)));
            JSONObject bad=f.next(false);
            bad.getJSONObject("body").put((String)change[0],change[1]);
            assertEquals((String)change[0],UNKNOWN,f.feed(bad));
            assertEquals(UNKNOWN,f.feed(f.next(true)));
        }
    }

    @Test public void missingRackProofOrInterruptedReturnFailsClosed() throws Exception {
        Feed early=new Feed(110);
        assertEquals(WAITING,early.feed(early.next(true)));
        assertEquals(UNKNOWN,early.feed(early.next(false)));
        Feed retry=new Feed(110);
        retry.dock();
        assertEquals(APPLIED,retry.feed(retry.next(false)));
        assertEquals(RETURNING,retry.feed(retry.next(true)));
        assertEquals(UNKNOWN,retry.feed(retry.next(false)));
        Feed cable=new Feed(110);
        cable.dock();
        assertEquals(APPLIED,cable.feed(cable.next(false)));
        JSONObject bad=cable.next(true);
        bad.getJSONObject("body").put("position_cable_left_in",1);
        assertEquals(UNKNOWN,cable.feed(bad));
    }

    @Test public void staleClockReplaySkippedSampleOrLossIsTerminal() throws Exception {
        Feed f=new Feed(420);
        f.dock();
        assertEquals(APPLIED,f.feed(f.next(false)));
        assertEquals(APPLIED,f.check.state(f.now+99));
        assertEquals(UNKNOWN,f.check.state(f.now+100));
        assertEquals(UNKNOWN,f.check.state(f.now));

        Feed gap=new Feed(420);
        gap.dock();
        gap.board+=20;
        assertEquals(UNKNOWN,gap.feed(gap.next(false)));
        Feed replay=new Feed(420);
        replay.dock();
        JSONObject row=replay.next(false);
        assertEquals(APPLIED,replay.feed(row));
        assertEquals(UNKNOWN,replay.check.sample(row,replay.stream.read(replay.now),replay.now));

        Feed lost=new Feed(110);
        lost.dock();
        lost.check.invalidate();
        assertEquals(UNKNOWN,lost.feed(lost.next(true)));
    }

    @Test public void rejectsOldTurnFenceWrongSourceAndOutOfContractTargets() throws Exception {
        assertEquals(UNKNOWN,new LoadReadback(49,1,1).state(1));
        assertEquals(UNKNOWN,new LoadReadback(1001,1,1).state(1));
        Feed f=new Feed(420);
        f.dock();
        JSONObject row=f.next(true);
        f.feed(row);
        LoadReadback next=new LoadReadback(420,f.board,f.now);
        assertEquals(UNKNOWN,next.sample(row,f.stream.read(f.now),f.now));
        assertEquals(UNKNOWN,f.feed(f.next(true).put("pc_test",true)));
        Feed other=new Feed(420);
        other.dock();
        JSONObject applied=other.next(false);
        assertTrue(other.stream.accept(applied,other.now));
        applied.put("timestampMcbMs",other.board+1);
        assertEquals(UNKNOWN,other.check.sample(applied,other.stream.read(other.now),other.now));
    }
}
