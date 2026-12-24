package app.homegym;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** The Wi-Fi for all screens: one per app process, so that a change of network ends well also when its page is closed.
 *  Public methods: main thread, they return at once. Android's Wi-Fi may take seconds to answer and has a thread of its own. */
final class WifiDesk {
    interface Listener {void wifi(Look look);}
    /** What is so right now. Immutable. */
    static final class Look {
        final WifiPort.Now now;final List<WifiList.Row> rows;final String blind;final boolean internet;final Boolean server;
        final WifiJoin.Step step;final String target,old,news;final boolean good,turning;final int left;final long at;
        Look(WifiPort.Now now,List<WifiList.Row> rows,String blind,boolean internet,Boolean server,WifiJoin j,boolean turning,long at) {
            this.now=now;this.rows=rows;this.blind=blind;this.internet=internet;this.server=server;this.at=at;this.turning=turning;
            step=j.step;target=j.target;old=j.old;news=j.news;good=j.good;left=j.left(at);
        }
    }
    /** Test tablet: set before the first get(). */
    static WifiPort standIn;
    private static WifiDesk one;
    static synchronized WifiDesk get(Context c){if(one==null)one=new WifiDesk(c.getApplicationContext());return one;}

    private static final int FAST_MS=500,SLOW_MS=1000,SCAN_MS=12000,SERVER_MS=6000,ON_MS=15000;
    private final Handler main=new Handler(Looper.getMainLooper()),own;
    private final WifiPort port;
    private final WifiJoin join;
    private final SharedPreferences prefs;
    private final List<Listener> listeners=new CopyOnWriteArrayList<>();
    private final ExecutorService asking=Executors.newCachedThreadPool(r->{Thread t=new Thread(r,"wifi-server");t.setDaemon(true);return t;});
    private volatile boolean busy;
    // Only on our own thread:
    private long scannedAt=-SCAN_MS,askedAt=-SERVER_MS,onAt=-1;
    private String place="",logged="";
    private Boolean server;
    private int question;
    private boolean waiting;
    private final Runnable tick=this::tick;

    private WifiDesk(Context app) {
        HandlerThread t=new HandlerThread("wifi");
        t.start();
        own=new Handler(t.getLooper());
        prefs=app.getSharedPreferences("wifi",Context.MODE_PRIVATE);
        port=standIn!=null?standIn:new WifiAndroid(app,own);
        join=new WifiJoin(port,new WifiJoin.Mark() {
            @Override public String read(){return prefs.getString("back","");}
            @android.annotation.SuppressLint("ApplySharedPref")   // it must be on the disk before the network changes
            @Override public void write(String s){if(!read().equals(s))prefs.edit().putString("back",s).commit();}
        });
        run(()->join.recover(now()));
    }
    private static long now(){return SystemClock.elapsedRealtime();}
    /** The Wi-Fi is being changed: no other button may interfere, and the screen stays on. */
    boolean busy(){return busy;}
    /** While somebody watches there is news once a second. */
    void watch(Listener l){listeners.add(l);own.removeCallbacks(tick);own.post(tick);}
    void leave(Listener l){listeners.remove(l);run(()->{if(join.step==WifiJoin.Step.IDLE)join.news="";});}
    /** password null: the one Android has. saved -1: a new network. */
    void join(String name,int lock,String password,boolean hidden,int saved) {
        busy=true;
        run(()->join.start(name,lock,password,hidden,saved,now()));
    }
    void forget(int saved,String name){run(()->join.forget(saved,name));}
    void stay(){run(join::stay);}
    void back(){run(()->join.back(now()));}
    void turn(boolean on){run(()->{log("TURN "+(on?"ON ":"OFF ")+port.turn(on));join.news="";onAt=on?now():-1;});}
    void scan(){run(()->scannedAt=-SCAN_MS);}

    /** Every command ends in a look. A call Android refuses must not end the app. */
    private void run(Runnable r) {
        own.post(()->{
            try{r.run();}catch(RuntimeException refused){Log.w("HomeGymWifi","REFUSED",refused);}
            tick();
        });
    }
    private void tick() {
        own.removeCallbacks(tick);
        try{once();}catch(RuntimeException refused){Log.w("HomeGymWifi","REFUSED",refused);}
        busy=join.step!=WifiJoin.Step.IDLE;
        if(busy || !listeners.isEmpty())own.postDelayed(tick,busy?FAST_MS:SLOW_MS);
    }
    private void once() {
        long at=now();
        WifiPort.Now n=port.now();
        String here=n.id+n.address;
        if(!here.equals(place)){place=here;server=null;askedAt=-SERVER_MS;question++;waiting=false;}     // an answer over the old network says nothing
        boolean internet=n.joined() && port.internet();
        if(n.joined() && !waiting && at-askedAt>SERVER_MS) {
            int mine=++question;
            waiting=true;askedAt=at;
            asking.execute(()->{
                boolean yes=port.server();
                own.post(()->{if(mine==question){waiting=false;server=yes;}});
            });
        }
        join.tick(internet || Boolean.TRUE.equals(server),at);
        if(n.on)onAt=-1;
        else if(onAt>=0 && at-onAt>ON_MS){onAt=-1;join.news="Android could not turn Wi-Fi on. Try again, or switch the trainer off and on at the wall.";}
        String state=join.step+" "+(join.step==WifiJoin.Step.IDLE && !join.news.isEmpty()?join.good?"GOOD":"FAILED":"");
        if(!state.equals(logged)){logged=state;log("JOIN "+state);}
        boolean idle=join.step==WifiJoin.Step.IDLE;
        if(n.on && idle && !listeners.isEmpty() && at-scannedAt>SCAN_MS){scannedAt=at;port.scan();}      // a scan disturbs a join
        List<WifiList.Row> rows=!n.on || listeners.isEmpty()?Collections.<WifiList.Row>emptyList()
                :WifiList.rows(n,port.seen(),port.saved(),!port.blind().isEmpty());
        Look now=new Look(port.now(),rows,port.blind(),internet,server,join,onAt>=0,at);
        main.post(()->{for(Listener l:listeners)l.wifi(now);});
    }
    /** Never a name or a password. */
    private static void log(String line){Log.i("HomeGymWifi",line);}
}
