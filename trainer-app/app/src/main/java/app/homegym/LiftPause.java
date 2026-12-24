package app.homegym;

import android.graphics.*;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;
import java.util.Locale;

/** Pages that stand over the workout: pause, trouble, and the red page while weight-off is not proven. */
final class LiftPause extends FrameLayout {
    interface Owner {
        LiftView currentTurn();
        void act(LiftIntent i);
        void moves();
        void end();
        /** Somebody joins, or one of two is done. */
        void partner();
        /** Leave the screen; the workout stays open and paused. */
        void leave();
    }
    enum Page {NONE,PAUSED,TROUBLE,RED}

    private final GymScreen a;
    private final Owner owner;
    private Page page=Page.NONE;
    private long drawn;                                // the set and the people it was made for
    private String shown="",why="";
    private TextView title,status,detail;
    private long since;                                // the trouble page is up since then
    private View go;
    private TextView clock,partner,hint;
    private Transport play;

    LiftPause(GymScreen a,FrameLayout parent,Owner owner) {
        super(a);
        this.a=a;this.owner=owner;
        GymScreen.place(parent,this,0,0,1080,1920);
        LiftSheet.shield(this);                            // nothing below may be touched
        setVisibility(GONE);
    }
    Page page(){return page;}

    /** Red beats trouble beats pause. */
    static Page of(LiftView v,boolean stuck) {
        return stuck?Page.RED:v==null?Page.NONE:v.stage==LiftView.Stage.TROUBLE?Page.TROUBLE:v.stage==LiftView.Stage.PAUSED?Page.PAUSED:Page.NONE;
    }
    private static final int FRESH_MS=1000,HELPER_MS=6000,HELP_MS=20000;
    /** Is everything good again, so that a tap really goes on? Without the helper a tap only asks for it once more. */
    static boolean healthy(LiftState s,long now,long waitedMs) {
        return s!=null && s.racked && fresh(s,now) && !s.fatal() && !other(s)
                && (s.guardReady || s.phase==LiftState.Phase.FAULT && (waitedMs>HELPER_MS || s.problem.equals(MotorLink.NO_HELPER)))
                && s.phase!=LiftState.Phase.LOST && s.phase!=LiftState.Phase.CONNECTING && s.phase!=LiftState.Phase.CLOSED;
    }
    private static boolean fresh(LiftState s,long now){return s.sample!=null && now-s.sample.receivedMs<=FRESH_MS;}
    /** Another training app has the trainer. */
    private static boolean other(LiftState s){return s.problem.equals(HouseholdOut.ON) || s.problem.equals(HouseholdOut.UNKNOWN);}
    /** The big line of the trouble page. Weight-off is never claimed before it is proven. */
    static String title(LiftState s,long now) {
        return s==null || s.racked && !fresh(s,now)?"No connection":s.racked?"Weight is off":other(s)?"Weight is on":"Turning weight off";
    }
    /** What to do now. */
    static String advice(LiftState s,long now,long waitedMs) {
        if(s!=null && !s.racked)return "Keep clear of the handles.";
        if(s!=null && other(s))return "Switch it off, then go on here. Your sets are saved.";
        if(s!=null && s.fatal())return "Your sets are saved. The workout waits for you after the restart.";
        if(healthy(s,now,waitedMs))return "Your sets are saved.";
        if(waitedMs>HELP_MS)return "Your sets are saved. If this stays, switch the trainer off at the bottom, then on again.";
        return "Your sets are saved. Connecting again.";
    }

