package app.homegym;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.View;
import android.widget.FrameLayout;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import app.homegym.Model.Entry;
import app.homegym.Model.Move;
import app.homegym.Model.Record;
import app.homegym.RecordLight.Kind;

/** A new best, over the whole screen: the number runs up to the old best, and the new one breaks through it.
 *  Only to be seen: the set is saved before this comes. */
@SuppressLint("ViewConstructor")
final class Trophy extends FrameLayout {
    /** One new best. before: what it has beaten, 0 = not known. */
    static final class Card {
        final Kind kind;final String caption,unit;final long value,before;
        Card(Kind kind,String caption,long value,long before,String unit) {
            this.kind=kind;this.caption=caption;this.value=value;this.before=before<value?Math.max(0,before):0;this.unit=unit;
        }
        String more(){return "+"+LiftHud.thousands(value-before)+" "+unit;}
        @Override public String toString(){return caption+" "+value+" "+unit+" after "+before;}
    }

    // Session-local index, rebuilt on resume. A newly completed workout may
    // already be in SQLite. Skip that copy and use only the pre-set snapshot.
    static final class Bests {
        final String sessionId;
        private final HashMap<String,Integer> byLifter=new HashMap<>();
        Bests(Record before,List<Record> practice) {
            sessionId=before.id;
            for(Record row:practice) {
                if(row.totalVolume>=0 || row.id.equals(sessionId))continue;
                for(Entry e:row.entries)update(row,e);
            }
            for(Entry e:before.entries)update(before,e);
        }
        boolean update(Record row,Entry e) {
            Move m=row.plan.moves[e.move];
            if(m.target==0 || e.volume<=0)return false;
            String name=row.roster==null?row.owners[e.owner]:row.ownerUids[e.owner];
            String key=name.length()+":"+name+":"+m.movementId+":"+m.name;
            Integer best=byLifter.get(key);
            if(best!=null && best>=e.volume)return false;
            byLifter.put(key,e.volume);
            return best!=null;
        }
    }

    private static final float DARK=.16f;                  // from here on nothing behind it is to be seen
    private static final float SHARE=.5f;                  // of the light, as for the music: big soft surfaces
    private final Card[] cards;
    private final Kind[] kinds;
    private final float[] row;                             // where each number stands
    private final String owner;
    private final float end;
    private final boolean motion;
    private final Runnable timeout=this::finish,hide=()->behind(0),show=()->behind(1);
    private View behind;
    private Runnable continuation;
    private long start;

    static View create(GymScreen a,int volume,String owner,Runnable done) {
        return new Trophy(a,new Card[]{new Card(Kind.VOLUME,"Set volume",volume,0,"lb")},owner,done);
    }
    /** Records of a measured set. who "" = one lifter. */
    static Trophy create(GymScreen a,Card[] cards,String who,Runnable done){return new Trophy(a,cards,who,done);}

