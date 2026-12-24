package app.homegym;

import static org.junit.Assert.*;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import app.homegym.LiftView.Stage;

/** Free lift through the real session, with the hand-moved clock of LiftSessionTest. */
public class FreeLiftTest {
    private static final Map<String,JSONObject> MOVES=new HashMap<>(LiftPlanTest.MOVES);
    static {
        try {MOVES.put(FreeLift.HANDLE,LiftPlanTest.move("any",true,false,"isGeneric",true));}
        catch(Exception e){throw new AssertionError(e);}
        LiftPlanTest.MOVES.remove("any");
    }
    @Before @After public void clean(){Records.forget();}
    static Household.Member person(int i){return new Household.Member("p"+i,"u"+i,new String[]{"Ann","Bob"}[i],0,null,java.util.Collections.<Model.Plan>emptyList(),java.util.Collections.<Model.Record>emptyList());}
    static LiftSessionTest.Rig rig(int people,String move) throws Exception {
        Household.Member[] who=new Household.Member[people];
        for(int i=0;i<people;i++)who[i]=person(i);
        Workout w=FreeLift.workout(who,1000,true);
        return new LiftSessionTest.Rig(w,FreeLift.first(w,move,MOVES));
    }
    private static String rows(LiftSessionTest.Rig r) throws Exception {
        StringBuilder b=new StringBuilder();
        for(LiftTurn t:r.v.turns)b.append(b.length()>0?" ":"").append(t.movementId.length()>9?"any":t.movementId).append(t.lifter).append(t.side<0?"":":"+t.side)
                .append('/').append(t.block).append('.').append(t.set).append(t.status==LiftTurn.Status.DONE?"+"+t.reps():t.status==LiftTurn.Status.SKIPPED?"-":"?");
        return b.toString();
    }
    private static LiftIntent swap(String to) throws Exception {
        LiftPlan.Swap s=new LiftPlan.Swap();s.movementId=to;s.movement=MOVES.get(to);
        return new LiftIntent(LiftIntent.Kind.SWAP,LiftState.Who.SCREEN,-1,0,0,s);
    }

