package app.homegym;

import static org.junit.Assert.*;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Rules one by one. */
public class LiftPlanTest {
    static final String REST="00000000-0000-0000-0000-000000000005";
    static final Map<String,JSONObject> MOVES=new HashMap<>();
    static JSONObject move(String id,boolean machine,boolean sides,Object... more) throws Exception {
        JSONObject m=new JSONObject().put("id",id).put("name","Move "+id).put("onMachine",machine).put("isTwoSided",sides)
                .put("countReps",true).put("isAlternating",false).put("imageAssetId","img-"+id);
        JSONObject info=new JSONObject().put("resistanceType","Standard").put("accessory","SmartHandle").put("repStartsOnMin",true)
                .put("trainerArmsPulledAtSameTime",true).put("romWeightMode",2);
        for(int i=0;i<more.length;i+=2)(m.has((String)more[i])?m:info).put((String)more[i],more[i+1]);
        if(machine)m.put("onMachineInfo",info);
        MOVES.put(id,m);
        return m;
    }
    static {
        try {
            move("press",true,false);move("row",true,true,"trainerArmsPulledAtSameTime",false);move("bar",true,false,"accessory","StraightBar");
            move("hold",true,false,"countReps",false);move("plank",false,false,"countReps",false);move("side",false,true,"countReps",false);
            move("spring",true,false,"resistanceType","Spring");move("four",true,false,"romWeightMode",4);
            move("plain",true,false,"spotterDisabled",true,"burnoutDisabled",true,"dropSetsDisabled",true,"chainsDisabled",true,"eccentricDisabled",true,"smartFlexDisabled",true);
        } catch(Exception e){throw new AssertionError(e);}
    }
    static JSONObject row(String id,String move,int reps,int seconds,Object... more) throws Exception {
        JSONObject r=new JSONObject().put("id",id).put("movementId",move).put("prescribedReps",reps>0?reps:JSONObject.NULL)
                .put("blockNumber",1).put("round",1).put("repetition",1).put("repetitionTotal",1).put("movementSide",JSONObject.NULL);
        if(seconds>0)r.put("prescribedDuration",seconds);
        for(int i=0;i<more.length;i+=2)r.put((String)more[i],more[i+1]);
        return r;
    }
    static JSONObject detail(JSONObject... rows) throws Exception {return new JSONObject().put("id","w").put("title","Test").put("sets",new JSONArray(rows));}
    static Workout who(int people,JSONObject d) throws Exception {
        String[] u={"u0","u1","u2"},n={"Ann","Bob","Cid"},a={"a0","a1","a2"};
        return new Workout("s",cut(u,people),cut(u,people),cut(n,people),cut(a,people),d,"custom",1000,true);
    }
    private static String[] cut(String[] a,int n) throws Exception {return java.util.Arrays.copyOf(a,n);}
    static List<LiftTurn> plan(int people,JSONObject... rows) throws Exception {
        JSONObject d=detail(rows);
        try{return LiftPlan.read(d,MOVES,who(people,d));}catch(LiftPlan.Refused e){throw new AssertionError(e.getMessage());}
    }
    /** "set:lifter:side" of every turn, * for everyone. */
    static String order(List<LiftTurn> all) throws Exception {
        StringBuilder s=new StringBuilder();
        for(LiftTurn t:all)s.append(s.length()==0?"":" ").append(t.setId).append(':').append(t.lifter<0?"*":""+t.lifter).append(t.side<0?"":":"+t.side);
        return s.toString();
    }
    private static String refused(JSONObject... rows) throws Exception {
        JSONObject d=detail(rows);
        try{LiftPlan.read(d,MOVES,who(1,d));return "";}catch(LiftPlan.Refused e){return e.getMessage();}
    }

