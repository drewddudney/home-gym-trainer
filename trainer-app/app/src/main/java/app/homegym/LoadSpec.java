package app.homegym;

import org.json.JSONObject;

/** One complete weight setting for the motor board. Tenths of a pound PER ARM. Immutable, any thread.
 *  Bar totals exist only on screen and on the watch (x2). */
final class LoadSpec {
    static final int SPOT_OFF=0,BURNOUT=1,SPOTTER=2,DROP=4;
    static final int MIN=50,MAX=1000;
    /** 5 lb, nothing added. The board holds this whenever no turn is loaded. */
    static final LoadSpec NEUTRAL=new LoadSpec(MIN,0,0,0,SPOT_OFF);

    final int base,ecc,rom,romMode,spotter;
    /** A spring: its level on the dial and its constant in ten-thousandths of a pound per inch. Both 0 = weight. */
    final int level,spring;

    LoadSpec(int base,int ecc,int rom,int romMode,int spotter) {
        if(base<MIN || base>MAX || base%5!=0 || ecc<0 || ecc%5!=0 || rom<0 || rom%5!=0
                || base+ecc+rom>MAX || romMode<0 || romMode>4 || (romMode!=0 && (rom==0 || ecc!=0))
                || (spotter!=SPOT_OFF && spotter!=BURNOUT && spotter!=SPOTTER && spotter!=DROP))
            throw new IllegalArgumentException("Unsupported weight setting");
        this.base=base;this.ecc=ecc;this.rom=rom;this.romMode=romMode;this.spotter=spotter;level=spring=0;
    }
    private LoadSpec(int level,int spring){base=MIN;ecc=rom=romMode=0;spotter=SPOT_OFF;this.level=level;this.spring=spring;}
    static LoadSpec spring(int level,boolean together) {
        if(level<Springs.LOWEST || level>Springs.HIGHEST)throw new IllegalArgumentException("Unsupported spring");
        return new LoadSpec(level,Springs.constant(level,together));
    }
    /** From a saved workout: the constant is the one the board has confirmed. */
    static LoadSpec stored(int level,int spring) {
        if(level<Springs.LOWEST || level>Springs.HIGHEST || spring<1 || spring>20000)throw new IllegalArgumentException("Unsupported spring");
        return new LoadSpec(level,spring);
    }
    boolean isSpring(){return level>0;}
    boolean neutral(){return base==MIN && ecc==0 && rom==0 && level==0;}
    /** Highest weight this setting can put on one arm. */
    int peak(){return level>0?Springs.peak(spring):base+ecc+rom;}
    /** The number on the dial, in tenths: pounds per arm, or the level of a spring. */
    int dial(){return level>0?level*10:base;}

    /** 4131. The board cuts eccentric to whole pounds; everything else must come back unchanged. A spring comes back cut to thousandths, and with
     *  its highest weight in the place of the eccentric one too: both are one field in the board. */
    boolean echoed(JSONObject body) {
        if(tenths(body,"base_weight_lbs")!=base || tenths(body,"rom_weight_lbs")!=rom || body.optInt("rom_weight_mode",-1)!=romMode
                || body.optInt("spotter_mode",-1)!=spotter || body.optInt("control_mode",-1)!=(level>0?Springs.MODE:10))return false;
        int back=tenths(body,"ecc_weight_lbs");
        return level==0?eccentric(back)
                :back==Springs.MOST && tenths(body,"pilates_max_weight")==Springs.MOST && Math.abs(thousandths(body)*10-spring)<=10;
    }
    /** After echoed(): this setting as the board really holds it. */
    LoadSpec held(JSONObject body) {
        return level>0?new LoadSpec(level,thousandths(body)*10):new LoadSpec(base,tenths(body,"ecc_weight_lbs"),rom,romMode,spotter);
    }
    /** 4132 while racked or not. The applied base shows the setting at once, also during the ramp. Whether a spring counts what it pulls as
     *  base weight nobody has seen yet, so anything it can pull is right. */
    boolean applied(MotorSample s) {
        if(level>0)return s.controlMode==Springs.MODE && s.spotterMode==spotter && s.romMode==romMode && s.base*10>base-.5 && !heavier(s);
        return Math.abs(s.base*10-base)<.5 && s.controlMode==10 && s.spotterMode==spotter && s.romMode==romMode;
    }
    boolean heavier(MotorSample s){return s.base*10>(level>0?peak():base)+.5;}
    private boolean eccentric(int back){return back==ecc || back==ecc/10*10;}
    /** This is the board's setting, s is the request. Only the board may round down. */
    boolean like(LoadSpec s) {
        return s!=null && base==s.base && rom==s.rom && romMode==s.romMode && spotter==s.spotter && s.eccentric(ecc)
                && level==s.level && Math.abs(spring-s.spring)<=10;
    }

    /** The setting as one number, for comparing with what the board says it holds. */
    long packed(){return pack(base,ecc,rom,romMode,spotter)|(level>0?(long)(spring/10+1)<<SPRING:0);}
    /** 4131. -1: not a setting this app could have made. */
    static long packed(JSONObject body) {
        int base=tenths(body,"base_weight_lbs"),ecc=tenths(body,"ecc_weight_lbs"),rom=tenths(body,"rom_weight_lbs"),
                romMode=body.optInt("rom_weight_mode",-1),spotter=body.optInt("spotter_mode",-1),mode=body.optInt("control_mode",-1);
        if(mode==Springs.MODE) {
            int k=thousandths(body);
            return base!=MIN || ecc!=Springs.MOST || tenths(body,"pilates_max_weight")!=Springs.MOST || rom!=0 || romMode!=0 || spotter!=SPOT_OFF
                    || k<0 || k>2000?-1:pack(MIN,0,0,0,SPOT_OFF)|(long)(k+1)<<SPRING;
        }
        if(mode!=10 || base<0 || base>MAX || ecc<0 || ecc>MAX || rom<0 || rom>MAX || romMode<0 || romMode>15 || spotter<0 || spotter>15)return -1;
        return pack(base,ecc,rom,romMode,spotter);
    }
    private static final int SPRING=44;
    /** From packed(): thousandths of a pound per inch, -1 = weight. */
    static int spring(long packed){return packed<0?-1:(int)(packed>>SPRING)-1;}
    private static long pack(long base,long ecc,long rom,long romMode,long spotter){return ((((base<<12|ecc)<<12|rom)<<4)|romMode)<<4|spotter;}
    private static int tenths(JSONObject body,String key){return part(body,key,10);}
    private static int thousandths(JSONObject body){return part(body,"pilates_spring_constant",1000);}
    private static int part(JSONObject body,String key,int of) {
        double v=body.optDouble(key,Double.NaN);
        return Double.isNaN(v)?-1:(int)Math.round(v*of);
    }
    @Override public boolean equals(Object o) {
        if(!(o instanceof LoadSpec))return false;
        LoadSpec s=(LoadSpec)o;
        return base==s.base && ecc==s.ecc && rom==s.rom && romMode==s.romMode && spotter==s.spotter && level==s.level && spring==s.spring;
    }
    @Override public int hashCode(){return ((((((base*31)+ecc)*31+rom)*31+romMode)*31+spotter)*31+level)*31+spring;}
}
