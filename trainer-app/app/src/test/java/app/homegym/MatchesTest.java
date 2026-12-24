package app.homegym;

import static org.junit.Assert.*;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** The order of what a movement can be exchanged for. */
public class MatchesTest {
    private static final Map<String,JSONObject> ALL=new HashMap<>();
    private static JSONObject add(String id,String family,String way,String tool,boolean machine,String muscles,Object... more) throws Exception {
        JSONObject m=new JSONObject().put("id",id).put("name","N "+id).put("publishState","published").put("customMovement",false).put("family",family)
                .put("pushPull",way).put("onMachine",machine).put("muscleGroups",new JSONArray(muscles.split(" "))).put("bodyRegion","Upper").put("sortOrder",ALL.size());
        if(machine)m.put("onMachineInfo",new JSONObject().put("accessory",tool).put("resistanceType","Standard"));
        for(int i=0;i<more.length;i+=2)m.put((String)more[i],more[i+1]);
        ALL.put(id,m);
        return m;
    }
    static {
        try {
            add("from","Press","Push","Bar",true,"Chest Triceps Abs");
            add("floor","Press","Push","",false,"Chest Triceps");add("handles","Press","Push","Handles",true,"Chest Triceps");
            add("twin","Fly","Push","Bar",true,"Triceps Chest");add("half","Fly","Pull","Bar",true,"Chest");add("abs","Core","Push","Bar",true,"Abs");
            add("legs","Squat","Push","Bar",true,"Quads");add("hidden","Press","Push","Bar",true,"Chest Triceps","hiddenInMovePicker",true);
            add("draft","Press","Push","Bar",true,"Chest Triceps","publishState","draft");add("any","Press","Push","Bar",true,"Chest Triceps","isGeneric",true);
            add("stretch","ActiveRecovery","Push","",false,"Chest Triceps");
            add("spring","Press","Push","Bar",true,"Chest Triceps").getJSONObject("onMachineInfo").put("resistanceType","Spring");
        } catch(Exception e){throw new AssertionError(e);}
    }
    private static LiftTurn turn(String now,String first){LiftTurn t=new LiftTurn();t.movementId=now;t.originalMovementId=first;return t;}
    private static String ids(List<Matches.Pick> all){StringBuilder b=new StringBuilder();for(Matches.Pick p:all)b.append(b.length()>0?" ":"").append(p.movementId).append(p.original?"*":"");return b.toString();}

    @Test public void theRankingOfTheServer() throws Exception {
        assertEquals("muscles, then equipment, then the way, then the trainer","twin handles floor half",ids(Matches.offline(turn("from",""),ALL)));
        assertEquals("the way back is always there","from* handles floor half",ids(Matches.offline(turn("twin","from"),ALL)));
        assertEquals("",ids(Matches.offline(turn("gone",""),ALL)));
    }
    @Test public void answerOfTheServer() throws Exception {
        JSONObject a=new JSONObject("{\"suggestions\":[{\"movementId\":\"half\"},{\"movementId\":\"unknown\"},{\"movementId\":\"spring\"},{\"movementId\":\"floor\"}],\"reasons\":[]}");
        assertEquals("half floor",ids(Matches.read(a,turn("from",""),ALL)));
        assertEquals("",ids(Matches.read(new JSONArray(),turn("from",""),ALL)));
        LiftPlan.Swap s=Matches.read(a,turn("from",""),ALL).get(0).from(3);
        assertEquals(3,s.fromTurn);assertEquals("half",s.movementId);assertSame(ALL.get("half"),s.movement);
    }
    @Test public void everythingByName() throws Exception {
        assertEquals("abs floor from half handles legs stretch twin",ids(Matches.all(ALL)));
    }
}
