package app.homegym;

import android.graphics.*;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** What opens over the workout: weight modes beside the dial, the movement list, and the last page. */
final class LiftSheet {
    private LiftSheet(){}

    // ---------------------------------------------------------------- modes

    enum Mode {FLEX,ECCENTRIC,CHAINS,SPOTTER,BURNOUT,DROP}
    static final double SHARE=.25;

    /** Touches end at this page and never reach what lies under it. No button: TalkBack has nothing to say here. */
    static void shield(View v){v.setOnTouchListener((x,e)->true);}

    static boolean has(Modes m,Mode w) {
        if(m==null)return false;
        switch(w) {
            case FLEX:return m.flex>0;
            case ECCENTRIC:return m.ecc>0;
            case CHAINS:return m.chains>0;
            case SPOTTER:return m.spotter==LoadSpec.SPOTTER;
            case BURNOUT:return m.spotter==LoadSpec.BURNOUT;
            default:return m.spotter==LoadSpec.DROP;
        }
    }
    /** One tap. Flex stands alone; one kind of help at a time; everything else stays as it was. */
    static Modes toggle(Modes m,Mode w,int curve) {
        if(m==null)m=new Modes(0,0,0,0,LoadSpec.SPOT_OFF);
        boolean on=has(m,w);
        switch(w) {
            case FLEX:return on?new Modes(0,0,0,0,m.spotter):new Modes(0,0,SHARE,curve,m.spotter);
            case ECCENTRIC:return new Modes(on?0:SHARE,m.chains,0,0,m.spotter);
            case CHAINS:return new Modes(m.ecc,on?0:SHARE,0,0,m.spotter);
            case SPOTTER:return new Modes(m.ecc,m.chains,m.flex,m.curve,on?LoadSpec.SPOT_OFF:LoadSpec.SPOTTER);
            case BURNOUT:return new Modes(m.ecc,m.chains,m.flex,m.curve,on?LoadSpec.SPOT_OFF:LoadSpec.BURNOUT);
            default:return new Modes(m.ecc,m.chains,m.flex,m.curve,on?LoadSpec.SPOT_OFF:LoadSpec.DROP);
        }
    }
    /** What the catalogue forbids for this movement. */
    static boolean allowed(JSONObject movement,Mode w) {
        JSONObject m=movement==null?null:movement.optJSONObject("onMachineInfo");
        if(m==null)return w==Mode.SPOTTER || w==Mode.BURNOUT;
        switch(w) {
            case FLEX:return m.optInt("romWeightMode")>0 && !m.optBoolean("smartFlexDisabled");
            case ECCENTRIC:return !m.optBoolean("eccentricDisabled");
            case CHAINS:return !m.optBoolean("chainsDisabled");
            case SPOTTER:return !m.optBoolean("spotterDisabled");
            case BURNOUT:return !m.optBoolean("burnoutDisabled");
            default:return !m.optBoolean("dropSetsDisabled");
        }
    }
    static int curve(JSONObject movement) {
        JSONObject m=movement==null?null:movement.optJSONObject("onMachineInfo");
        return m==null?0:m.optInt("romWeightMode");
    }

    interface Pick {void modes(Modes m);}

