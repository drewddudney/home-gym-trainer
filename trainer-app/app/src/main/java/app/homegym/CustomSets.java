package app.homegym;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import app.homegym.CustomDraft.Dose;
import app.homegym.CustomDraft.Place;
import app.homegym.LiftSheet.Mode;
import static app.homegym.GymScreen.place;

/** The sets of one movement: reps or time, share of the suggested weight, warm-up and weight modes, for all sets at once or for one. */
final class CustomSets extends FrameLayout {
    private final MainActivity a;
    private final Place p;
    private final JSONObject m;
    private final boolean rounds,counted,weight;
    private final Runnable changed;
    private int tab=-1;                                    // the set that is changed, -1 = all of them
    private final FrameLayout front;
    private TextView goal,share;
    private final List<Mark> marks=new ArrayList<>();
    private final List<TextView> lines=new ArrayList<>();

    CustomSets(MainActivity a,Place p,JSONObject m,boolean rounds,Runnable changed,Runnable close) {
        super(a);
        this.a=a;this.p=p;this.m=m;this.rounds=rounds;this.changed=changed;
        counted=CustomDraft.counted(m);weight=counted;
        if(p.count==1)tab=0;
        setBackgroundColor(Look.GROUND);
        LiftSheet.shield(this);
        Look.round(a,this,Look.Mark.BACK,Look.SIDE,74,64,"Back to the workout",close);
        FrameLayout frame=Look.box(this,Look.SIDE,172,150,136,Look.FILL,24);
        frame.setClipToOutline(true);
        place(frame,CustomBuilder.picture(a,m),0,8,150,120);
        String hint=hint();
        TextView name=Look.lines(this,m==null?"Unknown movement":m.optString("name").trim(),216,0,824,2,46,Look.heavy(a),Look.LABEL);
        name.setLineSpacing(2,1);
        int h=Look.tall(name),y=240-(h+(hint.isEmpty()?0:42))/2;
        ((LayoutParams)name.getLayoutParams()).topMargin=y;
        if(!hint.isEmpty())Look.fit(Look.words(this,hint,216,y+h+8,824,34,22,Look.medium(a),Look.SECOND),824,22,.8f);
        front=place(this,new FrameLayout(a),0,356,1080,1420);
        Look.button(a,this,"Done",290,1800,500,88,a.accent(),close);
        build();
    }
    private String hint() {
        if(m==null)return "";
        if(m.optBoolean("isTwoSided"))return "One side after the other. The goal is for each side.";
        if(counted && m.optBoolean("isAlternating"))return "Left and right count together: 20 reps are 10 for each arm.";
        return counted?"":CustomDraft.machine(m)?"The trainer does not count this one. It goes by the clock.":"Off the trainer, by the clock.";
    }
    private List<Dose> chosen(){return tab<0?p.played():Collections.singletonList(p.played().get(tab));}
    private Dose one(){return chosen().get(0);}

