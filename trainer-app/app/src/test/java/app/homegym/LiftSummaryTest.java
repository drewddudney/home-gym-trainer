package app.homegym;

import static org.junit.Assert.*;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.List;
import java.util.TimeZone;

import app.homegym.Model.Record;

/** The words and sums on the summary, in "Your Activity" and on Home. */
public class LiftSummaryTest {
    @Test public void everyWeekWithWorkCanBeSeenAndTheBestOneFillsTheChart() {
        assertEquals(0,Dashboard.reach(0,0,176),0);
        assertEquals(0,Dashboard.reach(0,200,176),0);
        assertEquals(176,Dashboard.reach(200,200,176),0);
        assertEquals(88,Dashboard.reach(100,200,176),0);
        assertEquals(12,Dashboard.reach(1,200,176),0);
    }

    private static final TimeZone ZONE=TimeZone.getDefault();
    static Calendar at(int year,int month,int day,int hour,int minute) {
        Calendar c=Calendar.getInstance(ZONE);
        c.clear();c.set(year,month-1,day,hour,minute,0);
        return c;
    }
    static JSONObject workout(String id,String name,Calendar when,int seconds,long volume,long work,long tension) throws Exception {
        return new JSONObject().put("id",id).put("userId","u").put("name",name).put("workoutId","w-"+name).put("completed",true)
                .put("UTCTimestamp",LiftPayload.utc(when.getTimeInMillis())).put("duration",seconds)
                .put("totalVolume",volume).put("totalWork",work).put("timeUnderTension",tension);
    }
    static Record row(JSONObject s) throws Exception {return PiHistory.row("u","A",s);}
    static JSONObject set(Object... kv) throws Exception {
        JSONObject o=new JSONObject();
        for(int i=0;i<kv.length;i+=2)o.put((String)kv[i],kv[i+1]);
        return o;
    }

    @Test public void aSetSaysItsWeightRepsAndModes() throws Exception {
        JSONObject on=set("offMachine",false),off=set("offMachine",true);
        JSONObject s=set("weight",45,"repCount",7,"repGoal",8,"eccWeight",9,"chainsWeight",0,"flexWeight",12.6,"spotterMode","SPOTTER","spottedWeight",-3.7,
                "prs",new JSONArray().put("Strength").put("BlockVolume"));
        assertEquals("45 lbs",LiftSummary.cell(on,s));
        assertEquals("7/8",LiftSummary.reps(on,s));
        assertEquals(Arrays.asList("STRENGTH PR","VOLUME PR","ECCENTRIC +9","FLEX +13","SPOTTER -4"),LiftSummary.chips(s));
        assertEquals("the spotter was on but never helped",Collections.emptyList(),LiftSummary.chips(set("spotterMode","SPOTTER","spottedWeight",0)));
        JSONObject drop=set("weight",30,"repCount",21,"repGoal",10,"dropSet",true,"warmUp",false);
        assertEquals("21 reps",LiftSummary.reps(on,drop));assertEquals(Collections.singletonList("DROP SET"),LiftSummary.chips(drop));
        JSONObject timed=set("weight",20,"repCount",9,"repGoal",0,"durationGoal",30,"duration",30);
        assertEquals("20 lbs",LiftSummary.cell(on,timed));assertEquals("9 reps",LiftSummary.reps(on,timed));
        JSONObject floor=set("durationGoal",30,"duration",28,"repCount",0);
        assertEquals("0:28",LiftSummary.cell(off,floor));assertEquals("",LiftSummary.reps(off,floor));
        assertEquals("Skipped",LiftSummary.cell(off,set("durationGoal",30,"duration",0)));
    }

    @Test public void numbersRead() {
        assertEquals("5:50",LiftSummary.span(350));assertEquals("1:47:31",LiftSummary.span(6451));assertEquals("0:07",LiftSummary.span(7));
        assertEquals("940 J",LiftSummary.joules(940));assertEquals("22.6 kJ",LiftSummary.joules(22640));assertEquals("115 kJ",LiftSummary.joules(114900));
        assertEquals("1 lb",LiftSummary.pounds(1));assertEquals("13,920 lbs",LiftSummary.pounds(13920));
    }

    @Test public void simulatedWeightIsAlwaysSaidAndRealWeightNever() {
        for(LiftStore.Status s:LiftStore.Status.values()) {
            assertTrue(s.name(),LiftSummary.line(s,true).startsWith("Simulated weight"));
            assertFalse(s.name(),LiftSummary.line(s,false).toLowerCase().contains("simul"));
        }
    }

    @Test public void onlyCuesThatWereOnTheScreenAreCounted() throws Exception {
        JSONObject shown=set("feedback","Slow down","rep",3,"shownInSetSummary",true),quiet=set("feedback","Pull further","rep",4,"shownInSetSummary",false),old=set("feedback","Stand tall","rep",5);
        assertEquals(Arrays.asList(shown,old),LiftSummary.cuesOf(set("triggeredFeedback",new JSONArray().put(shown).put(quiet).put(old).put(set("rep",6,"shownInSetSummary",true)))));
        assertTrue(LiftSummary.cuesOf(set("repCount",8)).isEmpty());
    }
    @Test public void caloriesOnlyWhenThereAreSome() throws Exception {
        assertEquals(-1,LiftSummary.calories(new JSONObject()));
        assertEquals(-1,LiftSummary.calories(new JSONObject().put("calories",new JSONArray())));
        assertEquals(42,LiftSummary.calories(new JSONObject().put("calories",new JSONArray().put(LiftPayload.calories(41.6)))));
    }

