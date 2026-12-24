package app.homegym;

import android.app.Application;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import app.homegym.Model.Record;

/** The local SQLite transaction owns every pending result. This worker never holds
 * an activity, hardware link, sign-in token or new session ID across attempts. */
final class RecordingQueue {
    interface Listener {void onSync();}
    interface Completion {void finish(boolean reschedule);}
    enum State {SAVED, OFFLINE, CHECK_PLAN, CHECK_PROFILE, UNCONFIRMED, VERIFIED}
    private static final ExecutorService IO=Executors.newSingleThreadExecutor();
    private static final Handler UI=new Handler(Looper.getMainLooper());
    private static final Map<String,State> results=new HashMap<>();
    private static Listener active;
    private static Completion job;
    private static boolean running,again;
    private static int attempts,unreadable,readRetries;
    private static Application app;
    private static final Runnable retry=RecordingQueue::flush;

    static State state(Record row){
        if(row.verified)return State.VERIFIED;
        State result=results.get(row.id);
        return result==null?State.SAVED:result;
    }
    // Accessed on main only. Ignore retries and unchanged receipts.
    private static long confirmed;
    static long verificationGeneration(){return confirmed;}

    static int unreadable(){return unreadable;}

    static void observe(Application application,Listener listener) {
        app=application;
        active=listener;
        listener.onSync(); // also deliver receipts received while backgrounded
        flush();
    }
    static void detach(Listener listener) {
        if(active==listener) {
            active=null;
            UI.removeCallbacks(retry);
        }
    }

    static void run(Application application,Completion task) {
        app=application;job=task;flush();
    }
    static void stop(Completion task) {if(job==task)job=null;}

    static void saved(Application application) {
        app=application;
        RecordingJob.schedule(app);
        flush();
    }

    static void flush(){
        if(app==null)return;
        UI.removeCallbacks(retry);
        if(running){again=true;return;}
        running=true;
        final Application application=app;
        IO.execute(()->{
            boolean failed=false;
            int damaged=0;
            Map<String,State> outcomes=new HashMap<>();
            CustomSync.Round customs=CustomSync.send(application);       // before anything that was done with them
            try {
                Store.Rows rows=Store.pending(application);
                damaged=rows.unreadable;
                for(Record r:rows) {
                    try {
                        HouseholdRoute.write(r);
                        Store.markVerified(application,r);
                        outcomes.put(r.id,State.VERIFIED);
                    } catch(RecordingSync.Conflict conflict) {
                        outcomes.put(r.id,conflict.owner?State.CHECK_PROFILE:State.CHECK_PLAN);
                        log(conflict); // Retry at next launch or user request after resolving the mismatch.
                    } catch(Exception problem) {
                        failed=true;
                        log(problem);
                        boolean offline=problem instanceof java.net.SocketException ||
                                problem instanceof java.net.SocketTimeoutException ||
                                problem instanceof HouseholdRoute.Unavailable;
                        outcomes.put(r.id,offline?State.OFFLINE:State.UNCONFIRMED);
                        if(offline)break;
                    }
                }
            } catch(RuntimeException unavailable) {failed=true;damaged++;log(unavailable);}
            LiftUploader.Round lifts=LiftUploader.send(application);
            failed|=lifts.left|customs.left;
            final boolean progress=lifts.moved|customs.done,known=lifts.finished || customs.done || outcomes.containsValue(State.VERIFIED);
            final boolean transportFailed=failed;
            final int unread=damaged;
            UI.post(()->{
                running=false;
                unreadable=unread;
                // An unreadable DB may be a transient lock, never an empty queue.
                // Bound automatic rechecks of a corrupt archive independently of
                // retries for known, readable workouts.
                if(unread==0)readRetries=0;
                boolean pending=transportFailed || (unread>0 && readRetries++<3);
                if(known)confirmed++;
                results.putAll(outcomes);
                if(active!=null)active.onSync();
                if(!pending || progress)attempts=0;
                if(again){again=false;flush();return;}
                if(job!=null){
                    Completion task=job;job=null;
                    task.finish(pending);
                }else if(!pending)RecordingJob.cancel(application);
                else RecordingJob.schedule(application);
                if(pending && active!=null) {
                    long delay=Math.min(300000L,5000L << Math.min(6,attempts++));
                    UI.postDelayed(retry,delay);
                }
            });
        });
    }
    private static void log(Exception failure) {
        String where="";
        for(StackTraceElement at:failure.getStackTrace())if(at.getClassName().startsWith("app.homegym.")){
            where=at.getFileName()+" "+at.getLineNumber();break;
        }
        Log.w("GymLink","Recording pending "+failure.getClass().getSimpleName()+" "+where+
                (failure instanceof PiClient.HttpError?" "+((PiClient.HttpError)failure).status:""));
    }
}
