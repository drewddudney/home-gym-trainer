package app.homegym;

import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;

/** What the coaching cues of one turn want to know about the way of the cables and a finished rep does not say.
 *  RepCounter fills it on the motor thread, CueRules reads it on the main thread, in the same order. It only listens. */
final class CueMotion {
    /** Values that came together, by the names the conditions use. */
    static final class Fact {
        private final boolean begins;
        private final int reps;                        // handed out before it: it must not overtake a rep
        final Map<String,Object> values=new LinkedHashMap<>();
        private Fact(boolean begins,int reps){this.begins=begins;this.reps=reps;}
    }
    /** A hold that sinks: averages over a long and a short stretch of readings, how long it must go on, and how deep. */
    private static final int LONG=250,SHORT=125,SINKS_MS=7500;
    private static final double DEEP=.1;
    /** Mean of the last so many readings. */
    private static final class Mean {
        private final int size;
        private final ArrayDeque<Double> last=new ArrayDeque<>();
        private double sum;
        Mean(int size){this.size=size;}
        double add(double at) {
            last.add(at);sum+=at;
            if(last.size()>size)sum-=last.poll();
            return last.size()<size?Double.NaN:sum/size;
        }
    }
    /** One cable, or both together, during one way. */
    private static final class Way {
        double low=Double.POSITIVE_INFINITY,high=Double.NEGATIVE_INFINITY,mean,squares;
        int n;
        void add(double at) {
            low=Math.min(low,at);high=Math.max(high,at);
            double d=at-mean;
            mean+=d/++n;squares+=d*(at-mean);
        }
        double range(){return high-low;}
        Double spread(){return n<2?null:Math.sqrt(squares/(n-1));}
    }

    private static final int SLOW_START_MS=500;
    private final ConcurrentLinkedQueue<Fact> facts=new ConcurrentLinkedQueue<>();
    private final boolean hold;
    private boolean late;                              // main thread: the beginning was missed
    // motor thread
    private long begin,before;
    private double first;
    private boolean any,hurried;
    private Mean slow,quick;
    private final ArrayDeque<Double> means=new ArrayDeque<>();
    private long sinking;
    private Boolean sank;
    private Way both=new Way(),left=new Way(),right=new Way();
    private double apart;

    /** hold: a movement that is held, not repeated. */
    CueMotion(boolean hold){this.hold=hold;}

    // ---- motor thread

    void begin(long ms) {
        begin=ms;any=hurried=false;sinking=0;sank=null;means.clear();
        slow=hold?new Mean(LONG):null;quick=hold?new Mean(SHORT):null;
        clear();
        Fact f=new Fact(true,0);
        f.values.put("begin",ms);
        facts.add(f);
    }
    /** Every reading while weight is on. */
    void sample(long ms,double at,double speed,int reps) {
        if(!any)first=at;
        if(ms-begin<SLOW_START_MS && speed<0)hurried=true;
        if(hold)sinks(ms,at,speed,reps);
        any=true;before=ms;
    }
    private void sinks(long ms,double at,double speed,int reps) {
        double far=slow.add(at),near=quick.add(at);
        if(!Double.isNaN(far)) {
            means.add(far);
            if(means.size()>SINKS_MS/20)means.poll();
        }
        if(!any)return;
        if(!Double.isNaN(near))sinking=means.isEmpty() || near>=means.getLast() || Math.abs(speed)>=8.4?0:sinking+ms-before;
        boolean now=sinking>=SINKS_MS && speed>-2.5 && at>8.4 && !means.isEmpty() && means.getFirst()-means.getLast()>DEEP*means.getFirst();
        if(sank!=null && sank==now)return;             // the same again changes nothing
        sank=now;
        Fact f=new Fact(false,reps);
        f.values.put("HandsLoweringSlowly",now);
        facts.add(f);
    }
    /** A reading of the way that is just being closed. */
    void point(double at,double leftAt,double rightAt) {
        both.add(at);left.add(leftAt);right.add(rightAt);
        apart=Math.max(apart,Math.abs(rightAt-leftAt));
    }
    /** That way is complete. */
    void phase(boolean up,int reps) {
        if(both.n>0) {
            Fact f=new Fact(false,reps);
            Map<String,Object> v=f.values;             // the order matters: of two equal cues the first is shown
            v.put("PhaseRom",both.range());v.put("PhaseMinPosition",both.low);
            v.put("PhaseLeftCableMin",left.low);v.put("PhaseLeftCableMax",left.high);
            v.put("PhaseLeftCableRom",left.range());v.put("PhaseLeftCableStd",left.spread());
            v.put("PhaseRightCableMin",right.low);v.put("PhaseRightCableMax",right.high);
            v.put("PhaseRightCableRom",right.range());v.put("PhaseRightCableStd",right.spread());
            v.put("LeftRightCableDiff",apart);
            v.put("AfterConcentric",up?1:0);v.put("AfterEccentric",up?0:1);
            facts.add(f);
        }
        clear();
    }
    private void clear(){both=new Way();left=new Way();right=new Way();apart=0;}
    /** The first rep of a movement that starts with the cables out. */
    void start(int reps) {
        Fact f=new Fact(false,reps);
        f.values.put("SetStartPosition",first);f.values.put("SlowSetStart",hurried);
        facts.add(f);
    }

    // ---- main thread

    /** Weight came on: what is left of the stretch before is forgotten. Board time of the beginning, -1 = not known. */
    long begun() {
        for(Fact f;(f=facts.poll())!=null;)if(f.begins){late=false;return (Long)f.values.get("begin");}
        late=true;
        return -1;
    }
    /** The next one that belongs before rep number reps+1, or null. */
    Fact next(int reps) {
        Fact f=facts.peek();
        if(f!=null && f.begins && late){facts.poll();late=false;f=facts.peek();}
        return f==null || f.begins || f.reps>reps?null:facts.poll();
    }
}
