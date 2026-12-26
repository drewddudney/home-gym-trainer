package app.homegym;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ScrollView;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import app.homegym.Model.Record;

import static app.homegym.GymScreen.*;

/** A finished workout on one page to scroll: its numbers, new bests, heart rate, muscles, every movement with its sets, and the days
 *  before it. The same page after the last set and from the history. It only reads summaries in the server's form (LiftHistory), first
 *  from this trainer, so it opens without a connection and never waits for an upload. */
final class LiftSummary extends FrameLayout {
    private static final long DAY=86400000L;
    private static final ExecutorService work=Executors.newSingleThreadExecutor(r->new Thread(r,"summary"));
    private static final String TAG="LiftSummary";

    /** One lifter of this page. */
    private static final class Who {
        String uid,name,activity;
        int color;
        JSONObject summary;
        LiftHistory.Done done;                                 // null = known from the home server only
        List<Record> history=Collections.emptyList();
        int[] worked,ready;
        Burn burn;
    }
    private final MainActivity a;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final boolean fresh;                               // straight after the workout
    private final Runnable close;
    private final List<Who> all=new ArrayList<>();
    private final long opened=android.os.SystemClock.elapsedRealtime();
    private int who,metric,body=1;                             // body 0 = how ready the muscles are, 1 = what this workout did
    private Runnable leave;                                    // closes the set page
    private TextView status;
    private ScrollView scroll;
    private boolean shut;

    private LiftSummary(MainActivity a,boolean fresh,Runnable close) {
        super(a);
        this.a=a;this.fresh=fresh;this.close=close;
        setBackgroundColor(Look.GROUND);
        setTag(TAG);
        setClickable(true);                                    // nothing below may be hit through the page
    }

    // ---------------------------------------------------------------- opening

    /** After the last set. Saving goes on behind it. close also comes when nobody finished a set. */
    static LiftSummary finished(MainActivity a,FrameLayout parent,Workout w,Runnable close) {
        LiftSummary s=place(parent,new LiftSummary(a,true,close),0,0,1080,1920);
        List<Who> people=new ArrayList<>();
        for(int i=0;i<w.uids.length;i++) {
            Who one=new Who();
            one.uid=w.uids[i];one.name=w.names[i];one.activity=w.activityIds[i];one.color=a.colorOf(one.uid,one.name,i);
            people.add(one);
        }
        s.render();
        s.load(people,null);
        return s;
    }
    /** A row of "Your Activity". */
    static LiftSummary saved(MainActivity a,FrameLayout parent,Household.Member member,Record row,Runnable close) {
        LiftSummary s=place(parent,new LiftSummary(a,false,close),0,0,1080,1920);
        Who one=new Who();
        one.uid=member.uid;one.name=member.name;one.activity=LiftHistory.activity(row);one.color=a.color(member.name);
        LiftHistory.Done d=LiftHistory.known(one.activity);
        if(d!=null)one.summary=d.summary;
        else one.summary=outline(row);
        one.done=d;
        s.all.add(one);
        s.render();
        List<Who> people=new ArrayList<>();
        people.add(one);
        s.load(people,member);
        return s;
    }

