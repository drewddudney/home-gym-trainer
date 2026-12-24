package app.homegym;

import org.json.JSONObject;
import java.util.ArrayList;
import java.util.List;

/** Decides what may be loaded and when; MotorLink does it. Pure: no Android, no clock of its own. One thread.
 *  Rules: a setting goes out only on proven weight-off, and only what the board echoed AND a reading shows is
 *  "proven". Weight that comes on while this turn's setting is not proven is taken off again at once. */
final class LoadTurn {
    enum Do {NOTHING,RACK,SEND_SETTING,ENGAGE}
    /** After a weight-off nothing turns it on again for a moment: two people who both turn it off must not turn it on.
     *  The button on a handle switches in the board, so there it is undone: longer when the off came from the app. */
    static final int AFTER_OFF_MS=1000,CROSSED_MS=400,
            NEW_MS=60,LATE_MS=2000,                         // a setting leaves only on a reading this new (three are due by then), or waits. How long
            ON_MS=100;                                      // a tap on the dial counts only on a reading this new
    static final int FRESH_MS=300,PROOF_MS=200,PROOF_READINGS=5,ECHO_MS=1500,ECHO_AGAIN_MS=1250,ENGAGE_MS=1000,ALARM_MS=2000,PRESS_MS=100;
    static final String NOT_SET="Weight could not be set. Tap to try again",FOREIGN="Another app changed the weight",
            MODE="Motor stopped by itself",TOO_HEAVY="This weight is above the limit set for this trainer",READING_LOST="Reading lost",
            READING_LATE="The trainer answers too slowly",LINK_LOST="Trainer connection lost",UPDATING="The trainer is installing an update",ERROR="Trainer error",
            FATAL=". Switch the trainer off at the bottom, then on again",NOT_YET="Weight comes on when your set is ready",
            NO_WEIGHT="Weight did not come on. Try again",AGAIN="Weight was just turned off. Press again",OFF_NOW="Weight is off. Tap to continue";
    private enum Mode {CLOSED,CONNECTING,WORK,LOST,FAULT}

    private final Clock clock=new Clock();
    private final List<LoadSpec> own=new ArrayList<>();     // sent, echo still out, oldest first
    private int cap;
    private Mode mode=Mode.CLOSED;
    private String problem="",note="";
    private boolean fatal,link;
    private boolean tap;                                    // a loaded turn was taken away: nothing but 5 lb until somebody tapped
    private String reason="";                               // what problem says as long as it is not the red page
    private int token;
    private LoadSpec want=LoadSpec.NEUTRAL,sent,echoed,proven;
    /** What the board said it holds when it answered us last, LoadSpec.packed(); -1: it has not answered on this connection. It says so again
     *  every 60 s by its own clock without being asked, and that is no other app. */
    private long held=-1;
    private LoadSpec leaving;                               // something else is wanted, but this is still on until weight-off is proven
    private long sentMs,echoMs;
    private int tries,out,sending,from;                     // how often this setting was tried, and really left the app; number of the newest one, and of the last before these tries
    private int dispatched;                                // newest setting that reached the service call
    private MotorSample last;
    private boolean on;                                     // unracked with permission
    private long onMs,lateOnMs=-ENGAGE_MS;                   // since when; when a weight-on came out of a service that hung, although weight was on already
    private int run;                                        // racked readings in a row since the last rack was sent
    private long runMs,runBoard;
    private boolean off;                                    // that run is long enough: weight-off is proven
    private long offMs=-AFTER_OFF_MS,anyMs=offMs;           // the last time the weight of a set went off, or any; and who did it
    private boolean ordered;
    private long lateMs;                                    // a setting waits for a new reading, or was held back, since then. 0 = none is
    private long heldMs;                                    // what lateMs was as the setting left: it may come back as unsent
    private boolean racking,maybeOn;
    private long rackSince,rackSent;
    private boolean engaging,engageOut;                     // waiting for weight; message not yet known to have left
    private long engageMs;

    LoadTurn(int cap){this.cap=cap;}
    void cap(int tenths){cap=tenths;}