    @Test public void skippedSamplesKeepTheElapsedGapInTheChart() throws Exception {
        JSONObject summary=new JSONObject(),heart=new JSONObject();
        JSONArray values=new JSONArray();
        summary.put("workoutHeartRate",heart.put("workoutHeartRateValues",values));
        values.put(set("timestamp","2015-03-01T00:00:00Z","heartRate",90));
        values.put(set("timestamp","bad","heartRate",95));
        assertNull(LiftSummary.beats(summary));
        values.put(set("timestamp","2015-03-01T00:01:01Z","heartRate",101));
        float[][] beats=LiftSummary.beats(summary);
        assertEquals(2,beats.length);
        assertArrayEquals(new float[]{61000,101},beats[1],0);
    }

    @Test public void theChartAddsUpADayAndStopsAfterEight() throws Exception {
        Calendar now=at(2015,12,22,18,0);
        JSONObject one=workout("a","Now",now,600,1000,5000,200);
        List<Record> all=Arrays.asList(row(one),row(workout("b","Morning",at(2015,12,22,7,0),300,500,100,20)),
                row(workout("c","Before",at(2015,12,15,23,59),60,70,8,9)),row(workout("d","Too old",at(2015,12,14,23,0),60,70,8,9)),
                row(workout("e","Later",at(2015,12,23,1,0),60,70,8,9)));
        List<LiftSummary.Day> days=LiftSummary.days(all,one,"a",now.getTimeInMillis());
        assertEquals(2,days.size());
        assertArrayEquals(new long[]{1500,5100,220,900},days.get(0).sum);
        assertArrayEquals(new long[]{70,8,9,60},days.get(1).sum);
    }

    @Test public void activityIsGroupedByWeekWithItsPounds() throws Exception {
        Calendar now=at(2015,12,22,18,0);                       // a Tuesday
        List<Record> rows=Arrays.asList(row(workout("a","Push",at(2015,12,22,7,32),350,1288,0,0)),row(workout("b","Pull",at(2015,12,21,0,5),60,12,0,0)),
                row(workout("c","Legs",at(2015,12,20,23,50),60,79696,0,0)),row(workout("d","Old",at(2015,12,3,17,6),60,5,0,0)),row(workout("e","Older",at(2014,12,31,17,6),60,7,0,0)));
        List<ActivityPage.Line> l=ActivityPage.lines(rows,new ActivityPage.Words() {
            public int owner(Record r){return 0;}
            public String more(Record r){return "";}
            public void open(Record r){}
        },now);
        List<String> said=new ArrayList<>();
        for(ActivityPage.Line x:l)said.add(x.record==null?x.title+"="+x.pounds:x.title+"@"+x.when);
        assertEquals(Arrays.asList("This Week=1300","Push@Tue at 07:32 AM","Pull@Mon at 12:05 AM","Dec 14 - 20=79696","Legs@Sun at 11:50 PM",
                "Nov 30 - Dec 6=5","Old@Dec 3 at 05:06 PM","Dec 29 - Jan 4=7","Older@Dec 31, 2014 at 05:06 PM"),said);
    }

    /** A workout that has not reached the home server: totals, power, trends and bests as they will be afterwards. */
    @Test public void homeCountsAWorkoutBeforeTheServerDoes() throws Exception {
        Calendar now=at(2015,12,22,18,0);
        JSONObject sets=new JSONObject().put("movementId","press").put("offMachine",false).put("sets",new JSONArray()
                .put(set("weight",90,"warmUp",true)).put(set("weight",61,"warmUp",false)).put(set("weight",58,"warmUp",false)));
        JSONObject fresh=workout("new","Push",now,600,1000,6000,200).put("movementSets",new JSONArray().put(sets));
        Record old=row(workout("old","Pull",at(2015,12,21,8,0),300,500,1000,50));
        JSONObject dash=new JSONObject("{summary:{totalWorkouts:1,totalVolume:500,avgWeekVolume12:42,activeDays30:1},"
                +"trend:[{start:'2015-12-21',volume:500,power:20}],lifts:[{movementId:press,name:Press,best:60,series:[50,60]},{movementId:row,name:Row,best:40,series:[40]}],"
                +"bests:{count:7,items:[{movementId:row,name:Row,before:30,after:40},{movementId:press,name:Press,before:55,after:60}]}}");
        DashboardStats s=new DashboardStats(Arrays.asList(row(fresh),old),"A",now,dash,true,Collections.singletonList(fresh));
        assertEquals(2,s.workouts);assertEquals(1500,s.total);assertEquals(1500,s.weeks[25]);assertEquals(28,s.watts[25]);
        assertEquals(Arrays.asList(50,60,61),s.recent.get(0).samples);assertEquals(61,s.recent.get(0).best);
        assertEquals(Collections.singletonList(40),s.recent.get(1).samples);
        assertEquals("Row",s.records.get(0).name);assertEquals(61,s.records.get(1).best);assertEquals(7,s.bestCount);
        DashboardStats known=new DashboardStats(Collections.singletonList(old),"A",now,dash,false);
        assertEquals(20,known.watts[25]);assertEquals(Arrays.asList(50,60),known.recent.get(0).samples);
    }
}