    @Test public void orderForOneAndTwo() throws Exception {
        JSONObject[] rows={row("a","press",10,0),row("b","row",8,0),row("r",REST,0,45),row("c","side",0,30),row("d","plank",0,40)};
        assertEquals("a:0 b:0:0 b:0:1 r:* c:*:0 c:*:1 d:*",order(plan(1,rows)));
        assertEquals("a:0 a:1 b:0:0 b:0:1 b:1:0 b:1:1 c:*:0 c:*:1 d:*",order(plan(2,rows)));
        Set<Object> seen=new HashSet<>();
        for(LiftTurn t:plan(2,rows)) {
            assertTrue(t.id>0 && seen.add(t.id));
            int own=0;
            for(int i=0;i<2;i++)if(t.rows[i]!=null){own++;assertTrue(seen.add(t.rows[i]));assertTrue(t.lifter<0 || t.lifter==i);}
            assertEquals(t.lifter<0?2:1,own);
        }
    }
    @Test public void kindsGoalsAndLabels() throws Exception {
        List<LiftTurn> p=plan(1,row("a","bar",8,30,"weightPercentage",80,"warmUp",true,"repetition",2,"repetitionTotal",3),
                row("b","press",0,20,"blockNumber",2,"round",2),row("c","hold",0,30,"blockNumber",2,"round",3),row("r",REST,0,60,"blockNumber",3),row("e","plank",10,0,"blockNumber",3));
        LiftTurn a=p.get(0);
        assertEquals(LiftTurn.Kind.REPS,a.kind);assertEquals(8,a.goal);assertEquals(30,a.seconds);assertEquals(80,a.percent);assertTrue(a.warmUp);
        assertTrue(a.rules.bar);assertEquals(8,a.rules.goal);assertEquals(2,a.rules.arms());assertEquals("Move bar",a.name);assertEquals("img-bar",a.assetId);
        assertEquals("2/3 1/3 1/1",a.set+"/"+a.sets+" "+a.block+"/"+a.blocks+" "+a.round+"/"+a.rounds);
        assertEquals(LiftTurn.Kind.TIMED,p.get(1).kind);assertEquals(0,p.get(1).rules.goal);assertEquals("2/3",p.get(1).round+"/"+p.get(1).rounds);
        assertFalse(p.get(2).rules.counts);
        assertEquals(LiftTurn.Kind.REST,p.get(3).kind);assertEquals(60,p.get(3).seconds);assertEquals("Rest",p.get(3).name);
        for(LiftTurn t:p)assertEquals("",LiftPlan.note(t));
        assertEquals(LiftTurn.Kind.FLOOR,p.get(4).kind);assertEquals("ten reps on the floor become a clock",35,p.get(4).seconds);
    }
    @Test public void modesOfThePlanAndTheMovement() throws Exception {
        assertEquals("nothing in the plan, nothing on: the household server says so for every set","0.0 0.0 0.0 0 0",modes("press"));
        assertEquals("0.0 0.0 0.0 0 2",modes("press","spotter",true));
        assertEquals("0.0 0.0 0.0 0 1",modes("press","burnout",true,"spotter",true));
        assertEquals("0.0 0.0 0.0 0 4",modes("press","burnout",true,"dropSet",true));
        assertEquals("0.25 0.25 0.0 0 0",modes("press","eccentric",true,"chains",true));
        assertEquals("flex takes the eccentric away","0.0 0.0 0.25 2 0",modes("press","eccentric",true,"flex",true));
        assertEquals("0.0 0.0 0.0 0 0",modes("plain","eccentric",true,"chains",true,"burnout",true,"spotter",true));
        assertEquals("0.0 0.0 0.0 0 0",modes("plain","flex",true,"dropSet",true));
        LiftTurn drop=plan(1,row("a","press",10,0,"dropSet",true)).get(0);
        assertTrue(drop.openEnded);assertEquals(0,drop.rules.goal);assertEquals(10,drop.goal);
    }
    private static String modes(String move,Object... flags) throws Exception {
        Modes m=plan(1,row("a",move,10,0,flags)).get(0).planned;
        return m.ecc+" "+m.chains+" "+m.flex+" "+m.curve+" "+m.spotter;
    }
    @Test public void unprovenCurvesArePlainOnTheTrainer() throws Exception {
        JSONObject d=detail(row("a","four",10,0,"flex",true),row("b","press",10,0,"flex",true));
        Workout e=who(1,d),t=new Workout("s",e.uids,e.uids,e.names,e.activityIds,d,"custom",1,false);
        assertEquals(4,LiftPlan.read(d,MOVES,e).get(0).planned.curve);
        LiftTurn plain=LiftPlan.read(d,MOVES,t).get(0);
        assertEquals(0,plain.planned.flex,0);assertTrue(LiftPlan.note(plain).contains("Smart Flex"));
        assertEquals(2,LiftPlan.read(d,MOVES,t).get(1).planned.curve);
    }
    @Test public void springIsDoneByHandAndSaysSo() throws Exception {
        JSONObject d=detail(row("a","spring",10,0));Workout w=who(2,d);
        LiftTurn t=LiftPlan.read(d,MOVES,new Workout("s",w.uids,w.uids,w.names,w.activityIds,d,"custom",1,false)).get(0);
        assertEquals(LiftTurn.Kind.FLOOR,t.kind);assertEquals(LiftTurn.EVERYONE,t.lifter);assertTrue(LiftPlan.note(t).contains("Spring"));assertFalse(t.onMachine());assertEquals(35,t.seconds);
    }
    @Test public void refusedInWords() throws Exception {
        assertTrue(refused(row("a","press",0,0)).contains("no reps and no time"));
        assertTrue(refused(row("a","press",5,0,"calibration",true)).contains("calibration"));
        assertTrue(refused(row("a","press",5,0,"progressive",true)).contains("calibration"));
        assertTrue(refused(row("a","nobody",5,0)).contains("does not know a movement"));
        assertTrue(refused(row("a","press",5,0),row("a","press",5,0)).contains("damaged"));
        assertTrue(refused().contains("no sets"));
        JSONObject d=detail(row("a","press",0,0));Workout w=who(1,d);
        LiftTurn open=LiftPlan.read(d,MOVES,new Workout("s",w.uids,w.uids,w.names,w.activityIds,d,"free",1,true)).get(0);
        assertTrue(open.openEnded);assertEquals(LiftTurn.Kind.REPS,open.kind);
    }

