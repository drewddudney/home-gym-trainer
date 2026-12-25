package app.homegym;

import android.content.Context;
import android.content.SharedPreferences;

/** The highest weight per arm this app may load, set by the owner under the long press on HOME GYM: 5 lb on a trainer that was just set up,
 *  raised step by step on the day of the first weight test. MotorLink reads it whenever a workout opens and refuses everything above.
 *  Updates leave it alone. Only one that controls weight in another way (MotorCode), or setting the trainer up again, makes it 5 lb
 *  until the owner has raised it once more. */
final class WeightLimit {
    static final String ROW="Weight limit: ",TEXT="Per arm, for all profiles. A bar pulls with both arms.",
            NEW_CODE="The weight limit is 5 lb again: this version controls weight in a new way.",NEW_SETUP="The weight limit is 5 lb again: this trainer was set up again.",
            LIGHT=" Do a light set first. When the weight goes on and off as it should, raise the limit step by step.",
            WHERE=" To raise it, hold Home Gym on the first page and choose Weight limit.",NOT_YET=" It stays there until this trainer is set up completely.";
    private static final String REVISION="weightCapRevision",INSTALLATION="weightCapEnrollment";
    private static final int[] TENTHS={50,100,250,LoadSpec.MAX};
    static final String[] CHOICES={"5 lb","10 lb","25 lb","No limit"};
    private static volatile String enrollment;              // never another one while this process runs
    private WeightLimit(){}

    static boolean offered(Context c){return MotorEndpoint.here(c).level()==Arming.Level.FULL && !"trial".equals(MotorEndpoint.stage());}
    static String now(Context c){return name(MotorEndpoint.here(c).cap(c));}
    static String name(int tenths) {
        for(int i=0;i<TENTHS.length;i++)if(TENTHS[i]==tenths)return CHOICES[i];
        return tenths/10+(tenths%10==0?"":".5")+" lb";
    }
    /** On disk before anybody can start the next set, all of it or nothing. */
    static void set(Context c,int choice) {
        prefs(c).edit().putInt(MotorEndpoint.CAP,TENTHS[choice]).putInt(REVISION,MotorCode.REVISION).putString(INSTALLATION,installation(c)).commit();
    }
    /** The owner had chosen a limit, but for other code or for an earlier setup. */
    static boolean reset(Context c) {
        SharedPreferences p=prefs(c);
        return reset(p.contains(MotorEndpoint.CAP),p.getInt(REVISION,0),p.getString(INSTALLATION,""),installation(c));
    }
    static boolean reset(boolean chosen,int revision,String then,String now){return chosen && (!tried(revision) || !now.equals(then));}
    /** Weight is controlled now as it was with this revision. */
    private static boolean tried(int revision){return revision>=MotorCode.SINCE && revision<=MotorCode.REVISION;}
    /** Why it is 5 lb again, for the first page and where it is raised; "" = nothing to say. */
    static String again(Context c) {
        return !offered(c) || !reset(c)?"":(tried(prefs(c).getInt(REVISION,0))?NEW_SETUP:NEW_CODE)+LIGHT;
    }

    /** Before a workout that would be heavier without it. "" = no movement of it would. */
    static String before(Context c,java.util.List<LiftTurn> turns,int cap) {
        java.util.Set<String> names=new java.util.LinkedHashSet<>();
        for(LiftTurn t:turns)if(LiftWeights.cut(t,cap))names.add(t.name);
        return before(names,cap)+(names.isEmpty()?"":offered(c)?WHERE:NOT_YET);
    }
    static String before(java.util.Set<String> names,int cap) {
        int n=names.size();
        return n==0?"":(n==1?names.iterator().next()+" gets less weight":n+" movements get less weight")+" than planned: the weight limit is "+name(cap)+" per arm.";
    }

    private static SharedPreferences prefs(Context c){return c.getSharedPreferences("setup",Context.MODE_PRIVATE);}
    private static String installation(Context c) {
        String e=enrollment;
        return e!=null?e:(enrollment=Commissioning.enrollment(c));
    }
}
