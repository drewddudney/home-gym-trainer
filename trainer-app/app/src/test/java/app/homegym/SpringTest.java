package app.homegym;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import static org.junit.Assert.*;

/** Spring resistance from the plan to the saved set. */
public class SpringTest {
    @Before @After public void clean(){Records.forget();ModeLock.use(0);}
    private static final double[] TABLE={.02,.065,.13,.18,.275,.4,.57,.75,1,1.25};

    // ---- to the board and back

    @Test public void theMessageOfEveryLevel() throws Exception {
        JSONArray all=TestData.read("messages.json").getJSONArray("messages");
        Map<String,String> want=new HashMap<>();
        for(int i=0;i<all.length();i++)want.put(all.getJSONObject(i).getString("id"),all.getJSONObject(i).getString("json"));
        for(int level=1;level<=10;level++)for(boolean together:new boolean[]{false,true}) {
            double k=TABLE[level-1]/(together?2:1);
            LoadSpec s=LoadSpec.spring(level,together);
            String sent=MotorMessages.profile(s).json;
            assertEquals(level+" "+together,want.get("spring "+level+", "+(together?2:1)),sent);
            assertEquals(k,new JSONObject(sent).getJSONObject("body").getDouble("pilates_spring_constant"),0);
        }
        for(int level:new int[]{0,-1,11})try{LoadSpec.spring(level,true);fail();}catch(IllegalArgumentException expected){}
    }
    @Test public void theAnswerMustBeThisSpring() throws Exception {
        for(int level=1;level<=10;level++)for(boolean together:new boolean[]{false,true}) {
            LoadSpec s=LoadSpec.spring(level,together);
            assertTrue(s.echoed(MotorFixtures.echo(s)));
            LoadSpec held=s.held(MotorFixtures.echo(s));
            assertEquals(s.packed(),held.packed());assertEquals(held.packed(),LoadSpec.packed(MotorFixtures.echo(s)));assertTrue(s.like(held));
            for(int l=1;l<=10;l++)if(l!=level) {
                LoadSpec other=LoadSpec.spring(l,together);
                assertFalse(level+" is not "+l,s.echoed(MotorFixtures.echo(other)) || s.packed()==other.packed() || s.like(other));
            }
            assertNotEquals("one arm or both",s.packed(),LoadSpec.spring(level,!together).packed());
            for(String key:new String[]{"base_weight_lbs","ecc_weight_lbs","rom_weight_lbs","rom_weight_mode","spotter_mode","control_mode","pilates_max_weight","pilates_spring_constant"}) {
                JSONObject missing=MotorFixtures.echo(s);
                missing.remove(key);
                assertFalse(key,s.echoed(missing));assertEquals(key,-1,LoadSpec.packed(missing));
                for(double wrong:new double[]{77,-1,Double.NaN})assertFalse(key,s.echoed(new JSONObject(MotorFixtures.echo(s).toString()).put(key,Double.isNaN(wrong)?JSONObject.NULL:(Object)wrong)));
            }
            assertFalse("the board holds a weight",s.echoed(MotorFixtures.echo(LoadSpec.NEUTRAL)));assertFalse(LoadSpec.NEUTRAL.echoed(MotorFixtures.echo(s)));
            assertEquals("a spring with something on top is not ours",-1,LoadSpec.packed(MotorFixtures.echo(s).put("spotter_mode",2)));
        }
    }
    @Test public void theReadingMustBeASpring() {
        LoadSpec s=LoadSpec.spring(6,true);
        assertTrue(s.applied(MotorFixtures.sample(s,true,1,1)) && s.applied(MotorFixtures.sample(s,false,60,1,1)));
        assertFalse(s.applied(MotorFixtures.sample(LoadSpec.NEUTRAL,true,1,1)));assertFalse(LoadSpec.NEUTRAL.applied(MotorFixtures.sample(s,true,1,1)));
        assertFalse(s.neutral());
    }
    @Test public void packedKeepsWeightsAsTheyWere() {
        assertEquals("the guard of an older app reads the same number",(((300L<<12|0)<<12|75)<<4|2)<<4|1,new LoadSpec(300,0,75,2,1).packed());
        assertEquals(-1,LoadSpec.spring(new LoadSpec(1000,0,0,0,4).packed()));assertEquals(-1,LoadSpec.spring(-1));
        for(int l=1;l<=10;l++)assertEquals(TABLE[l-1]*1000,LoadSpec.spring(LoadSpec.spring(l,false).packed()),0);
    }

