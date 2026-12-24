package app.homegym;

import static org.junit.Assert.*;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

import app.homegym.CustomDraft.Block;
import app.homegym.CustomDraft.Dose;
import app.homegym.LiftSheet.Mode;

public class CustomDraftTest {
    private static final Map<String,JSONObject> M=LiftPlanTest.MOVES;
    static {
        try {
            M.get("press").put("bodyRegionDisplay","UPPER BODY").put("muscleGroups",new JSONArray().put("Chest").put("Abs"));
            M.get("row").put("bodyRegionDisplay","UPPER BODY").put("muscleGroups",new JSONArray().put("Back"));
            LiftPlanTest.move("arms",true,false,"isAlternating",true);
            M.get("plank").put("bodyRegionDisplay","CORE").put("muscleGroups",new JSONArray().put("Abs")).put("offMachineAccessories",new JSONArray().put("Mat"));
        } catch(Exception e){throw new AssertionError(e);}
    }
    private static List<JSONObject> pick(String... ids) {
        JSONObject[] all=new JSONObject[ids.length];
        for(int i=0;i<ids.length;i++)all[i]=M.get(ids[i]);
        return Arrays.asList(all);
    }
    /** "block/round/place movement goal" of every row. */
    static String order(JSONArray rows) throws Exception {
        StringBuilder s=new StringBuilder();
        for(int i=0;i<rows.length();i++) {
            JSONObject r=rows.getJSONObject(i);
            s.append(i==0?"":" ").append(r.getInt("blockNumber")).append(r.getInt("round")).append(r.getInt("setGroup")).append(r.getBoolean("blockStart")?"*":"").append(':')
                    .append(r.getString("movementId").equals(CustomDraft.REST)?"rest":r.getString("movementId")).append(r.optInt("prescribedReps")+r.optInt("prescribedDuration"));
        }
        return s.toString();
    }
    private static CustomDraft two() {
        CustomDraft d=new CustomDraft();
        d.title="Test";
        d.add(pick("press","row"),true);d.add(pick("plank"),false);
        for(Block b:d.blocks)b.rounds(2);
        return d;
    }

