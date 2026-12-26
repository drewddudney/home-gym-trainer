package app.homegym;

import android.annotation.SuppressLint;
import android.content.Context;
import android.os.*;
import android.os.Process;
import android.util.Log;
import app.homegym.LiftState.Phase;
import app.homegym.LiftState.Who;
import org.json.JSONObject;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** The real LiftControl: LoadTurn decides, this class sends, listens, counts and tells.
 *  Threads: calls and callbacks on main; everything that thinks on "motor"; weight-off on its own threads, so it can
 *  never wait behind another message; all other messages in order on "send". One object per process, it survives every
 *  lost connection. */
final class MotorLink implements LiftControl,MotorBinder.Events,GuardClient.Listener {
    private static final String TAG="HomeGymMotor";
    private static final int TICK_MS=75,BEAT_MS=100,PRESS_MS=300,ENGAGE_OLD_MS=500,SEND_MS=100,HELPER_MS=3000,HELPER_START_MS=6000,NOTE_MS=4000,
            SILENT_MS=10000,HOUSE_MS=1000,WAITING=400;
    static final String TILTED="Bar tilt - weight turned off",NO_HELPER="Safety helper does not start. Tap to try again",
            UNUSED="Nothing moved - weight turned off",LET_GO="Held still for 30 seconds - weight turned off";
    private static final String NOT_HERE=LiftSession.NOT_HERE,HELPER="Safety helper restarting",HELPER_OFF="Weight is off. Safety helper restarting",
            NO_TILT="Bar protection not confirmed",OTHER_WAS="Another training app was switched on";

    @SuppressLint("StaticFieldLeak") private static volatile MotorLink one;     // holds the application, not a screen
    /** One per process, made on the main thread. Real motor or emulator, never a pretend one. */
    static synchronized LiftControl here(Context c){return link(c);}
    private static MotorLink link(Context c){if(one==null)one=new MotorLink(c.getApplicationContext());return one;}
    /** Arms, buttons, batteries. The board's news arrive while the link is open. */
    static synchronized ArmState arms(Context c){return link(c).arms;}
    /** Linking and unlinking them. */
    static synchronized Accessories accessories(Context c){return link(c).kit;}
    /** For the crash handler: one weight-off on this very thread. Nothing when this app never held the motor. */
    static void rackNow() {
        MotorLink m=one;
        if(m!=null && m.acts)m.binder.send(MotorMessages.RACK);
    }

    private final Context app;
    private final MotorEndpoint endpoint;
    private final Arming.Level level;
    private final MotorBinder binder;
    private final GuardClient guard;
    private final ArmState arms=new ArmState();
    private final Accessories kit=new Accessories();
    private final Handler main=new Handler(Looper.getMainLooper()),send;
    final Handler motor;                                    // LiftBench (debug) lets it hang or crash
    private final Racker racker=new Racker();

    // main thread
    private boolean open;
    private Engage press;                                  // main thread: includes a press still in the motor queue
    private volatile Listener listener;

    // motor thread
    private final LoadTurn turn;
    private final Feature tilt=new Feature(1,MotorMessages.tilt(true),MotorMessages.tilt(false)),
            timed=new Feature(6,null,MotorMessages.TIMED_OFF_DISABLED);
    private volatile boolean acts;                          // this app may move the weight: level, and no other app
    private volatile String household="";
    private volatile int limit=LoadSpec.MIN;
    private boolean running,closing,ready;                  // ready: features and rest settings sent on this connection
    private boolean armed;                                  // the helper was armed once since open()
    private boolean tripped;                                // the helper ended its session and waits for a new one
    private boolean gaveUp;                                 // another app came in between: the next setting needs a tap
    private volatile boolean theirs;                        // that app has sent a setting of its own
    private boolean leaving;                                // told the board side about that app: rack, 5 lb, let go
    private long closeMs,helperMs,neutralMs,houseMs,refreshMs,heardMs;
    private int status=-1;
    private Wish pending;                                   // waits for the helper
    private String shut="";                                 // why the setting of the last turn is not loaded at all, 5 lb is held instead
    private RepRules rules=RepRules.REST;                   // of the turn that is loaded or being loaded
    private Count set,next;
    private long told=-1,toldSpec;                          // what the guard was told last
    private Who changedBy=Who.NOBODY,askedOn,askedOff;
    private long changedMs,askedOnMs,askedOffMs;
    private boolean wasRacked=true;
    private String note="";
    private long noteMs;
    private LiftState.Phase logged;
    private MotorSample watched;                            // newest reading when we only watch
    private volatile MotorSample latest;                    // for the send thread
    private Engage engage;                                 // motor thread: the press that reached LoadTurn
    private volatile int settings;                          // a newer setting makes older ones in the queue void

