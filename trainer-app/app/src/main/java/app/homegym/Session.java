package app.homegym;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import app.homegym.Model.Entry;
import app.homegym.Model.Move;
import app.homegym.Model.Plan;
import app.homegym.Model.Record;
import app.homegym.Model.Roster;

/** Single-threaded workout. The set log determines the current turn. */
final class Session {
    // Only for an unperformed, weighted household step. It cannot become a
    // measured load or enter a simulator turn before explicit weight entry.
    static final int NEEDS_WEIGHT = -1;
    static final int MIN_WEIGHT = 1;
    static final int MAX_WEIGHT = 100;

    private Record state;
    interface Clock { long elapsedMs(); }
    private final Clock clock;
    private long segmentStartNs;
    private boolean awaitingWeight;

    private long nowNs() {
        return clock==null ? System.nanoTime() : clock.elapsedMs()*1_000_000L;
    }

    private Session(Record initial,Clock clock) {
        state = initial;
        this.clock=clock;
        segmentStartNs=nowNs();
    }

    static Session start(Plan plan, String[] owners, int[][] defaults, long nowMs) {
        validatePlan(plan, owners, defaults,false);
        return begin(plan,owners,defaults,nowMs,null,null);
    }

    static Session startHousehold(Plan plan,Household.Member[] owners,int[][] defaults,long nowMs,boolean recording) {
        return startHousehold(plan,owners,defaults,nowMs,recording,null);
    }

    static Session startHousehold(Plan plan,Household.Member[] owners,int[][] defaults,long nowMs,
                                  boolean recording,Clock clock) {
        if(owners==null || owners.length<1 || owners.length>2 || nowMs<=0)
            throw new IllegalArgumentException("Invalid household session");
        String[] names=new String[owners.length],uids=new String[owners.length];
        String[] profiles=new String[owners.length],activities=new String[owners.length];
        for(int i=0;i<owners.length;i++) {
            Household.Member member=owners[i];
            if(member==null)throw new IllegalArgumentException("Missing lifter");
            names[i]=member.name;
            uids[i]=member.uid;
            profiles[i]=member.profileId;
            activities[i]=UUID.randomUUID().toString();
        }
        validatePlan(plan,names,defaults,true);
        int[][] targets=new int[defaults.length][];
        for(int owner=0;owner<defaults.length;owner++) {
            targets[owner]=defaults[owner].clone();
            for(int step=0;step<plan.moves.length;step++)if(plan.moves[step].unweighted)targets[owner][step]=0;
        }
        if(recording && (blank(plan.id) || blank(plan.recipeDigest)))
            throw new IllegalArgumentException("Missing workout recipe identity");
        return begin(plan,names,targets,nowMs,new Roster(uids,profiles,activities,recording),clock);
    }

    private static Session begin(Plan plan,String[] names,int[][] defaults,long nowMs,Roster roster,Clock clock) {
        Session session=new Session(new Record(UUID.randomUUID().toString(),plan,names,defaults,nowMs,0,
                Collections.<Entry>emptyList(),0,false,-1,-1,-1,-1,-1,-1,roster,false,nowMs,0),clock);
        if(defaults[0][0]==NEEDS_WEIGHT)session.awaitRequiredWeight();
        return session;
    }

    static Session restore(Record saved) {
        return restore(saved,null);
    }

    static Session restore(Record saved,Clock clock) {
        if (saved == null || blank(saved.id)) throw new IllegalArgumentException("Missing session");
        validatePlan(saved.plan, saved.owners, saved.weights,saved.roster!=null);
        validateProgress(saved,false);
        validateIdentity(saved);
        // Process death or reopening must always require an explicit resume.
        return new Session(copy(saved,saved.entries,saved.reps,!saved.complete(),saved.finishedMs,
                saved.turnStartedMs,saved.turnActiveMs),clock);
    }

    Record snapshot() {
        return copy(state,state.entries,state.reps,state.paused,state.finishedMs,state.turnStartedMs,turnTime());
    }