    /** Three buttons on each side of the dial, as on the household screen. The dial stays usable. */
    static final class ModesPage extends FrameLayout {
        interface About {void open(boolean assistance);}
        private final Button[] all=new Button[6];
        private Modes now;
        /** drop: the plan wants a drop set. Its help is part of the set and cannot be changed, as on the household screen. */
        ModesPage(GymScreen a,FrameLayout parent,Modes m,boolean drop,JSONObject movement,int accent,Pick pick,About about,Runnable close) {
            super(a);
            now=m;
            GymScreen.place(parent,this,0,1260,1080,660);
            FrameLayout left=a.tile(this,0,150,310,340,0,0),right=a.tile(this,770,150,310,340,0,0);
            LiftSheet.shield(left);LiftSheet.shield(right);
            head(a,left,"Weight Modes",50,()->about.open(false));head(a,right,"Assistance",0,()->about.open(true));
            Mode[] kinds=Mode.values();
            for(int i=0;i<6;i++) {
                Mode w=kinds[i];
                boolean allowed=allowed(movement,w),can=allowed && !(drop && i>2);
                int x=i<3?50:20,y=80+(i%3)*78;
                Button b=new Button(a,i<3?left:right,x,y,w,can,allowed);
                all[i]=b;
                if(can)LiftHud.press(a,(FrameLayout)b.getParent(),x,y,240,66,33,()->{
                    now=toggle(now,w,curve(movement));
                    paint();
                    pick.modes(now);
                });
            }
            // The MODES button on the dial turns into a cross.
            TextView x=Look.middle(this,"Done",480,1709-1260,122,58,21,Look.semi(a),0xff000000);
            x.setBackground(Look.shape(LiftHud.WHITE,29));
            Look.tap(a,x,"Close weight modes",29,close);
            paint();
        }
        /** The set may change below the page (a step, a watch). */
        void show(Modes m){if(m!=null && m!=now){now=m;paint();}}
        private void paint() {
            for(int i=0;i<6;i++) {
                boolean on=has(now,Mode.values()[i]);
                all[i].on(on);
                FrameLayout parent=(FrameLayout)all[i].getParent();
                int at=parent.indexOfChild(all[i])+1;
                if(all[i].can)LiftHud.label(parent.getChildAt(at),NAMES[i].toLowerCase(Locale.US)+(on?", on":", off"));
            }
        }
        private static void head(GymScreen a,FrameLayout p,String s,int x,Runnable about) {
            TextView t=Look.words(p,s,x+30,14,230,44,23,Look.semi(a),LiftHud.WHITE);
            float w=t.getPaint().measureText(s);
            t.setLayoutParams(at(x+(int)(240-w-46)/2,14,(int)w+4,44));
            DetailsArt i=GymScreen.place(p,new DetailsArt(a,DetailsArt.Symbol.INFO,false),x+(int)(240+w-46)/2-8,5,62,62);
            a.tap(i,"About "+s.toLowerCase(Locale.US),about);
        }
        private static LayoutParams at(int x,int y,int w,int h){LayoutParams p=new LayoutParams(w,h);p.leftMargin=x;p.topMargin=y;return p;}
        private static final class Button extends LiftHud.Part {
            private final Mode mode;
            final boolean can,allowed;
            private boolean on;
            Button(GymScreen a,FrameLayout parent,int x,int y,Mode mode,boolean can,boolean allowed) {
                super(a,parent,x,y,240,66);this.mode=mode;this.can=can;this.allowed=allowed;
            }
            void on(boolean now){on=now;key(now?1:0);}
            @Override void paint(Canvas c) {
                c.translate(((LayoutParams)getLayoutParams()).leftMargin,((LayoutParams)getLayoutParams()).topMargin);
                String name=NAMES[mode.ordinal()];
                fill(on?LiftHud.WHITE:can?0xf02c2c2e:0xc01c1c1e);round(c,0,0,240,66,33);
                int ink=on?0xff000000:can?LiftHud.WHITE:0x60ffffff;
                float w=wide(name,23,Look.semi(a)),x=120-(w+34)/2,y=allowed?33:24;
                icon(this,c,mode,x+11,y,ink);
                text(c,name,x+34,y+8,23,ink,Look.semi(a),200,Paint.Align.LEFT);
                if(!allowed)text(c,"Not for this movement",120,54,16,0x99ffffff,Look.medium(a),210);
            }
        }
    }
    static final String[] NAMES={"Smart Flex","Eccentric","Chains","Spotter","Burnout","Drop Set"};
    /** What each one does, in our words and with the numbers this app sets. */
    static final String ABOUT_MODES="Smart Flex: the weight follows the movement. It is up to 25\u00a0% heavier where you are strong and lighter where you are weak.\n\n"
            +"Eccentric: the way back is 25\u00a0% heavier than the lift.\n\nChains: the weight grows by up to 25\u00a0% as you lift, like chains coming off the floor.",
            ABOUT_HELP="Spotter: takes weight off when you get stuck, and gives it back when you move on.\n\n"
            +"Burnout: takes a little off each time you slow down, so that you can keep going.\n\n"
            +"Drop Set: no rep goal. The weight drops in steps as you tire. The set is over when you turn the weight off.";