    private final AtomicInteger waiting=new AtomicInteger();
    private final ConcurrentLinkedQueue<Runnable> news=new ConcurrentLinkedQueue<>();
    private final AtomicBoolean posted=new AtomicBoolean();
    private volatile LiftState state=new LiftState(Phase.CLOSED,0,null,Who.NOBODY,true,true,false,false,"","",null,5,0,0,0);

    private static final class Wish {
        final int token,already;final LoadSpec spec;final RepRules rules;final long ms;
        Wish(int token,LoadSpec spec,RepRules rules,int already,long ms){this.token=token;this.spec=spec;this.rules=rules;this.already=already;this.ms=ms;}
    }
    /** Counting for one token. A new counter for every stretch; the number of reps goes on. */
    private static final class Count {
        final int token;final RepRules rules;
        int reps;boolean began;RepCounter counter;
        Count(Wish w){token=w.token;rules=w.rules;reps=w.already;}
    }
    /** One weight-on on its way through the send thread. Whoever comes first decides: sender or canceller. */
    static final class Engage {
        final long ms;final AtomicBoolean taken=new AtomicBoolean();
        Engage(long ms){this.ms=ms;}
        boolean fresh(MotorSample at,long now,boolean bar,Feature tilt) {
            return (!bar || tilt.confirmed()) && now-ms<=ENGAGE_OLD_MS && at!=null && at.racked && !at.cartUnlocked && at.age(now)<=SEND_MS;
        }
        boolean cancel(){return taken.compareAndSet(false,true);}
        LoadTurn.Do begin(LoadTurn turn,int token,LoadSpec shown,long now) {
            return !taken.get() && shown==turn.proven()?turn.on(token,now):LoadTurn.Do.NOTHING;
        }
    }

    static boolean current(int mine,int settings,MotorSample at,long queued,long now) {
        return mine==settings && at!=null && at.racked && at.age(now)<=SEND_MS && now-queued<=ENGAGE_OLD_MS;
    }

    private MotorLink(Context app) {
        this.app=app;
        endpoint=MotorEndpoint.here(app);level=endpoint.level();
        binder=new MotorBinder(app,endpoint,app.getPackageName(),this);
        guard=new GuardClient(app,this);
        turn=new LoadTurn(LoadSpec.MIN);
        HandlerThread m=new HandlerThread("motor",Process.THREAD_PRIORITY_URGENT_DISPLAY),s=new HandlerThread("send",Process.THREAD_PRIORITY_DISPLAY);
        m.start();s.start();
        motor=new Handler(m.getLooper());send=new Handler(s.getLooper());
    }
    private static long now(){return SystemClock.elapsedRealtime();}

    // ------------------------------------------------------------------ calls, main thread

    @Override public void open(Listener l) {
        listener=l;
        if(!open) {
            open=true;
            main.removeCallbacks(beat);main.post(beat);
            send.post(()->{
                look();                                     // may read files: not on main, not on motor
                String at=app.getSharedPreferences("setup",Context.MODE_PRIVATE).getString("armPositions","");
                motor.post(()->{arms.remember(at);begin();});
            });
        }
        tell();
    }
    @Override public void close() {
        if(!open)return;
        open=false;
        neutral();                                          // the weight does not wait for the rest
        send.post(()->motor.post(()->{                      // behind a begin() that is still on its way
            if(!running || open)return;
            closing=true;closeMs=now();
            advance(now());done();
        }));
    }
    @Override public void prepare(int token,LoadSpec spec,RepRules rules,int repsAlready) {
        if(token<=0 || spec==null || rules==null || repsAlready<0)throw new IllegalArgumentException("Turn");
        if(!open)return;
        cancelPress();
        limit=endpoint.cap(app);                            // the owner may have changed it a moment ago
        long at=now();
        motor.post(()->{pending=new Wish(token,spec,rules,repsAlready,at);advance(now());done();});
    }
    @Override public void on(int token,Who who,LoadSpec shown) {
        if(press!=null && !press.taken.get())return;
        Engage e=press=new Engage(now());
        motor.post(()->{
            long now=now();
            if(now-e.ms>PRESS_MS || pending!=null || turn.phase()!=Phase.READY || !blocked(now).isEmpty()){e.cancel();return;}
            LoadTurn.Do d=e.begin(turn,token,shown,now);
            if(d!=LoadTurn.Do.ENGAGE){e.cancel();return;}
            engage=e;
            askedOn=who;askedOnMs=now;
            obey(d);done();
        });
    }
    private void cancelPress() {
        Engage e=press;
        if(e!=null && e.cancel())motor.post(()->{if(e==engage)obey(turn.engageLeft(false,now()));});
    }
    @Override public void off(Who who) {
        long at=now();
        cancelPress();
        if(acts)racker.fire();                              // from here, so that it does not even wait for the motor thread
        motor.post(()->{
            askedOff=who;askedOffMs=at;
            LoadTurn.Do d=turn.off(now());
            if(d!=LoadTurn.Do.RACK || now()-at>50)obey(d);else{settings++;tellGuard();}      // it is on its way; the same as in obey()
            done();
        });
    }
    @Override public void tapped(){motor.post(()->{obey(turn.tapped(now()));done();});}
    @Override public void neutral(){cancelPress();motor.post(()->{pending=null;shut="";leave();obey(turn.neutral(now()));done();});}
    @Override public LiftState state(){return state;}
    @Override public int cap(){return level==Arming.Level.FULL && household.isEmpty()?endpoint.cap(app):0;}

