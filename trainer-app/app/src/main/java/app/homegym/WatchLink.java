package app.homegym;

import android.content.Context;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** The Home Gym watch and iPhone apps find this trainer here: heart rate and wishes come in,
 *  the workout goes out. One per process and there as long as the app is, not only during a workout: the watch waits for one
 *  to begin. Calls on the main thread; Bluetooth has its own. */
final class WatchLink {
    /** The workout, on the main thread. */
    interface Owner {
        /** false = not now. */
        boolean wish(LiftIntent i);
        void heart(int lifter,long wallMs,int bpm);
        void energy(int lifter,double kcal);       // of the whole workout so far
        void say(String text);                     // on the trainer's screen
    }
    private static final String TAG="HomeGymWatch",JOURNAL="homegym-link.log";
    private static final int CHECK_MS=30000,JOURNAL_MAX=256*1024;
    private static WatchLink one;
    /** The test tablet has no Bluetooth: src/debug puts a stand-in here before the first get(). */
    static WatchRadio standIn;

    static synchronized WatchLink get(Context c){if(one==null)one=new WatchLink(c.getApplicationContext());return one;}

    private final Context app;
    private final Handler main=new Handler(Looper.getMainLooper()),own;
    private final WatchDesk desk=new WatchDesk();
    private final MusicControls music;
    private final WatchHub hub;
    private final WatchRadio radio;
    private final SimpleDateFormat stamp=new SimpleDateFormat("MM-dd HH:mm:ss.SSS",Locale.US);
    private final boolean trainer;
    private Owner owner;
    private WatchPackets.Live sent;
    private volatile WatchCount count=WatchCount.NONE;
    private boolean on;                            // own thread: the radio is open

    private WatchLink(Context app) {
        this.app=app;
        trainer=MotorEndpoint.here(app)!=MotorEndpoint.NONE;
        HandlerThread t=new HandlerThread("watches");
        t.start();
        own=new Handler(t.getLooper());
        radio=standIn!=null?standIn:new WatchBluetooth(app,own,this::journal);
        hub=new WatchHub(new World(),radio);
        music=MusicControls.get(app);
        music.listen(now->publish());
    }

    // ---- main thread

    /** Watches may find us from now on, unless another training app is switched on: only one can answer them. */
    void open(){if(trainer)post(check);}
    void close(){post(()->{own.removeCallbacks(check);shut("closed");});}
    void owner(Owner o){owner=o;desk.cover(false);show(null);}
    void cover(Owner o,boolean hidden){if(owner==o && desk.cover(hidden))publish();}
    void stop(){desk.stop();publish();}
    void assignments(Household household){
        desk.assignments(household==null?WatchAssignments.EMPTY:WatchAssignments.of(household.members));
        publish();
    }
    String wearerName(int slot){return desk.wearerName(slot);}
    /** Only the one who is still the owner. */
    void leave(Owner o){if(owner==o){owner=null;show(null);}}
    /** Every change of the workout, null = none. */
    void show(LiftView v){desk.show(v,SystemClock.elapsedRealtime());publish();}
    private void publish() {
        int cap=MotorLink.here(app).cap();
        WatchPackets.Live now=desk.picture(cap==0?LoadSpec.MAX:cap,music.now(),SystemClock.elapsedRealtime());
        if(now.same(sent))return;                      // fifty pictures a second while weight is on
        sent=now;
        post(()->hub.show(now));
    }
    void cue(Cue c,LiftTurn t) {
        int[] tap=desk.cue(c,t,SystemClock.elapsedRealtime());
        if(tap!=null)post(()->hub.cue(tap[0]==1,tap[1],tap[2]));
    }
    /** How many watches are here. */
    int linked(){return count.watches();}
    WatchCount count(){return count;}
    /** Whose set it is, as a bit; 0 = one person or no workout. */
    int turn(){return sent==null || !sent.open?0:sent.turn;}
    private boolean press(int what) {
        if(!music.now().phone)return false;
        switch(what) {
            case WatchPackets.MUSIC_PLAY:music.play();break;
            case WatchPackets.MUSIC_PAUSE:music.pause();break;
            case WatchPackets.MUSIC_BACK:music.previous();break;
            default:music.next();
        }
        return true;
    }

    // ---- own thread

    /** A fault here must not end the app and the set with it: the watch is an extra. */
    private void post(Runnable r){own.post(()->guarded(r));}
    private void guarded(Runnable r) {
        try{r.run();}
        catch(RuntimeException e){Log.w(TAG,e);journal("HR_BRIDGE_FAULT "+e);}
    }
    private final Runnable check=new Runnable(){@Override public void run() {
        own.removeCallbacks(this);
        own.postDelayed(this,CHECK_MS);
        String why=HouseholdOut.blocker(app);
        if(!why.isEmpty())shut(why);
        else if(!on){on=true;journal("HR_BRIDGE_START pid="+android.os.Process.myPid());radio.open(hub);}
    }};
    private void shut(String why) {
        if(on){on=false;radio.close();}
        if(!count.why.equals(why))hub.gone(why);
    }

    private final class World implements WatchHub.World {
        @Override public long now(){return SystemClock.elapsedRealtime();}
        @Override public void later(Runnable r,long ms){own.postDelayed(r,ms);}
        @Override public void cancel(Runnable r){own.removeCallbacks(r);}
        @Override public void command(WatchPackets.Command c,WatchHub.Answer a) {
            main.post(()->{
                if(!a.begin(desk.generation(),desk.sessionId()))return;
                int status=desk.run(c,owner,WatchLink.this::press,SystemClock.elapsedRealtime());
                post(()->a.send(status));
            });
        }
        @Override public void heart(int wearer,int bpm){long wall=System.currentTimeMillis();main.post(()->desk.heart(wearer,bpm,wall,owner));}
        @Override public void journal(String line){WatchLink.this.journal(line);}
        @Override public void count(WatchCount now){count=now;}
    }

    /** What the link did, for looking into trouble: files/homegym-link.log, the newest 256 to 512 KB. */
    synchronized void journal(String line) {
        Log.i(TAG,line);
        File file=new File(app.getFilesDir(),JOURNAL);
        if(file.length()>JOURNAL_MAX) {
            File old=new File(app.getFilesDir(),JOURNAL+".1");
            if((old.exists() && !old.delete()) || !file.renameTo(old))Log.w(TAG,"journal not turned over");
        }
        try(FileOutputStream out=new FileOutputStream(file,true)) {
            out.write((stamp.format(new Date())+" "+line+"\n").getBytes(StandardCharsets.UTF_8));
        } catch(IOException full){Log.w(TAG,"journal "+full);}
    }
}
