package app.homegym;

import android.graphics.*;
import android.view.View;
import android.widget.FrameLayout;

/** What the workout screen shows beside the dial: the set to beat, the heart rate and its zone. Measures of the household HUD. */
final class LiftGraph {
    private LiftGraph(){}
    /** The household's sizes are in its own unit; the trainer has this many pixels for one. */
    static final float K=1.33125f;

    // ---------------------------------------------------------------- heart rate

    static final String[] ZONES={"","Easy","Steady","Moderate","Hard","Max"};
    private static final int HIGHEST=185;              // estimated highest heart rate; the zones are 50, 60, 70, 80, 90 % of it
    /** 1.0 to 5.99: the zone and how far into it. 0 = no heart rate. */
    static float zone(int bpm) {
        if(bpm<=0)return 0;
        float share=bpm/(float)HIGHEST;
        return share<.5f?1:Math.min(5.99f,1+(share-.5f)*10);
    }
    static int zoneColor(int zone) {
        return zone>=5?LiftHud.HOT:zone==4?0xffff9f3a:zone==3?0xff7ce38b:zone==2?LiftHud.ICE:zone==1?LiftHud.SOFT:0xffff6b7a;
    }
    // One per size: the tablet draws a path at its own size first, so a small one scaled up is only a blur.
    private static final java.util.Map<Integer,Path> HEARTS=new java.util.HashMap<>();
    /** Its top left corner is at x, y. */
    static void heart(LiftHud.Part part,Canvas c,float x,float y,float size,int color) {
        part.fill(color);
        Path outline=HEARTS.get(Math.round(size*10));
        if(outline==null) {
            outline=new Path();
            outline.moveTo(.5f*size,.94f*size);
            outline.cubicTo(-.22f*size,.46f*size,.12f*size,-.12f*size,.5f*size,.26f*size);
            outline.cubicTo(.88f*size,-.12f*size,1.22f*size,.46f*size,.5f*size,.94f*size);
            outline.close();
            HEARTS.put(Math.round(size*10),outline);
        }
        c.save();
        c.translate(x,y);
        c.drawPath(outline,part.p);
        c.restore();
    }
    /** "Zone 3" with the heart, and five steps filled up to where the heart rate is. base = the line the word stands on. */
    static void zones(LiftHud.Part part,Canvas c,float mid,float base,int bpm) {
        float at=zone(bpm);
        int zone=(int)at,color=zoneColor(zone);
        String word="Zone "+zone;
        android.graphics.Typeface face=Look.semi(part.a);
        float mark=20*K,gap=7*K,type=26*K,w=part.wide(word,type,face),x=mid-(mark+gap+w)/2;
        heart(part,c,x,base-type*.36f-mark*.46f,mark,color);
        part.text(c,word,x+mark+gap,base,type,LiftHud.WHITE,face,240,Paint.Align.LEFT);
        float space=5*K,step=30*K,tall=9*K,start=mid-(step*5+space*4)/2,y=base+13*K;
        for(int i=0;i<5;i++) {
            float l=start+i*(step+space),full=at-1-i;
            if(i==zone-1)full=Math.max(.3f,full);      // a zone just entered shows, too
            part.fill(LiftHud.TRACK);part.round(c,l,y,l+step,y+tall,tall/2);
            if(full<=0)continue;
            part.fill(zoneColor(i+1));
            c.save();
            c.clipRect(l,y,l+(full<1?Math.max(tall,step*full):step),y+tall);
            part.round(c,l,y,l+step,y+tall,tall/2);
            c.restore();
        }
        part.cap(c,ZONES[zone],mid,y+tall+19*K,15*K,color,200);
    }

    // ---------------------------------------------------------------- Ghost

