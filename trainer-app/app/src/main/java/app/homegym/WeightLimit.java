package app.homegym;

import android.content.Context;

/** The highest weight per arm this app may load, set by the owner under the long press on HOME GYM: 5 lb on a new trainer build,
 *  raised step by step on the day of the first weight test. MotorLink reads it whenever a workout opens and refuses everything above. */
final class WeightLimit {
    static final String ROW="Weight limit: ",TEXT="Per arm, for all profiles. A bar pulls with both arms.";
    private static final int[] TENTHS={50,100,250,LoadSpec.MAX};
    static final String[] CHOICES={"5 lb","10 lb","25 lb","No limit"};
    private WeightLimit(){}

    static boolean offered(Context c){return MotorEndpoint.here(c).level()==Arming.Level.FULL && !"trial".equals(BuildConfig.MOTOR_LEVEL);}
    static String now(Context c){return name(MotorEndpoint.here(c).cap(c));}
    static String name(int tenths) {
        for(int i=0;i<TENTHS.length;i++)if(TENTHS[i]==tenths)return CHOICES[i];
        return tenths/10+(tenths%10==0?"":".5")+" lb";
    }
    /** On disk before anybody can start the next set. */
    static void set(Context c,int choice) {
        c.getSharedPreferences("setup",Context.MODE_PRIVATE).edit().putInt(MotorEndpoint.CAP,TENTHS[choice]).commit();
    }
}
