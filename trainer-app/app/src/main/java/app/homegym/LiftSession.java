package app.homegym;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import app.homegym.LiftView.Stage;

/** The running workout: which turn it is, what may be loaded for it, when a set is over and when it is saved.
 *  Main thread only. PLAN 3.3.
 *  Weight: only this turn's setting is ever asked for, everything else is 5 lb, and nothing here turns weight on but a tap on the dial. */
final class LiftSession implements LiftControl.Listener {
    static final int GAP_MS=5000,SHORT_MS=10000,AGAIN_MS=3000;
    // A checkpoint during the countdown must match neither lifter, even on an older build.
    private static final int BETWEEN_LIFTERS=Integer.MAX_VALUE;
    /** A hold shorter than this was a slip. The board's clock and ours differ by less than a second. */
    private static final int HOLD_MS=2000,CLOSE_MS=1000;
    private static final int NOTICE_MS=4000,GIVE_UP_MS=1000,ASK_AGAIN_MS=500,TAPPED_MS=1500,WRITE_MS=1000,CLOCK_MS=5000,    // a kill loses less than 5 s of a rest
            OFF_AGAIN_MS=200,SILENT_MS=10000,NOTE_MS=500;
    private static final long ABANDONED_MS=12*3600000L;
    static final String NOT_HERE="Weight is not open yet on this trainer",WEIGHT_OFF_FIRST="Turn weight off to change it",
            SWITCH="Turn weight off to switch",WAIT="Connecting to the trainer",TAP_THERE="Look at the trainer and tap Resume there";
    private static final List<RepResult> NONE=Collections.emptyList();

    private Workout w;
    private List<LiftTurn> turns;                  // replaced, never edited: a view may keep it
    private final LiftControl motor;
    private final LiftJournal journal;
    private final LiftHost host;
    private final CueDesk tips;                    // coaching cues: words only
    private boolean[] gone;                        // lifters who left
    private int at,ids,last=-1;                    // current turn; highest id ever used; whose setting was last
    private LiftTurn before;                       // the older try of this turn, kept until the new one has something to show

    private Stage stage=Stage.READY,held=Stage.READY;   // held: what PAUSED goes back to
    private long ends,left;                        // clock; what was left of it when it was stopped
    private boolean runs,rang;
    private long clockFrom,clockRan;               // how long this clock really ran, for rests and floor sets
    private int ticked;
    private long ran,since=-1;                     // workout time without pauses; -1 = stopped

    private LiftState lift;
    private boolean on,stale;                      // on: from weight on until its stretch() came. stale: that state may still say ON
    private List<RepResult> open=NONE;             // reps of this stretch; replaced, never edited
    private int count;
    private Runnable after;                        // what to do once weight is off
    private boolean ending;                        // navigation must not replace a pending End
    private final Runnable resumeAfterRack=this::resume;
    private long askedAt,offAt,tappedAt=-TAPPED_MS,backAt=-AGAIN_MS,wroteAt,cutAt=-1;    // cutAt: weight was on when the link went
    private boolean news,dirty,talking;
    private boolean rising;                                // an answer asks for more than was loaded: 5 lb first, then the new weight
    private boolean filling;                               // weight went on and is not all there yet
    private boolean unread;                                // trouble that nobody has tapped away at the trainer yet
    private String notice="",told="";              // told: the motor link's newest note, said once
    private long linkedAt;                         // last time the trainer was there, or the start of the wait for it
    private long noticeEnds;
    private int[] volume;
    private boolean begun;                         // the journal knows this workout; a free lift only from its first weight on
    private final Set<Integer> sure=new HashSet<>();   // turns whose weight is the server's answer for now, not a memory
    private List<String> records=Records.NONE;

    LiftSession(Workout w,List<LiftTurn> turns,LiftControl motor,LiftJournal journal,LiftHost host) {
        this.w=w;this.turns=new ArrayList<>(turns);this.motor=motor;this.journal=journal;this.host=host;tips=new CueDesk(host,journal);
        gone=new boolean[w.uids.length];
        for(LiftTurn t:turns) {
            ids=Math.max(ids,t.id);
            if(t.onMachine() && t.spec==null)weigh(t);
        }
        volume=volumes();
    }

    void start() {
        since=host.now();
        if(!FreeLift.is(w))record();
        Records.want(w,host.now());
        connect();
        ask(turns);
        at=Math.max(following(-1),0);
        stand(false);
        mark();
    }

    /** After the app was closed or killed: the same turn, the reps already counted, PAUSED. Nothing is loaded until a tap. */
    static LiftSession restore(JSONObject saved,LiftControl motor,LiftJournal journal,LiftHost host) {
        try {
            LiftSession s=new LiftSession(LiftJson.workout(saved.getJSONObject("workout")),
                    LiftJson.turns(saved.getJSONArray("turns")),motor,journal,host);
            // Older builds could save a new partner before saving the expanded turns.
            // Leave missing rows empty so nobody inherits another person's work.
            for(LiftTurn t:s.turns)if(t.rows.length<s.gone.length)t.rows=Arrays.copyOf(t.rows,s.gone.length);
            s.at=Math.max(s.index(saved.optInt("at")),0);
            s.ids=Math.max(s.ids,saved.optInt("ids"));s.last=saved.optInt("last",-1);
            s.ran=saved.optLong("ran");s.left=saved.optLong("left");s.clockRan=saved.optLong("clock");
            s.held=Stage.valueOf(saved.optString("stage","READY"));s.unread=saved.optBoolean("unread");
            JSONArray away=saved.optJSONArray("gone");
            for(int i=0;away!=null && i<s.gone.length;i++)s.gone[i]=away.optBoolean(i);
            JSONObject help=saved.optJSONObject("helps");
            if(help!=null)for(java.util.Iterator<String> k=help.keys();k.hasNext();){String place=k.next();s.helps.put(place,help.getInt(place));}
            JSONObject cut=saved.optJSONObject("partial");
            LiftTurn t=cut==null?null:s.turn(cut.getInt("turn"));
            if(t!=null) {
                SetResult p=RepCounter.sum(LiftJson.reps(cut.getJSONArray("reps")),t.spec,t.rules,t.reps(),SetResult.End.LOST);
                t.parts.add(p);
                if(t.beganWallMs==0)t.beganWallMs=p.beginWallMs;
                s.last=t.lifter;                       // no checkpoint since that weight came on
                s.ran+=Math.max(p.endWallMs-saved.optLong("wall",p.endWallMs),0);     // reps write no checkpoint
            }
            s.count=s.turn().reps();
            s.volume=s.volumes();
            s.begun=true;
            s.stage=Stage.PAUSED;
            Records.want(s.w,host.now());
            s.connect();
            s.publish();
            return s;
        } catch(JSONException damaged) {throw new IllegalArgumentException("This saved workout is damaged",damaged);}
    }

    /** From here on the workout exists for the store and the server. */
    private void record() {
        if(begun)return;
        begun=true;
        if(FreeLift.is(w)) {                               // it begins with the first weight, however long the page was open before
            ran=0;since=host.now();
            w=new Workout(w.sessionId,w.uids,w.profileIds,w.names,w.activityIds,w.detail,w.kind,host.wall(),w.simulated);
        }
        journal.begin(w,turns);
        if(FreeLift.is(w))journal.checkpoint(save());      // a kill in the very first set finds its way back
    }

