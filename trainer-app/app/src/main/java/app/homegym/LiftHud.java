package app.homegym;

import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.TextClock;
import android.widget.TextView;
import java.util.List;
import java.util.Locale;
import org.json.JSONObject;

/** The workout screen. One view for the whole workout; each part repaints only when what it shows has changed.
 *  Letters and colours of Look, over the picture of the movement. Shows LiftView, sends LiftIntent, decides nothing. */
final class LiftHud extends FrameLayout {
    static final int WHITE=0xffffffff,SOFT=0xffc7c7cc,MUTED=Look.SECOND,TRACK=0x33ffffff,PLATE=0xf00c0c0e,CARD=Look.GLASS,
            HOT=0xffff5a3c,ICE=0xff6fd3ff,WARN=Look.WARN,GOLD=0xffffc83d;
    /** Stored work and power are lb*in; the screen shows J and W. */
    static final double METRIC=.11298482902761668;
    static final int FRAME_MS=50;                      // the live number and curves; the picture behind keeps its own rate

    interface Owner {
        void act(LiftIntent i);
        void hold();                                   // pause
        /** The menu with pause, back and skip: a tap beside the controls opens it, the next one closes it. */
        void menu();
        void modes();
        void moves();
        int color(int lifter);
        String initials(int lifter);
        /** Catalogue row of a movement for the arm guide, or null. */
        JSONObject movement(String id);
        double height(int lifter);
        /** The set to beat. */
        LiftGhost ghosts();
        /** What this person switched on or off, kept from workout to workout. */
        boolean option(String what,int lifter);
        void option(String what,int lifter,boolean on);
        /** Beats per minute from this person's watch, 0 = none in the last seconds. */
        int heart(int lifter);
        /** This movement is done lighter, at 80 %. */
        boolean recovery(LiftTurn t);
        void end();
    }

    // ---------------------------------------------------------------- what it says

    /** The words and numbers for one LiftView. No screen needed, so every state can be tested. */
    static final class Face {
        enum Ink {QUIET,BRIGHT,ACCENT,ALERT,CALM}
        String label="",number="",under="",message="",side="",unit="lb per arm",state="",badge="",helper="",notice="";
        String pill="";                                // the capsule above the ring and what a tap on it asks for
        LiftIntent.Kind wish;
        float pillShare;
        boolean stay;                                  // the set would end by itself: an X beside the capsule stops that
        Ink ink=Ink.QUIET,underInk=Ink.QUIET;
        int ring,filled;                               // one block per rep; ring 0 = plain arc with share
        float share;
        boolean hit,last,waiting,calm,warm,bar,spring,floor,free,replaced,other;
        LiftSheet.Mode mark,mark1;                     // what the added pounds are: one or two marks in the badge
        String added="";                               // the same in words, for TalkBack
        int set,sets;

        static Face of(LiftView v,long now) {
            Face f=new Face();
            LiftTurn t=v.turn;
            LiftView.Stage s=v.stage;
            long left=v.clockEndsMs-now;               // below zero: overtime
            boolean clock=v.clockEndsMs>0;
            f.notice=v.notice==null?"":v.notice;
            if(t==null)return f;
            LiftTurn load=aim(v);
            f.bar=load!=null && load.rules!=null && load.rules.bar;
            f.floor=load==null;f.spring=load!=null && load.spring();
            f.free=v.workout!=null && FreeLift.is(v.workout);
            f.warm=t.warmUp;f.set=t.set;f.sets=f.free?0:t.sets;
            f.replaced=!f.free && t.originalMovementId!=null && !t.originalMovementId.isEmpty() && !t.originalMovementId.equals(t.movementId);
            f.unit=unit(load);
            int step=change(v,load)*(f.bar?2:1);
            if(step!=0){f.other=true;f.unit=pounds(Math.abs(step))+(f.spring?Math.abs(step)==10?" level":" levels":" lb")+(step>0?" more":" less");}
            f.state=v.weightOn?"":"Weight off";
            Modes m=load==null?null:load.modes;
            if(m!=null) {
                LiftSheet.Mode range=m.chains>0?LiftSheet.Mode.CHAINS:m.flex>0?LiftSheet.Mode.FLEX:null;
                if(v.added>0) {
                    f.badge="+"+pounds(v.added)+" lb";
                    f.mark=m.ecc>0?LiftSheet.Mode.ECCENTRIC:range;f.mark1=m.ecc>0?range:null;
                    f.added=pounds(v.added)+(v.added==10?" pound ":" pounds ")+(m.ecc>0?"eccentric":"")+(m.ecc>0 && range!=null?" and ":"")+(range==null?"":m.chains>0?"chains":"smart flex")+" on top";
                }
                f.helper=m.spotter==LoadSpec.DROP?"Drop set":m.spotter==LoadSpec.BURNOUT?"Burnout":m.spotter==LoadSpec.SPOTTER?"Spotter":"";
            }
            if(t.side>=0)f.side=t.side==0?"Side 1 of 2":"Side 2 of 2";
            boolean timed=t.kind==LiftTurn.Kind.TIMED;
            int goal=v.goal,reps=v.reps;
            boolean lifting=s==LiftView.Stage.LIFTING || s==LiftView.Stage.SHORT;
            switch(s) {
                case GAP: case REST: case HANDOVER: case GET_READY:
                    f.calm=true;f.ink=Ink.CALM;
                    f.label=s==LiftView.Stage.REST?"Rest":s==LiftView.Stage.GET_READY?"Get ready":"Next in";
                    f.number=clock?clock(Math.max(0,up(left))):"";
                    if(clock && left<=3000 && left>0 && s!=LiftView.Stage.GAP && s!=LiftView.Stage.HANDOVER)f.ink=Ink.ALERT;
                    f.share=share(left,s==LiftView.Stage.REST?t.seconds*1000L:s==LiftView.Stage.GET_READY?prepare(t):5000L,clock);
                    if(s==LiftView.Stage.HANDOVER && v.weightOn) {
                        f.number="";f.label="";f.share=0;f.calm=false;
                        if(f.notice.isEmpty())f.notice="Turn weight off to switch";
                    }
                    break;
                case CLOCK:
                    f.label=left>=0?"Time left":"Over";f.ink=Ink.BRIGHT;
                    f.number=left>=0?clock(up(left)):over(-left);
                    f.under="of "+bare(clock(t.seconds));
                    f.share=1-share(left,t.seconds*1000L,clock);
                    if(left>0 && left<=3000)f.ink=Ink.ALERT;
                    f.hit=clock && left<=0;
                    break;
                default:
                    if(f.floor) {                          // paused or in trouble during a rest or a floor set
                        f.label=t.kind==LiftTurn.Kind.REST?"Rest":"Time goal";
                        f.number=clock(clock && left>0?up(left):t.seconds);
                    } else if(timed) {
                        f.label=lifting?left>=0?"Time left":"Over":"Time goal";
                        f.number=lifting && clock?left>=0?clock(up(left)):over(-left):clock(t.seconds);
                        f.hit=lifting && clock && left<=0;
                        f.ink=f.hit?Ink.ACCENT:!lifting?Ink.QUIET:left>0 && left<=3000?Ink.ALERT:Ink.BRIGHT;
                        f.under=f.hit?"Goal reached":lifting?"of "+bare(clock(t.seconds)):"";
                        f.underInk=f.hit?Ink.ACCENT:Ink.QUIET;
                        f.share=lifting && clock?1-share(left,t.seconds*1000L,true):0;
                    } else if(lifting || reps>0) {
                        f.label="Reps";f.number=Integer.toString(reps);f.ink=Ink.BRIGHT;
                        f.waiting=s==LiftView.Stage.LIFTING && reps==0;
                        if(goal>0) {
                            int more=goal-reps;
                            f.hit=more<=0;f.last=!f.hit && goal>=5 && more<=3;
                            f.under=f.hit?"Goal reached":f.last?more==1?"Last rep":more+" to go":"of "+goal;
                            f.underInk=f.hit?Ink.ACCENT:f.last?Ink.BRIGHT:Ink.QUIET;
                            if(f.hit)f.ink=Ink.ACCENT;
                        } else f.under=f.helper.equals("Drop set")?"Drop set":"";
                        f.ring=goal;f.filled=reps;
                    } else {
                        f.label=goal>0?"Rep goal":"Reps";f.number=goal>0?Integer.toString(goal):f.free?"0":"Max";
                        f.ring=goal;
                    }
                    if(t.kind==LiftTurn.Kind.REPS && t.seconds>0)
                        f.message=lifting && clock?left>=0?clock(up(left)):over(-left):clock(t.seconds);
            }
            if(s==LiftView.Stage.READY) {
                boolean blank=v.blocked==null || v.blocked.isEmpty();
                if(v.mayTurnOn || blank)f.message=v.mayTurnOn?t.suggested<0 && !t.changedByHand && (t.spec==null || t.spec.dial()<=(f.spring?10:LoadSpec.MIN))?f.spring?"Set your level":"Set your weight":"Start when ready":"One moment";
                else f.message=v.blocked;
                if(WeightTest.offered(v))f.pill("Find My Weight",LiftIntent.Kind.TEST,0,1);
            }
            if(t.test>0 && s==LiftView.Stage.LIFTING && f.hit)f.message="Turn weight off";
            if(clock && s!=LiftView.Stage.LIFTING) {
                switch(s) {
                    case GAP:f.pill(next(v),LiftIntent.Kind.SKIP_REST,left,5000);break;
                    case HANDOVER:if(!v.weightOn)f.pill(name(v,t.lifter)+" Is Next",LiftIntent.Kind.SKIP_REST,left,5000);break;
                    case SHORT:f.pill("End Set",LiftIntent.Kind.END_SET,left,10000);f.stay=true;break;
                    case REST:f.pill("Skip Rest",LiftIntent.Kind.SKIP_REST,left,Math.max(1,t.seconds)*1000L);break;
                    case GET_READY:f.pill("Start Now",LiftIntent.Kind.SKIP_REST,left,prepare(t));break;
                    case CLOCK:if(left<=0)f.pill("Done",LiftIntent.Kind.NEXT,0,1);break;
                    default:
                }
            }
            if(s==LiftView.Stage.GAP && v.mayTurnOn)f.message="Start when ready";
            if(s==LiftView.Stage.HANDOVER && v.weightOn)f.message="Turn weight off";
            if(s==LiftView.Stage.SHORT && !clock)f.pill("End Set",LiftIntent.Kind.END_SET,1,1);        // they stay in the set
            if(s==LiftView.Stage.SHORT)f.message=(v.goal>v.reps?v.goal-v.reps+" to go"+(clock?" · ":""):clock?"":"Go on when ready")+(clock?"Set ends in "+Math.max(0,up(left)):"");
            return f;
        }
        /** The turn whose weight the dial shows, null = a part without weight. In a rest it is the next one: time to set it. */
        static LiftTurn aim(LiftView v) {
            LiftTurn t=v.turn;
            if(t!=null && v.stage==LiftView.Stage.REST && !t.onMachine())t=v.next;
            return t!=null && t.onMachine()?t:null;
        }
        /** How far the app went from this person's last set of the movement, in tenths per arm. Nothing once the person turned the dial or lifted. */
        private static int change(LiftView v,LiftTurn t) {
            if(t==null || t.spec==null || t.changedByHand || v.reps>0 || !t.parts.isEmpty() || v.turns==null)return 0;
            LoadSpec before=null;
            for(LiftTurn x:v.turns) {
                if(x==t)break;
                if(x.lifter==t.lifter && t.movementId!=null && t.movementId.equals(x.movementId) && !x.parts.isEmpty())before=x.parts.get(x.parts.size()-1).spec;
            }
            return before==null?0:t.spec.dial()-before.dial();
        }
        /** The time LiftSession gives before a floor set: together with a short set 40 s, never under 5 s. */
        private static long prepare(LiftTurn t){return Math.max(40-t.seconds,5)*1000L;}
        /** "+7", from a minute on "+1:07". */
        private static String over(long ms){return "+"+(ms<60000?Long.toString(ms/1000):clock(ms/1000));}
        private void pill(String text,LiftIntent.Kind wish,long left,long all) {
            pill=text;this.wish=wish;pillShare=1-share(left,all,true);
        }
        private static String next(LiftView v) {
            LiftTurn t=v.turn,n=t.status==LiftTurn.Status.OPEN?t:v.next;
            if(n==null)return "Finish";
            LiftTurn before=lastDone(v);
            if(before!=null && n.side==1 && before.side==0)return "Other Side";
            return before!=null && before.movementId!=null && before.movementId.equals(n.movementId)?"Next Set":"Next Movement";
        }
        private static float share(long left,long all,boolean on) {
            return !on || all<=0?0:Math.max(0,Math.min(1,left/(float)all));
        }
        private static long up(long ms){return (ms+999)/1000;}
    }