    /** Everything slow: the summaries, the history for the chart, the muscles. member = ask the home server for the sets if they are not here. */
    private void load(List<Who> people,Household.Member member) {
        Context app=a.getApplicationContext();
        for(Who one:people)for(Household.Member m:a.people==null?Collections.<Household.Member>emptyList():a.people.members)
            if(m.uid.equals(one.uid))one.history=new ArrayList<>(m.records);
        loadWhenSaved(app,people,member);
    }
    private void loadWhenSaved(Context app,List<Who> people,Household.Member member) {
        work.execute(()->{
            // An empty read while the last write is waiting is not an empty workout.
            if(fresh && !people.isEmpty() && LiftStore.waitingForDisk(people.get(0).activity)) {
                main.postDelayed(()->{if(!shut)loadWhenSaved(app,people,member);},1000);
                return;
            }
            List<Who> found=new ArrayList<>();
            for(Who one:people)try {
                Who now=read(app,one);
                if(now!=null)found.add(now);
                // With a partner the history opens on the page of both.
                if(!fresh && now!=null && now.done!=null)for(int i=0;i<now.done.lifters().length();i++) {
                    JSONObject o=now.done.lifters().getJSONObject(i);
                    if(o.getString("id").equals(one.activity))continue;
                    Who mate=new Who();
                    mate.uid=o.getString("uid");mate.name=o.getString("name");mate.activity=o.getString("id");mate.history=Collections.emptyList();
                    mate=read(app,mate);
                    if(mate!=null)found.add(mate);
                }
            } catch(Exception unreadable){Log.w(TAG,"read",unreadable);}
            main.post(()->arrived(found));
            // The rows of the history have the sets but not the heart rate; only the workout itself says whether there is one.
            if(member!=null && (found.isEmpty() || !detailed(found.get(0).summary) || !found.get(0).summary.has("workoutHeartRate")))fetch(people.get(0),member);
        });
    }
    private Who read(Context app,Who one) throws Exception {
        Who now=new Who();
        now.uid=one.uid;now.name=one.name;now.activity=one.activity;now.color=one.color;now.history=one.history;
        List<LiftHistory.Done> here=LiftStore.done(app,one.uid,one.activity);
        if(!here.isEmpty()) {
            now.done=here.get(0);now.summary=now.done.summary;
            LiftHistory.learn(now.done);
        } else {
            LiftHistory.open(app);
            JSONObject kept=LiftHistory.kept(one.activity,one.uid);
            if(kept!=null)LiftHistory.bars(kept,Recipes.bars(app));
            now.summary=kept!=null?kept:one.summary;
        }
        if(now.summary==null)return null;
        muscles(app,now);
        return now;
    }
    /** The set list of an older workout is asked for when it is opened, once. */
    private void fetch(Who one,Household.Member member) {
        try {
            JSONObject[] got=new JSONObject[1];
            try(PiClient c=new PiClient(member.profileId,member.name)) {
                if(!member.uid.equals(c.uid))return;
                got[0]=(JSONObject)c.get("/v6/api/formatted/users/"+c.uid+"/workout-summaries/"+PiClient.identifier(one.activity));
            }
            if(!one.activity.equals(got[0].optString("id")) || !one.uid.equals(got[0].optString("userId")))return;
            LiftHistory.keep(got[0]);
            LiftHistory.bars(got[0],Recipes.bars(a.getApplicationContext()));
            Who now=new Who();
            now.uid=one.uid;now.name=one.name;now.activity=one.activity;now.color=one.color;now.history=one.history;now.summary=got[0];
            muscles(a.getApplicationContext(),now);
            main.post(()->arrived(Collections.singletonList(now)));
        } catch(Exception offline) {
            Log.w(TAG,"sets "+offline.getClass().getSimpleName());
            main.post(()->{if(status!=null && !shut && !(!all.isEmpty() && detailed(all.get(0).summary)))status.setText("The sets are on your home server. It does not answer now");});
        }
    }
    private void arrived(List<Who> found) {
        if(shut)return;
        if(found.isEmpty()){if(fresh)leave();return;}
        for(int i=0;i<found.size();i++)if(found.get(i).color==0)found.get(i).color=a.colorOf(found.get(i).uid,found.get(i).name,i);
        if(fresh)for(Who w:found)if(w.done!=null)a.saved(w.uid,LiftHistory.record(w.done,w.name));      // Home and history have it from now on
        all.clear();all.addAll(found);
        who=Math.min(who,all.size()-1);
        if(leave==null)render();
        Log.i(TAG,"shown after "+(android.os.SystemClock.elapsedRealtime()-opened)+" ms");
        main.removeCallbacks(watch);
        watch.run();
    }
    /** Worked muscles of this workout; readiness from everything known of the last four days, this workout included. */
    private static void muscles(Context app,Who one) {
        Muscles m=Muscles.here(app);
        m.learn(Recipes.movements(app));
        one.worked=m.worked(one.summary);
        one.burn=Burn.of(one.summary,Burn.body(app.getSharedPreferences("setup",Context.MODE_PRIVATE),one.uid),one.done!=null);
        long now=System.currentTimeMillis();
        List<Muscles.Past> past=new ArrayList<>();
        long began=0;
        for(Record r:one.history)if(now-r.startedMs<Muscles.WINDOW_MS && !LiftHistory.activity(r).equals(one.activity)) {
            LiftHistory.Done d=LiftHistory.known(LiftHistory.activity(r));
            JSONObject s=d!=null?d.summary:LiftHistory.kept(LiftHistory.activity(r),one.uid);
            if(s!=null)past.add(new Muscles.Past(r.startedMs,m.load(s)));
        }
        try {began=PiHistory.row(one.uid,one.name,one.summary).startedMs;}catch(Exception unreadable){/* it does not count then */}
        if(began>0)past.add(new Muscles.Past(began,m.load(one.summary)));
        one.ready=Muscles.ready(past,now);
    }
    static boolean detailed(JSONObject s){return s!=null && s.optJSONArray("movementSets")!=null;}
    /** What a history row knows without its sets, until they are here. */
    private static JSONObject outline(Record r) {
        try {
            JSONObject o=new JSONObject().put("id",LiftHistory.activity(r)).put("name",r.plan.name).put("workoutId",r.plan.id)
                    .put("UTCTimestamp",LiftPayload.utc(r.startedMs)).put("duration",(r.finishedMs-r.startedMs)/1000).put("totalVolume",r.volume(0));
            if(r.work>=0)o.put("totalWork",r.work);
            if(r.tension>=0)o.put("timeUnderTension",r.tension);
            if(r.calories>=0)o.put("calories",new JSONArray().put(new JSONObject().put("algorithm",LiftPayload.CALORIES).put("caloriesBurned",r.calories)));
            return o;
        } catch(org.json.JSONException impossible){throw new IllegalStateException(impossible);}
    }

    private void leave(){shut=true;main.removeCallbacksAndMessages(null);close.run();}
    /** Closes what lies on this page, the set page or an explanation. */
    private void back() {
        Runnable now=leave;leave=null;
        if(now!=null)now.run();
    }
    /** The back key for a page in this stage. False when there is none. */
    static boolean back(FrameLayout stage) {
        LiftSummary page=stage.findViewWithTag(TAG);
        if(page==null)return false;
        if(page.leave!=null)page.back();
        else page.leave();
        return true;
    }
    @Override protected void onDetachedFromWindow(){super.onDetachedFromWindow();shut=true;main.removeCallbacksAndMessages(null);}

    // ---------------------------------------------------------------- the frame

    private final Runnable watch=new Runnable(){@Override public void run() {
        if(shut || all.isEmpty())return;
        Who one=all.get(who);
        if(one.done==null)return;
        work.execute(()->{
            LiftStore.Status s=LiftStore.status(a.getApplicationContext(),one.activity);
            main.post(()->{
                if(shut)return;
                one.done.status=s;
                tell();
                if(s!=LiftStore.Status.SENT)main.postDelayed(this,1000);else StrengthPage.sent(LiftSummary.this);
            });
        });
    }};
    private void tell() {
        if(status==null || all.isEmpty())return;
        Who one=all.get(who);
        long began=began(one);
        String when=began<=0?"":fresh?day(began):times(one,began);
        status.setText(Look.dots(when,one.done==null?"":Look.dots(Guest.is(one.uid)?Guest.KEPT:line(one.done.status,one.done.simulated))));
    }
    /** "Tuesday, December 8", of another year with it. */
    static String day(long ms) {
        Calendar then=Calendar.getInstance(),now=Calendar.getInstance();
        then.setTimeInMillis(ms);
        return new SimpleDateFormat(then.get(Calendar.YEAR)==now.get(Calendar.YEAR)?"EEEE, MMMM d":"MMMM d, yyyy",Locale.US).format(new Date(ms));
    }
    /** "1:49 – 3:09 PM" */
    private static String times(Who w,long began) {
        SimpleDateFormat half=new SimpleDateFormat("a",Locale.US),whole=new SimpleDateFormat("h:mm a",Locale.US);
        Date from=new Date(began);
        long end=0;
        try {end=Records.time(w.summary.optString("endTime"));}catch(RuntimeException none){/* then only the start is said */}
        if(end<=began || end-began>DAY/2)return whole.format(from);
        Date to=new Date(end);
        return (half.format(from).equals(half.format(to))?new SimpleDateFormat("h:mm",Locale.US):whole).format(from)+" – "+whole.format(to);
    }
    static String line(LiftStore.Status s,boolean simulated) {
        String t=s==LiftStore.Status.SENT?(simulated?"Sent":"In your history"):s==LiftStore.Status.REFUSED?"Kept here, not accepted"
                :s==LiftStore.Status.SAVED_HERE?"Saved on this trainer":"Saving";
        return simulated?"Simulated weight  •  "+t:t;
    }
    private static long began(Who w) {
        if(w.done!=null)return w.done.beganWallMs;
        try {return PiHistory.row(w.uid,w.name,w.summary).startedMs;}
        catch(Exception noTime){return 0;}
    }

