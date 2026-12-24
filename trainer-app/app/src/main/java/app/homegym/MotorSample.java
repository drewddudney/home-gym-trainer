package app.homegym;

import org.json.JSONException;
import org.json.JSONObject;

/** One 4132 reading, 50 a second. Pounds per arm, inches, inches per second. Immutable but for lateMs. */
final class MotorSample {
    /** Board clock; our clock (elapsedRealtime) when the callback arrived. Never mix the two. */
    final long boardMs,receivedMs;
    /** So much longer than usual it was on its way. When the app or the service stood still, all readings of that time arrive "now".
     *  LoadTurn.Clock finds out, before anybody else sees the reading. */
    long lateMs;
    /** How long ago the board made it. */
    long age(long now){return now-receivedMs+lateMs;}
    final double base,ecc,rom,spotted,total,tension;
    final double position,left,right,speed;
    final boolean racked,docked,cartUnlocked,linked;
    final int controlMode,spotterMode,romMode,repPhase;
    final double boardLiftSpeed;

    /** Throws when a required field is missing or not finite. Slightly negative positions are normal. */
    static MotorSample parse(JSONObject event,long receivedMs) throws JSONException {return new MotorSample(event,receivedMs);}

    private MotorSample(JSONObject event,long receivedMs) throws JSONException {
        JSONObject b=event.getJSONObject("body");
        // The trainer writes timestamp-mcb. The old simulator wrote timestampMcbMs.
        boardMs=event.has("timestamp-mcb")?event.getLong("timestamp-mcb"):event.getLong("timestampMcbMs");
        this.receivedMs=receivedMs;
        base=number(b,"base_weight_applied_lbs");total=number(b,"total_weight_applied_lbs");
        tension=number(b,"motor_tension_lbs");
        ecc=b.optDouble("ecc_weight_applied_lbs",0);rom=b.optDouble("rom_weight_applied_lbs",0);
        spotted=b.optDouble("spotted_weight_applied_lbs",0);
        position=number(b,"position_motor_in");left=number(b,"position_cable_left_in");
        right=number(b,"position_cable_right_in");speed=number(b,"speed_motor_ips");
        racked=b.getBoolean("is_racked");docked=b.getBoolean("is_grounded");
        cartUnlocked=b.optBoolean("is_cart_unlocked",false);linked=b.optBoolean("motor_linked",true);
        controlMode=b.getInt("control_mode");spotterMode=b.optInt("spotter_mode",0);
        romMode=b.optInt("rom_weight_mode",0);repPhase=b.optInt("rep_phase",0);
        boardLiftSpeed=b.optDouble("rep_mean_concentric_speed_ips",0);
    }
    private static double number(JSONObject b,String key) throws JSONException {
        double v=b.getDouble(key);
        if(Double.isNaN(v) || Double.isInfinite(v))throw new JSONException(key);
        return v;
    }
}
