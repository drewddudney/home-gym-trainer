package app.homegym;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import android.util.Log;

/** Test tablet only: lets the app hang or crash in the middle of a real workout, for tools/try_it.py and for tries by hand.
 *  "ui 10000" and "motor 10000" block that thread, "ui crash" and "motor crash" throw on it. */
public final class LiftBench extends BroadcastReceiver {
    @Override public void onReceive(Context c,Intent i) {
        String word=i.getStringExtra("do");
        if(word==null || MotorEndpoint.here(c)!=MotorEndpoint.SIMULATOR)return;
        String[] w=word.split(" ");
        Runnable harm=()->{
            Log.i("LiftBench",SystemClock.elapsedRealtime()+" "+word);
            if(w[1].equals("crash"))throw new IllegalStateException("LiftBench");
            SystemClock.sleep(Long.parseLong(w[1]));
        };
        if(w[0].equals("motor"))((MotorLink)MotorLink.here(c)).motor.post(harm);else harm.run();
    }
}