    private final Runnable beat=new Runnable() {
        @Override public void run() {
            if(state.phase==Phase.CLOSED && !open)return;
            if(acts)guard.beatUi();
            main.postDelayed(this,BEAT_MS);
        }
    };

    // ------------------------------------------------------------------ connection, motor thread

    private void begin() {
        if(!open)return;
        closing=false;
        if(running)return;
        running=true;
        heardMs=now();status=-1;note="";set=next=null;watched=latest=null;
        changedBy=askedOn=askedOff=Who.NOBODY;wasRacked=true;
        claim();
        binder.open();
        motor.removeCallbacks(tick);motor.post(tick);
    }
    /** From here on this app moves the weight, unless it may only read or another app is switched on. */
    private void claim() {
        acts=level!=Arming.Level.WATCH && household.isEmpty();
        if(!acts)return;
        armed=ready=tripped=theirs=leaving=false;told=-1;
        turn.open();
        if(gaveUp){gaveUp=false;turn.hold(OTHER_WAS);}
        guard.open();
        helperMs=now();
        if(status==1)obey(turn.link(1,now()));
    }
    /** The other app gets the board: weight off, 5 lb if it has not loaded anything itself, and from here on silence. */
    private void letGo() {
        Log.i(TAG,"let go, "+(five()?"5 lb loaded":theirs?"the other app has loaded its own":"5 lb not confirmed"));
        acts=false;gaveUp=true;
        settings++;                                         // what still waits in the send thread is void
        turn.close();guard.close();
        set=next=null;pending=null;
    }
    private void shut() {
        gaveUp=false;
        running=closing=false;pending=null;set=next=null;
        boolean had=acts;
        acts=false;
        turn.close();
        if(had)guard.close();
        binder.close();
        motor.removeCallbacks(tick);
    }
    @Override public void up(){motor.post(()->{ready=false;heardMs=now();done();});}
    @Override public void down(){motor.post(()->{Log.i(TAG,"service gone");linked(0);});}
    @Override public void status(int s,long ms){motor.post(()->linked(s));}
    private void linked(int s) {
        if(!running)return;
        if(s!=status)Log.i(TAG,"link "+s);
        status=s;
        if(s!=1)ready=false;
        if(acts)obey(turn.link(s,now()));
        else if(s==1)for(int c=3;c<=6;c++)send(MotorMessages.info(c));
        done();
    }
    /** Other apps switched on, and the owner's limit: asks Android and files, so on the send thread. */
    private void look() {
        limit=endpoint.cap(app);
        ModeLock.read(app);
        house(HouseholdOut.blocker(app));
    }
    /** From here on nothing but weight-off and one last 5 lb goes out while another app is on. Send thread, or the guard was faster. */
    private void house(String other) {
        if(other.equals(household))return;
        household=other;
        motor.post(()->{
            if(!running)return;
            if(household.isEmpty() && !acts)claim();
            advance(now());done();
        });
    }

    // ------------------------------------------------------------------ guard, any thread

