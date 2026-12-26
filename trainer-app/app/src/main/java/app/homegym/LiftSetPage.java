package app.homegym;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static app.homegym.GymScreen.*;

/** One set of a finished workout: power and way of every repetition, its numbers, weight modes and coaching cues. The repetitions
 *  come from this trainer, or from the home server for a set that is not here any more. */
final class LiftSetPage extends FrameLayout {
    private static final ExecutorService work=Executors.newSingleThreadExecutor(r->new Thread(r,"set page"));
    private final MainActivity a;
    private final String uid,activity;
    private final JSONObject summary,group;
    private final int color;
    private final Runnable close;
    private final Handler main=new Handler(Looper.getMainLooper());
    private int at;
    private ScrollView scroll;

    LiftSetPage(MainActivity a,String uid,String activity,JSONObject summary,JSONObject group,int at,int color,Runnable close) {
        super(a);
        this.a=a;this.uid=uid;this.activity=activity;this.summary=summary;this.group=group;this.at=at;this.color=color;this.close=close;
        setBackgroundColor(Look.GROUND);setClickable(true);
        render();
    }

    private void render() {
        int top=scroll==null?0:scroll.getScrollY();
        removeAllViews();
        JSONArray sets=group.optJSONArray("sets");
        JSONObject set=sets.optJSONObject(at);
        scroll=place(this,new ScrollView(a),0,0,1080,1920);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(OVER_SCROLL_NEVER);
        FrameLayout p=new FrameLayout(a);
        scroll.addView(p,new ScrollView.LayoutParams(1080,LayoutParams.WRAP_CONTENT));

        int y=LiftSummary.title(a,p,group.optString("movementName"),168,Look.WIDE)+8;
        y=also(p,LiftSummary.chips(set),y)+38;
        LiftSummary.Figures f=new LiftSummary.Figures(a,p,y,4);
        boolean bar=set.has("barWeight");
        int level=Springs.level(set);
        if(level>0)f.add(""+level,"","Level");
        else if(!group.optBoolean("offMachine"))f.add(LiftSummary.range(set)!=null?LiftSummary.range(set):LiftSummary.number(set.optLong(bar?"barWeight":"weight")),"lb",bar?"Weight in total":"Weight per arm");
        String reps=LiftSummary.reps(group,set);
        if(!reps.isEmpty())f.add(reps.contains("/")?reps.substring(0,reps.indexOf('/')):reps.replaceAll(" .*",""),reps.contains("/")?"of "+reps.substring(reps.indexOf('/')+1):"","Reps");
        if(set.has("volume"))f.add(LiftSummary.number(set.optLong("volume",0)),"lb","Volume");
        if(set.optLong("oneRepMax")>0)f.add(LiftSummary.number(set.optLong("oneRepMax")),"lb","One-rep max");
        if(set.optDouble("maxConPower",0)>0)f.add(LiftSummary.number(LiftHistory.round(set.optDouble("maxConPower",0)*LiftHistory.JOULE)),"W","Peak power");
        f.add(LiftSummary.span(set.optLong("duration")),"","Time under tension");
        if(set.optLong("totalWork")>0){String[] j=LiftSummary.joules(set.optLong("totalWork")).split(" ");f.add(j[0],j[1],"Work");}
        y=f.bottom()+60;

        y=cues(p,LiftSummary.cuesOf(set),y);
        int graphs=y;
        Look.space(p,y,top>0?830:110);                         // room for the graphs, so that the next set stands where this one did
        if(top>0)LiftSummary.stay(scroll,top);

        Look.fade(this,0,170,true,Look.GROUND);
        Look.round(a,this,Look.Mark.BACK,Look.SIDE,74,64,"Close set",close);
        steps(sets.length());
        a.clock(this);
        load(set,p,graphs);
    }
    /** Which set of how many, with the one before and the one after. */
    private void steps(int all) {
        FrameLayout bar=place(this,new FrameLayout(a),740,74,300,64);
        bar.setBackground(Look.glass(32));
        Look.middle(bar,"Set "+(at+1)+" of "+all,60,0,180,64,22,Look.semi(a),WHITE);
        for(int way:new int[]{-1,1}) {
            Look.Art mark=place(bar,new Look.Art(a,way<0?Look.Mark.BACK:Look.Mark.NEXT,WHITE,.85f),way<0?0:236,0,64,64);
            if(at+way<0 || at+way>=all)mark.setAlpha(.3f);
            else Look.tap(a,mark,way<0?"Previous set":"Next set",32,()->{at+=way;render();});
        }
    }
    /** Records and weight modes in one line of words. */
    private int also(FrameLayout p,List<String> chips,int y) {
        int x=Look.SIDE;
        for(int i=0;i<chips.size();i++) {
            boolean best=chips.get(i).endsWith("PR");
            TextView t=Look.words(p,LiftSummary.calm(chips.get(i)),x,y,500,36,25,best?Look.semi(a):Look.medium(a),best?color:Look.SECOND);
            int w=Look.wide(t);
            if(x>Look.SIDE && x+w>Look.SIDE+Look.WIDE){x=Look.SIDE;y+=38;((LayoutParams)t.getLayoutParams()).leftMargin=x;((LayoutParams)t.getLayoutParams()).topMargin=y;}
            x+=w;
            if(i<chips.size()-1)x+=Look.wide(Look.words(p," · ",x,y,40,36,25,Look.medium(a),Look.SECOND));
        }
        return chips.isEmpty()?y:y+36;
    }
    private int cues(FrameLayout p,List<JSONObject> cues,int y) {
        if(cues.isEmpty())return y;
        Look.heading(a,p,"Coaching Cues",y,null);
        y+=66;
        for(int i=0;i<cues.size();i++) {
            JSONObject c=cues.get(i);
            if(i>0)Look.line(p,Look.SIDE,y,Look.WIDE);
            Look.words(p,c.optInt("repNumber")>0?"Rep "+c.optInt("repNumber"):"This set",Look.SIDE,y+18,140,32,23,Look.medium(a),Look.SECOND);
            TextView t=Look.lines(p,c.optString("feedback"),190,y+18,850,3,25,Look.medium(a),WHITE);
            y+=Look.tall(t)+40;
        }
        return y+46;
    }