    /** v null: no workout, only the red page can appear. */
    void show(LiftView v,boolean stuck) {
        Page want=of(v,stuck);
        long id=v==null || v.turn==null?0:LiftHud.mix(LiftHud.mix(v.turn.id,v.turn.name),LiftHud.here(v)*10+(v.workout==null?0:v.workout.uids.length));
        if(want==Page.PAUSED)id=LiftHud.mix(id,v.next==null?0:v.next.id);
        if(want!=page || want==Page.PAUSED && id!=drawn) {
            page=want;drawn=id;shown="";
            removeAllViews();
            if(want==Page.NONE){why="";setVisibility(GONE);return;}
            setVisibility(VISIBLE);
            if(want==Page.RED)red();else if(want==Page.TROUBLE)trouble();else paused(v);
        }
        if(want==Page.NONE || v==null)return;
        LiftState s=v.lift;
        why=want==Page.PAUSED?"":reason(why,s);
        if(want==Page.RED)return;
        String line,more="";
        if(want==Page.PAUSED) {
            line=weight(s,android.os.SystemClock.elapsedRealtime());
            if(v.notice!=null)more=v.notice;
        } else {
            long now=android.os.SystemClock.elapsedRealtime(),waited=now-since;
            line=why.isEmpty()?"The trainer did not answer":why;
            String head=title(s,now);
            if(!head.contentEquals(title.getText()))title.setText(head);
            more=advice(s,now,waited);
            on(go,healthy(s,now,waited));
        }
        if(clock!=null) {
            long left=v.clockEndsMs-android.os.SystemClock.elapsedRealtime();
            String time=time(v.clockEndsMs>0 && left>0?(left+999)/1000:0);
            if(!time.contentEquals(clock.getText()))clock.setText(time);
        }
        boolean off=s!=null && s.racked && !v.weightOn;
        String key=line+"|"+more+off;
        if(key.equals(shown))return;
        shown=key;
        if(partner!=null) {                            // who trains changes only while the weight is proven off
            partner.setEnabled(off);partner.setAlpha(off?1:.45f);
            hint.setText(off?"":"Turn the weight off first");
        }
        if(status!=null)status.setText(line);
        if(detail!=null)detail.setText(more);
    }
    /** What the last reading proved, nothing more. */
    static String weight(LiftState s,long now) {
        if(s!=null && s.racked && fresh(s,now))return "Weight is off";
        return s==null || s.phase==LiftState.Phase.CONNECTING || s.phase==LiftState.Phase.CLOSED?"Connecting to the trainer"
                :s.racked?"Trainer connection lost":"Turning weight off";
    }
    /** The first reason stays on the page: once the trainer is back it has nothing to complain about any more. */
    static String reason(String known,LiftState s) {
        if(s==null || s.problem==null || s.problem.isEmpty())return known;
        if(s.stillOn())return known.isEmpty()?"The trainer took too long to turn the weight off":known;
        // the title says that weight is off and the button says what to tap
        String why=s.problem.equals(LoadTurn.OFF_NOW)?"":plain(s.problem);
        return why.isEmpty()?known:why;
    }
    static String plain(String problem){return problem.replace(". Tap to continue","");}
    private static void on(View v,boolean shown){int s=shown?VISIBLE:INVISIBLE;if(v.getVisibility()!=s)v.setVisibility(s);}