    /** Enough to go on after a kill. The reps are in the journal already. */
    JSONObject save() {
        try {
            JSONArray away=new JSONArray();
            for(boolean g:gone)away.put(g);
            LiftTurn t=before==null?turn():before;     // a new try that shows nothing yet does not count
            Stage s=stage==Stage.PAUSED?held:stage;
            return new JSONObject().put("turns",LiftJson.turns(before==null?turns:with(at,before))).put("at",t.id).put("ids",ids)
                    .put("last",last).put("gone",away).put("ran",sessionMs()).put("wall",host.wall()).put("stage",clocked(s)?s.name():Stage.READY.name())
                    .put("left",stage==Stage.PAUSED?left:runs?Math.max(ends-host.now(),0):0).put("clock",ranMs()).put("helps",new JSONObject(helps)).put("unread",unread);
        } catch(JSONException impossible){throw new IllegalStateException(impossible);}
    }

    // ---- wishes

    void act(LiftIntent i) {
        if(i.kind==LiftIntent.Kind.OFF){motor.off(i.from);return;}
        if(stage==Stage.FINISHED)return;
        switch(i.kind) {
            case PAUSE:if(stage!=Stage.TROUBLE || i.from!=LiftState.Who.WATCH)pause();break;     // trouble stands still already, and its page has to stay
            case RESUME:
                // Trouble is over only when somebody at the trainer says so, also when a pause came in between.
                if(i.from==LiftState.Who.WATCH && unread())say(TAP_THERE);
                else resume();
                break;
            case JOIN:join((Household.Member)i.data);break;
            case LEAVE:leave(i.lifter>=0?i.lifter:i.value,i.from);break;
            case FINISH:finish(false,i.from);break;
            case DISCARD:finish(true,i.from);break;
            default:
                if(ending || stage==Stage.TROUBLE)return; // a tap on "continue" comes first
                if(i.data instanceof Stage && i.data!=stage)return; // timer button from an earlier frame
                LiftTurn aim=i.kind==LiftIntent.Kind.MODES?target():turn();        // in a rest that page is already about the next set
                if(i.token!=0 && (aim==null || i.token!=aim.id)) {
                    if(i.kind==LiftIntent.Kind.ON || i.kind==LiftIntent.Kind.MODES)say("The set has changed. Look at the screen");
                    break;
                }
                turnWish(i);
        }
        publish();
    }
    private void turnWish(LiftIntent i) {
        switch(i.kind) {
            case ON:
                // The dial can be one frame behind a new setting on this same turn.
                if(mayTurnOn() && (i.data==null || i.data==lift.spec))motor.on(turn().id,i.from,lift.spec);
                break;
            case STEP_WEIGHT:case SET_WEIGHT:case MODES:change(i);break;
            case NEXT:case END_SET:whenOff(i.from,this::next);break;
            case STAY:                                     // a breather: the set waits as long as it takes
                if(stage==Stage.SHORT && runs){clock(Stage.SHORT,0);mark();}
                break;
            case BACK:back(i.from);break;
            case JUMP:whenOff(i.from,()->jump(i.value));break;
            case SKIP_REST:
                if(stage==Stage.SHORT)next();
                else if(runs && stage!=Stage.LIFTING){ends=host.now();ticked=1;expired();}
                break;
            case ADD_REST:
                if(runs && (stage==Stage.REST || stage==Stage.GAP || stage==Stage.HANDOVER || stage==Stage.SHORT || stage==Stage.GET_READY)) {
                    ends=Math.max(ends+i.value*1000L,host.now());ticked=0;
                    mark();
                } else if(stage==Stage.PAUSED && clocked(held)) {  // the pause page moves the clock that waits
                    left=Math.max(left+i.value*1000L,1);
                    mark();
                }
                break;
            case SWAP:swap((LiftPlan.Swap)i.data);break;
            case TEST:test(i.value);break;
            default:
        }
    }

    /** Weight off first, then the wish; its reps must be in the set before the turn changes. */
    private void whenOff(LiftState.Who from,Runnable wish) {
        if(on){after=wish;motor.off(from);}
        else wish.run();
    }

    /** Weight was on and the link is gone: no stretch() will come any more. What was counted is kept, and the wish goes on without it.
     *  The guard has racked long ago; here nothing is loaded before the link is back and the weight is proven off. */
    private void giveUp() {
        if(!on || after==null || cutAt<0 || host.now()-cutAt<GIVE_UP_MS)return;
        LiftTurn t=turn();
        lostStretch(t);
        Runnable wish=after;
        after=null;ending=false;
        motor.off(LiftState.Who.SCREEN);
        wish.run();
        if(stage==Stage.LIFTING)stopped(t);
        publish();
    }

    private void lostStretch(LiftTurn t) {
        on=false;cutAt=-1;
        if(!open.isEmpty()){replaceOld(t);t.parts.add(RepCounter.sum(open,t.spec,t.rules,t.reps(),SetResult.End.LOST));}
        open=NONE;count=t.reps();volume=volumes();
    }

    private void next() {
        if(FreeLift.is(w) && turn().parts.isEmpty() && before==null && !partner())return;     // the next set is this one
        boolean set=settle(true) && turn().kind!=LiftTurn.Kind.REST;
        if(set)host.cue(Cue.SET_END,turn());
        if(!set && idle())at=following(at);                // from the rest on; it stays open for whoever goes back
        advance(set);
    }
    /** The set was left out and a rest comes, but nothing was lifted since the last one: nobody needs it. */
    private boolean idle() {
        int i=following(at);
        if(turn().kind==LiftTurn.Kind.REST || i<0 || turns.get(i).kind!=LiftTurn.Kind.REST)return false;
        for(int k=at;k>=0 && turns.get(k).kind!=LiftTurn.Kind.REST;k--)if(turns.get(k).status==LiftTurn.Status.DONE)return false;
        return true;
    }

    private boolean partner(){int n=0;for(boolean g:gone)if(!g)n++;return n>1;}

    /** Once: this turn again from the start. Twice within three seconds: the turn before, rests left out. */
    private void back(LiftState.Who from) {
        boolean twice=host.now()-backAt<AGAIN_MS;
        backAt=twice?host.now()-AGAIN_MS:host.now();
        whenOff(from,twice?this::previous:this::again);
    }
    /** An answer in the weight test: this set from its start with another number on the dial. Weight comes on as always, by the person's own tap or press. */
    private void test(int said) {
        if(on || stage==Stage.LIFTING){say(WEIGHT_OFF_FIRST);return;}
        LiftTurn t=turn();
        WeightTest.Step next=stage==Stage.READY?WeightTest.after(t,said,cap()):null;
        if(next==null)return;
        if(!t.parts.isEmpty()){again();t=turn();}
        t.test=next.state;
        if(next.base>0)change(LiftIntent.screen(LiftIntent.Kind.SET_WEIGHT,next.base));
        dirty=true;
    }
    private void again() {
        LiftTurn t=turn();
        if(before==null && !t.parts.isEmpty()) {
            LiftTurn c=LiftJson.copy(t);
            c.parts.clear();c.id=++ids;c.status=LiftTurn.Status.OPEN;c.beganWallMs=c.endedWallMs=0;c.records=Records.NONE;
            for(int i=0;i<c.rows.length;i++)if(c.rows[i]!=null)c.rows[i]=gone[i]?null:UUID.randomUUID().toString();
            helped(c);
            before=t;turns=with(at,c);
        }
        stand(false);
        mark();
    }
    private void previous() {
        restoreOld();
        int i=at-1;
        while(i>=0 && (turns.get(i).kind==LiftTurn.Kind.REST || away(turns.get(i))))i--;
        if(i>=0)at=i;
        again();
    }
    private void jump(int id) {
        int i=index(id);
        if(i>=0 && away(turns.get(i))) {                   // the same set of somebody who is here
            String set=turns.get(i).setId;
            i=-1;
            for(int k=0;k<turns.size() && i<0;k++)if(turns.get(k).setId.equals(set) && !away(turns.get(k)) && turns.get(k).status!=LiftTurn.Status.DONE)i=k;
        }
        if(i<0 || i==at)return;
        if(turns.get(i).status==LiftTurn.Status.DONE){say("This set is done. Press back to do it again");return;}
        settle(false);
        at=i;
        stand(false);
        mark();
    }

