package app.homegym;

import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public final class PhysicalFeedbackTest {
    private final LiveSensors stream=new LiveSensors();
    private final PhysicalFeedback feedback=new PhysicalFeedback();
    private long board=400000, local=1200;

    // Synthetic motor rows. The board and local clocks have unrelated origins.
    private JSONObject frame(float base) throws Exception {
        return new JSONObject().put("msgtype",4132).put("timestamp-mcb",board)
                .put("body",new JSONObject().put("motor_linked",true).put("is_cart_unlocked",false)
                        .put("is_grounded",true).put("is_racked",true).put("control_mode",10)
                        .put("speed_motor_ips",0).put("speed_cable_left_ips",0).put("speed_cable_right_ips",0)
                        .put("position_motor_in",0).put("position_cable_left_in",0).put("position_cable_right_in",0)
                        .put("base_weight_applied_lbs",base).put("rack_weight_applied_lbs",5-base)
                        .put("total_weight_applied_lbs",5).put("motor_tension_lbs",4.8)
                        .put("spotter_mode",0).put("rom_weight_mode",0).put("ecc_weight_applied_lbs",0)
                        .put("spotted_weight_applied_lbs",0).put("rom_weight_applied_lbs",0)
                        .put("ramp_weight_applied_lbs",0));
    }
    private void feed(JSONObject row) {
        assertTrue(stream.accept(row,local));
        feedback.sample(row,stream.read(local),local);
        board+=20;
        local+=20;
    }
    private void stable(float target) throws Exception {
        for(int i=0;i<26;i++)feed(frame(target));
        assertTrue(feedback.matches(target,local));
    }

    @Test public void requiresContinuousTimeOnBothClocks() throws Exception {
        for(int i=0;i<25;i++)feed(frame(5));
        assertFalse(feedback.docked(local)); // Last sample was at 480 ms.
        local-=1;
        feed(frame(5));
        assertFalse(feedback.docked(local)); // 500 ms on board but only 499 locally.
        feed(frame(5));
        assertTrue(feedback.docked(local));
        long received=local-20;
        assertTrue(feedback.docked(received+99));
        assertFalse(feedback.docked(received+100));
        assertFalse(feedback.docked(received+99));
    }

    @Test public void baseChangeRequiresNewWindowAndMatchingRackOffset() throws Exception {
        stable(5);
        feed(frame(22));
        assertFalse(feedback.matches(5,local));
        assertFalse(feedback.matches(22,local));
        stable(22);
        assertFalse(feedback.matches(5,local));
        JSONObject changed=frame(22);
        changed.getJSONObject("body").put("rack_weight_applied_lbs",0);
        feed(changed);
        assertFalse(feedback.docked(local));
    }

    @Test public void rejectsContradictoryMotionModesAndMissingFields() throws Exception {
        Object[][] changes={{"speed_cable_left_ips",1},{"speed_cable_right_ips",-1},
                {"position_motor_in",0.1},{"position_cable_left_in",1},{"position_cable_right_in",-1},
                {"motor_tension_lbs",0},{"motor_tension_lbs",8},{"total_weight_applied_lbs",20},
                {"control_mode",12},{"is_grounded",false},{"is_racked",false},
                {"rom_weight_mode",1},{"spotter_mode",1},{"ecc_weight_applied_lbs",0.1},
                {"spotted_weight_applied_lbs",-1},{"ramp_weight_applied_lbs",1},
                {"speed_cable_right_ips","0"},{"rom_weight_applied_lbs",JSONObject.NULL}};
        for(Object[] change:changes) {
            stable(5);
            JSONObject row=frame(5);
            String key=(String)change[0];
            row.getJSONObject("body").put(key,change[1]);
            feed(row);
            assertFalse(key,feedback.docked(local));
        }
    }

    @Test public void skipsDuplicatesAndGapsBreakContinuity() throws Exception {
        stable(5);
        board+=20;
        feed(frame(5));
        assertFalse(feedback.docked(local));
        stable(5);
        local+=80;
        feed(frame(5));
        assertFalse(feedback.docked(local));
        stable(5);
        JSONObject row=frame(5);
        feed(row);
        feedback.sample(row,stream.read(local),local);
        assertFalse(feedback.docked(local));
        stable(5);
        feed(frame(5).put("pc_test",true));
        assertFalse(feedback.docked(local));
        stable(5);
        feedback.invalidate();
        feed(frame(5));
        assertFalse(feedback.docked(local));
    }

    @Test public void queuedStaleFrameCannotRenewAnIdleReading() throws Exception {
        stable(5);
        JSONObject row=frame(5);
        assertTrue(stream.accept(row,local));
        LiveSensors.Snapshot s=stream.read(local+100);
        assertTrue(s.fresh);
        feedback.sample(row,s,local+100);
        assertFalse(feedback.docked(local+100));
    }
}
