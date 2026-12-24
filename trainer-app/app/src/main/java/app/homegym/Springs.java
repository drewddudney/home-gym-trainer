package app.homegym;

/** Spring resistance, for movements with foot loops: 5 lb where the cable is at rest and more with every inch it comes out, 75 lb at
 *  most. The dial names a level from 1 to 10. Pure. */
final class Springs {
    static final int MODE=26,LOWEST=1,HIGHEST=10;
    /** Tenths of a pound per arm: the board gives no more than this, whatever the spring. */
    static final int MOST=750;
    /** Both cables together, all the way out, in inches. Longer than anybody pulls them. */
    private static final int CABLE=200;
    /** By level, in ten-thousandths of a pound per inch. */
    private static final int[] TABLE={0,200,650,1300,1800,2750,4000,5700,7500,10000,12500};
    private Springs(){}

    /** The board adds the ways of both cables: when both arms pull together each inch counts half. */
    static int constant(int level,boolean together){return TABLE[level]/(together?2:1);}
    /** The most this spring can put on one arm, tenths of a pound. */
    static int peak(int spring){return Math.min(MOST,LoadSpec.MIN+(spring*CABLE+999)/1000);}
    /** The highest level a weight limit allows, 0 = not even the first. */
    static int highest(boolean together,int cap) {
        int n=HIGHEST;
        while(n>0 && peak(constant(n,together))>cap)n--;
        return n;
    }
    /** The setting for a level, never above the limit. Below 1 or unknown: the first. */
    static LoadSpec spec(double level,Modes m,int cap) {
        boolean together=m.spring==2;
        int n=(int)Math.round(Math.min(Math.max(level,LOWEST),HIGHEST));
        return LoadSpec.spring(Math.max(Math.min(n,highest(together,cap)),LOWEST),together);
    }

    /** The ring of the dial goes from the first to the last level. In tenths, like pounds. */
    static float share(int tenths){return Math.max(0,Math.min(1,(tenths/10f-LOWEST)/(HIGHEST-LOWEST)));}
    static int turned(double share){return 10*(int)Math.round(LOWEST+(HIGHEST-LOWEST)*Math.max(0,Math.min(1,share)));}
    /** Of a stored set, 0 = it was no spring. */
    static int level(org.json.JSONObject set){return set.optInt("weightControlMode")==MODE?set.optInt("resistanceLevel"):0;}

    /** What one set needs to know beyond the setting. seconds: the time it is planned for, 0 = none; perRep: how long one rep takes. */
    static final class Rules {
        final int seconds;final double perRep;
        Rules(int seconds,double perRep){this.seconds=seconds;this.perRep=perRep>0 && perRep<1000?perRep:0;}
    }
    /** Docked for longer than this, ms, ends the set. ran: since the set began. far: how far from the trainer the reps end, 0 to 1. */
    static double patience(long ran,int seconds,double far) {
        if(ran<=10000)return 6000;
        return Math.max(1000,6000*(1-.9*far)*(1-.5*Math.min(ran/((seconds>0?seconds:30)*1000.),1)));
    }
    /** Pounds of one stretch: by the time and not by the reps, with the load half way up the usual rep. */
    static double volume(LoadSpec s,Rules r,long ms,double low,double high) {
        return r.perRep<=0 || ms<=0?0:ms/1000./r.perRep*Math.max((low+high)*s.spring/10000./2+s.base/10.,0);
    }
}