    Trophy(Context a,Card[] cards,String owner,Runnable done) {
        super(a);
        this.cards=cards;this.owner=owner;
        int n=cards.length;
        kinds=new Kind[n];row=new float[n];
        for(int i=0;i<n;i++){kinds[i]=cards[i].kind;row[i]=n==1?RecordLight.CY+80:1010+(i-(n-1)*.5f)*330;}
        end=RecordLight.end(n);
        motion=Settings.Global.getFloat(a.getContentResolver(),Settings.Global.ANIMATOR_DURATION_SCALE,1)>0;
        continuation=done;
        View light=new Light(a);
        addView(light,new LayoutParams(Math.round(1080*SHARE),Math.round(1920*SHARE)));
        addView(new Words(a),new LayoutParams(1080,1920));
        StringBuilder all=new StringBuilder(owner.isEmpty()?"":owner+", ").append(heading());
        for(Card c:cards)all.append(", ").append(c.caption.toLowerCase(Locale.US)).append(", ").append(LiftHud.thousands(c.value)).append(" ").append(c.unit);
        setContentDescription(all.append(". Tap to continue."));
        setFocusable(true);
        setOnClickListener(v->finish());
    }
    private String heading(){return cards.length==1?"New best":cards.length+" new bests";}

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        start=SystemClock.uptimeMillis();
        if(continuation!=null)postDelayed(timeout,(long)(end*1000));
        postDelayed(hide,(long)(DARK*1000)+50);
        postDelayed(show,(long)((end-RecordLight.FADE)*1000)-50);
    }
    /** The view under it is not drawn while it is covered: the video and the dial cost as much as this page. */
    Trophy over(View v){behind=v;return this;}
    private void behind(float alpha){if(behind!=null)behind.setAlpha(alpha);}
    @Override protected void onDetachedFromWindow() {
        removeCallbacks(timeout);removeCallbacks(hide);removeCallbacks(show);
        behind(1);
        setOnClickListener(null);
        continuation=null;
        super.onDetachedFromWindow();
    }
    private void finish() {
        if(!isAttachedToWindow() || continuation==null)return;
        Runnable next=continuation;
        continuation=null;
        removeCallbacks(timeout);
        setOnClickListener(null);
        next.run();
    }
    /** Seconds since it began. Without motion: one still picture of how it ends. */
    private float time() {
        float t=(SystemClock.uptimeMillis()-start)/1000f;
        return motion?t:Math.max(end-1.4f,t);
    }

    private final class Light extends View {
        private final RecordLight light=new RecordLight();
        Light(Context a) {
            super(a);
            setPivotX(0);setPivotY(0);setScaleX(1/SHARE);setScaleY(1/SHARE);
            setLayerType(LAYER_TYPE_HARDWARE,null);
        }
        @Override protected void onDraw(Canvas c) {
            float t=time();
            c.scale(SHARE,SHARE);
            light(c,light,t);
            if(t<end)postInvalidateOnAnimation();
        }
    }
    private final class Words extends View {
        Words(Context a){super(a);}
        @Override protected void onDraw(Canvas c) {
            float t=time();
            words(c,t);
            if(t<end)postInvalidateOnAnimation();
        }
    }

    // ---- one picture, at t seconds, in 1080 x 1920

    private void light(Canvas c,RecordLight light,float t) {
        float seen=1-RecordLight.ramp(t,end-RecordLight.FADE,end);
        c.drawColor(Math.round(255*RecordLight.ramp(t,0,DARK)*seen)<<24);
        shake(c,t,.8f);
        float wide=1+RecordLight.shake(t,kinds)/300;      // no dark rim beside it when it jumps
        c.scale(wide,wide,540,960);
        light.paint(c,t,kinds,row);
    }
    private void shake(Canvas c,float t,float share) {
        float far=RecordLight.shake(t,kinds)*share;
        if(far>.3f)c.translate(far*LightMesh.sin(t*13.7f),far*LightMesh.sin(t*17.3f+.3f));
    }

    private static final int BIG=264,ROW=190;
    private final Paint ink=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
    private final RectF box=new RectF();
    private Bitmap[] numbers;                              // drawn once: a letter in a new size every moment is a new letter to Android
    private int[] base;
    private String running="";
    private long shown=-1;

    private void words(Canvas c,float t) {
        if(numbers==null) {
            numbers=new Bitmap[cards.length];base=new int[cards.length];
            for(int i=0;i<cards.length;i++)numbers[i]=number(cards[i],cards.length==1?BIG:ROW,i);
        }
        float seen=1-RecordLight.ramp(t,end-RecordLight.FADE,end);
        c.save();
        shake(c,t,1);
        if(cards.length==1)one(c,t,seen);else many(c,t,seen);
        c.restore();
    }
    private void one(Canvas c,float t,float seen) {
        Card card=cards[0];
        float h=t-RecordLight.HIT,y=row[0];
        int main=RecordLight.INK[card.kind.ordinal()][0]|0xff000000;
        text(c,Look.dots(owner,card.caption),y-292,40,true,0xffffffff,.86f*seen*RecordLight.ramp(t,.02f,.2f));
        if(h<0) {
            // Runs up to the old best and stops there. A new best nobody can compare counts almost to its end.
            float up=RecordLight.out((t-.05f)/(RecordLight.HIT-.42f)),gone=RecordLight.ramp(t,RecordLight.HIT-.17f,RecordLight.HIT-.05f);
            long to=card.before>0?card.before:card.value*9/10,now=Math.round(to*(.35+.65*up));
            if(now!=shown){shown=now;running=LiftHud.thousands(now);}
            float a=seen*RecordLight.ramp(t,.02f,.15f)*(1-gone);
            count(c,card,y-26*gone,a);
            if(card.before>0) {
                float mine=a*RecordLight.ramp(t,RecordLight.HIT-.6f,RecordLight.HIT-.45f);
                if(card.kind==Kind.VOLUME)text(c,"Your best",RecordLight.mark(t,540)-26,34,false,0xffffffff,.8f*mine);
                else text(c,"Your best",y+92,38,false,0xffffffff,.7f*mine);
            }
        }
        float near=card.kind==Kind.STRENGTH?.13f:.03f;     // it falls onto the screen, or stands there at once
        if(h>-near)stamp(c,0,y,h,card.kind==Kind.STRENGTH?1.9f*(1-RecordLight.ramp(h,-near,0)):h<0?0:.24f*exp(-h*9)*LightMesh.sin(h*3.4f+.25f),
                seen*(h<0?1+h/near:1));
        if(h>.12f) {
            float in=RecordLight.out((h-.12f)/.4f);
            text(c,"New best",y-352+26*(1-in),66,true,0xff000000|RecordLight.GOLD,seen*in);
        }
        if(h>.32f && card.before>0) {
            float in=RecordLight.out((h-.32f)/.4f);
            pill(c,card.more(),y+116+34*(1-in),seen*in,main);
        }
    }
    private void many(Canvas c,float t,float seen) {
        float last=RecordLight.lands(cards.length,cards.length-1)+RecordLight.FINALE;
        if(!owner.isEmpty())text(c,owner,row[0]-400,40,true,0xffffffff,.86f*seen*RecordLight.ramp(t,.02f,.2f));
        float in=RecordLight.out((t-last)/.4f);
        if(in>0)text(c,heading(),row[0]-310+26*(1-in),84,true,0xff000000|RecordLight.GOLD,seen*in);
        for(int i=0;i<cards.length;i++) {
            float h=t-RecordLight.lands(cards.length,i);
            if(h<-.12f)continue;
            stamp(c,i,row[i],h,1.6f*(1-RecordLight.ramp(h,-.12f,0)),seen*Math.min(1,1+h/.12f));
            String about=cards[i].before>0?cards[i].caption+"  "+cards[i].more():cards[i].caption;
            text(c,about,row[i]+58,36,false,0xffffffff,.85f*seen*RecordLight.ramp(h,.05f,.3f));
        }
    }
    private static float exp(float x){return (float)Math.exp(x);}
    /** The new number, so much larger than it will be. */
    private void stamp(Canvas c,int i,float y,float h,float more,float alpha) {
        Bitmap b=numbers[i];
        float s=1+more,w=b.getWidth()*s,up=(base[i]-b.getHeight()*.5f)*s,middle=y-(base[i]-b.getHeight()*.5f);
        box.set(540-w/2,middle-b.getHeight()*s/2,540+w/2,middle+b.getHeight()*s/2);
        ink.setAlpha(Math.round(255*Math.max(0,Math.min(1,alpha))));
        c.drawBitmap(b,null,box,ink);
        ink.setAlpha(255);
    }
    private void text(Canvas c,String s,float y,float size,boolean strong,int color,float alpha) {
        if(alpha<.01f)return;
        ink.setTypeface(strong?Look.title(getContext()):Look.medium(getContext()));
        ink.setTextSize(size);ink.setTextAlign(Paint.Align.CENTER);
        ink.setColor(color);ink.setAlpha(Math.round(255*Math.min(1,alpha)));
        c.drawText(s,540,y,ink);
        ink.setAlpha(255);
    }
    private void pill(Canvas c,String s,float y,float alpha,int color) {
        ink.setTypeface(Look.title(getContext()));ink.setTextSize(50);ink.setTextAlign(Paint.Align.CENTER);
        float w=ink.measureText(s)/2+38;
        ink.setColor(color);ink.setAlpha(Math.round(255*Math.min(1,alpha)));
        c.drawRoundRect(540-w,y-54,540+w,y+34,44,44,ink);
        ink.setColor(0xff000000);ink.setAlpha(Math.round(255*Math.min(1,alpha)));
        c.drawText(s,540,y+8,ink);
        ink.setAlpha(255);
    }
    private float fitted(Card card,int size) {
        ink.setTypeface(Look.heavy(getContext()));ink.setTextSize(size);
        String s=LiftHud.thousands(card.value);
        int digits=0;
        for(int i=0;i<s.length();i++)if(s.charAt(i)!=',')digits++;
        float w=Math.max(ink.measureText(s),digits*ink.measureText("0")+(s.length()-digits)*ink.measureText(","));
        ink.setTypeface(Look.title(getContext()));ink.setTextSize(size*.32f);
        w+=size*.08f+ink.measureText(card.unit);
        return Math.min(size,size*980/w);
    }
    /** The running number: every digit keeps its place. */
    private void count(Canvas c,Card card,float y,float alpha) {
        if(alpha<.01f)return;
        float size=fitted(card,BIG);
        ink.setTypeface(Look.heavy(getContext()));ink.setTextSize(size);ink.setTextAlign(Paint.Align.CENTER);
        float digit=ink.measureText("0")*.97f,comma=ink.measureText(",");
        float w=0;
        for(int i=0;i<running.length();i++)w+=running.charAt(i)==','?comma:digit;
        ink.setTypeface(Look.title(getContext()));ink.setTextSize(size*.32f);
        float unit=ink.measureText(card.unit),x=540-(w+size*.08f+unit)/2;
        ink.setColor(0xffffffff);ink.setAlpha(Math.round(255*.7f*alpha));
        c.drawText(card.unit,x+w+size*.08f+unit/2,y,ink);
        ink.setTypeface(Look.heavy(getContext()));ink.setTextSize(size);ink.setAlpha(Math.round(255*alpha));
        for(int i=0;i<running.length();i++) {
            float step=running.charAt(i)==','?comma:digit;
            c.drawText(running,i,i+1,x+step/2,y,ink);
            x+=step;
        }
        ink.setAlpha(255);
    }
    /** The new number, white at the top and in its own colour below. */
    private Bitmap number(Card card,int most,int at) {
        float size=fitted(card,most);
        String s=LiftHud.thousands(card.value);
        Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setTypeface(Look.heavy(getContext()));p.setTextSize(size);
        float w=p.measureText(s),gap=size*.08f;
        Rect r=new Rect();
        p.getTextBounds(s,0,s.length(),r);
        Paint u=new Paint(Paint.ANTI_ALIAS_FLAG);
        u.setTypeface(Look.title(getContext()));u.setTextSize(size*.32f);
        float unit=u.measureText(card.unit);
        int pad=26,top=-r.top+pad;
        Bitmap b=Bitmap.createBitmap((int)Math.ceil(w+gap+unit)+2*pad,top+Math.max(0,r.bottom)+pad,Bitmap.Config.ARGB_8888);
        Canvas c=new Canvas(b);
        int[] ink=RecordLight.INK[card.kind.ordinal()];
        p.setShadowLayer(18,0,3,0x99000000);
        p.setColor(0xff000000|ink[2]);
        c.drawText(s,pad,top,p);
        p.clearShadowLayer();
        p.setShader(new LinearGradient(0,pad,0,top,new int[]{0xffffffff,0xff000000|ink[2],0xff000000|LightMesh.tone(ink[0],.12f,1)},new float[]{0,.42f,1},Shader.TileMode.CLAMP));
        c.drawText(s,pad,top,p);
        u.setColor(0xff000000|ink[2]);u.setShadowLayer(10,0,2,0x99000000);
        c.drawText(card.unit,pad+w+gap,top,u);
        base[at]=top;
        return b;
    }
}
