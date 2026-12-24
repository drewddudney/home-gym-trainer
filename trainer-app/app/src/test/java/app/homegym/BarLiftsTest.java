package app.homegym;

import static org.junit.Assert.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

/** Home says the whole bar, before a workout is sent and afterwards, whatever kind of row the home server has. */
public class BarLiftsTest {
    private static final String BAR="bar";
    private static final Map<String,Boolean> BARS=Collections.singletonMap(BAR,false);
    private final Calendar now=Calendar.getInstance();
    { now.set(2015,Calendar.DECEMBER,22,18,0,0); }

    private JSONObject set(double weight,int whole,int daysAgo) throws Exception {
        Calendar at=(Calendar)now.clone();
        at.add(Calendar.DATE,-daysAgo);
        return new JSONObject().put("weight",weight).put("repCount",10).put("oneRepMax",Math.round(whole/RepCounter.curve(10)))
                .put("beginTime",LiftPayload.utc(at.getTimeInMillis()));
    }
    /** A workout with one group; cloud = the row has the whole bar, else pounds per arm, half a pound up. */
    private JSONObject lifted(boolean cloud,int daysAgo,int... whole) throws Exception {
        JSONArray sets=new JSONArray();
        for(int lb:whole)sets.put(set(cloud?lb:(lb+1)/2,lb,daysAgo));
        return new JSONObject().put("movementSets",new JSONArray().put(new JSONObject().put("movementId",BAR).put("movementName","Barbell Row").put("sets",sets)));
    }
    /** As LiftStore keeps it: both numbers. */
    private JSONObject here(int daysAgo,int whole) throws Exception {
        JSONObject w=lifted(false,daysAgo,whole);
        w.getJSONArray("movementSets").getJSONObject(0).getJSONArray("sets").getJSONObject(0).put("barWeight",whole);
        return w;
    }
    /** What the server answers for these workouts: the same rule on its own numbers. */
    private static JSONObject dashboard(int count,int[] series,Object... bests) throws Exception {
        JSONArray items=new JSONArray();
        for(int i=0;i<bests.length;i+=3)items.put(new JSONObject().put("movementId",bests[i]).put("name","M "+bests[i]).put("before",bests[i+1]).put("after",bests[i+2]));
        return new JSONObject().put("lifts",new JSONArray().put(new JSONObject().put("movementId",BAR).put("name","Barbell Row").put("series",new JSONArray(series))
                .put("best",Arrays.stream(series).max().getAsInt()))).put("bests",new JSONObject().put("count",count).put("items",items));
    }
    private DashboardStats home(JSONObject dash,JSONObject points,JSONObject... unsent) throws Exception {
        dash.put(BarLifts.KEY,new JSONObject().put(BAR,points==null?JSONObject.NULL:points));
        return new DashboardStats(new ArrayList<Model.Record>(),"A",now,dash,true,Arrays.asList(unsent));
    }
    private static String shown(DashboardStats s) {
        StringBuilder b=new StringBuilder();
        for(DashboardStats.Lift l:s.recent)b.append(l.samples).append(' ').append(l.best);
        for(DashboardStats.Lift l:s.records)b.append(" | ").append(l.movementId).append(' ').append(l.previous).append(' ').append(l.best);
        return b+" of "+s.bestCount;
    }

    @Test public void theNumberStaysWhenTheWorkoutIsSent() throws Exception {
        JSONArray before=new JSONArray().put(lifted(true,100,90,100)).put(lifted(false,30,99)),after=new JSONArray(before.toString()).put(lifted(false,0,111));
        String waiting=shown(home(dashboard(0,new int[]{100,50}),BarLifts.points(before,BARS),here(0,111)));
        assertEquals("[100, 99, 111] 111 | bar 100 111 of 1",waiting);
        assertEquals(waiting,shown(home(dashboard(0,new int[]{100,50,56}),BarLifts.points(after,BARS))));
    }
    @Test public void aBestOfTheServerThatIsNoneIsTakenBack() throws Exception {
        // All rows are its own, the old ones from the cloud: 40 lb as "40", then 38 lb as "19": nothing. Then the other way round.
        JSONArray rows=new JSONArray().put(lifted(false,100,60)).put(lifted(false,5,70));
        assertEquals("[60, 70] 70 | bar 60 70 | x 10 12 of 7",shown(home(dashboard(7,new int[]{30,35},"x",10,12,BAR,30,35),BarLifts.points(rows,BARS))));
        rows=new JSONArray().put(lifted(true,100,80)).put(lifted(false,5,70));
        assertEquals("[80, 70] 80 | x 10 12 of 6",shown(home(dashboard(6,new int[]{80,35},"x",10,12),BarLifts.points(rows,BARS))));
    }
    @Test public void nothingRatherThanHalf() throws Exception {
        assertEquals(" of 0",shown(home(dashboard(1,new int[]{100,50},BAR,40,50),null)));
        assertEquals(" of 0",shown(home(dashboard(1,new int[]{100,50},BAR,40,50),null,here(0,111))));
        JSONObject dumb=lifted(false,1,80);                  // a row that does not say how heavy the whole bar was: that workout has no point
        dumb.getJSONArray("movementSets").getJSONObject(0).getJSONArray("sets").getJSONObject(0).remove("oneRepMax");
        assertEquals("[100] 100 of 0",shown(home(dashboard(0,new int[]{100,40}),BarLifts.points(new JSONArray().put(lifted(true,90,100)).put(dumb),BARS))));
    }
    @Test public void onlyTheHeaviestWorkingSetOfADayCounts() throws Exception {
        JSONObject w=lifted(false,3,60,80,70);
        w.getJSONArray("movementSets").getJSONObject(0).getJSONArray("sets").put(set(100,200,3).put("warmUp",true));
        JSONArray p=BarLifts.points(new JSONArray().put(w),BARS).getJSONArray("points");
        assertEquals(1,p.length());
        assertEquals(DashboardStats.day(now)-3,p.getJSONArray(0).getLong(0));
        assertEquals("40 80",p.getJSONArray(0).getInt(1)+" "+p.getJSONArray(0).getInt(2));
    }
    @Test public void aTrendKeepsTwentyPoints() throws Exception {
        JSONArray rows=new JSONArray();
        for(int i=25;i>0;i--)rows.put(lifted(i%2==0,i,100-i));
        DashboardStats s=home(dashboard(0,new int[]{1,2}),BarLifts.points(rows,BARS),here(0,60));
        List<Integer> twenty=s.recent.get(0).samples;
        assertEquals(20,twenty.size());assertEquals(81,(int)twenty.get(0));assertEquals(60,(int)twenty.get(19));assertEquals(99,s.recent.get(0).best);
    }
}