    // Never persist a monotonic timestamp. A reopened turn starts a new segment after explicit resume.
    private long turnTime() {
        if(!active() || state.turnStartedMs==0)return state.turnActiveMs;
        long ns=nowNs()-segmentStartNs;
        // Preserve a measured sub-millisecond interval at the wire's smallest precision.
        return state.turnActiveMs+(ns>0?Math.max(1,ns/1_000_000L):0);
    }
    private long lastFinish() {
        long last=state.entries.isEmpty()?state.startedMs:state.entries.get(state.entries.size()-1).finishedMs;
        return Math.max(last,state.startedMs+state.activeMs+state.restMs);
    }
    private void beginTurn(long nowMs) {
        if(state.turnStartedMs!=0)return;
        state=copy(state,state.entries,state.reps,false,0,Math.max(lastFinish(),nowMs),state.turnActiveMs);
        segmentStartNs=nowNs();
    }

    /** Only the visible countdown supplies deltas. Never infer rest from a wall-clock gap. */
    void addRest(long millis) {
        if(!state.paused || state.complete() || awaitingWeight || state.entries.isEmpty() || state.reps!=0
                || state.turnStartedMs!=0 || millis<=0 || millis>3_600_000L
                || millis>Integer.MAX_VALUE*1000L-state.restMs)return;
        state=copy(state,state.entries,0,true,0,0,0,state.restMs+millis);
    }

    // A mandatory keypad precedes the turn, even when the simulator requires
    // a replacement for a known load. Keep the suggested value and all prior sets.
    void awaitRequiredWeight() {
        if(!active() || state.reps!=0 || state.plan.moves[state.move()].unweighted)return;
        awaitingWeight=true;
        if(state.turnStartedMs!=0)state=copy(state,state.entries,0,false,0,0,0);
    }

    void adjust(int deltaLb) {
        adjust(deltaLb,System.currentTimeMillis());
    }

    void adjust(int deltaLb,long nowMs) {
        if (!active() || state.reps != 0) return;
        if(state.plan.moves[state.move()].unweighted)return;
        int[] loads = state.weights[state.owner()];
        int move = state.move();
        boolean first=loads[move]==NEEDS_WEIGHT;
        long requested = (long) loads[move] + deltaLb;
        loads[move] = (int) Math.max(MIN_WEIGHT, Math.min(MAX_WEIGHT, requested));
        if(first) {
            // Only identical future prescriptions still missing a weight for this
            // lifter. Never replace another participant, a saved edit, or a drop set.
            Move chosen=state.plan.moves[move];
            for(int i=move+1;i<loads.length;i++) {
                Move next=state.plan.moves[i];
                if(loads[i]==NEEDS_WEIGHT && chosen.sharesStart(next))
                    loads[i]=loads[move];
            }
        }
        if(first || awaitingWeight) {
            awaitingWeight=false;
            beginTurn(nowMs);
        }
    }

    void rep() {
        if (!active() || awaitingWeight || state.weights[state.owner()][state.move()]==NEEDS_WEIGHT
                || state.reps >= state.plan.moves[state.move()].repGoal()) return;
        beginTurn(System.currentTimeMillis());
        state=copy(state,state.entries,state.reps+1,false,0,state.turnStartedMs,state.turnActiveMs);
    }

    void observeReps(int observed,float power,float travel) {
        if(!active() || awaitingWeight || observed<=state.reps)return;
        Move m=state.plan.moves[state.move()];
        if(m.unweighted || state.weights[state.owner()][state.move()]==NEEDS_WEIGHT || observed>limit(m))return;
        beginTurn(System.currentTimeMillis());
        state=new Record(state.id,state.plan,state.owners,state.weights,
                state.startedMs,0,state.entries,observed,false,-1,-1,-1,-1,
                Math.max(state.turnPeakW,power),Math.max(state.turnPeakRomIn,travel),
                state.roster,false,state.turnStartedMs,state.turnActiveMs,state.restMs);
    }

    void elapsed(int value) {
        if(!active())return;
        Move m=state.plan.moves[state.move()];
        if(m.target!=0 || m.seconds<=0 || value<=state.reps)return;
        beginTurn(System.currentTimeMillis());
        state=copy(state,state.entries,Math.min(value,m.timerStop(state.reps)),false,0,state.turnStartedMs,state.turnActiveMs);
    }

    private static int limit(Move m) { return m.target==0?m.timedGoal():Math.max(1000,m.repGoal()); }

    void endSet(long nowMs){endSet(nowMs,-1,-1);}