    /** The turn is left. What was counted is saved; if nothing was, the older try stands, or the turn counts as skipped. */
    private boolean settle(boolean skip) {
        boolean older=restoreOld();
        LiftTurn t=turn();
        if(t.status==LiftTurn.Status.DONE)return false;
        if(!t.onMachine() && !older && skip) {
            Stage s=stage==Stage.PAUSED?held:stage;
            if((s==Stage.REST || s==Stage.CLOCK) && ranMs()>=CLOSE_MS)t.parts.add(timer());
        }
        if(!t.parts.isEmpty()){keep(t);return true;}
        if(skip)t.status=LiftTurn.Status.SKIPPED;
        return false;
    }
    /** The set that is open again counts until its first new rep: ending now would keep it. */
    boolean kept(){return before!=null && before.kind!=LiftTurn.Kind.REST && !before.parts.isEmpty();}
    private boolean restoreOld() {
        if(before==null)return false;
        turns=with(at,before);before=null;count=turn().reps();
        return true;
    }
    /** What the clock of a rest or a floor set really ran. */
    private SetResult timer() {
        SetResult r=new SetResult();
        long ms=ranMs();
        r.end=SetResult.End.WEIGHT_OFF;r.spec=LoadSpec.NEUTRAL;r.reps=new ArrayList<>();
        r.endWallMs=host.wall();r.beginWallMs=r.endWallMs-ms;r.endMs=host.now();r.beginMs=r.endMs-ms;r.activeMs=ms;
        return r;
    }
    private void keep(LiftTurn t) {
        record();
        SetResult p=t.parts.get(t.parts.size()-1);
        t.status=LiftTurn.Status.DONE;t.endedWallMs=p.endWallMs;
        if(t.beganWallMs==0)t.beganWallMs=t.parts.get(0).beginWallMs;
        replaceOld(t);
        boolean tried=t.test>=WeightTest.RUNS || t.test==WeightTest.LEFT;
        for(LiftTurn o:turns)if(o==t || later(t,o))o.test=WeightTest.NONE;
        t.records=Records.earned(w,turns,t,NONE);
        if(t.onMachine())records=t.records;
        tips.save(t);
        journal.set(t,t.records);
        if(!t.onMachine())return;
        // Lifted as suggested: the later sets keep the numbers of the workout page. Worked out again from a rounded weight they moved by a pound.
        boolean planned=!t.changedByHand && t.suggested>0 && t.spec.equals(LiftWeights.spec(t,cap()));
        for(LiftTurn o:turns)if(later(t,o) && !o.changedByHand && (o.suggested<=0 || o.warmUp || !t.warmUp)) {
            if(o.suggested>0){if(!planned)LiftWeights.carry(t,o,cap());}
            else if(FreeLift.is(w) || LiftWeights.together(t,o))LiftWeights.same(t,o,cap(),tried);      // nobody knows a weight
            sure.add(o.id);
        }
        ask(turns);
        Records.want(w,host.now());
    }
    /** An open set of the same movement for the same person. */
    private boolean later(LiftTurn t,LiftTurn o) {
        return o!=t && o.status==LiftTurn.Status.OPEN && o.parts.isEmpty() && o.lifter==t.lifter && o.onMachine() && o.movementId.equals(t.movementId);
    }
    private void replaceOld(LiftTurn now){replaceOld(now,null);}
    private void replaceOld(LiftTurn now,RepResult firstRep) {
        if(before==null || now!=turn())return;
        LiftTurn old=before;
        for(int i=0;i<gone.length;i++)if(gone[i] && i<old.rows.length && old.rows[i]!=null) {     // done together before he left: his set stays
            if(old==before)old=LiftJson.copy(before);
            old.rows[i]=null;
        }
        journal.replace(old,now,firstRep);
        before=null;
    }

    private void advance(boolean gap) {
        int i=following(at);
        if(i<0 && FreeLift.is(w)) {
            List<LiftTurn> old=turns;
            turns=FreeLift.more(old,w,gone,ids+1,cap());
            for(LiftTurn t:turns.subList(old.size(),turns.size())){ids=Math.max(ids,t.id);if(t.spec==null)weigh(t);if(begun)journal.add(t);}
            i=old.size();
        }
        if(i<0){end(false);return;}
        at=i;
        stand(gap);
        mark();
    }
    private int following(int from) {
        for(int i=from+1;i<turns.size();i++)if(turns.get(i).status==LiftTurn.Status.OPEN && !away(turns.get(i)))return i;
        return -1;
    }
    /** Of somebody who has left: his workout is saved and closed. */
    private boolean away(LiftTurn t){return LiftPlan.away(gone,t.lifter);}

    /** Begin with the current turn, whatever it is. While paused only the place changes. */
    private void stand(boolean gap) {
        LiftTurn t=turn();
        boolean paused=stage==Stage.PAUSED,trouble=stage==Stage.TROUBLE;     // whoever leaves in trouble has not tapped for the other one
        if(t.status==LiftTurn.Status.SKIPPED)t.status=LiftTurn.Status.OPEN;
        open=NONE;count=t.reps();after=null;
        if(t.kind==LiftTurn.Kind.REST)clock(Stage.REST,t.seconds*1000L);
        else if(t.kind==LiftTurn.Kind.FLOOR)clock(Stage.GET_READY,(Math.max(40,t.seconds+5)-t.seconds)*1000L);
        else if(!paused && last>=0 && last!=t.lifter)clock(Stage.HANDOVER,0);    // the clock starts at the proof
        else clock(gap && !paused?Stage.GAP:Stage.READY,gap && !paused?GAP_MS:0);
        if(paused) {
            held=stage;left=runs?ends-host.now():0;
            stage=Stage.PAUSED;runs=false;
        } else if(trouble)clock(Stage.TROUBLE,0);
        else if(t.onMachine() && stage!=Stage.HANDOVER)load();
        else motor.neutral();                          // does not end a fault: watch() shows it as soon as there is something to lift
    }
    private void connect(){motor.open(this);linkedAt=host.now();}
    private boolean unread(){return unread || !blind() && lift!=null && lift.phase==LiftState.Phase.FAULT;}
    /** The motor link waits for a tap. For a moment after the tap the old state may still be on its way. */
    private boolean faulty(){return lift!=null && lift.phase==LiftState.Phase.FAULT && host.now()-tappedAt>TAPPED_MS;}
    /** From here on 5 lb and no way on without a tap, whatever was asked for a moment ago. */
    private void trouble() {
        if(on || lift!=null && !lift.racked)host.cue(Cue.ALARM,turn());
        clock(Stage.TROUBLE,0);unread=true;
        motor.neutral();
        mark();
    }
    /** Another app has the trainer. A build that cannot move weight shows the workout without it, but this is trouble. */
    private boolean taken() {
        return lift!=null && lift.phase==LiftState.Phase.FAULT && !lift.blocked.isEmpty() && !lift.blocked.equals(NOT_HERE) && lift.blocked.equals(lift.problem);
    }
    private boolean blind(){return motor.cap()==0 && !taken();}
    /** What the board has proven is what this turn wants. Whole pounds of eccentric: the board rounds. */
    private static boolean same(LoadSpec is,LoadSpec want) {
        return is!=null && is.like(want);
    }
    private void load() {
        LiftTurn t=turn();
        askedAt=host.now();rising=false;
        if(motor.cap()==0)return;
        if(t.spec.peak()>cap())t.spec=WeightRule.at(t.spec.dial(),t.modes,t.rules.bar,cap());
        last=t.lifter;                                // a handle press is possible before the first pull
        motor.prepare(t.id,t.spec,tips.listen(t),t.reps());
    }

