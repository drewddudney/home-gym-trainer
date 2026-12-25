package app.homegym;

import android.app.Application;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;
import java.io.FileInputStream;
import java.io.IOException;

/** Runs in the app, in its guard and in the reader (WeightProof, ReadingRecorder). Its only job: a crash ends the process at once, with the weight on its way off.
 *  Android's own "has stopped" box would keep a broken app alive behind it, with its other threads running. */
public final class GymApp extends Application {
    private static final int LAST_MS=400;
    @Override public void onCreate() {
        super.onCreate();
        String here=process();
        Log.i("HomeGymPermit",here+": "+Permit.here().word);            // each of the three reads it now, and never again
        boolean app=!here.contains(":"),guard=here.endsWith(":guard");
        Thread.setDefaultUncaughtExceptionHandler((t,e)->{
            try {
                if(app) {
                    GuardClient.crashed();                  // one way, cannot wait
                    new Thread(()->{SystemClock.sleep(LAST_MS);end();},"last").start();    // the next line can, if the service hangs
                    MotorLink.rackNow();
                }
                Log.e("HomeGym",(app?"app":guard?"guard":"reader")+" crashed on "+t.getName(),e);
            } finally{end();}
        });
    }
    private static void end(){Process.killProcess(Process.myPid());System.exit(10);}
    private static String process() {
        try(FileInputStream in=new FileInputStream("/proc/self/cmdline")) {
            byte[] b=new byte[200];
            int n=in.read(b),end=0;
            while(end<n && b[end]!=0)end++;
            return new String(b,0,end,"UTF-8");
        } catch(IOException none){return "";}
    }
}