    /** How the weight is meant. One handle: nothing to say about arms. */
    static String unit(LiftTurn t) {
        RepRules r=t==null?null:t.rules;
        if(t!=null && t.spring())return "level";
        return r!=null && r.bar?"lb total":r!=null && r.arms()==1?"lb":"lb per arm";
    }
    /** "45 lb per arm", "level 3". */
    static String amount(int tenths,LiftTurn t){return t!=null && t.spring()?"level "+pounds(tenths):pounds(tenths)+" "+unit(t);}
    /** ":28", "1:02". */
    static String clock(long seconds) {
        long m=seconds/60,s=seconds%60;
        return (m>0?Long.toString(m):"")+":"+(s<10?"0":"")+s;
    }
    /** The same where it stands alone among other numbers: "0:28". */
    static String time(long seconds){return (seconds<60?"0":"")+clock(seconds);}
    /** Tenths of a pound: 102 or 102.5. */
    static String pounds(int tenths) {
        return tenths%10==0?Integer.toString(tenths/10):tenths/10+"."+Math.abs(tenths%10);
    }
    static String thousands(long n) {
        String s=Long.toString(n);
        for(int i=s.length()-3;i>0;i-=3)s=s.substring(0,i)+","+s.substring(i);
        return s;
    }
    /** How many are still training: somebody may have finished earlier. */
    static int here(LiftView v) {
        int n=0;
        if(v!=null && v.workout!=null)for(int i=0;i<v.workout.uids.length;i++)if(v.gone==null || i>=v.gone.length || !v.gone[i])n++;
        return n;
    }
    static String name(LiftView v,int lifter) {
        return lifter<0 || v.workout==null || lifter>=v.workout.names.length?"":v.workout.names[lifter];
    }
    /** The set that has just been saved, for the summary. */
    static LiftTurn lastDone(LiftView v) {
        LiftTurn best=null;
        if(v.turns!=null)for(LiftTurn t:v.turns)
            if(t.status==LiftTurn.Status.DONE && t.onMachine() && !t.parts.isEmpty() && (best==null || t.endedWallMs>=best.endedWallMs))best=t;
        return best;
    }
    /** Lifter's work so far, J. */
    static double joules(List<LiftTurn> turns,int lifter) {
        double sum=0;
        if(turns!=null)for(LiftTurn t:turns)if(t.lifter==lifter)for(SetResult p:t.parts)sum+=p.work;
        return sum*METRIC;
    }
    /** Screen pounds to tenths per arm, in the steps the board takes. */
    static int perArm(double share,boolean bar) {
        double lb=5+95*Math.max(0,Math.min(1,share));
        return bar?(int)Math.round(lb*2)*5:(int)Math.round(lb)*10;
    }
    static float dialShare(int screenTenths,boolean bar) {
        float arm=screenTenths/(bar?20f:10f);
        return Math.max(0,Math.min(1,(arm-5)/95));
    }
    static long mix(long h,long v){return (h^v)*0x100000001b3L;}
    static long mix(long h,String s){return mix(h,s==null?0:s.hashCode());}

    // ---------------------------------------------------------------- drawing

    /** A piece of the screen in design coordinates. key() tells what it shows; only a new one repaints it. */
    abstract static class Part extends View {
        final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        final GymScreen a;
        private final int left,top;
        private long key=Long.MIN_VALUE;
        Part(GymScreen a,FrameLayout parent,int x,int y,int w,int h) {
            super(a);this.a=a;left=x;top=y;
            GymScreen.place(parent,this,x,y,w,h);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }
        void key(long now){if(now!=key){key=now;invalidate();}}
        void seen(boolean on){int v=on?VISIBLE:INVISIBLE;if(getVisibility()!=v)setVisibility(v);}
        abstract void paint(Canvas c);
        @Override protected void onDraw(Canvas c) {
            int level=c.save();
            c.translate(-left,-top);
            paint(c);
            c.restoreToCount(level);
        }
        void fill(int color){p.setShader(null);p.setColor(color);p.setStyle(Paint.Style.FILL);}
        void stroke(int color,float width){p.setShader(null);p.setColor(color);p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(width);}
        void round(Canvas c,float l,float t,float r,float b,float radius){c.drawRoundRect(l,t,r,b,radius,radius,p);}
        void card(Canvas c,float l,float t,float r,float b,float radius,int ink,int edge,float width) {
            fill(ink);round(c,l,t,r,b,radius);
            if(edge!=0){stroke(edge,width);round(c,l,t,r,b,radius);}
        }
        /** Shrinks rather than cuts when the text is wider than max. */
        void text(Canvas c,String s,float x,float y,float size,int color,Typeface face,float max,Paint.Align align) {
            fill(color);
            p.setTypeface(face);p.setTextAlign(align);p.setTextSize(size);
            float w=p.measureText(s);
            if(w>max)p.setTextSize(size*max/w);
            c.drawText(s,x,y,p);
        }
        void text(Canvas c,String s,float x,float y,float size,int color,Typeface face,float max) {
            text(c,s,x,y,size,color,face,max,Paint.Align.CENTER);
        }
        /** Small quiet words. */
        void cap(Canvas c,String s,float x,float y,float size,int color,float max,Paint.Align align){text(c,s,x,y,size,color,Look.medium(a),max,align);}
        void cap(Canvas c,String s,float x,float y,float size,int color,float max){cap(c,s,x,y,size,color,max,Paint.Align.CENTER);}
        /** A sheet that floats: glass with a thin light edge. */
        void glass(Canvas c,float l,float t,float r,float b,float radius) {
            fill(Look.GLASS);round(c,l,t,r,b,radius);
            stroke(0x24ffffff,1);round(c,l+.5f,t+.5f,r-.5f,b-.5f,radius);
        }
        float wide(String s,float size,Typeface face){p.setTypeface(face);p.setTextSize(size);return p.measureText(s);}
        /** A large number in the middle of x and y. A long one gets smaller and stays there. */
        void number(Canvas c,String s,float x,float y,float size,int color,float max) {
            float w=wide(s,size,Look.heavy(a));
            if(w>max)size*=max/w;
            text(c,s,x,y+size*.364f,size,color,Look.heavy(a),9999);
        }
        /** Number with a small unit behind it, centred as one. */
        void amount(Canvas c,String n,String unit,float x,float y,float size,int color,int unitColor) {
            float a1=wide(n,size,Look.heavy(a)),b1=unit.isEmpty()?0:wide(unit,size*.55f,Look.medium(a))+size*.16f,l=x-(a1+b1)/2;
            text(c,n,l,y,size,color,Look.heavy(a),9999,Paint.Align.LEFT);
            if(b1>0)text(c,unit,l+a1+size*.16f,y,size*.55f,unitColor,Look.medium(a),9999,Paint.Align.LEFT);
        }
    }

    static int ink(Face.Ink i,int accent) {
        switch(i) {
            case BRIGHT:return WHITE;
            case ACCENT:return accent;
            case ALERT:return near(accent,HOT)?WHITE:HOT;
            case CALM:return WHITE;
            default:return SOFT;
        }
    }
    private static boolean near(int a,int b) {
        int r=(a>>16&255)-(b>>16&255),g=(a>>8&255)-(b>>8&255),l=(a&255)-(b&255);
        return r*r+g*g+l*l<4200;
    }
    static int alpha(int color,int a){return a<<24|color&0xffffff;}
    static float ease(float t){float r=Math.max(0,1-t);return 1-r*r*r;}
    static int flash(int color,float amount) {
        return Color.rgb(Math.round(255-(255-Color.red(color))*amount),Math.round(255-(255-Color.green(color))*amount),
                Math.round(255-(255-Color.blue(color))*amount));
    }

    // ---------------------------------------------------------------- the parts

