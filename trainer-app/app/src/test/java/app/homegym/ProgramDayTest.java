package app.homegym;

import static org.junit.Assert.*;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.util.HashMap;
import java.util.Map;

/** A program moves on once, for the person who is in it. And rows with reps and a clock can be opened. */
public class ProgramDayTest {
    @Rule public final TemporaryFolder tmp=new TemporaryFolder();
    @Before public void open() throws Exception {Recipes.at(tmp.newFolder());Recipes.put(detail());}
    @Before @After public void close(){Recipes.at(null);Records.forget();}
    private static JSONObject detail() throws Exception {return LiftPlanTest.detail(LiftPlanTest.row("a","press",5,0)).put("programId","p1").put("programWorkoutId","pw3");}
    private static JSONObject sub(String day) throws Exception {
        return new JSONObject().put("id","e1").put("programId","p1").put("nextWorkoutId","w").put("nextProgramWorkoutId",day);
    }
    private static JSONObject start(JSONObject d,int lifter) throws Exception {
        Workout w=LiftPlanTest.who(2,d);
        return LiftPayload.start(w,lifter,new java.util.ArrayList<JSONObject>(),null);
    }
    /** Files are written behind the screen. */
    private static void written() throws Exception {
        java.util.concurrent.CountDownLatch done=new java.util.concurrent.CountDownLatch(1);
        Recipes.later(done::countDown);
        assertTrue(done.await(5,java.util.concurrent.TimeUnit.SECONDS));
    }

    @Test public void onlyTheDayTheEnrollmentIsAt() throws Exception {
        assertEquals("e1",PiPlans.enrolled(detail(),sub("pw3")).getString("programEnrollmentId"));
        assertNull(PiPlans.enrolled(detail(),sub("pw4")));
        assertNull(PiPlans.enrolled(detail().put("programId","p2"),sub("pw3")));
        assertNull(PiPlans.enrolled(detail().put("id","other"),sub("pw3")));
        assertNull(PiPlans.enrolled(detail(),sub("pw3").put("id","")));
    }
    @Test public void thePartnerDoesAnOrdinaryWorkout() throws Exception {
        assertFalse(Recipes.get("w",new String[]{"u0"}).has(Recipes.DAYS));
        Recipes.putDay("u1",PiPlans.enrolled(detail(),sub("pw3")));
        JSONObject d=Recipes.get("w",new String[]{"u0","u1"});
        assertFalse(start(d,0).has("programId"));
        assertEquals("p1 e1 pw3",start(d,1).getString("programId")+" "+start(d,1).getString("programEnrollmentId")+" "+start(d,1).getString("programWorkoutId"));
        assertEquals("what the server gets back is its own recipe",detail().toString(),LiftPayload.recipe(LiftPlanTest.who(1,d)).toString());
        assertFalse("the owner of the enrollment is not here",Recipes.get("w",new String[]{"u0"}).has(Recipes.DAYS));
    }
    @Test public void onceAndNotTwice() throws Exception {
        JSONObject day=PiPlans.enrolled(detail(),sub("pw3"));
        Recipes.putDay("u0",day);
        for(int round=0;round<3;round++) {
            JSONObject d=Recipes.get("w",new String[]{"u0"});
            assertEquals("round "+round,round<2,d.has(Recipes.DAYS));
            Workout w=LiftPlanTest.who(1,d);
            LiftSessionTest.Rig r=new LiftSessionTest.Rig(w,LiftPlan.read(d,LiftPlanTest.MOVES,w)).start();
            if(round==0){r.set(3);r.act(LiftIntent.Kind.DISCARD);}      // thrown away: the day is still open
            else r.set(5);
            assertEquals(LiftView.Stage.FINISHED,r.v.stage);
            written();
            Recipes.putDay("u0",day);                      // the page was loaded before the server heard of the workout
        }
        Recipes.putDay("u0",PiPlans.enrolled(detail().put("programWorkoutId","pw9"),sub("pw9")));
        assertEquals("pw9",start(Recipes.get("w",new String[]{"u0"}),0).getString("programWorkoutId"));
    }

    @Test public void repsAgainstAClock() throws Exception {
        Map<String,JSONObject> m=new HashMap<>(LiftPlanTest.MOVES);
        JSONArray rows=new JSONArray().put(LiftPlanTest.row("a","press",8,30)).put(LiftPlanTest.row("b","press",0,30))
                .put(LiftPlanTest.row("c","row",6,20)).put(LiftPlanTest.row("d","side",0,20));
        Model.Move[] all=PiPlans.steps("w",rows,m);
        assertEquals(4,all.length);
        assertEquals("8 reps in 30 sec",all[0].prescription());assertFalse(all[0].unweighted);
        assertEquals("30 sec",all[1].prescription());assertTrue(all[1].unweighted);
        assertEquals("6 reps in 20 sec per side",all[2].prescription());
        assertNull("neither",PiPlans.steps("w",new JSONArray().put(LiftPlanTest.row("a","press",0,0)),m));
        Session s=Session.start(new Model.Plan("P",all),new String[]{"Ann"},new int[][]{{20,0,20,0}},1000);
        assertNotNull(s);
    }
}