    /** Everything whose number depends on the sets. fresh() fills it, so that a held button stays the same button. */
    private void build() {
        front.removeAllViews();marks.clear();lines.clear();
        int y=0;
        if(p.count>1) {
            for(int i=-1;i<p.count;i++) {
                int at=i;
                TextView t=Look.middle(front,i<0?"All sets":""+(i+1),i<0?Look.SIDE:Look.SIDE+158+82*i,y,i<0?142:70,70,23,Look.semi(a),tab==i?Look.GROUND:Look.LABEL);
                t.setBackground(Look.shape(tab==i?Look.LABEL:Look.FILL,35));t.setSelected(tab==i);
                Look.tap(a,t,i<0?"All sets":"Set "+(i+1),35,()->{tab=at;build();});
            }
            y+=92;
        }
        boolean clock=one().reps==0;
        if(counted) {
            FrameLayout by=Look.segments(a,front,new String[]{"Reps","Time"},clock?1:0,Look.SIDE,y+35,270,60,i->{for(Dose d:chosen())CustomDraft.timed(d,i==1,m);changed.run();build();});
            by.getChildAt(0).setContentDescription("By reps");by.getChildAt(1).setContentDescription("By the clock");
        } else Look.words(front,"Time",Look.SIDE,y,300,130,28,Look.semi(a),Look.LABEL);
        // With all sets chosen each goes on from its own number, so that a lighter first set stays the lighter one.
        goal=big(y,clock?"seconds":"reps",way->{
            for(Dose d:chosen()) {
                if((d.reps==0)!=clock)continue;
                int now=clock?d.seconds:d.reps,step=clock?now+way>=120 || way<0 && now>120?15:5:1;
                int to=Math.max(clock?5:1,Math.min(clock?CustomDraft.SECONDS:CustomDraft.REPS,now+way*step));
                if(clock)d.seconds=to;else d.reps=to;
            }
        });
        y+=130;
        if(weight) {
            Look.line(front,Look.SIDE,y,Look.WIDE);
            Look.words(front,"Weight",Look.SIDE,y+30,400,36,28,Look.semi(a),Look.LABEL);
            Look.words(front,"of the suggested weight",Look.SIDE,y+68,400,32,22,Look.medium(a),Look.SECOND);
            share=big(y,"percent",way->{
                for(Dose d:chosen())d.percent=Math.max(10,Math.min(CustomDraft.PERCENT,(d.percent+way*5)/5*5));
            });
            y+=130;
            Look.line(front,Look.SIDE,y,Look.WIDE);
            mark(null,Look.SIDE,y,Look.WIDE,104,()->{
                boolean on=!all(null);
                for(Dose d:chosen()){d.warmUp=on;if(on && d.percent==100)d.percent=CustomDraft.WARM_UP;else if(!on && d.percent==CustomDraft.WARM_UP)d.percent=100;}
            });
            y+=138;
            about("Weight modes","About weight modes",Look.SIDE,y,LiftSheet.ABOUT_MODES);about("Assistance","About assistance",560,y,LiftSheet.ABOUT_HELP);
            y+=54;
            for(Mode w:Mode.values()) {
                int k=w.ordinal(),x=k<3?Look.SIDE:560;
                if(k%3>0)Look.line(front,x+52,y+84*(k%3),428);
                mark(w,x,y+84*(k%3),480,84,()->{boolean on=!all(w);for(Dose d:chosen())if(CustomDraft.allowed(m,w,d))CustomDraft.mode(d,w,on);});
            }
            y+=294;
        } else {
            Look.line(front,Look.SIDE,y,Look.WIDE);
            y+=40;
        }
        int h=Math.min(64,(1424-y)/Math.max(1,p.count));
        if(p.count>1)for(int i=0;i<p.count;i++) {
            int at=i;
            if(i>0)Look.line(front,Look.SIDE,y+h*i,Look.WIDE);
            Look.words(front,(rounds?"Round ":"Set ")+(i+1),Look.SIDE,y+h*i,150,h,23,Look.semi(a),Look.LABEL);
            TextView t=Look.words(front,"",190,y+h*i,850,h,22,Look.medium(a),Look.SECOND);
            Look.tap(a,t,"Change set "+(i+1),0,()->{tab=at;build();});
            lines.add(t);
        }
        fresh();
    }
    private void about(String title,String label,int x,int y,String words) {
        TextView t=Look.words(front,title,x,y,300,46,24,Look.semi(a),Look.SECOND);
        FrameLayout i=CustomBuilder.sign(a,front,CustomBuilder.Sign.ABOUT,x+Look.wide(t)+4,y-2,50,50,0,label,()->a.ask(title,words,new String[0],k->{}));
        View ring=new View(a);
        android.graphics.drawable.GradientDrawable edge=Look.shape(0,13);
        edge.setStroke(2,Look.THIRD);
        ring.setBackground(edge);
        place(i,ring,12,12,26,26);
    }
    private interface Step {void by(int way);}
    private TextView big(int y,String what,Step step) {
        TextView v=Look.middle(front,"",636,y,328,130,56,Look.heavy(a),Look.LABEL);
        for(int way=-1;way<2;way+=2) {
            int by=way;
            Runnable r=()->{step.by(by);changed.run();fresh();};
            View b=CustomBuilder.sign(a,front,by<0?CustomBuilder.Sign.LESS:CustomBuilder.Sign.MORE,by<0?560:960,y+25,80,80,Look.FILL,(by<0?"Less ":"More ")+what,r);
            b.setOnLongClickListener(x->{                  // held: it goes on
                x.post(new Runnable(){@Override public void run(){if(x.isPressed() && x.isAttachedToWindow()){r.run();x.postDelayed(this,90);}}});
                return true;
            });
        }
        return v;
    }
    /** In every set that can have it. */
    private boolean all(Mode w){for(Dose d:chosen())if(w==null?!d.warmUp:CustomDraft.allowed(m,w,d) && !d.modes[w.ordinal()])return false;return may(w);}
    private boolean any(Mode w){for(Dose d:chosen())if(w==null?d.warmUp:d.modes[w.ordinal()])return true;return false;}
    private boolean may(Mode w){for(Dose d:chosen())if(w==null || CustomDraft.allowed(m,w,d))return true;return false;}

