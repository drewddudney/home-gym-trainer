package app.homegym;

import org.json.JSONException;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.List;

/** A trainer that exists only in memory, for tests and for work on the screens. Pure Java; time moves only through tick().
 *  MotorLink never hands this out, so the app cannot reach it. It keeps LiftControl's promises: READY only after the
 *  setting has been "proven", weight on only for the loaded turn, rep 1 together with rep 2, one stretch per weight-off. */
final class FakeLift implements LiftControl {
    static final int CONNECT_MS=300,LOAD_MS=350,RACK_MS=20,SAMPLE_MS=20;

    /** Movement of the person: starts by itself once weight is on. */
    int pulls=10,liftMs=1100,lowerMs=1300,waitMs=900;
    double range=22,fade=.02;                     // inches of cable; power lost per rep
    double low,high;                              // how far every pull stops short of the usual one, -1 to 1: brings coaching cues
    boolean offAfterLast;                         // the person presses the handle button after the last pull
    String blocked="",problem="";                 // arm lock and the like
    int cap=LoadSpec.MAX;
    final List<String> log=new ArrayList<>();     // calls and changes, for tests

    private Listener listener;
    private LiftState.Phase phase=LiftState.Phase.CLOSED;
    private LiftState.Who by=LiftState.Who.NOBODY;
    private LoadSpec wanted=LoadSpec.NEUTRAL,proven;
    private RepRules rules=RepRules.REST;
    private int token,before,counted,held;
    private long now,wall,until,onAt,lastSample,racksAt;
    private boolean racked=true,docked=true,offAsked;
    private double shown,position,speed,watts,most;
    private RepResult first;
    private final List<RepResult> reps=new ArrayList<>();
    private MotorSample sample;
    private LiftState state=make();

    /** Moves the clock to now (ms, any origin) and does what is due. */
    void tick(long now) {
        long step=this.now==0?0:now-this.now;
        this.now=now;
        if(wall==0)wall=1700000000000L;
        wall+=step;
        if(phase==LiftState.Phase.CLOSED)return;
        if(phase==LiftState.Phase.CONNECTING && now>=until)to(LiftState.Phase.NEUTRAL);
        if(offAsked && now>=racksAt)rack();
        if(phase==LiftState.Phase.SETTING && now>=until && racked){proven=wanted;to(LiftState.Phase.READY);}
        if(phase!=LiftState.Phase.LOST && now-lastSample>=SAMPLE_MS) {
            lastSample=now;
            move();
            sample=read();
        }
        state=make();
        if(listener!=null)listener.lift(state);
    }
    private void to(LiftState.Phase p) {
        if(p!=phase)log.add(p.name()+" "+token);
        phase=p;
    }

