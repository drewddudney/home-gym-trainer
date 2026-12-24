package app.homegym;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.*;

public class ProgramsTest {
    private static JSONObject tile(String id,String title,String level,int weeks,int days,String coach,String... goals) throws Exception {
        return new JSONObject().put("type","PROGRAM").put("programId",id).put("title",title).put("assetId","cover-"+id).put("targetArea","FULL BODY").put("level",level)
                .put("weeks",weeks).put("workoutsPerWeek",days).put("coachId",coach).put("coachName","First").put("goalIds",new JSONArray(Arrays.asList(goals)))
                .put("trainingGoalIds",JSONObject.NULL);
    }
    private static Programs.Shelf shelf() throws Exception {
        Map<String,String> names=new HashMap<>(),coaches=new HashMap<>();
        names.put("g1","Build Muscle");names.put("g2","Get Lean");
        coaches.put("c1","First Last");
        Map<String,Integer> lengths=new HashMap<>();
        lengths.put("a",50);lengths.put("b",25);
        JSONArray tiles=new JSONArray().put(tile("a","Big","ADVANCED",12,4,"c1","g1")).put(tile("b","Small","BEGINNER",1,3,"c2","g2","unknown"))
                .put(tile("a","Big again","ADVANCED",12,4,"c1")).put(tile("","No id","",0,0,""));
        JSONObject o=new JSONObject().put("cards",Programs.cards(tiles,Collections.singleton("b"),names,coaches,lengths))
                .put("rails",Programs.rails(new JSONArray().put(new JSONObject().put("title","Trending").put("tiles",new JSONArray().put(tiles.get(1)).put(tile("gone","Gone","",1,1,""))))
                        .put(new JSONObject().put("title","Empty").put("tiles",new JSONArray()))))
                .put("run",JSONObject.NULL).put("at",7);
        return Programs.shelf(new JSONObject(o.toString()));   // as it is read from the disk
    }

    @Test public void cards() throws Exception {
        Programs.Shelf s=shelf();
        assertEquals(2,s.all.size());
        assertNull(s.run);
        assertEquals(7,s.at);
        Programs.Card a=s.card("a"),b=s.card("b");
        assertEquals("cover-a",a.asset);
        assertEquals("FULL BODY",a.area);
        assertEquals("First Last",a.coach);
        assertEquals("First",b.coach);                     // the server's coach list does not have him
        assertEquals("4x/week for 12 weeks",Programs.rhythm(a));
        assertEquals("3x/week for 1 week",Programs.rhythm(b));
        assertEquals("About 50 min ▪ Advanced",Programs.size(a));
        assertEquals(Collections.singletonList("Get Lean"),b.goals);
        assertTrue(b.done);
        assertFalse(a.done);
        assertEquals(1,s.rails.size());
        assertEquals(1,s.rails.get(0).cards.size());       // what is not offered is not shown
    }
    @Test public void filters() throws Exception {
        List<Programs.Card> all=shelf().all;
        Map<Programs.Filter,List<String>> choices=Programs.choices(all);
        assertEquals(Arrays.asList("Beginner","Advanced"),choices.get(Programs.Filter.LEVEL));
        assertEquals(Arrays.asList("1 week","5 or more"),choices.get(Programs.Filter.WEEKS));
        assertEquals(Arrays.asList("16 to 25 min","Over 40 min"),choices.get(Programs.Filter.LENGTH));
        assertFalse(choices.containsKey(Programs.Filter.EFFECT));
        Map<Programs.Filter,Set<String>> marked=new EnumMap<>(Programs.Filter.class);
        assertEquals(2,Programs.filter(all,marked).size());
        marked.put(Programs.Filter.LEVEL,new HashSet<>(Arrays.asList("Beginner","Advanced")));
        assertEquals(2,Programs.filter(all,marked).size());
        marked.put(Programs.Filter.GOAL,new HashSet<>(Collections.singletonList("Build Muscle")));
        assertEquals("a",Programs.filter(all,marked).get(0).id);
        assertEquals(1,Programs.filter(all,marked).size());
        marked.get(Programs.Filter.LEVEL).remove("Advanced");
        assertEquals(0,Programs.filter(all,marked).size());
    }
    @Test public void whereSomebodyIs() throws Exception {
        JSONObject sub=new JSONObject("{\"id\":\"e\",\"programId\":\"a\",\"status\":\"STARTED\",\"nextProgramWorkoutId\":\"p4\",\"nextWorkoutNumber\":4,"
                +"\"completedWorkouts\":[{\"workoutNumber\":2},{\"workoutNumber\":2},{\"workoutNumber\":3},{}]}");
        Programs.Run r=Programs.running(Programs.run(sub));
        assertEquals("[2, 3]",r.done.toString());
        assertEquals("p4",r.place);
        assertNull(Programs.run(sub.put("status","ENDED")));
        Programs.Program p=Programs.program(new JSONObject(Programs.program(full(),Collections.<String,String>emptyMap(),Collections.singletonMap("c1","First Last")).toString()));
        assertEquals("Workout 4 of 3",Programs.place(r,p));
        assertEquals(3,p.days.size());
        assertEquals("Press Day",Programs.name(p.days.get(0)));
        assertEquals("Workout 2",Programs.name(p.days.get(1)));                    // without a title it is its number
        assertEquals("Leg Day",Programs.name(p.days.get(2)));
        assertEquals("LOWER BODY",p.day("p2").area);
        assertEquals("FULL BODY",p.card.area);
        assertEquals(2,p.weeks());
        assertEquals(2,p.week(1).size());
        assertEquals(50,p.card.minutes);
        assertEquals("First Last",p.card.coach);
        assertTrue(Programs.ends("Big",r,p).startsWith("Big ends at workout 4 of 3."));
    }
    private static JSONObject full() throws Exception {
        JSONArray days=new JSONArray(),workouts=new JSONArray();
        String[] titles={"Press Day","","Leg Day"};
        for(int i=3;i>0;i--) {                             // in any order
            days.put(new JSONObject().put("id","p"+i).put("workoutId","w"+i).put("workoutTitle",titles[i-1]).put("workoutNumber",i)
                    .put("programWeek",i<3?1:2).put("programDay",i<3?i:1).put("duration",3000));
            workouts.put(new JSONObject().put("programWorkoutId","p"+i).put("targetArea",i==2?"LOWER BODY":"UPPER BODY"));
        }
        return new JSONObject().put("id","a").put("name","Big").put("targetArea","FULL BODY").put("description","About it").put("level","ADVANCED").put("weeks",2).put("workoutsPerWeek",2)
                .put("coachId","c1").put("accessories",JSONObject.NULL).put("programWorkouts",days).put("workouts",workouts);
    }
}
