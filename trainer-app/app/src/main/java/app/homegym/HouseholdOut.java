package app.homegym;

import android.content.Context;
import android.content.pm.PackageManager;

/** Rule zero: nothing goes to the motor while another training app is switched on. Two apps would undo each other's weight. */
final class HouseholdOut {
    static final String MAKER="com.tonal.apps.machineclient2.beta";
    /** The maker's own app, and whatever trainer.json adds. */
    static final String[] OTHERS=others();
    static final String ON="Another training app is switched on",UNKNOWN="Other training apps could not be checked";
    private HouseholdOut(){}
    private static String[] others() {
        String[] all=java.util.Arrays.copyOf(BuildConfig.OTHER_APPS,BuildConfig.OTHER_APPS.length+1);
        all[all.length-1]=MAKER;
        return all;
    }
    /** "" when every other app is absent or disabled, else the reason in plain words. Asks Android: never on a hurried thread. */
    static String blocker(Context c) {
        PackageManager pm=c.getPackageManager();
        for(String other:OTHERS) {
            try{if(pm.getApplicationInfo(other,0).enabled)return ON;}
            catch(PackageManager.NameNotFoundException absent){}
            catch(RuntimeException unknown){return UNKNOWN;}
        }
        return "";
    }
}
