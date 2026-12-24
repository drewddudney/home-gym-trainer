package app.homegym;
import static org.junit.Assert.*;
import org.json.JSONObject;
import org.junit.*;
import java.util.*;
import app.homegym.LiftView.Stage;
/** Weight safety at the edges: kills, hand-overs and exchanges at a bad moment. */
public class LiftReviewTest {
    @Before @After public void clean(){Records.forget();}
    static JSONObject row(String id,String m,int reps,int sec,Object... more) throws Exception {return LiftPlanTest.row(id,m,reps,sec,more);}
    /** Two people. The app dies in the very first set, after its last rep. Ann reopens it and taps Resume. */
    @Test public void killInTheFirstSetThenHandOver() throws Exception {
        LiftSessionTest.Rig r=new LiftSessionTest.Rig(2,row("a","press",3,0),row("b","press",3,0)).start();
        assertEquals("READY a:0",r.at());
        r.m.weightOn();List<RepResult> reps=new ArrayList<>();
        for(int i=0;i<3;i++){r.run(2000);r.m.rep();reps.add(r.v.graph.get(r.v.graph.size()-1));}
        JSONObject o=r.reopened(r.v.turn,reps);
        LiftSessionTest.Rig n=new LiftSessionTest.Rig(2,row("a","press",3,0),row("b","press",3,0));
        n.s=LiftSession.restore(o,n.m,n,n);n.run(500);n.m.log.clear();
        assertEquals(Stage.PAUSED,n.v.stage);assertEquals(0,n.v.turn.lifter);
        n.act(LiftIntent.Kind.RESUME);n.run(300);
        assertEquals("Bob's weight must wait for the hand-over","HANDOVER a:1 []",n.at()+" "+(n.v.stage==Stage.HANDOVER?"[]":n.motor()));
    }
    /** The same a set later is fine: the checkpoint knows who lifted last. */
    @Test public void killLaterThenHandOver() throws Exception {
        LiftSessionTest.Rig r=new LiftSessionTest.Rig(2,row("a","press",3,0),row("b","press",3,0)).start();
        r.set(3);r.run(6000);assertEquals("READY a:1",r.at());r.set(3);r.run(6000);assertEquals("READY b:0",r.at());
        r.m.weightOn();List<RepResult> reps=new ArrayList<>();
        for(int i=0;i<3;i++){r.run(2000);r.m.rep();reps.add(r.v.graph.get(r.v.graph.size()-1));}
        JSONObject o=r.reopened(r.v.turn,reps);
        LiftSessionTest.Rig n=new LiftSessionTest.Rig(2,row("a","press",3,0),row("b","press",3,0));
        n.s=LiftSession.restore(o,n.m,n,n);n.run(500);
        n.act(LiftIntent.Kind.RESUME);n.run(300);
        assertEquals("HANDOVER b:1",n.at());
    }
    /** The app dies between "Bob has left" and the next checkpoint, and Bob's set was the current one. */
    @Test public void killAsSomebodyLeaves() throws Exception {
        LiftSessionTest.Rig r=new LiftSessionTest.Rig(2,row("a","press",3,0),row("b","press",3,0)).start();
        r.set(3);r.run(6000);assertEquals("READY a:1",r.at());
        JSONObject o=r.reopened(null,null);
        o.put("gone",new org.json.JSONArray().put(false).put(true));     // LiftStore.read: whose activity has ended is gone
        LiftSessionTest.Rig n=new LiftSessionTest.Rig(2,row("a","press",3,0),row("b","press",3,0));
        n.s=LiftSession.restore(o,n.m,n,n);n.run(500);n.m.log.clear();
        n.act(LiftIntent.Kind.RESUME);n.run(6000);
        assertEquals("a set of Ann, not the weight of Bob who has left: "+n.at()+" "+n.motor(),0,n.v.turn.lifter);
    }
    /** From the wrist: pause and resume in TROUBLE. The page with the reason stays, and only a tap at the trainer goes on, also
     *  when the app was in the background or closed meanwhile. */
    @Test public void theWristDoesNotGetRoundTheTroublePage() throws Exception {
        for(boolean lost:new boolean[]{false,true})for(boolean restart:new boolean[]{false,true}) {
            LiftSessionTest.Rig r=two();
            r.lift(1,false);
            if(lost){r.m.dead=false;r.m.trouble(LiftState.Phase.LOST,"Trainer connection lost");}
            else r.m.trouble(LiftState.Phase.FAULT,"Cable tension lost");
            r.run(2000);assertEquals("TROUBLE a:0",r.at());
            if(lost){r.off();r.m.trouble(LiftState.Phase.NEUTRAL,"");r.run(500);assertEquals("back by itself, but not read","TROUBLE a:0",r.at());}
            r.s.act(wrist(LiftIntent.Kind.PAUSE));r.run(300);r.s.act(wrist(LiftIntent.Kind.RESUME));r.run(300);assertEquals("TROUBLE a:0",r.at());
            r.s.act(new LiftIntent(LiftIntent.Kind.PAUSE,LiftState.Who.APP,-1,0,0,null));r.run(300);assertEquals("PAUSED a:0",r.at());
            if(restart) {
                JSONObject o=r.reopened(null,null);
                r=new LiftSessionTest.Rig(1,row("a","press",3,0),row("b","press",3,0));
                r.s=LiftSession.restore(o,r.m,r,r);r.run(500);
            }
            r.m.log.clear();
            r.s.act(wrist(LiftIntent.Kind.RESUME));r.run(2500);
            assertEquals("PAUSED a:0 []",r.at()+" "+r.motor());assertTrue(r.v.unread);
            r.s.act(wrist(LiftIntent.Kind.RESUME));assertEquals(LiftSession.TAP_THERE,r.v.notice);
            r.act(LiftIntent.Kind.RESUME);r.run(1000);
            assertFalse(r.v.unread);assertTrue(r.at(),r.v.mayTurnOn);
            r.s.act(wrist(LiftIntent.Kind.PAUSE));r.run(300);r.s.act(wrist(LiftIntent.Kind.RESUME));r.run(1000);
            assertTrue("an ordinary pause is the wrist's too",r.v.mayTurnOn);
        }
    }
    /** A tap that could not go on yet has not ended the trouble either. */
    @Test public void aRefusedTapLeavesTheTroubleUnread() throws Exception {
        LiftSessionTest.Rig r=two();
        r.lift(1,true);r.m.trouble(LiftState.Phase.LOST,"Trainer connection lost");r.run(2000);assertEquals("TROUBLE a:0",r.at());
        r.act(LiftIntent.Kind.RESUME);assertEquals("TROUBLE a:0",r.at());assertTrue(r.v.unread);
    }
    private static LiftIntent wrist(LiftIntent.Kind k){return new LiftIntent(k,LiftState.Who.WATCH,0,0,0,null);}
    private static LiftSessionTest.Rig two() throws Exception {return new LiftSessionTest.Rig(1,row("a","press",3,0),row("b","press",3,0)).start();}