    LiftState.Phase phase() {
        switch(mode) {
            case CLOSED:return LiftState.Phase.CLOSED;
            case CONNECTING:return LiftState.Phase.CONNECTING;
            case LOST:return LiftState.Phase.LOST;
            case FAULT:return LiftState.Phase.FAULT;
            default:return proven==null?LiftState.Phase.SETTING:token==0?LiftState.Phase.NEUTRAL
                    :on?LiftState.Phase.ON:LiftState.Phase.READY;
        }
    }
    int token(){return token;}
    LoadSpec proven(){return proven;}
    /** What SEND_SETTING means. */
    LoadSpec want(){return want;}
    /** The setting that may be on the cables right now, for the guard. null: none. */
    LoadSpec allowed(){return mode!=Mode.WORK?null:proven!=null?proven:leaving;}
    boolean allow(){return allowed()!=null;}
    String problem(){return problem;}
    /** Something to tell the lifter, once. */
    String note(){String n=note;note="";return n;}
    /** Newest reading that was accepted. A reading that does not turn up here must not be used by anybody. */
    MotorSample last(){return last;}
    /** Weight-off proven, and no weight-on message on its way. */
    boolean offProven(){return off && !engageOut && !racking;}
    /** An off is wanted and not proven yet, or a weight-on has not shown yet: no new weight-on now. */
    boolean busy(){return racking || engaging || engageOut;}
    /** An off is wanted and not proven yet. */
    boolean racking(){return racking;}
    /** The last thing known about the weight is "on", or a weight-on message is out. */
    boolean maybeOn(){return (last!=null && !last.racked) || engageOut;}

    /** Connection wanted. Everything starts with link(1). */
    void open() {
        if(mode!=Mode.CLOSED)return;
        reset();mode=Mode.CONNECTING;
    }
    void close(){reset();mode=Mode.CLOSED;}
    /** Right after open(): the last connection ended badly, so the first setting needs a tap. */
    void hold(String why){if(mode==Mode.CONNECTING){tap=true;reason=why;}}
    private void reset() {
        problem=note=reason="";offMs=anyMs=-AFTER_OFF_MS;fatal=link=tap=ordered=on=off=racking=maybeOn=engaging=engageOut=false;token=run=0;afresh();lateMs=0;
        want=LoadSpec.NEUTRAL;sent=echoed=proven=leaving=null;held=-1;last=null;own.clear();clock.reset();
    }

