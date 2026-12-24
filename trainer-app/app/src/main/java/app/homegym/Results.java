package app.homegym;

import android.widget.FrameLayout;
import android.widget.ScrollView;

import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Locale;

import app.homegym.Model.Entry;
import app.homegym.Model.Record;

import static app.homegym.GymScreen.*;

/** A workout logged by hand or practiced, on one page as LiftSummary: its numbers, the movements with their sets, the target area. */
final class Results extends FrameLayout {
    private final MainActivity a;
    private Record record;
    private boolean explaining;
    private final Runnable done;
    private final NumberFormat number=NumberFormat.getIntegerInstance(Locale.US);
    private int owner;
    private final LinkedHashMap<String,ArrayList<Entry>> groups=new LinkedHashMap<>();
    private int planIndex=-1;

    static Results create(MainActivity a, Record r, Runnable done) {
        return new Results(a,r,done);
    }

    private Results(MainActivity host,Record data,Runnable finish) {
        super(host);
        a=host;
        record=data;
        int preferred=data.roster!=null && a.primary!=null?HistoryProjection.owner(a.primary,data):0;
        owner=HistoryProjection.resultOwner(data,preferred);
        done=finish;
        setBackgroundColor(Look.GROUND);
        loadPlan(data);
        render();
    }

    private void loadPlan(Record data) {
        planIndex=-1;
        for (int i=0; i<a.PLANS.length; i++) {
            if (a.household() ? !data.plan.id.isEmpty() && a.PLANS[i].id.equals(data.plan.id) : a.PLANS[i].name.equals(data.plan.name)) {
                planIndex=i;
                break;
            }
        }
    }

    void showDetails(Record detailed) {
        if(record.recording || !record.id.equals(detailed.id))return;
        record=detailed;
        loadPlan(detailed);
        // Let the user finish reading an open info sheet.
        if(!explaining)render();
    }

    private void render() {
        removeAllViews();
        // A circuit can revisit a movement many times, each as
        // a distinct one-set row. Preserve set order and side-specific names.
        groups.clear();
        for(Entry e:record.entries) {
            if(e.owner!=owner)continue;
            Model.Move move=record.plan.moves[e.move];
            String key=move.movementId+":"+(move.target==0?"time:":"reps:")+move.name;
            ArrayList<Entry> sets=groups.get(key);
            if(sets==null){sets=new ArrayList<>();groups.put(key,sets);}
            sets.add(e);
        }
        boolean paired=record.owners.length>1 && HistoryProjection.participated(record,0)
                && HistoryProjection.participated(record,1);
        ScrollView scroll=place(this,new ScrollView(a),0,0,1080,1920);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(OVER_SCROLL_NEVER);
        FrameLayout page=new FrameLayout(a);
        scroll.addView(page,new ScrollView.LayoutParams(1080,LayoutParams.WRAP_CONTENT));
        int y=head(page,paired);
        y=numbers(page,y)+76;
        y=movements(page,y);
        y=muscles(page,y);
        Look.space(page,y,160);
        Look.fade(this,0,record.recording?170:80,true,Look.GROUND);
        Look.fade(this,1730,190,false,Look.GROUND);
        Look.button(a,this,"Done",290,1800,500,88,a.accent(),done);
        if (planIndex>=0 && (record.roster==null
                || (a.primary!=null && owner==HistoryProjection.owner(a.primary,record)))) bookmark(record.recording?this:page);
    }

    private void bookmark(FrameLayout on) {
        LiftSummary.bookmark(a,on,a.bookmarked(planIndex),()->{
            a.bookmark(planIndex,!a.bookmarked(planIndex));
            bookmark(on);
        });
    }

    private int head(FrameLayout p,boolean paired) {
        int y=record.recording?168:74;                          // above it stands whether it was sent
        Look.words(p,"Great job, "+record.owners[owner],Look.SIDE,y,900,34,25,Look.semi(a),Look.SECOND);
        y=LiftSummary.title(a,p,record.plan.name,y+38,record.recording?Look.WIDE:900);
        Look.words(p,LiftSummary.day(record.startedMs),Look.SIDE,y+8,Look.WIDE,34,24,Look.medium(a),Look.SECOND);
        y+=42;
        if(!paired)return y+38;
        long total=0;
        for (int i=0;i<record.owners.length;i++) total+=record.volume(i);
        LiftSummary.people(a,p,record.owners,owner,y+28,total,i->{owner=i;render();});
        return y+28+64+44;
    }

