package app.homegym;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Finds and measures the reps of one stretch of weight-on, from every reading. Motor thread only.
 *  The board has a counter of its own; it cannot say how far or how fast a rep was, so this one is used for everything.
 *  reps() goes up at the top of a rep. The first two come together: one pull alone may just be picking up the handles.
 *  take() hands a rep out when it is over, because only then its numbers are final. */
final class RepCounter {
    /** PARKED: weight is on, and the handles never left the trainer; no stretch has begun. OVER_STILL: they are out, and nothing moves.
     *  OVER_LET_GO: the trainer itself let go of them. */
    enum Step {NOTHING,BEGAN,OVER_RACKED,OVER_DOCKED,OVER_STILL,OVER_LET_GO,PARKED}
    /** Weight that nobody uses comes off. A plank against the cable stands still on purpose. */
    static final int PARKED_MS=20000,STILL_MS=60000,HOLD_MS=300000;
    static final double STILL_IN=1;
    /** After 30 s without the smallest movement the board takes the place of the handles as its new zero: most of the pull is gone, it says "docked"
     *  and still "on", and the pull comes back with the next inches. In the readings both cables are at zero from one to the next, faster than any
     *  cable runs (136 in/s in all recordings, 2000 here). Recorded on 23 December 2026, at 10 lb. */
    private static final int ZERO_MS=20000,ZERO_IPS=300;
    private static final double ZERO_FROM=6,ZERO_AT=1;
    static final double WATTS=0.11298482902761668;
    private static final int LOOKING=0,LOW=1,UP=2,HIGH=3,DOWN=4;      // LOW, HIGH = between two pulls
    private static final int CURVE=32;

    /** A reading in the 32-bit numbers it came in, so that equal ranges are equal here too. */
    private static final class Point {
        final long ms;
        final double at,speed,total,spotted,left,right,tension,board;
        int turn;                                                      // 1 highest point, -1 lowest point
        Point(MotorSample s) {
            ms=s.boardMs;at=(float)s.position;speed=(float)s.speed;total=(float)s.total;spotted=(float)s.spotted;
            left=(float)s.left;right=(float)s.right;tension=(float)s.tension;board=s.repPhase==1?s.boardLiftSpeed:0;
        }
    }
    private static final class Turn {
        final int kind;
        final Point at;
        Turn(int kind,Point at){this.kind=kind;this.at=at;}
    }
    private static final class Open {
        final RepResult rep=new RepResult();
        final List<Point> path=new ArrayList<>();
        Point before;
        boolean counted;
        int ups,downs;
        final Arm left=new Arm(),right=new Arm();
    }
    private static final class Arm {
        double mean,spread;
        int n;
        void add(double at) {
            double old=mean;
            mean=(n*old+at)/++n;
            if(n>1)spread=(at-old)*(at-old)/n+(n-2)/(double)(n-1)*spread;
        }
        String use(){return mean<3?"Grounded":Math.sqrt(spread)<2.5?"ExtendedNotMoving":"ExtendedMoving";}
    }

    private final RepRules rules;
    private final LoadSpec spec;
    private final int already;
    // turning points
    private final double smooth,factor,top,bottom,apart;
    private double mean=Double.NaN,variance,turnedAt;
    private int zone,turned;
    private final List<Turn> turns=new ArrayList<>();                  // until the first rep is found
    private boolean real;
    // phases
    private final List<Point> buffer=new ArrayList<>();
    private int head,state=LOOKING;
    private double low,high;                                           // where this lifter's reps start and end
    private long found;
    private final List<double[]> phases=new ArrayList<>();
    private double lowest,highest,previous;
    private Point rise,fall;
    // reps
    private Open open;
    private Point before;
    private int phase=-1,number,counted,taken;
    private final List<RepResult> done=new ArrayList<>();
    private final List<double[]> sizes=new ArrayList<>();              // from the second rep on, by size: the middle one is the usual rep
    private double best;
    private final CueMotion motion;                                    // null = nobody listens for coaching cues
    // the stretch
    private boolean begun,over;
    private long beginMs,beginWall,lastMs,dockedMs=-1,tensionMs,parkedMs=-1,stillMs;
    private double stillLeft,stillRight;                               // where the cables were as that time began
    private Point last,prior;
    private int refused;
    private double dial,pull,floor=Double.NaN;
    private boolean pulling;