    /** Every repetition, or one line when there are none to draw. */
    private void graphs(FrameLayout p,int y,List<JSONArray> sides,String none) {
        for(boolean bars:new boolean[]{true,false}) {
            Look.heading(a,p,sides.isEmpty()?"Power and Range of Motion":bars?"Power":"Range of Motion",y,null);
            if(sides.isEmpty()){Look.words(p,none,Look.SIDE,y+62,Look.WIDE,40,24,Look.medium(a),Look.SECOND);return;}
            place(p,new Graph(a,color,bars,sides),Look.SIDE,y+68,Look.WIDE,bars?280:250);
            y+=68+(bars?280:250)+56;
        }
        Look.space(p,y,60);
    }

    private void load(JSONObject set,FrameLayout page,int y) {
        JSONArray ids=set.optJSONArray("associatedSetActivityIds");
        Context app=a.getApplicationContext();
        int shown=at;
        work.execute(()->{
            List<JSONArray> sides=new ArrayList<>();
            String none="";
            try {
                for(int i=0;ids!=null && i<ids.length();i++) {
                    JSONObject one=LiftStore.set(app,ids.getString(i));
                    if(one==null)one=ask(ids.getString(i));
                    if(one!=null && one.optJSONArray("reps")!=null && one.optJSONArray("reps").length()>0)sides.add(one.getJSONArray("reps"));
                }
                if(sides.isEmpty())none=set.optInt("repCount")>0?"No repetitions stored":"No repetitions in this set";
            } catch(Exception offline) {
                sides.clear();
                none=offline instanceof PiClient.HttpError?"No repetitions stored":"On your home server only";
            }
            String text=none;
            main.post(()->{if(shown==at && page.getParent()==scroll)graphs(page,y,sides,text);});
        });
    }
    private JSONObject ask(String row) throws Exception {
        Household.Member who=null;
        if(a.people!=null)for(Household.Member m:a.people.members)if(m.uid.equals(uid))who=m;
        if(who==null)return null;
        Household.Member member=who;
        JSONObject[] got=new JSONObject[1];
        HouseholdRoute.powered(()->{
            try(PiClient c=new PiClient(member.profileId,member.name)){if(member.uid.equals(c.uid))got[0]=c.readSet(activity,row);}
        });
        return got[0];
    }

