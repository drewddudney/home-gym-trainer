package app.homegym;

import static org.junit.Assert.*;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** The rule by itself and inside a workout. */
public class RecordsTest {
    @Before @After public void clean(){Records.forget();}
    private static Records.Past past(int sets,double strength,double power,double volume){return new Records.Past(sets,strength,power,volume,1000);}
    private static Records.Done set(String block,long at,double strength,double power,double volume){return new Records.Done("m",block,at,strength,power,volume);}
    private static String earned(Records.Past p,Records.Done now,boolean drop,Records.Done... earlier){return Records.earned(p,Arrays.asList(earlier),now,drop).toString();}

    @Test public void wholeNumbersAboveTheBest() {
        assertEquals("[]",earned(past(20,82,400,900),set("a",2000,82.9,400.9,900.9),false));
        assertEquals("[Strength, Power, BlockVolume]",earned(past(20,82,400,900),set("a",2000,83,401,901),false));
        assertEquals("no single from a drop set","[Power, BlockVolume]",earned(past(20,82,400,900),set("a",2000,83,401,901),true));
    }
    @Test public void theFirstFourSetsAreNoRecords() {
        assertEquals("[]",earned(past(3,0,0,0),set("a",2000,50,50,50),false));
        assertEquals("[Strength, Power, BlockVolume]",earned(past(4,0,0,0),set("a",2000,50,50,50),false));
        assertEquals("own sets count when the server has not got them","[Strength]",earned(past(3,0,60,90),set("a",3000,50,50,50),false,set("x",2000,40,40,40)));
        assertEquals("but not twice","[]",earned(past(3,0,60,90),set("a",3000,50,50,50),false,set("x",900,40,40,40)));
    }
    @Test public void earlierSetsOfTheWorkoutCount() {
        assertEquals("[]",earned(past(20,82,999,9999),set("a",3000,90.5,1,1),false,set("a",2000,90.1,1,1)));
        assertEquals("[Strength]",earned(past(20,82,999,9999),set("a",3000,91,1,1),false,set("a",2000,90.1,1,1)));
        assertEquals("other movements do not","[Strength]",earned(past(20,82,999,9999),set("a",3000,90.5,1,1),false,new Records.Done("other","a",2000,95,1,1)));
    }
    @Test public void volumeOncePerBlock() {
        Records.Past p=past(20,999,9999,1000);
        assertEquals("[]",earned(p,set("a",2000,1,1,600),false));
        assertEquals("[BlockVolume]",earned(p,set("a",3000,1,1,600),false,set("a",2000,1,1,600)));
        assertEquals("said already","[]",earned(p,set("a",4000,1,1,600),false,set("a",2000,1,1,600),set("a",3000,1,1,600)));
        assertEquals("the next block has to beat this one","[]",earned(p,set("b",4000,1,1,1100),false,set("a",2000,1,1,600),set("a",3000,1,1,600)));
        assertEquals("[BlockVolume]",earned(p,set("b",4000,1,1,1300),false,set("a",2000,1,1,600),set("a",3000,1,1,600)));
    }
    private static List<RepResult> reps(double... lb) {
        List<RepResult> all=new ArrayList<>();
        for(double x:lb){RepResult r=new RepResult();r.base=x;r.number=all.size()+1;all.add(r);}
        return all;
    }
    private static double lb(double base,int reps){return base/RepCounter.curve(reps);}
    /** Weight off, another weight, and on with the same set. */
    @Test public void eachWeightWithItsOwnRepetitions() {
        RepRules one=new RepRules(true,true,false,true,false,false,10),bar=new RepRules(true,true,false,true,false,true,10);
        assertEquals(lb(45,10),Records.single(reps(45,45,45,45,45,45,45,45,45,45),one),1e-9);
        assertEquals("six at 45, not ten",lb(45,6),Records.single(reps(30,30,30,30,45,45,45,45,45,45),one),1e-9);
        assertEquals("nine at 30 and one at 35",lb(30,10),Records.single(reps(30,30,30,30,30,30,30,30,30,35),one),1e-9);
        assertEquals("lighter for the rest: the heavy ones were lifted",lb(45,6),Records.single(reps(45,45,45,45,45,45,30,30,30,30),one),1e-9);
        assertEquals("up and down again",lb(40,5),Records.single(reps(20,40,40,40,40,40,20),one),1e-9);
        assertEquals(0,Records.single(reps(),one),0);
        assertEquals(2*Records.single(reps(30,45,45),one),Records.single(reps(30,45,45),bar),1e-9);
        List<RepResult> modes=reps(30,30,30);
        modes.get(0).ecc=20;modes.get(2).ecc=10;            // one weight: the last setting with all of them, as always
        assertEquals((30+.25*2/3*10)/RepCounter.curve(3),Records.single(modes,one),1e-9);
    }
    @Test public void aHeavierRestOfASetIsNoStrengthRecord() throws Exception {
        for(boolean change:new boolean[]{false,true}) {
            LiftSessionTest.Rig r=new LiftSessionTest.Rig(1,LiftPlanTest.row("a","press",10,0),LiftPlanTest.row("b","press",10,0));
            Records.forget();Records.learned("u0","s",stats(9,55,99999));
            r.start();
            r.act(LiftIntent.Kind.STEP_WEIGHT,change?25:40);r.run(300);
            r.m.weightOn();for(int i=0;i<4;i++){r.run(2000);r.m.rep();}
            r.off();
            if(change){assertEquals("SHORT",r.v.stage.toString());r.act(LiftIntent.Kind.STEP_WEIGHT,15);r.run(300);}
            r.m.weightOn();for(int i=0;i<6;i++){r.run(2000);r.m.rep();}
            r.off();r.run(200);
            LiftTurn t=r.v.turns.get(0);
            assertEquals(LiftTurn.Status.DONE,t.status);assertEquals(10,t.reps());assertEquals(450,t.spec.base);
            assertEquals("a single of 53, or of 60 with all ten",change?"[]":"[Strength]",t.records.toString());
            assertEquals("the next set starts where this person left the dial",450,r.v.turns.get(1).spec.base);
        }
    }
    @Test public void times() {
        assertEquals(1700000000123L,Records.time("2023-11-14T22:13:20.123Z"));assertEquals(1700000000000L,Records.time("2023-11-14T22:13:20+00:00"));
        assertEquals(1700000000000L,Records.time("2023-11-14T16:13:20.000-06:00"));assertEquals(0,Records.time(""));assertEquals(0,Records.time("soon after lunch, or so"));
    }

