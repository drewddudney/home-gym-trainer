package app.homegym;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import static app.homegym.GymScreen.*;

/** The strength score: whole body, upper body, lower body, core and the muscles, with its way over time. Also its card at Home and the
 *  one on the page of a finished workout. Every number the server worked out itself is called an estimate. */
final class StrengthPage extends FrameLayout {
    private static final int PANEL=0xff15191f;                 // what the weaker colour of an estimate is mixed with
    private static final String TITLE="Strength Score";
    private static final String[] SPANS={"3 months","1 year","All"};
    private static final int[] DAYS={91,365,0};
    private final MainActivity a;
    private final Household.Member who;
    private final Runnable close;
    private final int color;
    private int which=Strength.WHOLE,span=1;

    StrengthPage(MainActivity a,Household.Member who,Runnable close) {
        super(a);
        this.a=a;this.who=who;this.close=close;
        color=a.color(who.name);
        setBackgroundColor(Look.GROUND);
        setClickable(true);                                    // nothing below may be hit through the page
        render();
        Strength.ask(a,who,false,this::shown);
    }
    private void shown(){if(isAttachedToWindow())render();}

    private void render() {
        removeAllViews();
        a.clock(this);
        Look.round(a,this,Look.Mark.BACK,Look.SIDE,74,64,"Done",close);
        Look.words(this,TITLE,124,66,800,80,52,Look.heavy(a),WHITE);
        Look.right(this,who.name,740,74,300,64,24,Look.medium(a),Look.SECOND);
        Strength s=Strength.known(who.uid);
        if(s==null){empty(Strength.why(who.uid),Strength.silent(who.uid)?
                "The score comes from there. Your workouts go on without it.":"");return;}
        if(s.now==null){empty("No score yet",needs(s));return;}

        TextView big=Look.words(this,LiftSummary.number(s.now.score[which]),Look.SIDE,184,700,124,116,Look.heavy(a),WHITE);
        big.setLetterSpacing(0);
        Look.words(this,s.now.estimated?"estimated":"recorded",Look.SIDE+Look.wide(big)+14,216,300,124,28,Look.medium(a),Look.SECOND);
        Look.words(this,moved(s.change(which,30)),Look.SIDE,314,700,38,26,Look.medium(a),s.change(which,30)>0?color:Look.SECOND);
        FrameLayout bar=Look.box(this,Look.SIDE,386,Look.WIDE,128,Look.FILL,36);
        for(int i=0;i<4;i++)region(bar,s,i);
        chart(s);
        muscles(s);
        Look.lines(this,(s.anchored?"Worked out from your weight and reps since your last recorded score, usually within 5%."
                :"Worked out from your weight and reps alone, so take it as a rough number.")
                +" Warm-ups do not count.",Look.SIDE,1726,Look.WIDE,2,22,Look.medium(a),Look.SECOND);
        boolean old=Strength.silent(who.uid);
        Look.words(this,(old?Strength.why(who.uid)+". This is from ":"As of ")+new SimpleDateFormat("EEE, MMM d 'at' h:mm a",Locale.US).format(new Date(s.asked)),
                Look.SIDE,1802,Look.WIDE,32,21,Look.medium(a),old?Look.WARN:Look.THIRD);
    }
    private void empty(String title,String more) {
        Look.fit(Look.middle(this,title,60,820,960,64,44,Look.heavy(a),WHITE),960,44,.7f);
        TextView t=Look.lines(this,more,140,896,800,3,26,Look.medium(a),Look.SECOND);
        t.setGravity(Gravity.CENTER_HORIZONTAL);
    }
    /** "Lift for your legs and core once". */
    private static String needs(Strength s) {
        StringBuilder b=new StringBuilder();
        for(String m:s.missing)b.append(b.length()==0?"":" and ").append(m.equals("core")?"core":m+" body");
        return b.length()==0?"It starts with your first workout.":"It starts once you have trained your "+b+" as well.";
    }
    private static String moved(int by){return by==0?"No change in 30 days":(by>0?"+":"−")+Math.abs(by)+" in 30 days";}

