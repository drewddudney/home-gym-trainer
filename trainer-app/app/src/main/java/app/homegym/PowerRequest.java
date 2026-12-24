package app.homegym;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import java.io.File;

/** Restart and power off. An app may not do either, so this goes the way of the Sleep button: weight off, proven, then a request
 *  file for the trainer's root helper (tools/device/helper.sh). The file holds the seconds since the trainer started. The helper
 *  looks at the weight for itself, deletes the file and only then does it; for a file that is some seconds old it does nothing.
 *  So while the file is there nothing has happened yet, and it is taken back when weight comes on. */
final class PowerRequest {
    static final String RESTART="restart-request",OFF="power-off-request";
    static final String NO_HELPER="Nothing was changed. The trainer’s helper does not answer, or could not prove that the weight is off.",
            WEIGHT="Nothing was changed: the weight is not proven off yet.",
            NOTHING="The trainer did not do it. Switch it off and on at the wall.";
    private static final int LOOK_MS=20,TAKEN_MS=13000,GONE_MS=120000;     // the helper takes 15 s old ones no more, and gives Android 90 s to end
    interface Answer {void still(String why);}
    private PowerRequest(){}
    /** What a process that died has left. Call at start. */
    static void clear(Context c){for(String f:new String[]{RESTART,OFF})new File(c.getFilesDir(),f).delete();}
    /** Main thread. When it works this process ends, so there is only an answer when it does not. */
    static void ask(Context c,boolean off,LiftControl motor,Answer answer) {
        Handler main=new Handler(Looper.getMainLooper());
        String[] refused={""};
        SleepRequest request=new SleepRequest(new File(c.getFilesDir(),off?OFF:RESTART),motor,new SleepRequest.Answer() {
            @Override public void allowed(){}
            @Override public void refused(String why){refused[0]=WEIGHT;}
        });
        request.text=String.valueOf(SystemClock.elapsedRealtime()/1000);
        request.takenMs=TAKEN_MS-3000;                     // up to 3 s went into the proof
        new Runnable() {
            @Override public void run() {
                boolean more=request.step(SystemClock.elapsedRealtime());
                String log=request.log;
                if(!log.isEmpty())Log.i("HomeGymPower",(off?"OFF ":"RESTART ")+log);
                request.log="";
                if(more){main.postDelayed(this,LOOK_MS);return;}
                String why=after(log,refused[0]);
                if(why!=null)answer.still(why);else main.postDelayed(()->answer.still(NOTHING),GONE_MS);
            }
        }.run();
    }
    /** null: the helper has taken the request. */
    static String after(String log,String refused) {
        if(log.startsWith("WRITE_FAILED"))return "Nothing was changed: the tablet could not store the request.";
        if(!refused.isEmpty())return refused;
        return log.startsWith("TAKEN ")?null:NO_HELPER;
    }
}