    // ---- limits and the dial

    @Test public void theWeightLimitHoldsForTheWholeCable() {
        assertEquals(750,LoadSpec.spring(10,false).peak());assertEquals(90,LoadSpec.spring(1,false).peak());assertEquals(70,LoadSpec.spring(1,true).peak());
        int[][] want={{50,0,0},{100,1,1},{250,2,4},{1000,10,10}};         // the owner's limit; highest level for one arm, for both
        for(int[] w:want)assertEquals(w[0]+"",w[1]+" "+w[2],Springs.highest(false,w[0])+" "+Springs.highest(true,w[0]));
        for(int cap=100;cap<=1000;cap+=50)for(boolean together:new boolean[]{false,true})for(double level:new double[]{-3,0,1,4.4,10,99,Double.NaN}) {
            LoadSpec s=Springs.spec(level,Modes.spring(together),cap);
            assertTrue(s.isSpring() && s.peak()<=cap);
            assertTrue(Arming.permits(Arming.Level.FULL,cap,MotorMessages.profile(s)));
            assertFalse("a build that may only hold five pounds",Arming.permits(Arming.Level.NEUTRAL,cap,MotorMessages.profile(s)));
        }
        assertFalse("not even the first one: MotorLink holds five pounds and says why",Arming.permits(Arming.Level.FULL,50,MotorMessages.profile(Springs.spec(1,Modes.spring(true),50))));
    }
    @Test public void theDialGoesOneLevelAtATime() {
        Modes m=Modes.spring(true);
        LoadSpec s=Springs.spec(1,m,1000);
        for(int level=2;level<=10;level++){s=WeightRule.step(s,m,false,1,1000);assertEquals(level,s.level);assertEquals(level*10,s.dial());}
        assertEquals("the last one",10,WeightRule.step(s,m,false,1,1000).level);
        for(int level=9;level>=1;level--){s=WeightRule.step(s,m,false,-1,1000);assertEquals(level,s.level);}
        assertEquals("the first one",1,WeightRule.step(s,m,false,-1,1000).level);assertEquals(4,WeightRule.step(LoadSpec.spring(4,true),m,false,1,250).level);
        for(int level=1;level<=10;level++)assertEquals(level*10,Springs.turned(Springs.share(level*10)));
        assertEquals("0.0 1.0",Springs.share(10)+" "+Springs.share(100));assertEquals("10 100",Springs.turned(-1)+" "+Springs.turned(3));
    }

    // ---- the set

    @Test public void howLongTheCableMayRest() {
        assertEquals("the first ten seconds",6000,Springs.patience(10000,30,1),0);
        assertEquals("close to the trainer, half way through",4500,Springs.patience(15000,30,0),0);
        assertEquals(3000,Springs.patience(40000,0,0),0);assertEquals("far out",1000,Springs.patience(60000,30,1),0);
        assertEquals("six seconds without a rep, nothing was lifted",6000,Springs.patience(0,0,0),0);
    }
    @Test public void volumeGoesByTheTime() {
        LoadSpec s=LoadSpec.spring(6,true);
        assertEquals(73.4/6*8.48,Springs.volume(s,new Springs.Rules(60,6),73400,6,28.8),1e-9);
        assertEquals(0,Springs.volume(s,new Springs.Rules(60,0),73400,6,28.8),0);assertEquals(0,Springs.volume(s,new Springs.Rules(60,Double.NaN),73400,6,28.8),0);
        assertEquals("a cable that reads below its start takes nothing away",0,Springs.volume(s,new Springs.Rules(60,6),6000,-90,-20),0);
    }

    // ---- the plan