    /** The four scores side by side. The marked one is what stands above and in the curve. */
    private void region(FrameLayout bar,Strength s,int i) {
        boolean on=i==which;
        FrameLayout part=Look.box(bar,4+248*i,4,248,120,on?Look.THUMB:0,32);
        TextView v=Look.middle(part,LiftSummary.number(s.now.score[i]),0,20,248,46,38,Look.heavy(a),WHITE);
        v.setLetterSpacing(0);
        Look.middle(part,Strength.NAMES[i],0,68,248,30,21,Look.medium(a),on?WHITE:Look.SECOND);
        part.setSelected(on);
        Look.tap(a,part,Strength.NAMES[i]+" "+s.now.score[i]+", "+moved(s.change(i,30)),32,()->{which=i;render();});
    }
    private void chart(Strength s) {
        Look.heading(a,this,"History",572,null);
        FrameLayout bar=Look.segments(a,this,SPANS,span,600,570,440,56,i->{span=i;render();});
        for(int i=0;i<SPANS.length;i++)bar.getChildAt(i).setContentDescription(SPANS[i]+" of history");
        long from=DAYS[span]==0?0:System.currentTimeMillis()-DAYS[span]*Strength.DAY;
        List<Strength.Point> line=s.since(from);
        Curve c=place(this,new Curve(a,line,which,color,Math.max(from,line.isEmpty()?0:line.get(0).at),36),Look.SIDE,650,Look.WIDE,420);
        c.setContentDescription(Strength.NAMES[which]+" from "+c.first()+" to "+c.last()+", "+SPANS[span]);
        boolean measured=false;
        for(Strength.Point p:line)measured|=!p.estimated;
        if(!measured)return;
        Look.box(this,Look.SIDE,1099,34,5,color,2);Look.words(this,"Recorded",86,1084,140,34,20,Look.medium(a),Look.SECOND);
        Look.box(this,226,1100,34,3,faded(color),2);Look.words(this,"Estimated",272,1084,160,34,20,Look.medium(a),Look.SECOND);
    }
    private void muscles(Strength s) {
        Look.heading(a,this,"Muscles",1168,null);
        int top=1;
        for(int v:s.muscles.values())top=Math.max(top,v);
        for(int i=0;i<Strength.MUSCLES.length;i++) {
            Integer v=s.muscles.get(Strength.MUSCLES[i]);
            int x=Look.SIDE+520*(i/5),y=1240+92*(i%5);
            Look.words(this,Strength.MUSCLES[i],x,y,300,36,25,Look.medium(a),WHITE);
            Look.right(this,v==null?"—":LiftSummary.number(v),x+280,y,200,36,25,Look.semi(a),WHITE);
            place(this,new Look.Bar(a,v==null?0:v,top,color),x,y+46,480,8);
        }
    }
    static int faded(int color){return Dashboard.blend(PANEL,color,.62f);}

