package app.homegym;

import android.graphics.*;
import android.view.MotionEvent;
import android.view.View;
import android.view.accessibility.AccessibilityManager;
import android.widget.FrameLayout;
import android.widget.TextView;
import java.util.Locale;

/** The menu over a running workout: pause, back, skip and the doors of the pause page. A tap beside the controls opens it. The workout runs on,
 *  and nothing about the weight changes, until one of its buttons is tapped; those take the weight off first, as on the pause page. It stands
 *  above the dial and leaves it free, so weight that is on can still be turned off there. A tap beside it or some seconds close it. */
final class LiftMenu extends FrameLayout {
    interface Owner extends LiftPause.Owner {
        void hold();                                   // pause
        void menu();                                   // open: close it
    }
    static final long STAYS_MS=7000,FRESH_MS=250;
    static final int RED=0xffff6961;
    static final int X=40,Y=306,W=1000,LOW=560,HIGH=764;

    /** What its buttons say and do for one LiftView. No screen needed. */
    static final class Words {
        private LiftView shown;
        boolean targets(int aimed,LiftView current) {
            return LiftPause.targets(shown,current) && (aimed==0 || aimed==shown.token);
        }
        String title="",facts="",back="",backTo="",next="",nextTo="",weight="";
        /** Back starts this set again; twice is the set before. */
        int times;
        boolean mayBack,mayNext,finishes,doors;        // doors: the four buttons below, only while weight is proven off
        String partner="";
        static Words of(LiftView v) {
            Words w=new Words();
            w.shown=v;
            LiftTurn t=v.turn;
            if(t==null)return w;
            boolean two=LiftHud.here(v)>1,rest=t.kind==LiftTurn.Kind.REST,free=v.workout!=null && FreeLift.is(v.workout);
            w.title=(two && t.lifter>=0?v.workout.names[t.lifter]+" · ":"")+(rest?"Rest":t.name);
            w.facts=rest?v.next==null?"":"Then "+who(v,v.next,two)+v.next.name:LiftPause.facts(v);
            boolean again=LiftPause.again(v);
            w.times=again?1:2;
            w.back=again?"Again":"Back";
            w.backTo=again?"This set from the start":LiftPause.previous(v);
            boolean some=v.reps>0 || !t.parts.isEmpty();
            w.mayBack=some || LiftPause.previous(v)!=null;
            w.finishes=v.next==null && !free;
            w.mayNext=!free || two || some;            // a free lift has no set to leave out: the next one is this one
            w.next=w.finishes?"Finish":rest?"Skip Rest":some || free?"Next":"Skip Set";
            w.nextTo=w.finishes?"The workout":v.next==null?"One more set":who(v,v.next,two)+v.next.name;
            LiftState s=v.lift;
            w.doors=s!=null && s.racked && !v.weightOn;
            w.weight=v.weightOn?"Weight is on. These buttons turn it off first.":w.doors?"":"The trainer is not ready yet.";
            int n=v.workout==null?0:v.workout.uids.length;
            w.partner=n==1?"Add Partner":two?"Finish One Partner":"";
            return w;
        }
        private static String who(LiftView v,LiftTurn t,boolean two){return two && t.lifter>=0?v.workout.names[t.lifter]+": ":"";}
    }

    private final GymScreen a;
    private final Owner owner;
    private final Face face;
    private final View back,next,low;
    private final TextView[] doors=new TextView[4];
    private LiftView view;
    private Words words=new Words();
    private long until,opened;
    private int aimed;                                 // the set that was there when the finger came down

    private final Runnable clearAim=()->aimed=0;

    LiftMenu(GymScreen a,FrameLayout parent,Owner owner,LiftView v,int accent) {
        super(a);
        this.a=a;this.owner=owner;
        GymScreen.place(parent,this,X,Y,W,HIGH);
        face=new Face();
        // Made once and never again while it is open: a button that is replaced under a finger loses the tap.
        View card=GymScreen.place(this,new View(a),0,0,W,LOW);
        low=GymScreen.place(this,new View(a),0,LOW,W,HIGH-LOW);
        LiftSheet.shield(card);LiftSheet.shield(low);  // between its buttons nothing happens
        back=press(16,116,300,330,this::again);
        View pause=press(330,96,340,370,owner::hold);
        LiftHud.label(pause,"Pause");
        next=press(684,116,300,330,this::skip);
        String[] names={"Movements","Add Partner","End Workout","Save & Exit"};
        Runnable[] does={owner::moves,owner::partner,owner::end,owner::leave};
        for(int i=0;i<4;i++) {
            TextView b=doors[i]=Look.middle(this,names[i],24+i%2*484,556+i/2*98,468,84,26,Look.semi(a),i==2?RED:GymScreen.WHITE);
            b.setBackground(Look.shape(Look.RAISED,42));
            Runnable what=does[i];
            a.tap(b,names[i].toLowerCase(Locale.US),()->{if(!fresh())what.run();});
        }
        opened=now();
        show(v,accent);
        stay();
    }
    private View press(int x,int y,int w,int h,Runnable action){return LiftHud.press(a,this,x,y,w,h,40,action);}
    private static long now(){return android.os.SystemClock.elapsedRealtime();}
    private void stay(){until=now()+STAYS_MS;}
    /** Two quick taps on the screen are not one for the menu and one for a button that has just come up below the finger. Pause may be hit so. */
    private boolean fresh(){return now()-opened<FRESH_MS;}
    /** Nobody touched it for a while. With a screen reader it stays: reading takes longer. */
    boolean over() {
        if(now()<until)return false;
        AccessibilityManager reader=(AccessibilityManager)a.getSystemService(android.content.Context.ACCESSIBILITY_SERVICE);
        return reader==null || !reader.isTouchExplorationEnabled();
    }
    @Override public boolean dispatchTouchEvent(MotionEvent e) {
        int action=e.getActionMasked();
        if(action==MotionEvent.ACTION_DOWN){removeCallbacks(clearAim);aimed=view.token;}
        boolean used=super.dispatchTouchEvent(e);
        // Android can post a click for each finger. Clear the target after both clicks,
        // so the second release cannot act on the turn chosen by the first.
        if(action==MotionEvent.ACTION_UP || action==MotionEvent.ACTION_CANCEL)post(clearAim);
        if(used)stay();
        return used;
    }