    private void render() {
        int top=scroll==null?0:scroll.getScrollY();
        removeAllViews();
        status=null;scroll=null;
        if(all.isEmpty()) {                                    // for the blink until the disk has answered
            Look.middle(this,"Saving your workout",0,880,1080,80,34,Look.medium(a),Look.SECOND);
            done();
            a.clock(this);
            return;
        }
        Who one=all.get(who);
        scroll=place(this,new ScrollView(a),0,0,1080,1920);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(OVER_SCROLL_NEVER);
        FrameLayout p=new FrameLayout(a);
        scroll.addView(p,new ScrollView.LayoutParams(1080,LayoutParams.WRAP_CONTENT));
        int y=head(p,one);
        y=numbers(p,one,y)+GAP;
        y=bests(p,one,y);
        y=heart(p,one,y);
        y=muscles(p,one,y);
        y=movements(p,one,y);
        y=week(p,one,y);
        Look.space(p,y,fresh?170:110);
        if(top>0)stay(scroll,top);
        Look.fade(this,0,fresh?80:170,true,Look.GROUND);
        Look.fade(this,1730,190,false,Look.GROUND);
        if(fresh)done();
        else Look.round(a,this,Look.Mark.BACK,Look.SIDE,74,64,"Done",this::leave);
        bookmark(fresh?p:this,one.summary.optString("workoutId"));
        a.clock(this);
    }
    private static final int GAP=76;                           // between two parts of the page
    private void done(){Look.button(a,this,"Done",290,1800,500,88,a.accent(),this::leave);}
    /** The page is built anew where it was, before anybody sees its beginning. */
    static void stay(ScrollView scroll,int top) {
        scroll.addOnLayoutChangeListener(new OnLayoutChangeListener() {
            @Override public void onLayoutChange(View v,int l,int t,int r,int b,int ol,int ot,int or,int ob) {
                v.removeOnLayoutChangeListener(this);
                v.scrollTo(0,top);
            }
        });
    }