    /** Status from the service: 1 connected, 3 error, 4 fatal, others offline. 0 too when the service itself is gone. */
    Do link(int status,long now) {
        if(mode==Mode.CLOSED)return Do.NOTHING;
        boolean was=link;
        link=status==1;
        if(link) {
            // Whatever was sent before this moment was dropped by the service.
            if(was)return Do.NOTHING;
            clock.reset();held=-1;
            fatal=false;                                    // it was switched off and on, or is well again. The tap is still missing
            if(mode==Mode.FAULT)tell();
            return rack(now);
        }
        if(status==3 || status==4)return fault(ERROR,status==4,now);
        return lost(status==2?UPDATING:LINK_LOST,now);
    }
    /** Refused above the cap, and ignored unless everything is in order. A fault loads 5 lb by itself and waits for tapped(). */
    Do prepare(int token,LoadSpec s,long now) {
        if(token<=0)throw new IllegalArgumentException("Turn");
        if(mode!=Mode.WORK)return Do.NOTHING;
        if(s.peak()>Math.max(cap,LoadSpec.MIN))return fault(TOO_HEAVY,false,now);
        return load(token,s,now);
    }
    Do neutral(long now){return mode==Mode.WORK?load(0,LoadSpec.NEUTRAL,now):Do.NOTHING;}
    /** The person's tap ends a fault. Ignored while it is fatal, the trainer is away, or weight-off is not proven. */
    Do tapped(long now) {
        if(mode!=Mode.FAULT || fatal || !link || !off || racking)return Do.NOTHING;
        mode=Mode.WORK;problem=reason="";token=0;tap=false;
        if(proven==null && sent==null)afresh();
        return next(now);
    }
    private Do load(int t,LoadSpec s,long now) {
        // Five pounds is loaded or on its way already.
        boolean have=t==0 && token==0 && want.neutral() && (proven!=null || sent!=null);
        token=t;
        if(have)return next(now);
        boolean mayRise=maybeOn() || engaging;
        if(mayRise && proven!=null)leaving=proven;
        want=s;proven=sent=echoed=null;afresh();
        engaging=false;
        return mayRise && !racking?rack(now):next(now);
    }
    /** A button on a handle, told a moment after the board has acted. The tap on the dial may still hang in the service, and come out
     *  between the press and the next reading: then no reading shows that the weight was off. */
    Do button(long now) {
        return on && !racking && now-onMs>=PRESS_MS && (engageOut || now-lateOnMs<FRESH_MS)?rack(now):Do.NOTHING;
    }
    /** A setting has been waiting for a new reading for longer than usual, or a weight-on hangs in the service. */
    boolean late(long now){
        if(engageOut && now-engageMs>ENGAGE_MS)return true;
        long ms=sent==null?lateMs:heldMs;return ms!=0 && now-ms>FRESH_MS;
    }
    /** Weight-off is proven and a moment has gone by since: weight may come on by a tap. */
    boolean rested(long now){return off && now-anyMs>=AFTER_OFF_MS;}
    /** Weight on, at most once per call, only on fresh evidence. */
    Do on(int token,long now) {
        if(phase()!=LiftState.Phase.READY || token!=this.token || busy() || !link || !last.racked || last.cartUnlocked
                || last.age(now)>ON_MS || !rested(now))return Do.NOTHING;
        engaging=engageOut=true;engageMs=now;
        return Do.ENGAGE;
    }
    /** The weight-on message left the app, or was dropped unsent. Our rack may have overtaken it: then rack again. */
    Do engageLeft(boolean sent,long now) {
        if(!engageOut)return Do.NOTHING;
        engageOut=false;
        if(sent && on && now-onMs>=PRESS_MS)lateOnMs=now;
        if(sent && racking)anyMs=rackSince=now;             // it may have been on for a moment that no reading shows
        if(sent)return racking?sendRack(now):Do.NOTHING;
        if(engaging){engaging=false;note=NO_WEIGHT;}
        return next(now);
    }
    int sending(){return sending;}
    /** That setting never left the app: weight-off was asked for since, or it was out of date by then. It is no try, and goes out
     *  again with the next reading that allows it. After trouble also one that was given up already: 5 lb belongs on the board. */
    void unsent(int which) {
        boolean waits=which==sending && sent!=null;
        if(which<=from || !waits && mode!=Mode.FAULT)return;
        tries--;
        if(!waits)return;
        if(!own.isEmpty() && own.get(own.size()-1)==sent)own.remove(own.size()-1);
        sent=echoed=null;
        if(!racking && lateMs==0)lateMs=heldMs!=0?heldMs:sentMs;
    }
    /** The echo can beat the return from the service, never the start of the call. */
    void dispatch(int which){dispatched=which;}
    /** That setting has left the app. */
    void gone(int which){if(which>from)out++;}
    /** 5 lb has gone out twice after a fault, and the board does not confirm it. */
    boolean unconfirmed(){return mode==Mode.FAULT && off && proven==null && sent==null && out>=2;}
    private void afresh(){tries=out=0;from=sending;}
    /** Weight off, from any phase. */
    Do off(long now) {
        if(mode==Mode.CLOSED)return Do.NOTHING;
        // The handle may have racked a reading before this request arrived.
        offMs=anyMs=now;ordered=true;
        engaging=false;
        return rack(now);
    }
    /** Board error, foreign app, no helper: off, locked, needs a tap. Fatal: not before the trainer connects afresh. */
    Do fault(String why,boolean fatal,long now) {
        if(mode==Mode.CLOSED)return Do.NOTHING;
        // The board names an error, and the service reports the same one without a name.
        if(!why.equals(ERROR) || mode!=Mode.FAULT || reason.isEmpty())reason=why;
        mode=Mode.FAULT;this.fatal|=fatal;tell();
        unload();
        return rack(now);
    }
    Do lost(String why,long now) {
        if(mode==Mode.CLOSED)return Do.NOTHING;
        boolean known=mode==Mode.LOST;
        if(mode==Mode.WORK){mode=Mode.LOST;tap|=token!=0;token=0;}
        if(mode==Mode.LOST){reason=why;tell();}
        unload();
        run=0;off=false;
        return known && racking?next(now):rack(now);
    }
    /** Nothing takes the red page away but a proven weight-off. */
    private void tell(){if(!problem.equals(LiftState.STILL_ON))problem=reason.isEmpty()?OFF_NOW:fatal?reason+FATAL:reason;}
    private void unload(){want=LoadSpec.NEUTRAL;proven=sent=echoed=leaving=null;afresh();on=engaging=false;}