    @Override public void armed(){motor.post(()->{armed=true;Log.i(TAG,"guard armed");advance(now());done();});}
    @Override public void lost(String why) {
        if(why.equals(HouseholdOut.ON))house(why);
        motor.post(()->{Log.w(TAG,"guard lost: "+why);done();});
    }
    @Override public void tripped(String reason) {
        if(reason.equals(HouseholdOut.ON))house(reason);
        motor.post(()->{
            Log.w(TAG,"guard tripped: "+reason);
            if(!acts)return;
            armed=false;tripped=true;
            Phase p=turn.phase();
            // Both saw the same thing, and this end knows better what comes next.
            if(p==Phase.LOST || p==Phase.FAULT)obey(turn.off(now()));
            else {
                // After a hang everything comes at once, and the reading without weight may be here before the word of the guard.
                if(wasRacked && changedBy==Who.UNKNOWN && now()-changedMs<500)changedBy=Who.GUARD;
                else {askedOff=Who.GUARD;askedOffMs=now();}
                if(set!=null && set.began)finish(SetResult.End.GUARD);
                obey(turn.fault(reason+". Tap to continue",false,now()));
            }
            done();
        });
    }
    /** Before every message that depends on it: false first, true only when proven. */
    private void tellGuard() {
        if(!acts)return;
        LoadSpec s=turn.allowed();
        boolean ok=s!=null;
        if(!ok)s=LoadSpec.NEUTRAL;
        long now=((long)turn.token()<<1)|(ok?1:0);
        if(now==told && s.packed()==toldSpec)return;
        told=now;toldSpec=s.packed();
        guard.allow(turn.token(),s,ok);
    }

    // ------------------------------------------------------------------ what the board says

    @Override public void message(String json,long receivedMs) {
        // Only a motor thread that hangs lets them pile up. The guard acts then; old readings are worthless anyway.
        if(waiting.incrementAndGet()>WAITING){waiting.decrementAndGet();return;}
        motor.post(()->{
            waiting.decrementAndGet();
            if(!running)return;
            try{heard(new JSONObject(json),receivedMs);}
            catch(org.json.JSONException damaged){Log.w(TAG,"unreadable message");}
            done();
        });
    }
    private void heard(JSONObject e,long ms) throws org.json.JSONException {
        int type=e.getInt("msgtype");
        long now=now();
        JSONObject b=e.optJSONObject("body");
        heardMs=ms;
        kit.message(e,ms);
        switch(type) {
            case 4132:reading(MotorSample.parse(e,ms),now);break;
            case 4131:
                if(!acts || b==null)break;
                if(!household.isEmpty() && !turn.expects(b)) {
                    theirs=true;
                    if(turn.offProven()){letGo();break;}    // not one more message, not even a weight-off
                }
                obey(turn.echo(b,now));break;
            case 4137:
                if(!acts || b==null || b.optInt("location",2)!=2)break;
                Log.w(TAG,"board error "+b.optInt("error_number"));
                obey(turn.fault(error(b.optInt("error_number")),b.optBoolean("is_fatal"),now));break;
            case 4135:
                int s=b==null?0:b.optInt("connection_status");
                if(acts && (s==3 || s==4))obey(turn.fault(error(b.optInt("error_number")),s==4 || b.optBoolean("is_fatal"),now));
                break;
            case 4140:
                if(b==null)break;
                int f=b.optInt("feature_type"),is=b.optInt("feature_status",-1);
                if(f==1 && is==2 && tilt.want && bailed(now))say(TILTED);
                if(f==1)tilt.heard(is,now);else if(f==6)timed.heard(is,now);
                break;
            case 8195:
                arms.message(e,ms);
                // The board acts first and tells afterwards: 16 ms later on average.
                if(changedBy==Who.UNKNOWN && now-changedMs<500)changedBy=who(now);
                if(acts && b!=null && b.optInt("button_event")==1)obey(turn.button(now));
                break;
            case 4113:case 4128:case 4129:case 4133:
                String was=arms.positions();
                arms.message(e,ms);
                String is2=arms.positions();
                if(!is2.equals(was))send.post(()->app.getSharedPreferences("setup",Context.MODE_PRIVATE).edit().putString("armPositions",is2).apply());
                break;
            case 8192:case 8199:arms.message(e,ms);break;
            default:
        }
    }
    static String error(int n) {
        switch(n) {
            case 4:return "Cable tension lost";
            case 5:return "Too much motor current";
            case 8:case 9:case 10:case 11:return "Trainer too hot. Let it cool down";
            case 19:return "Left cable problem";
            case 20:return "Right cable problem";
            case 0:return LoadTurn.ERROR;                   // the status message has none
            default:return LoadTurn.ERROR+" "+n;
        }
    }
    /** The board repeats "tripped" when it is asked, long after the bar was tilted. */
    private boolean bailed(long now){return !wasRacked && tilt.status!=2 || wasRacked && now-changedMs<1000;}
    private void reading(MotorSample s,long now) {
        if(!acts){watched=s;arms.cart(s.cartUnlocked);return;}
        String blocked=!s.racked && turn.phase()==Phase.READY?blocked(now):"";
        LoadTurn.Do d=turn.sample(s,now,blocked);
        if(turn.last()!=s)return;                           // repeated or late: nobody may use it
        latest=s;
        arms.cart(s.cartUnlocked);
        if(s.racked!=wasRacked) {
            wasRacked=s.racked;changedMs=now;
            if(!s.racked && askedOn!=Who.NOBODY && now-askedOnMs<LoadTurn.ENGAGE_MS+PRESS_MS)changedBy=askedOn;
            else if(s.racked && askedOff!=Who.NOBODY && now-askedOffMs<2000)changedBy=askedOff;
            else changedBy=who(now);
            askedOn=Who.NOBODY;
            if(s.racked || !turn.busy())askedOff=Who.NOBODY;
            Log.i(TAG,(s.racked?"weight off by ":"weight on by ")+changedBy);
        }
        obey(d);
        count(s,now);
    }
    private Who who(long now) {
        long handle=arms.lastButtonMs(false),bar=arms.lastButtonMs(true),newest=Math.max(handle,bar);
        return newest==0 || now-newest>1000?Who.UNKNOWN:bar>handle?Who.BAR:Who.HANDLE;
    }

