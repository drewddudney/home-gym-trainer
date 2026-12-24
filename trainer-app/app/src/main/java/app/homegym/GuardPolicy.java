package app.homegym;

/** Decides when the guard takes the weight off, and when it is proven off. Pure: no Android, no clock of its own, one
 *  thread. GuardService feeds it and does what it says. It only ever asks for weight-off. All times elapsedRealtime. */
final class GuardPolicy {
    /** The text is for the lifter. */
    enum Why {
        NONE(""),
        APP_GONE("Weight was turned off because the app stopped"),
        APP_ASKED("Weight was turned off because the app had a problem"),
        APP_STUCK("Weight was turned off because the app did not answer"),
        SCREEN_STUCK("Weight was turned off because the screen did not answer"),
        NOT_READY("Weight came on before it was ready"),
        TOO_HEAVY("The weight was not the one on the screen"),
        READING("Reading lost"),
        LINK("Trainer connection lost"),
        ERROR("Trainer error"),
        FOREIGN("Another app changed the weight"),
        DARK("Weight was turned off because the screen went off"),
        ENDING("The trainer is switching off"),
        HOUSEHOLD(HouseholdOut.ON),
        NO_SESSION("Weight was on without the app"),
        LEFT_ON("The app stopped with weight on");
        final String text;
        Why(String text){this.text=text;}
    }
    static final int WORK_MS=600,UI_MS=1500,READING_MS=500,ALLOW_MS=300,HEAVY_MS=1000,OWN_ECHO_MS=500;
    static final int LATE_MS=500,GRACE_MS=150;              // our own tick was late: the app gets a moment to beat again
    static final int RETURN_MS=1000,ACK_MS=3000,ALARM_MS=2000,QUIET_MS=10000,GAP_MS=300,PROOF_MS=200,PROOF_READINGS=5;
    static final int WAKE_MS=3000;                          // after sleep the app and the readings need a moment
    private static final long NEVER=-100000;

    // the trainer
    private final LoadTurn.Clock clock=new LoadTurn.Clock();
    private boolean zero,dark,slept,ending;
    private long wakeUntil=NEVER;
    private int link=-1;
    private MotorSample last;
    private int seen,run;                                   // readings without a gap; racked ones in a row
    private long runMs,runBoard,provenMs;
    private boolean off;                                    // weight-off is proven, and nothing was seen since that speaks against it

    // the app
    private long session,tripped,goneMs,tripMs;
    private boolean armed,closing,known,alive,asked,acked=true,gone,wasOn;
    private Why why=Why.NONE,cause=Why.NONE,latched;        // of the last trip; of the last weight-off, also without a session
    private boolean allow;
    private long base=LoadSpec.MIN,spec=-1,token,ui,work,changes=-1,changedMs;
    private long notAllowed,heavy;                          // since when, 0 = it is not

    // weight-off
    private boolean unproven,thisBoot;                      // the marker on disk says weight may have been left on
    private long waitUntil,tickMs=NEVER,graceUntil,closeMs;
    private boolean racking,own,again;                      // own: the weight was ours when it began
    private long since,sentMs;
    private int sends;

    /** marker: a session was not closed. thisBoot: the marker is from this start of the tablet. */
    void start(boolean marker,boolean thisBoot,boolean appAlive,boolean zero,long now) {
        this.zero=zero;unproven=marker;this.thisBoot=thisBoot;
        waitUntil=marker && appAlive?now+RETURN_MS:now;
        // App and guard died together: Android drops the app's page then, so the guard opens it, as after the app's death alone.
        if(marker && thisBoot && !appAlive && zero){gone=true;goneMs=now;}
    }

    // ------------------------------------------------------------------ the trainer

