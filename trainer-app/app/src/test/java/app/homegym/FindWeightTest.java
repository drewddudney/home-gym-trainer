package app.homegym;

import static org.junit.Assert.*;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import app.homegym.LiftIntent.Kind;
import app.homegym.LiftSessionTest.Rig;

/** The weight test for a movement nobody knows a weight for, with the real LiftSession. */
public class FindWeightTest {
    @Before @After public void clean(){Records.forget();}
    private static JSONObject row(String id,String move,int reps,Object... more) throws Exception {return LiftPlanTest.row(id,move,reps,0,more);}
    /** Three sets, and the server knows nothing. */
    private static Rig rig() throws Exception {
        Rig r=new Rig(1,row("a","press",10),row("b","press",10),row("c","bar",10)).start();
        r.silent();r.run(200);r.m.log.clear();
        return r;
    }
    private static void say(Rig r,int answer) throws Exception {r.act(Kind.TEST,answer);r.run(300);}

    @Test public void climbsAndSavesOnlyTheRealSet() throws Exception {
        Rig r=rig();
        assertTrue(WeightTest.offered(r.v));assertEquals("Find My Weight",LiftHud.Face.of(r.v,r.now).pill);assertEquals(10,r.v.goal);
        say(r,WeightTest.START);
        assertEquals("the goal of a try",3,r.v.goal);assertEquals(50,r.v.turn.spec.base);assertEquals("nothing is loaded or turned on by the tap","[]",r.motor());
        r.cues();
        r.set(3);
        assertEquals("[WEIGHT_ON, TWO_LEFT, ONE_LEFT, GOAL, WEIGHT_OFF]",r.cues());
        assertEquals("READY a:0",r.at());assertEquals("no clock runs while the person thinks",0,r.v.clockEndsMs);
        r.run(60000);assertEquals("READY a:0",r.at());
        say(r,WeightTest.FAR);
        assertEquals(150,r.v.turn.spec.base);assertEquals("a fresh try",0,r.v.reps);assertFalse(r.v.weightOn);assertTrue(r.v.mayTurnOn);
        r.set(3);say(r,WeightTest.LIGHT);assertEquals(200,r.v.turn.spec.base);
        r.set(3);say(r,WeightTest.HEAVY);
        assertEquals("between the last two, in whole pounds",170,r.v.turn.spec.base);assertEquals(WeightTest.FOUND,r.v.turn.test);assertEquals("the real goal again",10,r.v.goal);
        say(r,WeightTest.USE);assertEquals(WeightTest.NONE,r.v.turn.test);assertEquals("Start when ready",LiftHud.Face.of(r.v,r.now).message);
        assertFalse("weight came on only by the handle: "+r.m.log,r.m.log.toString().contains("on "));
        r.set(10);
        assertEquals("a+10 b?0 c?0",r.rows());
        LiftTurn done=r.v.turns.get(0),later=r.v.turns.get(1);
        assertEquals(1,done.parts.size());assertEquals(170,done.parts.get(0).spec.base);
        for(RepResult x:done.parts.get(0).reps)assertEquals(17,x.base,0);
        assertEquals("the next set of it goes on with that weight",170,later.spec.base);assertEquals(WeightTest.NONE,later.test);
        assertEquals("the light tries are not in the total",170,r.v.volume[0]);
        r.run(6000);assertFalse(WeightTest.offered(r.v));
        r.act(Kind.NEXT);r.run(6000);
        assertEquals("READY c:0",r.at());assertTrue("another movement",WeightTest.offered(r.v));
        assertEquals("5 lbs total is not possible: the bar takes both arms","10 lb total",WeightTest.pounds(r.v.turn.spec.base,r.v.turn));
    }
    @Test public void weightOnIsAYesToo() throws Exception {
        Rig r=rig();say(r,WeightTest.START);r.set(3);say(r,WeightTest.RIGHT);
        assertEquals(WeightTest.FOUND,r.v.turn.test);assertEquals(50,r.v.turn.spec.base);
        r.set(10);assertEquals("a+10 b?0 c?0",r.rows());assertEquals(WeightTest.NONE,r.v.turns.get(0).test);
    }
    @Test public void canBeLeftAlone() throws Exception {
        Rig r=rig();r.set(4);assertEquals("nobody asked for it: a set as always","SHORT a:0",r.at());assertEquals("Set ends in 10",LiftHud.Face.of(r.v,r.now).message.replaceAll(".* · ",""));
        r=rig();r.act(Kind.SET_WEIGHT,300);r.run(200);assertFalse("who sets a weight needs no test",WeightTest.offered(r.v));assertEquals("",LiftHud.Face.of(r.v,r.now).pill);
        r=rig();say(r,WeightTest.START);r.set(3);say(r,WeightTest.FAR);r.set(3);say(r,WeightTest.SKIP);
        assertEquals(WeightTest.LEFT,r.v.turn.test);assertEquals("the number on the dial stays",150,r.v.turn.spec.base);assertEquals(0,r.v.reps);assertEquals(10,r.v.goal);
        r.set(10);assertEquals("a+10 b?0 c?0",r.rows());
        r=rig();say(r,WeightTest.START);say(r,WeightTest.SKIP);assertFalse(WeightTest.offered(r.v));assertEquals(50,r.v.turn.spec.base);
    }
    @Test public void neverWhileWeightIsOn() throws Exception {
        Rig r=rig();say(r,WeightTest.START);r.set(3);
        r.lift(1,false);r.m.log.clear();
        for(int answer=WeightTest.START;answer<=WeightTest.SKIP;answer++)r.act(Kind.TEST,answer);
        r.run(500);
        assertEquals("[]",r.motor());assertEquals("LIFTING a:0",r.at());assertTrue(r.v.weightOn);assertEquals(50,r.v.turn.spec.base);assertEquals("Turn weight off to change",r.v.notice.substring(0,Math.min(25,r.v.notice.length())));
        r.off();
        int token=r.v.token;
        say(r,WeightTest.FAR);assertEquals(150,r.v.turn.spec.base);
        r.s.act(new LiftIntent(Kind.TEST,LiftState.Who.SCREEN,-1,token,WeightTest.FAR,null));r.run(200);
        assertEquals("a second tap on the same card does nothing",150,r.v.turn.spec.base);
    }
    @Test public void oneTryHasOneWeight() throws Exception {
        Rig r=rig();say(r,WeightTest.START);r.set(3);
        r.act(Kind.SET_WEIGHT,120);r.run(200);
        assertEquals("the dial begins the next try",0,r.v.reps);assertEquals(120,r.v.turn.spec.base);assertTrue(r.v.turn.test>0);
        r.set(3);say(r,WeightTest.RIGHT);assertEquals(120,r.v.turn.spec.base);
        r=rig();say(r,WeightTest.START);r.set(3);r.set(2);
        assertEquals("the same weight again goes on",5,r.v.reps);assertEquals("also past the goal of the set it stays open","READY a:0",r.at());
    }
    @Test public void aLateAnswerOfTheServerEndsIt() throws Exception {
        Rig r=rig();say(r,WeightTest.START);
        r.s.suggested(r.v.turn.id,30);r.run(1500);
        assertEquals(WeightTest.NONE,r.v.turn.test);assertTrue(r.v.turn.spec.base>200);assertEquals(10,r.v.goal);
        Rig known=new Rig(1,row("a","press",10)).start();
        known.s.suggested(known.v.turn.id,30);known.run(1500);assertFalse(WeightTest.offered(known.v));
        Rig waits=new Rig(1,row("a","press",10)).start();assertFalse("not before the server has said that it knows none",WeightTest.offered(waits.v));
        waits.away();waits.run(100);assertTrue("nobody can be asked, and nothing is remembered here",WeightTest.offered(waits.v));
    }
    @Test public void stopsAtWhatTheTrainerGives() throws Exception {
        Rig r=rig();r.m.cap=180;say(r,WeightTest.START);
        r.set(3);say(r,WeightTest.FAR);r.set(3);say(r,WeightTest.FAR);assertEquals(180,r.v.turn.spec.base);
        r.set(3);say(r,WeightTest.FAR);assertEquals(WeightTest.FOUND,r.v.turn.test);assertEquals(180,r.v.turn.spec.base);
    }
    @Test public void aLighterSetGetsItsShare() throws Exception {
        Rig r=new Rig(1,row("a","press",10,"weightPercentage",50),row("b","press",10)).start();r.silent();r.run(200);
        int percent=r.v.turn.percent;
        say(r,WeightTest.START);r.set(3);say(r,WeightTest.FAR);r.set(3);say(r,WeightTest.FAR);r.set(3);say(r,WeightTest.RIGHT);
        assertEquals(300*percent/100,r.v.turn.spec.base);
        say(r,WeightTest.USE);r.set(10);
        assertEquals("the full weight again",300,r.v.turns.get(1).spec.base);
    }
    @Test public void endingInTheMiddleKeepsTheLastTry() throws Exception {
        Rig r=rig();say(r,WeightTest.START);r.set(3);say(r,WeightTest.FAR);r.set(3);
        r.act(Kind.NEXT);r.run(200);
        assertEquals("a+3 b?0 c?0",r.rows());assertEquals(150,r.v.turns.get(0).parts.get(0).spec.base);assertEquals(1,r.v.turns.get(0).parts.size());
        assertEquals(150,r.v.turns.get(1).spec.base);assertEquals(10,r.v.goal);
    }
    /** The tries were whole weights, not half ones: the set after a 50 % set must not get twice the last try. */
    @Test public void leavingItOnALighterSetNeverRaisesTheNextOne() throws Exception {
        for(int percent:new int[]{50,60,80,100})for(boolean skip:new boolean[]{false,true}) {
            Rig r=new Rig(1,row("a","press",10,"weightPercentage",percent),row("b","press",10)).start();r.silent();r.run(300);
            say(r,WeightTest.START);r.set(3);say(r,WeightTest.FAR);r.set(3);say(r,WeightTest.FAR);r.set(3);
            int tried=r.m.spec.base;assertTrue(tried>100);
            if(skip){say(r,WeightTest.SKIP);assertEquals("the dial stays",tried,r.m.spec.base);r.set(10);}
            else r.act(Kind.NEXT);
            r.run(6000);
            assertEquals(percent+(skip?" skipped":" left"),"b",r.v.turn.movementId==null?"":r.v.turn==r.v.turns.get(1)?"b":"a");
            assertEquals(percent+(skip?" skipped":" left"),tried,r.m.spec.base);
            assertEquals(WeightTest.NONE,r.v.turn.test);
        }
    }
    /** The first level is the lightest there is, and a level says nothing in pounds: no test, whatever the server knows. */
    @Test public void aSpringHasNoWeightTest() throws Exception {
        LiftPlanTest.move("loops",true,false,"resistanceType","Spring","accessory","PilatesLoops").put("secondsPerRep",6);
        Rig r=new Rig(1,row("a","loops",10),row("b","loops",10)).start();r.silent();r.run(500);
        assertTrue(r.v.turn.spring());assertFalse(WeightTest.offered(r.v));
        int level=r.m.spec.level;
        for(int answer=WeightTest.START;answer<=WeightTest.SKIP;answer++){say(r,answer);assertEquals(level,r.m.spec.level);}
    }
    @Test public void survivesAPauseAndAKill() throws Exception {
        Rig r=rig();say(r,WeightTest.START);r.set(3);say(r,WeightTest.FAR);r.set(3);
        r.act(Kind.PAUSE);r.run(300);r.act(Kind.RESUME);r.run(500);
        assertEquals("READY a:0",r.at());assertEquals(3,r.v.reps);assertTrue(r.v.turn.test>0);
        Rig n=new Rig(r.w,r.v.turns);n.s=LiftSession.restore(r.reopened(null,null),n.m,n,n);n.v=n.s.view();n.act(Kind.RESUME);n.run(500);
        assertEquals("READY a:0",n.at());assertEquals(3,n.v.reps);
        say(n,WeightTest.HEAVY);assertEquals("between 5 and 15",100,n.v.turn.spec.base);assertEquals(WeightTest.FOUND,n.v.turn.test);
    }
}