    /** The set to beat against the set of now: numbers, power and range by rep. Between the arm panels, above the dial.
     *  The capsule switches it off and on for this person, a tap on the numbers goes from the last set to the best one. */
    static final class Ghost extends LiftHud.Part {
        static final int W=504,H=206,ROW=48,SWITCH=152,ALONE=262,X=205,Y=234;
        private static final int LIGHT=0xffffffff,SOFT=0xffc7c7cc,DIM=0xff98989f,FACE=Look.GLASS,RULE=0x26ffffff;
        private static final String[] TITLES={"lb","Reps","Volume","Peak W"};
        private static final int[] CENTRES={132,224,330,442},WIDTHS={74,76,108,88};
        private final LiftHud.Owner owner;
        private final View power,pick;
        private boolean shown,off,best;
        private LiftGhost.Past then;
        private String[] past=new String[4],now=new String[4];
        private String caption="",alone="";
        private float[] watts=new float[0],ranges=new float[0];
        private float[][] before;
        private int accent,lifter;
        private long reps=-1;

        Ghost(LiftHud hud,LiftHud.Owner owner) {
            super(hud.a,hud,X,Y,Math.round(W*K),Math.round(H*K));
            this.owner=owner;
            power=LiftHud.press(a,hud,X,Y,Math.round(SWITCH*K),Math.round(ROW*K),Math.round(20*K),()->{
                owner.option("ghost.off",lifter,!off);hud.refresh();
            });
            pick=LiftHud.press(a,hud,X,Y+Math.round(ROW*K),Math.round(W*K),Math.round((H-ROW)*K),Math.round(22*K),()->{
                owner.option("ghost.best",lifter,!best);hud.refresh();
            });
            LiftHud.on(power,false);LiftHud.on(pick,false);seen(false);
        }
        /** open: the numbers stand there, so whatever else lies over the picture has to make room. */
        boolean open(){return shown && then!=null;}

        void take(LiftView v,LiftHud.Face f,int accent,boolean free) {
            LiftTurn t=v.turn;
            LiftView.Stage s=v.stage;
            shown=free && v.goal>0 && v.lifter>=0 && (s==LiftView.Stage.READY || s==LiftView.Stage.LIFTING || s==LiftView.Stage.SHORT)
                    && LiftGhost.Slot.of(t)!=null && owner.ghosts()!=null;
            seen(shown);
            if(!shown){LiftHud.on(power,false);LiftHud.on(pick,false);reps=-1;return;}
            lifter=v.lifter;
            off=owner.option("ghost.off",lifter);best=owner.option("ghost.best",lifter);
            then=off?null:owner.ghosts().find(v,best);
            float[][] c=then==null?null:then.curves;
            alone=off?"":then!=null?"":owner.ghosts().busy()?"Loading":"No match";
            // The numbers change with a counted rep, the weight, or another set to compare with.
            long key=LiftHud.mix(LiftHud.mix(LiftHud.mix(v.token*1000L+v.reps,v.weight),accent),(off?1:0)|(best?2:0)|(c==null?0:4));
            key=LiftHud.mix(LiftHud.mix(key,alone),then==null?0:then.row.hashCode());
            if(key!=reps || c!=before) {
                reps=key;before=c;this.accent=accent;
                if(then!=null) {
                    int n=v.graph==null?0:v.graph.size();
                    if(watts.length!=n){watts=new float[n];ranges=new float[n];}
                    double volume=0;
                    for(int i=0;i<n;i++) {
                        RepResult r=v.graph.get(i);
                        volume+=r.volume;watts[i]=(float)(r.maxPower*LiftHud.METRIC);ranges[i]=(float)r.range;
                    }
                    float load=v.weight/10f,sum=(float)volume;
                    past=LiftGhost.row(then.base*(f.bar?2:1),then.reps,then.volume,then.peak());
                    now=LiftGhost.row(load,n,sum,LiftGhost.Past.peak(watts));
                    caption=LiftGhost.caption(n,sum,then,LiftGhost.each(v.graph,load,sum,then.volume,f.bar),best);
                }
                key(key^(c==null?0:0x5bd1e995));
            }
            power.setTranslationX(left()*K);
            LiftHud.on(power,true);LiftHud.on(pick,then!=null);
            LiftHud.label(power,off?"Turn on Ghost Mode":"Turn off Ghost Mode"+(then==null?", "+alone.toLowerCase(java.util.Locale.US):""));
            if(then!=null)LiftHud.label(pick,(best?"Your best set: ":"Last workout: ")+past[0]+" pounds, "+past[1]+" reps, volume "+past[2]+". Now "+now[1]+" reps, "
                    +caption.toLowerCase(java.util.Locale.US)+". Tap to compare with "+(best?"the last workout":"your best set"));
        }
        private float left(){return then!=null?0:(W-(off?SWITCH:ALONE))/2f;}