    private static JSONObject[] rows() throws Exception {
        LiftPlanTest.move("loops",true,false,"resistanceType","Spring","accessory","PilatesLoops").put("secondsPerRep",6);
        LiftPlanTest.move("loop",true,false,"resistanceType","Spring","trainerArmsPulledAtSameTime",false).put("secondsPerRep",4.5);
        return new JSONObject[]{LiftPlanTest.row("a","loops",10,0,"spotter",true,"weightPercentage",80),LiftPlanTest.row("b","loop",0,45,"eccentric",true),LiftPlanTest.row("c","loops",10,0),
                LiftPlanTest.row("d","press",10,0)};
    }
    private static List<LiftTurn> plan(boolean simulated) throws Exception {
        JSONObject d=LiftPlanTest.detail(rows());Workout w=LiftPlanTest.who(1,d);
        return LiftPlan.read(d,LiftPlanTest.MOVES,new Workout("s",w.uids,w.uids,w.names,w.activityIds,d,"custom",1,simulated));
    }
    @Test public void shutItIsDoneByHandAndSaysSo() throws Exception {
        LiftTurn t=plan(false).get(0);
        assertEquals(LiftTurn.Kind.FLOOR,t.kind);assertFalse(t.onMachine() || t.spring());assertTrue(LiftPlan.note(t).contains("Spring"));assertEquals(35,t.seconds);
    }
    @Test public void openItIsASetWithNothingOnTop() throws Exception {
        for(int how=0;how<2;how++) {
            ModeLock.use(how==0?ModeLock.SPRING:0);
            List<LiftTurn> p=plan(how==1);
            LiftTurn a=p.get(0),b=p.get(1);
            assertEquals(LiftTurn.Kind.REPS,a.kind);assertEquals(LiftTurn.Kind.TIMED,b.kind);
            for(LiftTurn t:new LiftTurn[]{a,b}) {
                assertTrue(t.spring() && t.onMachine());assertEquals("",LiftPlan.note(t));assertEquals(100,t.percent);
                assertEquals("0.0 0.0 0.0 0 0",t.modes.ecc+" "+t.modes.chains+" "+t.modes.flex+" "+t.modes.curve+" "+t.modes.spotter);
            }
            assertEquals("2 1",a.modes.spring+" "+b.modes.spring);assertEquals("6.0 0 4.5 45",a.rules.spring.perRep+" "+a.rules.spring.seconds+" "+b.rules.spring.perRep+" "+b.rules.spring.seconds);
            a.light(true);assertEquals("80 % of a spring is no level",100,a.percent);assertFalse(a.light);
            assertFalse(p.get(3).spring());
        }
    }
    @Test public void levelsComeFromTheServer() throws Exception {
        List<LiftTurn> p=plan(true);
        JSONArray all=new JSONArray();
        int level=3;
        for(LiftTurn t:p)all.put(new JSONObject().put("setId",t.setId).put("movementId",t.movementId).put("resistanceLevel",t.spring()?level++:JSONObject.NULL)
                .put("weight",t.spring()?JSONObject.NULL:40).put("setWeightPercentage",100).put("prescribedReps",10));
        Map<Integer,Double> got=LiftWeights.read(all,"u0",0,p);
        assertEquals("{1=3.0, 2=4.0, 3=5.0, 4=40.0}",new java.util.TreeMap<>(got).toString());
        all.getJSONObject(0).put("resistanceLevel",11);all.getJSONObject(1).remove("resistanceLevel");
        assertEquals("an older server says nothing","{3=5.0, 4=40.0}",new java.util.TreeMap<>(LiftWeights.read(all,"u0",0,p)).toString());
        assertEquals("homegym-levels",LiftWeights.ask("w",p).getString("resistanceProfileVersion"));
        assertEquals("",LiftWeights.ask("w",plan(false)).getString("resistanceProfileVersion"));
    }

    // ---- a workout