    void zero(boolean ok){zero=ok;}
    void dark(boolean dark){this.dark=dark;}
    void ending(){ending=true;}
    /** A new connection to the service: whatever was sent before may be lost. */
    void connected(){again=true;}
    /** 1 connected, anything else not. 0 too when the service is gone. */
    void link(int status) {
        if(status==link)return;
        link=status;
        if(status==1){clock.reset();again=true;seen=run=0;off=false;}
    }
    void sample(MotorSample s) {
        if(!clock.fresh(s))return;
        last=s;seen++;
        if(!s.racked){run=0;off=false;return;}
        if(racking && s.receivedMs<sentMs)return;
        if(run++==0){runMs=s.receivedMs;runBoard=s.boardMs;}
        if(run>=PROOF_READINGS && s.receivedMs-runMs>=PROOF_MS && s.boardMs-runBoard>=PROOF_MS){off=true;provenMs=s.receivedMs;}
    }
    /** 4131, what the board holds: LoadSpec.packed(). While a proven setting is standing nobody of ours sends one, but the board repeats it
     *  every 60 s by itself. Any other setting is not ours. */
    void echo(long holds,long now){if(armed && allow && holds!=spec && now-changedMs>OWN_ECHO_MS)latched=Why.FOREIGN;}
    /** 4137, or status 3 or 4. */
    void error(){if(armed)latched=Why.ERROR;}

    // ------------------------------------------------------------------ the app

    /** known: the marker on disk belongs to this session, so the guard itself was restarted. */
    void open(long session,boolean known,long now) {
        if(session==this.session || session==tripped)return;
        this.session=session;this.known=known;
        alive=true;armed=closing=asked=gone=allow=false;latched=null;changes=-1;ui=work=0;notAllowed=heavy=0;
        if(!known)waitUntil=now;
    }
    void close(long session,long now) {
        acked=true;
        if(this.session!=0 && session!=this.session)return;
        this.session=session;closing=true;closeMs=now;armed=false;
    }
    void ask(long session){if(session==this.session)asked=true;}
    void acknowledge(long session){if(session==tripped)acked=true;}
    /** The process that opened this session is dead. */
    void appGone(long session,long now) {
        if(session!=this.session && session!=tripped)return;
        if(this.session!=0 && session!=this.session){acked=true;return;} // the new session has its own death notice
        alive=false;
        if(armed || !acked){gone=true;goneMs=now;}
        if(!armed && !closing)this.session=0;
        acked=true;
    }
    /** What the app wrote last. null: unreadable, so its stamps get old. */
    void app(long[] v,long now) {
        if(v==null || session==0 || v[GuardWire.EPOCH]!=session)return;
        if(v[GuardWire.CHANGES]!=changes) {                 // the app reacted, or proved a new setting
            changes=v[GuardWire.CHANGES];changedMs=now;latched=null;
        }
        allow=v[GuardWire.ALLOW]==1;base=v[GuardWire.BASE];spec=v[GuardWire.SPEC];token=v[GuardWire.TOKEN];
        ui=v[GuardWire.UI_MS];work=v[GuardWire.WORK_MS];
    }

    // ------------------------------------------------------------------ answers