        @Override void paint(Canvas c) {
            c.translate(X,Y);c.scale(K,K);
            boolean curves=then!=null && Math.max(Math.max(LiftGhost.Past.peak(then.watts()),LiftGhost.Past.peak(watts)),Math.max(LiftGhost.Past.peak(then.ranges()),LiftGhost.Past.peak(ranges)))>0;
            float l=left(),h=then==null?ROW:curves?H:154;
            Typeface semi=Look.semi(a),heavy=Look.heavy(a);
            fill(FACE);round(c,l,0,W-l,h,then!=null?28:24);
            // a switch and what it switches
            fill(off?Look.THUMB:accent);round(c,l+13,13,l+49,35,11);
            fill(LIGHT);c.drawCircle(l+(off?24:38),24,9,p);
            text(c,"Ghost",l+58,30.5f,18,LIGHT,semi,80,Paint.Align.LEFT);
            if(then==null) {
                if(!off)text(c,alone,l+ALONE-17,30.5f,18,SOFT,Look.medium(a),140,Paint.Align.RIGHT);
                return;
            }
            text(c,caption,W-20,31,19,LIGHT,semi,330,Paint.Align.RIGHT);
            fill(RULE);c.drawRect(20,47.4f,W-20,48,p);
            // the capsule around the word says that it can be changed
            fill(0x24ffffff);round(c,14,83,92,109,13);
            text(c,best?"Best":"Last",45,102,17,LIGHT,semi,46);
            stroke(SOFT,2);p.setStrokeCap(Paint.Cap.ROUND);
            c.drawLine(74,94.5f,78,98.5f,p);c.drawLine(78,98.5f,82,94.5f,p);
            p.setStrokeCap(Paint.Cap.BUTT);
            text(c,"Now",45,139,17,accent,semi,68);
            for(int i=0;i<4;i++) {
                text(c,TITLES[i],CENTRES[i],69,15,DIM,Look.medium(a),WIDTHS[i]);
                text(c,past[i],CENTRES[i],104,24,SOFT,semi,WIDTHS[i]);
                text(c,now[i],CENTRES[i],141,26,LIGHT,heavy,WIDTHS[i]);
            }
            if(!curves)return;
            fill(RULE);c.drawRect(20,153.4f,W-20,154,p);
            compare(c,0,"Power",then.watts(),watts);
            compare(c,252,"Range",then.ranges(),ranges);
        }
        /** Both sets on one scale, one step per rep. */
        private void compare(Canvas c,int x,String name,float[] old,float[] new1) {
            float top=Math.max(LiftGhost.Past.peak(old),LiftGhost.Past.peak(new1));
            int n=Math.max(old.length,new1.length);
            if(top<=0)return;
            text(c,name,x+44,182,15,SOFT,Look.medium(a),72);
            fill(RULE);c.drawRect(x+85,191.5f,x+235,192.5f,p);
            trace(c,old,DIM,x+85,n,top);trace(c,new1,accent,x+85,n,top);
        }
        private void trace(Canvas c,float[] all,int color,float x,int n,float top) {
            p.setShader(null);p.setColor(color);p.setStrokeWidth(2.5f);
            float px=0,py=0;
            for(int i=0;i<all.length;i++) {
                if(!(all[i]>0)){px=0;continue;}        // not measured: a gap, not a zero
                float cx=x+(i+.5f)*150/n,cy=191-30*all[i]/top;
                if(px>0){p.setStyle(Paint.Style.STROKE);c.drawLine(px,py,cx,cy,p);}
                p.setStyle(Paint.Style.FILL);
                if(n<=20 || i==all.length-1)c.drawCircle(cx,cy,2.9f,p);
                px=cx;py=cy;
            }
        }
    }
}