    RepCounter(RepRules rules,LoadSpec spec,int repsAlready) {
        this.rules=rules;this.spec=spec;already=repsAlready;motion=rules.motion;
        smooth=2/((rules.smallRange?15:20)+1.0);factor=rules.smallRange?.3:.5;
        top=rules.smallRange?3:9;bottom=rules.smallRange?-.5:-1.5;apart=rules.smallRange?1.5:7;
        dial=spec.base/10.0;
    }

    Step sample(MotorSample s,long wallNow) {
        if(over)return Step.NOTHING;
        if(s.racked) {
            dial=spec.base/10.0;
            parkedMs=-1;
            if(!begun)return Step.NOTHING;
            // The rack can beat the smoothed speed back to zero. Count a full return
            // to the learned top using only points that were still under load.
            if(state==UP && rise!=null && high>low && Math.min(rise.at,last.at)-lowest>=.95*(high-low))
                finish(UP,rise);
            if(s.boardMs>lastMs)close(new Point(s),s.docked);
            over=true;
            return Step.OVER_RACKED;
        }
        if(letGo(s)) {
            over=true;
            return Step.OVER_LET_GO;
        }
        dial=!begun || s.docked?s.total:.9*dial+.1*s.total;
        Point p=accept(s);
        if(!begun && s.docked) {
            if(parkedMs<0)parkedMs=s.boardMs;
            return s.boardMs-parkedMs>PARKED_MS?Step.PARKED:Step.NOTHING;
        }
        if(p==null)return Step.NOTHING;
        Step step=Step.NOTHING;
        if(!begun) {
            begun=true;beginMs=lastMs=stillMs=p.ms;beginWall=wallNow;
            stillLeft=p.left;stillRight=p.right;
            if(motion!=null)motion.begin(p.ms);
            step=Step.BEGAN;
        }
        close(p,s.docked);
        live(p);
        if(motion!=null)motion.sample(p.ms,p.at,p.speed,released());
        if(rules.counts)detect(p);
        if(!s.docked)dockedMs=-1;
        else if(dockedMs<0)dockedMs=p.ms;
        else if(p.ms-dockedMs>patience()) {
            over=true;
            return Step.OVER_DOCKED;
        }
        if(Math.abs(p.left-stillLeft)>STILL_IN || Math.abs(p.right-stillRight)>STILL_IN){stillLeft=p.left;stillRight=p.right;stillMs=p.ms;}
        else if(p.ms-stillMs>(rules.counts?STILL_MS:HOLD_MS)) {
            over=true;
            return Step.OVER_STILL;
        }
        return step;
    }
    private boolean letGo(MotorSample s) {
        if(!begun || last==null || last.ms-stillMs<ZERO_MS || s.boardMs<=last.ms || Math.abs(s.left)>=ZERO_AT || Math.abs(s.right)>=ZERO_AT)return false;
        double far=Math.max(Math.abs(last.left-s.left),Math.abs(last.right-s.right));
        return far>ZERO_FROM && far*1000/(s.boardMs-last.ms)>ZERO_IPS;
    }
    /** Time and last point of the stretch so far. */
    private void close(Point p,boolean docked) {
        if(!docked)tensionMs+=p.ms-lastMs;
        lastMs=p.ms;last=p;
    }

    /** One impossible reading must not make a rep. */
    private Point accept(MotorSample s) {
        if(s.controlMode<3){prior=null;refused=0;return null;}
        if(Math.abs(s.position)>=1000 || last!=null && s.boardMs<=last.ms)return null;
        Point p=new Point(s);
        if(last!=null && prior!=null && refused<10) {
            double now=(p.at-last.at)/(p.ms-last.ms)*1000,was=(last.at-prior.at)/(last.ms-prior.ms)*1000;
            if(Math.abs(now-was)/(p.ms-last.ms)*1000>1500){refused++;return null;}
        }
        prior=refused<10?last:null;
        refused=0;
        return p;
    }