    /** Every 50 ms and after every reading. true: send one weight-off now. */
    boolean tick(long now) {
        if(tickMs!=NEVER && now-tickMs>LATE_MS)graceUntil=now+GRACE_MS;
        tickMs=now;
        if(dark)slept=true;else if(slept){slept=false;wakeUntil=now+WAKE_MS;}
        if(last!=null && now-last.receivedMs>GAP_MS){seen=run=0;off=false;}
        if(!on() || allow)notAllowed=0;else if(notAllowed==0)notAllowed=now;
        if(!on() || !allow || !tooHeavy())heavy=0;else if(heavy==0)heavy=now;
        if(armed) {
            Why w=judge(now);
            if(w!=null)trip(w,now);
        }
        // Without a session nobody else would take it off: a handle pressed after a crash, a late message, a restarted guard.
        if(!armed && !racking && zero && now>=waitUntil && (on() || (unproven && !off)))begin(on()?Why.NO_SESSION:Why.LEFT_ON,false,now);
        // A press can land between the last racked reading and a crash. Keep watching
        // for a gap until we have also seen weight-off after the trip.
        if(off && (tripped==0 || provenMs-tripMs>=PROOF_MS))unproven=false;
        return racking && loop(now);
    }
    /** Another weight than the one that is allowed. A spring pulls more the farther the cable is out: 5 lb and its share of every inch, and
     *  ten more for what is smoothed or measured a moment earlier. */
    private boolean tooHeavy() {
        if(last.base*10>base+10)return true;
        int k=LoadSpec.spring(spec);
        if(k>=0!=(last.controlMode==Springs.MODE))return true;      // a spring where a weight was allowed, or the other way round
        if(k<0)return false;
        return last.total>LoadSpec.MIN/10.+Math.max(last.position,0)*k/1000+10;
    }
    private Why judge(long now) {
        if(!alive)return Why.APP_GONE;
        if(asked)return Why.APP_ASKED;
        if(!zero)return Why.HOUSEHOLD;
        if(!on()) {
            // Asleep there are no readings and the app may be slower than we are. The weight was off, and without the screen the trainer
            // has no connection that could turn it on: no reason for an alarm. A reading with weight on still trips at once.
            if(!dark && now>=wakeUntil && last!=null && now-last.receivedMs>READING_MS && now>=graceUntil) {
                if(now-work>WORK_MS)return Why.APP_STUCK;
                if(now-ui>UI_MS)return Why.SCREEN_STUCK;
            }
            return null;
        }
        if(ending)return Why.ENDING;
        if(dark)return Why.DARK;
        if(link!=1)return Why.LINK;
        if(latched!=null)return latched;
        if(notAllowed!=0 && now-notAllowed>=ALLOW_MS)return Why.NOT_READY;
        if(heavy!=0 && now-heavy>=HEAVY_MS)return Why.TOO_HEAVY;
        if(now<graceUntil)return null;
        if(now-work>WORK_MS)return Why.APP_STUCK;
        if(now-ui>UI_MS)return Why.SCREEN_STUCK;
        return now-last.receivedMs>READING_MS?Why.READING:null;
    }
    private void trip(Why w,long now) {
        tripped=session;tripMs=now;why=w;wasOn=!off;unproven=true;
        acked=!alive;gone|=!alive;
        session=0;armed=false;asked=false;latched=null;
        if(!off)begin(w,true,now);
    }
    private void begin(Why w,boolean own,long now) {
        racking=true;this.own=own;cause=w;since=now;sends=0;
    }
    private boolean loop(long now) {
        if(off){racking=again=false;return false;}
        if(!zero && !own)return false;
        // Racked readings are coming in. Another message now would only start the proof again.
        if(!again && run>0)return false;
        long waited=now-since;
        if(sends>0 && !again && now-sentMs<(waited<2000?100:waited<10000?250:1000))return false;
        sends++;sentMs=now;again=false;run=0;
        return true;
    }

    /** The last thing known about the weight is "on". */
    boolean on(){return last!=null && !last.racked;}
    boolean racking(){return racking;}
    boolean zero(){return zero;}
    boolean armed(){return armed;}
    /** Armed, and able to notice something right now. */
    boolean seeing(long now){return armed && link==1 && last!=null && now-last.receivedMs<=READING_MS;}
    /** Everything is ready for this session, except that the marker must be on disk first. */
    boolean mayArm(long now) {
        return session!=0 && !armed && !closing && alive && zero && !dark && !ending && link==1 && !racking && seen>=PROOF_READINGS
                && now-work<=WORK_MS && now-ui<=UI_MS && (off || (known && on() && allow));
    }
    void arm(long session,long now){if(session==this.session && mayArm(now)){armed=true;unproven=false;}}
    long session(){return session;}
    long tripped(){return tripped;}
    Why why(){return why;}
    Why cause(){return cause;}
    /** Weight was on, or not proven off, at the last trip. */
    boolean wasOn(){return wasOn;}
    long provenMs(){return provenMs;}
    int sends(){return sends;}
    /** The app did not react to a trip: it hangs. */
    boolean mustKill(long now){return !acked && alive && now-tripMs>=ACK_MS;}
    /** Once: the app died during a session and the weight is off, or has been fought for long enough to call for help. */
    boolean reopen(long now) {
        if(!gone || (!off && now-goneMs<ALARM_MS))return false;
        gone=false;
        return true;
    }
    /** Weight may still be on after two seconds of trying. After a reboot only when a reading says so. */
    boolean alarm(long now) {
        return racking && (zero || own) && now-since>=ALARM_MS && run==0 && (on() || own || (unproven && thisBoot));
    }
    /** The screen must stay on: the board connection ends with it. */
    boolean awake(){return racking && (zero || own) || armed && (on() || (allow && token!=0));}
    /** The app said goodbye and the weight is off. proven false: the readings stopped after a racked one. */
    boolean closed(long now){return closing && !racking && !on() && (off || now-closeMs>=QUIET_MS);}
    boolean proven(){return off;}
    void done(){session=0;closing=false;}
    /** Nobody needs a guard: no app, no weight of ours, and another app has the trainer. */
    boolean idle(){return !zero && !racking && session==0;}
}