    void endSet(long nowMs,float peakW,float peakRomIn) {
        if (!active() || state.reps == 0) return;
        int owner = state.owner();
        int move = state.move();
        List<Entry> entries = new ArrayList<>(state.entries);
        long started=state.turnStartedMs==0?lastFinish():state.turnStartedMs;
        // A wall-clock correction may put "now" before the set started. The
        // monotonic clock (or completed countdown seconds) still measures work.
        long measured=state.plan.moves[move].target==0?state.reps*1000L:turnTime();
        long ended=Math.max(started+measured,nowMs);
        int pounds=state.plan.moves[move].unweighted?0:state.weights[owner][move];
        entries.add(new Entry(owner, move, state.round(), pounds, state.reps,
                pounds*state.reps,
                Math.max(state.turnPeakW,peakW),Math.max(state.turnPeakRomIn,peakRomIn),
                UUID.randomUUID().toString(),started,ended,measured));
        boolean done = entries.size() == state.plan.sets() * state.owners.length;
        long finish = done ? Math.max(1L, Math.max(state.startedMs,state.roster==null?nowMs:ended)) : 0;
        state = copy(state, entries, 0, false, finish,0,0);
    }

    // Explicitly ending early never changes practice into recording. Never fabricate
    // empty turns for the partner or advance the resumable workout on failure.
    Record finishPractice(long nowMs) {
        if(!state.paused || state.complete() || (state.entries.isEmpty() && state.reps==0))
            throw new IllegalStateException("No paused practice to finish");
        // Archiving an already paused turn is not another active segment.
        Session copy=restore(state,()->0);
        if(state.reps>0) {
            copy.resume(nowMs);
            copy.endSet(nowMs);
        }
        long finish=Math.max(Math.max(1L,state.startedMs),nowMs);
        if(state.roster!=null)finish=Math.max(finish,copy.lastFinish());
        return copy(copy.state,copy.state.entries,0,false,finish,0,0);
    }

    void pause() {
        if(active())state=copy(state,state.entries,state.reps,true,0,state.turnStartedMs,turnTime());
    }

    void resume() {
        resume(System.currentTimeMillis());
    }
    void resume(long nowMs) {
        if (state.paused && !state.complete()) {
            long start=state.turnStartedMs==0?Math.max(nowMs,lastFinish()):state.turnStartedMs;
            state=copy(state,state.entries,state.reps,false,0,start,state.turnActiveMs);
            segmentStartNs=nowNs();
            // The current UI rechecks simulator requirements on each resume.
            // A still-missing household load always needs input, even after restart.
            awaitingWeight=false;
            if(state.weights[state.owner()][state.move()]==NEEDS_WEIGHT)awaitRequiredWeight();
        }
    }

    private boolean active() {
        return !state.paused && !state.complete();
    }

    private static Record copy(Record s, List<Entry> log, int reps, boolean paused, long finish,
                               long turnStartedMs,long turnActiveMs) {
        return copy(s,log,reps,paused,finish,turnStartedMs,turnActiveMs,s.restMs);
    }
    private static Record copy(Record s, List<Entry> log, int reps, boolean paused, long finish,
                               long turnStartedMs,long turnActiveMs,long restMs) {
        return new Record(s.id, s.plan, s.owners, s.weights, s.startedMs, finish, log, reps, paused,
                -1,-1,-1,-1,reps>0?s.turnPeakW:-1,reps>0?s.turnPeakRomIn:-1,
                s.roster,s.verified,turnStartedMs,turnActiveMs,restMs);
    }

    static void validateIdentity(Record r) {
        if(r.roster==null)return; // Legacy private practice or simulator.
        validatePlan(r.plan,r.owners,r.weights,true);
        validateProgress(r,true);
        if(!r.identitiesIntact() || !Roster.uuid(r.id) || r.startedMs<=0
                || r.turnActiveMs<0 || r.activeMs<0 || (r.verified && (!r.recording || !r.complete()))
                || (r.recording && (blank(r.plan.id) || blank(r.plan.recipeDigest))))
            throw new IllegalArgumentException("Invalid household session");
        java.util.HashSet<String> ids=new java.util.HashSet<>();
        ids.add(r.id);
        for(String activity:r.activityIds)if(!ids.add(activity))throw new IllegalArgumentException("Repeated activity");
        long last=r.startedMs;
        for(Entry e:r.entries) {
            if(!Roster.uuid(e.id) || !ids.add(e.id) || e.startedMs<last || e.finishedMs<e.startedMs
                    || e.activeMs<0 || e.reps<1)throw new IllegalArgumentException("Invalid household set");
            last=e.finishedMs;
        }
        if((r.complete() && (r.finishedMs<last || r.turnStartedMs!=0 || r.turnActiveMs!=0 || r.reps!=0))
                || (r.turnStartedMs!=0 && r.turnStartedMs<last)
                || (r.turnStartedMs==0 && (r.reps!=0 || r.turnActiveMs!=0)))
            throw new IllegalArgumentException("Invalid household clock");
    }