    /** For the screen: moves with the handle, long before a rep is recognised. */
    private void live(Point p) {
        floor=Double.isNaN(floor)?p.at:Math.min(floor,p.at);
        if(p.speed>6 && !pulling){pulling=true;pull=0;}
        else if(p.speed<-3)pulling=false;
        if(pulling)pull=Math.max(pull,p.speed*p.total);
    }

    // ---- turning points of the smoothed speed
    private int turn(Point p) {
        if(Double.isNaN(mean))mean=p.speed;
        else {
            double d=p.speed-mean;
            mean+=smooth*d;
            variance=(variance+smooth*d*d)*(1-smooth);
        }
        double wide=factor*Math.sqrt(variance),up=Math.max(top,wide),down=Math.min(bottom,-wide);
        int now=0;
        if(mean>up)zone=1;
        else if(mean<down)zone=-1;
        else if(mean<up && zone==1){zone=0;now=1;}
        else if(mean>down && zone==-1){zone=0;now=-1;}
        if(now==0 || turned!=0 && now!=turned && Math.abs(p.at-turnedAt)<=apart)return 0;
        turned=now;turnedAt=p.at;
        return now;
    }

    private void detect(Point p) {
        p.turn=turn(p);
        buffer.add(p);
        if(state==LOOKING) {
            Point[] f=p.turn==(rules.startsLow?1:-1)?first(p):null;
            if(f==null){remember(p);return;}
            double lo=Math.min(f[2].at,f[3].at),hi=Math.max(f[2].at,f[3].at);
            if(!rules.startsLow && Math.abs(f[1].at-f[0].at)<hi-lo) {
                lo=Math.min(f[0].at,f[1].at);hi=Math.max(f[0].at,f[1].at);
            }
            if(hi>lo){low=lo;high=hi;}
            found=f[2].ms;
            while(buffer.get(head)!=f[0])poll();
            while(head<buffer.size() && (buffer.get(head).at<lo || buffer.get(head).at>hi))poll();
            turns.clear();
            go(LOW);
        } else if(!step(p))return;
        // The state changed: what is still waiting belongs to the new one.
        for(int i=head;i<buffer.size();)i=step(buffer.get(i))?head:i+1;
    }

    // ---- the first rep: two pulls alike, with a way back between them
    private void remember(Point p) {
        if(buffer.size()-head>6000)poll();                             // two minutes without a rep
        while(turns.size()>8 && turns.get(0).at.ms<buffer.get(head).ms)turns.remove(0);
        if(turns.isEmpty()){turns.add(new Turn(-1,p));turns.add(new Turn(1,p));}
        if(real) {
            if(p.turn!=0)put(p.turn,p,turns.get(turns.size()-1));
        } else if(p.turn!=0) {
            put(p.turn,p,newest(p.turn));
            real=true;
        } else {
            Turn t=newest(-1);
            if(p.at<=t.at.at)put(-1,p,t);
            t=newest(1);
            if(p.at>=t.at.at)put(1,p,t);
        }
    }
    private void put(int kind,Point p,Turn old) {
        if(old.kind==kind)turns.remove(old);
        turns.add(new Turn(kind,p));
    }
    private Turn newest(int kind) {
        for(int i=turns.size()-1;;i--)if(turns.get(i).kind==kind)return turns.get(i);
    }

