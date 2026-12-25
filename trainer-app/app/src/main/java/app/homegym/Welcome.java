package app.homegym;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.TextClock;
import android.widget.TextView;

import static app.homegym.GymScreen.place;
import static app.homegym.Look.*;

/** What the trainer shows until somebody lifts: the day and the time, and the people. */
final class Welcome extends FrameLayout {
    static View create(MainActivity a,Runnable first,Runnable second,Runnable manage,Runnable sleep) {
        return new Welcome(a,first,second,manage,sleep);
    }

    private static final int ROW=930;                      // where the people are
    private String people="";                      // whom the page shows, "" = not a household
    private TextView retry;
    private final TextView notice;

    private Welcome(MainActivity a,Runnable first,Runnable second,Runnable manage,Runnable sleep) {
        super(a);
        setBackgroundColor(GROUND);
        boolean home=a.household();
        int total=home?a.people.members.size():a.hasPartner()?2:1;
        // The first two stand the other way round than in the household: that is where everybody looks for their own.
        int[] order=new int[total];
        for(int i=0;i<total;i++)order[i]=total>1 && i<2?1-i:i;
        int size=total<4?220:196,step=size+68,all=step*total-68,width=Math.max(1080,all+2*SIDE);
        String[] names=new String[total];
        for(int i=0;i<total;i++)names[i]=home?a.people.members.get(order[i]).name:a.names[order[i]];

        if(width==1080) {
            int[] at=new int[total],ink=new int[total];
            for(int i=0;i<total;i++){at[i]=(1080-all)/2+step*i+size/2;ink[i]=a.color(names[i]);}
            place(this,new Glow(a,at,ink),0,ROW+size/2-520,1080,1040);
        }
        today(a,this);
        middle(this,"Who\u2019s lifting?",0,800,1080,70,46,title(a),LABEL);

        HorizontalScrollView shelf=place(this,new HorizontalScrollView(a),0,ROW,1080,size+70);
        shelf.setHorizontalScrollBarEnabled(false);
        shelf.setOverScrollMode(OVER_SCROLL_NEVER);
        FrameLayout row=new FrameLayout(a);
        row.setMinimumWidth(width);
        shelf.addView(row,width,size+70);
        long shown=SystemClock.uptimeMillis()-a.introStart();
        for(int i=0;i<total;i++) {
            int index=order[i],x=(width-all)/2+step*i;
            FrameLayout one=place(row,new FrameLayout(a),x,0,size,size+70);
            middle(one,a.initials(names[i]),0,0,size,size,size*2/5,title(a),GymScreen.ink(a.color(names[i]))).setBackground(shape(a.color(names[i]),size/2));
            fit(middle(one,names[i],-20,size+20,size+40,44,30,semi(a),LABEL),size+40,30,.75f);
            Look.tap(a,one,"Start as "+names[i],40,home?()->a.enterMember(index):index==0?first:second);
            if(shown<300) {                                 // they come up once, not at every look for news
                one.setAlpha(0);one.setTranslationY(36);
                one.animate().alpha(1).translationY(0).setStartDelay(60*i).setDuration(420);
            }
        }

        int low=ROW+size+150;
        if(home) {
            small(a,Mark.PERSON,Guest.NAME,360,low,a::guest);
            small(a,Mark.ADD,"Add Profile",560,low,a::addProfile);
            middle(this,"Home Gym",390,1806,300,64,24,semi(a),SECOND);
            View logo=place(this,new View(a),390,1796,300,84);
            logo.setContentDescription("Home Gym settings");
            logo.setOnLongClickListener(v->{a.householdSettings();return true;});
            retry=middle(this,"",80,1740,920,56,22,medium(a),WARN);
            Look.tap(a,retry,"Household settings",28,a::householdSettings);
            people=people(a.people);
            state(a);
        } else {
            small(a,Mark.PERSON,"Edit Profiles",460,low,manage);
            button(a,this,"Use My Server",320,low+230,440,80,RAISED,a::connect);
        }
        notice=notice(a,this,home?low+200:low+340);
        Look.round(a,this,Mark.MOON,944,1788,96,"Dim screen",sleep);
    }