    /** The way of one score. A recorded stretch is drawn stronger than an estimated one. */
    private static final class Curve extends View {
        private final List<Strength.Point> line;
        private final int which,color,right;
        private final long from,to;
        private final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        private final GymScreen a;
        private int low=Integer.MAX_VALUE,high=0;
        Curve(GymScreen a,List<Strength.Point> line,int which,int color,long from,int right) {
            super(a);
            this.a=a;this.line=line;this.which=which;this.color=color;this.from=from;this.right=right;
            setLayerType(LAYER_TYPE_SOFTWARE,null);            // Android 6 keeps the picture of every new path for good, but not here
            to=Math.max(System.currentTimeMillis(),line.isEmpty()?0:line.get(line.size()-1).at);
            for(Strength.Point q:line){low=Math.min(low,q.score[which]);high=Math.max(high,q.score[which]);}
        }
        int first(){return line.isEmpty()?0:line.get(0).score[which];}
        int last(){return line.isEmpty()?0:line.get(line.size()-1).score[which];}
        private final List<Path> stretches=new ArrayList<>();
        private float x,y,w,h,up;
        private int step,bottom,top;
        @Override protected void onSizeChanged(int width,int height,int oldw,int oldh) {
            stretches.clear();
            if(line.isEmpty())return;
            step=step(high-low);
            bottom=Math.max(0,(low-1)/step*step);
            top=Math.max(bottom+step,(high/step+1)*step);
            w=width-(right==0?6:64);h=height-(right==0?8:44);up=right==0?4:14;
            Path path=null;
            for(int i=0;i<line.size();i++) {
                Strength.Point q=line.get(i);
                if(i>0 && (i==1 || q.estimated!=line.get(i-1).estimated)) {
                    path=new Path();
                    path.moveTo(x,y);
                    stretches.add(path);
                }
                x=w*Math.max(0,q.at-from)/Math.max(1f,to-from);
                y=up+(h-up-4)*(top-q.score[which])/(float)(top-bottom);
                if(i>0)path.lineTo(x,y);
            }
        }
        @Override protected void onDraw(Canvas c) {
            if(line.isEmpty())return;
            if(right>0) {
                p.setTypeface(Look.medium(a));p.setTextSize(20);
                for(int v=bottom;v<=top;v+=step) {
                    float y=up+(h-up-4)*(top-v)/(top-bottom);
                    p.setStyle(Paint.Style.FILL);p.setColor(Look.LINE);c.drawRect(0,y,w,y+1,p);
                    p.setColor(Look.THIRD);p.setTextAlign(Paint.Align.RIGHT);c.drawText(LiftSummary.number(v),getWidth(),y+7,p);
                }
                dates(c,w,getHeight()-8);
            }
            p.setStyle(Paint.Style.STROKE);p.setStrokeJoin(Paint.Join.ROUND);p.setStrokeCap(Paint.Cap.ROUND);
            boolean estimated=line.size()>1 && line.get(1).estimated;
            for(Path path:stretches) {
                p.setColor(estimated?faded(color):color);p.setStrokeWidth(estimated?3:5);
                c.drawPath(path,p);
                estimated=!estimated;
            }
            p.setStyle(Paint.Style.FILL);p.setColor(color);
            c.drawCircle(x,y,right==0?5:7,p);
        }
        private void dates(Canvas c,float w,float y) {
            long days=(to-from)/Strength.DAY;
            int months=days<130?1:days<500?2:4;
            Calendar d=Calendar.getInstance();
            d.setTimeInMillis(from);
            d.set(Calendar.DAY_OF_MONTH,1);d.set(Calendar.HOUR_OF_DAY,0);d.set(Calendar.MINUTE,0);d.add(Calendar.MONTH,1);
            SimpleDateFormat f=new SimpleDateFormat(days<500?"MMM":"MMM yyyy",Locale.US);
            p.setColor(Look.THIRD);p.setTextAlign(Paint.Align.LEFT);
            for(;d.getTimeInMillis()<to;d.add(Calendar.MONTH,months)) {
                float x=w*(d.getTimeInMillis()-from)/(float)(to-from);
                if(x+70<=w)c.drawText(f.format(d.getTime()),x,y,p);
            }
        }
    }
    /** Three to six lines, at round numbers. */
    static int step(int range) {
        for(int s:new int[]{5,10,20,50,100,200,500})if(range/s<5)return s;
        return 1000;
    }

    // ---------------------------------------------------------------- the card at Home