    @Test public void rowsGoRoundByRoundAndNobodyRestsAtTheEnd() throws Exception {
        CustomDraft d=two();
        assertEquals("111*:press10 112:row10 113:rest30 121:press10 122:row10 123:rest30 211*:plank30 212:rest30 221:plank30",order(d.rows()));
        assertEquals("SUPERSET",d.blocks.get(0).kind());assertEquals("SINGLE",d.blocks.get(1).kind());
        JSONObject r=d.rows().getJSONObject(4);
        assertEquals(2,r.getInt("repetition"));assertEquals(2,r.getInt("repetitionTotal"));assertEquals(4,r.getInt("sortOrder"));assertEquals(d.id,r.getString("workoutId"));
        assertEquals("",d.problem("u",M));
        // what is saved is played as it stands
        JSONObject body=d.body("u",M);
        assertEquals(6,PiPlans.steps(d.id,body.getJSONArray("sets"),M).length);
        assertFalse(PiPlans.recipeDigest(body,"custom").isEmpty());
    }
    @Test public void missingPiecesAreNamed() throws Exception {
        CustomDraft d=new CustomDraft();
        assertEquals("Add a movement first.",d.problem("u",M));
        d.add(pick("press"),false);
        assertEquals("Give the workout a name.",d.problem("u",M));
        d.title="x";
        assertEquals("",d.problem("u",M));
        for(int i=0;i<17;i++)d.add(pick("press","row","plank"),true);
        for(Block b:d.blocks)b.rounds(10);
        assertTrue(d.problem("u",M).startsWith("That is too long: 699"));
        d.add(pick("press","row","plank"),false);
        assertEquals("There are 21 blocks. 20 is the most.",d.lacks());
    }
    @Test public void savedAndOpenedAgainIsTheSame() throws Exception {
        CustomDraft d=two();
        d.blocks.get(0).places.get(0).sets.get(0).warmUp=true;d.blocks.get(0).places.get(0).sets.get(0).percent=60;
        CustomDraft.mode(d.blocks.get(0).places.get(0).sets.get(1),Mode.BURNOUT,true);
        JSONObject body=d.body("u",M);
        CustomDraft again=CustomDraft.of(new JSONObject(body.toString()).put("createdAt","x").put("productionCode",""));
        assertEquals(CustomDraft.print(body),CustomDraft.print(again.body("u",M)));
        assertEquals("the rest at the very end is there again",2,again.blocks.get(1).places.get(1).count);
        assertEquals(2,again.blocks.size());assertEquals(2,again.blocks.get(0).rounds);assertEquals(3,again.blocks.get(0).places.size());
        assertFalse(again.body("u",M).has("productionCode"));
        CustomDraft file=CustomDraft.read(new JSONObject(again.json().toString()));
        assertEquals(CustomDraft.print(body),CustomDraft.print(file.body("u",M)));
    }
    @Test public void otherShapesLoseNothing() throws Exception {
        // the second round has another movement in the same place
        JSONObject odd=LiftPlanTest.detail(LiftPlanTest.row("a","press",10,0,"setGroup",1,"repetitionTotal",2),
                LiftPlanTest.row("b","row",8,0,"setGroup",1,"round",2,"repetition",2,"repetitionTotal",2));
        CustomDraft d=CustomDraft.of(odd);
        assertEquals("111*:press10 112:row8",order(d.rows()));
        // one place with fewer sets than the other
        JSONObject fewer=LiftPlanTest.detail(LiftPlanTest.row("a","press",10,0,"setGroup",1,"repetitionTotal",2),LiftPlanTest.row("b","row",8,0,"setGroup",2),
                LiftPlanTest.row("c","press",6,0,"setGroup",1,"round",2,"repetition",2,"repetitionTotal",2));
        d=CustomDraft.of(fewer);
        assertEquals(2,d.blocks.get(0).places.size());assertEquals("111*:press10 112:row8 121:press6",order(d.rows()));
        d.blocks.get(0).rounds(3);
        assertEquals("111*:press10 112:row8 121:press6 131:press6",order(d.rows()));
    }
    @Test public void onlyTheNameChanges() throws Exception {
        JSONObject body=two().body("u",M).put("duration",777).put("bodyRegions",new JSONArray().put("Chest"));
        CustomDraft d=CustomDraft.of(body);
        d.title="Other";
        JSONObject now=d.body("u",M);
        assertEquals("Other",now.getString("title"));assertEquals(777,now.getInt("duration"));assertEquals(1,now.getJSONArray("bodyRegions").length());
        assertEquals(CustomDraft.print(body.put("title","Other")),CustomDraft.print(now));
        CustomDraft copy=CustomDraft.copy(body,"Copy");
        now=copy.body("u",M);
        assertNotEquals(body.getString("id"),now.getString("id"));assertEquals(777,now.getInt("duration"));
        assertNotEquals(body.getJSONArray("sets").getJSONObject(0).getString("id"),now.getJSONArray("sets").getJSONObject(0).getString("id"));
        assertEquals(order(body.getJSONArray("sets")),order(now.getJSONArray("sets")));
    }
    @Test public void blocksAreJoinedSplitAndMoved() throws Exception {
        CustomDraft d=new CustomDraft();
        d.add(pick("press","row","bar"),false);
        for(Block b:d.blocks)b.rounds(1);
        d.join(0);
        assertEquals("one rest after both","111*:press10 112:row10 113:rest30 211*:bar10",order(d.rows()));
        Block b=d.blocks.get(0);
        d.move(b,b.places.get(0),1);
        assertEquals("111*:row10 112:press10 113:rest30 211*:bar10",order(d.rows()));
        d.move(b,b.places.get(0),-1);d.move(b,b.places.get(1),1);              // at the edges nothing moves
        assertEquals("111*:row10 112:press10 113:rest30 211*:bar10",order(d.rows()));
        d.move(0,1);
        assertEquals("111*:bar10 112:rest30 211*:row10 212:press10",order(d.rows()));
        d.split(1);
        assertEquals("111*:bar10 112:rest30 211*:row10 212:rest30 311*:press10",order(d.rows()));
        d.add(d.blocks.get(0),pick("plank"));
        assertTrue(order(d.rows()).startsWith("111*:bar10 112:plank30 113:rest30"));
        d.remove(d.blocks.get(0),d.blocks.get(0).places.get(1));
        assertEquals("111*:bar10 112:rest30 211*:row10 212:rest30 311*:press10",order(d.rows()));
        d.remove(d.blocks.get(1),d.blocks.get(1).places.get(0));
        assertEquals(2,d.blocks.size());
    }
    @Test public void roundsComeBackWithTheirSets() throws Exception {
        CustomDraft d=new CustomDraft();
        d.add(pick("press"),false);
        d.blocks.get(0).places.get(0).sets.get(2).reps=6;
        d.blocks.get(0).rounds(1);d.blocks.get(0).rounds(4);
        assertEquals("111*:press10 112:rest30 121:press10 122:rest30 131:press6 132:rest30 141:press6",order(d.rows()));
        java.util.Set<String> ids=new java.util.HashSet<>();
        for(int i=0;i<7;i++)assertTrue(ids.add(d.rows().getJSONObject(i).getString("id")));
    }
    @Test public void restBehindOneMovement() throws Exception {
        CustomDraft d=two();
        Block b=d.blocks.get(0);
        d.rest(b,b.places.get(0),15);
        assertTrue(order(d.rows()).startsWith("111*:press10 112:rest15 113:row10 114:rest30"));
        d.rest(b,b.places.get(0),0);d.rest(b,b.places.get(1),0);
        assertTrue(order(d.rows()).startsWith("111*:press10 112:row10 121:press10 122:row10 211*:plank30"));
    }
    @Test public void modesFollowTheDialAndTheCatalogue() throws Exception {
        // the same exclusions as beside the dial
        for(int start=0;start<64;start++)for(Mode w:Mode.values()) {
            Dose d=new Dose(10,0);
            for(int k=0;k<6;k++)if((start>>k&1)!=0)CustomDraft.mode(d,Mode.values()[k],true);
            Modes m=new Modes(d.modes[1]?.25:0,d.modes[2]?.25:0,d.modes[0]?.25:0,2,d.modes[3]?LoadSpec.SPOTTER:d.modes[4]?LoadSpec.BURNOUT:d.modes[5]?LoadSpec.DROP:LoadSpec.SPOT_OFF);
            Modes now=LiftSheet.toggle(m,w,2);
            CustomDraft.mode(d,w,!d.modes[w.ordinal()]);
            for(Mode x:Mode.values())assertEquals(start+" "+w+" "+x,LiftSheet.has(now,x),d.modes[x.ordinal()]);
        }
        Dose reps=new Dose(10,0),clock=new Dose(0,30);
        for(Mode w:Mode.values()) {
            assertTrue(w.toString(),CustomDraft.allowed(M.get("press"),w,reps));
            assertEquals(w!=Mode.DROP,CustomDraft.allowed(M.get("press"),w,clock));
            for(String none:new String[]{"plain","plank","hold","spring"})assertFalse(none+w,CustomDraft.allowed(M.get(none),w,reps));
        }
        assertFalse("this curve would be plain weight on the trainer",CustomDraft.allowed(M.get("four"),Mode.FLEX,reps));
        // whatever is offered, LiftPlan plays as asked
        for(String id:new String[]{"press","row","four","hold","plank","side"})for(Mode w:Mode.values()) {
            Dose d=new Dose(10,0);
            if(!CustomDraft.allowed(M.get(id),w,d))continue;
            CustomDraft c=new CustomDraft();
            c.title="x";c.add(pick(id),false);
            for(Dose s:c.blocks.get(0).places.get(0).sets)CustomDraft.mode(s,w,true);
            JSONObject body=c.body("u",M);
            for(LiftTurn t:LiftPlan.read(body,M,new Workout("",new String[]{"u"},new String[]{""},new String[]{""},new String[]{""},body,"custom",0,false))) {
                if(t.kind==LiftTurn.Kind.REST)continue;
                assertEquals("",LiftPlan.note(t));assertTrue(id+w,LiftSheet.has(t.planned,w));
            }
        }
    }
    @Test public void whatItComesTo() throws Exception {
        CustomDraft d=two();
        CustomDraft.About a=d.about(M);
        // press 2×65, both sides of the row 2×2×65, plank 2×45, three rests: the last one is not there
        assertEquals(130+260+90+90,a.seconds);
        assertEquals("UPPER BODY",a.area);assertEquals(Arrays.asList("Chest","Back"),a.muscles);
        assertEquals(Arrays.asList("SmartHandle","Mat"),a.kit);
        CustomDraft core=new CustomDraft();
        core.add(pick("plank"),false);
        assertEquals(Arrays.asList("Abs"),core.about(M).muscles);assertEquals("CORE",core.about(M).area);
    }
    @Test public void words() throws Exception {
        CustomDraft d=two();
        CustomDraft.Place p=d.blocks.get(0).places.get(0);
        p.fit(3);
        assertEquals("10 reps",CustomDraft.line(p,M.get("press")));
        p.sets.get(0).warmUp=true;p.sets.get(0).percent=60;p.sets.get(2).reps=8;CustomDraft.mode(p.sets.get(2),Mode.DROP,true);
        assertEquals("10, 10, 8 reps  •  60–100 %  •  Warm-up in set 1  •  Drop set in set 3",CustomDraft.line(p,M.get("press")));
        assertEquals("10 reps per side",CustomDraft.line(d.blocks.get(0).places.get(1),M.get("row")));
        assertEquals("30 sec",CustomDraft.line(d.blocks.get(1).places.get(0),M.get("plank")));
        assertEquals("1 min",CustomDraft.clock(60));assertEquals("1:35 min",CustomDraft.clock(95));assertEquals("75 sec",CustomDraft.clock(75));
        CustomDraft arms=new CustomDraft();
        arms.add(pick("arms"),false);
        assertEquals("the count of both arms","20 reps",CustomDraft.line(arms.blocks.get(0).places.get(0),M.get("arms")));
        CustomDraft.timed(p.sets.get(2),true,M.get("press"));
        assertEquals(0,p.sets.get(2).reps);assertFalse(p.sets.get(2).modes[5]);
    }
}