    /** Is this the echo of something we sent, or the board repeating it? */
    boolean expects(JSONObject body){for(LoadSpec s:own)if(s.echoed(body))return true;return repeats(body);}
    private boolean repeats(JSONObject body){return held>=0 && held==LoadSpec.packed(body);}
    Do echo(JSONObject body,long now) {
        if(mode==Mode.CLOSED)return Do.NOTHING;
        if(sent!=null && dispatched!=sending && sent.echoed(body))return Do.NOTHING;
        for(int i=0;i<own.size();i++) {
            LoadSpec s=own.get(i);
            if(!s.echoed(body))continue;
            own.subList(0,i+1).clear();
            held=LoadSpec.packed(body);
            if(sent!=null && s.equals(sent)) {
                // The board works with whole pounds of eccentric, and thousandths of a spring. From here on that is the setting.
                echoed=s.held(body);
                echoMs=now;
            }
            return Do.NOTHING;
        }
        // Before our first setting has arrived the board may repeat what somebody left behind. Nothing is proven then, so no weight can stay on.
        if(repeats(body) || held<0)return Do.NOTHING;
        return fault(FOREIGN,false,now);
    }

    Do sample(MotorSample s,long now){return sample(s,now,"");}
    Do sample(MotorSample s,long now,String blocked) {
        if(mode==Mode.CLOSED || now-s.receivedMs>FRESH_MS || !clock.fresh(s))return Do.NOTHING;
        // What nobody saw counts as on: a weight-off may be a moment old when a connection or the readings come back.
        boolean was=last==null || !last.racked || s.receivedMs-last.receivedMs>FRESH_MS;
        last=s;
        if(!s.racked) {
            boolean pressed=run>0;
            run=0;off=false;maybeOn=true;
            LoadSpec is=proven!=null?proven:leaving;
            if(is!=null && !is.applied(s))return fault(s.controlMode==10 || s.controlMode==Springs.MODE?FOREIGN:MODE,false,now);
            if(racking) {
                if(pressed)rackSince=now;                   // it was off, so it is not "still" on
                if(pressed && mode==Mode.WORK && token!=0)note=AGAIN;
                return pressed?sendRack(now):next(now);
            }
            if(mode!=Mode.WORK || proven==null || token==0) {
                sent=echoed=null;afresh();                  // it may have gone out with weight on: send again after proof. The board was not silent
                note=NOT_YET;
                return rack(now);
            }
            // A handle acts on the board first. Undo a start that was blocked before it. The arm lock counts from the last reading with
            // weight off: what the real board says about it with weight on has not been seen yet.
            if(!on && !blocked.isEmpty()) {
                note=blocked;
                return off(now);
            }
            if(pressed && !engaging && now-offMs<(ordered?AFTER_OFF_MS:CROSSED_MS)) {
                note=AGAIN;
                return rack(now);
            }
            if(!on)onMs=now;
            on=true;engaging=false;
            return next(now);
        }
        if(was)anyMs=now;
        // The tap on the dial still hangs in the service, and the handle was quicker, on and off: its weight-on is nobody's wish any more.
        boolean stuck=on && engageOut && !racking;
        if(on){offMs=now;ordered=racking;}
        on=false;
        if(stuck)return rack(now);
        if(racking && s.receivedMs<rackSent)return next(now);
        if(run++==0){runMs=s.receivedMs;runBoard=s.boardMs;}
        if(run>=PROOF_READINGS && s.receivedMs-runMs>=PROOF_MS && s.boardMs-runBoard>=PROOF_MS)off=true;
        if(leaving!=null && !leaving.applied(s))leaving=null;
        if(proven!=null && !proven.applied(s)) {
            if(proven.heavier(s))return fault(FOREIGN,false,now);
            proven=sent=echoed=null;afresh();               // lighter or another mode, no echo seen: load it again
            if(engaging || engageOut)return off(now);      // the pending press lost its proof
        }
        if(echoed!=null && off && s.receivedMs>=echoMs && echoed.applied(s)){proven=echoed;sent=echoed=null;afresh();}
        return next(now);
    }
    Do tick(long now) {
        if(mode==Mode.CLOSED)return Do.NOTHING;
        if(last==null || now-last.receivedMs>FRESH_MS) {
            if(mode==Mode.WORK)return lost(READING_LOST,now);
            run=0;off=false;proven=sent=echoed=null;
            // A handle may have started the old weight before the five pounds arrived.
            if(mode==Mode.FAULT && !racking)return rack(now);
        }
        return next(now);
    }