    /** Start, far end, start again, far end again. The newest that fits wins. */
    private Point[] first(Point n) {
        int start=rules.startsLow?-1:1;
        for(int i=turns.size()-1;i>=0;i--) {
            Point e=turns.get(i).at;
            if(turns.get(i).kind!=start || e.ms>=n.ms || n.ms-e.ms>=10000)continue;
            for(int j=turns.size()-1;j>=0;j--) {
                Point h=turns.get(j).at;
                if(turns.get(j).kind==start || h.ms>=e.ms)continue;
                for(int k=turns.size()-1;k>=0;k--) {
                    Point b=turns.get(k).at;
                    if(turns.get(k).kind!=start || b.ms>=h.ms || b.ms<buffer.get(head).ms)continue;
                    if(!rules.startsLow)for(int q=head;q<buffer.size();q++) {
                        Point x=buffer.get(q);
                        if(x.ms>=b.ms && x.ms<=h.ms && x.at>b.at)b=x;
                    }
                    if(b.ms>=h.ms || (rules.startsLow?h.at<=e.at || n.at<=e.at:e.at<=h.at || e.at<=n.at))continue;
                    if(Math.abs(h.at-n.at)<.5*Math.abs(n.at-e.at) && Math.abs(e.at-h.at)-Math.abs(h.at-b.at)<.5*Math.abs(e.at-h.at))
                        return new Point[]{b,h,e,n};
                }
            }
        }
        return null;
    }

    // ---- later reps
    private void go(int next) {
        state=next;
        lowest=Double.POSITIVE_INFINITY;highest=Double.NEGATIVE_INFINITY;previous=Double.NaN;
        rise=fall=null;
    }
    /** True when this reading ended the present state. */
    private boolean step(Point p) {
        if(state==LOW || state==HIGH) {
            boolean up=state==LOW==rules.startsLow;
            if(up?p.speed<=6:p.speed>=-3)return false;
            while(buffer.get(head)!=p)measure(poll(),0);
            go(up?UP:DOWN);
            return true;
        }
        lowest=Math.min(lowest,p.at);highest=Math.max(highest,p.at);
        if(state==UP) {
            if(previous<p.at)rise=p;
            previous=p.at;
            if(p.turn!=1 || rise==null || rise.at-lowest<=.6*(high-low))return false;
            finish(UP,rise);
        } else {
            if(previous>p.at)fall=p;
            previous=p.at;
            if(fall==null)return false;
            double moved=highest-fall.at,range=high-low;
            if(!(p.turn==-1 && moved>.65*range) && !(phases.size()/2>=3 && range>0 && moved>1.35*range))return false;
            finish(DOWN,fall);
        }
        return true;
    }
    private void finish(int kind,Point until) {
        double from=Double.POSITIVE_INFINITY,to=Double.NEGATIVE_INFINITY;
        while(head<buffer.size() && buffer.get(head).ms<=until.ms) {
            Point p=poll();
            from=Math.min(from,p.at);to=Math.max(to,p.at);
            if(motion!=null)motion.point(p.at,p.left,p.right);
            measure(p,kind);
        }
        if(motion!=null)motion.phase(kind==UP,released());
        if(open!=null) {
            RepResult r=open.rep;
            if(kind==UP){r.upToMs=until.ms;r.upTo=until.at;}
            else {r.downToMs=until.ms;r.downTo=until.at;}
        }
        if(kind==UP) {
            open.counted=true;
            if(number>1 || until.ms>found) {
                release(number);
                best=Math.max(best,oneRepMax(spec,already+number,rules));
            }
        }
        if(kind==(rules.startsLow?DOWN:UP))close(until,true,false);
        int i=phases.size();
        while(i>0 && phases.get(i-1)[1]-phases.get(i-1)[0]>to-from)i--;
        phases.add(i,new double[]{from,to});
        if(phases.size()>1){double[] m=phases.get(phases.size()/2-1);low=m[0];high=m[1];}
        go(kind==UP==rules.startsLow?HIGH:LOW);
    }
    private Point poll() {
        Point p=buffer.get(head);
        buffer.set(head++,null);
        if(head>512){buffer.subList(0,head).clear();head=0;}
        return p;
    }