    // ------------------------------------------------------------------ counting

    private void count(MotorSample s,long now) {
        if(set==null)return;
        Phase p=turn.phase();
        boolean mine=(p==Phase.READY || p==Phase.ON) && turn.token()==set.token;
        if(!mine && !set.began)return;
        if(!set.began && turn.racking() && !s.racked)return;       // the stretch is over, and the weight is still on its way off
        if(set.counter==null)set.counter=new RepCounter(set.rules,turn.proven(),set.reps);
        RepCounter.Step step=set.counter.sample(s,WorkoutClock.now()-(now-s.receivedMs));
        if(step==RepCounter.Step.BEGAN)set.began=true;
        reps();
        if(step==RepCounter.Step.OVER_RACKED)finish(SetResult.End.WEIGHT_OFF);
        else if(step==RepCounter.Step.OVER_DOCKED) {
            finish(SetResult.End.DOCKED);
            askedOff=Who.DOCK;askedOffMs=now;
            obey(turn.off(now));
        } else if(step==RepCounter.Step.OVER_STILL || step==RepCounter.Step.OVER_LET_GO || step==RepCounter.Step.PARKED) {
            if(step!=RepCounter.Step.PARKED)finish(SetResult.End.WEIGHT_OFF);
            else set.counter=null;                          // no stretch has begun, so there is none to tell of
            askedOff=Who.APP;askedOffMs=now;
            say(step==RepCounter.Step.OVER_LET_GO?LET_GO:UNUSED);
            obey(turn.off(now));
        }
    }
    private void reps() {
        List<RepResult> done=set.counter.take();
        Listener l=listener;int token=set.token;
        for(RepResult r:done)news.add(()->{if(l!=null)l.rep(token,r);});
    }
    /** Closes the stretch. The same turn may go on with a new one. */
    private void finish(SetResult.End why) {
        SetResult r=set.counter.end(why,WorkoutClock.now());
        reps();
        Listener l=listener;int token=set.token;
        news.add(()->{if(l!=null)l.stretch(token,r);});
        send(MotorMessages.END_SET);
        set.reps=set.counter.reps();set.counter=null;set.began=false;
        if(next!=null){set=next==GONE?null:next;next=null;}
    }
    private static final Count GONE=new Count(new Wish(0,null,null,0,0));
    /** This turn is over for the board. What is still being counted ends when the weight is off. */
    private void leave(){if(set!=null && set.began)next=GONE;else set=null;}

    // ------------------------------------------------------------------ going forward, motor thread

