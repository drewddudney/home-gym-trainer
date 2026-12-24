package app.homegym;

/** Every message that can leave the app. Fixed text or built from checked values; there is no raw entry. */
final class MotorMessages {
    private MotorMessages(){}
    static final class Message {
        final int type;
        final String json;
        final LoadSpec spec;                   // type 19 only
        private Message(int type,String json,LoadSpec spec){this.type=type;this.json=json;this.spec=spec;}
        boolean rack(){return this==RACK;}
        boolean engage(){return this==ENGAGE;}
        boolean info(){return type==4134 || type==4139;}
    }
    private static Message raw(int type,String body,LoadSpec spec) {
        return new Message(type,"{\"body\":"+body+",\"msgtype\":"+type+",\"timestampMcbMs\":0,\"timestampServiceMs\":0}",spec);
    }
    static final Message RACK=raw(4136,"{\"location\":2,\"rack_en\":true}",null);
    static final Message ENGAGE=raw(4136,"{\"location\":2,\"rack_en\":false}",null);
    static final Message END_SET=raw(18,"{\"location\":2}",null);
    static Message info(int component){                                   // 3 4 arms, 5 handles, 6 bar, 9 all
        if(component<3 || component>9)throw new IllegalArgumentException();
        return raw(4134,"{\"component_type\":"+component+"}",null);
    }
    static Message tilt(boolean on){return raw(4138,"{\"feature_en\":"+(on?1:0)+",\"feature_type\":1,\"feature_value\":0,\"location\":2}",null);}
    static final Message TIMED_OFF_DISABLED=raw(4138,"{\"feature_en\":0,\"feature_type\":6,\"feature_value\":65535,\"location\":2}",null);
    /** The hub looks for accessories whose button was pressed and links them. All five fields, or the service drops it without a word. */
    static Message search(boolean handles,boolean bars,boolean left,boolean right){return raw(8194,search(handles,bars,left,right,true),null);}
    static final Message SEARCH_END=raw(8194,search(false,false,false,false,false),null);
    private static String search(boolean handles,boolean bars,boolean left,boolean right,boolean link) {
        return "{\"discover_bars\":"+bars+",\"discover_canoe_left\":"+left+",\"discover_canoe_right\":"+right+",\"discover_handles\":"+handles+",\"link_on_discovery\":"+link+"}";
    }
    /** The hub forgets this accessory. Never write this text to a log: it holds the serial number. */
    static Message unlink(long serial,int part,int hardware) {
        if(serial<=0 || serial>0xffffffffL || part<=0 || part>0xffff || hardware<0 || hardware>0xffff)throw new IllegalArgumentException();
        return raw(8197,"{\"accessory_id\":"+serial+",\"action\":2,\"hw_rev\":"+hardware+",\"part_num\":"+part+"}",null);
    }
    static Message feature(int type){return raw(4139,"{\"feature_type\":"+type+",\"location\":2}",null);}
    static Message profile(LoadSpec s) {
        return raw(19,"{\"base_weight_lbs\":"+lb(s.base)+",\"control_mode\":"+(s.isSpring()?Springs.MODE:10)+",\"dropset_reduction_percent\":8,\"dropset_speed_threshold\":80"
                +",\"ecc_weight_lbs\":"+lb(s.ecc)+",\"flywheel_drag\":75,\"flywheel_in_pulse_width\":50,\"flywheel_in_speed_factor\":0.035"
                +",\"flywheel_mass\":10,\"flywheel_out_inertia_factor\":1.15,\"flywheel_type\":1,\"frequency_hz\":2.0,\"inward_speed_ips\":0.0"
                +",\"location\":2,\"max_weight_lbs\":0.0,\"number_reps\":0,\"outward_speed_ips\":0.0,\"pilates_max_weight\":"+(s.isSpring()?lb(Springs.MOST):"200.0")
                +",\"pilates_spring_constant\":"+(s.isSpring()?spring(s.spring):"1.0")+",\"rom_weight_lbs\":"+lb(s.rom)+",\"rom_weight_mode\":"+s.romMode
                +",\"spotter_mode\":"+s.spotter+"}",s);
    }
    static Message reps(RepRules r) {
        boolean rest=r==RepRules.REST,small=r.smallRange;
        return raw(20,"{\"ext_max_speed_for_bottom_ips\":"+(small?"-0.5":"-1.5")+",\"ext_min_dist_bet_opposite_ext_in\":"+(small?"1.5":"7.0")
                +",\"ext_min_speed_for_top_ips\":"+(small?"3.0":"9.0")+",\"ext_speed_smoothing_span_ips\":"+(small?"15.0":"20.0")
                +",\"ext_std_multiplier_bottom_ips\":"+(small?"0.3":"0.5")+",\"ext_std_multiplier_top_ips\":"+(small?"0.3":"0.5")
                +",\"location\":2,\"mov_alternating\":"+r.alternating+",\"mov_concentric_min_rom_in\":0.6,\"mov_dual_sided\":"+r.together
                +",\"mov_eccentric_min_rom_in\":0.65,\"mov_eccentric_over_rep\":3,\"mov_eccentric_over_rom_in\":1.35"
                +",\"mov_idle_max_speed_th_ips\":6.0,\"mov_idle_min_speed_th_ips\":-3.0,\"mov_is_single_or_dual\":"+(rest?0:r.together?2:1)
                +",\"mov_max_rom_ratio_diff_in\":0.5,\"mov_max_time_bet_oppos_ext_ms\":10000,\"mov_predicted_pos_high_in\":-1.0"
                +",\"mov_predicted_pos_low_in\":-1.0,\"mov_predicted_rom_high_in\":-1.0,\"mov_predicted_rom_low_in\":-1.0"
                +",\"mov_start_at_min_or_max\":"+(rest?0:r.startsLow?-1:1)+"}",null);
    }
    private static String lb(int tenths){return tenths/10+"."+tenths%10;}
    private static String spring(int k){return String.valueOf(k/10000.0);}
}