    // ---- numbers of the open rep
    private void measure(Point p,int kind) {
        if(kind!=phase) {
            if(open==null && kind==(rules.startsLow?UP:DOWN)) {
                number++;
                open=new Open();
                Point b=before==null?p:before;
                open.before=b;
                RepResult r=open.rep;
                r.beginMs=b.ms;r.low=r.high=b.at;r.averageWeight=r.maxWeight=b.total;
                open.left.add(b.left);open.right.add(b.right);
            }
            if(open!=null && kind==UP){open.rep.upFromMs=p.ms;open.rep.upFrom=p.at;}
            if(open!=null && kind==DOWN){open.rep.downFromMs=p.ms;open.rep.downFrom=p.at;}
            phase=kind;
        }
        if(open==null){before=p;return;}
        RepResult r=open.rep;
        Point b=open.before;
        open.path.add(p);
        open.left.add(p.left);open.right.add(p.right);
        if(kind==UP) {
            if(p.at-low>r.range){r.range=p.at-low;r.maxRangeMs=p.ms;}
            r.spotted=Math.min(r.spotted,p.spotted);
        }
        if(p.board!=0)r.boardMeanUp=p.board;
        r.low=Math.min(r.low,p.at);r.high=Math.max(r.high,p.at);r.maxWeight=Math.max(r.maxWeight,p.total);
        double moved=Math.abs(p.at-b.at);
        if(r.distance+moved!=0) {
            r.averageWeight=(r.averageWeight*r.distance+moved*p.total)/(r.distance+moved);
            r.distance+=moved;
        }
        if(b.ms<p.ms) {
            double dt=(p.ms-b.ms)/1000.0;
            r.averageSpeed=(Math.abs(p.speed)*dt+r.averageSpeed*(b.ms-r.beginMs)/1000)/((p.ms-r.beginMs)/1000.0);
            if(kind==UP) {
                double power=p.speed*p.total;
                if(power>r.maxPower){r.maxPower=power;r.maxPowerMs=p.ms;r.speedAtMaxPower=p.speed;r.weightAtMaxPower=p.total;}
                r.work+=power*dt;
                r.maxUp=Math.max(r.maxUp,p.speed);
                r.meanUp=(r.meanUp*open.ups+p.speed)/++open.ups;
            } else if(kind==DOWN) {
                r.maxDown=Math.min(r.maxDown,p.speed);
                r.meanDown=(r.meanDown*open.downs+p.speed)/++open.downs;
            }
        }
        open.before=p;
    }
    private void close(Point p,boolean inRange,boolean forced) {
        RepResult r=open.rep;
        boolean counts=!forced || open.counted;
        if(counts) {
            r.number=already+number;
            r.endMs=p.ms;
            r.beginWallMs=wall(r.beginMs);r.endWallMs=wall(r.endMs);
            if(r.upToMs<r.upFromMs){r.upToMs=p.ms;r.upTo=p.at;}
            if(r.downToMs<r.downFromMs){r.downToMs=p.ms;r.downTo=p.at;}
            r.base=spec.base/10.0;r.ecc=spec.ecc/10.0;
            r.chains=spec.romMode==0?spec.rom/10.0:0;r.flex=spec.romMode==0?0:spec.rom/10.0;
            if(!forced)compare(r);
            r.leftArm=open.left.use();r.rightArm=open.right.use();
            r.volume=rules.spring!=null?r.averageWeight*rules.arms():volume(r.base,r.chains,r.flex,r.ecc,r.spotted,r.number,rules.arms());
            curves(r,open.path);
            done.add(r);
        } else number--;
        open=null;before=p;
    }
    private long wall(long boardMs){return beginWall+boardMs-beginMs;}
    /** How far a rep stopped short of the usual one, as a part of it. A way that only moved as a whole is no difference. */
    private void compare(RepResult r) {
        if(done.isEmpty())return;                                      // the first one is often half a rep
        int i=sizes.size();
        while(i>0 && sizes.get(i-1)[1]-sizes.get(i-1)[0]>r.high-r.low)i--;
        sizes.add(i,new double[]{r.low,r.high});
        double[] usual=sizes.get(sizes.size()/2);
        double range=usual[1]-usual[0];
        if(range<=0)return;
        double a=(r.low-usual[0])/range,b=(r.high-usual[1])/range,shift=a*b>0?Math.abs(a)<=Math.abs(b)?a:b:0;
        r.lowInRange=a-shift;r.highInRange=b-shift;
    }
    /** Reps handed out before the present reading, for the order of the coaching cues. */
    private int released(){return already+Math.min(counted,done.size());}
    private void release(int reps) {
        if(motion!=null && counted==0 && reps>0 && !rules.startsLow)motion.start(already);
        counted=reps;
    }