    private void pause() {
        // A later pause (including loss of foreground) wins over a queued Resume.
        if(after==resumeAfterRack)after=null;
        if(stage==Stage.PAUSED)return;
        held=clocked(stage)?stage:Stage.READY;
        left=clocked(stage)?Math.max(ends-host.now(),0):0;
        stopClock();
        ran=sessionMs();since=-1;
        stage=Stage.PAUSED;
        motor.neutral();                               // racks first
        mark();
    }
    /** From a pause, or the tap after trouble. */
    private void resume() {
        if(stage==Stage.TROUBLE) {
            motor.open(this);
            if(taken()){say(lift.blocked);return;}
            if(lift!=null && lift.fatal()){say(lift.problem);return;}
            if(lift==null || !linked()){say(WAIT);return;}
            if(on || (!lift.guardReady && lift.phase!=LiftState.Phase.FAULT)){say(lift.blocked.isEmpty()?WAIT:lift.blocked);return;}
        } else if(stage==Stage.PAUSED) {
            connect();                                 // it may have been closed in the background
            if(on){if(after==null)after=resumeAfterRack;return;}
            since=host.now();unread=false;
            motor.tapped();
            // A retry saves the original set. Its clock may belong to the abandoned attempt.
            LiftTurn.Kind timed=held==Stage.REST?LiftTurn.Kind.REST:LiftTurn.Kind.FLOOR;
            if(clocked(held) && turn().status==LiftTurn.Status.OPEN && turn().kind==timed && !away(turn())) {
                long done=clockRan;
                clock(held,Math.max(left,1));clockRan=done;
                mark();
                return;
            }
        } else return;
        tappedAt=host.now();unread=false;
        motor.tapped();
        stage=Stage.READY;
        LiftTurn t=turn();
        if(t.status!=LiftTurn.Status.OPEN || away(t))advance(false);      // away: the app was closed as he left
        else if(complete(t)){keep(t);advance(false);}
        else {stand(false);mark();}
    }
    private boolean linked() {
        return lift.phase!=LiftState.Phase.LOST && lift.phase!=LiftState.Phase.CONNECTING && lift.phase!=LiftState.Phase.CLOSED;
    }

    // ---- weight and modes, only while weight is off

    private void change(LiftIntent i) {
        LiftTurn t=target();
        if(on || stage==Stage.LIFTING){say(WEIGHT_OFF_FIRST);return;}
        if(t==null || stage==Stage.PAUSED)return;
        if(t==turn() && t.test>0 && !t.parts.isEmpty()){again();t=turn();}      // one try of the weight test, one weight
        if(i.kind==LiftIntent.Kind.MODES){if(!modes(t,(Modes)i.data))return;}
        else {
            LoadSpec s=i.kind==LiftIntent.Kind.STEP_WEIGHT?WeightRule.step(t.spec,t.modes,t.rules.bar,i.value,cap())
                    :WeightRule.at(i.value,t.modes,t.rules.bar,cap());
            if(cap()<LoadSpec.MAX && (i.kind==LiftIntent.Kind.STEP_WEIGHT?i.value>0 && s.dial()<=t.spec.dial():s.dial()<i.value))say(limit());
            if(t.changedByHand && s.equals(t.spec))return;
            t.spec=s;t.changedByHand=true;t.effort=WeightRule.total(s,LiftWeights.reps(t));
        }
        if(t==turn()){news=true;if(due())load();}
        else host.cue(Cue.WEIGHT_SET,t);
        dirty=true;
    }
    /** The turn whose weight the dial shows: during a rest already the next one. */
    private LiftTurn target() {
        LiftTurn t=turn();
        if(!t.onMachine())t=upNext();
        return t!=null && t.onMachine()?t:null;
    }
    /** The help of the motor holds for this movement until the person chooses again. The added weight goes on to the next sets as long as
     *  the plan wants the same for them. */
    private boolean modes(LiftTurn t,Modes m) {
        if(t.spring()){say("A spring has no weight modes");return false;}
        JSONObject about=host.movement(t.movementId);      // the page may still know the rules of the movement before
        if(t.planned.spotter==LoadSpec.DROP && m.spotter!=LoadSpec.DROP){say("This is a drop set");return false;}
        if(about!=null) {
            for(LiftSheet.Mode k:LiftSheet.Mode.values())if(LiftSheet.has(m,k) && !LiftSheet.has(t.modes,k) && !LiftSheet.allowed(about,k)) {
                say("Not available for this movement");
                return false;
            }
            if(m.flex>0 && m.curve!=LiftSheet.curve(about))m=new Modes(0,0,m.flex,LiftSheet.curve(about),m.spotter);
        }
        if(m.flex>0 && !ModeLock.curve(m.curve,w.simulated)) {
            m=new Modes(0,0,0,m.curve,m.spotter);
            say(LiftPlan.CURVE);
        }
        if(m.spotter!=t.modes.spotter)helps.put(place(t),m.spotter);
        set(t,m);
        LiftTurn like=t;
        for(LiftTurn o:turns.subList(turns.indexOf(t)+1,turns.size()))if(later(t,o) && (FreeLift.is(w) || LiftWeights.together(t,o))) {
            set(o,with(adds(like.modes,like.planned) || !(alike(like.modes,o.planned) || alike(like.planned,o.planned))?o.planned:like.modes,o.modes.spotter));
            like=o;
        }
        for(LiftTurn o:turns)helped(o);
        return true;
    }
    /** What each person chose as help, by movement and block; in a free lift by movement. */
    private final Map<String,Integer> helps=new HashMap<>();
    private String place(LiftTurn t){return t.lifter+" "+t.movementId+(FreeLift.is(w)?"":" "+t.block);}
    /** That choice wins over the plan. Only a planned drop set stays one. */
    private void helped(LiftTurn t) {
        Integer help=helps.get(place(t));
        if(help!=null && t.onMachine() && t.status!=LiftTurn.Status.DONE && t.planned.spotter!=LoadSpec.DROP)set(t,with(t.modes,help));
    }
    private static Modes with(Modes m,int help){return m.spotter==help?m:new Modes(m.ecc,m.chains,m.flex,m.curve,help);}
    /** The same weight is added. */
    private static boolean adds(Modes a,Modes b){return a.ecc==b.ecc && a.chains==b.chains && a.flex==b.flex;}
    private static boolean alike(Modes a,Modes b){return a.ecc>0==b.ecc>0 && a.chains>0==b.chains>0;}
    /** Another setting for the same effort: with more on top the base goes down. */
    private void set(LiftTurn t,Modes m) {
        Modes was=t.modes;
        if(same(was,m))return;
        t.modes=m;
        boolean open=m.spotter==LoadSpec.DROP || (t.goal==0 && t.seconds==0);
        if(open!=t.openEnded && t.kind==LiftTurn.Kind.REPS) {
            RepRules r=t.rules;
            t.openEnded=open;
            t.rules=new RepRules(r.startsLow,r.together,r.alternating,r.counts,r.smallRange,r.bar,open?0:t.goal);
        }
        if(adds(was,m) && was.curve==m.curve)t.spec=new LoadSpec(t.spec.base,t.spec.ecc,t.spec.rom,t.spec.romMode,m.spotter);
        else if(t.suggested>0 && !t.changedByHand)t.spec=LiftWeights.spec(t,cap());
        else t.spec=WeightRule.spec(t.effort>0?t.effort:WeightRule.total(t.spec,LiftWeights.reps(t)),LiftWeights.reps(t),m,t.rules.bar,cap());
    }
    static boolean same(Modes a,Modes b) {
        return a.ecc==b.ecc && a.chains==b.chains && a.flex==b.flex && a.curve==b.curve && a.spotter==b.spotter;
    }
    private String limit(){return "Weight limit: "+WeightLimit.name(cap())+" per arm";}
    private int cap(){int c=motor.cap();return c==0?LoadSpec.MAX:c;}

