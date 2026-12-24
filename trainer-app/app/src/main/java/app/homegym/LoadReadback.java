package app.homegym;

import org.json.JSONObject;

/**
 * Passive evidence for one ordinary, constant, per-side profile. Instantiate
 * after matching the profile echo, using the last motor sample as a time
 * fence. Discard on a turn, connection or profile change. These state names
 * describe reported settings only, not measured force or permission to lift.
 */
final class LoadReadback {
    enum State { WAITING, RACKED, APPLIED, RETURNING, UNKNOWN }

    // Same narrow 50 Hz stream assumptions as PhysicalFeedback.
    private static final long MAX_AGE_MS=100;
    private static final String[] ZERO_MODIFIERS={
            "ecc_weight_applied_lbs","rom_weight_applied_lbs","ramp_weight_applied_lbs",
            "spotted_weight_applied_lbs","spotter_mode","rom_weight_mode"
    };
    private final PhysicalFeedback dock=new PhysicalFeedback();
    private final float target;
    private final long originBoard,originReceipt;
    private long board,receipt,checked;
    private int sequence;
    private State current;
    private boolean sawApplied;

    LoadReadback(int targetTenthsPerSide,long afterBoardMs,long afterReceiptMs) {
        target=targetTenthsPerSide/10f;
        originBoard=board=afterBoardMs;
        originReceipt=receipt=checked=afterReceiptMs;
        current=targetTenthsPerSide>=50 && targetTenthsPerSide<=1000
                && board>=0 && receipt>=0 ? State.WAITING : State.UNKNOWN;
    }

    /** Feed every accepted motor packet. Invalidate on any rejected sample,
     * lost ownership, fault or link interruption. UNKNOWN is terminal. */
    synchronized State sample(JSONObject raw,LiveSensors.Snapshot s,long nowMs) {
        if(state(nowMs)==State.UNKNOWN)return current;
        if(s==null || !s.valid || !s.fresh || s.gap || s.fault || !s.linked || s.cartUnlocked
                || s.mode!=10 || s.baseLb!=target || s.receivedMs<=receipt || s.receivedMs>nowMs
                || s.timestampMs<=board || s.timestampMs-board<10 || s.timestampMs-board>=35
                || s.samples<=0 || (sequence!=0 && s.samples!=sequence+1)
                || Math.abs((s.timestampMs-originBoard)-(s.receivedMs-originReceipt))>=MAX_AGE_MS
                || !matchesPacket(raw,s))return fail();
        board=s.timestampMs;
        receipt=s.receivedMs;
        sequence=s.samples;

        if(!s.racked) {
            // An already engaged or re-engaged stream cannot stand in for
            // a new lifter, even when both people use the same base weight.
            if(current!=State.APPLIED && (current!=State.RACKED || sawApplied))return fail();
            dock.invalidate();
            sawApplied=true;
            current=State.APPLIED;
        } else {
            if(!s.grounded || s.active || s.leftIn!=0 || s.rightIn!=0 || s.motorIn!=0
                    || s.speedIps!=0 || !PhysicalFeedback.consistent(raw,s))return fail();
            dock.sample(raw,s,nowMs);
            if(dock.matches(target,nowMs))current=State.RACKED;
            else if(current==State.RACKED)return fail();
            else if(sawApplied)current=State.RETURNING;
        }
        return current;
    }

    private static double number(JSONObject obj,String key) {
        Object value=obj.opt(key);
        return value instanceof Number?((Number)value).doubleValue():Double.NaN;
    }

    private boolean matchesPacket(JSONObject raw,LiveSensors.Snapshot s) {
        if(raw==null || raw.has("pc_test") || number(raw,"msgtype")!=4132
                || number(raw,"timestamp-mcb")!=s.timestampMs
                || (raw.has("timestampMcbMs") && number(raw,"timestampMcbMs")!=s.timestampMs))return false;
        JSONObject b=raw.optJSONObject("body");
        if(b==null || number(b,"control_mode")!=10 || number(b,"base_weight_applied_lbs")!=target
                || (float)number(b,"motor_tension_lbs")!=s.tensionLb
                || (float)number(b,"position_motor_in")!=s.motorIn
                || (float)number(b,"position_cable_left_in")!=s.leftIn
                || (float)number(b,"position_cable_right_in")!=s.rightIn
                || (float)number(b,"speed_motor_ips")!=s.speedIps
                || !Boolean.TRUE.equals(b.opt("motor_linked")) || !Boolean.FALSE.equals(b.opt("is_cart_unlocked"))
                || !Boolean.valueOf(s.racked).equals(b.opt("is_racked"))
                || !Boolean.valueOf(s.grounded).equals(b.opt("is_grounded")))return false;
        for(String field:ZERO_MODIFIERS)if(number(b,field)!=0)return false;
        // In particular 5 lb by itself is ambiguous. Rack flag, rack
        // contribution and total must agree even for a 5 lb target.
        return s.racked || (s.totalLb==target && number(b,"total_weight_applied_lbs")==target
                && number(b,"rack_weight_applied_lbs")==0);
    }

    synchronized State state(long nowMs) {
        if(current!=State.UNKNOWN && (nowMs<checked || nowMs-receipt>=MAX_AGE_MS))return fail();
        checked=nowMs;
        return current;
    }

    synchronized boolean cycleComplete(long nowMs) {
        return state(nowMs)==State.RACKED && sawApplied;
    }

    private State fail() {
        dock.invalidate();
        return current=State.UNKNOWN;
    }

    synchronized void invalidate(){fail();}
}