    /** A few points per rep are enough for the graph: tension in lb, power in W, evenly spread over the rep. */
    private static void curves(RepResult r,List<Point> path) {
        int n=Math.min(CURVE,path.size());
        r.tension=new float[n];r.power=new float[n];
        for(int i=0,at=0;i<n;i++) {
            int from=at,to=(i+1)*path.size()/n;
            double sum=0,peak=0;
            for(;at<to;at++){Point p=path.get(at);sum+=p.tension;peak=Math.max(peak,p.speed*p.total);}
            r.tension[i]=(float)Math.max(sum/(to-from),0);
            r.power[i]=(float)(peak*WATTS);
        }
    }

    // ---- answers
    /** Finished reps since the last call, in order. */
    List<RepResult> take() {
        List<RepResult> out=new ArrayList<>();
        while(taken<done.size() && done.get(taken).number-already<=counted)out.add(done.get(taken++));
        return out;
    }
    /** Closes the stretch: an open rep counts when its way up was complete. Reps not yet taken are in the result and in take(). */
    SetResult end(SetResult.End why,long wallNow) {
        over=true;
        if(open!=null)close(last,false,true);
        release(done.size());
        SetResult s=sum(done,spec,rules,already,why);
        s.beginMs=beginMs;s.endMs=lastMs;
        s.beginWallMs=begun?beginWall:wallNow;s.endWallMs=begun?wall(lastMs):wallNow;
        s.activeMs=lastMs-beginMs;s.tensionMs=tensionMs;
        if(high>low)spring(s,rules,low,high);
        s.range=high-low;
        s.oneRepMax=Math.max(best,s.oneRepMax);
        return s;
    }
    /** A stretch known only by its reps: the app died or the link went before the end. */
    static SetResult sum(List<RepResult> done,LoadSpec spec,RepRules rules,int already,SetResult.End why) {
        SetResult s=new SetResult();
        s.end=why;s.spec=spec;s.reps=new ArrayList<>(done);
        if(done.isEmpty())return s;
        RepResult first=done.get(0),last=done.get(done.size()-1);
        s.beginMs=first.beginMs;s.endMs=last.endMs;s.beginWallMs=first.beginWallMs;s.endWallMs=last.endWallMs;
        s.activeMs=s.tensionMs=s.endMs-s.beginMs;
        double distance=0,low=first.low,high=first.high;
        for(RepResult r:done) {
            s.volume+=r.volume;s.work+=r.work;
            s.averageWeight+=r.averageWeight*r.distance;distance+=r.distance;
            s.spotted=Math.min(s.spotted,r.spotted);s.maxPower=Math.max(s.maxPower,r.maxPower);
            low=Math.min(low,r.low);high=Math.max(high,r.high);
        }
        if(distance>0)s.averageWeight/=distance;
        s.range=high-low;
        s.oneRepMax=oneRepMax(spec,already+done.size(),rules);
        score(done,s);
        spring(s,rules,low,high);
        return s;
    }
    /** Volume and work of a spring go by its time and the usual way of its reps. */
    private static void spring(SetResult s,RepRules rules,double low,double high) {
        if(rules.spring==null || s.reps.isEmpty())return;
        s.volume=Springs.volume(s.spec,rules.spring,s.activeMs,low,high);
        s.work=s.volume*(high-low);
    }
    int reps(){return already+counted;}
    /** The dial number: the setting while racked, smoothed total while on. */
    double shown(){return dial;}
    double range(){return last==null || Double.isNaN(floor)?0:Math.max(last.at-(high>low?low:floor),0);}
    double power(){return pull*WATTS;}