    private static LiftSessionTest.Rig rig() throws Exception {
        rows();
        return new LiftSessionTest.Rig(1,LiftPlanTest.row("a","loops",5,0),LiftPlanTest.row("b","loops",5,0),LiftPlanTest.row("d","press",5,0)).start();
    }
    @Test public void theLevelGoesFromSetToSet() throws Exception {
        LiftSessionTest.Rig r=rig();
        assertEquals("the first level when nobody knows better",10,r.v.weight);assertTrue(r.v.mayTurnOn);
        LiftHud.Face f=LiftHud.Face.of(r.v,r.now);
        assertEquals("level",LiftHud.unit(r.v.turn));assertTrue(f.spring);
        r.s.suggested(1,6);r.run(1200);
        assertEquals(60,r.v.weight);assertEquals(6,r.m.spec.level);assertEquals(0,r.v.added);
        r.act(LiftIntent.Kind.STEP_WEIGHT,1);r.run(1200);assertEquals(7,r.m.spec.level);
        LiftPlan.Swap none=null;
        r.s.act(new LiftIntent(LiftIntent.Kind.MODES,LiftState.Who.SCREEN,-1,0,0,none));
        assertEquals("nothing on top of a spring",7,r.m.spec.level);
        r.m.weightOn();r.run(100);assertEquals(7,r.v.dial,0);
        r.act(LiftIntent.Kind.STEP_WEIGHT,1);assertEquals(LiftSession.WEIGHT_OFF_FIRST,r.v.notice);assertEquals(7,r.m.spec.level);
        for(int i=0;i<5;i++){r.run(2000);r.m.rep();}
        r.off();r.run(8000);
        assertEquals("b",r.v.turn.setId);assertEquals(70,r.v.weight);assertEquals(7,r.m.spec.level);
        r.s.suggested(2,2);assertEquals("what was lifted counts more",70,r.v.weight);
        r.set(5);r.run(8000);assertEquals("d",r.v.turn.setId);assertEquals("the press has pounds",50,r.v.weight);assertFalse(r.m.spec.isSpring());
    }
    /** Both stop at 75 lb and rest at 5: only the level says that the second one is stiffer. */
    @Test public void aStifferSpringShowsFirst() throws Exception {
        LiftSessionTest.Rig r=rig();
        r.s.suggested(1,8);r.run(1500);assertEquals(8,r.m.spec.level);r.motor();
        assertEquals(LoadSpec.spring(8,true).peak(),LoadSpec.spring(10,true).peak());
        r.s.suggested(1,10);
        assertEquals("5 lb first, as with pounds","[5 lb]",r.motor());assertEquals(100,r.v.weight);assertFalse(r.v.mayTurnOn);
        r.run(500);assertEquals("[]",r.motor());
        r.run(700);assertEquals(10,r.m.spec.level);assertTrue(r.v.mayTurnOn);
    }
    @Test public void neverAboveTheLimit() throws Exception {
        LiftSessionTest.Rig r=rig();r.m.cap=250;r.s.suggested(1,9);r.run(1200);
        assertEquals(4,r.m.spec.level);r.act(LiftIntent.Kind.STEP_WEIGHT,1);r.run(300);assertEquals(4,r.m.spec.level);
    }
    @Test public void theLevelIsRememberedHere() throws Exception {
        LiftSessionTest.Rig r=rig();r.s.suggested(1,5);r.run(1200);r.set(5);r.run(8000);r.act(LiftIntent.Kind.FINISH);r.run(200);
        LiftSessionTest.Rig next=rig();
        Records.forget();Records.finished(r.w,r.v.turns);
        assertEquals(5,Records.guess(next.w,next.v.turn),0);
    }
    @Test public void aStoredWorkoutKeepsTheSpring() throws Exception {
        LiftTurn t=plan(true).get(0);
        t.spec=LoadSpec.spring(5,true).held(MotorFixtures.echo(LoadSpec.spring(5,true)));
        LiftTurn back=LiftJson.turn(new JSONObject(LiftJson.turn(t).toString()));
        assertEquals(t.spec,back.spec);assertEquals(2,back.modes.spring);assertEquals(2,back.planned.spring);assertEquals(6,back.rules.spring.perRep,0);
        t=plan(true).get(3);
        assertFalse("weights are written as before",LiftJson.turn(t).toString().contains("spring"));
    }