    /** The same turn can become the last when a partner leaves. */
    static boolean targets(LiftView shown,LiftView live) {
        return live!=null && shown.token==live.token && shown.next==live.next && shown.stage==live.stage;
    }
    private void paused(LiftView v) {
        setBackgroundColor(0xf0000000);
        LiftTurn t=v.turn;
        // A clock that waits shows its time, a set its reps.
        boolean timed=t!=null && !t.onMachine();
        clock=null;
        TextView big=Look.middle(this,timed?"":"Paused",0,284,1080,130,timed?120:92,Look.heavy(a),GymScreen.WHITE);
        if(timed)clock=big;
        Look.middle(this,timed?t.kind==LiftTurn.Kind.REST?"Rest":"Paused":"",0,432,1080,48,30,Look.semi(a),GymScreen.WHITE);
        title=big;
        status=Look.middle(this,"",0,timed?486:416,1080,44,26,Look.medium(a),LiftHud.SOFT);
        if(t!=null && t.kind!=LiftTurn.Kind.REST) {
            String who=v.lifter>=0 && LiftHud.here(v)>1?v.workout.names[v.lifter]+" · ":"";
            Look.fit(Look.middle(this,who+t.name,60,timed?546:512,960,64,40,Look.heavy(a),GymScreen.WHITE),940,40,.6f);
            Look.middle(this,facts(v),40,timed?606:576,1000,46,26,Look.medium(a),LiftHud.SOFT);
        }
        detail=Look.middle(this,"",40,650,1000,44,25,Look.medium(a),LiftHud.WARN);
        play=new Transport(a,this,v,timed);
        LiftHud.label(LiftHud.press(a,this,438,719,204,204,102,()->owner.act(LiftIntent.screen(LiftIntent.Kind.RESUME))),"Resume workout");
        int times=again(v)?1:2;
        LiftHud.label(LiftHud.press(a,this,60,740,214,190,30,()->{
            if(!targets(v,owner.currentTurn()))return;
            for(int i=0;i<times;i++)owner.act(LiftIntent.screen(LiftIntent.Kind.BACK));
        }),"Back, "+play.before);
        if(!play.after.isEmpty())
            LiftHud.label(LiftHud.press(a,this,806,740,214,190,30,()->{if(targets(v,owner.currentTurn()))owner.act(LiftIntent.screen(LiftIntent.Kind.NEXT));}),"Skip to "+play.after);
        if(timed) {
            LiftHud.label(LiftHud.press(a,this,278,771,100,100,50,()->owner.act(LiftIntent.screen(LiftIntent.Kind.ADD_REST,10))),"Ten seconds more");
            LiftHud.label(LiftHud.press(a,this,702,771,100,100,50,()->owner.act(LiftIntent.screen(LiftIntent.Kind.ADD_REST,-10))),"Ten seconds less");
        }
        pill(FreeLift.is(v.workout)?"Change Movement":"Movements",48,1096,owner::moves);
        partner=null;
        int n=v.workout==null?0:v.workout.uids.length;
        if(n==1 || LiftHud.here(v)>1) {
            partner=pill(n==1?"Add Partner":"Finish One Partner",548,1096,owner::partner);
            hint=Look.middle(this,"",548,1050,484,36,22,Look.medium(a),LiftHud.SOFT);
        }
        pill("End Workout",48,1206,owner::end).setTextColor(LiftMenu.RED);
        pill("Save & Exit",548,1206,owner::leave);
        Look.middle(this,"The workout waits here and on Home.",40,1326,1000,40,23,Look.medium(a),LiftHud.MUTED);
        MusicControls music=MusicControls.get(a);
        if(music.now().phone)GymScreen.place(this,new MusicCard(a,music),40,1500,MusicCard.W,MusicCard.H);
    }
    /** "00:28", as on the household's pause page. */
    static String time(long seconds){return (seconds/60<10?"0":"")+seconds/60+(seconds%60<10?":0":":")+seconds%60;}
    private TextView pill(String name,int x,int y,Runnable click) {
        TextView b=Look.middle(this,name,x,y,484,88,27,Look.semi(a),GymScreen.WHITE);
        b.setBackground(Look.shape(Look.RAISED,44));
        Look.tap(a,b,name.toLowerCase(Locale.US),44,click);
        return b;
    }
    /** "Set 2 of 4 · 3 of 10 reps · 45 lbs per arm". */
    static String facts(LiftView v) {
        LiftTurn t=v.turn;
        if(t.kind==LiftTurn.Kind.REST)return LiftHud.clock(t.seconds);
        StringBuilder s=new StringBuilder(t.warmUp?"Warm-up set":"Set "+t.set+(FreeLift.is(v.workout)?"":" of "+t.sets));
        if(t.side>=0)s.append(" · Side ").append(t.side+1);
        if(t.kind==LiftTurn.Kind.REPS)s.append(" · ").append(v.goal>0?v.reps+" of "+v.goal+" reps":v.reps+(v.reps==1?" rep":" reps"));
        else s.append(" · ").append(LiftHud.time(t.seconds));
        if(t.onMachine())s.append(" · ").append(LiftHud.amount(v.weight,t));
        return s.toString();
    }

    private void trouble() {
        since=android.os.SystemClock.elapsedRealtime();
        setBackgroundColor(0xf5000000);
        title=Look.middle(this,"",40,560,1000,130,80,Look.heavy(a),LiftHud.WARN);
        status=lines(700,100,36,Look.semi(a),GymScreen.WHITE);
        detail=lines(806,90,27,Look.medium(a),LiftHud.SOFT);
        TextView b=Look.middle(this,"Tap to Continue",300,980,480,104,32,Look.semi(a),0xff000000);
        b.setBackground(Look.shape(GymScreen.WHITE,52));
        a.tap(b,"Continue the workout",()->owner.act(LiftIntent.screen(LiftIntent.Kind.RESUME)));
        go=b;go.setVisibility(INVISIBLE);
        pill("End Workout",298,1186,owner::end);
    }
    private TextView lines(int y,int h,int px,Typeface face,int ink) {
        TextView v=Look.middle(this,"",90,y,900,h,px,face,ink);
        v.setSingleLine(false);v.setMaxLines(2);
        return v;
    }