    /** accent: of the one whose turn it is. */
    void show(LiftView v,int accent) {
        view=v;
        Words w=words=Words.of(v);
        face.take(w,accent);
        LiftHud.on(low,w.doors);
        LiftHud.label(back,w.back.toLowerCase(Locale.US)+", "+w.backTo);
        LiftHud.on(back,w.mayBack);LiftHud.on(next,w.mayNext);
        LiftHud.label(next,w.next.toLowerCase(Locale.US)+", "+w.nextTo);
        for(int i=0;i<4;i++)LiftHud.on(doors[i],w.doors && (i!=1 || !w.partner.isEmpty()));
        String first=FreeLift.is(v.workout)?"Change Movement":"Movements";
        name(doors[0],first);name(doors[1],w.partner);
    }
    private static void name(TextView b,String s) {
        if(s.isEmpty() || s.contentEquals(b.getText()))return;
        b.setText(s);b.setContentDescription(s.toLowerCase(Locale.US));
    }

    /** The set may have changed under the finger: then the tap was meant for another one. */
    private boolean other(){
        // The menu may still show the previous frame when a timer or rack advances the session.
        if(!words.targets(aimed,owner.currentTurn()))return true;
        if(aimed!=0)aimed=-1;                         // claimed for this gesture
        return fresh();
    }
    private void again() {
        if(other())return;
        for(int i=words.times;i>0;i--)owner.act(LiftIntent.screen(LiftIntent.Kind.BACK));
    }
    /** The menu stays open, so that several sets can be left out one after the other. */
    private void skip() {
        if(other() || !words.mayNext)return;
        if(words.finishes)owner.end();       // asked first: the last of many quick taps must not end the workout
        else owner.act(LiftIntent.screen(LiftIntent.Kind.NEXT));
    }

    /** Everything drawn. */
    private final class Face extends LiftHud.Part {
        private int accent;
        private Words w=new Words();
        Face(){super(LiftMenu.this.a,LiftMenu.this,0,0,W,HIGH);}
        void take(Words now,int color) {
            w=now;accent=color;
            long k=LiftHud.mix(LiftHud.mix(LiftHud.mix(LiftHud.mix(accent,w.title),w.facts),w.back),w.backTo);
            key(LiftHud.mix(LiftHud.mix(LiftHud.mix(LiftHud.mix(k,w.next),w.nextTo),w.weight),(w.doors?1:0)|(w.mayNext?2:0)|(w.mayBack?4:0)));
        }
        @Override void paint(Canvas c) {
            fill(0xf51c1c1e);round(c,0,0,W,w.doors?HIGH:LOW,48);
            text(c,w.title,500,68,36,LiftHud.WHITE,Look.heavy(a),900);
            text(c,w.facts,500,108,25,LiftHud.SOFT,Look.medium(a),900);
            fill(LiftHud.WHITE);c.drawCircle(500,266,118,p);
            fill(0xff000000);
            round(c,456,213,484,319,9);round(c,516,213,544,319,9);
            text(c,"Pause",500,432,34,LiftHud.WHITE,Look.semi(a),300);
            if(w.mayBack)side(c,166,-1,w.back,w.backTo);
            if(w.mayNext)side(c,834,1,w.next,w.nextTo);
            if(!w.weight.isEmpty())text(c,w.weight,500,514,25,LiftHud.WARN,Look.medium(a),900);
        }
        private void side(Canvas c,float x,int way,String what,String to) {
            fill(Look.RAISED);c.drawCircle(x,266,82,p);
            c.save();
            c.translate(x,266);c.scale(1.25f,1.25f);
            LiftPause.arrows(this,c,way);
            c.restore();
            text(c,what,x,392,28,LiftHud.WHITE,Look.semi(a),290);
            String[] two=LiftHud.twoLines(to);
            for(int i=0;i<2;i++)cap(c,two[i],x,425+28*i,22,LiftHud.SOFT,290);
        }
    }
}