    /** Only what is known: a workout logged by hand has no work and no time under tension. */
    private int numbers(FrameLayout p,int y) {
        long seconds=HistoryProjection.elapsed(record);
        int pounds=record.volume(owner),reps=0,sets=0;
        for(ArrayList<Entry> group:groups.values())for(Entry e:group) {
            sets++;
            if(record.plan.moves[e.move].target>0)reps+=e.reps;
        }
        LiftSummary.Figures f=new LiftSummary.Figures(a,p,y,4);
        metric(f,"Volume","Volume",number.format(pounds),"lb",
                record.totalVolume>=0?"Total volume recorded in workout history.":record.recording?
                        "Your logged weight times your reps for each weighted set. Timed and off-machine sets add no weight.":
                        "Simulated weight times the reps logged in each weighted set.");
        metric(f,"Duration","Time",String.format(Locale.US,"%d:%02d",seconds/60,seconds%60),"","How long the workout ran.");
        if(reps>0)metric(f,"Reps","Reps",number.format(reps),"","Every repetition of the workout, warm-ups too.");
        if(sets>0)metric(f,"Sets","Sets",number.format(sets),"","The sets you finished.");
        if(record.work>=0)metric(f,"Work","Work",number.format(record.work),"J","Work is the energy used to move resistance over a distance, measured in joules.");
        if(record.tension>=0)metric(f,"Time Under Tension","Time under tension",String.format(Locale.US,"%d:%02d",record.tension/60,record.tension%60),"",
                "Time under tension counts time spent moving or holding a load. Rest time is excluded.");
        if(record.calories>=0)metric(f,"Calories Burned","Calories",number.format(record.calories),"Cal",
                "The estimated calories burned during this workout, as saved in your history.");
        return f.bottom();
    }

    private void metric(LiftSummary.Figures f,String title,String name,String value,String unit,String info) {
        Look.tap(a,f.add(value,unit,name),title+" "+value+" "+unit+". More information",28,()->explain(title,info));
    }

    private void explain(String title,String info) {
        explaining=true;
        Record shown=record;
        for(int i=0;i<getChildCount();i++)
            getChildAt(i).setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        Runnable previous=a.back;
        FrameLayout[] sheet=new FrameLayout[1];
        Runnable close=()->{
            removeView(sheet[0]);
            explaining=false;
            for(int i=0;i<getChildCount();i++)
                getChildAt(i).setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_AUTO);
            a.back=previous;
            if(record!=shown)render();
        };
        a.back=close;
        sheet[0]=Look.ask(a,this,title,info,new String[0],i->{},close);
    }

    private int movements(FrameLayout p,int y) {
        Look.heading(a,p,"Movements",y,null);
        y+=66;
        if(groups.isEmpty()) {
            Look.words(p,"No set details available",Look.SIDE,y,Look.WIDE,40,24,Look.medium(a),Look.SECOND);
            return y+54+76;
        }
        for (ArrayList<Entry> sets : groups.values()) {
            Look.fit(Look.words(p,record.plan.moves[sets.get(0).move].name,Look.SIDE,y+8,Look.WIDE,44,28,Look.title(a),WHITE),Look.WIDE,28,.8f);
            y+=60;
            int ordinal=0;
            for (Entry e : sets) {
                Model.Move move=record.plan.moves[e.move];
                Look.line(p,Look.SIDE,y,Look.WIDE);
                Look.words(p,"Set "+(++ordinal),Look.SIDE,y,160,68,24,Look.medium(a),Look.SECOND);
                boolean timed=e.goalSeconds>0 && e.reps==0
                        || e.goalSeconds<0 && move.target==0 && move.seconds>0;
                boolean repsOnly=record.totalVolume<0 && move.unweighted;
                int elapsed=HistoryProjection.duration(record,e);
                int goal=e.goalSeconds>0?e.goalSeconds:move.timedGoal();
                String details=timed?(elapsed>=0?(elapsed==goal?elapsed+" sec":elapsed+" of "+goal+" sec"):goal+" sec goal"):
                        (e.weight>0 && !repsOnly?pounds(e.weight)+" × ":"")+e.reps+(e.reps==1?" rep":" reps");
                Look.words(p,details,220,y,500,68,25,Look.semi(a),WHITE);
                if(e.volume>=0 && !timed && !repsOnly)Look.right(p,pounds(e.volume),740,y,300,68,24,Look.medium(a),Look.SECOND);
                y+=68;
                if(e.peakW>=0) {
                    Look.words(p,String.format(Locale.US,"Practice · %.1f W estimated peak · %.1f in travel",e.peakW,e.peakRomIn),
                            220,y-12,820,32,21,Look.medium(a),Look.SECOND);
                    y+=32;
                }
            }
            y+=36;
        }
        return y+40;
    }

    private String pounds(int value) { return number.format(value)+" lb"; }

    private int muscles(FrameLayout p,int y) {
        String area=planIndex>=0?a.area(planIndex):record.plan.targetArea;
        if (area==null || area.isEmpty())return y;
        Look.heading(a,p,"Muscles",y,null);
        String focus=Library.focusName(area);
        DetailsArt figure=place(p,new DetailsArt(a,DetailsArt.Symbol.MUSCLES,focus.contains("Lower")),160,y+190,202,218);
        figure.focus(focus);
        figure.setScaleX(2);
        figure.setScaleY(2);
        Look.words(p,focus,540,y+260,500,60,44,Look.heavy(a),WHITE);
        Look.words(p,"Target area",540,y+322,500,34,24,Look.medium(a),Look.SECOND);
        return y+520+40;
    }
}