    /** Stays until readings prove the weight is off. There is nothing to tap: the hands belong on the handles. */
    private void red() {
        setBackgroundColor(0xffb3121d);
        Look.middle(this,"Weight may still be on",40,430,1000,150,86,Look.heavy(a),GymScreen.WHITE);
        String[] steps={"Press the button on a handle.","Let the handles go back slowly.","If it is still on, switch the trainer off at the wall."};
        for(int i=0;i<3;i++) {
            TextView n=Look.middle(this,Integer.toString(i+1),110,690+170*i,96,96,52,Look.heavy(a),0xffb3121d);
            n.setBackground(GymScreen.shape(GymScreen.WHITE,48,0));
            TextView t=Look.words(this,steps[i],240,680+170*i,760,116,42,Look.semi(a),GymScreen.WHITE);
            t.setSingleLine(false);t.setMaxLines(2);
        }
        Look.middle(this,"The app keeps turning it off. This page goes away when the trainer confirms it.",60,1260,960,60,25,Look.medium(a),0xffffdada);
        title=status=detail=null;
        announceForAccessibility("Weight may still be on. Press the button on a handle. Let the handles go back slowly.");
    }

    /** Back starts the set again; pressed twice it goes to the set before. A set without a rep has nothing to start again. */
    static boolean again(LiftView v){return v.reps>0 || previous(v)==null;}
    static String previous(LiftView v) {
        LiftTurn last=null;
        if(v.turns!=null)for(LiftTurn t:v.turns){if(t==v.turn)break;if(t.kind!=LiftTurn.Kind.REST)last=t;}
        return last==null?null:last.name;
    }

    /** Back or on, around the middle of the canvas. The menu over the workout draws the same. */
    static void arrows(LiftHud.Part on,Canvas c,int way) {
        // two triangles with round corners
        on.fill(LiftHud.WHITE);
        on.p.setStyle(Paint.Style.FILL_AND_STROKE);on.p.setStrokeWidth(5);on.p.setStrokeJoin(Paint.Join.ROUND);
        c.drawPath(Shapes.closed(-way*25,-18,way*1,0,-way*25,18),on.p);
        c.drawPath(Shapes.closed(way*2,-18,way*28,0,way*2,18),on.p);
        on.p.setStyle(Paint.Style.FILL);
    }
    /** Play, back and next with their names, and ten seconds more or less while a clock waits. */
    private static final class Transport extends LiftHud.Part {
        final String before,after;
        private final boolean timed;
        Transport(GymScreen a,FrameLayout parent,LiftView v,boolean timed) {
            super(a,parent,0,700,1080,260);
            this.timed=timed;
            LiftTurn t=v.turn;
            before=t==null?"":again(v)?"start this set again":previous(v);
            after=v.next==null?t!=null && v.turns!=null?FreeLift.is(v.workout)?"next set":"finish":"":v.next.kind==LiftTurn.Kind.REST?"rest":v.next.name;
        }
        @Override void paint(Canvas c) {
            fill(LiftHud.WHITE);c.drawCircle(540,821,102,p);
            fill(0xff000000);p.setStyle(Paint.Style.FILL_AND_STROKE);p.setStrokeWidth(8);p.setStrokeJoin(Paint.Join.ROUND);
            c.drawPath(Shapes.closed(522,788,576,821,522,854),p);
            arrows(c,167,-1);name(c,before,167);
            if(!after.isEmpty()){arrows(c,913,1);name(c,after,913);}
            if(timed){ten(c,328,-1);ten(c,752,1);}
        }
        /** Under the arrows, two lines at most. */
        private void name(Canvas c,String s,float x) {
            String[] two=LiftHud.twoLines(s.isEmpty()?s:s.substring(0,1).toUpperCase(Locale.US)+s.substring(1));
            for(int i=0;i<2;i++)cap(c,two[i],x,920+27*i,22,LiftHud.SOFT,230);
        }
        private void arrows(Canvas c,float x,int way) {
            fill(Look.RAISED);c.drawCircle(x,821,62,p);
            c.save();c.translate(x,821);
            LiftPause.arrows(this,c,way);
            c.restore();
        }
        /** Left: ten seconds back on the clock, right: ten seconds on. */
        private void ten(Canvas c,float x,int way) {
            stroke(LiftHud.WHITE,4);p.setStrokeCap(Paint.Cap.ROUND);
            c.drawArc(x-25,796,x+25,846,way<0?-60:-120,way<0?300:-300,false,p);
            p.setStrokeCap(Paint.Cap.BUTT);
            fill(LiftHud.WHITE);
            float tip=x+way*2;
            c.drawPath(Shapes.closed(tip,788,tip+way*15,798,tip,808),p);
            text(c,"10",x,828,20,LiftHud.WHITE,Look.semi(a),40);
        }
    }
}