    @Test public void nothingIsStoredBeforeTheFirstWeight() throws Exception {
        LiftSessionTest.Rig r=rig(1,FreeLift.HANDLE);
        r.s.start();r.run(5000);
        assertEquals(Stage.READY,r.v.stage);assertTrue(r.v.mayTurnOn);assertEquals(0,r.v.goal);assertEquals(50,r.v.weight);
        assertEquals("[]",r.log());assertNull(r.saved);
        r.act(LiftIntent.Kind.NEXT);r.run(500);assertEquals("nothing to skip","any0/1.1?",rows(r));
        r.act(LiftIntent.Kind.STEP_WEIGHT,7);r.run(500);
        assertEquals("the board holds what the screen shows",120,r.v.weight);assertEquals(120,r.m.spec.base);
        r.act(LiftIntent.Kind.FINISH);
        assertEquals("[]",r.log());assertEquals(Stage.FINISHED,r.v.stage);assertTrue(r.m.log.toString().endsWith("5 lb]"));
    }
    @Test public void setsFollowAsLongAsSomebodyLifts() throws Exception {
        LiftSessionTest.Rig r=rig(1,FreeLift.HANDLE);
        r.s.start();r.run(60000);
        r.act(LiftIntent.Kind.STEP_WEIGHT,20);r.run(500);r.log();
        long at=r.wall();
        r.set(8);
        assertTrue("the workout began with the weight",Math.abs(r.w.beganWallMs-at)<1000 || r.v.workout.beganWallMs>=at-1000);
        assertTrue(r.v.sessionMs<20000);
        assertEquals("an open set is over when the weight goes off",Stage.GAP,r.v.stage);
        assertEquals("any0/1.1+8 any0/1.2?",rows(r));assertEquals(250,r.v.weight);
        String log=r.log();assertTrue(log,log.contains("set 1 8") && log.contains("add 2"));
        r.run(6000);assertEquals(Stage.READY,r.v.stage);
        r.act(LiftIntent.Kind.STEP_WEIGHT,-3);r.run(300);
        r.set(5);r.run(200);
        assertEquals("any0/1.1+8 any0/1.2+5 any0/1.3?",rows(r));assertEquals("the weight really used",220,r.v.weight);
        r.act(LiftIntent.Kind.FINISH);
        assertEquals("any0/1.1+8 any0/1.2+5 any0/1.3-",rows(r));
        assertTrue(r.log().endsWith("finish 0 null]"));
        LiftTurn a=r.v.turns.get(0),b=r.v.turns.get(1);
        assertNotEquals(a.setId,b.setId);assertEquals(a.setId,a.recipe.getString("id"));
        assertEquals(1,b.recipe.getInt("sortOrder"));assertEquals(2,b.recipe.getInt("repetition"));assertFalse(b.recipe.getBoolean("blockStart"));
    }
    @Test public void anotherMovementIsANewBlock() throws Exception {
        LiftSessionTest.Rig r=rig(1,"press");
        r.s.start();r.run(500);
        r.s.act(swap("bar"));assertEquals("nothing lifted yet: still the first block","bar0/1.1?",rows(r));assertEquals("[]",r.log());
        r.run(500);r.set(6);r.log();
        r.s.act(swap("row"));
        assertEquals("bar0/1.1+6 row0:0/2.1? row0:1/2.1?",rows(r));assertTrue(r.v.turns.get(0).originalMovementId.isEmpty());
        assertEquals("",r.v.turns.get(1).originalMovementId);
        r.run(500);assertTrue(r.v.mayTurnOn);r.set(6);r.run(6000);r.set(5);
        assertEquals("both sides again","bar0/1.1+6 row0:0/2.1+6 row0:1/2.1+5 row0:0/2.2? row0:1/2.2?",rows(r));
        r.run(6000);r.act(LiftIntent.Kind.STEP_WEIGHT,7);int now=r.v.weight;
        r.s.act(swap("bar"));assertEquals("5 lb per arm as before",100,r.v.weight);r.s.act(swap("row"));assertNotEquals("not lifted with the new weight",now,r.v.weight);
        r.s.act(swap("plank"));assertTrue(r.v.notice,r.v.notice.contains("weight"));
        r.run(6000);r.m.weightOn();r.s.act(swap("press"));assertTrue(r.v.notice.contains("off"));
    }
    @Test public void twoPeopleTakeTurns() throws Exception {
        LiftSessionTest.Rig r=rig(1,"press");
        r.s.start();r.run(500);
        r.s.act(new LiftIntent(LiftIntent.Kind.JOIN,LiftState.Who.SCREEN,-1,0,0,person(1)));
        assertEquals("press0/1.1? press1/1.1?",rows(r));assertEquals("[]",r.log());
        r.act(LiftIntent.Kind.STEP_WEIGHT,10);r.run(300);r.set(5);
        r.run(8000);assertEquals(1,r.v.lifter);assertEquals("his own weight",50,r.v.weight);
        r.set(4);
        assertEquals("press0/1.1+5 press1/1.1+4 press0/1.2? press1/1.2?",rows(r));
        r.run(8000);assertEquals(0,r.v.lifter);assertEquals(150,r.v.weight);
        r.act(LiftIntent.Kind.NEXT);r.run(8000);assertEquals("one may leave a set out",1,r.v.lifter);
        r.s.act(new LiftIntent(LiftIntent.Kind.LEAVE,LiftState.Who.SCREEN,1,0,0,null));
        assertEquals("press0/1.1+5 press1/1.1+4 press0/1.2- press1/1.2- press0/1.3?",rows(r));
        r.run(8000);assertEquals(0,r.v.lifter);assertEquals(150,r.v.weight);assertTrue(r.v.mayTurnOn);
    }
    @Test public void aHoldHasNoReps() throws Exception {
        LiftSessionTest.Rig r=rig(1,"hold");
        r.s.start();r.run(500);
        r.m.weightOn();r.run(9000);r.off();r.run(LiftSession.SHORT_MS+200);
        assertEquals("hold0/1.1+0 hold0/1.2?",rows(r));
    }
    @Test public void reopened() throws Exception {
        LiftSessionTest.Rig r=rig(1,"press");
        r.s.start();r.run(500);r.set(5);r.run(6000);r.w=r.v.workout;
        LiftSessionTest.Rig b=rig(1,"press");
        b.s=LiftSession.restore(r.reopened(null,null),b.m,b,b);
        b.run(500);b.act(LiftIntent.Kind.RESUME);b.run(500);
        assertEquals("press0/1.1+5 press0/1.2?",rows(b));assertTrue(b.v.mayTurnOn);
        b.set(3);assertEquals("press0/1.1+5 press0/1.2+3 press0/1.3?",rows(b));
        assertFalse(b.log().contains("begin"));
    }
    @Test public void reopenedAfterAKillInTheFirstSet() throws Exception {
        LiftSessionTest.Rig r=rig(1,"press");
        r.s.start();r.run(500);r.act(LiftIntent.Kind.STEP_WEIGHT,7);r.run(500);r.lift(3,false);r.w=r.v.workout;
        assertNotNull("known from the first weight on",r.saved);
        LiftSessionTest.Rig b=rig(1,"press");b.now=r.now+3000;
        b.s=LiftSession.restore(r.reopened(r.v.turn,r.m.done),b.m,b,b);
        b.run(500);b.act(LiftIntent.Kind.RESUME);b.run(500);
        assertEquals("three reps stay, the set is over: nobody holds the handle any more","press0/1.1+3 press0/1.2?",rows(b));
        assertEquals("the weight really used",120,b.v.weight);
    }
    /** A press at Home opens it: the next one must not find the weight of last time before anybody has read it. */
    @Test public void anyMovementStartsAtFivePounds() throws Exception {
        Records.forget();
        for(String move:new String[]{FreeLift.HANDLE,"press"}) {
            LiftSessionTest.Rig r=rig(1,move);
            r.s.start();r.run(500);r.act(LiftIntent.Kind.STEP_WEIGHT,17);r.run(300);r.set(5);r.act(LiftIntent.Kind.FINISH);
            assertEquals("FINISHED",r.v.stage.name());
            LiftSessionTest.Rig n=rig(1,move);
            n.s.start();n.run(500);n.s.suggested(n.v.turn.id,60);n.run(1000);
            boolean any=move.equals(FreeLift.HANDLE);
            assertEquals(move,any?50:600,n.v.weight);assertEquals("the board holds what is shown",any?50:600,n.m.spec.base);
            assertEquals(any?0:1,n.asked.size());
            if(any){n.s.act(swap("press"));assertEquals("a movement with a name has a last time only where it was lifted",50,n.v.weight);}
        }
        assertEquals("the last time",220,start("press"));
        assertEquals(50,start(FreeLift.HANDLE));
        Records.forget();
    }
    private static int start(String move) throws Exception {LiftSessionTest.Rig r=rig(1,move);r.s.start();r.away();r.run(500);return r.v.weight;}
    @Test public void unknownMovementIsRefused() throws Exception {
        Workout w=FreeLift.workout(new Household.Member[]{person(0)},1,true);
        try{FreeLift.first(w,"nope",MOVES);fail();}catch(LiftPlan.Refused e){assertTrue(e.getMessage().contains("not in your list"));}
        try{FreeLift.first(w,"plank",MOVES);fail();}catch(LiftPlan.Refused e){assertTrue(e.getMessage().contains("weight"));}
        assertTrue(LiftPayload.free(w.detail));
        List<LiftTurn> t=FreeLift.first(w,"press",MOVES);
        assertEquals(LoadSpec.SPOT_OFF,t.get(0).modes.spotter);assertTrue(t.get(0).openEnded);
        JSONObject info=LiftPayload.info(w,0,t.get(0).recipe,t.get(0).rows[0],t.get(0));
        assertFalse(info.has("prescribedReps"));assertEquals(0,info.getInt("repetitionTotal"));assertTrue(info.getBoolean("spotter"));
    }
}