    /** Answers of the server while 5 lb is offered: none of them reaches a hand that is about to press for 5 lb. */
    @Test public void aRiseGoesThroughFivePounds() throws Exception {
        LiftSessionTest.Rig r=two();
        r.s.guessed(1,30);assertEquals("[5 lb]",r.motor());assertEquals(300,r.v.weight);assertFalse(r.v.mayTurnOn);
        r.run(300);r.s.suggested(1,60);r.run(500);assertEquals("the second answer waits as well","[]",r.motor());assertEquals(600,r.v.weight);
        r.run(300);assertEquals("[load 1 600]",r.motor());assertEquals("[WEIGHT_SET]",r.cues());assertTrue(r.v.mayTurnOn);
        r.run(5000);r.s.suggested(1,60);r.run(1000);assertEquals("once","[][]",r.motor()+r.cues());
        r.s.suggested(1,40);assertEquals("less may come at once","[load 1 400]",r.motor());r.run(1000);assertEquals("[]",r.motor());
        r.s.suggested(1,50);r.run(200);r.s.suggested(1,45);r.run(300);assertEquals("a smaller second answer is still a rise","[5 lb]",r.motor());
        r.run(300);assertEquals("[load 1 450]",r.motor());
        r.s.suggested(1,50);r.act(LiftIntent.Kind.STEP_WEIGHT,1);assertEquals("a weight set by hand is what somebody wants now","[5 lb, load 1 510]",r.motor());
    }
    /** What was asked for before the page of the workout opened costs no time. */
    @Test public void knownWeightsAreLoadedAtOnce() throws Exception {
        JSONObject[] rows={row("a","press",3,0),row("b","press",3,0)};
        List<LiftTurn> turns=LiftPlanTest.plan(1,rows);
        for(LiftTurn t:turns)t.suggested=60;               // LiftFlow.start() does this with what the page showed
        LiftSessionTest.Rig r=new LiftSessionTest.Rig(LiftPlanTest.who(1,LiftPlanTest.detail(rows)),turns);
        r.s.start();assertEquals("[open, load 1 600]",r.motor());
        r=new LiftSessionTest.Rig(1,row("a","press",3,0),row("b","press",3,0));
        r.s.start();r.s.suggested(1,60);assertEquals("nothing was offered yet","[open, load 1 50, load 1 600]",r.motor());
    }
    /** A pause, a next set or a fault while the higher weight waits: it does not come later by itself. */
    @Test public void aWaitingRiseEndsWithItsMoment() throws Exception {
        LiftSessionTest.Rig r=two();r.s.suggested(1,60);r.act(LiftIntent.Kind.PAUSE);r.run(3000);assertEquals("[5 lb, 5 lb]",r.motor());
        r.act(LiftIntent.Kind.RESUME);r.run(1000);assertEquals(600,r.m.spec.base);
        r=two();r.s.suggested(1,60);r.m.trouble(LiftState.Phase.LOST,"Trainer connection lost");r.run(3000);
        assertEquals("TROUBLE a:0",r.at());assertFalse(r.motor().contains("load"));
        LiftSessionTest.Rig p=new LiftSessionTest.Rig(2,row("a","press",3,0),row("b","press",3,0)).start();
        p.set(3);p.run(6000);assertEquals("READY a:1",p.at());p.motor();p.s.suggested(2,60);p.act(LiftIntent.Kind.JUMP,3);p.run(8000);assertEquals("READY b:0",p.at());
        assertFalse(p.at()+p.v.weight,p.m.spec.base==600);
    }
    /** No way of making a setting may go above the owner's limit. */
    @Test public void limitHoldsForEveryRule() throws Exception {
        long n=0;double[] ch={0,.05,.1,.25,.5,.75,1},e={0,.05,.1,.25,.4,.6};
        for(int cap=50;cap<=1000;cap+=cap<300?5:35)for(boolean bar:new boolean[]{false,true})for(double c:ch)for(double x:e)for(int help:new int[]{0,1,2,4})for(int flex=0;flex<2;flex++) {
            Modes m=flex==1?(c>.6?null:new Modes(0,0,c,2,help)):new Modes(x,c,0,0,help);if(m==null)continue;
            for(int reps:new int[]{0,1,2,3,8,20})for(double lb:new double[]{-1,.5,5,7.5,24.5,25,25.5,40,99.5,100,240}) {
                LoadSpec s=WeightRule.spec(lb,reps,m,bar,cap);n++;assertTrue(cap+" "+lb+" "+s.peak(),s.peak()<=Math.max(cap,50));
                LoadSpec up=WeightRule.step(s,m,bar,3,cap);assertTrue(up.peak()<=Math.max(cap,50));
                assertTrue(WeightRule.at((int)(Math.max(lb,5)*10),m,bar,cap).peak()<=Math.max(cap,50));
            }
        }
        assertTrue(n>1000000);
    }
    /** A weight set by hand and the modes: the whole effort stays, back and forth, also at the limit. */
    @Test public void effortStays() throws Exception {
        for(int cap:new int[]{50,100,250,1000})for(int reps:new int[]{3,8,12})for(int lb=5;lb<=100;lb+=5) {
            LiftSessionTest.Rig r=new LiftSessionTest.Rig(1,row("a","press",reps,0),row("b","press",reps,0));r.m.cap=cap;r.start();
            r.act(LiftIntent.Kind.SET_WEIGHT,lb*10);r.run(500);int was=r.v.turn.spec.base;double effort=WeightRule.total(r.v.turn.spec,reps);
            Modes[] all={new Modes(.25,0,0,0,2),new Modes(.25,.25,0,0,2),new Modes(0,1,0,0,1),new Modes(0,0,.6,2,0),new Modes(0,0,0,0,4),new Modes(0,0,0,0,0)};
            for(Modes m:all) {
                r.s.act(new LiftIntent(LiftIntent.Kind.MODES,LiftState.Who.SCREEN,-1,0,0,m));r.run(400);
                LoadSpec s=r.v.turn.spec;
                assertTrue("limit",s.peak()<=Math.max(cap,50));
                assertTrue(lb+" lb, "+reps+" reps, limit "+cap+": "+effort+" became "+WeightRule.total(s,reps),WeightRule.total(s,reps)<=effort+1.01 || s.base==50);
                assertEquals("the board holds what is shown",s,r.m.spec);
            }
            assertEquals(was,r.v.turn.spec.base);
        }
    }
    /** Free lift, one person, weight on without a rep, and "next" (the skip button of the watch). */
    @Test public void freeLiftNextWithWeightOnBeforeTheFirstRep() throws Exception {
        LiftSessionTest.Rig r=FreeLiftTest.rig(1,FreeLift.HANDLE);r.s.start();r.run(1000);
        r.act(LiftIntent.Kind.STEP_WEIGHT,20);r.run(500);assertEquals(250,r.v.weight);
        r.m.weightOn();r.run(1000);assertEquals(Stage.LIFTING,r.v.stage);
        r.s.act(new LiftIntent(LiftIntent.Kind.NEXT,LiftState.Who.WATCH,0,r.v.token,0,null));r.run(3000);
        assertFalse(r.v.weightOn);
        assertEquals("weight is off, so the set waits for a press",Stage.READY,r.v.stage);assertTrue(r.v.mayTurnOn);
    }
    /** The same with "jump" to a turn that is the current one, or done. */
    @Test public void jumpToTheSameSetWithWeightOn() throws Exception {
        LiftSessionTest.Rig r=new LiftSessionTest.Rig(1,row("a","press",3,0),row("b","press",3,0)).start();
        r.m.weightOn();r.run(1000);r.act(LiftIntent.Kind.JUMP,r.v.token);r.run(3000);
        assertEquals("READY a:0",r.at());assertTrue(r.v.mayTurnOn);
        r.lift(1,false);r.act(LiftIntent.Kind.JUMP,r.v.token);r.run(500);
        assertEquals("a wish that changes nothing is a weight-off like any other","SHORT a:0",r.at());assertEquals(1,r.v.reps);
        r.m.weightOn();for(int i=0;i<2;i++){r.run(2000);r.m.rep();}r.act(LiftIntent.Kind.JUMP,r.v.token);r.run(500);
        assertEquals("GAP b:0",r.at());
        r.run(5000);r.m.weightOn();r.run(500);r.act(LiftIntent.Kind.JUMP,1);r.run(500);assertEquals("a done set is not done again this way","READY b:0",r.at());assertTrue(r.v.mayTurnOn);
    }
    /** What follows: reps with weight on that nobody counts. */
    @Test public void freeLiftRepsAfterThatAreLost() throws Exception {
        LiftSessionTest.Rig r=FreeLiftTest.rig(1,FreeLift.HANDLE);r.s.start();r.run(1000);
        r.m.weightOn();r.run(1000);r.act(LiftIntent.Kind.NEXT);r.run(3000);
        r.set(6);r.run(500);
        assertEquals("a set of 6",6,r.v.turns.get(0).reps());
    }
    /** Percent and light: never more than asked, and the way back. (A5) */
    @Test public void lightNeverRaises() throws Exception {
        for(int percent:new int[]{50,70,80,85,90,100,110}) {
            LiftSessionTest.Rig r=new LiftSessionTest.Rig(1,row("a","press",10,0,"weightPercentage",percent),row("b","press",10,0,"weightPercentage",percent));
            r.start();for(LiftTurn t:new ArrayList<>(r.v.turns))r.s.suggested(t.id,60d*percent/100);r.run(1000);
            int was=r.v.weight;r.s.light("press",true);r.run(500);int light=r.v.weight;
            assertTrue(percent+": "+was+" to "+light,light<=was);assertEquals(light,r.m.spec.base);
            r.s.light("press",true);assertEquals("twice is once",light,r.v.weight);
            r.s.light("press",false);r.run(1000);assertEquals(r.v.weight,r.m.spec.base);assertTrue(percent+": back to "+was+", is "+r.v.weight,Math.abs(r.v.weight-was)<=10);
        }
    }
}