    /** 22 px marks for the six modes, drawn here. */
    static void icon(LiftHud.Part v,Canvas c,Mode m,float x,float y,int ink) {
        Paint p=v.p;
        p.setStrokeCap(Paint.Cap.ROUND);p.setStrokeJoin(Paint.Join.ROUND);
        switch(m) {
            case FLEX:
                v.stroke(ink,4);
                c.drawLine(x-8,y-6,x-2,y-1,p);c.drawLine(x-2,y-1,x-7,y+5,p);
                c.drawLine(x+8,y+6,x+2,y+1,p);c.drawLine(x+2,y+1,x+7,y-5,p);
                break;
            case ECCENTRIC:
                v.stroke(ink,6);
                c.drawLine(x-8,y-3,x,y+3,p);c.drawLine(x,y+3,x+8,y-3,p);
                break;
            case CHAINS:
                v.stroke(ink,3);
                c.save();c.rotate(-45,x,y);
                c.drawRoundRect(x-11,y-4.5f,x+1.5f,y+4.5f,4.5f,4.5f,p);c.drawRoundRect(x-1.5f,y-4.5f,x+11,y+4.5f,4.5f,4.5f,p);
                c.restore();
                break;
            case SPOTTER:
                v.stroke(ink,3);c.drawCircle(x,y,8.5f,p);
                v.fill(ink);c.drawCircle(x,y,3.5f,p);
                break;
            case BURNOUT:
                v.fill(ink);
                c.save();c.translate(x,y);c.drawPath(Shapes.FLAME,p);c.restore();
                break;
            default:
                v.stroke(ink,4);
                c.drawLine(x-9,y-6,x-3,y-6,p);c.drawLine(x-3,y-6,x-3,y,p);c.drawLine(x-3,y,x+3,y,p);c.drawLine(x+3,y,x+3,y+6,p);c.drawLine(x+3,y+6,x+9,y+6,p);
        }
        p.setStrokeCap(Paint.Cap.BUTT);p.setStrokeJoin(Paint.Join.MITER);
    }

    // ---------------------------------------------------------------- movements

