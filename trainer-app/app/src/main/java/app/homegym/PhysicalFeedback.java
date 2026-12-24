package app.homegym;

import org.json.JSONObject;

/**
 * Read-only classifier for the observed 50 Hz trainer stream. One instance
 * per listener. A match describes reported telemetry only. It cannot certify
 * unloading, thermal protection, ownership or the result of a command.
 */
final class PhysicalFeedback {
    private static final long WINDOW_MS=500, MAX_AGE_MS=100;
    private static final String[] ZERO_FIELDS={
            "position_motor_in","position_cable_left_in","position_cable_right_in",
            "speed_motor_ips","speed_cable_left_ips","speed_cable_right_ips",
            "ecc_weight_applied_lbs","ramp_weight_applied_lbs","rom_weight_applied_lbs",
            "spotted_weight_applied_lbs","spotter_mode","rom_weight_mode"
    };
    private long firstBoard=-1,firstReceipt,lastBoard,lastReceipt;
    private int lastSample;
    private float base;

    /** Feed every accepted motor packet with its corresponding snapshot.
     * Call invalidate on rejected packets, profile changes or link loss. */
    synchronized void sample(JSONObject event,LiveSensors.Snapshot s,long nowMs) {
        if(s==null || !s.fresh || !s.valid || s.fault || s.gap || s.active || !s.racked
                || !s.grounded || !s.linked || s.cartUnlocked || s.mode!=10
                || s.leftIn!=0 || s.rightIn!=0 || s.motorIn!=0 || s.speedIps!=0
                || s.receivedMs<0 || nowMs<s.receivedMs || nowMs-s.receivedMs>=MAX_AGE_MS
                || !consistent(event,s)) {
            invalidate();
            return;
        }
        if(firstBoard>=0) {
            long elapsed=s.timestampMs-lastBoard;
            // Archive intervals were 18–21 ms. Reject duplicates, missing
            // samples and bunched delivery even if the HUD is still fresh.
            if(elapsed<10 || elapsed>=35 || s.samples!=lastSample+1
                    || s.receivedMs<=lastReceipt || s.receivedMs-lastReceipt>=MAX_AGE_MS
                    || Math.abs((s.receivedMs-firstReceipt)-(s.timestampMs-firstBoard))>=MAX_AGE_MS
                    || s.baseLb!=base)invalidate();
        }
        if(firstBoard<0) {
            firstBoard=s.timestampMs;
            firstReceipt=s.receivedMs;
            base=s.baseLb;
        }
        lastBoard=s.timestampMs;
        lastReceipt=s.receivedMs;
        lastSample=s.samples;
    }

    static boolean consistent(JSONObject event,LiveSensors.Snapshot s) {
        if(event==null || event.has("pc_test") || number(event,"msgtype")!=4132
                || number(event,"timestamp-mcb")!=s.timestampMs)return false;
        JSONObject b=event.optJSONObject("body");
        if(b==null || !Boolean.TRUE.equals(b.opt("is_racked")) || !Boolean.TRUE.equals(b.opt("is_grounded"))
                || !Boolean.TRUE.equals(b.opt("motor_linked")) || !Boolean.FALSE.equals(b.opt("is_cart_unlocked"))
                || number(b,"control_mode")!=10)return false;
        for(String field:ZERO_FIELDS)if(number(b,field)!=0)return false;

        // The physical idle captures have nonzero tension even at zero travel.
        // Restrict the classifier to the observed rack total and plain mode.
        double tension=number(b,"motor_tension_lbs");
        double reported=number(b,"base_weight_applied_lbs");
        return tension>=4 && tension<=5 && (float)tension==s.tensionLb
                && s.totalLb==5 && number(b,"total_weight_applied_lbs")==5
                && reported>=5 && reported==s.baseLb && number(b,"rack_weight_applied_lbs")==5-reported;
    }

    private static double number(JSONObject b,String key) {
        Object value=b.opt(key);
        return value instanceof Number?((Number)value).doubleValue():Double.NaN;
    }

    synchronized boolean docked(long nowMs) {
        if(firstBoard<0)return false;
        if(nowMs<lastReceipt || nowMs-lastReceipt>=MAX_AGE_MS) {
            invalidate();
            return false;
        }
        return lastBoard-firstBoard>=WINDOW_MS && lastReceipt-firstReceipt>=WINDOW_MS;
    }

    synchronized long continuousMs(long nowMs) {
        if(!docked(nowMs))return 0;
        return Math.min(lastBoard-firstBoard,lastReceipt-firstReceipt);
    }

    synchronized boolean matches(float targetLb,long nowMs) {
        return docked(nowMs) && targetLb==base;
    }

    synchronized void invalidate() {
        firstBoard=-1;
    }
}
