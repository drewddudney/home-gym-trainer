package app.homegym;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** A slow full refresh cannot prevent an activity recreated offline from reading its copy. */
final class HouseholdLoader {
    interface Listener {
        void cached(Household snapshot,List<Model.Record> workouts);
        void refreshed(Household result,Exception failure);
    }
    private static final Handler MAIN=new Handler(Looper.getMainLooper());
    private static final ExecutorService DISK=Executors.newSingleThreadExecutor();
    private static final ExecutorService NETWORK=Executors.newSingleThreadExecutor();
    private static final List<Listener> requested=new ArrayList<>();
    // Main thread only. A refresh that straddles a save may have read the
    // dashboard before and history after that save, or vice versa.
    private static long revision;
    static void invalidate(){revision++;}

    private static final Freshness age=new Freshness();
    static void woken(){age.woken(android.os.SystemClock.elapsedRealtime());}
    static boolean due(){return age.due(android.os.SystemClock.elapsedRealtime());}
    /** Asks again. Without a connection nothing is read, and the answer is null. */
    static void renew(Context context,Household shown,Listener observer) {
        long version=revision;
        Context app=context.getApplicationContext();
        NETWORK.execute(()->{
            boolean there=Household.authoritative();
            boolean same=there && shown!=null && shown.revision==version && shown.unchanged();
            MAIN.post(()->{
                if(same && revision==version && requested.isEmpty()) {
                    age.answer(android.os.SystemClock.elapsedRealtime(),true);
                    observer.refreshed(shown,null);
                    return;
                }
                if(there){refresh(app,observer);return;}
                age.answer(android.os.SystemClock.elapsedRealtime(),false);
                observer.refreshed(null,null);
            });
        });
    }

    static void load(Context context,Listener observer) {
        Context app=context.getApplicationContext();
        DISK.execute(()->{
            Household disk=null;
            List<Model.Record> workouts=new ArrayList<>();
            try {
                disk=Household.cached(app);
                disk.attachLocal(app);
            } catch(Exception missing) { /* first run or damaged cache */ }
            try {workouts=Store.activeHouseholds(app);}
            catch(RuntimeException damaged) {android.util.Log.w("GymLink","Unable to read open workout index");}
            final Household copy=disk;
            final List<Model.Record> active=workouts;
            MAIN.post(()->{
                observer.cached(copy,active);
                refresh(app,observer);
            });
        });
    }

    static void refresh(Context context,Listener observer) {
        boolean start=requested.isEmpty();
        requested.add(observer);
        if(start)fetch(context.getApplicationContext(),revision);
    }

    private static void fetch(Context app,long version) {
        NETWORK.execute(()->{
            try {
                Recipes.open(app);
                Household result=Household.fetch(app);
                result.attachLocal(app);
                MAIN.post(()->deliver(app,version,result,null));
            } catch(Exception unavailable) {MAIN.post(()->deliver(app,version,null,unavailable));}
            catch(OutOfMemoryError full) {                 // a list that can be loaded later must not end a workout
                Exception why=new java.io.IOException("Not enough memory");
                MAIN.post(()->deliver(app,version,null,why));
            }
        });
    }

    private static void deliver(Context app,long version,Household result,Exception error) {
        if(revision!=version) {
            fetch(app,revision);
            return;
        }
        if(result!=null)result.revision=version;
        age.answer(android.os.SystemClock.elapsedRealtime(),result!=null && !result.offline);
        List<Listener> done=new ArrayList<>(requested);
        requested.clear();
        for(Listener observer:done)observer.refreshed(result,error);
    }
}