    /** One movement in one block, with all its sets. */
    static final class Row {
        LiftTurn first,open;                          // open: where a tap leads
        int block,at,sets,done,skipped,low,high;               // at: counts only blocks with a movement, a plan may have pure rest blocks
        boolean now;
        static List<Row> of(LiftView v){return of(v,false);}
        static List<Row> of(LiftView v,boolean rests) {
            List<Row> rows=new ArrayList<>();
            if(v.turns==null)return rows;
            for(LiftTurn t:v.turns) {
                if(t.kind==LiftTurn.Kind.REST && !rests)continue;
                Row row=null;
                for(int i=rows.size()-1;i>=0 && rows.get(i).block==t.block;i--)
                    if(rows.get(i).first.movementId!=null && rows.get(i).first.movementId.equals(t.movementId) && rows.get(i).first.kind==t.kind
                            && (t.kind!=LiftTurn.Kind.REST || rows.get(i).first.seconds==t.seconds)){row=rows.get(i);break;}
                if(row==null) {
                    Row last=rows.isEmpty()?null:rows.get(rows.size()-1);
                    row=new Row();row.first=t;row.block=t.block;row.at=last==null?1:last.at+(last.block==t.block?0:1);
                    rows.add(row);
                }
                row.sets++;
                row.low=row.sets==1?t.goal:Math.min(row.low,t.goal);row.high=Math.max(row.high,t.goal);
                if(t.status==LiftTurn.Status.DONE)row.done++;
                else if(t.status==LiftTurn.Status.SKIPPED)row.skipped++;
                if(row.open==null && t.status!=LiftTurn.Status.DONE && (v.gone==null || !LiftPlan.away(v.gone,t.lifter)))row.open=t;
                if(t.id==v.token)row.now=true;
            }
            return rows;
        }
        /** "6–10 reps · each side · 1 of 3 done": the block above says how many sets. */
        String brief() {
            LiftTurn t=first;
            if(t.kind==LiftTurn.Kind.REST)return t.seconds+" sec";
            int real=Math.max(1,t.sets),each=Math.max(1,sets/real);
            String s=low>0 && !t.openEnded?(low<high?low+"–":"")+high+(high==1?" rep":" reps"):t.seconds>0?t.seconds+" sec":"max reps";
            if(t.side>=0)s+=" · each side";
            if(done>0)s+=" · "+(done==sets?"done":done/each+" of "+real+" done");
            else if(skipped==sets)s+=" · skipped";
            return s;
        }
        String line() {
            LiftTurn t=first;
            // two people and two sides make several turns out of one set
            int real=Math.max(1,t.sets),each=Math.max(1,sets/real);
            String s=real>1?real+" × ":"";
            s+=low>0 && !t.openEnded?(low<high?low+"–":"")+high+" reps":t.seconds>0?LiftHud.clock(t.seconds):"max reps";
            if(t.side>=0)s+=" · each side";
            if(done>0)s+=" · "+(done==sets?"done":done/each+" of "+real+" done");
            else if(skipped==sets)s+=" · skipped";
            return s;
        }
    }

    interface Go {void open(LiftTurn t);}