    private static LiftPlan.Swap swap(int turn,String to) throws Exception {
        LiftPlan.Swap s=new LiftPlan.Swap();s.fromTurn=turn;s.movementId=to;s.movement=MOVES.get(to);return s;
    }
    @Test public void swapTakesEveryOpenSetOfTheMovement() throws Exception {
        List<LiftTurn> p=plan(1,row("a","press",10,0,"eccentric",true),row("b","bar",8,0),row("c","press",10,0),row("d","press",10,0));
        p.get(0).status=LiftTurn.Status.DONE;
        List<LiftTurn> q=LiftPlan.swap(p,swap(p.get(2).id,"row"));
        assertEquals("a:0 b:0 c:0:0 c:0:1 d:0:0 d:0:1",order(q));
        assertSame(p.get(0),q.get(0));assertEquals("press",q.get(2).originalMovementId);assertEquals("row",q.get(2).movementId);
        assertTrue(q.get(2).id>p.get(3).id);assertFalse(p.get(2).rows[0].equals(q.get(2).rows[0]));
        List<LiftTurn> r=LiftPlan.swap(q,swap(q.get(2).id,"bar"));
        assertEquals("twice keeps the planned one","press",r.get(2).originalMovementId);assertEquals("a:0 b:0 c:0 d:0",order(r));
        List<LiftTurn> back=LiftPlan.swap(r,swap(r.get(2).id,"press"));
        assertEquals("",back.get(2).originalMovementId);assertEquals(0,back.get(2).planned.ecc,0);
    }
    private static String played(JSONObject row,String to) throws Exception {
        List<LiftTurn> p=plan(1,row);
        LiftTurn t=LiftPlan.swap(p,swap(p.get(0).id,to),true,9,new boolean[0],MOVES::get).get(0);
        JSONObject info=LiftPayload.info(who(1,detail(row)),0,t.recipe,t.rows[0],t);
        assertEquals("saved as it was played",info.optInt("prescribedReps")+" "+info.optInt("prescribedDuration"),t.goal+" "+(t.kind==LiftTurn.Kind.FLOOR && t.goal==0 && info.optInt("prescribedDuration")==0?0:t.seconds));
        return t.goal+" "+t.seconds+" "+t.kind+" "+t.planned.ecc+" "+t.planned.chains+" "+t.planned.spotter+" "+info.getBoolean("spotter")+" "+info.getBoolean("dropSet");
    }
    /** What an exchanged set keeps of its goal and its modes. */
    @Test public void anotherMovementTakesTheGoalAndTheModesItCan() throws Exception {
        move("turns",true,false,"isAlternating",true);
        assertEquals("both arms: twice as many","16 0 REPS 0.0 0.0 2 true false",played(row("a","press",8,0,"spotter",true),"turns"));
        assertEquals("the spotter is not for this one","10 0 REPS 0.0 0.0 0 false false",played(row("a","press",10,0,"spotter",true),"plain"));
        assertEquals("8 0 REPS 0.0 0.25 0 false false",played(row("a","turns",16,0,"chains",true),"press"));
        assertEquals("from the clock to reps","8 0 REPS 0.0 0.0 2 true false",played(row("a","plank",0,40),"press"));
        assertEquals("0 30 FLOOR 0.0 0.0 0 false false",played(row("a","press",10,0,"spotter",true),"plank"));
        assertEquals("a clock stays a clock","0 45 TIMED 0.0 0.0 0 false false",played(row("a","press",0,45),"turns"));
        assertEquals("no drop set there, and no spotter instead","10 0 REPS 0.0 0.0 0 false false",played(row("a","press",10,0,"dropSet",true),"plain"));
        List<LiftTurn> p=plan(1,row("a","press",8,0,"spotter",true)),q=LiftPlan.swap(p,swap(1,"turns"),true,9,new boolean[0],MOVES::get),
                r=LiftPlan.swap(q,swap(9,"plank"),true,10,new boolean[0],MOVES::get),back=LiftPlan.swap(r,swap(10,"press"),true,11,new boolean[0],MOVES::get);
        assertEquals("always from the planned set","16 30 8",q.get(0).goal+" "+r.get(0).seconds+" "+back.get(0).goal);
        assertNull(back.get(0).played);assertEquals(LoadSpec.SPOTTER,back.get(0).planned.spotter);
        assertEquals(16,LiftJson.turn(new JSONObject(LiftJson.turn(q.get(0)).toString())).row().getInt("prescribedReps"));
    }
    @Test public void swapBetweenMachineAndFloorForTwo() throws Exception {
        List<LiftTurn> p=plan(2,row("a","press",10,0),row("b","row",10,0));
        List<LiftTurn> q=LiftPlan.swap(p,swap(p.get(0).id,"plank"));
        assertEquals("a:* b:0:0 b:0:1 b:1:0 b:1:1",order(q));assertNotNull(q.get(0).rows[0]);assertNotNull(q.get(0).rows[1]);
        assertEquals("a:0 a:1 b:0:0 b:0:1 b:1:0 b:1:1",order(LiftPlan.swap(q,swap(q.get(0).id,"bar"))));
        p.get(2).status=LiftTurn.Status.DONE;                 // first side of the first lifter
        assertEquals("a:0 a:1 b:0:0 b:0 b:1",order(LiftPlan.swap(p,swap(p.get(3).id,"press"))));
        move("other",true,true);
        assertEquals("a:0 a:1 b:0:0 b:0:1 b:1:0 b:1:1",order(LiftPlan.swap(p,swap(p.get(3).id,"other"))));
    }
    @Test public void joinFromTheFirstSetNobodyBegan() throws Exception {
        List<LiftTurn> p=plan(1,row("a","press",10,0),row("r",REST,0,30),row("b","row",10,0),row("c","row",8,0),row("s",REST,0,30),row("d","plank",0,30));
        p.get(0).status=p.get(1).status=p.get(2).status=LiftTurn.Status.DONE;   // b: first side only
        List<LiftTurn> q=LiftPlan.join(p,who(2,null));
        assertEquals("a:0 r:* b:0:0 b:0:1 c:0:0 c:0:1 c:1:0 c:1:1 d:*",order(q));
        assertNotNull(q.get(8).rows[1]);assertEquals(2,q.get(0).rows.length);assertNull(q.get(1).rows[1]);
        assertNull(q.get(6).rows[0]);assertNotNull(q.get(6).rows[1]);
        assertEquals("a:0 a:1",order(LiftPlan.join(plan(1,row("a","press",10,0)),who(2,null))));
    }
}