    /** The setting of a new turn: what this person just used, or what the server said for it, or 5 lb until it answers. */
    private void weigh(LiftTurn t) {
        LiftTurn done=null;                                // exchanged back: this movement was lifted in this workout already
        for(LiftTurn o:turns)if(o.status==LiftTurn.Status.DONE && !o.parts.isEmpty() && later(o,t) && (t.warmUp || !o.warmUp)
                && (done==null || o.endedWallMs>=done.endedWallMs))done=o;
        if(done!=null){LiftWeights.carry(done,t,cap());sure.add(t.id);return;}
        t.spec=LiftWeights.spec(t,cap());
    }
    /** Answer of the home server. A weight set by hand stays, and after the first set of a movement the app carries the weight itself. */
    void suggested(int turnId,double totalLb){if(totalLb>0)sure.add(turnId);guessed(turnId,totalLb);}
    /** A weight from an earlier answer, while the home server cannot be asked. It is asked again after the next set. */
    void guessed(int turnId,double totalLb) {
        LiftTurn t=turn(turnId);
        if(totalLb>0 && untouched(t))set(t,totalLb);
    }
    /** The server was asked and knows no weight for this set: 5 lb, whatever is remembered here. */
    void unknown(int turnId) {
        LiftTurn t=turn(turnId);
        if(t!=null && t.spring())offline(turnId);        // an older server says nothing about levels
        else if(untouched(t)){sure.add(turnId);set(t,-1);offer(t);}
    }
    /** The home server could not be asked: what this person lifted here last time. An answer it gave before stays. */
    void offline(int turnId) {
        LiftTurn t=turn(turnId);
        if(untouched(t) && t.suggested<=0 && !sure.contains(turnId))guessed(turnId,Records.guess(w,t));
        offer(t);
    }
    /** Nobody knows a weight for this movement: the test may find one. */
    private void offer(LiftTurn t){if(t!=null && t.test==WeightTest.NONE && cap()>LoadSpec.MIN && !FreeLift.is(w) && WeightTest.fits(t) && !lifted(t)){t.test=WeightTest.OFFER;publish();}}
    /** Recovery weight for a movement on or off, before its first set. A weight set by hand stays. */
    void light(String movementId,boolean recovery) {
        for(LiftTurn t:turns)if(t.onMachine() && t.movementId.equals(movementId) && t.light!=recovery && t.status==LiftTurn.Status.OPEN && t.parts.isEmpty() && !(t==turn() && on)) {
            int was=t.percent;
            t.light(recovery);
            dirty=true;
            if(t.suggested>0 && untouched(t))set(t,t.suggested*t.percent/was);
        }
        publish();
    }
    private boolean untouched(LiftTurn t) {
        return t!=null && t.onMachine() && t.status!=LiftTurn.Status.DONE && !t.changedByHand && t.parts.isEmpty() && !lifted(t) && !FreeLift.light(w,t)
                && !(t==turn() && on);
    }
    private void set(LiftTurn t,double totalLb) {
        t.suggested=totalLb;
        if(totalLb>0)t.test=WeightTest.NONE;           // the answer came late: a weight is known
        LoadSpec s=LiftWeights.spec(t,cap()),was=t.spec;
        t.spec=s;
        if(!s.equals(was) && t==turn() && due()) {
            boolean up=was!=null && (s.base>was.base || s.peak()>was.peak() || s.dial()>was.dial());     // springs differ in the level alone
            // Somebody may be about to press for the old number: 5 lb, the new one on the dial for a moment, then its weight.
            if(up && !rising && lift!=null && lift.phase==LiftState.Phase.READY && lift.token==t.id){rising=news=true;motor.neutral();}
            if(!rising)load();
            else if(up)askedAt=host.now();                 // watch() loads it; a second answer shows as long
        }
        dirty=true;
        publish();
    }
    private boolean lifted(LiftTurn t) {
        for(LiftTurn o:turns)if(o!=t && o.status==LiftTurn.Status.DONE && o.onMachine() && !o.parts.isEmpty() && o.lifter==t.lifter
                && o.movementId.equals(t.movementId) && (t.warmUp || !o.warmUp))return true;
        return false;
    }
    private void ask(List<LiftTurn> of) {
        List<LiftTurn> unknown=new ArrayList<>();
        for(LiftTurn t:of)if(t.onMachine() && !sure.contains(t.id) && !t.changedByHand && t.status==LiftTurn.Status.OPEN && t.parts.isEmpty() && !FreeLift.light(w,t))unknown.add(t);
        if(!unknown.isEmpty())host.refreshWeights(w,turns,unknown);
    }

    // ---- the weight itself

