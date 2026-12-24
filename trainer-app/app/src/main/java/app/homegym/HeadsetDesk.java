package app.homegym;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import java.io.File;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** The headphones for all screens: one per app process. Public methods: main thread, they return at once. Bluetooth may take
 *  its time to answer and has a thread of its own here, apart from the watches'. */
final class HeadsetDesk {
    interface Listener {void headset(Look look);}
    /** What is so right now. Immutable. */
    static final class Look {
        final HeadsetPort.Radio radio;final List<HeadsetList.Row> rows;final HeadsetJoin.Step step;final String target,news;
        final boolean good,heard,workout;
        Look(HeadsetPort.Radio radio,List<HeadsetList.Row> rows,HeadsetJoin j,boolean heard,boolean workout) {
            this.radio=radio;this.rows=rows;this.heard=heard;this.workout=workout;
            step=j.step;target=j.target;news=j.news;good=j.good;
        }
    }
    /** Test tablet: set before the first get(). */
    static HeadsetPort standIn;
    private static HeadsetDesk one;
    static synchronized HeadsetDesk get(Context c){if(one==null)one=new HeadsetDesk(c.getApplicationContext());return one;}

    private static final int FAST_MS=500,SLOW_MS=1000,ON_MS=15000;
    private final Handler main=new Handler(Looper.getMainLooper()),own;
    private final WatchLink watch;
    private final File workout;                            // there while one is open
    private final HeadsetPort port;
    private final HeadsetJoin join;
    private final List<Listener> listeners=new CopyOnWriteArrayList<>();
    private volatile boolean heard,made;                   // made: the constructor is through, Android's news may come
    private Runnable moved;                                // main thread
    // Only on our own thread:
    private String logged="";
    private long onAt=-1;
    private int watches;                                   // linked when the last line was written
    private final Runnable tick=this::tick;

    private HeadsetDesk(Context app) {
        watch=WatchLink.get(app);
        workout=new File(app.getFilesDir(),LiftStore.MARKER);
        HandlerThread t=new HandlerThread("headphones");
        t.start();
        own=new Handler(t.getLooper());
        SharedPreferences prefs=app.getSharedPreferences("headphones",Context.MODE_PRIVATE);
        port=standIn!=null?standIn:new HeadsetAndroid(app,own,()->{if(made)tick();});
        join=new HeadsetJoin(port,new HeadsetJoin.Mark() {
            @Override public String read(){return prefs.getString("last","");}
            @Override public void write(String s){if(!read().equals(s))prefs.edit().putString("last",s).apply();}
        });
        made=true;
        own.post(tick);
    }
    /** The sound goes to headphones now, not to the trainer's speaker. */
    boolean heard(){return heard;}
    /** Told when it moves from one to the other, and once at the start. null = nobody. */
    void moved(Runnable r){moved=r;if(r!=null)r.run();}
    /** While somebody watches there is news once a second, and one search at the start when it disturbs neither a watch nor the music. */
    void watch(Listener l) {
        listeners.add(l);
        run(()->{
            WatchCount links=watch.count();
            join.opened(around(links),links.others,now());
        });
    }
    /** The page has closed, and with it all it was doing. */
    void leave(Listener l){listeners.remove(l);run(join::closed);}
    void look(){own.post(tick);}
    void find(){run(this::search);}
    void connect(String address){run(()->join.connect(address,around(),now()));}
    void disconnect(String address){run(()->join.disconnect(address,now()));}
    void forget(String address){run(()->join.forget(address));}
    void stop(){run(join::stop);}
    void turnOn(){run(()->{port.turnOn();onAt=now();join.news="";});}
    /** The screen has come on, without weight. */
    void woke(){run(()->join.woke(around(),now()));}

    private static long now(){return SystemClock.elapsedRealtime();}
    private void search(){join.search(around(),now());}
    private HeadsetJoin.Around around(){return around(watch.count());}
    private HeadsetJoin.Around around(WatchCount c) {
        int linked=0;
        for(WatchCount.Watch w:c.by)if(w!=null && w.linked)linked++;
        return new HeadsetJoin.Around(c.watches(),linked,workout.exists());
    }
    /** Every command ends in a look. A call Android refuses must not end the app. */
    private void run(Runnable r) {
        own.post(()->{
            try{r.run();}catch(RuntimeException refused){Log.w("HomeGymHeadset","REFUSED",refused);}
            tick();
        });
    }
    private void tick() {
        own.removeCallbacks(tick);
        try{once();}catch(RuntimeException refused){Log.w("HomeGymHeadset","REFUSED",refused);}
        boolean busy=join.step!=HeadsetJoin.Step.IDLE || onAt>=0;
        if(busy || !listeners.isEmpty())own.postDelayed(tick,busy?FAST_MS:SLOW_MS);
    }
    private void once() {
        HeadsetPort.Radio radio=port.radio();
        if(radio==HeadsetPort.Radio.ON){onAt=-1;port.ready();}
        else if(onAt>=0 && now()-onAt>ON_MS){onAt=-1;join.news="Android could not turn Bluetooth on. Try again, or restart the trainer.";join.good=false;}
        HeadsetJoin.Around a=around();
        join.tick(a,now());
        List<HeadsetPort.Device> all=port.devices();
        boolean ears=port.heard(),on=HeadsetList.linked(all)!=null;
        log(join.step+(join.step==HeadsetJoin.Step.IDLE && !join.news.isEmpty()?join.good?" GOOD":" FAILED":"")
                +" linked="+(on?1:0)+" sound="+(ears?"headphones":"trainer"),a.linked);
        if(ears!=heard){heard=ears;main.post(()->{if(moved!=null)moved.run();});}
        if(listeners.isEmpty())return;
        Look l=new Look(onAt>=0?HeadsetPort.Radio.CHANGING:radio,HeadsetList.rows(all),join,ears,a.workout);
        main.post(()->{for(Listener x:listeners)x.headset(l);});
    }
    /** Into the journal of the watch link, beside its own lines: only there one can see whether a search or a call cost a watch its
     *  link. Never a name or an address. */
    private void log(String state,int linked) {
        if(state.equals(logged) && linked==watches)return;
        // While nothing goes on here the watches' own lines say it all.
        if(!state.equals(logged) || join.step!=HeadsetJoin.Step.IDLE)watch.journal("HEADPHONES "+state+" watches="+linked);
        logged=state;watches=linked;
    }
}