    @Override public void open(Listener l) {
        listener=l;
        if(phase!=LiftState.Phase.CLOSED)return;
        until=now+CONNECT_MS;
        to(LiftState.Phase.CONNECTING);
        state=make();
    }
    @Override public void close() {
        if(!racked)rack();
        token=0;wanted=LoadSpec.NEUTRAL;proven=null;
        to(LiftState.Phase.CLOSED);
        state=make();
    }
    @Override public void prepare(int token,LoadSpec spec,RepRules rules,int repsAlready) {
        log.add("prepare "+token+" "+spec.base+"+"+spec.ecc+"+"+spec.rom+"/"+spec.spotter);
        if(spec.peak()>cap)throw new IllegalArgumentException("Over the cap");
        if(!racked)rack();
        this.token=token;wanted=spec;proven=null;this.rules=rules;before=repsAlready;counted=0;
        if(phase==LiftState.Phase.LOST || phase==LiftState.Phase.FAULT || phase==LiftState.Phase.CLOSED || phase==LiftState.Phase.CONNECTING)return;
        until=now+LOAD_MS;
        to(LiftState.Phase.SETTING);
        state=make();
    }
    @Override public void on(int token,LiftState.Who who,LoadSpec shown) {
        log.add("on "+token);
        if(proven==shown && phase==LiftState.Phase.READY && token==this.token && blocked.isEmpty())engage(who);
    }
    /** The button on a handle: the board acts by itself, the app only sees it. */
    void press(boolean bar) {
        LiftState.Who who=bar?LiftState.Who.BAR:LiftState.Who.HANDLE;
        if(!racked)off(who);
        else if(phase==LiftState.Phase.READY)engage(who);
        else log.add("press undone");
    }
    private void engage(LiftState.Who who) {
        by=who;racked=false;docked=false;onAt=now;shown=5;held=0;first=null;reps.clear();most=0;
        to(LiftState.Phase.ON);
        state=make();
    }
    @Override public void off(LiftState.Who who) {
        log.add("off");
        if(racked || offAsked)return;
        by=who;offAsked=true;racksAt=now+RACK_MS;
    }
    @Override public void neutral() {
        log.add("neutral");
        if(!racked)rack();
        token=0;wanted=LoadSpec.NEUTRAL;proven=LoadSpec.NEUTRAL;rules=RepRules.REST;counted=before=0;
        if(phase!=LiftState.Phase.CLOSED && phase!=LiftState.Phase.CONNECTING && phase!=LiftState.Phase.LOST && phase!=LiftState.Phase.FAULT)to(LiftState.Phase.NEUTRAL);
        state=make();
    }
    @Override public LiftState state(){return state;}
    @Override public int cap(){return cap;}

    @Override public void tapped() {
        log.add("tapped");
        if(phase!=LiftState.Phase.FAULT)return;
        problem="";token=0;wanted=proven=LoadSpec.NEUTRAL;
        to(LiftState.Phase.NEUTRAL);
        state=make();
    }

    /** Readings stop. */
    void lose() {
        problem="Reading lost";
        boolean on=!racked;
        if(on)rack(SetResult.End.LOST);
        to(LiftState.Phase.LOST);
        state=make();
    }
    void fault(String sentence) {
        problem=sentence;
        if(!racked)rack(SetResult.End.LOST);
        to(LiftState.Phase.FAULT);
        state=make();
    }
    void recover() {
        problem="";token=0;wanted=LoadSpec.NEUTRAL;proven=LoadSpec.NEUTRAL;
        to(LiftState.Phase.NEUTRAL);
        state=make();
    }