    @Override public void lift(LiftState s) {
        lift=s;
        if(s.phase!=LiftState.Phase.FAULT)tappedAt=-TAPPED_MS;      // the tap has ended that fault: the next one is a new one
        // Weight belongs to a set that is on the screen, with the setting of that set. Any other goes off at once.
        if(s.phase==LiftState.Phase.ON && !(s.token==turn().id && same(s.spec,turn().spec) && (due() || stage==Stage.LIFTING && on)) && !stale && host.now()-offAt>=OFF_AGAIN_MS) {
            offAt=host.now();
            motor.off(LiftState.Who.APP);
        }
        if(stage!=Stage.FINISHED) {
            boolean now=s.phase==LiftState.Phase.ON && s.token==turn().id && (on || due() && same(s.spec,turn().spec));
            if(!now)stale=false;
            else if(!on && !stale)began();
            if(!on || linked())cutAt=-1;
            else if(cutAt<0)cutAt=host.now();
            // Weight was on, but the handles never left the trainer. The motor link counts nothing then and tells of no stretch.
            if(on && s.racked && s.phase!=LiftState.Phase.ON)stretch(turn().id,nothing());
            if(on && s.token==turn().id){counted(s.reps);tips.moved(turn().reps()+open.size());}
            if(filling && on && s.token==turn().id && full(s)){filling=false;host.cue(Cue.WEIGHT_FULL,turn());}
            if(news && s.phase==LiftState.Phase.READY && s.token==turn().id && s.spec!=null && turn().spec.dial()==s.spec.dial()) {
                news=false;host.cue(Cue.WEIGHT_SET,turn());
            }
            // As long as the motor link says it, and the word about a tilted bar only while the set is not done.
            if(!s.note.isEmpty()) {
                if(!s.note.equals(told)){if(!s.note.equals(MotorLink.TILTED) || turn().rules.goal==0 || count<turn().rules.goal)say(s.note);}
                else if(notice.equals(told))noticeEnds=Math.max(noticeEnds,host.now()+NOTE_MS);
            }
            told=s.note;
            watch();
        }
        publish();
    }
    @Override public void rep(int token,RepResult rep) {
        LiftTurn t=turn();
        if(token!=t.id || stage==Stage.FINISHED)return;
        if(!on) {
            if(!due())return;
            began();
        }
        if(before!=null)replaceOld(t,rep);else journal.rep(t,rep);
        List<RepResult> more=new ArrayList<>(open);
        more.add(rep);
        open=more;
        tips.rep(rep);
        List<String> had=records;
        records=Records.earned(w,turns,t,open);
        if(!had.containsAll(records))host.cue(Cue.RECORD,t);
        counted(rep.number);
        volume=volumes();
        publish();
    }
    @Override public void stretch(int token,SetResult result) {
        LiftTurn t=turn();
        if(token!=t.id || stage==Stage.FINISHED)return;
        if(!on) {                                      // shorter than one pass of the main loop
            if(!due() || !same(result.spec,t.spec))return;
            began();
        }
        tips.over(t,t.reps()+open.size());
        on=filling=false;
        stale=lift!=null && lift.phase==LiftState.Phase.ON && lift.token==token;    // docked: the rack is still on its way
        if(!result.reps.isEmpty() || (hold(t) && result.activeMs>=HOLD_MS) || (t.seconds>0 && !t.parts.isEmpty() && inTime(t,result.activeMs))) {
            replaceOld(t);
            for(SetResult p:t.parts)result.oneRepMax=Math.max(result.oneRepMax,p.oneRepMax);
            t.parts.add(result);
        }
        open=NONE;count=t.reps();volume=volumes();
        Runnable wish=after;
        after=null;ending=false;
        if(wish!=null) {
            wish.run();
            if(stage!=Stage.LIFTING){publish();return;}
        }                                              // else it changed nothing, and this is a weight-off like any other
        host.cue(stage==Stage.LIFTING && complete(t)?Cue.SET_END:Cue.WEIGHT_OFF,t);
        if(stage==Stage.LIFTING)stopped(t);             // paused or in trouble: a tap goes on
        else mark();
    }
    /** Weight is off: nothing done yet, done, or more to come. */
    private void stopped(LiftTurn t) {
        if(t.parts.isEmpty() || t.test>0)clock(Stage.READY,0);        // the weight test waits for an answer, not for a clock
        else if(complete(t)){keep(t);advance(true);publish();return;}
        else clock(Stage.SHORT,SHORT_MS);
        mark();
    }
    /** The motor brings the weight up within about a second: only now all of it is there. A spring has no one weight. */
    private static boolean full(LiftState s) {
        MotorSample m=s.sample;
        return m!=null && !m.racked && s.phase==LiftState.Phase.ON && s.spec!=null && m.base>=s.spec.base/10.0-.5
                && m.total>=m.base+m.ecc+m.rom-m.spotted-.5;
    }
    private SetResult nothing() {
        SetResult r=new SetResult();
        r.end=SetResult.End.WEIGHT_OFF;r.spec=turn().spec;r.reps=NONE;
        r.beginWallMs=r.endWallMs=host.wall();r.beginMs=r.endMs=host.now();
        return r;
    }
    private void began() {
        record();
        LiftTurn t=turn();
        on=true;stale=false;open=NONE;last=t.lifter;filling=!t.spring();
        if(t.test==WeightTest.FOUND)t.test=WeightTest.NONE;
        records=Records.earned(w,turns,t,NONE);            // none, or those of its first part
        if(t.beganWallMs==0)t.beganWallMs=host.wall();
        if(stage==Stage.READY || stage==Stage.GAP || stage==Stage.SHORT)
            clock(Stage.LIFTING,t.seconds>0?Math.max(t.seconds*1000L-heldMs(t),1):0);
        // The first rep may reach disk before the delayed dial checkpoint.
        if(dirty && before==null)checkpoint();
        tips.began(t);
        host.cue(Cue.WEIGHT_ON,t);
    }
    private void counted(int reps) {
        if(reps<=count)return;
        int goal=goal(),was=count;
        count=reps;
        if(goal==0)return;
        if(was<goal && reps>=goal)host.cue(Cue.GOAL,turn());
        else if(goal-reps==1)host.cue(Cue.ONE_LEFT,turn());
        else if(goal-reps==2)host.cue(Cue.TWO_LEFT,turn());
    }
    private int goal(){LiftTurn t=turn();return t.test>0?WeightTest.reps(t):t.rules.goal;}
    private static long heldMs(LiftTurn t){long ms=0;for(SetResult p:t.parts)ms+=p.activeMs;return ms;}
    /** Nothing to count: a plank against the cable, by the clock or, in a free lift, as long as it lasts. */
    private static boolean hold(LiftTurn t){return t.kind==LiftTurn.Kind.TIMED || !t.rules.counts;}
    /** With this much more the clock of the set is at 0, however short it was. */
    private static boolean inTime(LiftTurn t,long more){return heldMs(t)+more+CLOSE_MS>=t.seconds*1000L;}
    private static boolean complete(LiftTurn t) {
        int reps=t.reps();
        if(t.test>0)return false;
        boolean time=t.seconds>0 && inTime(t,0);
        if(t.kind==LiftTurn.Kind.TIMED)return time;
        if(hold(t))return heldMs(t)>=HOLD_MS;
        return reps>0 && (t.openEnded || reps>=t.goal || time);
    }
    private boolean mayTurnOn() {
        LiftTurn t=turn();
        return due() && !on
                && motor.cap()>0 && lift!=null && lift.phase==LiftState.Phase.READY && lift.mayTurnOn && lift.token==t.id
                && same(lift.spec,t.spec);             // the number on the dial is the one that is loaded
    }

    /** This turn's setting belongs in the motor now, and only now may its weight come on. */
    private boolean due(){return turn().onMachine() && (stage==Stage.READY || stage==Stage.GAP || stage==Stage.SHORT);}

    /** What follows from the state of the motor alone: hand-over, trouble, a setting that never arrived. */
    private void watch() {
        LiftTurn t=turn();
        if(!t.onMachine() || stage==Stage.PAUSED || stage==Stage.TROUBLE || stage==Stage.FINISHED)return;
        boolean blind=blind();
        if(!blind && lift==null)return;
        if(blind || linked())linkedAt=host.now();
        if(!blind && (lift.phase==LiftState.Phase.LOST || faulty() || host.now()-linkedAt>SILENT_MS)) {     // a trainer that never answers is trouble, too
            trouble();
        } else if(stage==Stage.HANDOVER && !runs) {
            if(!blind && lift.phase!=LiftState.Phase.NEUTRAL)return;
            last=BETWEEN_LIFTERS;                         // navigating to another side cannot count as taking the handles
            clock(Stage.HANDOVER,GAP_MS);                  // still 5 lb: a press of the one who just finished must not bring the other's weight
            host.cue(Cue.TURN,t);
            mark();
        } else if(!blind && !on && due() && lift.phase==LiftState.Phase.NEUTRAL && host.now()-askedAt>ASK_AGAIN_MS)load();
    }