    /** The one place that goes forward: rack until proven, then load what is wanted. */
    private Do next(long now) {
        if(racking) {
            if(!off || engageOut) {
                if(maybeOn && now-rackSince>=ALARM_MS && run==0 && !problem.equals(LiftState.STILL_ON)) {
                    if(mode!=Mode.LOST){mode=Mode.FAULT;unload();}
                    problem=LiftState.STILL_ON;
                }
                long waited=now-rackSince;
                boolean again=run==0 && now-rackSent>=(waited<2000?100:waited<10000?250:1000);
                return again?sendRack(now):Do.NOTHING;
            }
            racking=maybeOn=false;leaving=null;
            if(problem.equals(LiftState.STILL_ON)){problem="";tell();}
        }
        if(engaging) {
            if(now-engageMs<ENGAGE_MS)return Do.NOTHING;
            engaging=false;note=NO_WEIGHT;
            return rack(now);
        }
        if(!link || !off)return Do.NOTHING;
        if(mode==Mode.CONNECTING || mode==Mode.LOST){mode=tap?Mode.FAULT:Mode.WORK;if(!tap)problem=reason="";else tell();token=0;unload();}
        if(proven!=null)return Do.NOTHING;
        if(sent==null) {
            boolean old=last.age(now)>NEW_MS;               // the handle may have been pressed since: the next reading tells
            if(old && lateMs==0)lateMs=now;
            if(lateMs!=0 && mode==Mode.WORK && now-lateMs>LATE_MS)return lost(READING_LATE,now);
            if(old)return Do.NOTHING;
            if(tries>=2)return Do.NOTHING;                  // only in FAULT: given up, stays locked
            heldMs=lateMs;lateMs=0;
            sent=want;sentMs=now;tries++;sending++;echoed=null;
            own.add(want);
            if(own.size()>8)own.remove(0);
            return Do.SEND_SETTING;
        }
        if(now-sentMs<(tries==1?ECHO_MS:ECHO_AGAIN_MS))return Do.NOTHING;
        sent=echoed=null;
        return tries<2 || mode==Mode.FAULT?rack(now):fault(NOT_SET,false,now);
    }
    private Do rack(long now) {
        lateMs=0;
        if(!racking){racking=true;rackSince=now;maybeOn=maybeOn();}
        return sendRack(now);
    }
    private Do sendRack(long now){rackSent=now;run=0;off=false;return Do.RACK;}

    /** Lets a reading through only if the board made it just now. Board time and our time are never compared, only how
     *  far apart they are: that distance jumps when readings were held up (frozen app or service) and are delivered late. */
    static final class Clock {
        private static final int STEADY_MS=3000,STEADY_READINGS=90;
        private long last,atMs;
        private double lag;
        private boolean known;
        private long otherFrom,otherLast,otherLag;
        private int other;
        void reset(){known=false;other=0;}
        boolean fresh(MotorSample s) {
            long d=s.receivedMs-s.boardMs;
            if(!known){take(s,d);return true;}
            // The two clocks drift; a thousandth is far more than real ones do.
            double limit=lag+(s.receivedMs-atMs)/1000.0+FRESH_MS;
            if(s.boardMs>last && d<=limit){take(s,Math.min(d,limit-FRESH_MS));return true;}
            // Repeated, late, or a restarted board. Only the last keeps running evenly.
            if(other==0 || s.boardMs<=otherLast || Math.abs(d-otherLag)>PROOF_MS){other=0;otherFrom=s.receivedMs;otherLag=d;}
            other++;otherLast=s.boardMs;
            if(other<STEADY_READINGS || s.receivedMs-otherFrom<STEADY_MS)return false;
            take(s,otherLag);
            return true;
        }
        private void take(MotorSample s,double lag) {
            known=true;last=s.boardMs;this.lag=lag;atMs=s.receivedMs;other=0;
            s.lateMs=Math.max(0,Math.round(s.receivedMs-s.boardMs-lag));
        }
    }
}
