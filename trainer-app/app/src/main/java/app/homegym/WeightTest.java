package app.homegym;

import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;

/** The first set of a movement nobody knows a weight for. A few easy reps, weight off, and the person says how that was; then the same
 *  with more, until it is right. Every try is this set from its start, so in the end only the set with the real weight is saved.
 *  Nothing here turns weight on or changes it while it is on: the card asks for the next number, and the dial and the handles do the rest. */
final class WeightTest {
    private WeightTest(){}
    /** LiftTurn.test. Above zero the test runs, and the number is the heaviest setting so far that was too light (tenths per arm).
     *  LEFT: skipped after a try, and the weight of that try is still on the dial. */
    static final int NONE=0,OFFER=-1,FOUND=-2,LEFT=-3,RUNS=1;
    /** What a tap says: LiftIntent.value. */
    static final int START=1,FAR=2,LIGHT=3,RIGHT=4,HEAVY=5,USE=6,SKIP=7;

    /** A counted set with a goal that begins without a number of its own. */
    static boolean fits(LiftTurn t) {
        return t.kind==LiftTurn.Kind.REPS && !t.spring() && t.goal>0 && t.seconds==0 && !t.openEnded && t.rules.counts && t.suggested<=0 && !t.changedByHand && t.parts.isEmpty();
    }
    static boolean offered(LiftView v) {
        LiftTurn t=v.turn;
        return t.test==OFFER && v.stage==LiftView.Stage.READY && v.mayTurnOn && fits(t) && t.spec.base<=LoadSpec.MIN;
    }
    /** So many reps are enough to feel a weight. */
    static int reps(LiftTurn t){return Math.min(t.goal,t.rules.alternating?4:3);}

    /** What an answer leads to: where the test is then, and the setting to load. base 0 = the one on the dial stays. */
    static final class Step {
        final int state,base;
        Step(int state,int base){this.state=state;this.base=base;}
    }
    /** null: that answer does not belong here. Never more than this person has just lifted, but for the next try. */
    static Step after(LiftTurn t,int said,int cap) {
        if(said==START)return t.test==OFFER && fits(t)?new Step(RUNS,0):null;
        if(said==SKIP)return t.test==NONE || t.test==LEFT?null:new Step(t.test>=RUNS && !t.parts.isEmpty()?LEFT:NONE,0);
        if(said==USE)return t.test==FOUND?new Step(NONE,0):null;
        if(t.test<RUNS || t.parts.isEmpty())return null;
        int now=t.parts.get(t.parts.size()-1).spec.base,unit=t.rules.bar?5:10;
        if(said==FAR || said==LIGHT) {
            int next=WeightRule.at(now+(said==FAR?Math.max(100,Math.min(now,200)):now<200?50:100),t.modes,t.rules.bar,cap).base;
            return next>now?new Step(Math.max(t.test,now),next):found(t,now,unit);      // the trainer gives no more
        }
        if(said==RIGHT)return found(t,now,unit);
        if(said!=HEAVY)return null;
        int easy=t.test>RUNS && t.test<now?t.test:0;
        return found(t,(easy+now)/2,unit);
    }
    /** For a set the plan wants lighter the same share of it, and the sets after it get the rest back. */
    private static Step found(LiftTurn t,int full,int unit) {
        return new Step(FOUND,Math.max(full*Math.min(t.percent,100)/100/unit*unit,LoadSpec.MIN));
    }

    static String pounds(int base,LiftTurn t){return LiftHud.pounds(base*(t.rules.bar?2:1))+" "+LiftHud.unit(t);}

    /** Above the dial, only with weight off. */
    @android.annotation.SuppressLint("ViewConstructor")
    static final class Card extends FrameLayout {
        private static final int W=690,H=430;
        interface Say {void test(int answer);}
        private final GymScreen a;
        private final Say say;
        private String shown="";
        Card(GymScreen a,FrameLayout parent,Say say) {
            super(a);this.a=a;this.say=say;
            GymScreen.place(parent,this,195,812,W,H);
            setClickable(true);                            // what lies under it is not meant
            setVisibility(GONE);
        }
        void show(LiftView v,int accent) {
            LiftTurn t=v.turn;
            boolean open=t!=null && !v.weightOn && v.stage==LiftView.Stage.READY && (t.test>=RUNS || t.test==FOUND);
            LiftHud.on(this,open);
            if(!open){shown="";return;}
            boolean asks=t.test>=RUNS && !t.parts.isEmpty();
            LoadSpec of=asks?t.parts.get(t.parts.size()-1).spec:t.spec;
            String no=v.mayTurnOn || v.blocked==null?"":v.blocked;       // this card stands where the screen says why weight cannot come on
            String key=t.id+" "+t.test+" "+asks+" "+of.base+" "+accent+" "+no;
            if(key.equals(shown))return;
            shown=key;
            removeAllViews();
            setBackground(Look.shape(0xf51c1c1e,44));
            String lb=pounds(of.base,t);
            Look.words(this,t.test==FOUND?"Your weight":"Weight test",40,30,360,40,26,Look.semi(a),LiftHud.SOFT);
            if(t.test==FOUND) {
                line(lb,86,58);
                body(t.percent<100?"The plan wants this set lighter. The next ones get more.":"For "+t.goal+" reps. Turn the dial if you want another weight.",no,164);
                button("Use This Weight",36,302,W-72,accent,USE);
                return;
            }
            TextView skip=Look.middle(this,"Skip",W-146,20,120,60,23,Look.semi(a),GymScreen.WHITE);
            skip.setBackground(Look.shape(Look.RAISED,30));
            a.tap(skip,"Skip the weight test",()->say.test(SKIP));
            if(asks) {
                line(t.goal+" reps with "+lb+" would be",92,34);
                button("Far Too Light",36,178,300,0,FAR);button("A Bit Light",354,178,300,0,LIGHT);
                button("Just Right",36,296,300,accent,RIGHT);button("Too Heavy",354,296,300,0,HEAVY);
            } else {
                line(reps(t)+" reps with "+lb,96,44);
                body("Turn weight on, lift "+reps(t)+" times, turn it off.\nThen say how it felt. It gets heavier step by step.",no,176);
            }
        }
        private void line(String s,int y,int px){Look.fit(Look.middle(this,s,24,y,W-48,72,px,Look.heavy(a),GymScreen.WHITE),W-56,px,.6f);}
        private void body(String s,String no,int y) {
            TextView v=Look.middle(this,no.isEmpty()?s:no,36,y,W-72,140,26,Look.medium(a),no.isEmpty()?LiftHud.SOFT:LiftHud.WARN);
            v.setSingleLine(false);v.setMaxLines(3);v.setLineSpacing(6,1);
        }
        private void button(String s,int x,int y,int w,int fill,int answer) {
            TextView v=Look.middle(this,s,x,y,w,100,28,Look.semi(a),fill==0?GymScreen.WHITE:GymScreen.ink(fill));
            v.setBackground(Look.shape(fill==0?Look.RAISED:fill,50));
            a.tap(v,s.toLowerCase(java.util.Locale.US),()->say.test(answer));
        }
    }
}