    /** The whole workout, opened out of the movement pill. A tap leads to the page of that movement. */
    static FrameLayout moves(GymScreen a,FrameLayout stage,LiftView v,int accent,int scrolled,Go go,Runnable close) {
        FrameLayout shade=a.tile(stage,0,0,1080,1920,0xa6000000,0);
        shade.setOnClickListener(x->close.run());shade.setContentDescription("Close");
        shade.setContentDescription("Close the movement list");
        List<Row> rows=Row.of(v,true);
        FrameLayout list=new FrameLayout(a);
        int y=24,here=0,block=-1;
        for(int i=0;i<rows.size();i++) {
            Row r=rows.get(i);
            LiftTurn t=r.first;
            if(r.block!=block) {
                if(block>=0){Look.line(list,36,y+10,WIDE-72);y+=24;}
                block=r.block;
                LiftTurn now=null;
                int sets=0;
                for(LiftTurn x:v.turns)if(x.block==block){sets=Math.max(sets,x.rounds);if(x.id==v.token)now=x;}
                Look.words(list,"Block "+r.at,36,y+8,260,40,24,Look.semi(a),GymScreen.WHITE);
                Look.right(list,now!=null?"Set "+now.round+" of "+now.rounds:sets+(sets==1?" set":" sets"),WIDE-296,y+8,260,40,22,Look.medium(a),Look.SECOND);
                y+=58;
            }
            boolean rest=t.kind==LiftTurn.Kind.REST;
            TextView name=Look.words(list,rest?"Rest":t.name,24,0,WIDE-118,34,26,rest?Look.medium(a):Look.semi(a),rest || r.done==r.sets?Look.SECOND:GymScreen.WHITE);
            boolean two=Look.wide(name)>WIDE-122;
            int h=two?122:88;
            list.removeView(name);
            FrameLayout row=Look.box(list,16,y,WIDE-32,h,r.now?Look.RAISED:0,24);
            if(r.now){here=y;Look.box(row,8,20,5,h-40,accent,3);}
            GymScreen.place(row,name,24,12,WIDE-118,two?66:34);
            if(two){name.setSingleLine(false);name.setMaxLines(2);name.setGravity(android.view.Gravity.TOP);name.setLineSpacing(3,1);}
            Look.words(row,r.brief(),24,two?80:48,WIDE-118,30,22,Look.medium(a),Look.SECOND);
            if(!rest) {
                GymScreen.place(row,new Look.Art(a,Look.Mark.NEXT,Look.THIRD),WIDE-32-52,(h-36)/2,36,36);
                LiftTurn to=r.open!=null?r.open:t;
                Look.tap(a,row,t.name+", "+r.brief()+(r.now?", current movement":""),24,()->go.open(to));
            }
            y+=h+4;
        }
        y+=20;
        int h=Math.min(y,1240);
        FrameLayout sheet=Look.box(shade,40,1772-h,WIDE,h,0,44);
        sheet.setBackground(Look.shape(Look.FILL,44));
        LiftSheet.shield(sheet);sheet.setClipToOutline(true);
        android.widget.ScrollView scroll=GymScreen.place(sheet,new android.widget.ScrollView(a),0,0,WIDE,h);
        scroll.setVerticalScrollBarEnabled(false);scroll.setTag("moves");
        scroll.addView(list,new android.widget.ScrollView.LayoutParams(WIDE,y));
        int to=scrolled<0?Math.max(0,here-260):scrolled;
        scroll.post(()->scroll.scrollTo(0,to));
        LiftTurn now=v.turn;
        if(now!=null) {                                // the pill it came out of
            TextView pill=Look.words(shade,now.kind==LiftTurn.Kind.REST?"Rest":now.name,40,1795,520,56,26,Look.semi(a),0xff000000);
            float wide=Look.wide(pill);
            int w=(int)Math.min(620,wide+124);
            if(wide>w-124)pill.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,26*(w-124)/wide);
            pill.getLayoutParams().width=w;
            pill.setPadding(62,0,50,0);
            pill.setBackground(Look.shape(LiftHud.WHITE,28));
            Look.tap(a,pill,"Close the movement list",28,close);
            for(int i=0;i<3;i++) {
                Look.box(shade,63,1811+i*10,5,5,0xff000000,3);Look.box(shade,72,1812+i*10,17,3,0xff000000,2);
            }
            GymScreen.place(shade,new Look.Art(a,Look.Mark.NEXT,0xff000000),40+w-48,1805,36,36).setRotation(90);
        }
        return shade;
    }
    private static final int WIDE=600;                 // of the list
    static int scrolled(View moves){View v=moves==null?null:moves.findViewWithTag("moves");return v==null?-1:v.getScrollY();}
    /** A small arrow, pointing down. */
    static final class MovementArrow extends View {
        private final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        MovementArrow(android.content.Context c){super(c);p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(3);p.setStrokeCap(Paint.Cap.ROUND);ink(0xffc3cad3);}
        void ink(int color){p.setColor(color);invalidate();}
        @Override protected void onDraw(Canvas c){c.drawLine(12,15,18,21,p);c.drawLine(18,21,24,15,p);}
    }

    // ---------------------------------------------------------------- questions

    interface Choice {void pick(int index);}
    static FrameLayout ask(GymScreen a,FrameLayout stage,String title,String text,String[] options,Choice choice,Runnable close) {
        return Look.ask(a,stage,title,text,options,choice,close);
    }

    // ---------------------------------------------------------------- end

    /** Sets one person did. The turns on the floor are shared: they count for everybody who was here and has a row for them. */
    static int sets(List<LiftTurn> turns,int lifter) {
        int n=0;
        for(LiftTurn t:turns)if(t.kind!=LiftTurn.Kind.REST && t.status==LiftTurn.Status.DONE && lifter<t.rows.length && t.rows[lifter]!=null)n++;
        return n;
    }
}