    private void rack(){rack(SetResult.End.WEIGHT_OFF);}
    private void rack(SetResult.End why) {
        racked=true;offAsked=false;shown=0;speed=watts=0;position=0;docked=true;
        SetResult r=new SetResult();
        r.end=why;r.endWallMs=wall;r.endMs=now;r.beginWallMs=wall-(now-onAt);r.beginMs=onAt;
        r.activeMs=now-onAt;r.tensionMs=Math.max(0,r.activeMs-waitMs);
        r.spec=wanted;r.reps=new ArrayList<>(reps);
        for(RepResult x:reps){r.volume+=x.volume;r.work+=x.work;r.range=Math.max(r.range,x.range);r.maxPower=Math.max(r.maxPower,x.maxPower);}
        r.averageWeight=wanted.base/10d;
        r.oneRepMax=reps.isEmpty()?0:wanted.base/10d*(1+reps.size()/30d)*(rules.bar?2:1);
        int of=token;
        to(LiftState.Phase.READY);
        if(listener!=null)listener.stretch(of,r);
    }
    /** One 20 ms step of the pull: up in liftMs, down in lowerMs, along a half sine. */
    private void move() {
        if(racked)return;
        double target=wanted.base/10d;
        shown=Math.min(target,shown+17.5*SAMPLE_MS/1000);
        long t=now-onAt-waitMs;
        int cycle=liftMs+lowerMs,n=t<0?-1:(int)(t/cycle);
        double old=position;
        if(n<0 || n>=pulls)position=0;
        else {
            long at=t%cycle;
            position=at<liftMs?range*(1-Math.cos(Math.PI*at/liftMs))/2:range*(1+Math.cos(Math.PI*(at-liftMs)/lowerMs))/2;
        }
        speed=(position-old)*1000/SAMPLE_MS;
        watts=speed>0?speed*target*rules.arms():0;           // lb*in/s, the stored unit
        most=Math.max(most,watts);
        if(rules.counts && n>held && held<pulls)count(target);
        if(offAfterLast && n>=pulls)off(LiftState.Who.HANDLE);
    }
    private void count(double lb) {
        held++;
        RepResult r=new RepResult();
        r.number=before+counted+1;
        double tired=1-fade*(held-1);
        r.endWallMs=wall;r.beginWallMs=wall-liftMs-lowerMs;r.endMs=now;r.beginMs=now-liftMs-lowerMs;
        r.base=lb;r.averageWeight=r.maxWeight=lb;
        r.ecc=wanted.ecc/10.;if(wanted.romMode==0)r.chains=wanted.rom/10.;else r.flex=wanted.rom/10.;      // as RepCounter: the saved modes
        r.low=0;r.high=r.range=range*(1-(held%3)*.015);r.distance=2*r.range;
        r.work=r.range*lb*rules.arms();r.volume=lb*rules.arms();
        r.averageSpeed=r.range*1000/liftMs*tired;r.maxUp=r.averageSpeed*Math.PI/2;r.maxDown=-r.range*1000/lowerMs;
        r.meanUp=r.boardMeanUp=r.averageSpeed;r.meanDown=r.maxDown*.64;
        r.maxPower=r.maxUp*lb*rules.arms();r.speedAtMaxPower=r.maxUp;r.weightAtMaxPower=lb;
        r.maxPowerMs=now-lowerMs-liftMs/2;r.maxRangeMs=now-lowerMs;
        r.upTo=r.downFrom=r.high;r.lowInRange=low;r.highInRange=high;
        r.leftArm=r.rightArm="ExtendedMoving";
        r.tension=new float[]{(float)lb,(float)lb};r.power=new float[]{0,(float)r.maxPower,0};
        counted++;reps.add(r);
        if(held==1 && before==0){first=r;return;}            // rep 1 counts only once a second one follows
        if(listener==null)return;
        if(first!=null){listener.rep(token,first);first=null;}
        listener.rep(token,r);
    }
    private MotorSample read() {
        try {
            JSONObject b=new JSONObject().put("base_weight_applied_lbs",racked?5:wanted.base/10d)
                    .put("total_weight_applied_lbs",racked?5:shown).put("motor_tension_lbs",racked?4.2:shown)
                    .put("position_motor_in",position).put("position_cable_left_in",position/2).put("position_cable_right_in",position/2)
                    .put("speed_motor_ips",speed).put("is_racked",racked).put("is_grounded",position<.4)
                    .put("control_mode",10).put("spotter_mode",wanted.spotter).put("rom_weight_mode",wanted.romMode);
            return MotorSample.parse(new JSONObject().put("timestamp-mcb",now).put("body",b),now);
        } catch(JSONException impossible){throw new IllegalStateException(impossible);}
    }
    /** Another app has the trainer: as in MotorLink the reason stands in both fields. */
    private boolean taken(){return phase==LiftState.Phase.FAULT && !blocked.isEmpty() && blocked.equals(problem);}
    private LiftState make() {
        boolean ready=phase==LiftState.Phase.READY,may=ready && blocked.isEmpty();
        int visible=before+(counted==1 && first!=null?0:counted);
        return new LiftState(phase,phase==LiftState.Phase.NEUTRAL?0:token,proven,by,racked,docked,phase!=LiftState.Phase.CLOSED && phase!=LiftState.Phase.CONNECTING,
                may,ready || taken()?blocked:"",problem,sample,racked?wanted.base/10d:shown,visible,position,watts);
    }
}