    // ---- when docked handles end the stretch
    private double patience() {
        int n=done.size();
        double lowest=Double.POSITIVE_INFINITY;
        for(int i=0;i<n-1;i++)lowest=Math.min(lowest,done.get(i).low);
        if(rules.spring!=null)return Springs.patience(lastMs-beginMs,rules.spring.seconds,n<2?0:far(lowest));
        if(!rules.counts)return 1000;
        if(n<2)return 10000;
        return patience(already+n,rules.goal,(done.get(n-1).endMs-done.get(0).endMs)/(double)(n-1),lowest);
    }
    /** interval: mean time between rep ends, ms. lowest: lowest point of all reps but the last, in. */
    static double patience(int reps,int goal,double interval,double lowest) {
        if(reps<2)return 10000;
        return Math.min(10000,(reps>=(goal>0?goal:11)?.5:1)*(1-.9*far(lowest))*2*interval);
    }
    private static double far(double lowest){return Math.min(Math.max((lowest-6.7)/33.3,0),1);}

    // ---- formulas shared with the workout
    /** Pounds this rep adds to the volume. spotted <= 0. */
    static double volume(double base,double chains,double flex,double ecc,double spotted,int number,int arms) {
        double plain=base+spotted,extra=chains>0?chains:flex;
        if(extra>0 && number>2 && !(chains<=0 && ecc>0)) {
            double m=-Math.min(-spotted,extra);
            plain=(extra+m)/2+(spotted-m)+base;
        }
        if(ecc>0 && number>1 && !(chains<=0 && flex>0))plain+=ecc/2;
        return plain*arms;
    }
    /** Estimated best single, after this many reps with this setting. Doubled for the bar. A spring has none. */
    static double oneRepMax(LoadSpec s,int reps,RepRules rules) {
        if(s.isSpring())return 0;
        double weight=WeightRule.total(s,reps),n=rules.alternating && rules.counts?reps/2.0:reps;
        return weight/(reps<1?1:curve(n))*(rules.bar?2:1);
    }
    /** Share of the best single that can be lifted this often. */
    static double curve(double reps){return .3+.7*Math.exp(-.048609*(reps-1));}

    /** How hard and how even the last six reps were. Below six reps the scores stay -1. */
    static void score(List<RepResult> reps,SetResult into) {
        int n=reps.size();
        if(n<6)return;
        double[] time=new double[5],range=new double[6],speed=new double[6];
        for(int i=0;i<6;i++) {
            RepResult r=reps.get(n-6+i);
            range[i]=r.range;speed[i]=r.maxUp;
            if(i>0)time[i-1]=r.endMs-reps.get(n-7+i).endMs;
        }
        double t=late(time),r=late(range),v=late(speed);
        into.timeStruggling=limit(.5+t/(t>0?.54:.24));
        into.rangeStruggling=limit(.5-r/(r>0?.4:.2));
        into.speedStruggling=limit(.5-v/(v<0?.8:.4));
        into.struggling=Math.max(into.timeStruggling,Math.max(into.rangeStruggling,into.speedStruggling));
        into.timeInconsistent=limit(uneven(time)/.13);
        into.rangeInconsistent=limit(uneven(range)/.1);
        into.speedInconsistent=limit(uneven(speed)/.18);
        into.inconsistent=.6*into.speedInconsistent+.2*into.timeInconsistent+.2*into.rangeInconsistent;
    }
    private static double limit(double v){return Math.min(Math.max(v,0),1);}
    private static double late(double[] v){double m=median(v);return m==0?0:(v[v.length-1]+v[v.length-2])/2/m-1;}
    private static double uneven(double[] v) {
        double m=median(v);
        double[] off=new double[v.length];
        for(int i=0;i<v.length;i++)off[i]=Math.abs(v[i]-m);
        return m==0?0:median(off)/m;
    }
    private static double median(double[] v) {
        double[] s=v.clone();
        Arrays.sort(s);
        return (s[(s.length-1)/2]+s[s.length/2])/2;
    }
}