    // ---- what the server gets

    private static SetResult part(LoadSpec s,Springs.Rules rules,int reps,long wall,Random r) throws Exception {
        List<RepResult> all=new ArrayList<>();
        for(int i=0;i<reps;i++) {
            RepResult x=LiftPayloadTest.rep(i+1,wall+i*3000L,r);
            x.base=5;x.averageWeight=9+r.nextInt(3);x.maxWeight=14;x.weightAtMaxPower=12;x.maxPower=x.speedAtMaxPower*12;x.volume=x.averageWeight*2;
            all.add(x);
        }
        RepRules counted=new RepRules(true,true,false,true,false,false,10).with(rules);
        SetResult p=RepCounter.sum(all,s,counted,0,SetResult.End.WEIGHT_OFF);
        p.beginWallMs=wall-1000;p.endWallMs=wall+reps*3000L+500;p.activeMs=reps*3000L+1500;
        if(reps>0){p.volume=Springs.volume(s,rules,p.activeMs,2,27);p.work=p.volume*25;}
        return p;
    }
    @Test public void theSavedSetHasTheShapeOfTheHousehold() throws Exception {
        LiftTurn t=plan(true).get(0);
        Random r=new Random(5);
        t.spec=LoadSpec.spring(6,true);t.suggested=5;
        t.parts.add(part(t.spec,t.rules.spring,8,1451325600000L+60000,r));
        JSONObject set=LiftPayload.set(t,LiftPayload.name("row1"),1451325600000L,-1,null);
        LiftPayloadTest.rules(set,1451325600000L);
        assertEquals("26 6 5 5.0 0.0 0.0 OFF -1.0",set.get("weightControlMode")+" "+set.get("resistanceLevel")+" "+set.get("suggestedResistanceLevel")+" "+set.getDouble("baseWeight")
                +" "+set.getDouble("eccentricWeight")+" "+set.getDouble("romWeight")+" "+set.get("spotterMode")+" "+set.getDouble("suggestedWeight"));
        assertEquals(t.parts.get(0).volume,set.getDouble("volume"),.01);assertEquals(set.getDouble("volume")*25,set.getDouble("concentricWork"),.5);
        // reps nobody counted: a set all the same, without numbers
        t.parts.clear();t.parts.add(part(t.spec,t.rules.spring,0,1451325600000L+60000,r));
        set=LiftPayload.set(t,LiftPayload.name("row1"),1451325600000L,-1,null);
        LiftPayloadTest.rules(set,1451325600000L);assertEquals("6 0.0",set.get("resistanceLevel")+" "+set.getDouble("volume"));
    }
    @Test public void anyReadingGivesAValidSet() throws Exception {
        Random r=new Random(11);
        double[] odd={Double.NaN,Double.POSITIVE_INFINITY,-1e300,1e300,-0.,0,-7.77777,1234.5678,99999};
        for(int round=0;round<600;round++) {
            LiftTurn t=plan(true).get(round%2);
            t.spec=LoadSpec.spring(1+r.nextInt(10),round%2==0);t.suggested=odd[r.nextInt(odd.length)];
            long wall=1451325600000L+5000;
            for(int parts=1+r.nextInt(3);parts>0;parts--) {
                SetResult p=part(t.spec,t.rules.spring,r.nextInt(6),wall,r);wall+=60000;
                if(r.nextInt(3)==0)p.volume=odd[r.nextInt(odd.length)];
                if(r.nextInt(3)==0)p.work=odd[r.nextInt(odd.length)];
                for(RepResult x:p.reps)if(r.nextInt(3)==0){x.volume=odd[r.nextInt(odd.length)];x.averageWeight=odd[r.nextInt(odd.length)];x.maxWeight=odd[r.nextInt(odd.length)];x.base=odd[r.nextInt(odd.length)];}
                t.parts.add(p);
            }
            LiftPayloadTest.rules(LiftPayload.set(t,LiftPayload.name("row1"),1451325600000L,-1,null),1451325600000L);
        }
    }
}