    private final Runnable tick=new Runnable() {
        @Override public void run() {
            if(!running)return;
            long now=now();
            if(acts)obey(turn.tick(now));
            if(now-houseMs>=HOUSE_MS){houseMs=now;send.post(MotorLink.this::look);}
            // The service says connected but is silent: register again after 10 s.
            if(status==1 && now-heardMs>SILENT_MS && now-refreshMs>SILENT_MS){refreshMs=now;binder.refresh();}
            advance(now);
            linking(now);
            if(running && acts)guard.beatWork(turn.last()==null?0:turn.last().receivedMs);
            done();
            if(running)motor.postDelayed(this,TICK_MS);
        }
    };
    /** Everything that waits for something else. */
    private void advance(long now) {
        if(!running)return;
        if(!acts){if(closing)shut();return;}
        if(!household.isEmpty()) {                           // only here, or a tick in between lets go with the weight of the set loaded
            pending=null;
            if(!leaving){leaving=true;if(!five())obey(turn.fault(household,false,now));}
            // Not by the clock: a 5 lb that was held back would be missing.
            if(five() || turn.offProven() && theirs || turn.unconfirmed()){letGo();return;}
        }
        Phase p=turn.phase();
        boolean neutral=p==Phase.NEUTRAL;
        if(!ready && tilt.setup(p,rules.bar)) {
            ready=true;
            if(neutral)send(MotorMessages.reps(RepRules.REST));
            timed.ask(false,true);
            for(int c=3;c<=6;c++)send(MotorMessages.info(c));
        }
        if(ready) {
            MotorMessages.Message m=tilt.due(now);
            if(m!=null)send(m);
            m=timed.due(now);
            if(m!=null)send(m);
        }
        if(!neutral || neutralMs==0)neutralMs=neutral?now:0;
        boolean helped=guard.ready();
        if(helped)helperMs=now;
        MotorSample s=turn.last();
        // Nobody would notice if this app died now.
        if(!helped && now-helperMs>HELPER_MS && s!=null && !s.racked && !turn.busy()) {
            askedOff=Who.APP;askedOffMs=now;
            say(HELPER_OFF);
            obey(turn.off(now));
        }
        if(tripped && turn.offProven()){tripped=false;helperMs=now;guard.open();}      // once: it starts a new session
        if(p==Phase.LOST || p==Phase.FAULT)pending=null;     // after trouble only what follows a tap is loaded
        if(pending!=null)take(pending,helped,now);
        if(set!=null && set.began && (p==Phase.LOST || s==null || now-s.receivedMs>LoadTurn.FRESH_MS))finish(SetResult.End.LOST);
        if(closing) {
            if(p==Phase.FAULT)obey(turn.tapped(now));        // whoever leaves needs no other tap
            // Never leave weight behind. Without a service there is nothing to wait for if it was off.
            boolean quiet=now-closeMs>HELPER_MS && !turn.maybeOn();
            if(turn.offProven() && turn.phase()==Phase.NEUTRAL || quiet && !turn.busy() || quiet && !binder.up())shut();
        }
    }
    /** The board holds 5 lb, and weight is off. */
    private boolean five(){return turn.offProven() && turn.proven()!=null && turn.proven().neutral();}
    private void take(Wish w,boolean helped,long now) {
        Phase p=turn.phase();
        if(level!=Arming.Level.FULL){pending=null;obey(turn.fault(NOT_HERE,false,now));return;}
        if(p==Phase.CONNECTING)return;
        shut=!ModeLock.allows(w.spec,endpoint==MotorEndpoint.SIMULATOR)?ModeLock.SHUT:w.spec.isSpring() && w.spec.peak()>limit?ModeLock.OVER:"";
        if(!shut.isEmpty()){pending=null;leave();obey(turn.neutral(now));return;}
        if(!helped) {
            if(now-Math.max(w.ms,neutralMs)>HELPER_START_MS && turn.offProven()){pending=null;obey(turn.fault(NO_HELPER,false,now));}
            else if(turn.token()!=0){leave();obey(turn.neutral(now));}    // the screen shows something else already. 5 lb needs no helper
            return;
        }
        pending=null;
        turn.cap(limit);
        LoadTurn.Do d=turn.prepare(w.token,w.spec,now);
        if(turn.token()!=w.token || turn.phase()==Phase.FAULT){obey(d);return;}   // refused
        Count mine=new Count(w);
        if(set!=null && set.began)next=mine;else set=mine;
        rules=w.rules;
        obey(d);
    }
    private void obey(LoadTurn.Do d) {
        tellGuard();
        long now=now();
        switch(d) {
            case RACK: {
                settings++;                                 // one that still waits was meant for before: it comes back as unsent()
                Engage e=engage;
                if(e!=null && e.cancel())turn.engageLeft(false,now);
                if(askedOff==Who.NOBODY || now-askedOffMs>2000){askedOff=Who.APP;askedOffMs=now;}
                racker.fire();
                break;
            }
            case SEND_SETTING: {
                int mine=++settings,which=turn.sending();
                boolean rest=turn.token()==0;
                if(!rest) {
                    send(MotorMessages.reps(rules));
                    tilt.ask(rules.bar,!ready);
                    MotorMessages.Message t=tilt.due(now);
                    if(t!=null)send(t);
                }
                boolean five=turn.want().neutral();
                MotorMessages.Message m=MotorMessages.profile(turn.want());
                send.post(()->{
                    // A setting that had to wait may be out of date, or somebody pressed the handle meanwhile.
                    MotorSample at=latest;
                    if(!household.isEmpty() && (!five || theirs) || !current(mine,settings,at,now,now()))
                        motor.post(()->{if(acts){turn.unsent(which);done();}});
                    else {
                        motor.post(()->turn.dispatch(which));
                        binder.send(m);                     // it may hang in there: a try counts from here on
                        motor.post(()->{if(acts)turn.gone(which);});
                    }
                });
                if(rest && ready)send(MotorMessages.reps(RepRules.REST));
                break;
            }
            case ENGAGE: {
                Engage e=engage;boolean bar=rules.bar;
                send.post(()->{
                    MotorSample at=latest;
                    boolean go=household.isEmpty() && e.fresh(at,now(),bar,tilt) && arms.blocked().isEmpty() && guard.ready();
                    if(!e.cancel())return;                  // taken back in time
                    if(go)binder.send(MotorMessages.ENGAGE);
                    motor.post(()->{if(acts){obey(turn.engageLeft(go,now()));done();}});
                });
                break;
            }
            default:
        }
    }
    private void send(MotorMessages.Message m){send.post(()->{if(household.isEmpty() || m.info())binder.send(m);});}
    /** Messages about the accessories, one per tick. They never go out with weight on: asked here and again when they leave. */
    private void linking(long now) {
        MotorSample s=acts?turn.last():watched;
        boolean up=running && status==1 && s!=null && now-s.receivedMs<=LoadTurn.FRESH_MS,off=up && acts && turn.offProven() && s.racked;
        MotorMessages.Message m=kit.due(kitBlocked(up,off),up,off,now);
        if(m==null)return;
        if(m.info()){send(m);return;}
        send.post(()->{
            MotorSample at=latest;
            if(!(acts && household.isEmpty() && at!=null && at.racked && at.age(now())<=SEND_MS && binder.send(m)))kit.unsent(m);
        });
    }
    private String kitBlocked(boolean up,boolean off) {
        if(level==Arming.Level.WATCH)return "The app only reads the trainer so far";
        if(!household.isEmpty())return household;
        if(!up || !acts)return "No connection to the trainer";
        Phase p=turn.phase();
        if(p==Phase.ON || !turn.last().racked)return "Turn the weight off first";
        if(pending!=null || p==Phase.SETTING || p==Phase.READY)return "A set is loaded. Pause the workout first";
        if(p==Phase.FAULT)return "The trainer reports a problem: "+turn.problem();
        return p==Phase.NEUTRAL && off?"":"Waiting until the weight is proven off";
    }