    // ---- clocks

    void tick() {
        if(stage==Stage.FINISHED)return;
        long now=host.now();
        if(runs) {
            long rest=ends-now;
            int s=(int)((rest+999)/1000);
            boolean loud=stage==Stage.REST || stage==Stage.GET_READY || stage==Stage.CLOCK || stage==Stage.LIFTING;
            if(loud && rest>0 && s<=3 && s!=ticked){ticked=s;host.cue(Cue.TICK,turn());}
            if(rest<=0)expired();
        }
        if(tips.tick(turn(),runs?ends-now:0))publish();
        giveUp();
        watch();
        if(now-wroteAt>=(dirty?WRITE_MS:runs && clocked(stage)?CLOCK_MS:Long.MAX_VALUE))mark();
        else if(talking && now>=noticeEnds){talking=false;notice="";publish();}
        else if(since>=0 && sessionMs()/1000!=shownSecond)publish();
    }
    private long shownSecond;
    private void expired() {
        LiftTurn t=turn();
        switch(stage) {
            case REST:host.cue(Cue.GO,t);settle(true);advance(false);break;
            case GET_READY:
                host.cue(Cue.SET_START,t);
                t.beganWallMs=host.wall();
                clock(Stage.CLOCK,t.seconds*1000L);
                mark();
                break;
            case CLOCK:host.cue(Cue.SET_END,t);t.parts.add(timer());keep(t);advance(true);break;
            case SHORT:host.cue(Cue.SET_END,t);keep(t);advance(true);break;
            case GAP:clock(Stage.READY,0);mark();break;
            case HANDOVER:last=t.lifter;clock(Stage.READY,0);load();mark();break;
            case LIFTING:if(!rang){rang=true;host.cue(Cue.GOAL,t);}break;     // the lifter ends it, the clock goes on
            default:
        }
        publish();
    }
    private void clock(Stage s,long ms) {
        stage=s;runs=ms>0;ends=runs?host.now()+ms:0;
        clockFrom=host.now();clockRan=0;ticked=0;rang=false;
    }
    private void stopClock(){clockRan=ranMs();runs=false;}
    private long ranMs(){return clockRan+(runs?host.now()-clockFrom:0);}
    private static boolean clocked(Stage s){return s==Stage.REST || s==Stage.GET_READY || s==Stage.CLOCK;}
    private long sessionMs(){return ran+(since<0?0:host.now()-since);}

    // ---- changes of the plan

    private void swap(LiftPlan.Swap s) {
        if(on){say("Turn weight off to swap");return;}
        if(s==null || s.movement==null || s.movementId==null)return;
        if(FreeLift.is(w)){another(s);return;}
        LiftTurn cur=turn();
        if(s.fromTurn==0)s.fromTurn=cur.id;
        List<LiftTurn> old=turns,now=LiftPlan.swap(old,s,w.simulated,ids+1,gone,host::movement);
        if(now==old)return;
        List<LiftTurn> added=new ArrayList<>(now);
        added.removeAll(old);
        for(LiftTurn t:added){ids=Math.max(ids,t.id);if(t.onMachine()){weigh(t);helped(t);}}
        List<LiftTurn> left=new ArrayList<>(added);
        for(LiftTurn o:old)if(!now.contains(o)) {
            LiftTurn in=null;
            for(LiftTurn t:left)if(t.setId.equals(o.setId) && (in==null || (in.lifter!=o.lifter && t.lifter==o.lifter)))in=t;
            left.remove(in);
            if(o==cur && before!=null)continue;            // the row in the journal is still the older try
            journal.replace(o,in);
        }
        for(LiftTurn t:left)journal.add(t);
        turns=now;
        at=now.indexOf(cur);
        if(at<0) {
            // The list opens at the first unfinished row, including earlier skipped sides and partners.
            LiftTurn match=null;
            for(LiftTurn t:added)if(t.setId.equals(cur.setId)) {
                if(match==null || t.lifter==cur.lifter && (match.lifter!=cur.lifter || t.side==cur.side))match=t;
            }
            at=now.indexOf(match);
            stand(false);
        } else if(cur.movementId.equals(movement(old,s.fromTurn)) && !cur.parts.isEmpty())next();   // these reps stay with the old movement
        ask(added);
        mark();
    }
    /** Free lift: the sets so far stay, the next one is another movement. */
    private void another(LiftPlan.Swap s) {
        if(s.movementId.equals(turn().movementId))return;
        if(!FreeLift.fits(s.movement)){say("Free lift is for movements with weight");return;}
        settle(false);
        List<LiftTurn> old=turns;
        turns=FreeLift.change(old,s,w,gone,ids+1);
        List<LiftTurn> added=new ArrayList<>(turns);
        added.removeAll(old);
        for(LiftTurn t:added){ids=Math.max(ids,t.id);weigh(t);helped(t);}
        if(begun) {
            for(LiftTurn t:added)journal.add(t);
            for(LiftTurn o:old)if(!turns.contains(o))journal.replace(o,null);
        }
        at=turns.indexOf(added.get(0));
        stand(false);
        ask(added);
        mark();
    }
    private static String movement(List<LiftTurn> all,int id){for(LiftTurn t:all)if(t.id==id)return t.movementId;return "";}

    private void join(Household.Member m) {
        if(m==null || Arrays.asList(w.uids).contains(m.uid))return;
        if(w.uids.length>1){say("Two people can train together");return;}
        int n=w.uids.length;
        Workout now=new Workout(w.sessionId,and(w.uids,m.uid),and(w.profileIds,m.profileId),and(w.names,m.name),
                and(w.activityIds,UUID.randomUUID().toString()),w.detail,w.kind,w.beganWallMs,w.simulated);
        boolean rest=turn().kind==LiftTurn.Kind.REST;
        if(rest)settle(true);                              // with two people nobody waits
        LiftTurn cur=turn();
        List<LiftTurn> old=turns;
        turns=LiftPlan.join(old,now,ids+1);
        if(before!=null)before.rows=Arrays.copyOf(before.rows,n+1);
        List<LiftTurn> added=new ArrayList<>(turns);
        added.removeAll(old);
        w=now;
        for(LiftTurn t:added){ids=Math.max(ids,t.id);if(t.onMachine())weigh(t);}
        at=turns.indexOf(cur);
        gone=Arrays.copyOf(gone,n+1);volume=volumes();
        dirty=false;wroteAt=host.now();
        if(begun)journal.joined(w,turns,save());
        Records.want(w,host.now());
        ask(added);
        if(rest)advance(false);                         // writes its own checkpoint
    }
    private static String[] and(String[] a,String b){String[] c=Arrays.copyOf(a,a.length+1);c[a.length]=b;return c;}

