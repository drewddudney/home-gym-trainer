package app.homegym;

import android.graphics.*;
import android.widget.FrameLayout;
import java.util.List;

/** Between two sets: what was just done, and what comes next. Lies under the dial, which keeps showing the clock.
 *  Its dark ground (Page) is a view of its own, so that the music lights fit between the ground and the words. */
final class LiftRest extends FrameLayout {
    private final Summary summary;
    private final Next next;

    LiftRest(GymScreen a,LiftHud hud) {
        super(a);
        GymScreen.place(hud,this,0,0,1080,1920);
        summary=new Summary(a);
        next=new Next(a);
        setVisibility(INVISIBLE);
    }

    void hush(boolean on){next.setAlpha(on?0:1);}
    /** v null = not between sets. */
    void show(LiftView v,LiftHud.Face f,int accent,long now) {
        int want=v==null?INVISIBLE:VISIBLE;
        if(getVisibility()!=want)setVisibility(want);
        if(v==null)return;
        summary.take(v);
        next.take(v);
    }

    /** The numbers of one saved set, all measured. Pure, for tests. */
    static final class Numbers {
        String title="",volume="",work="",workUnit="J",tension="",reps="",goal="",weight="";
        double[] watts=new double[0],low=new double[0],high=new double[0];
        static Numbers of(LiftTurn t) {
            Numbers n=new Numbers();
            double volume=0,work=0;
            long tension=0;
            int reps=0,count=t.reps();
            n.watts=new double[count];n.low=new double[count];n.high=new double[count];
            LoadSpec spec=t.spec;
            for(SetResult part:t.parts) {
                volume+=part.volume;work+=part.work*LiftHud.METRIC;tension+=part.tensionMs;
                if(part.spec!=null)spec=part.spec;
                for(RepResult r:part.reps) {
                    n.watts[reps]=r.maxPower*LiftHud.METRIC;n.low[reps]=r.low;n.high[reps++]=r.high;
                }
            }
            n.title=t.name;
            n.volume=LiftHud.thousands(Math.round(volume));
            if(work>=1000){n.work=Math.round(work/100)/10d+"";n.workUnit="kJ";}
            else n.work=Long.toString(Math.round(work));
            n.tension=LiftHud.time(tension/1000);
            n.reps=Integer.toString(reps);
            n.goal=t.kind==LiftTurn.Kind.TIMED?"":t.openEnded || t.goal<=0?"":""+t.goal;
            boolean bar=t.rules!=null && t.rules.bar;
            n.weight=spec==null?"–":LiftHud.pounds(spec.dial()*(bar?2:1));
            return n;
        }
    }

    static final class Page extends LiftHud.Part {
        private boolean on;
        Page(GymScreen a,LiftHud hud){super(a,hud,0,0,1080,1920);}
        void take(boolean on){this.on=on;key(on?2:1);}
        @Override void paint(Canvas c){c.drawColor(on?0xff000000:0x8c000000);}
    }