    // ------------------------------------------------------------------ telling, motor thread

    private void say(String text){note=text;noteMs=now();}
    /** Why the dial must stay shut although the turn is ready, or "". */
    private String blocked(long now) {
        if(level!=Arming.Level.FULL)return NOT_HERE;
        if(!household.isEmpty())return household;
        if((turn.phase()==Phase.READY || pending!=null) && !guard.ready())return HELPER;
        if(turn.late(now))return LoadTurn.READING_LATE;
        if(turn.phase()!=Phase.READY)return turn.phase()==Phase.NEUTRAL?shut:"";
        if(status!=1 || turn.last()==null || now-turn.last().receivedMs>LoadTurn.FRESH_MS)return LoadTurn.READING_LOST;
        if(turn.proven().peak()>limit)return LoadTurn.TOO_HEAVY;
        String arm=arms.blocked();
        if(!arm.isEmpty())return arm;
        if(rules.bar && !tilt.confirmed())return NO_TILT;
        return "";
    }
    /** At the end of everything that happens on the motor thread: one new state for the listener. */
    private void done() {
        long now=now();
        tellGuard();
        String news=turn.note();
        if(!news.isEmpty())say(news);
        if(!note.isEmpty() && now-noteMs>NOTE_MS)note="";
        Phase p=turn.phase();
        String problem=turn.problem();
        if(running && !acts) {
            // Read only, or another app has the trainer. Nothing is loaded by us, so nothing is ready.
            p=Phase.CONNECTING;
            if(!household.isEmpty() || pending!=null){p=Phase.FAULT;problem=household.isEmpty()?NOT_HERE:household;}
        } else if(running && !armed && (p==Phase.NEUTRAL || p==Phase.SETTING))p=Phase.CONNECTING;
        else if(pending!=null && (p==Phase.NEUTRAL || p==Phase.READY || p==Phase.ON))p=Phase.SETTING;    // never the new turn with the old setting
        MotorSample s=acts?turn.last():watched;
        LoadSpec spec=acts && pending==null?turn.proven():null;
        String blocked=running?blocked(now):"";
        RepCounter c=set==null?null:set.counter;
        boolean racked=s==null || s.racked;
        LiftState now1=new LiftState(p,pending!=null?pending.token:turn.token(),spec,changedBy,racked,s==null || s.docked,running && acts && guard.ready(),
                p==Phase.READY && racked && !turn.busy() && turn.rested(now) && blocked.isEmpty(),blocked,problem,s,
                p==Phase.ON && c!=null?c.shown():spec!=null?spec.base/10.0:s==null?5:s.base,
                c!=null?c.reps():set==null?0:set.reps,c==null?0:c.range(),c==null?0:c.power(),note);
        state=now1;
        if(p!=logged){logged=p;Log.i(TAG,"phase "+p+(now1.token>0?" turn "+now1.token:"")+(problem.isEmpty()?"":" "+problem));}
        tell();
    }
    private void tell(){if(posted.compareAndSet(false,true))main.post(deliver);}
    /** What happened before a state is told before it. */
    private final Runnable deliver=()->{
        posted.set(false);
        LiftState s=state;
        for(Runnable r;(r=news.poll())!=null;)r.run();
        Listener l=listener;
        if(l!=null)l.lift(s);
    };