    private void leave(int who,LiftState.Who from) {
        if(who<0 || who>=gone.length || gone[who])return;
        int here=0;
        for(boolean g:gone)if(!g)here++;
        if(here<2){finish(false,from);return;}
        boolean mine=turn().lifter==who;
        if(mine && on){ending=true;whenOff(from,()->leave(who,from));return;}
        if(mine)settle(true);
        for(LiftTurn t:turns)if(t.status==LiftTurn.Status.OPEN) {
            if(t.lifter==who){if(t.parts.isEmpty())t.status=LiftTurn.Status.SKIPPED;else keep(t);}
            else if(t.lifter==LiftTurn.EVERYONE){t.rows=t.rows.clone();t.rows[who]=null;}
        }
        gone[who]=true;
        if(begun)journal.finish(who,endWall(),measured(who)?null:"NoCompletedSets");
        if(mine)advance(false);
        else mark();
    }

    private void finish(boolean discard,LiftState.Who from) {
        if(on && stage!=Stage.TROUBLE){ending=true;whenOff(from,()->end(discard));return;}
        if(on) {                                           // the link is gone: save what was counted
            lostStretch(turn());
            motor.off(from);
        }
        end(discard);
    }
    private void end(boolean discard) {
        settle(true);
        for(LiftTurn t:turns)if(t.status==LiftTurn.Status.OPEN) {
            if(t.parts.isEmpty())t.status=LiftTurn.Status.SKIPPED;else keep(t);
        }
        ran=sessionMs();since=-1;
        clock(Stage.FINISHED,0);
        motor.neutral();
        if(!begun){publish();return;}
        journal.checkpoint(save());
        if(!discard) {
            Records.finished(w,turns);
            for(int i=0;i<gone.length;i++)if(measured(i))Recipes.saved(w.detail,w.uids[i]);
        }
        long wall=endWall();
        List<Integer> who=new ArrayList<>();
        List<String> why=new ArrayList<>();
        for(int i=0;i<gone.length;i++)if(!gone[i]){who.add(i);why.add(!measured(i)?"NoCompletedSets":discard?"UserChoice":null);}
        journal.finish(who,wall,why);                          // together: a kill in between would leave half a workout open
        publish();
    }
    private boolean measured(int who) {
        for(LiftTurn t:turns)if(t.kind!=LiftTurn.Kind.REST && !t.parts.isEmpty() && who<t.rows.length && t.rows[who]!=null)return true;
        return false;
    }
    /** A workout found again after half a day ended with its last set. */
    private long endWall() {
        long end=w.beganWallMs,now=host.wall();
        for(LiftTurn t:turns)end=Math.max(end,t.endedWallMs);
        return now-end>ABANDONED_MS?end:now;
    }

    void heart(int lifter,int bpm) {
        if(lifter>=0 && lifter<gone.length && !gone[lifter] && bpm>=30 && bpm<=240 && stage!=Stage.FINISHED && begun)journal.heart(lifter,host.wall(),bpm);
    }

    /** Active calories of the whole workout so far, as the watch counts them. */
    void energy(int lifter,double kcal) {
        if(lifter>=0 && lifter<gone.length && !gone[lifter] && kcal>0 && stage!=Stage.FINISHED && begun)journal.energy(lifter,kcal);
    }

    // ---- small things

    private LiftTurn turn(){return turns.get(at);}
    private LiftTurn turn(int id){int i=index(id);return i<0?null:turns.get(i);}
    private int index(int id){for(int i=0;i<turns.size();i++)if(turns.get(i).id==id)return i;return -1;}
    private List<LiftTurn> with(int i,LiftTurn t){List<LiftTurn> a=new ArrayList<>(turns);a.set(i,t);return a;}
    private LiftTurn upNext() {
        for(int i=at+1;i<turns.size();i++) {
            LiftTurn t=turns.get(i);
            if(t.status==LiftTurn.Status.OPEN && t.kind!=LiftTurn.Kind.REST && !away(t))return t;
        }
        return null;
    }
    private int[] volumes() {
        double[] sum=new double[w.uids.length];
        for(LiftTurn t:turns)if(t.lifter>=0)for(SetResult p:t.parts)sum[t.lifter]+=p.volume;
        for(RepResult r:open)sum[turn().lifter]+=turn().spec.isSpring()?r.averageWeight:r.volume;     // about what the end will say
        int[] all=new int[sum.length];
        for(int i=0;i<all.length;i++)all[i]=(int)Math.round(sum[i]);
        return all;
    }
    private void say(String text){notice=text;talking=true;noticeEnds=host.now()+NOTICE_MS;}
    /** A step worth keeping: write it and show it. */
    private void mark(){checkpoint();publish();}
    private void checkpoint() {
        dirty=false;wroteAt=host.now();
        if(begun)journal.checkpoint(save());
    }
    private void publish(){host.changed(view());}

    /** Asked with every picture of the workout, so the answer is kept until something changes. */
    private boolean likely(LiftTurn t) {
        int news=Records.news();
        if(t!=likelyTurn || t.spec!=likelySpec || turns!=likelyIn || news!=likelyNews) {
            likelyTurn=t;likelySpec=t.spec;likelyIn=turns;likelyNews=news;
            likely=Records.likely(w,turns,t);
        }
        return likely;
    }
    private LiftTurn likelyTurn;
    private LoadSpec likelySpec;
    private List<LiftTurn> likelyIn;
    private int likelyNews;
    private boolean likely;

    LiftView view() {
        LiftTurn t=turn(),dial=target();
        LiftView v=new LiftView();
        v.stage=stage;v.token=t.id;v.turn=t;v.next=upNext();v.turns=turns;v.workout=w;v.lifter=t.lifter;v.gone=gone.clone();
        v.weightOn=on || (lift!=null && lift.phase==LiftState.Phase.ON);
        v.mayTurnOn=mayTurnOn();v.unread=unread();
        v.mayChangeWeight=dial!=null && !on && stage!=Stage.LIFTING && stage!=Stage.PAUSED && stage!=Stage.TROUBLE && stage!=Stage.FINISHED;
        v.blocked=!t.onMachine() || v.mayTurnOn || on?"":blind()?NOT_HERE:lift==null || !linked()?WAIT:lift.blocked;
        v.notice=!notice.isEmpty()?notice:stage==Stage.HANDOVER && !runs && lift!=null && !lift.racked?SWITCH
                :lift!=null && !blind() && (stage==Stage.TROUBLE || lift.phase==LiftState.Phase.LOST || faulty())?LiftPause.plain(lift.problem):!LiftPlan.note(t).isEmpty()?LiftPlan.note(t)
                :stage==Stage.READY && !on && motor.cap()>0 && LiftWeights.cut(t,cap())?limit():"";
        if(dial!=null) {
            int k=dial.rules.bar?2:1;
            v.weight=dial.spec.dial()*k;v.added=(dial.spec.ecc+dial.spec.rom)*k;
            if(v.weightOn && lift!=null)v.dial=dial.spec.isSpring()?dial.spec.level:lift.shown*k;       // also in the moment between the end of a set and weight-off
        }
        v.reps=count;v.goal=goal();
        v.clockRuns=runs;
        v.clockEndsMs=runs?ends:stage==Stage.PAUSED && left>0?host.now()+left:0;
        v.sessionMs=sessionMs();shownSecond=v.sessionMs/1000;
        v.volume=volume;
        List<RepResult> reps=new ArrayList<>();
        for(SetResult p:t.parts)reps.addAll(p.reps);
        reps.addAll(open);
        v.graph=Collections.unmodifiableList(reps);
        v.lastRep=reps.isEmpty()?null:reps.get(reps.size()-1);
        v.records=records;v.record=!on && dial!=null && likely(dial);
        v.lift=lift;tips.show(v);
        return v;
    }
}
