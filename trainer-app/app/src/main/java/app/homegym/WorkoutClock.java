package app.homegym;

import android.os.SystemClock;

import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;

/** The time of a workout. The trainer has no internet: it gets the time from the home server when it finds it, and its clock can
 *  jump by hours then, in the middle of a set. So while a workout is open its time goes on from where it was, and what the
 *  clock was wrong by is put right once for the whole workout, when it is sent (LiftStore.timed). */
final class WorkoutClock {
    private static volatile long on;                           // what this clock said when the trainer was switched on. 0 = no workout
    private static String boot;
    private WorkoutClock(){}

    static long now(){long then=on;return then==0?System.currentTimeMillis():then+SystemClock.elapsedRealtime();}
    static long hold(){return on=System.currentTimeMillis()-SystemClock.elapsedRealtime();}
    /** After the app was away. After the trainer was off, too, its clock may be another one, but it never runs back. */
    static long goOn(long then,boolean sameBoot,long last) {
        return on=sameBoot?then:Math.max(System.currentTimeMillis(),last)-SystemClock.elapsedRealtime();
    }
    /** That workout is over; another one may have begun since. */
    static void release(long then){if(on==then)on=0;}

    /** Changes each time the trainer is switched on. "" = not known. */
    static synchronized String boot() {
        if(boot==null)try(InputStream in=new FileInputStream("/proc/sys/kernel/random/boot_id")) {
            byte[] b=new byte[36];
            int n=in.read(b);
            boot=n==36?new String(b,"US-ASCII"):"";
        } catch(IOException | SecurityException closed){boot="";}
        return boot;
    }
}
