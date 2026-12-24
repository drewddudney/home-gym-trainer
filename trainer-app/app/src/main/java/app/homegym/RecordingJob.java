package app.homegym;

import android.app.Application;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.util.Log;

/** Retry explicitly saved results after leaving the screen. The trainer's
 * local-only Wi-Fi need not pass an external Internet connectivity probe. */
public final class RecordingJob extends JobService implements RecordingQueue.Completion {
    private static final int ID=411;
    private JobParameters current;

    static void schedule(Application app){
        try{
            JobScheduler scheduler=app.getSystemService(JobScheduler.class);
            if(scheduler==null)return;
            for(JobInfo j:scheduler.getAllPendingJobs())if(j.getId()==ID)return;
            JobInfo task=new JobInfo.Builder(ID,new ComponentName(app,RecordingJob.class))
                    // API 23 can keep a lone ready job batched indefinitely.
                    // Bound the first retry after the user exits the workout.
                    .setMinimumLatency(60000)
                    .setOverrideDeadline(90000)
                    .setBackoffCriteria(60000,JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                    .build();
            if(scheduler.schedule(task)!=JobScheduler.RESULT_SUCCESS)
                Log.w("GymLink","Retry deferred until the next foreground session");
        }catch(RuntimeException unavailable){
            Log.w("GymLink","Local result remains queued for next launch");
        }
    }
    static void cancel(Application app){
        try{
            JobScheduler scheduler=app.getSystemService(JobScheduler.class);
            if(scheduler!=null)scheduler.cancel(ID);
        }catch(RuntimeException ignored){ /* Next job sees an empty queue. */ }
    }
    @Override public boolean onStartJob(JobParameters parameters){
        current=parameters;
        RecordingQueue.run(getApplication(),this);
        return true;
    }
    @Override public boolean onStopJob(JobParameters parameters){
        RecordingQueue.stop(this);
        current=null;
        return true;
    }
    @Override public void finish(boolean reschedule){
        if(current!=null)jobFinished(current,reschedule);
        current=null;
    }
}