    static void card(MainActivity a,FrameLayout page,int x,int y) {
        Household.Member who=a.primary;
        if(who==null)return;
        FrameLayout card=place(page,new FrameLayout(a),x-20,y-10,Look.WIDE+40,370);
        fill(a,card,who);
        a.tap(card,TITLE+" • Open",a::strength);
        card.setForeground(new android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x1cffffff),null,shape(WHITE,28,0)));
        Strength.ask(a,who,false,()->{if(card.isAttachedToWindow()){card.removeAllViews();fill(a,card,who);}});
    }
    private static void fill(MainActivity a,FrameLayout card,Household.Member who) {
        TextView name=Look.words(card,TITLE,20,10,600,52,36,Look.title(a),WHITE);
        place(card,new Look.Art(a,Look.Mark.NEXT,Look.SECOND),24+Look.wide(name),14,40,48);
        Strength s=Strength.known(who.uid);
        if(s==null || s.now==null) {
            Look.words(card,s!=null?needs(s):Strength.why(who.uid),20,84,960,40,24,Look.medium(a),Look.SECOND);
            return;
        }
        int by=s.change(0,30);
        TextView big=Look.words(card,LiftSummary.number(s.now.score[0]),20,78,300,72,60,Look.heavy(a),WHITE);
        big.setLetterSpacing(0);
        Look.words(card,s.now.estimated?"estimated":"recorded",30+Look.wide(big),102,200,40,24,Look.medium(a),Look.SECOND);
        Look.words(card,moved(by),20,156,440,34,22,Look.medium(a),by>0?a.color(who.name):Look.SECOND);
        for(int i=1;i<4;i++) {
            int left=20+150*(i-1);
            Look.words(card,LiftSummary.number(s.now.score[i]),left,232,140,46,34,Look.heavy(a),WHITE).setLetterSpacing(0);
            Look.words(card,Strength.NAMES[i].replace(" Body",""),left,280,146,30,21,Look.medium(a),Look.SECOND);
        }
        long from=System.currentTimeMillis()-182*Strength.DAY;
        List<Strength.Point> line=s.since(from);
        place(card,new Curve(a,line,0,a.color(who.name),from,0),540,96,480,204);
        Look.words(card,"26 weeks",540,308,160,28,18,Look.medium(a),Look.THIRD);
        Look.right(card,Strength.silent(who.uid)?"From "+new SimpleDateFormat("MMM d",Locale.US).format(new Date(s.asked)):"Now",820,308,195,28,18,Look.medium(a),Look.THIRD);
    }

    // ---------------------------------------------------------------- after a workout

    interface Open {void page(Household.Member who);}
    /** The score after this workout and what it changed, among the numbers of the page. Fills itself when the home server has the workout. */
    static void result(MainActivity a,LiftSummary.Figures to,String uid,String activity,int color,Open open) {
        Household.Member who=null;
        for(Household.Member m:a.people==null?new ArrayList<Household.Member>():a.people.members)if(m.uid.equals(uid))who=m;
        if(who==null)return;
        FrameLayout cell=to.next();
        place(cell,new Result(a,who,activity,color,open),0,0,cell.getLayoutParams().width,cell.getLayoutParams().height);
    }
    /** The workout is on the home server now. */
    static void sent(ViewGroup page) {
        for(int i=0;i<page.getChildCount();i++) {
            View v=page.getChildAt(i);
            if(v instanceof Result)((Result)v).ask(true);
            else if(v instanceof ViewGroup)sent((ViewGroup)v);
        }
    }
    private static final class Result extends FrameLayout {
        private final MainActivity a;
        private final Household.Member who;
        private final String activity;
        private final int color;
        private int asked;
        Result(MainActivity a,Household.Member who,String activity,int color,Open open) {
            super(a);
            this.a=a;this.who=who;this.activity=activity;this.color=color;
            Look.tap(a,this,TITLE,28,()->open.page(who));
        }
        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            fill();
            LiftHistory.Done d=LiftHistory.known(activity);
            if(points()==null && (d==null || d.status==LiftStore.Status.SENT))ask(false);
        }
        private Strength.Point[] points(){Strength s=Strength.known(who.uid);return s==null?null:s.of(LiftHistory.id(activity));}
        void ask(boolean now) {
            if(points()!=null || asked++>2)return;
            Strength.ask(a,who,now,()->{if(isAttachedToWindow())fill();});
        }
        private void fill() {
            removeAllViews();
            Strength.Point[] p=points();
            int by=p==null || p[0]==null?0:p[1].score[0]-p[0].score[0];
            int x=LiftSummary.Figures.fill(a,this,p==null?"—":LiftSummary.number(p[1].score[0]),"",p!=null && p[1].estimated?"Strength score, estimated":"Strength score");
            if(by!=0)Look.words(this,(by>0?"+":"−")+Math.abs(by),x+10,15,100,50,22,Look.semi(a),by>0?color:Look.SECOND);
            setContentDescription(p==null?TITLE+" not here yet. Open":TITLE+" "+p[1].score[0]+(p[1].estimated?", estimated":"")+". Open");
        }
    }
}