    /** The set just done: two graphs and its five numbers. */
    private final class Summary extends LiftHud.Part {
        private Numbers n;
        private int color,reps;
        private LiftTurn shown;
        private String who="";
        private List<CueRules.Tip> tips;
        Summary(GymScreen a){super(a,LiftRest.this,0,236,1080,776);}
        void take(LiftView v) {
            LiftTurn done=LiftHud.lastDone(v);
            seen(done!=null);
            if(done==null || done==shown && done.reps()==reps)return;
            shown=done;reps=done.reps();
            tips=v.tipsOf==done.id?v.tips:null;
            n=Numbers.of(done);
            color=hud().color(done.lifter<0?0:done.lifter);
            who=LiftHud.here(v)>1?LiftHud.name(v,done.lifter)+" · ":"";
            who+=(done.warmUp?"Warm-up set":"Set "+done.set+(FreeLift.is(v.workout)?"":" of "+done.sets))+(done.side<0?"":done.side==0?" · Side 1":" · Side 2");
            key(LiftHud.mix(done.id*100L+reps,color));
        }
        @Override void paint(Canvas c) {
            if(n==null)return;
            Typeface semi=Look.semi(a);
            cap(c,who,40,282,26,LiftHud.SOFT,900,Paint.Align.LEFT);
            text(c,n.title,40,350,56,LiftHud.WHITE,Look.heavy(a),900,Paint.Align.LEFT);
            text(c,"Power",40,430,26,LiftHud.SOFT,semi,200,Paint.Align.LEFT);
            text(c,"Range",570,430,26,LiftHud.SOFT,semi,200,Paint.Align.LEFT);
            bars(c);range(c);
            String[] number={n.weight,n.reps,n.volume,n.work,n.tension},unit={shown.spring()?"":"lb","","lb",n.workUnit,""},
                    name={shown.spring()?"Level":LiftHud.unit(shown).equals("lb")?"Weight":LiftHud.unit(shown).replace("lb ","").replace("per","Per").replace("total","Total"),n.goal.isEmpty()?"Reps":"of "+n.goal+" reps","Volume","Work","Under tension"};
            for(int i=0;i<5;i++) {
                float x=40+204*i;
                text(c,number[i],x,696,44,LiftHud.WHITE,Look.heavy(a),unit[i].isEmpty()?184:150,Paint.Align.LEFT);
                if(!unit[i].isEmpty())text(c,unit[i],x+Math.min(150,wide(number[i],44,Look.heavy(a)))+7,696,24,LiftHud.SOFT,Look.medium(a),40,Paint.Align.LEFT);
                cap(c,name[i],x,732,22,LiftHud.SOFT,190,Paint.Align.LEFT);
            }
            int lines=tips==null?0:Math.min(2,tips.size());
            for(int i=0;i<lines;i++)cue(c,tips.get(i),822+70*i);
        }
        /** The coaching cue of the set, to read it once more. */
        private void cue(Canvas c,CueRules.Tip tip,int y) {
            cap(c,"Coaching cue"+(tip.rep>0?" · Rep "+Math.min(tip.rep,reps):""),40,y-32,22,LiftHud.SOFT,900,Paint.Align.LEFT);
            text(c,tip.rule.text,40,y,28,LiftHud.WHITE,Look.semi(a),1000,Paint.Align.LEFT);
        }
        private void bars(Canvas c) {
            int count=n.watts.length;
            double best=0;
            for(double w:n.watts)best=Math.max(best,w);
            if(count==0 || best<=0)return;
            float l=40,r=510,t=458,b=600,gap=count>20?3:6,w=(r-l-gap*(count-1))/count;
            for(int i=0;i<count;i++) {
                float x=l+i*(w+gap),y=b-(float)(n.watts[i]/best)*(b-t);
                fill(color);round(c,x,y,x+w,b,Math.min(6,w/2));
            }
            float y=b-.8f*(b-t);
            fill(0x99ffffff);
            for(float x=l;x<r;x+=10)c.drawRect(x,y,Math.min(r,x+5),y+1.6f,p);
            text(c,Math.round(best)+" W",r,430,26,LiftHud.WHITE,Look.semi(a),200,Paint.Align.RIGHT);
        }
        /** From the lowest to the highest point of every counted rep. */
        private void range(Canvas c) {
            int count=n.low.length;
            if(count==0)return;
            double low=1e9,high=-1e9;
            for(int i=0;i<count;i++){low=Math.min(low,n.low[i]);high=Math.max(high,n.high[i]);}
            if(high-low<.5)return;
            float l=570,r=1040,t=460,b=598,step=(r-l)/count;
            dashes(c,l,r,t);dashes(c,l,r,b);
            float[] line=new float[4*count+2];
            int at=0;
            for(int i=0;i<count;i++) {
                float y0=b-(float)((n.low[i]-low)/(high-low))*(b-t),y1=b-(float)((n.high[i]-low)/(high-low))*(b-t);
                line[at++]=l+i*step;line[at++]=y0;
                line[at++]=l+(i+.5f)*step;line[at++]=y1;
                if(i==count-1){line[at++]=r;line[at++]=y0;}
            }
            stroke(color,5);Shapes.line(c,p,line,at);
            text(c,Math.round(high-low)+" in",r,430,26,LiftHud.WHITE,Look.semi(a),200,Paint.Align.RIGHT);
        }
        private void dashes(Canvas c,float l,float r,float y) {
            fill(0x40ffffff);
            for(float x=l;x<r;x+=10)c.drawRect(x,y,Math.min(r,x+5),y+1.6f,p);
        }
    }

    private LiftHud hud(){return (LiftHud)getParent();}

    /** "Up next" and the name. In a hand-over the person comes first. */
    private final class Next extends LiftHud.Part {
        private String caption="",name="";
        Next(GymScreen a){super(a,LiftRest.this,0,980,1080,262);}
        void take(LiftView v) {
            LiftTurn t=v.turn;
            if(t!=null && (t.kind==LiftTurn.Kind.REST || t.status!=LiftTurn.Status.OPEN))t=v.next;
            boolean hand=v.stage==LiftView.Stage.HANDOVER;
            seen(t!=null && v.stage!=LiftView.Stage.GAP && !(hand && v.weightOn));
            if(t==null)return;
            caption=hand && t.lifter>=0?LiftHud.name(v,t.lifter)+"’s turn"+(v.mayTurnOn?" · Start when ready":""):"Up next";
            name=t.name;
            key(LiftHud.mix(LiftHud.mix(1,caption),name));
        }
        @Override void paint(Canvas c) {
            cap(c,caption,540,1038,28,LiftHud.SOFT,900);
            text(c,name,540,1122,72,LiftHud.WHITE,Look.heavy(a),960);     // the words of a song have the strip below
        }
    }
}
