package app.homegym;

import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import java.io.File;

/** Back to the app the trainer came with, without a computer. An app may not switch another one on, so this one takes the
 *  weight off, proves it, and leaves a request; the trainer's root helper (tools/device/helper.sh) proves it again by
 *  itself, switches the original app on and ends this one. */
final class OldApp {
    static final String FILE="use-old-app";
    static final String TEXT="The trainer goes back to the app it came with. Workouts that have not reached your home server yet stay here and are sent when Home Gym runs again.",
            NO_HELPER="Nothing was changed: the helper on this trainer does not answer.",
            WEIGHT="Nothing was changed: the weight is not proven off yet.",
            NOTHING="Nothing was changed. The trainer could not prove that the weight is off, or the original app does not start.";
    private static final int LOOK_MS=20,GONE_MS=40000;
    interface Answer {void still(String why);}
    private OldApp(){}

    /** Only while the original app is here and switched off is there something to go back to. */
    static boolean offered(Context c) {
        if(MotorEndpoint.here(c)==MotorEndpoint.NONE)return false;
        try{return !c.getPackageManager().getApplicationInfo(HouseholdOut.MAKER,0).enabled;}
        catch(PackageManager.NameNotFoundException | RuntimeException none){return false;}
    }
    /** Main thread. When it works this process is ended, so there is only an answer when it does not. */
    static void ask(Context c,LiftControl motor,Answer answer) {
        Handler main=new Handler(Looper.getMainLooper());
        String[] refused={""};
        SleepRequest request=new SleepRequest(new File(c.getFilesDir(),FILE),motor,new SleepRequest.Answer() {
            @Override public void allowed(){}
            @Override public void refused(String why){refused[0]=WEIGHT;}
        });
        new Runnable() {
            @Override public void run() {
                boolean more=request.step(SystemClock.elapsedRealtime());
                String log=request.log;
                if(!log.isEmpty())Log.i("HomeGymOldApp",log);
                request.log="";
                if(more){main.postDelayed(this,LOOK_MS);return;}
                String why=after(log,refused[0]);
                if(why!=null)answer.still(why);else main.postDelayed(()->answer.still(NOTHING),GONE_MS);
            }
        }.run();
    }
    /** null: the helper has taken the request. */
    static String after(String log,String refused) {
        if(log.startsWith("WRITE_FAILED"))return NOTHING;
        if(!refused.isEmpty())return refused;
        return log.startsWith("TAKEN ")?null:NO_HELPER;
    }
}