    // ------------------------------------------------------------------ weight off

    /** Sends weight-off and nothing else. A thread that hangs in the service for half a second gets company, up to four. */
    private final class Racker implements Runnable {
        private boolean wanted;
        private int threads;
        private long since;                                 // the newest thread is sending since then, 0 = it is free
        synchronized void fire() {
            wanted=true;
            notify();
            if(threads==0 || (since>0 && now()-since>500 && threads<4)) {
                threads++;since=0;
                new Thread(this,"rack").start();
            }
        }
        @Override public void run() {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY);
            for(;;) {
                synchronized(this) {
                    while(!wanted){since=0;try{wait();}catch(InterruptedException again){}}
                    wanted=false;since=now();
                }
                binder.send(MotorMessages.RACK);
            }
        }
    }

    // ------------------------------------------------------------------ board features

    /** One switch in the board. Sent again after 2, 4, 8 s until the board answers with the state that was asked for. */
    static final class Feature {
        private final int type;
        private final MotorMessages.Message on,off;
        private boolean want,asked;
        volatile int status=-1;
        private int tries;
        private long sentMs,checkMs;
        private boolean again,twice;                        // tripped: switched on once more, in case the board does not do that itself
        Feature(int type,MotorMessages.Message on,MotorMessages.Message off){this.type=type;this.on=on;this.off=off;}
        /** A first turn can replace the five pounds between ticks. Start retries then too. */
        boolean setup(Phase phase,boolean bar) {
            if(phase!=Phase.NEUTRAL && phase!=Phase.READY)return false;
            if(phase==Phase.NEUTRAL)ask(false,true);
            else ask(bar,false);
            return true;
        }
        /** again: the board may have forgotten it. */
        void ask(boolean on,boolean again) {
            if(asked && !again && want==on)return;
            want=on;asked=true;status=-1;tries=0;
        }
        /** 0 disabled, 1 enabled, 2 tripped, 3 error, 4 not available, 5 armed, 6 disarmed */
        boolean confirmed(){return asked && (want?status==1 || status==5 || status==2 && !again:status==0 || status==4 || status==6);}
        void heard(int status,long now) {
            again=status==2 && !twice;
            if(status==2)twice=true;else if(status==1 || status==5)twice=false;
            this.status=status;checkMs=now;
        }
        MotorMessages.Message due(long now) {
            if(!asked)return null;
            if(again && want){again=false;status=-1;tries=0;}
            if(confirmed()) {
                if(now-checkMs<60000)return null;
                checkMs=now;                                // once a minute
                return MotorMessages.feature(type);
            }
            if(tries>0 && now-sentMs<Math.min(8000,1000L<<tries))return null;
            tries=Math.min(tries+1,10);sentMs=now;
            return want?on:off;
        }
    }
}