    final GymScreen a;
    private final Owner owner;
    final LiftRest rest;
    private final FrameLayout picture;
    private final ArmGuide guide;
    private final Deck deck;
    private final MusicLights lights;
    private final LiftRest.Page dark;
    private final VideoSize size;
    private final Top top;
    private final LiftGraph.Ghost ghost;
    private final Middle middle;
    private final Tip tip;
    private final Counter counter;
    private final Sets sets;
    private final Dial dial;
    private final Bottom bottom;
    private final Live live;
    private final WeightTest.Card test;
    private final View dialButton,less,more,modesButton,movesButton,pillButton,minus10,plus10,stayButton;
    private final TextView endButton,changeButton;     // free lift only: there is no plan that ends by itself
    private LiftView view;
    private Face face=new Face();
    private int accent=0xff50a5ff;
    private String nudge="";
    private long nudgeUntil;
    private View video;
    private String videoId="";
    private View art;                                // next movement, small
    private boolean modesOpen;
    private LiftIntent pressedPill;

    LiftHud(GymScreen a,Owner owner) {
        super(a);
        this.a=a;this.owner=owner;
        picture=GymScreen.place(this,new FrameLayout(a),0,0,1080,1920);
        new Ground();                                  // below everything that can be touched
        dark=new LiftRest.Page(a,this);
        deck=new Deck();
        lights=new MusicLights(a,this);                // its colours lie here, under every word and number
        rest=new LiftRest(a,this);
        GymScreen.place(this,lights,0,0,1080,1920);
        guide=new ArmGuide(a,this);
        live=new Live();
        top=new Top();
        TextClock hour=GymScreen.place(this,new TextClock(a),405,20,270,28);
        hour.setFormat12Hour("h:mm a");hour.setFormat24Hour("HH:mm");hour.setTextColor(SOFT);hour.setTypeface(Look.medium(a));
        hour.setGravity(Gravity.CENTER);hour.setTextSize(TypedValue.COMPLEX_UNIT_PX,20);
        ghost=new LiftGraph.Ghost(this,owner);
        middle=new Middle();
        counter=new Counter();
        sets=new Sets();
        dial=new Dial();
        bottom=new Bottom();
        tip=new Tip();
        button("Pause workout",976,108,96,96,48,owner::hold);
        size=new VideoSize();
        dialButton=button("Weight",372,1420,336,262,130,this::dialTap);
        dialButton.setOnTouchListener(new Knob());
        less=button("Less weight",382,1692,92,92,46,()->step(-1));
        more=button("More weight",608,1692,92,92,46,()->step(1));
        hold(less,-1);hold(more,1);
        modesButton=button("Weight modes",478,1698,126,82,41,()->{
            if(view.weightOn)nudge("Turn weight off to change");else owner.modes();
        });
        movesButton=button("Movement list",28,1784,470,78,39,owner::moves);
        pillButton=button("Continue",380,1243,320,86,43,()->{
            LiftIntent i=pressedPill==null?pillWish():pressedPill;
            pressedPill=null;
            if(i!=null)owner.act(i);
        });
        pillButton.setOnTouchListener((v,e)->{
            if(e.getActionMasked()==MotionEvent.ACTION_DOWN)pressedPill=pillWish();
            if(e.getActionMasked()==MotionEvent.ACTION_CANCEL)pressedPill=null;
            return false;
        });
        minus10=button("Ten seconds less rest",262,1243,86,86,43,()->owner.act(wish(LiftIntent.Kind.ADD_REST,-10)));
        plus10=button("Ten seconds more rest",732,1243,86,86,43,()->owner.act(wish(LiftIntent.Kind.ADD_REST,10)));
        stayButton=button("Keep this set going",649,1243,86,86,43,()->owner.act(wish(LiftIntent.Kind.STAY,0)));
        new Turner();
        endButton=free("End Workout",756,125,196,owner::end);
        changeButton=free("Change Movement",768,1792,272,owner::moves);
        test=new WeightTest.Card(a,this,answer->owner.act(wish(LiftIntent.Kind.TEST,answer)));
    }

    int color(int lifter){return owner.color(lifter);}
    private static void move(View v,int x) {
        LayoutParams p=(LayoutParams)v.getLayoutParams();
        p.leftMargin=x;v.setLayoutParams(p);
    }
    /** The mode buttons take the places of the two counters. */
    void modes(boolean open) {
        modesOpen=open;
        counter.seen(!open);sets.seen(!open);
        if(art!=null)art.setVisibility(open?INVISIBLE:VISIBLE);
        refresh();
    }
    /** Newest arm positions for the guide. */
    void arms(ArmState s){if(s!=null)guide.arms(s.left(),s.right());}
    /** The same button can change from End Set to the partner countdown under a finger. */
    private LiftIntent pillWish() {
        LiftIntent.Kind k=face.wish;
        return k==null?null:new LiftIntent(k,LiftState.Who.SCREEN,-1,view.token,k==LiftIntent.Kind.TEST?WeightTest.START:0,view.stage);
    }
    private LiftIntent wish(LiftIntent.Kind kind,int value) {
        return new LiftIntent(kind,LiftState.Who.SCREEN,-1,view==null?0:view.token,value,null);
    }
    private TextView free(String label,int x,int y,int w,Runnable action) {
        TextView v=Look.middle(this,label,x,y,w,62,24,Look.semi(a),WHITE);
        v.setBackground(Look.glass(31));
        a.tap(v,label.toLowerCase(Locale.US),action);
        v.setVisibility(GONE);
        return v;
    }
    private View button(String label,int x,int y,int w,int h,int radius,Runnable action) {
        View v=press(a,this,x,y,w,h,radius,action);
        v.setContentDescription(label);
        return v;
    }
    /** An invisible real Button over something drawn: focus, TalkBack and the ripple come with it. */
    static View press(GymScreen a,FrameLayout parent,int x,int y,int w,int h,int radius,Runnable action) {
        Button v=new Button(a);
        v.setStateListAnimator(null);v.setElevation(0);v.setPadding(0,0,0,0);
        GradientDrawable mask=new GradientDrawable();
        mask.setCornerRadius(radius);mask.setColor(WHITE);            // in this order: Android 6 takes a mask that had no corners yet for a full rectangle
        v.setBackground(new RippleDrawable(ColorStateList.valueOf(0x40ffffff),null,mask));
        v.setOnClickListener(x1->{if(v.isAttachedToWindow())action.run();});
        return GymScreen.place(parent,v,x,y,w,h);
    }
    static void label(View v,String s){if(!s.contentEquals(v.getContentDescription()==null?"":v.getContentDescription()))v.setContentDescription(s);}
    static void on(View v,boolean shown){int s=shown?VISIBLE:GONE;if(v.getVisibility()!=s)v.setVisibility(s);}

    // ---- wishes