    private int head(FrameLayout p,Who one) {
        JSONObject s=one.summary;
        int y=fresh?74:168;
        Look.words(p,fresh?"Great job, "+one.name:day(began(one)),Look.SIDE,y,fresh?900:Look.WIDE,34,25,Look.semi(a),Look.SECOND);
        y=title(a,p,s.optString("name","Workout"),y+38,fresh?900:Look.WIDE);
        status=Look.words(p,"",Look.SIDE,y+8,Look.WIDE,34,24,Look.medium(a),one.done!=null && one.done.simulated?Look.WARN:Look.SECOND);
        tell();
        y+=42;
        if(all.size()<2)return y+38;
        String[] names=new String[all.size()];
        long total=0;
        for(int i=0;i<names.length;i++){names[i]=all.get(i).name;total+=all.get(i).summary.optLong("totalVolume");}
        people(a,p,names,who,y+28,total,i->{who=i;render();main.removeCallbacks(watch);watch.run();});
        return y+28+64+44;
    }
    /** The name of the workout, on two lines when it is long. Returns where it ends. */
    static int title(GymScreen a,FrameLayout p,String name,int y,int w) {
        TextView t=Look.lines(p,name,Look.SIDE,y,w,2,60,Look.heavy(a),Look.LABEL);
        t.setLineSpacing(2,1);
        if(Look.wide(t)>w)t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,Math.max(36,Math.min(50,50*w*1.8f/Look.wide(t))));
        return y+Look.tall(t);
    }
    /** Whose numbers these are, and what both lifted. */
    static void people(GymScreen a,FrameLayout p,String[] names,int on,int y,long total,Look.Pick pick) {
        FrameLayout bar=Look.segments(a,p,names,on,Look.SIDE,y,230*names.length,64,i->{if(i!=on)pick.at(i);});
        for(int i=0;i<names.length;i++)bar.getChildAt(i).setContentDescription(names[i]+" results");
        if(total>0)Look.right(p,number(total)+" lb together",540,y,500,64,24,Look.medium(a),Look.SECOND);
    }
    private void bookmark(FrameLayout on,String workout) {
        if(!a.household() || a.guestHere() || workout.isEmpty())return;
        for(int i=0;i<a.PLANS.length;i++)if(a.PLANS[i].id.equals(workout)) {
            int plan=i;
            bookmark(a,on,a.bookmarked(plan),()->{a.bookmark(plan,!a.bookmarked(plan));bookmark(on,workout);});
            return;
        }
    }
    static void bookmark(GymScreen a,FrameLayout page,boolean saved,Runnable turn) {
        View old=page.findViewWithTag("bookmark");
        if(old!=null)page.removeView(old);
        Look.round(a,page,saved?Look.Mark.SAVED:Look.Mark.SAVE,976,74,64,saved?"Remove bookmark":"Bookmark workout",turn).setTag("bookmark");
    }

    // ---------------------------------------------------------------- the numbers

    /** The numbers of a page: the first few large in two columns, the rest smaller in three. */
    static final class Figures {
        private final GymScreen a;
        private final FrameLayout p;
        private final int top,large;
        private int n;
        Figures(GymScreen a,FrameLayout p,int top,int large){this.a=a;this.p=p;this.top=top;this.large=large;}
        private int small(){return top+140*((large+1)/2)+24;}
        /** An empty place for the next number. */
        FrameLayout next() {
            int i=n++,k=i-large;
            if(k==0)Look.line(p,Look.SIDE,small()-14,Look.WIDE);
            return k<0?place(p,new FrameLayout(a),Look.SIDE-16+510*(i%2),top+140*(i/2),490,136)
                    :place(p,new FrameLayout(a),Look.SIDE-16+340*(k%3),small()+112*(k/3),336,108);
        }
        FrameLayout add(String value,String unit,String name) {
            FrameLayout cell=next();
            fill(a,cell,value,unit,name);
            return cell;
        }
        /** The number, its unit in small grey letters beside it and what it counts below. Returns where the unit ends. */
        static int fill(GymScreen a,FrameLayout cell,String value,String unit,String name) {
            boolean big=cell.getLayoutParams().height>120;
            int px=big?72:42,of=big?28:22,high=big?84:50,wide=cell.getLayoutParams().width-20,y=big?6:8;
            TextView v=Look.words(cell,value,16,y,wide,high,px,Look.heavy(a),Look.LABEL);
            v.setLetterSpacing(0);                             // the commas need the room
            Look.fit(v,wide-(unit.isEmpty()?0:of*unit.length()*2/3+8),px,.6f);
            int x=16+Look.wide(v);
            if(!unit.isEmpty()) {
                TextView u=Look.words(cell,unit,x+8,y+Math.round(.36f*(v.getTextSize()-of)),160,high,of,Look.medium(a),Look.SECOND);
                x+=8+Look.wide(u);
            }
            Look.words(cell,name,16,y+high,wide,big?32:30,big?24:21,Look.medium(a),Look.SECOND);
            return x;
        }
        int bottom(){return n<=large?top+140*((n+1)/2):small()+112*((n-large+2)/3);}
    }
    private int numbers(FrameLayout p,Who w,int y) {
        JSONObject s=w.summary;
        Figures f=new Figures(a,p,y,4);
        long volume=s.optLong("totalVolume"),beat=0;
        JSONObject heart=s.optJSONObject("workoutHeartRate");
        if(heart!=null)beat=heart.optInt("avgHeartRate");
        if(volume>0)volume(f,volume);
        metric(f,"Duration","Time",span(s.optLong("duration")),"","","How long the workout ran. Pauses are left out.");
        if(w.burn!=null)metric(f,"Calories Burned",w.burn.estimated?"Calories, estimated":"Calories",number(w.burn.kcal),"Cal","Cal",w.burn.words);
        if(s.optLong("totalReps")>0)metric(f,"Reps","Reps",number(s.optLong("totalReps")),"","","Every repetition of the workout, warm-ups too.");
        if(beat>0)metric(f,"Average Heart Rate","Average heart rate",number(beat),"bpm","bpm","Measured by your watch during the workout.");
        if(s.optLong("totalWork")>0){String[] j=joules(s.optLong("totalWork")).split(" ");metric(f,"Work","Work",j[0],j[1],j[1],"Work is the energy used to move resistance over a distance.");}
        if(s.optLong("timeUnderTension")>0)metric(f,"Time Under Tension","Time under tension",span(s.optLong("timeUnderTension")),"","","Time spent moving or holding a load. Rest is left out.");
        if(goals(s) && !s.isNull("repGoalPercentage"))metric(f,"Movement Target","Movement target",s.optInt("repGoalPercentage")+"%","","","How much of the planned repetitions and seconds you did.");
        if(detailed(s))metric(f,"Coaching Cues","Coaching cues",number(cues(s).size()),"","","Tips you got during your sets. Open a set to read them.");
        if(volume<=0)volume(f,volume);
        if(w.burn==null && w.uid!=null && Burn.body(a.prefs,w.uid)==null)metric(f,"Calories Burned","Calories","—","","",Burn.blank(a.prefs,w.uid));
        StrengthPage.result(a,f,w.uid,w.activity,w.color,member->{
            StrengthPage page=place(this,new StrengthPage(a,member,this::back),0,0,1080,1920);
            leave=()->removeView(page);
        });
        return f.bottom();
    }
    private void volume(Figures f,long lb){metric(f,"Volume","Volume",number(lb),"lb",lb==1?"lb":"lbs","The weight you moved, added up over every repetition.");}
    private void metric(Figures f,String title,String name,String value,String unit,String said,String info) {
        Look.tap(a,f.add(value,unit,name),title+" "+value+" "+said+". More information",28,()->{
            FrameLayout ask=Look.ask(a,this,title,info,new String[0],i->{},this::back);
            leave=()->removeView(ask);
        });
    }

    // ---------------------------------------------------------------- new bests

    /** One row for a movement, however many of its sets were better than ever. */
    private int bests(FrameLayout p,Who w,int y) {
        List<JSONObject[]> best=records(w.summary);
        if(best.isEmpty())return y;
        Look.heading(a,p,best.size()==1?"New Best":"New Bests",y,null);
        y+=64;
        for(int i=0,rows=0;i<best.size();rows++) {
            JSONObject group=best.get(i)[0],most=best.get(i)[1];
            List<String> sets=new ArrayList<>(),kinds=new ArrayList<>();
            for(;i<best.size() && best.get(i)[0]==group;i++) {
                JSONObject set=best.get(i)[1];
                sets.add(best.get(i)[2].optString("n"));
                JSONArray prs=set.optJSONArray("prs");
                for(int k=0;k<prs.length();k++) {
                    String kind=pr(prs.optString(k)).replace(" PR","").toLowerCase(Locale.US);
                    if(!kinds.contains(kind))kinds.add(kind);
                }
                if(set.optInt("weight")>most.optInt("weight"))most=set;
            }
            if(rows>0)Look.line(p,Look.SIDE,y,Look.WIDE);
            TextView lb=Look.right(p,"",740,y,300,92,34,Look.heavy(a),Look.LABEL);
            lb.setText(unit(lb(cell(group,most))));
            int room=Look.WIDE-Look.wide(lb)-30;
            Look.words(p,group.optString("movementName"),Look.SIDE,y+14,room,36,27,Look.semi(a),Look.LABEL);
            Look.words(p,(sets.size()==1?"Set ":"Sets ")+and(sets)+" · best "+and(kinds),Look.SIDE,y+50,room,30,21,Look.medium(a),Look.SECOND);
            y+=92;
        }
        return y+GAP-10;
    }
    /** "a", "a and b", "a, b and c" */
    static String and(List<String> all) {
        int n=all.size();
        return n<2?TextUtils.join("",all):TextUtils.join(", ",all.subList(0,n-1))+" and "+all.get(n-1);
    }

    // ---------------------------------------------------------------- the days before

    private static final String[] METRICS={"Volume","Work","Time Under Tension","Duration"},SHORT={"Volume","Work","Tension","Time"};
    /** One day with at least one workout. */
    static final class Day {
        long day;
        long[] sum=new long[4];
    }
    /** The workout's day and the seven before it, newest first. */
    static List<Day> days(List<Record> history,JSONObject one,String activity,long began) {
        TreeMap<Long,Day> found=new TreeMap<>(Collections.reverseOrder());
        Calendar c=Calendar.getInstance();
        c.setTimeInMillis(began);
        long last=DashboardStats.day(c);
        add(found,last,new long[]{one.optLong("totalVolume"),one.optLong("totalWork"),one.optLong("timeUnderTension"),one.optLong("duration")});
        for(Record r:history) {
            if(LiftHistory.activity(r).equals(activity))continue;
            c.setTimeInMillis(r.startedMs);
            long day=DashboardStats.day(c);
            if(day<=last && day>last-8)add(found,day,new long[]{Math.max(0,r.volume(0)),Math.max(0,r.work),Math.max(0,r.tension),(r.finishedMs-r.startedMs)/1000});
        }
        return new ArrayList<>(found.values());
    }
    private static void add(TreeMap<Long,Day> to,long day,long[] v) {
        Day d=to.get(day);
        if(d==null){to.put(day,d=new Day());d.day=day;}
        for(int i=0;i<4;i++)d.sum[i]+=v[i];
    }
    static String amount(int metric,long v) {
        return metric==0?number(v)+(v==1?" lb":" lbs"):metric==1?joules(v):span(v);
    }

    private int week(FrameLayout p,Who w,int y) {
        Look.heading(a,p,"Last 8 Days",y,null);
        List<Day> days=days(w.history,w.summary,w.activity,began(w));
        FrameLayout box=place(p,new FrameLayout(a),0,y,1080,410);
        week(box,days,w.color);
        return y+410;
    }
    private void week(FrameLayout box,List<Day> days,int color) {
        box.removeAllViews();
        FrameLayout bar=Look.segments(a,box,SHORT,metric,500,0,540,56,i->{if(metric!=i){metric=i;week(box,days,color);}});
        for(int i=0;i<METRICS.length;i++)bar.getChildAt(i).setContentDescription(METRICS[i]+" chart");
        place(box,new Bars(a,days,metric,color),Look.SIDE,80,Look.WIDE,330).setContentDescription(spoken(days));
    }
    /** A bar for each of the eight days, the one of this workout at the right in the full colour. */
    private static final class Bars extends View {
        private static final String[] WEEK={"Sun","Mon","Tue","Wed","Thu","Fri","Sat"};
        private final GymScreen a;
        private final List<Day> days;
        private final int metric,color;
        private final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        Bars(GymScreen a,List<Day> days,int metric,int color){super(a);this.a=a;this.days=days;this.metric=metric;this.color=color;}
        @Override protected void onDraw(Canvas c) {
            float step=getWidth()/8f,base=276;
            long most=1,last=days.get(0).day;
            for(Day d:days)most=Math.max(most,d.sum[metric]);
            p.setTextAlign(Paint.Align.CENTER);
            Calendar cal=Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC"));
            for(int i=0;i<8;i++) {
                long day=last-7+i;
                Day d=null;
                for(Day one:days)if(one.day==day)d=one;
                boolean now=i==7;
                float x=step*i+step/2,top=base-Dashboard.reach(d==null?0:d.sum[metric],most,220);
                if(top==base){p.setColor(Look.RAISED);c.drawRoundRect(x-32,base-6,x+32,base,3,3,p);}
                else {
                    p.setColor(now?color:Dashboard.blend(Look.GROUND,color,.45f));
                    c.drawRoundRect(x-32,top,x+32,base,12,12,p);
                    p.setColor(now?Look.LABEL:Look.SECOND);p.setTypeface(now?Look.semi(a):Look.medium(a));p.setTextSize(20);
                    c.drawText(metric==0?number(d.sum[0]):amount(metric,d.sum[metric]),x,top-13,p);
                }
                cal.setTimeInMillis(day*DAY);
                p.setColor(now?Look.LABEL:Look.THIRD);p.setTypeface(now?Look.semi(a):Look.medium(a));p.setTextSize(20);
                c.drawText(WEEK[cal.get(Calendar.DAY_OF_WEEK)-1],x,base+38,p);
            }
        }
    }
    private String spoken(List<Day> days) {
        StringBuilder b=new StringBuilder(METRICS[metric]);
        SimpleDateFormat f=new SimpleDateFormat("EEEE",Locale.US);
        f.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
        for(Day d:days)b.append(", ").append(f.format(new Date(d.day*DAY))).append(' ').append(amount(metric,d.sum[metric]));
        return b.toString();
    }

    // ---------------------------------------------------------------- movements

    private int movements(FrameLayout p,Who w,int y) {
        JSONArray groups=w.summary.optJSONArray("movementSets");
        int sets=0;
        for(int i=0;groups!=null && i<groups.length();i++)sets+=groups.optJSONObject(i).optJSONArray("sets").length();
        Look.heading(a,p,"Movements",y,null);
        if(sets==0) {
            Look.words(p,groups==null?"Loading the sets":"No sets were saved for this workout",Look.SIDE,y+66,Look.WIDE,40,24,Look.medium(a),Look.SECOND);
            return y+120+GAP;
        }
        Look.right(p,sets+(sets==1?" set":" sets"),640,y,400,52,22,Look.medium(a),Look.SECOND);
        y+=76;
        for(int i=0;i<groups.length();) {
            int block=groups.optJSONObject(i).optInt("blockNumber"),end=i;
            long pounds=0,work=0;
            for(;end<groups.length() && groups.optJSONObject(end).optInt("blockNumber")==block;end++) {
                pounds+=groups.optJSONObject(end).optLong("totalVolume");work+=groups.optJSONObject(end).optLong("totalWork");
            }
            Look.words(p,"Block "+block,Look.SIDE,y,400,44,28,Look.title(a),Look.LABEL);
            if(end-i>1)Look.right(p,sum(pounds,work),440,y,600,44,22,Look.medium(a),Look.SECOND);      // of one movement it stands beside its name
            y+=50;
            for(int first=i;i<end;i++)y=movement(p,w,groups.optJSONObject(i),y,i>first);
            y+=36;
        }
        return y+GAP-36;
    }
    private static String sum(long pounds,long work){return Look.dots(pounds>0?lb(pounds(pounds)):"",work>0?joules(work):"");}
    private static final int COLUMN=175,ROW=5;
    /** Its picture and name as on the page of the workout, and below them every set: weight, reps and what else was on. */
    private int movement(FrameLayout p,Who w,JSONObject g,int y,boolean line) {
        String name=g.optString("movementName");
        if(line)Look.line(p,166,y,874);
        FrameLayout frame=Look.box(p,Look.SIDE,y+16,104,92,Look.FILL,18);
        frame.setClipToOutline(true);
        JSONObject all=a.household()?a.dashboard.optJSONObject("movementPicker"):null,row=all==null?null:all.optJSONObject(g.optString("movementId"));
        View cover=place(frame,PiMedia.cover(a,new Model.Move(name,1,1,0,g.optString("movementId"),row==null?"":row.optString("asset"))),0,4,104,84);
        cover.setBackgroundColor(Look.FILL);
        if(cover instanceof android.widget.ImageView)((android.widget.ImageView)cover).setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        Look.fit(Look.words(p,name,166,y+18,874,38,27,Look.semi(a),Look.LABEL),874,27,.8f);
        String sum=g.optBoolean("offMachine")?"Off the machine":sum(g.optLong("totalVolume"),g.optLong("totalWork"));
        if(!sum.isEmpty())Look.words(p,sum,166,y+56,874,30,21,Look.medium(a),Look.SECOND);
        y+=sum.isEmpty()?66:100;
        JSONArray sets=g.optJSONArray("sets");
        for(int k=0;k<sets.length();k+=ROW) {
            int most=0;
            for(int i=k;i<Math.min(k+ROW,sets.length());i++)most=Math.max(most,set(p,w,g,sets.optJSONObject(i),i,166+COLUMN*(i-k),y));
            y+=most;
        }
        return y+10;
    }
    /** One set. Returns how high it is. */
    private int set(FrameLayout p,Who w,JSONObject g,JSONObject set,int k,int x,int y) {
        FrameLayout cell=place(p,new FrameLayout(a),x-12,y,COLUMN,0);
        String reps=reps(g,set);
        Look.words(cell,lb(cell(g,set)),12,6,COLUMN-14,36,26,Look.semi(a),0xffe5e5ea);
        int at=42;
        if(!reps.isEmpty()){Look.words(cell,reps,12,at,COLUMN-14,28,21,Look.medium(a),Look.SECOND);at+=30;}
        for(String c:chips(set)) {
            boolean best=c.endsWith("PR");
            Look.words(cell,calm(c),12,at,COLUMN-14,26,20,best?Look.semi(a):Look.medium(a),best?w.color:Look.SECOND);
            at+=26;
        }
        cell.getLayoutParams().height=at+=8;
        if(set.optJSONArray("associatedSetActivityIds")!=null)
            Look.tap(a,cell,g.optString("movementName")+" set "+(k+1)+", "+cell(g,set)+", "+reps+" "+TextUtils.join(", ",chips(set)),18,()->set(w,g,k));
        return at+6;
    }
    /** "STRENGTH PR", "WARM-UP", "SPOTTER -4" as they stand on the page: "Best strength", "Warm-up", "Spotter −4". */
    static String calm(String chip) {
        String s=chip.endsWith(" PR")?"Best "+chip.substring(0,chip.length()-3).toLowerCase(Locale.US)
                :chip.substring(0,1)+chip.substring(1).toLowerCase(Locale.US);
        return s.replace(" -"," −");
    }
    /** "17,811 lb" with its unit small and grey. */
    static CharSequence unit(String words) {
        android.text.SpannableString s=new android.text.SpannableString(words);
        int at=words.lastIndexOf(' ');
        if(at>0 && Character.isDigit(words.charAt(0))) {
            s.setSpan(new android.text.style.RelativeSizeSpan(.72f),at,words.length(),0);
            s.setSpan(new android.text.style.ForegroundColorSpan(Look.SECOND),at,words.length(),0);
        }
        return s;
    }
    static String lb(String words){return words.endsWith(" lbs")?words.substring(0,words.length()-1):words;}

    // ---- words for one set, also for the history of the server

    /** Weight, or the time for a set without repetitions. */
    static String cell(JSONObject group,JSONObject set) {
        if(group.optBoolean("offMachine") && set.optInt("offMachineModifiedRepCount")>0)return pounds(set.optInt("offMachineModifiedWeight"));
        if(set.optInt("durationGoal")>0 && set.optInt("repCount")==0 || group.optBoolean("offMachine"))
            return set.optInt("duration")>0?span(set.optInt("duration")):"Skipped";
        if(Springs.level(set)>0)return "Level "+Springs.level(set);
        if(range(set)!=null)return range(set)+" lbs";
        return pounds(set.optInt("barWeight",set.optInt("weight")));     // a bar as the dial said it; the server knows whole pounds per arm
    }
    /** "30–45" when the weight was changed within the set, else null. */
    static String range(JSONObject set) {
        JSONArray lb=set.optJSONArray("weightRange");
        return lb==null || lb.length()!=2 || lb.optLong(0)==lb.optLong(1)?null:number(lb.optLong(0))+"–"+number(lb.optLong(1));
    }
    static String reps(JSONObject group,JSONObject set) {
        int n=set.optInt("repCount"),goal=set.optInt("repGoal");
        if(group.optBoolean("offMachine")){n=set.optInt("offMachineModifiedRepCount");return n==0?"":goal>0?n+"/"+goal:n+(n==1?" rep":" reps");}
        if(set.optInt("durationGoal")>0)return n==0?"":n+(n==1?" rep":" reps");
        return set.optBoolean("dropSet") || goal<=0?n+(n==1?" rep":" reps"):n+"/"+goal;
    }
    static List<String> chips(JSONObject set) {
        List<String> out=new ArrayList<>();
        JSONArray prs=set.optJSONArray("prs");
        for(int i=0;prs!=null && i<prs.length();i++)out.add(pr(prs.optString(i)));
        if(set.optBoolean("warmUp"))out.add("WARM-UP");
        if(set.optBoolean("dropSet"))out.add("DROP SET");
        int arms=set.optInt("barWeight")>1.5*set.optInt("weight")?2:1;    // what is added goes with the number of the set
        if(Springs.level(set)==0)plus(out,"ECCENTRIC",arms*set.optDouble("eccWeight",0));      // for a spring this field is its limit
        plus(out,"CHAINS",arms*set.optDouble("chainsWeight",0));plus(out,"FLEX",arms*set.optDouble("flexWeight",0));
        long help=Math.round(Math.abs(arms*set.optDouble("spottedWeight",0)));
        String mode=set.optString("spotterMode");
        if(help>0 && ("SPOTTER".equals(mode) || "BURNOUT".equals(mode)))out.add(mode+" -"+help);
        return out;
    }
    private static void plus(List<String> to,String name,double lb){if(Math.round(lb)>0)to.add(name+" +"+Math.round(lb));}
    static String pr(String kind){return "Strength".equals(kind)?"STRENGTH PR":"Power".equals(kind)?"POWER PR":"VOLUME PR";}
    /** {movement, set, {n: which set}} for every set with a record. */
    static List<JSONObject[]> records(JSONObject s) {
        List<JSONObject[]> all=new ArrayList<>();
        JSONArray groups=s.optJSONArray("movementSets");
        for(int i=0;groups!=null && i<groups.length();i++) {
            JSONArray sets=groups.optJSONObject(i).optJSONArray("sets");
            for(int k=0;k<sets.length();k++) {
                JSONArray prs=sets.optJSONObject(k).optJSONArray("prs");
                if(prs!=null && prs.length()>0)try {all.add(new JSONObject[]{groups.optJSONObject(i),sets.optJSONObject(k),new JSONObject().put("n",k+1)});}
                catch(org.json.JSONException impossible){throw new IllegalStateException(impossible);}
            }
        }
        return all;
    }
    static List<JSONObject> cues(JSONObject s) {
        List<JSONObject> all=new ArrayList<>();
        JSONArray groups=s.optJSONArray("movementSets");
        for(int i=0;groups!=null && i<groups.length();i++) {
            JSONArray sets=groups.optJSONObject(i).optJSONArray("sets");
            for(int k=0;k<sets.length();k++)all.addAll(cuesOf(sets.optJSONObject(k)));
        }
        return all;
    }
    /** Only those that were on the screen: every cue that came true is saved. */
    static List<JSONObject> cuesOf(JSONObject set) {
        List<JSONObject> all=new ArrayList<>();
        JSONArray said=set.optJSONArray("triggeredFeedback");
        for(int j=0;said!=null && j<said.length();j++) {
            JSONObject cue=said.optJSONObject(j);
            if(cue!=null && cue.optBoolean("shownInSetSummary",true) && !cue.optString("feedback").isEmpty())all.add(cue);
        }
        return all;
    }
    private static boolean goals(JSONObject s) {
        JSONArray groups=s.optJSONArray("movementSets");
        for(int i=0;groups!=null && i<groups.length();i++) {
            JSONArray sets=groups.optJSONObject(i).optJSONArray("sets");
            for(int k=0;k<sets.length();k++)if(sets.optJSONObject(k).optInt("repGoal")>0 || sets.optJSONObject(k).optInt("durationGoal")>0)return true;
        }
        return false;
    }
    /** -1 = nobody measured or estimated any. */
    static long calories(JSONObject s) {
        JSONArray all=s.optJSONArray("calories");
        for(int i=0;all!=null && i<all.length();i++) {
            JSONObject c=all.optJSONObject(i);
            if(c!=null && (all.length()==1 || LiftPayload.ours(c.optString("algorithm"))) && c.optDouble("caloriesBurned",-1)>=0)return LiftHistory.round(c.optDouble("caloriesBurned"));
        }
        return -1;
    }
    static String joules(long v){return v<1000?v+" J":String.format(Locale.US,v<99950?"%.1f kJ":"%.0f kJ",v/1000.);}
    /** 0:50, 5:50, 1:47:31. */
    static String span(long s) {
        return s<3600?String.format(Locale.US,"%d:%02d",s/60,s%60):String.format(Locale.US,"%d:%02d:%02d",s/3600,s/60%60,s%60);
    }
    static String number(long v){return String.format(Locale.US,"%,d",v);}
    static String pounds(long v){return number(v)+(v==1?" lb":" lbs");}

    private void set(Who w,JSONObject group,int at) {
        LiftSetPage page=place(this,new LiftSetPage(a,w.uid,w.activity,w.summary,group,at,w.color,this::back),0,0,1080,1920);
        leave=()->removeView(page);
    }

    // ---------------------------------------------------------------- muscles

    private int muscles(FrameLayout p,Who w,int y) {
        Look.heading(a,p,"Muscles",y,null);
        if(!detailed(w.summary) || w.worked==null) {
            Look.words(p,"The sets of this workout are not here yet",Look.SIDE,y+66,Look.WIDE,40,24,Look.medium(a),Look.SECOND);
            return y+120+GAP;
        }
        muscles(place(p,new FrameLayout(a),0,y,1080,590),w);
        return y+590+GAP-40;
    }
    private static final int FRESH=0xff3dc97b,HALF=0xff8b8f92,TIRED=0xffdb353c;
    /** The body, and beside it the six muscles that worked most or are the least ready. */
    private void muscles(FrameLayout box,Who w) {
        box.removeAllViews();
        boolean ready=body==0;
        FrameLayout bar=Look.segments(a,box,new String[]{"Worked","Recovery"},ready?1:0,680,0,360,56,i->turn(box,w,1-i));
        bar.getChildAt(0).setContentDescription("Targeted muscles");
        bar.getChildAt(1).setContentDescription("Muscle readiness");
        int[] v=ready?w.ready:w.worked;
        int[] colors=new int[Muscles.GROUPS.length];
        List<Integer> order=new ArrayList<>();
        StringBuilder spoken=new StringBuilder(ready?"Muscle readiness":"Targeted muscles");
        for(int g=0;g<colors.length;g++) {
            colors[g]=!ready?shade(v[g]):state(v[g]);
            if(!ready && v[g]==0)continue;
            order.add(g);
            spoken.append(", ").append(Muscles.GROUPS[g]).append(' ').append(v[g]).append(" percent");
        }
        BodyArt art=place(box,new BodyArt(a,colors),Look.SIDE-20,92,440,460);
        art.setContentDescription(spoken);
        art.setOnTouchListener(new Swipe(box,w));
        Collections.sort(order,(l,r)->ready?v[l]-v[r]:v[r]-v[l]);
        if(order.isEmpty())Look.lines(box,"No muscles are known for these movements",540,280,500,2,24,Look.medium(a),Look.SECOND);
        for(int i=0;i<Math.min(6,order.size());i++) {
            int g=order.get(i),y=92+76*i;
            Look.words(box,Muscles.GROUPS[g],540,y,340,36,24,Look.medium(a),Look.LABEL);
            Look.right(box,v[g]+"%",880,y,160,36,24,Look.semi(a),Look.LABEL);
            place(box,new Look.Bar(a,v[g],100,ready?state(v[g]):w.color),540,y+44,500,8);
        }
        if(!ready)return;
        int x=540;
        x=legend(box,"Fresh",FRESH,x);x=legend(box,"Recovering",HALF,x);legend(box,"Tired",TIRED,x);
    }
    private static int state(int percent){return percent>=75?FRESH:percent>=25?HALF:TIRED;}
    private void turn(FrameLayout box,Who w,int to){if(to!=body){body=to;muscles(box,w);}}
    private int legend(FrameLayout p,String name,int color,int x) {
        Look.box(p,x,561,12,12,color,6);
        TextView t=Look.words(p,name,x+20,552,220,30,20,Look.medium(a),Look.SECOND);
        return x+20+Look.wide(t)+30;
    }
    static int shade(int percent) {
        int v=Math.round(0x45+(0xff-0x45)*Math.min(100,Math.max(0,percent))/100f);
        return 0xff000000|v<<16|v<<8|v;
    }
    private final class Swipe implements OnTouchListener {
        private final FrameLayout box;
        private final Who w;
        private float x;
        Swipe(FrameLayout box,Who w){this.box=box;this.w=w;}
        @Override public boolean onTouch(View v,android.view.MotionEvent e) {
            if(e.getAction()==android.view.MotionEvent.ACTION_DOWN)x=e.getRawX();
            if(e.getAction()==android.view.MotionEvent.ACTION_UP) {
                float way=e.getRawX()-x;
                if(Math.abs(way)>60)turn(box,w,way<0?0:1);
                else v.performClick();
            }
            return true;
        }
    }

    // ---------------------------------------------------------------- heart rate

    /** {ms, bpm}, or null when no watch was there. */
    static float[][] beats(JSONObject s) {
        JSONObject h=s.optJSONObject("workoutHeartRate");
        JSONArray v=h==null?null:h.optJSONArray("workoutHeartRateValues");
        if(v==null || v.length()<2)return null;
        long first=0;
        List<float[]> all=new ArrayList<>();
        int step=Math.max(1,v.length()/400);
        for(int i=0;i<v.length();i+=step) {
            JSONObject o=v.optJSONObject(i);
            long at=time(o==null?"":o.optString("timestamp"));
            if(at<=0)continue;
            if(first==0)first=at;
            all.add(new float[]{at-first,o.optInt("heartRate")});
        }
        return all.size()<2?null:all.toArray(new float[0][]);
    }
    private static long time(String utc) {
        try {
            SimpleDateFormat f=new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss",Locale.US);
            f.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
            return f.parse(utc).getTime();
        } catch(java.text.ParseException bad){return 0;}
    }
    private int heart(FrameLayout p,Who w,int y) {
        float[][] beats=beats(w.summary);
        if(beats==null)return y;
        JSONObject h=w.summary.optJSONObject("workoutHeartRate");
        Look.heading(a,p,"Heart Rate",y,null);
        TextView n=Look.words(p,Integer.toString(h.optInt("avgHeartRate")),Look.SIDE,y+58,300,72,60,Look.heavy(a),Look.LABEL);
        n.setLetterSpacing(0);
        Look.words(p,"bpm average",Look.SIDE+Look.wide(n)+10,y+71,300,72,24,Look.medium(a),Look.SECOND);
        Look.right(p,h.optInt("minHeartRate")+" to "+h.optInt("maxHeartRate"),740,y+71,300,72,24,Look.medium(a),Look.SECOND);
        place(p,new Pulse(a,beats,w.color),Look.SIDE,y+150,Look.WIDE,310).setContentDescription("Heart rate between "+h.optInt("minHeartRate")+" and "
                +h.optInt("maxHeartRate")+" beats per minute");
        return y+460+GAP-10;
    }
    private static final class Pulse extends View {
        private final GymScreen a;
        private final float[][] beats;
        private final int color;
        private final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        Pulse(GymScreen a,float[][] beats,int color) {
            super(a);this.a=a;this.beats=beats;this.color=color;
            setLayerType(LAYER_TYPE_SOFTWARE,null);    // a long line, new for every workout: see Shapes
        }
        private final Path line=new Path();
        private float low,high,last,topX,topY;
        private static final float RIGHT=56,HEAD=26,FOOT=40;
        @Override protected void onSizeChanged(int w,int height,int oldw,int oldh) {
            line.rewind();
            low=300;high=0;last=Math.max(1,beats[beats.length-1][0]);
            for(float[] b:beats){low=Math.min(low,b[1]);high=Math.max(high,b[1]);}
            float most=high;
            low=(float)Math.floor(low/20)*20;high=Math.max(low+20,(float)Math.ceil(high/20)*20);
            topY=-1;
            for(int i=0;i<beats.length;i++) {
                float x=3+beats[i][0]/last*(w-RIGHT-10),y=y(beats[i][1]);
                if(topY<0 && beats[i][1]==most){topX=x;topY=y;}
                // A gap of the watch stays a gap.
                if(i==0 || beats[i][0]-beats[i-1][0]>60000)line.moveTo(x,y);else line.lineTo(x,y);
            }
        }
        private float y(float beat){float h=getHeight()-FOOT;return h-(beat-low)/(high-low)*(h-HEAD);}
        @Override protected void onDraw(Canvas c) {
            float wide=getWidth()-RIGHT;
            p.setStyle(Paint.Style.FILL);p.setTypeface(Look.medium(a));p.setTextSize(20);p.setTextAlign(Paint.Align.RIGHT);
            float step=high-low>60?40:20;                      // three or four lines are enough
            for(float v=low;v<=high;v+=step) {
                p.setColor(Look.LINE);c.drawRect(0,y(v),wide,y(v)+1,p);
                p.setColor(Look.THIRD);c.drawText(Integer.toString((int)v),getWidth(),y(v)+7,p);
            }
            c.drawText(span((long)last/1000),wide,getHeight()-6,p);
            p.setTextAlign(Paint.Align.LEFT);c.drawText("0:00",0,getHeight()-6,p);
            p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(4);p.setStrokeJoin(Paint.Join.ROUND);p.setColor(color);
            c.drawPath(line,p);
            p.setStyle(Paint.Style.FILL);
            c.drawCircle(topX,topY,8,p);
        }
    }
    @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo n){super.onInitializeAccessibilityNodeInfo(n);n.setClassName("android.app.Dialog");}
}