    /** The day and the time, as large as a clock on the wall. */
    static void today(GymScreen a,FrameLayout p) {
        clock(p,semi(a),36,0xffd1d1d6,0,190,50,"EEEE, MMMM d","EEEE, MMMM d").setLetterSpacing(-.011f);
        clock(p,heavy(a),230,LABEL,0,244,250,"h:mm","H:mm").setLetterSpacing(-.02f);
    }
    private static TextClock clock(FrameLayout p,Typeface face,int px,int ink,int x,int y,int h,String half,String whole) {
        TextClock t=place(p,new TextClock(p.getContext()),x,y,1080,h);
        t.setFormat12Hour(half);t.setFormat24Hour(whole);
        t.setGravity(Gravity.CENTER);
        t.setIncludeFontPadding(false);
        t.setTextSize(TypedValue.COMPLEX_UNIT_PX,px);
        t.setTypeface(face);
        t.setTextColor(ink);
        return t;
    }
    private void small(MainActivity a,Mark mark,String name,int x,int y,Runnable click) {
        FrameLayout one=place(this,new FrameLayout(a),x,y,160,160);
        FrameLayout circle=box(one,32,0,96,96,0x24ffffff,48);
        place(circle,new Art(a,mark,LABEL,1.25f),0,0,96,96);
        middle(one,name,-10,108,180,34,22,medium(a),SECOND);
        Look.tap(a,one,name,32,click);
    }

    /** True if this page needs no change for these people but its last line. */
    boolean shows(MainActivity a,Household h){return !people.isEmpty() && a.household() && h!=null && people.equals(people(h));}
    private static String people(Household h) {
        StringBuilder b=new StringBuilder();
        for(Household.Member m:h.members)b.append(m.profileId).append('/').append(m.uid).append('/').append(m.name).append('/').append(m.color).append('\n');
        return b.toString();
    }
    void state(MainActivity a) {
        notice(a,notice);
        if(retry==null)return;
        retry.setText(a.connectionLabel());
        retry.setVisibility(a.people.offline?VISIBLE:GONE);
    }

    /** Why there is no weight yet, or no more than 5 lb again, and what comes next. Also for the page a new trainer begins with, the one without a server. */
    static TextView notice(MainActivity a,FrameLayout page,int y) {
        TextView t=lines(page,"",130,y,820,5,25,medium(a),WARN);
        t.setGravity(Gravity.CENTER_HORIZONTAL);
        notice(a,t);
        return t;
    }
    private static void notice(MainActivity a,TextView t) {
        if(t==null)return;                                  // state() is first called before the page has it
        String s=Commissioning.notice(a);
        if(s.isEmpty() && a.household() && !(s=WeightLimit.again(a)).isEmpty())s+=" Hold Home Gym below to choose it.";
        t.setText(s);
        t.setVisibility(s.isEmpty()?GONE:VISIBLE);
    }

    /** A soft light in the colour of each person behind them. Drawn once: nothing on this page moves on its own. */
    private static final class Glow extends View {
        private final Paint p=new Paint(Paint.DITHER_FLAG);
        private final RadialGradient[] light;
        Glow(MainActivity a,int[] at,int[] ink) {
            super(a);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            light=new RadialGradient[at.length];
            for(int i=0;i<at.length;i++) {
                int c=ink[i]&0x00ffffff;
                light[i]=new RadialGradient(at[i],520,520,new int[]{c|0x52000000,c|0x24000000,c|0x0a000000,c},new float[]{0,.4f,.72f,1},Shader.TileMode.CLAMP);
            }
        }
        @Override protected void onDraw(Canvas c) {
            for(RadialGradient g:light){p.setShader(g);c.drawRect(0,0,getWidth(),getHeight(),p);}
        }
    }
}
