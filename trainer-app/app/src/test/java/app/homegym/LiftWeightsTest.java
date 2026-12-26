package app.homegym;

import static org.junit.Assert.*;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.io.IOException;
import java.util.List;
import java.util.Map;

public class LiftWeightsTest {
    private static JSONObject answer(String set,String move,int reps,int percent,double lb) throws Exception {
        return new JSONObject().put("setId",set).put("movementId",move).put("prescribedReps",reps).put("setWeightPercentage",percent)
                .put("weight",lb).put("resistanceLevel",JSONObject.NULL);
    }
    @Test public void answersReachEveryTurnOfTheirLifter() throws Exception {
        List<LiftTurn> p=LiftPlanTest.plan(2,LiftPlanTest.row("a","row",10,0,"weightPercentage",80),LiftPlanTest.row("b","press",0,30),
                LiftPlanTest.row("c","press",8,0),LiftPlanTest.row("d","plank",0,30));
        JSONArray all=new JSONArray().put(answer("a","row",10,80,50)).put(answer("b","press",9,100,41.5)).put(answer("c","row",8,100,30)).put(answer("x","press",8,100,30));
        Map<Integer,Double> got=LiftWeights.read(all,"u1",1,p);
        assertEquals("both sides, and 30 seconds count as 9 reps; another movement is no answer",3,got.size());
        for(LiftTurn t:p)if(t.lifter==1 && t.setId.equals("a"))assertEquals(40,got.get(t.id),1e-9);
        assertEquals(3,LiftWeights.read(all,"u0",0,p).size());
        all.getJSONObject(0).put("userId","u0");
        try{LiftWeights.read(all,"u1",1,p);fail();}catch(IOException right){}
        try{LiftWeights.read(new JSONObject(),"u1",1,p);fail();}catch(IOException right){}
    }
    @Test public void askSendsThePlanAsItIsPlayed() throws Exception {
        List<LiftTurn> p=LiftPlanTest.plan(1,LiftPlanTest.row("a","row",10,0),LiftPlanTest.row("b","press",8,0));
        LiftPlan.Swap s=new LiftPlan.Swap();s.fromTurn=p.get(2).id;s.movementId="hold";s.movement=LiftPlanTest.MOVES.get("hold");
        JSONObject body=LiftWeights.ask("w",LiftPlan.swap(p,s));
        assertEquals("the server refuses other keys",2,body.length());assertEquals("",body.getString("resistanceProfileVersion"));
        JSONArray rows=body.getJSONObject("workout").getJSONArray("sets");
        assertEquals(2,rows.length());assertSame("untouched rows are sent as they came",p.get(0).recipe,rows.get(0));
        JSONObject b=rows.getJSONObject(1);
        assertEquals("hold",b.getString("movementId"));assertEquals("press",b.getString("originalMovementId"));
        assertFalse(b.has("prescribedReps"));assertEquals(28,b.getInt("prescribedDuration"));
        assertEquals("the recipe itself never changes",8,p.get(2).recipe.getInt("prescribedReps"));
    }
    @Test public void sameSetAgainIsExactlyTheSameWeight() throws Exception {
        for(double[] m:new double[][]{{0,0,0},{.25,0,0},{0,.25,0},{0,0,.25},{.25,.25,0}})for(int goal:new int[]{5,10,15})for(boolean bar:new boolean[]{false,true}) {
            LiftTurn t=LiftPlanTest.plan(1,LiftPlanTest.row("a",bar?"bar":"press",goal,0)).get(0);
            Modes modes=new Modes(m[0],m[1],m[2],m[2]>0?2:0,LoadSpec.SPOTTER);
            for(int base=50;base<=1000;base+=bar?5:10) {
                t.modes=modes;t.spec=WeightRule.at(base,modes,bar,1000);
                LoadSpec before=t.spec;
                LiftWeights.carry(t,t,1000);
                assertEquals("no drift from set to set at "+base,before,t.spec);
                if(base*(1+m[0]+m[1]+m[2])<=1000)assertEquals("also when it is worked out again at "+base,before.base,LiftWeights.spec(t,1000).base,bar?5:0);
            }
        }
    }
    @Test public void plainSetsFollowTheCurveAndThePercentages() throws Exception {
        JSONArray all=TestData.read("carries.json").getJSONArray("carries");
        for(int i=0;i<all.length();i++) {
            JSONArray c=all.getJSONArray(i);
            String move=c.getInt(8)==1?"bar":"press";
            List<LiftTurn> p=LiftPlanTest.plan(1,LiftPlanTest.row("a",move,c.getInt(1),c.getInt(2),"weightPercentage",c.getInt(3)),
                    LiftPlanTest.row("b",move,c.getInt(4),c.getInt(5),"weightPercentage",c.getInt(6)));
            for(LiftTurn t:p) {
                t.rules=new RepRules(true,true,c.getInt(7)==1,true,false,c.getInt(8)==1,t.goal);
                t.modes=new Modes(0,0,0,0,LoadSpec.SPOTTER);
            }
            p.get(0).spec=new LoadSpec((int)Math.round(c.getDouble(0)*10),0,0,0,LoadSpec.SPOTTER);
            LiftWeights.carry(p.get(0),p.get(1),1000);
            assertEquals("case "+i+" "+c,c.getDouble(9),p.get(1).suggested,1e-9);
        }
        assertTrue(all.length()>=200);
    }
    @Test public void curveAndPercentage() throws Exception {
        List<LiftTurn> p=LiftPlanTest.plan(1,LiftPlanTest.row("a","press",15,0,"weightPercentage",50),LiftPlanTest.row("b","press",10,0),LiftPlanTest.row("c","press",0,35));
        p.get(0).spec=new LoadSpec(200,0,0,0,0);
        // 15 to 10 reps along .3+.7*exp(-.048609*(reps-1))
        double f=(.3+.7*Math.exp(-.048609*9))/(.3+.7*Math.exp(-.048609*14));
        LiftWeights.carry(p.get(0),p.get(1),1000);LiftWeights.carry(p.get(0),p.get(2),1000);
        assertEquals(40*f,p.get(1).suggested,.25);assertEquals((int)Math.rint(40*f)*10,p.get(1).spec.base);
        assertEquals("35 seconds are 10 reps",40*f,p.get(2).suggested,.25);
    }
    /** One set done with so many repetitions at a weight set by hand, and the weight of the next one. */
    private static double after(double lb,int done,int goal,int percent,int nextGoal,int nextPercent,double planned) throws Exception {
        List<LiftTurn> p=LiftPlanTest.plan(1,LiftPlanTest.row("a","press",goal,0,"weightPercentage",percent),LiftPlanTest.row("b","press",nextGoal,0,"weightPercentage",nextPercent));
        LiftTurn used=p.get(0),open=p.get(1);
        used.spec=new LoadSpec((int)Math.round(lb*10),0,0,0,0);used.changedByHand=true;open.suggested=planned;
        SetResult part=new SetResult();part.spec=used.spec;part.reps=new java.util.ArrayList<>();
        for(int i=0;i<done;i++)part.reps.add(new RepResult());
        used.parts.add(part);
        LiftWeights.carry(used,open,1000);
        return open.suggested;
    }
    @Test public void missedRepetitionsNeverMakeTheNextSetHeavier() throws Exception {
        assertEquals("3 of 10 at 100, then 5",100,after(100,3,10,100,5,100,80),0);
        assertTrue("all ten done: five may be heavier",after(100,10,10,100,5,100,80)>110);
        assertEquals("but no leap",115,after(100,30,30,100,1,100,80),0);
        assertTrue("more repetitions still get lighter",after(100,3,10,100,15,100,80)<100);
        assertEquals("a lighter set after it",50,after(100,3,10,100,5,50,40),0);
    }
    @Test public void aRestDoneHeavierDoesNotMakeTheNextSetHeavierStill() throws Exception {
        List<LiftTurn> p=LiftPlanTest.plan(1,LiftPlanTest.row("a","press",10,0),LiftPlanTest.row("b","press",5,0),LiftPlanTest.row("c","press",10,0));
        LiftTurn used=p.get(0);
        for(int k=0;k<2;k++) {
            SetResult part=new SetResult();part.spec=new LoadSpec(k==0?300:450,0,0,0,0);part.reps=new java.util.ArrayList<>();
            for(int i=0;i<(k==0?4:6);i++)part.reps.add(new RepResult());
            used.parts.add(part);
        }
        used.spec=used.parts.get(1).spec;used.changedByHand=true;
        assertEquals(6,LiftWeights.full(used));
        LiftWeights.carry(used,p.get(1),1000);assertEquals("five more were not proven",45,p.get(1).suggested,0);
        LiftWeights.carry(used,p.get(2),1000);assertEquals("the weight this person chose",45,p.get(2).suggested,0);
        java.util.Collections.swap(used.parts,0,1);used.spec=used.parts.get(1).spec;
        assertEquals("lighter at the end: all ten had that much",10,LiftWeights.full(used));
    }
    @Test public void aLightSetNeverRaisesAHeavyOne() throws Exception {
        assertEquals("5 lb is the lowest there is",5,after(5,10,10,10,10,100,0),0);
        assertEquals("10 % says little",20,after(10,10,10,10,10,100,0),0);
        assertEquals("the plan stays",40,after(30,10,10,50,10,100,40),0);
        assertEquals("less by hand counts",30,after(15,10,10,50,10,100,40),0);
        assertEquals("nothing planned: as always",60,after(30,10,10,50,10,100,0),0);
    }
    @Test public void theWholeWeightBehindALightSet() throws Exception {
        LiftTurn t=LiftPlanTest.plan(1,LiftPlanTest.row("a","press",10,0,"weightPercentage",10)).get(0);
        t.spec=new LoadSpec(50,0,0,0,0);assertEquals(5,LiftWeights.whole(t,10),0);
        t.spec=new LoadSpec(80,0,0,0,0);assertEquals(16,LiftWeights.whole(t,10),0);
        LiftTurn next=LiftPlanTest.plan(1,LiftPlanTest.row("a","press",10,0)).get(0);
        t.spec=new LoadSpec(50,0,0,0,0);LiftWeights.same(t,next,1000,false);assertEquals(5,next.effort,0);
    }
}