    private static boolean blank(String value) {
        return value == null || value.trim().isEmpty();
    }

    private static boolean validWeight(int weight) {
        return weight >= MIN_WEIGHT && weight <= MAX_WEIGHT;
    }

    private static void validatePlan(Plan plan, String[] owners, int[][] weights,boolean household) {
        if (plan == null || blank(plan.name) || plan.moves.length == 0
                || owners == null || owners.length < 1 || owners.length > 2
                || weights == null || weights.length != owners.length) {
            throw new IllegalArgumentException("Expected a workout with one or two lifters");
        }
        for (int i = 0; i < owners.length; i++) {
            if (blank(owners[i]) || (i > 0 && owners[0].trim().equalsIgnoreCase(owners[i].trim()))) {
                throw new IllegalArgumentException("Expected distinct lifters");
            }
            if (weights[i] == null || weights[i].length != plan.moves.length) {
                throw new IllegalArgumentException("Missing movement weight");
            }
            for(int j=0;j<weights[i].length;j++) {
                int pounds=weights[i][j];
                if(pounds==0 && plan.moves[j]!=null && plan.moves[j].unweighted)continue;
                if(household && pounds==NEEDS_WEIGHT && plan.moves[j]!=null && !plan.moves[j].unweighted
                        && plan.moves[j].suggested==0 && !plan.moves[j].movementId.isEmpty())continue;
                if(!validWeight(pounds))throw new IllegalArgumentException("Invalid weight");
            }
        }
        // Keep both set count and per-lifter volume representable in the record.
        long remainingReps = Integer.MAX_VALUE / MAX_WEIGHT;
        for (Move move : plan.moves) {
            if (move == null || blank(move.name) || move.sets < 1 || move.target<0 || move.seconds<0
                    || (move.target==0 && move.seconds==0)
                    || (!validWeight(move.suggested) && !(move.suggested==0 && !move.movementId.isEmpty()))) {
                throw new IllegalArgumentException("Invalid movement");
            }
            if(move.target>0)remainingReps -= (long) move.sets * limit(move);
            if (remainingReps < 0) throw new IllegalArgumentException("Workout too large");
        }
    }

    /** Reject out-of-order or truncated history instead of assigning it to the next lifter. */
    private static void validateProgress(Record saved,boolean allowEarlyEnd) {
        int move = 0;
        int round = 0;
        int owner = 0;
        Move[] moves = saved.plan.moves;
        for (Entry entry : saved.entries) {
            if (entry == null || move == moves.length || entry.owner != owner
                    || entry.move != move || entry.round != round
                    || saved.weights[owner][move]==NEEDS_WEIGHT
                    || (!validWeight(entry.weight) && !(entry.weight==0 && moves[move].unweighted))
                    || entry.reps < 1 || entry.reps > limit(moves[move])) {
                throw new IllegalArgumentException("Invalid set history");
            }
            if (++owner == saved.owners.length) {
                owner = 0;
                if (++round == moves[move].sets) {
                    round = 0;
                    move++;
                }
            }
        }
        boolean done = move == moves.length;
        boolean archived=allowEarlyEnd && saved.complete() && !saved.entries.isEmpty() && saved.reps==0;
        if ((done != saved.complete() && !archived) || saved.reps < 0
                || saved.reps > (done ? 0 : limit(moves[move]))
                || (!done && saved.reps>0 && saved.weights[owner][move]==NEEDS_WEIGHT)
                || (saved.complete() && (saved.paused || saved.finishedMs < saved.startedMs))) {
            throw new IllegalArgumentException("Invalid session progress");
        }
    }
}