    /** What a tap on the dial means is settled when the finger goes down. A finger that came to turn the weight off never
     *  turns it on, whoever was faster; one that came to turn it on does nothing once the weight or the set has changed. */
    static final class Finger {
        private boolean down,off,on;
        private int token;
        private LoadSpec proven;
        void down(LiftView v){
            down=v!=null;off=down && v.weightOn;on=down && v.mayTurnOn && !v.weightOn;token=down?v.token:0;
            proven=down && v.lift!=null?v.lift.spec:null;
        }
        /** The finger is up again, or somebody pressed without one (keyboard, screen reader). null: nothing. */
        LiftIntent.Kind up(LiftView v) {
            if(!down)down(v);
            down=false;
            if(off || v.stage==LiftView.Stage.TROUBLE && v.weightOn)return LiftIntent.Kind.OFF;
            return on && !v.weightOn && v.mayTurnOn && v.token==token && proven==(v.lift==null?null:v.lift.spec)?LiftIntent.Kind.ON:null;
        }
        void away(){down=false;}
    }
    private final Finger finger=new Finger();
    private void dialTap() {
        if(view==null || view.stage==null)return;
        LiftIntent.Kind meant=finger.up(view);
        if(meant==LiftIntent.Kind.OFF){owner.act(LiftIntent.screen(meant));return;}
        if(face.floor || view.weightOn)return;
        if(meant!=null)owner.act(new LiftIntent(meant,LiftState.Who.SCREEN,-1,view.token,0,finger.proven));
        else nudge(view.blocked==null || view.blocked.isEmpty()?"Weight comes on when your set is ready":view.blocked);
    }
    private void step(int by) {
        if(view==null)return;
        if(view.weightOn)nudge("Turn weight off to change");
        else if(view.mayChangeWeight)owner.act(wish(LiftIntent.Kind.STEP_WEIGHT,by));
    }
    void nudge(String text) {
        nudge=text;nudgeUntil=android.os.SystemClock.elapsedRealtime()+2600;
        refresh();
    }
    /** The set the dial belongs to. A finger that stays down while the set changes must not set the weight of another one. */
    private int aimed(){LiftTurn t=view==null?null:Face.aim(view);return t==null?0:t.id;}
    /** Held down: one pound at a time, faster after a second and a half. */
    private void hold(View v,int by) {
        v.setOnTouchListener(new OnTouchListener() {
            private long since;
            private int set;
            private boolean ran;
            private final Runnable again=new Runnable(){@Override public void run() {
                if(!v.isPressed() || view==null || !view.mayChangeWeight || aimed()!=set)return;
                ran=true;
                step(android.os.SystemClock.uptimeMillis()-since>1900 && !face.spring?by*5:by);
                v.postDelayed(this,110);
            }};
            @Override public boolean onTouch(View view,MotionEvent e) {
                int what=e.getActionMasked();
                if(what==MotionEvent.ACTION_DOWN){since=e.getEventTime();ran=false;set=aimed();v.postDelayed(again,420);}
                else if(what==MotionEvent.ACTION_UP || what==MotionEvent.ACTION_CANCEL) {
                    v.removeCallbacks(again);
                    if(ran || aimed()!=set){v.setPressed(false);return true;}      // the hold did the work, no extra step
                }
                return false;
            }
        });
    }
    /** Turning the weight: the finger has to take the knob and pull it round, and the weight goes on from where it
     *  is. A touch somewhere else on the ring must not make 90 lb out of 20. x and y from the middle of the dial. */
    static final class Ring {
        static final int GRIP=27,SLOP=8,INSIDE=148;    // twice the knob; inside is the on/off button
        private float share,x,y,x0,y0;
        boolean turning;
        /** false: the finger is not on the knob. */
        boolean down(float x,float y,float share) {
            double at=Math.toRadians(147+246*share);
            this.share=share;this.x=x0=x;this.y=y0=y;turning=false;
            return Math.hypot(x-168*Math.cos(at),y-168*Math.sin(at))<=GRIP;
        }
        /** 0..1 along the ring: how far the finger went round since the last call. Near the middle, where a small way is a big angle, it counts less. */
        float move(float x,float y) {
            turning|=Math.hypot(x-x0,y-y0)>=SLOP;
            if(turning) {
                double by=Math.toDegrees(Math.atan2(y,x)-Math.atan2(this.y,this.x));
                if(by>180)by-=360;else if(by<-180)by+=360;
                by*=Math.min(1,1.25*Math.hypot((x+this.x)/2,(y+this.y)/2)/168);
                share=Math.max(0,Math.min(1,share+(float)(by/246)));
            }
            this.x=x;this.y=y;
            return share;
        }
    }
    /** The on/off button fills a square; its corners and the ring itself are not meant. Weight that is on goes off wherever it is touched. */
    private final class Knob implements OnTouchListener {
        private boolean kept;
        @Override public boolean onTouch(View v,MotionEvent e) {
            float x=e.getX()+372-540,y=e.getY()+1420-1593;
            int what=e.getActionMasked();
            if(what==MotionEvent.ACTION_CANCEL)finger.away();
            // An overlapping tap may open the menu, but can only take weight off.
            if(what==MotionEvent.ACTION_UP && a.multiTouch)finger.on=false;
            if(what==MotionEvent.ACTION_DOWN) {
                finger.down(view);
                double r=Math.hypot(x,y);
                kept=r>Ring.INSIDE && view!=null && view.mayChangeWeight && !view.weightOn;
            }
            return kept;
        }
    }
    /** Over all the buttons there, but it takes only a finger on the knob. */
    private final class Turner extends View {
        static final int X=340,Y=1390,W=400,H=340;
        private final Ring ring=new Ring();
        private boolean held;
        private int set;
        Turner() {
            super(LiftHud.this.a);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);      // - and + are there
            GymScreen.place(LiftHud.this,this,X,Y,W,H);
        }
        @Override public boolean onTouchEvent(MotionEvent e) {
            float x=e.getX()+X-540,y=e.getY()+Y-1593;
            int what=e.getActionMasked();
            if(what==MotionEvent.ACTION_DOWN) {
                set=aimed();
                held=set!=0 && !face.floor && view.mayChangeWeight && !view.weightOn && Math.hypot(Math.abs(x)-113,y-145)>38      // - and + come first
                        && ring.down(x,y,face.spring?Springs.share(view.weight):dialShare(view.weight,face.bar));
                return held;
            }
            if(e.getPointerCount()>1 || aimed()!=set || view.weightOn)held=false;       // a second finger would pull the knob to itself
            float share=held?ring.move(x,y):0;
            int to=held && ring.turning?face.spring?Springs.turned(share):perArm(share,face.bar):0;
            boolean up=what==MotionEvent.ACTION_UP;
            if(up || what==MotionEvent.ACTION_CANCEL)held=false;
            dial.turned=held?to*(face.bar?2:1):0;
            if(up && to>0)owner.act(wish(LiftIntent.Kind.SET_WEIGHT,to));
            refresh();
            return true;
        }
    }

    /** The screen beside the controls. A tap there opens the menu and does nothing else; a finger that wanders or rests is no tap. */
    private final class Ground extends View {
        private static final int SLOP=48,LONG_MS=900;
        private float x,y;
        private boolean down;
        Ground() {
            super(LiftHud.this.a);
            setContentDescription("Pause and skip");
            GymScreen.place(LiftHud.this,this,0,0,1080,1920);
            setOnClickListener(v->owner.menu());
        }
        @Override public boolean onTouchEvent(MotionEvent e) {
            int what=e.getActionMasked();
            if(what==MotionEvent.ACTION_DOWN){x=e.getX();y=e.getY();down=true;}
            else if(what==MotionEvent.ACTION_POINTER_DOWN || what==MotionEvent.ACTION_CANCEL)down=false;
            else if(what==MotionEvent.ACTION_UP && down && Math.hypot(e.getX()-x,e.getY()-y)<SLOP && e.getEventTime()-e.getDownTime()<LONG_MS)performClick();
            return true;
        }
        @Override public boolean performClick(){return super.performClick();}
    }

    // ---- showing

    void show(LiftView v) {
        if(v==null || v.stage==null)return;
        view=v;
        int lifter=v.lifter<0?0:v.lifter;
        accent=owner.color(lifter);
        refresh();
        picture(v);
    }
    /** The record page covers everything: the words in the middle and the lights of the music wait until it has gone. */
    void hush(boolean on){middle.setAlpha(on?0:1);lights.glow.setAlpha(on?0:1);rest.hush(on);}
    /** Called for every new view and ten times a second for the clocks. */
    void refresh() {
        LiftView v=view;
        if(v==null)return;
        long now=android.os.SystemClock.elapsedRealtime();
        Face f=face=Face.of(v,now);
        if(nudgeUntil>now)f.message=nudge;
        LiftTurn load=Face.aim(v);
        if(load!=null && owner.recovery(load)) {
            f.badge=f.badge.isEmpty()?"Recovery":f.badge+" · Recovery";
            f.added+=(f.added.isEmpty()?"":", ")+"recovery weight";
        }
        boolean partner=here(v)>1;
        boolean lifting=v.stage==LiftView.Stage.LIFTING;
        boolean page=v.stage==LiftView.Stage.REST || v.stage==LiftView.Stage.GAP || v.stage==LiftView.Stage.HANDOVER;
        rest.show(page?v:null,f,accent,now);
        dark.take(v.stage==LiftView.Stage.REST);
        size.show(v,f,page,partner);
        lights.follow(v,!modesOpen && nudgeUntil<=now && v.tip.isEmpty() && f.side.isEmpty() && middle.getAlpha()>0
                && (f.message.isEmpty() || page || v.stage==LiftView.Stage.READY),size.small && partner,!size.small && !page);
        deck.key(page?1:0);
        guide.show(v.stage==LiftView.Stage.READY && !f.floor?owner.movement(v.turn.movementId):null,v,accent,owner.height(Math.max(0,v.lifter)));
        ghost.take(v,f,accent,!modesOpen);
        live.take(v,lifting,partner);
        top.take(v,partner,now);
        middle.take(v,f,now);tip.take(v,f);
        counter.take(v,f);
        bottom.take(v,lifting && !partner && !f.floor);
        sets.take(v,f,page);
        dial.take(v,f);
        test.show(v,accent);
        // TalkBack names what the buttons do now, not what they did when they were made.
        String lb=amount(v.weight,Face.aim(v)).replace("lb","pounds")+(f.other?", "+f.unit.toLowerCase(Locale.US).replace("lb","pound"):"");
        label(dialButton,f.floor?"No weight in this part":v.weightOn?"Weight is on, "+lb+". Turn weight off":
                v.mayTurnOn?"Weight is off, "+lb+". Turn weight on":"Weight is off, "+lb+". "+(v.blocked==null?"":v.blocked));
        label(modesButton,"Weight modes"+(f.helper.isEmpty()?"":", "+f.helper.toLowerCase(Locale.US))+(f.added.isEmpty()?"":", "+f.added));
        on(dialButton,!f.floor || v.weightOn);on(less,!f.floor);on(more,!f.floor);on(modesButton,!f.floor && !f.spring);
        on(pillButton,f.wish!=null);
        if(f.wish!=null)label(pillButton,f.pill.toLowerCase(Locale.US));
        boolean resting=v.stage==LiftView.Stage.REST;
        on(minus10,resting);on(plus10,resting);on(stayButton,f.stay);
        on(movesButton,!v.weightOn);
        if(movesButton.getLayoutParams().width!=bottom.wide+24) {
            movesButton.getLayoutParams().width=bottom.wide+24;
            movesButton.requestLayout();
        }
        label(movesButton,(f.free?"Change movement, ":"Movement list, ")+(v.turn==null?"":v.turn.name)+(f.replaced?", replaced":""));
        boolean open=f.free && !v.weightOn;
        on(endButton,open);on(changeButton,open);
        setContentDescription(describe(v,f));
    }
    static String describe(LiftView v,Face f) {
        LiftTurn t=v.turn;
        if(t==null)return "Workout";
        String who=v.lifter<0 || here(v)<2?"":v.workout.names[v.lifter]+", ";
        if(t.kind==LiftTurn.Kind.REST)return who+"Rest "+f.number+(v.next==null?"":", next "+v.next.name);
        return (v.tip.isEmpty()?"":v.tip+". ")+who+t.name+", set "+t.set+(f.sets>0?" of "+f.sets:"")+(f.side.isEmpty()?"":", "+f.side.toLowerCase(Locale.US))
                +(f.label.isEmpty()?"":", "+f.label.toLowerCase(Locale.US)+" "+f.number+(f.under.isEmpty()?"":", "+f.under.toLowerCase(Locale.US)));
    }

    /** One clip per movement; it goes on while weight, reps and sets change. */
    private void picture(LiftView v) {
        LiftTurn t=v.turn;
        if((v.stage==LiftView.Stage.GAP || v.stage==LiftView.Stage.HANDOVER || v.stage==LiftView.Stage.REST) && t!=null
                && (t.kind==LiftTurn.Kind.REST || t.status!=LiftTurn.Status.OPEN) && v.next!=null)t=v.next;
        if(t==null || t.kind==LiftTurn.Kind.REST || t.movementId==null)return;
        if(t.movementId.equals(videoId))return;
        videoId=t.movementId;
        if(video!=null){PiMedia.stop(video);picture.removeView(video);}
        video=GymScreen.place(picture,PiMedia.demo(a,move(t),170,1200),0,0,1080,1920);
    }
    /** The media cache looks at the two ids only. */
    static Model.Move move(LiftTurn t) {
        return new Model.Move(t.name,Math.max(1,t.sets),Math.max(1,t.goal),0,t.movementId,t.assetId==null?"":t.assetId);
    }
    void close(){lights.stop();if(video!=null)PiMedia.stop(video);video=null;videoId="";}
    @Override protected void onDetachedFromWindow(){close();super.onDetachedFromWindow();}

    /** The movement's video over the whole screen, or in a small box on black. One choice for the trainer, kept. */
    private final class VideoSize extends Part {
        private static final float SHARE=.2f;
        private final android.content.SharedPreferences prefs=a.getSharedPreferences("lift-screen",0);
        private final View toggle,box;
        private boolean small,placed;
        private int[] at={0,0};
        VideoSize() {
            super(LiftHud.this.a,LiftHud.this,984,212,80,80);
            small=prefs.getBoolean("smallVideo",false);
            toggle=button("Video size",976,204,96,96,48,this::turn);
            box=button("Make the video big",0,0,Math.round(1080*SHARE),Math.round(1920*SHARE),22,this::turn);
            picture.setPivotX(0);picture.setPivotY(0);
            picture.setOutlineProvider(new android.view.ViewOutlineProvider() {
                @Override public void getOutline(View v,android.graphics.Outline o){o.setRoundRect(0,0,1080,1920,22/SHARE);o.setAlpha(0);}
            });
        }
        private void turn() {
            small=!small;placed=false;
            prefs.edit().putBoolean("smallVideo",small).apply();
            refresh();
        }
        void show(LiftView v,Face f,boolean page,boolean partner) {
            int[] to=small?spot(v.stage,f.floor,partner):new int[]{0,0};
            if(!placed || to[0]!=at[0] || to[1]!=at[1]) {
                if(!placed)layers();
                float share=small?SHARE:1;
                if(isLaidOut())picture.animate().translationX(to[0]).translationY(to[1]).scaleX(share).scaleY(share).setDuration(220).start();
                else{picture.setTranslationX(to[0]);picture.setTranslationY(to[1]);picture.setScaleX(share);picture.setScaleY(share);}
                box.setTranslationX(to[0]);box.setTranslationY(to[1]);
                at=to;placed=true;
            }
            int want=small && page?INVISIBLE:VISIBLE;      // between sets the numbers need the place
            if(picture.getVisibility()!=want)picture.setVisibility(want);
            deck.seen(!small);dark.seen(page && !small);
            seen(!page);on(toggle,!page);on(box,small && !page);
            label(toggle,small?"Make the video big":"Make the video small");
            key(small?1:0);
        }
        /** Big: the lights lie over the video. Small: under it, on black. */
        private void layers() {
            View glow=lights.glow;
            LiftHud.this.removeView(glow);
            LiftHud.this.addView(glow,small?0:LiftHud.this.indexOfChild(deck)+1);
            LiftHud.this.setBackgroundColor(small?0xff000000:0);
            picture.setClipToOutline(small);
        }
        @Override void paint(Canvas c) {
            glass(c,984,212,1064,292,40);
            if(small){fill(WHITE);round(c,1011,234,1037,270,5);return;}
            stroke(WHITE,3);round(c,1007,232,1041,272,6);
            fill(WHITE);round(c,1013,250,1025,266,3);
        }
    }
    /** Where the small video stands: beside the arm guide before a set, below the partner graphs, else at the left. */
    static int[] spot(LiftView.Stage stage,boolean floor,boolean partner) {
        if(stage==LiftView.Stage.READY && !floor)return new int[]{190,520};
        return new int[]{40,partner && stage==LiftView.Stage.LIFTING?1000:520};
    }

    /** Darkens the picture where the numbers stand. */
    private final class Deck extends Part {
        private final Shader low=new LinearGradient(0,1120,0,1920,new int[]{0x00000000,0x8c000000,0xe0000000,0xf5000000},new float[]{0,.3f,.62f,1},Shader.TileMode.CLAMP);
        private final Shader high=new LinearGradient(0,0,0,300,0xb8000000,0x00000000,Shader.TileMode.CLAMP);
        Deck(){super(LiftHud.this.a,LiftHud.this,0,0,1080,1920);}
        @Override void paint(Canvas c) {
            fill(WHITE);p.setShader(high);c.drawRect(0,0,1080,300,p);
            p.setShader(low);c.drawRect(0,1120,1080,1920,p);
            p.setShader(null);
        }
    }

    /** Totals of the lifter whose turn it is, the people, and one line of news. */
    private final class Top extends Part {
        private final String[] number=new String[4],unit=new String[4];
        private int people,active;                     // active: place in the row, -1 = everybody
        private boolean free;
        private final int[] colors=new int[4];
        private final String[] names=new String[4],marks=new String[4];
        private String notice="",together="";
        private boolean alone,quiet;
        private double joules;
        private long workKey=-1;
        private final int[] beats=new int[4];
        Top(){super(LiftHud.this.a,LiftHud.this,0,0,1080,290);}
        void take(LiftView v,boolean partner,long now) {
            int lifter=Math.max(0,v.lifter);
            long done=lifter;
            done=mix(done,v.token);done=mix(done,v.reps);
            if(v.turns!=null)done=mix(done,v.turns.size());
            if(v.stage!=null)done=mix(done,v.stage.ordinal());
            if(done!=workKey){workKey=done;joules=joules(v.turns,lifter);}
            int volume=v.volume==null || lifter>=v.volume.length?0:v.volume[lifter],all=0;
            if(v.volume!=null)for(int n:v.volume)all+=n;
            int n=0;
            if(volume>0){number[n]=thousands(volume);unit[n++]="lb";}
            if(joules>=1){boolean kilo=joules>=1000;number[n]=kilo?Math.round(joules/100)/10d+"":Long.toString(Math.round(joules));unit[n++]=kilo?"kJ":"J";}
            long s=v.sessionMs/1000;
            if(s>0 || n>0){number[n]=s/60+(s%60<10?":0":":")+s%60;unit[n++]="Time";}
            for(int i=n;i<4;i++)number[i]=null;
            people=0;active=-1;free=face.free && !partner;
            for(int i=0;i<4;i++)beats[i]=0;
            if(partner)for(int i=0;i<v.workout.uids.length && people<4;i++) {
                if(v.gone!=null && i<v.gone.length && v.gone[i])continue;
                if(i==v.lifter)active=people;
                colors[people]=owner.color(i);names[people]=v.workout.names[i];beats[people]=owner.heart(i);marks[people++]=owner.initials(i);
            } else if(v.workout!=null)beats[0]=owner.heart(lifter);
            together=partner && all>0?thousands(all):"";
            quiet=v.stage==LiftView.Stage.LIFTING;
            notice=face.notice;
            long k=mix(mix(accent,active*2L+(free?1:0)),notice);
            for(int i=0;i<4;i++)k=mix(mix(k,number[i]),beats[i]);
            for(int i=0;i<people;i++)k=mix(mix(k,colors[i]),names[i]);
            key(mix(k,together));
        }
        @Override void paint(Canvas c) {
            float x=Look.SIDE;
            if(people==0 && beats[0]>0) {
                int zone=(int)LiftGraph.zone(beats[0]);
                String n=Integer.toString(beats[0]),under="Zone "+zone;
                LiftGraph.heart(this,c,x,39,25,LiftGraph.zoneColor(zone));
                text(c,n,x+32,64,34,WHITE,Look.heavy(a),120,Paint.Align.LEFT);
                cap(c,under,x,92,20,SOFT,200,Paint.Align.LEFT);
                x+=Math.max(32+wide(n,34,Look.heavy(a)),wide(under,20,Look.medium(a)))+26;
            }
            for(int i=0;i<4 && number[i]!=null;i++) {
                float w=Math.max(wide(number[i],34,Look.heavy(a)),wide(unit[i],20,Look.medium(a)));
                if(x+w>492)break;                      // the time of day stands in the middle
                text(c,number[i],x,64,34,WHITE,Look.heavy(a),300,Paint.Align.LEFT);
                cap(c,unit[i],x,92,20,SOFT,300,Paint.Align.LEFT);
                x+=w+26;
            }
            if(!together.isEmpty()) {
                text(c,together,1040,64,34,WHITE,Look.heavy(a),220,Paint.Align.RIGHT);
                cap(c,"lb together",1040,92,20,SOFT,220,Paint.Align.RIGHT);
            }
            if(free && notice.isEmpty())text(c,"Free Lift",Look.SIDE,172,42,WHITE,Look.heavy(a),400,Paint.Align.LEFT);
            for(int i=0;i<people;i++) {
                float m=84+136*i;
                boolean now=i==active || active<0;
                boolean pulse=beats[i]>0;
                fill(now?colors[i]:alpha(colors[i],0x73));c.drawCircle(m,150,now?32:29,p);
                if(now){stroke(WHITE,3);c.drawCircle(m,150,39,p);}
                text(c,marks[i],m,159,25,now?GymScreen.ink(colors[i]):WHITE,Look.semi(a),50);
                who(c,names[i],m,216,now?WHITE:SOFT,now?Look.semi(a):Look.medium(a));
                if(pulse) {
                    String n=Integer.toString(beats[i]);
                    float w=wide(n,22,Look.semi(a)),l=m-(w+25)/2;
                    LiftGraph.heart(this,c,l,229,18,LiftGraph.zoneColor((int)LiftGraph.zone(beats[i])));
                    text(c,n,l+25,246,22,WHITE,Look.semi(a),70,Paint.Align.LEFT);
                }
            }
            // The pause mark sits under the drawer handle, away from the hands on the dial.
            glass(c,984,116,1064,196,40);
            fill(WHITE);round(c,1011,141,1019,171,3);round(c,1029,141,1037,171,3);
            if(!notice.isEmpty()) {
                Typeface face=Look.semi(a);
                float room=people>0?964-(84+136*people-40):free?400:900,w=Math.min(room,wide(notice,24,face)+56);
                float r=free?732:964;                  // left of End Workout
                glass(c,r-w,125,r,187,31);
                text(c,notice,r-w/2,164.5f,24,WARN,face,w-40);
            }
        }
        /** A long name: the first name alone, a little smaller, and only then cut off. */
        private void who(Canvas c,String s,float x,float y,int color,Typeface face) {
            if(wide(s,21,face)>124 && s.indexOf(' ')>0)s=s.substring(0,s.indexOf(' '));
            float size=Math.max(18,Math.min(21,21*124/wide(s,21,face)));
            if(wide(s,size,face)>126)s=s.substring(0,p.breakText(s,true,126-p.measureText("…"),null))+"…";
            text(c,s,x,y,size,color,face,126);
        }
    }

    /** The big line over the ring, which side, and the capsule that moves on. */
    private final class Middle extends Part {
        private String message="",side="",pill="",record="";
        private float share;
        private int size,color,calm;
        private boolean resting,stay,likely,tip;
        Middle(){super(LiftHud.this.a,LiftHud.this,120,980,840,350);}
        void take(LiftView v,Face f,long now) {
            message=f.message;side=v.stage==LiftView.Stage.READY || v.stage==LiftView.Stage.LIFTING || v.stage==LiftView.Stage.SHORT?f.side:"";
            pill=f.pill;share=Math.round(f.pillShare*160)/160f;
            resting=v.stage==LiftView.Stage.REST;stay=f.stay;
            boolean warn=nudgeUntil>now || v.stage==LiftView.Stage.READY && !v.mayTurnOn && v.blocked!=null && !v.blocked.isEmpty();
            color=warn?WARN:WHITE;size=message.length()>22?46:v.stage==LiftView.Stage.LIFTING?112:60;
            calm=v.stage==LiftView.Stage.SHORT?ink(Face.Ink.ALERT,accent):accent;
            // While it happens; after the set the cards say more, and the next set may be the other person's.
            record=v.records==null || v.records.isEmpty() || v.stage!=LiftView.Stage.LIFTING && v.stage!=LiftView.Stage.SHORT?"":v.records.size()==1?"New best":v.records.size()+" new bests";
            tip=!v.tip.isEmpty();                      // the card needs the place of the capsule, and after weight-off that of the big line
            if(tip && !pill.isEmpty())message="";
            if(tip && !message.isEmpty())record="";
            likely=v.record && record.isEmpty() && !resting && !f.floor && v.stage!=LiftView.Stage.HANDOVER;
            int at=likely && !pill.isEmpty()?287:540;
            if(at!=pillAt){pillAt=at;move(pillButton,at-160);move(stayButton,at+109);}
            key(mix(mix(mix(mix(mix(mix(mix(1,message),side),pill),record),(long)(share*160)),color*31L+size),mix(calm,(resting?1:0)|(likely?2:0)|(tip?4:0)|(stay?8:0))));
        }
        private int pillAt=540;
        @Override void paint(Canvas c) {
            p.setShadowLayer(12,0,2,0x99000000);
            if(!side.isEmpty())text(c,side,540,1054,30,WHITE,Look.semi(a),500);
            if(!message.isEmpty())text(c,message,540,1137,size,color,Look.heavy(a),780);
            p.clearShadowLayer();
            Typeface semi=Look.semi(a);
            if(likely) {
                String say=pill.isEmpty()?"New best if you reach the goal":"New best in reach";
                float w=wide(say,26,semi)+90,l=(pill.isEmpty()?540:pillAt+376)-w/2;
                glass(c,l,1252,l+w,1320,34);
                stroke(GOLD,4);p.setStrokeCap(Paint.Cap.ROUND);
                c.drawLine(l+40,1276,l+40,1298,p);c.drawLine(l+40,1276,l+31,1285,p);c.drawLine(l+40,1276,l+49,1285,p);
                p.setStrokeCap(Paint.Cap.BUTT);
                text(c,say,l+64,1295.5f,26,WHITE,semi,w-80,Paint.Align.LEFT);
            }
            if(pill.isEmpty()) {
                if(!record.isEmpty()) {
                    float w=wide(record,26,semi)+60;
                    int y=tip?1080:1254;
                    fill(GOLD);round(c,540-w/2,y,540+w/2,y+58,29);
                    text(c,record,540,y+38.5f,26,0xff000000,semi,w-30);
                }
                return;
            }
            float w=wide(pill,28,semi)+104,l=pillAt-w/2,r=pillAt+w/2;
            fill(Look.RAISED);round(c,l,1252,r,1320,34);
            c.save();
            c.clipRect(l,1252,l+w*share,1320);
            fill(alpha(calm,0x99));round(c,l,1252,r,1320,34);
            c.restore();
            text(c,pill,pillAt-11,1296,28,WHITE,semi,w-60);
            stroke(WHITE,3.5f);p.setStrokeCap(Paint.Cap.ROUND);
            c.drawLine(r-38,1277,r-29,1286,p);c.drawLine(r-29,1286,r-38,1295,p);
            p.setStrokeCap(Paint.Cap.BUTT);
            if(resting)for(int i=0;i<2;i++) {
                float x=i==0?305:775;
                fill(Look.RAISED);c.drawCircle(x,1286,36,p);
                text(c,i==0?"−10":"+10",x,1295,25,WHITE,semi,60);
            }
            if(stay) {                                 // no countdown: they rest and go on with the same set
                float x=pillAt+152;
                fill(Look.RAISED);c.drawCircle(x,1286,36,p);
                stroke(WHITE,4);p.setStrokeCap(Paint.Cap.ROUND);
                c.drawLine(x-11,1275,x+11,1297,p);c.drawLine(x+11,1275,x-11,1297,p);
                p.setStrokeCap(Paint.Cap.BUTT);
            }
        }
    }

    /** A coaching cue, for the five seconds it is up: the household's middle notification. */
    private final class Tip extends Part {
        private String says="";
        private boolean high;                          // after weight-off the button that ends the set keeps its place
        private int color;
        Tip(){super(LiftHud.this.a,LiftHud.this,190,1072,700,250);}
        void take(LiftView v,Face f) {
            says=v.tip;high=!f.pill.isEmpty();color=accent;
            seen(!says.isEmpty());
            key(mix(mix(color,high?1:0),says));
        }
        @Override void paint(Canvas c) {
            int y=high?1076:1150;
            glass(c,195,y,885,y+165,44);
            text(c,"Coaching cue",540,y+43,22,color,Look.semi(a),640);
            String[] two=wide(says,32,Look.semi(a))>626?twoLines(says):new String[]{says,""};
            if(two[1].isEmpty())text(c,two[0],540,y+104,32,WHITE,Look.semi(a),626);
            else {text(c,two[0],540,y+90,30,WHITE,Look.semi(a),626);text(c,two[1],540,y+130,30,WHITE,Look.semi(a),626);}
        }
    }

    /** Reps or seconds, on the left. */
    private final class Counter extends Part {
        private Face f=new Face();
        private long bumped,seen;
        private int reps,token,phase;
        private static final int MID=132;              // of the room left of the ring
        Counter(){super(LiftHud.this.a,LiftHud.this,0,1384,292,400);}
        void take(LiftView v,Face now) {
            f=now;
            if(v.token!=token){token=v.token;reps=v.reps;}
            if(v.reps>reps)bumped=android.os.SystemClock.uptimeMillis();
            reps=v.reps;
            phase=f.waiting?(int)(android.os.SystemClock.uptimeMillis()/400%3):0;
            key(f.floor?0:mix(mix(mix(mix(mix(1,f.label),f.number),f.under),f.ink.ordinal()*8+f.underInk.ordinal()),mix(accent,phase*2+(f.waiting?1:0))));
        }
        @Override void paint(Canvas c) {
            if(f.floor)return;                         // the time stands in the ring
            int main=ink(f.ink,accent);
            cap(c,f.label,MID,1482,26,f.ink==Face.Ink.QUIET?MUTED:SOFT,250);
            if(f.waiting) {
                for(int i=0;i<3;i++){fill(i==phase?WHITE:0x66ffffff);c.drawCircle(MID+34*(i-1),1588,10,p);}
                return;
            }
            float bump=1-ease((android.os.SystemClock.uptimeMillis()-bumped)/340f);
            if(bump>0)postInvalidateDelayed(40);
            c.save();
            c.scale(1+.14f*bump,1+.14f*bump,MID,1588);
            number(c,bare(f.number),MID,1588,190,bump>0?flash(main,1-bump):main,238);
            c.restore();
            if(!f.under.isEmpty())text(c,f.under,MID,1712,32,f.underInk==Face.Ink.QUIET?SOFT:ink(f.underInk,accent),Look.semi(a),236);
        }
    }
    /** ":05" is 5: alone in large numbers nobody needs the colon. */
    static String bare(String clock){return clock.startsWith(":0")?clock.substring(2):clock.startsWith(":")?clock.substring(1):clock;}

    /** Set and round on the right; between sets the next movement. */
    private final class Sets extends Part {
        private int set,sets;
        private String label="",line="",first="",second="",kit="";
        private boolean next,free,named;
        private String artId="";
        private int beats;
        private static final int MID=948;              // as far from the ring as the reps
        Sets(){super(LiftHud.this.a,LiftHud.this,790,1400,290,412);}
        void take(LiftView v,Face f,boolean page) {
            LiftTurn t=v.turn,n=t;
            if(page && t!=null && (t.kind==LiftTurn.Kind.REST || t.status!=LiftTurn.Status.OPEN))n=v.next;
            next=page && n!=null;
            beats=next?0:owner.heart(Math.max(0,v.lifter));
            set=f.set;sets=f.sets;free=f.free;
            label=f.warm?"Warm-up":"Set";
            // beside the movement's name, too; only without it, with weight on, here
            line=t!=null && !free && bottom.hide && t.rounds>1 && (t.round!=t.set || t.rounds!=t.sets)?"Round "+t.round+" of "+t.rounds:"";
            if(next) {
                LiftTurn before=lastDone(v);
                label=before!=null && n.movementId!=null && n.movementId.equals(before.movementId)?n.side==1 && before.side==0?"Other side":"Next set":"Next";
                String[] two=twoLines(n.name);
                first=two[0];second=two[1];
                kit=n.kind==LiftTurn.Kind.FLOOR?bare(clock(n.seconds))+(n.seconds<60?" sec":"")+" on the floor":n.goal>0?n.openEnded?"Max reps":n.goal+(n.goal==1?" rep":" reps"):n.seconds>0?bare(clock(n.seconds))+(n.seconds<60?" sec":""):"";
                if(n.lifter>=0 && here(v)>1)kit=name(v,n.lifter)+(kit.isEmpty()?"":" · "+kit);
                named=v.stage!=LiftView.Stage.REST;    // in a rest the name stands large in the middle
            }
            String want=next && n.movementId!=null?n.movementId:"";
            if(!want.equals(artId)) {
                artId=want;
                if(art!=null)LiftHud.this.removeView(art);
                art=null;
                if(!want.isEmpty()) {
                    art=PiMedia.cover(a,move(n));
                    art.setBackground(Look.shape(Look.FILL,32));
                    art.setClipToOutline(true);
                    GymScreen.place(LiftHud.this,art,MID-75,1504,150,150);
                }
            }
            key(next?mix(mix(mix(mix(named?3:2,label),first),second),mix(accent,kit)):mix(mix(mix(mix(1,label),line),beats),mix(set*200L+sets*2+(free?1:0),accent)));
        }
        @Override void paint(Canvas c) {
            if(next) {
                cap(c,label,MID,1482,26,SOFT,250);
                int y=1692;
                if(named) {
                    text(c,first,MID,y,23,WHITE,Look.semi(a),252);y+=30;
                    if(!second.isEmpty()){text(c,second,MID,y,23,WHITE,Look.semi(a),252);y+=30;}
                }
                cap(c,kit,MID,y,named?21:24,SOFT,252);
                return;
            }
            if(sets<1 && !free)return;
            int up=beats>0?48:0;                       // room for the heart rate zone
            cap(c,label,MID,1482-up,26,SOFT,250);
            number(c,Integer.toString(set),MID,1588-up*1.3f,beats>0?124:160,WHITE,220);
            if(!free)text(c,"of "+sets,MID,(beats>0?1624:1712),32-(beats>0?4:0),SOFT,Look.semi(a),200);
            if(!line.isEmpty())cap(c,line,MID,beats>0?1656:1752,22,SOFT,250);
            if(beats>0)LiftGraph.zones(this,c,MID,line.isEmpty()?1716:1734,beats);
        }
    }
    /** Breaks a movement name near its middle, at a space. */
    static String[] twoLines(String s) {
        if(s==null)return new String[]{"",""};
        if(s.length()<=17)return new String[]{s,""};
        int best=-1;
        for(int i=s.indexOf(' ');i>=0;i=s.indexOf(' ',i+1))if(best<0 || Math.abs(i-s.length()/2)<Math.abs(best-s.length()/2))best=i;
        return best<0?new String[]{s,""}:new String[]{s.substring(0,best),s.substring(best+1)};
    }

    /** Rep ring, weight arc, the number. */
    private final class Dial extends Part {
        private Face f=new Face();
        private boolean on,may,change,helping;
        private int weight,reps,token;
        private double shown;
        private long bumped,goalAt;
        int turned;                                    // while a finger turns the ring
        private RadialGradient glow;
        private int glowColor;
        Dial(){super(LiftHud.this.a,LiftHud.this,236,1290,608,612);}
        void take(LiftView v,Face now) {
            f=now;on=v.weightOn;may=v.mayTurnOn;change=v.mayChangeWeight && !on;
            weight=turned>0?turned:v.weight;
            shown=on?v.dial:weight/10d;
            helping=on && v.lift!=null && v.lift.sample!=null && v.lift.sample.spotted<=-1;
            long t=android.os.SystemClock.uptimeMillis();
            if(v.token!=token){token=v.token;reps=v.reps;goalAt=0;}
            if(v.reps>reps){bumped=t;if(f.hit && reps<v.goal)goalAt=t;}
            reps=v.reps;
            int color=accent;
            if(glow==null || color!=glowColor) {
                glowColor=color;
                glow=new RadialGradient(540,1593,300,new int[]{color&0xffffff,alpha(color,0x80),color&0xffffff},new float[]{.76f,.83f,1},Shader.TileMode.CLAMP);
            }
            long k=mix(mix(mix(mix(1,f.badge),f.helper),f.unit),f.state);
            k=mix(mix(k,Math.round(shown*(on?1:10))),(on?1:0)|(may?2:0)|(change?4:0)|(helping?8:0)|(f.hit?16:0)|(f.last?32:0)|(f.calm?64:0)|(f.floor?128:0)|(f.spring?256:0));
            k=mix(mix(mix(k,f.ring*1000L+f.filled),Math.round(f.share*540)),accent);
            if(f.floor)k=mix(mix(k,f.number),f.label);
            k=mix(k,(f.mark==null?0:f.mark.ordinal()+1)*16L+(f.mark1==null?0:f.mark1.ordinal()+1)+(modesOpen?256:0));
            key(k);
        }
        @Override void paint(Canvas c) {
            long t=android.os.SystemClock.uptimeMillis();
            if(on){fill(WHITE);p.setShader(glow);c.drawCircle(540,1593,300,p);p.setShader(null);}      // only weight that is on glows
            if(!modesOpen)ring(c,t);                   // its place is taken by the mode buttons
            fill(PLATE);c.drawCircle(540,1593,229,p);
            if(f.floor){floor(c);return;}
            // the weight arc, 5 to 100 lb per arm or level 1 to 10
            p.setStrokeCap(Paint.Cap.ROUND);
            stroke(TRACK,10);c.drawArc(372,1425,708,1761,147,246,false,p);
            int tenths=on?(int)Math.round(shown*10):weight;
            float arc=246*(f.spring?Springs.share(tenths):dialShare(tenths,f.bar));
            stroke(on || turned>0?accent:SOFT,10);c.drawArc(372,1425,708,1761,147,Math.max(.1f,arc),false,p);
            p.setStrokeCap(Paint.Cap.BUTT);
            if(!on) {
                double r=Math.toRadians(147+arc);
                float x=540+168*(float)Math.cos(r),y=1593+168*(float)Math.sin(r);
                fill(0xff0c0c0e);c.drawCircle(x,y,20,p);
                fill(change?WHITE:MUTED);c.drawCircle(x,y,15,p);
            }
            helper(c);
            if(!f.badge.isEmpty()) {
                Typeface semi=Look.semi(a);
                float w=wide(f.badge,20,semi),marks=(f.mark==null?0:28)+(f.mark1==null?0:26),l=540-(w+marks)/2;
                fill(Look.RAISED);round(c,l-17,1487,l+w+marks+17,1523,18);
                if(f.mark!=null)LiftSheet.icon(this,c,f.mark,l+10,1505,WHITE);
                if(f.mark1!=null)LiftSheet.icon(this,c,f.mark1,l+36,1505,WHITE);
                text(c,f.badge,l+marks,1512.5f,20,WHITE,semi,w+4,Paint.Align.LEFT);
            }
            number(c,on?Long.toString(Math.round(shown)):pounds(weight),540,1578,96,on || turned>0?accent:WHITE,226);
            text(c,f.unit,540,1651,23,f.other?accent:SOFT,Look.semi(a),230);
            if(!f.state.isEmpty())cap(c,f.state,540,1681,20,may?SOFT:MUTED,190);
            for(int i=0;i<2;i++) {
                float x=i==0?428:654;
                fill(change?Look.RAISED:Look.FILL);c.drawCircle(x,1738,38,p);
                stroke(change?WHITE:0x59ffffff,4);p.setStrokeCap(Paint.Cap.ROUND);
                c.drawLine(x-12,1738,x+12,1738,p);
                if(i==1)c.drawLine(x,1726,x,1750,p);
                p.setStrokeCap(Paint.Cap.BUTT);
            }
            if(f.spring)return;                        // nothing goes on top of a spring
            fill(on?Look.FILL:Look.RAISED);round(c,480,1709,602,1767,29);
            text(c,"Modes",541,1745.5f,21,on?0x59ffffff:WHITE,Look.semi(a),100);
        }
        private void helper(Canvas c) {
            if(f.helper.isEmpty())return;
            int color=helping?accent:SOFT;
            if(f.helper.equals("Spotter")){LiftSheet.icon(this,c,LiftSheet.Mode.SPOTTER,540,1462,color);return;}    // the usual one
            float w=wide(f.helper,20,Look.semi(a)),x=540-(w+30)/2;
            LiftSheet.icon(this,c,f.helper.equals("Burnout")?LiftSheet.Mode.BURNOUT:LiftSheet.Mode.DROP,x+10,1460,color);
            text(c,f.helper,x+30,1467,20,color,Look.semi(a),170,Paint.Align.LEFT);
        }
        private static final float WIDTH=17;
        private void ring(Canvas c,long t) {
            int goal=f.ring;
            int track=TRACK,done=accent;
            p.setStrokeCap(Paint.Cap.ROUND);
            if(goal<=0 || goal>30) {
                stroke(track,WIDTH);c.drawArc(288,1341,792,1845,135,270,false,p);
                float s=goal>30?Math.min(1,f.filled/(float)goal):f.share;
                if(s>0){stroke(done,WIDTH);c.drawArc(288,1341,792,1845,135,270*s,false,p);}
                p.setStrokeCap(Paint.Cap.BUTT);
                return;
            }
            // round ends reach two degrees over; with many reps there is no room for them
            boolean many=goal>20;
            if(many)p.setStrokeCap(Paint.Cap.BUTT);
            float gap=goal==1?0:goal<=12?6.6f:many?1.6f:5.8f,sweep=(270-gap*(goal-1))/goal;
            float bump=1-ease((t-bumped)/340f),party=goalAt==0?1:Math.min(1,(t-goalAt)/700f);
            if(bump>0 || party<1)postInvalidateDelayed(40);
            for(int i=0;i<goal;i++) {
                boolean full=i<f.filled;
                int ink=full?done:f.last?0x80ffffff:track;    // the last few stand out
                float w=WIDTH;
                if(full && party<1)ink=flash(done,ease(party));
                if(full && i==f.filled-1 && bump>0){ink=flash(ink,1-bump);w+=10*bump;}
                stroke(ink,w);
                c.drawArc(288,1341,792,1845,135+i*(sweep+gap),sweep,false,p);
            }
            p.setStrokeCap(Paint.Cap.BUTT);
        }
        /** Floor parts have a clock instead of a weight. */
        /** Without weight the ring has room for the time, and it stands here only. */
        private void floor(Canvas c) {
            cap(c,f.label,540,1492,27,SOFT,260);
            number(c,bare(f.number),540,1598,184,ink(f.ink,accent),350);
            if(!f.under.isEmpty())text(c,f.under+(f.under.contains(":")?"":" sec"),540,1716,30,SOFT,Look.semi(a),260);
        }
    }

    /** Movement name, block and round, the bar of the whole workout and the time left. With weight on and one lifter the curves take the place
     *  of the words; the bar stays. */
    private final class Bottom extends Part {
        private static final int BAR=1897;             // its middle
        private String name="",minutes="";
        private boolean on,hide,free,swapped;
        private int wide=200;                          // of the movement's pill
        private PlanBar bar=new PlanBar();
        private int[] ink=new int[0];
        private long barKey=-1;
        Bottom(){super(LiftHud.this.a,LiftHud.this,0,1744,1080,176);}
        void take(LiftView v,boolean curves) {
            LiftTurn t=v.turn;
            name=t==null?"":t.kind==LiftTurn.Kind.REST?"Rest":t.name;
            on=v.weightOn;hide=curves;
            wide=(int)Math.min(620,wide(name,26,Look.semi(a))+(on?56:124));
            free=face.free;swapped=face.replaced && face.under.isEmpty();
            long k=mix(mix(v.token,accent),v.next==null?0:v.next.id);
            if(v.turns!=null)for(LiftTurn x:v.turns)k=mix(k,x.id*4L+x.status.ordinal());
            if(v.gone!=null)for(boolean g:v.gone)k=mix(k,g?1:0);
            if(k!=barKey){barKey=k;plan(v);}
            key(mix(mix(k,name),(on?1:0)|(hide?2:0)|(free?4:0)|(swapped?8:0)));
        }
        private void plan(LiftView v) {
            bar=PlanBar.of(v,40,908);
            ink=new int[bar.pieces.size()];
            for(int i=0;i<ink.length;i++) {
                PlanBar.Piece x=bar.pieces.get(i);
                ink[i]=x.tone==PlanBar.Tone.NOW?WHITE:x.tone==PlanBar.Tone.DONE?x.lifter<0?accent:owner.color(x.lifter)
                        :x.tone==PlanBar.Tone.SKIPPED?0x18ffffff:x.here?0x5cffffff:0x3cffffff;
            }
            int seconds=v.workout==null || v.workout.detail==null?0:v.workout.detail.optInt("duration");
            seconds*=Math.max(1,here(v));              // as announced on the workout page
            minutes=seconds>0 && bar.open>0?Math.max(1,Math.round(seconds*bar.open/(60f*bar.turns)))+" min":"";
        }
        @Override void paint(Canvas c) {
            if(!hide)words(c);
            if(free)return;                            // no plan, no end in sight
            for(int i=0;i<ink.length;i++) {
                PlanBar.Piece x=bar.pieces.get(i);
                float high=x.here?6:4;
                fill(ink[i]);round(c,x.l,BAR-high,x.r,BAR+high,Math.min(high,(x.r-x.l)/2));
            }
            if(!minutes.isEmpty())cap(c,minutes,1040,BAR+7,20,SOFT,86,Paint.Align.RIGHT);
        }
        private void words(Canvas c) {
            if(swapped) {
                stroke(SOFT,2.5f);p.setStrokeCap(Paint.Cap.ROUND);
                c.drawLine(44,1767,60,1767,p);c.drawLine(55,1762,60,1767,p);c.drawLine(55,1772,60,1767,p);
                c.drawLine(44,1777,60,1777,p);c.drawLine(49,1772,44,1777,p);c.drawLine(49,1782,44,1777,p);
                p.setStrokeCap(Paint.Cap.BUTT);
                cap(c,"Replaced",70,1779,20,SOFT,110,Paint.Align.LEFT);
            }
            float w=wide;
            glass(c,40,1795,40+w,1851,28);
            if(!on) {
                fill(WHITE);
                for(int i=0;i<3;i++){float y=1813+i*10;c.drawCircle(65,y,2.4f,p);round(c,72,y-1.6f,89,y+1.6f,1.6f);}
                stroke(MUTED,3);p.setStrokeCap(Paint.Cap.ROUND);
                c.drawLine(40+w-31,1816,40+w-24,1823,p);c.drawLine(40+w-24,1823,40+w-31,1830,p);
                p.setStrokeCap(Paint.Cap.BUTT);
            }
            text(c,name,on?68:102,1832,26,WHITE,Look.semi(a),w-(on?50:112),Paint.Align.LEFT);
            if(!free && !bar.caption.isEmpty())cap(c,bar.caption,1040,1831,22,SOFT,1000-w-28,Paint.Align.RIGHT);
        }
    }

    /** Power per rep and the way of the cable while the weight is on. Two lifters: over the picture, one: at the bottom. */
    private final class Live extends Part {
        private static final int SIZE=420,LOW=1860;    // 8 s of readings; the ground of the curves at the bottom
        private final float[] way=new float[SIZE],lines=new float[SIZE*4];
        private final long[] at=new long[SIZE];
        private int head,count,token,high;
        private boolean shown,partner,room;
        private double[] watts=new double[0];
        private String volume="",work="",time="";
        private String workUnit="J";
        private long painted;
        private LinearGradient fade;
        private int fadeKey;
        private final Shader band=new LinearGradient(0,320,0,790,new int[]{0x00000000,0x99000000,0x99000000,0x00000000},new float[]{0,.32f,.74f,1},Shader.TileMode.CLAMP);
        Live(){super(LiftHud.this.a,LiftHud.this,0,320,1080,1600);}
        void take(LiftView v,boolean lifting,boolean two) {
            if(v.token!=token){token=v.token;head=count=0;}
            seen(lifting);
            shown=lifting;partner=two;room=ghost.open();
            high=owner.heart(Math.max(0,v.lifter))>0?1822:1800;     // the heart rate zone ends above the curve
            if(!lifting){key(0);return;}
            LiftState s=v.lift;
            long now=s!=null && s.sample!=null?s.sample.receivedMs:0;
            if(now>0 && (count==0 || now>at[(head+SIZE-1)%SIZE])) {
                at[head]=now;way[head]=(float)s.sample.position;
                head=(head+1)%SIZE;if(count<SIZE)count++;
            }
            int n=v.graph==null?0:v.graph.size();
            if(watts.length!=n){watts=new double[n];for(int i=0;i<n;i++)watts[i]=v.graph.get(i).maxPower*METRIC;}
            if(two) {
                double lb=0,j=0;
                if(v.graph!=null)for(RepResult r:v.graph){lb+=r.volume;j+=r.work*METRIC;}
                volume=thousands(Math.round(lb));
                workUnit=j>=1000?"kJ":"J";work=j>=1000?Math.round(j/100)/10d+"":Long.toString(Math.round(j));
                long ms=0;
                if(v.turn!=null)for(SetResult r:v.turn.parts)ms+=r.tensionMs;
                if(count>0)ms+=now-start(v);
                time=time(ms/1000);
            }
            // the curve moves all the time; twenty times a second is enough for it
            long t=android.os.SystemClock.uptimeMillis();
            if(t-painted>=FRAME_MS || n==0 && count<2){painted=t;key(t);}
        }
        private long begun;
        private int begunToken=-1;
        private long start(LiftView v) {
            int id=v.token*64+(v.turn==null?0:v.turn.parts.size());
            if(id!=begunToken){begunToken=id;begun=at[(head+SIZE-1)%SIZE];}
            return begun;
        }
        @Override void paint(Canvas c) {
            if(!shown)return;
            if(partner) {                              // over a bright picture the curve needs a dark ground
                c.save();c.translate(0,room?130:0);
                fill(WHITE);p.setShader(band);c.drawRect(0,320,1080,790,p);p.setShader(null);
                c.restore();
                int t=room?644:470,b=room?828:680;       // below the numbers of the set to beat
                bars(c,64,470,t,b,"Power",true);
                way(c,548,1016,t,b,"Range",true);
                glass(c,132,857,948,981,44);
                amount(c,volume,"lb",280,919,44,WHITE,SOFT);
                amount(c,work,workUnit,540,919,44,WHITE,SOFT);
                amount(c,time,"",800,919,44,WHITE,SOFT);
                cap(c,"Volume",280,955,22,SOFT,240);cap(c,"Work",540,955,22,SOFT,240);cap(c,"Under tension",800,955,22,SOFT,240);
            } else {
                bars(c,40,520,1800,LOW,"Power",false);           // above the bar of the workout
                way(c,560,1040,high,LOW,"Range",false);
            }
        }
        private void title(Canvas c,String s,float x,float x1,float top,float bottom,boolean big) {
            if(!big){cap(c,s,x,bottom+20,17,SOFT,300,Paint.Align.LEFT);return;}
            text(c,s,x,top-(room?66:98),24,SOFT,Look.semi(a),400,Paint.Align.LEFT);
        }
        /** Every bar is one counted rep, as high as its best watts. The dashed line is 80 % of the best rep. */
        private void bars(Canvas c,float l,float r,float t,float b,String name,boolean big) {
            title(c,name,l,r,t,b,big);
            double best=0;
            for(double w:watts)best=Math.max(best,w);
            int slots=Math.max(Math.max(view.goal,watts.length),8);
            float gap=slots>20?2:5,w=(r-l-gap*(slots-1))/slots;
            for(int i=0;i<slots;i++) {
                float x=l+i*(w+gap);
                if(i>=watts.length){if(!big){fill(0x24ffffff);round(c,x,b-4,x+w,b,2);}continue;}
                float y=best<=0?b:b-(float)(watts[i]/best)*(b-t);
                fill(accent);round(c,x,y,x+w,b,Math.min(5,w/2));
            }
            if(best>0) {
                float y=b-.8f*(b-t);
                fill(0x80ffffff);
                for(float x=l;x<r;x+=10)c.drawRect(x,y,Math.min(r,x+5),y+1.6f,p);
                text(c,Math.round(best)+" W",r,(big?t-(room?66:98):b+20),big?24:17,WHITE,Look.semi(a),150,Paint.Align.RIGHT);
            }
        }
        private void way(Canvas c,float l,float r,float t,float b,String name,boolean big) {
            title(c,name,l,r,t,b,big);
            if(count<2)return;
            long now=at[(head+SIZE-1)%SIZE],span=8000;
            float low=1e9f,high=-1e9f;
            int n=0;
            for(int i=0;i<count;i++) {
                int k=(head+SIZE-1-i)%SIZE;
                if(now-at[k]>span)break;
                low=Math.min(low,way[k]);high=Math.max(high,way[k]);n++;
            }
            float span1=Math.max(8,high-low);
            int used=0;
            float px=0,py=0;
            for(int i=0;i<n;i++) {
                int k=(head+SIZE-1-i)%SIZE;
                float x=r-(now-at[k])*(r-l)/span,y=b-(way[k]-low)/span1*(b-t);
                if(i>0){lines[used++]=px;lines[used++]=py;lines[used++]=x;lines[used++]=y;}
                px=x;py=y;
            }
            int k=accent*31+(big?1:0);
            if(fade==null || fadeKey!=k){fadeKey=k;fade=new LinearGradient(l,0,r,0,new int[]{alpha(accent,0x18),alpha(accent,0xc0),accent},new float[]{0,.6f,1},Shader.TileMode.CLAMP);}
            stroke(WHITE,5);p.setShader(fade);p.setStrokeCap(Paint.Cap.ROUND);
            c.drawLines(lines,0,used,p);
            p.setShader(null);p.setStrokeCap(Paint.Cap.BUTT);
            if(high-low>1)text(c,Math.round(high-low)+" in",r,(big?t-(room?66:98):b+20),big?24:17,WHITE,Look.semi(a),150,Paint.Align.RIGHT);
        }
    }
}