    private void fresh() {
        int low=1<<20,high=0,from=1<<20,to=0;
        boolean clock=one().reps==0;
        for(Dose d:chosen()) {
            int g=clock?d.seconds:d.reps;
            if((d.reps==0)==clock){low=Math.min(low,g);high=Math.max(high,g);}
            from=Math.min(from,d.percent);to=Math.max(to,d.percent);
        }
        goal.setText(MovementPage.amount(a,low==high?clock?CustomDraft.clock(low):low+(low==1?" rep":" reps"):low+"–"+high+(clock?" sec":" reps"),26));
        if(weight)share.setText(MovementPage.amount(a,(from==to?""+from:from+"–"+to)+" %",30));
        for(Mark k:marks)k.fresh();
        for(int i=0;i<lines.size();i++) {
            TextView t=lines.get(i);
            t.setText(Look.dots(CustomDraft.line(p.played().get(i),m)));
            t.setTextColor(tab<0 || tab==i?Look.LABEL:Look.THIRD);
        }
    }
    private void mark(Mode w,int x,int y,int wide,int high,Runnable flip) {
        Mark k=new Mark(w,x,y,wide,high);
        marks.add(k);
        Look.tap(a,k.box,k.name,20,()->{if(!may(w))return;flip.run();changed.run();fresh();});
    }
    /** A row with a switch: one of the weight modes, or the one for a warm-up (mode null). In the middle it is on in some of the sets. */
    private final class Mark extends LiftHud.Part {
        final Mode mode;final String name;final View box;
        private final int x,y,wide,high;
        Mark(Mode mode,int x,int y,int wide,int high) {
            super(CustomSets.this.a,front,x,y,wide,high);
            this.mode=mode;this.x=x;this.y=y;this.wide=wide;this.high=high;name=mode==null?"Warm-up":CustomDraft.word(mode);
            box=place(front,new View(CustomSets.this.a),x,y,wide,high);
        }
        void fresh() {
            boolean may=may(mode);
            key((all(mode)?1:any(mode)?2:0)+(may?4:0));
            box.setEnabled(may);
            LiftHud.label(box,name+(may?all(mode)?", on":any(mode)?", on in some sets":", off":", not for this movement"));
        }
        @Override void paint(Canvas c) {
            c.translate(x,y);
            boolean on=all(mode),some=any(mode),may=may(mode);
            float mid=high/2f;
            int ink=may?Look.LABEL:Look.THIRD,left=mode==null?0:52;
            if(mode!=null)LiftSheet.icon(this,c,mode,15,mid,may?0xffc7c7cc:Look.THIRD);
            String about=mode==null?"A lighter set to begin with, at "+CustomDraft.WARM_UP+" %":may?"":
                    mode==Mode.DROP && CustomDraft.allowed(m,mode,new Dose(1,0))?"Only with reps":"Not for this movement";
            p.setLetterSpacing(-.011f);
            text(c,name,left,about.isEmpty()?mid+9:mid-6,mode==null?28:25,ink,Look.semi(a),320,Paint.Align.LEFT);
            if(!about.isEmpty())text(c,about,left,mid+(mode==null?28:22),mode==null?22:20,may?Look.SECOND:Look.THIRD,Look.medium(a),600,Paint.Align.LEFT);
            p.setLetterSpacing(0);
            if(!may)return;
            float r=wide-1,l=r-78;
            fill(on?Look.LABEL:some?Look.THUMB:Look.RAISED);round(c,l,mid-23,r,mid+23,23);
            fill(on?Look.GROUND:some?Look.LABEL:0xffc7c7cc);c.drawCircle(on?r-23:some?(l+r)/2:l+23,mid,18,p);
        }
    }
}