    private static JSONArray stats(int sets,double strength,double volume) throws Exception {
        return new JSONArray().put(new JSONObject("{\"movementId\":\"press\",\"lastPerformedDate\":\"2013-11-01T00:00:00.000Z\",\"totalSets\":"+sets
                +",\"maxOneRepMax\":{\"value\":"+strength+"},\"maxConcentricPower\":null,\"maxBlockVolume\":{\"value\":"+volume+"}}"));
    }
    /** The rig's reps weigh what is loaded: five reps of 5 lb are a single of 5.7 lb and 25 lb of volume. */
    @Test public void duringTheSetAndInTheJournal() throws Exception {
        final List<String> prs=new ArrayList<>();
        JSONObject[] rows={LiftPlanTest.row("a","press",5,0),LiftPlanTest.row("b","press",5,0),LiftPlanTest.row("c","press",5,0)};
        LiftSessionTest.Rig r=new LiftSessionTest.Rig(1,rows);
        Records.learned("u0","s",stats(9,19,40));
        r.start();
        r.act(LiftIntent.Kind.STEP_WEIGHT,13);r.run(300);
        assertTrue("18 lb for five: a single of 20.5",r.v.record);assertTrue(r.v.records.isEmpty());
        r.act(LiftIntent.Kind.STEP_WEIGHT,-1);r.run(300);assertFalse("17 lb: 19.4",r.v.record);
        r.act(LiftIntent.Kind.STEP_WEIGHT,1);r.run(300);
        r.m.weightOn();
        for(int i=1;i<=5;i++) {
            r.run(2000);r.m.rep();
            prs.add(r.v.records.toString());
        }
        assertEquals("[[], [], [BlockVolume], [BlockVolume], [Strength, BlockVolume]]",prs.toString());
        assertEquals("said once each",2,Collections.frequency(r.cues,"RECORD"));
        r.off();r.run(200);
        assertEquals("[Strength, BlockVolume]",r.v.turns.get(0).records.toString());
        assertEquals("for the cards after the set","[Strength, BlockVolume]",r.v.records.toString());assertFalse("the same weight is no news",r.v.record);
        assertEquals("[Strength, BlockVolume]",LiftJson.turn(LiftJson.turn(r.v.turns.get(0))).records.toString());
        r.run(6000);r.m.weightOn();assertTrue("until the next one is lifted",r.v.records.isEmpty());
        for(int i=0;i<5;i++){r.run(2000);r.m.rep();}
        r.off();
        assertEquals("the same again is none","[]",r.v.turns.get(1).records.toString());
    }
    @Test public void withoutNumbersThereAreNone() throws Exception {
        LiftSessionTest.Rig r=new LiftSessionTest.Rig(1,LiftPlanTest.row("a","press",5,0),LiftPlanTest.row("b","press",5,0)).start();
        r.set(5);assertEquals("[]",r.v.turns.get(0).records.toString());
    }
    @Test public void aSavedWorkoutCountsBeforeTheServerHasIt() throws Exception {
        Records.learned("u0","before",stats(9,5,20));
        LiftSessionTest.Rig r=new LiftSessionTest.Rig(1,LiftPlanTest.row("a","press",5,0)).start();
        r.set(5);assertEquals(Stage(r),"FINISHED");assertEquals("[BlockVolume]",r.v.turns.get(0).records.toString());
        Workout w=LiftPlanTest.who(1,LiftPlanTest.detail(LiftPlanTest.row("a","press",10,0)));
        LiftTurn t=LiftPlanTest.plan(1,LiftPlanTest.row("a","press",10,0)).get(0);
        assertEquals("ten reps of what was five of 5 lb",4.5,Records.guess(w,t),0);
        t.goal=5;assertEquals(5,Records.guess(w,t),0);
        t.movementId="bar";assertEquals(-1,Records.guess(w,t),0);
        LiftSessionTest.Rig again=new LiftSessionTest.Rig(1,LiftPlanTest.row("a","press",5,0)).start();
        again.w=w;again.set(5);assertEquals("its volume is known already","[]",again.v.turns.get(0).records.toString());
        // The server's own numbers take over once they are newer.
        Records.learned("u0","after",new JSONArray(stats(20,5,20).toString().replace("2013-11-01","2033-11-01")));
        LiftSessionTest.Rig last=new LiftSessionTest.Rig(1,LiftPlanTest.row("a","press",5,0)).start();
        last.set(5);assertEquals("[BlockVolume]",last.v.turns.get(0).records.toString());
    }
    /** Exchanged or joined while the server is away: the weight of the last time, each person's own. */
    @Test public void theLastWeightForSetsNobodyKnows() throws Exception {
        LiftSessionTest.Rig r=new LiftSessionTest.Rig(2,LiftPlanTest.row("a","bar",5,0)).start();
        r.act(LiftIntent.Kind.STEP_WEIGHT,30);r.run(300);r.set(5);r.run(8000);r.act(LiftIntent.Kind.STEP_WEIGHT,10);r.run(300);r.set(5);
        assertEquals("FINISHED",Stage(r));int first=r.v.turns.get(0).spec.base,second=r.v.turns.get(1).spec.base;assertTrue(first>second && second>50);
        LiftSessionTest.Rig n=new LiftSessionTest.Rig(1,LiftPlanTest.row("a","press",5,0),LiftPlanTest.row("b","press",5,0)).start();
        LiftPlan.Swap s=new LiftPlan.Swap();s.movementId="bar";s.movement=LiftPlanTest.MOVES.get("bar");
        n.s.act(new LiftIntent(LiftIntent.Kind.SWAP,LiftState.Who.SCREEN,-1,0,0,s));
        assertEquals("not before the server had its say",50,n.v.turn.spec.base);n.away();
        assertEquals(first,n.v.turn.spec.base);n.run(300);assertEquals("the board holds what the screen shows",first,n.m.spec.base);
        n.s.act(new LiftIntent(LiftIntent.Kind.JOIN,LiftState.Who.SCREEN,-1,0,0,FreeLiftTest.person(1)));n.away();
        assertEquals(second,n.v.turns.get(1).spec.base);assertEquals(1,n.v.turns.get(1).lifter);
        assertEquals("asked for all the same",2,n.asked.size());
    }
    @Test public void aDiscardedWorkoutLeavesNothing() throws Exception {
        Records.learned("u0","before",stats(9,5,20));
        LiftSessionTest.Rig r=new LiftSessionTest.Rig(1,LiftPlanTest.row("a","press",5,0),LiftPlanTest.row("b","press",5,0)).start();
        r.set(5);r.act(LiftIntent.Kind.DISCARD);
        LiftTurn t=r.v.turns.get(0);
        assertEquals(-1,Records.guess(r.w,t),0);
    }
    private static String Stage(LiftSessionTest.Rig r){return r.v.stage.name();}
}
