package app.homegym;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;

/** Puts the tablet to sleep. An app may not press the power key, so it leaves a request file and the trainer's own
 *  root helper does it. The weight comes first: rack, see it racked in fresh readings, only then write, and take the
 *  request back if a reading says otherwise. */
final class SleepRequest {
    static final String FILE="sleep-request";
    private static final int LOOK_MS=20,PROOF_MS=3000,TAKEN_MS=4000;
    interface Answer {
        /** Weight proven off and the request left. The screen may go dark at once: without a helper this is all that happens. */
        void allowed();
        void refused(String why);
    }
    /** Readings that prove the weight is off: five different ones in a row over 200 ms, the last one fresh. */
    static final class Proof {
        private long first,last=Long.MIN_VALUE;
        private int count;
        boolean good(LiftState s,boolean neutral,long now) {
            MotorSample m=s.sample;
            boolean fresh=m!=null && now-m.receivedMs<=150;
            if(s.phase==LiftState.Phase.CLOSED)return m==null || m.racked;     // close() ends with its own proof
            if(!fresh || !m.racked || !s.racked || s.phase==LiftState.Phase.ON || neutral && !five(s)) {
                count=0;return false;
            }
            if(m.boardMs!=last) {
                if(count++==0)first=m.receivedMs;
                last=m.boardMs;
            }
            return count>=5 && m.receivedMs-first>=200;
        }
    }
    /** 5 lb is loaded. A fault keeps it loaded until somebody has tapped, and that may be tomorrow. */
    private static boolean five(LiftState s) {
        return s.phase==LiftState.Phase.NEUTRAL || s.phase==LiftState.Phase.FAULT && s.spec!=null && s.spec.neutral();
    }
    /** false: the newest reading shows weight. Watched until the tablet sleeps. */
    static boolean off(LiftState s) {
        return s.phase!=LiftState.Phase.ON && (s.phase==LiftState.Phase.CLOSED || s.racked) && (s.sample==null || s.sample.racked);
    }

    private final File file;
    private final LiftControl motor;
    private final Answer answer;
    private final Proof proof=new Proof();
    private long began=-1,written=-1;
    private boolean neutral;
    String log="",text="1";                              // for PowerRequest: what the file says, and how long the helper may take
    int takenMs=TAKEN_MS;

    /** Main thread. motor null = this screen has no trainer. */
    static void ask(Context c,LiftControl motor,Answer answer) {
        SleepRequest request=new SleepRequest(new File(c.getFilesDir(),FILE),motor,answer);
        Handler main=new Handler(Looper.getMainLooper());
        new Runnable() {
            @Override public void run() {
                boolean more=request.step(SystemClock.elapsedRealtime());
                if(!request.log.isEmpty())Log.i("HomeGymSleep",request.log);
                request.log="";
                if(more)main.postDelayed(this,LOOK_MS);
            }
        }.run();
    }
    /** A request left by a process that died must not put the tablet to sleep later. Call at start. */
    static void clear(Context c){new File(c.getFilesDir(),FILE).delete();}

    SleepRequest(File file,LiftControl motor,Answer answer){this.file=file;this.motor=motor;this.answer=answer;}
    /** One look, every 20 ms. false = finished. */
    boolean step(long now) {
        LiftState s=motor==null?null:motor.state();
        if(began<0) {
            began=now;
            if(s!=null && s.phase==LiftState.Phase.ON)motor.off(LiftState.Who.APP);
        }
        if(s!=null && !neutral && s.racked && s.phase!=LiftState.Phase.ON && s.phase!=LiftState.Phase.CLOSED) {
            neutral=true;                                  // off first, then 5 lb: never both in one breath
            motor.neutral();
            s=motor.state();
        }
        if(written<0) {
            if(s==null || proof.good(s,motor.cap()>0,now)) {
                try(FileOutputStream out=new FileOutputStream(file)){out.write(text.getBytes());}
                catch(IOException full){file.delete();log="WRITE_FAILED";answer.refused("The tablet could not store the request.");return false;}
                written=now;
                log="ASKED proofMs="+(now-began);
                answer.allowed();
            } else if(now-began>PROOF_MS) {
                log="REFUSED "+s.phase+" racked="+s.racked;
                answer.refused("The weight is not proven off yet. Sleep waits for that.");
                return false;
            }
        } else if(!file.exists()){log="TAKEN afterMs="+(now-written);return false;}
        else if(s!=null && !off(s)) {
            file.delete();
            motor.off(LiftState.Who.APP);
            log="TAKEN_BACK "+s.phase;
            answer.refused("Weight came on. The tablet stays awake.");
            return false;
        } else if(now-written>takenMs){log=file.delete()?"NO_HELPER":"TAKEN afterMs="+(now-written);return false;}
        return true;
    }
}
