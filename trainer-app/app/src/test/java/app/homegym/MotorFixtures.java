package app.homegym;

import org.json.JSONObject;

/** Readings and echoes as the board writes them. */
final class MotorFixtures {
    private MotorFixtures(){}
    static JSONObject body(LoadSpec s,boolean racked,double in) throws Exception {
        double base=s.base/10.0,total=s.isSpring()?Math.min(base+s.spring*in/10000,75):base;
        return new JSONObject().put("base_weight_applied_lbs",base).put("control_mode",s.isSpring()?26:10).put("ecc_weight_applied_lbs",0)
                .put("is_cart_unlocked",false).put("is_grounded",racked && in<.3).put("is_racked",racked).put("motor_linked",true)
                .put("motor_tension_lbs",racked?4.8:total).put("position_cable_left_in",in/2).put("position_cable_right_in",in/2)
                .put("position_motor_in",in).put("rom_weight_applied_lbs",0).put("rom_weight_mode",s.romMode)
                .put("speed_motor_ips",0).put("spotted_weight_applied_lbs",0).put("spotter_mode",s.spotter)
                .put("total_weight_applied_lbs",racked?5:total);
    }
    static MotorSample sample(LoadSpec s,boolean racked,long boardMs,long receivedMs){return sample(s,racked,.1,boardMs,receivedMs);}
    static MotorSample sample(LoadSpec s,boolean racked,double in,long boardMs,long receivedMs){return sample(s,racked,in,boardMs,receivedMs,in);}
    /** A spring that pulls as if the cable was out as far as pull, while it is only out as far as in. */
    static MotorSample sample(LoadSpec s,boolean racked,double pull,long boardMs,long receivedMs,double in) {
        try{return MotorSample.parse(new JSONObject().put("msgtype",4132).put("timestamp-mcb",boardMs).put("body",body(s,racked,pull).put("position_motor_in",in)),receivedMs);}
        catch(Exception e){throw new AssertionError(e);}
    }
    /** 4131 as the board answers: eccentric in whole pounds; a spring cut to thousandths, in float, its highest weight in both places. */
    static JSONObject echo(LoadSpec s) {
        try {
            if(s.isSpring())return new JSONObject().put("base_weight_lbs",5).put("control_mode",26).put("ecc_weight_lbs",75).put("pilates_max_weight",75)
                    .put("pilates_spring_constant",(double)(s.spring/10/1000f)).put("rom_weight_lbs",0).put("rom_weight_mode",0).put("spotter_mode",0).put("location",2);
            return new JSONObject().put("base_weight_lbs",s.base/10.0).put("control_mode",10).put("ecc_weight_lbs",s.ecc/10)
                    .put("rom_weight_lbs",s.rom/10.0).put("rom_weight_mode",s.romMode).put("spotter_mode",s.spotter).put("location",2);
        } catch(Exception e){throw new AssertionError(e);}
    }
}