    /** Bars of peak power per repetition, the best one in the full colour, or the way of the handles up and down. Two sides stand next to
     *  each other. */
    private static final class Graph extends View {
        private final GymScreen a;
        private final int color;
        private final boolean bars;
        private final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        private final List<JSONArray> sides;
        private float[] line;
        Graph(GymScreen a,int color,boolean bars,List<JSONArray> sides) {
            super(a);
            this.a=a;this.color=color;this.bars=bars;this.sides=sides;
            if(!bars)for(JSONArray s:sides) {
                int length=2+4*s.length();
                if(line==null || line.length<length)line=new float[length];
            }
            int n=0;
            double most=0;
            for(JSONArray s:sides)for(int i=0;i<s.length();i++){n++;most=Math.max(most,s.optJSONObject(i).optDouble(bars?"maxConcentricPower":"maxRom",0));}
            setContentDescription((bars?"Power output, ":"Range of motion, ")+n+" repetitions, highest "+(bars?LiftHistory.round(most*LiftHistory.JOULE)+" watts":LiftHistory.round(most)+" inches"));
        }
        @Override protected void onDraw(Canvas c) {
            float w=getWidth(),h=getHeight(),top=bars?40:16,base=h-(bars?1:16);
            p.setTypeface(Look.medium(a));p.setStyle(Paint.Style.FILL);
            int n=sides.size()-1;                              // an empty place between two sides
            double high=-1e9,low=1e9;
            for(JSONArray s:sides)for(int i=0;i<s.length();i++) {
                JSONObject r=s.optJSONObject(i);
                n++;
                if(bars){high=Math.max(high,r.optDouble("maxConcentricPower"));low=0;}
                else {high=Math.max(high,Math.max(r.optDouble("conEndPosition"),r.optDouble("eccBeginPosition")));low=Math.min(low,Math.min(r.optDouble("conBeginPosition"),r.optDouble("eccEndPosition")));}
            }
            if(high-low<1e-3)high=low+1;
            float wide=(w-90)/n,x=0,tall=base-top;                  // the words of the lines stand at the right
            p.setTextSize(20);
            if(bars) {
                float peak=base-tall*.8f,gap=Math.min(8,wide*.08f);
                boolean said=false;
                for(JSONArray s:sides) {
                    for(int i=0;i<s.length();i++,x+=wide) {
                        double v=s.optJSONObject(i).optDouble("maxConcentricPower");
                        float y=base-Math.max(4,(float)(v/high)*tall);
                        boolean best=v==high && !said;
                        p.setColor(best?color:Dashboard.blend(Look.GROUND,color,.5f));
                        c.drawRoundRect(x+gap,y,x+wide-gap,base,10,10,p);
                        if(!best)continue;
                        said=true;
                        p.setColor(Look.LABEL);p.setTypeface(Look.semi(a));p.setTextAlign(Paint.Align.CENTER);
                        c.drawText(LiftHistory.round(v*LiftHistory.JOULE)+" W",Math.max(30,x+wide/2),y-12,p);
                        p.setTypeface(Look.medium(a));
                    }
                    x+=wide;
                }
                line(c,peak,w-90,"80%");
            } else {
                line(c,top,w-90,"Top");line(c,base,w-90,"Bottom");
                p.setStrokeWidth(5);p.setColor(color);
                for(JSONArray s:sides) {
                    int at=0;
                    for(int i=0;i<s.length();i++,x+=wide) {
                        JSONObject r=s.optJSONObject(i);
                        float up=y(Math.max(r.optDouble("conEndPosition"),r.optDouble("eccBeginPosition")),low,high,base,tall);
                        if(i==0){line[at++]=x+4;line[at++]=y(r.optDouble("conBeginPosition"),low,high,base,tall);}
                        line[at++]=x+wide/2;line[at++]=up;
                        line[at++]=x+wide-4;line[at++]=y(r.optDouble("eccEndPosition"),low,high,base,tall);
                    }
                    Shapes.line(c,p,line,at);
                    x+=wide;
                }
            }
        }
        private static float y(double v,double low,double high,float base,float tall){return base-(float)((v-low)/(high-low))*tall;}
        private void line(Canvas c,float y,float w,String name) {
            p.setStyle(Paint.Style.FILL);p.setColor(bars?0x66ffffff:Look.LINE);
            c.drawRect(0,y,w,y+1,p);
            p.setColor(Look.THIRD);p.setTextAlign(Paint.Align.RIGHT);
            c.drawText(name,getWidth(),y+7,p);
        }
    }
}
