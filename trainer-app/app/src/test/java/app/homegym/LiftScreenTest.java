package app.homegym;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import static org.junit.Assert.*;

/** The words, numbers and choices of the workout screen, without a screen. */
public class LiftScreenTest {
    private static final long NOW=5_000_000;
    private static LiftTurn turn(int id,LiftTurn.Kind kind,int goal,int seconds,boolean bar) {
        LiftTurn t=new LiftTurn();
        t.id=id;t.kind=kind;t.goal=goal;t.seconds=seconds;t.name="Bent Over Row";t.movementId="m1";t.originalMovementId="";t.setId="s"+id;
        t.set=2;t.sets=4;t.block=1;t.blocks=3;t.round=2;t.rounds=4;t.suggested=35;t.rows=new String[]{"r"};
        t.rules=new RepRules(true,true,false,true,false,bar,goal);
        t.planned=t.modes=new Modes(0,0,0,0,LoadSpec.SPOTTER);
        return t;
    }
    private static LiftView view(LiftView.Stage stage,LiftTurn t) {
        LiftView v=new LiftView();
        v.stage=stage;v.turn=t;v.token=t.id;v.goal=t.openEnded?0:t.goal;v.weight=350;v.mayTurnOn=v.mayChangeWeight=true;
        v.turns=new ArrayList<>(Arrays.asList(t));v.graph=new ArrayList<>();v.records=new ArrayList<>();
        v.workout=new Workout("s",new String[]{"a","b"},new String[]{"a","b"},new String[]{"Ann","Bo"},new String[]{"x","y"},new JSONObject(),"daily",0,true);
        return v;
    }
    private static void clock(LiftView v,long left){v.clockEndsMs=NOW+left;v.clockRuns=true;}
    private static LiftHud.Face face(LiftView v){return LiftHud.Face.of(v,NOW);}

    @Test public void readyShowsTheGoalAndSaysWhenItMayStart() {
        LiftView v=view(LiftView.Stage.READY,turn(1,LiftTurn.Kind.REPS,10,0,true));
        LiftHud.Face f=face(v);
        assertEquals("Rep goal 10",f.label+" "+f.number);
        assertEquals("Start when ready",f.message);
        assertEquals("lb total",f.unit);assertEquals("Weight off",f.state);assertEquals("Spotter",f.helper);
        assertEquals(10,f.ring);assertEquals(0,f.filled);
        v.mayTurnOn=false;v.blocked="Lock the right arm";
        assertEquals("Lock the right arm",face(v).message);
        v.blocked="";
        assertEquals("One moment",face(v).message);
    }
    @Test public void aMovementWithoutHistoryAsksForAWeight() {
        LiftTurn t=turn(1,LiftTurn.Kind.REPS,10,0,false);
        t.suggested=-1;
        LiftView v=view(LiftView.Stage.READY,t);
        assertEquals("Set your weight",face(v).message);
        assertEquals("lb per arm",face(v).unit);
        t.changedByHand=true;
        assertEquals("Start when ready",face(v).message);
    }
    @Test public void liftingCountsTowardsTheGoal() {
        LiftView v=view(LiftView.Stage.LIFTING,turn(1,LiftTurn.Kind.REPS,10,0,false));
        v.weightOn=true;
        assertTrue("dots until the first rep",face(v).waiting);
        String[] under={"of 10","of 10","of 10","of 10","of 10","of 10","3 to go","2 to go","Last rep","Goal reached","Goal reached"};
        for(int reps=1;reps<=11;reps++) {
            v.reps=reps;
            LiftHud.Face f=face(v);
            assertEquals(Integer.toString(reps),f.number);
            assertEquals("rep "+reps,under[reps-1],f.under);
            assertEquals(reps>=7 && reps<=9,f.last);
            assertEquals(reps>=10,f.hit);
            assertEquals("",f.state);
        }
    }
    @Test public void aLateRackAlarmOutranksTheSummary() {
        LiftView v=view(LiftView.Stage.FINISHED,turn(1,LiftTurn.Kind.REPS,10,0,false));
        assertTrue(LiftFlow.summary(v,false));
        assertFalse(LiftFlow.summary(v,true));
        assertEquals(LiftPause.Page.RED,LiftPause.of(v,true));
    }

    @Test public void troubleLetsTheLifterAnswerEnd() {
        LiftView v=view(LiftView.Stage.TROUBLE,turn(1,LiftTurn.Kind.REPS,10,0,false));
        for(boolean on:new boolean[]{false,true}) {
            v.weightOn=on;
            assertTrue(LiftFlow.dismiss(v,false,LiftPause.Page.NONE));
            assertFalse("the question stays on the next reading",LiftFlow.dismiss(v,false,LiftPause.Page.TROUBLE));
            assertTrue(LiftFlow.dismiss(v,true,LiftPause.Page.TROUBLE));
        }
    }

    // ---- the menu over the running workout
    private static LiftMenu.Words menu(LiftView v,boolean racked) {
        v.lift=new LiftState(racked?LiftState.Phase.READY:LiftState.Phase.ON,0,null,LiftState.Who.NOBODY,racked,true,true,racked,"","",null,5,0,0,0);
        return LiftMenu.Words.of(v);
    }
    @Test public void theMenuSaysWhereBackAndSkipGo() {
        LiftTurn before=turn(1,LiftTurn.Kind.REPS,10,0,false),t=turn(2,LiftTurn.Kind.REPS,10,0,false),next=turn(3,LiftTurn.Kind.REPS,8,0,false);
        before.name="Bench Press";before.status=LiftTurn.Status.DONE;next.name="Goblet Squat";
        LiftView v=view(LiftView.Stage.READY,t);
        v.workout=new Workout("s",new String[]{"a"},new String[]{"a"},new String[]{"Ann"},new String[]{"x"},new JSONObject(),"daily",0,true);
        v.turns=Arrays.asList(before,t,next);v.next=next;
        LiftMenu.Words w=menu(v,true);
        assertEquals("Bent Over Row",w.title);assertTrue(w.facts,w.facts.startsWith("Set 2 of 4"));
        assertEquals("Back Bench Press 2",w.back+" "+w.backTo+" "+w.times);
        assertEquals("Skip Set Goblet Squat",w.next+" "+w.nextTo);
        assertTrue(w.mayNext && w.doors && !w.finishes);assertEquals("",w.weight);assertEquals("Add Partner",w.partner);
        v.reps=3;v.weightOn=true;v.stage=LiftView.Stage.LIFTING;
        w=menu(v,false);
        assertEquals("Again 1",w.back+" "+w.times);assertEquals("what was lifted is kept","Next",w.next);
        assertFalse("pause, back and skip only",w.doors);assertTrue(w.weight.contains("turn it off first"));
        v.weightOn=false;assertFalse("not proven yet",menu(v,false).doors);
        v.reps=0;v.next=null;
        w=menu(v,true);assertEquals("Finish",w.next);assertTrue("asks first",w.finishes);assertTrue(w.mayBack);
        v.turns=Arrays.asList(t);assertFalse("the very first set, not begun",menu(v,true).mayBack);
        v.reps=1;assertTrue(menu(v,true).mayBack);
    }
    @Test public void inARestTheMenuSkipsTheRest() {
        LiftTurn t=turn(1,LiftTurn.Kind.REST,0,60,false),next=turn(2,LiftTurn.Kind.REPS,8,0,false);
        t.name="Rest";next.name="Goblet Squat";next.lifter=1;
        LiftView v=view(LiftView.Stage.REST,t);
        v.lifter=0;v.turns=Arrays.asList(t,next);v.next=next;v.gone=new boolean[2];
        LiftMenu.Words w=menu(v,true);
        assertEquals("Skip Rest Bo: Goblet Squat",w.next+" "+w.nextTo);assertEquals("Then Bo: Goblet Squat",w.facts);
        assertEquals("Finish One Partner",w.partner);
        v.gone[0]=true;assertEquals("two at most, and one has left","",menu(v,true).partner);
    }
    @Test public void aFreeLiftHasNothingToSkipBeforeTheFirstRep() {
        LiftTurn t=turn(1,LiftTurn.Kind.REPS,0,0,false);
        LiftView v=view(LiftView.Stage.READY,t);
        v.workout=new Workout("s",new String[]{"a"},new String[]{"a"},new String[]{"Ann"},new String[]{"x"},new JSONObject(),"free",0,true);
        LiftMenu.Words w=menu(v,true);
        assertFalse(w.mayNext);assertFalse(w.finishes);
        v.reps=4;w=menu(v,true);
        assertTrue(w.mayNext);assertEquals("Next One more set",w.next+" "+w.nextTo);
    }
    @Test public void aShortGoalHasNoCountdown() {
        LiftView v=view(LiftView.Stage.LIFTING,turn(1,LiftTurn.Kind.REPS,4,0,false));
        v.reps=3;
        assertEquals("of 4",face(v).under);
    }
    @Test public void aDropSetHasNoGoal() {
        LiftTurn t=turn(1,LiftTurn.Kind.REPS,12,0,false);
        t.openEnded=true;t.modes=new Modes(0,0,0,0,LoadSpec.DROP);
        LiftView v=view(LiftView.Stage.READY,t);
        assertEquals("Max",face(v).number);
        v.stage=LiftView.Stage.LIFTING;v.reps=14;
        assertEquals("Drop set",face(v).under);
        assertFalse(face(v).hit);
        assertEquals(0,face(v).ring);
    }
    @Test public void addedWeightIsNamed() {
        LiftTurn t=turn(1,LiftTurn.Kind.REPS,10,0,false);
        LiftView v=view(LiftView.Stage.READY,t);
        v.added=90;t.modes=new Modes(.25,0,0,0,LoadSpec.BURNOUT);
        assertEquals("+9 lb",face(v).badge);assertEquals(LiftSheet.Mode.ECCENTRIC,face(v).mark);assertNull(face(v).mark1);assertEquals("Burnout",face(v).helper);
        assertEquals("9 pounds eccentric on top",face(v).added);
        t.modes=new Modes(.25,.25,0,0,0);
        assertEquals("both have a mark",LiftSheet.Mode.CHAINS,face(v).mark1);assertEquals("9 pounds eccentric and chains on top",face(v).added);
        v.added=85;t.modes=new Modes(0,.25,0,0,0);
        assertEquals("+8.5 lb",face(v).badge);assertEquals(LiftSheet.Mode.CHAINS,face(v).mark);assertEquals("",face(v).helper);
        t.modes=new Modes(0,0,.25,2,0);
        assertEquals("+8.5 lb",face(v).badge);assertEquals(LiftSheet.Mode.FLEX,face(v).mark);
    }
    @Test public void freeLiftHasNoPlanToCount() {
        LiftTurn t=turn(1,LiftTurn.Kind.REPS,0,0,false);
        t.openEnded=true;t.set=t.sets=3;
        LiftView v=view(LiftView.Stage.READY,t);
        v.workout=new Workout("s",new String[]{"a"},new String[]{"a"},new String[]{"Ann"},new String[]{"x"},new JSONObject(),FreeLift.KIND,0,true);
        LiftHud.Face f=face(v);
        assertTrue(f.free);assertEquals("Reps 0",f.label+" "+f.number);assertEquals(3,f.set);assertEquals("no \"of\"",0,f.sets);
        t.originalMovementId="m0";
        assertFalse("another movement is no replacement here",face(v).replaced);
        v.workout=view(LiftView.Stage.READY,t).workout;
        assertTrue(face(v).replaced);
    }
    @Test public void aWeightTheAppChangedIsNamed() {
        LiftTurn first=turn(1,LiftTurn.Kind.REPS,8,0,true),t=turn(2,LiftTurn.Kind.REPS,8,0,false);
        first.spec=new LoadSpec(310,0,0,0,0);t.spec=new LoadSpec(385,0,0,0,0);
        first.movementId=t.movementId="m1";first.lifter=t.lifter=0;
        SetResult p=new SetResult();
        p.spec=first.spec;p.reps=new ArrayList<>();first.parts.add(p);
        LiftView v=view(LiftView.Stage.READY,t);
        v.turns=Arrays.asList(first,t);
        assertEquals("7.5 lb more",face(v).unit);
        t.rules=turn(3,LiftTurn.Kind.REPS,8,0,true).rules;
        assertEquals("15 lb more",face(v).unit);
        t.spec=new LoadSpec(305,0,0,0,0);
        assertEquals("1 lb less",face(v).unit);
        v.reps=1;
        assertEquals("lb total",face(v).unit);
        v.reps=0;t.changedByHand=true;
        assertEquals("lb total",face(v).unit);
        t.changedByHand=false;first.lifter=1;
        assertEquals("somebody else's set",false,face(v).other);
    }
    @Test public void whoFinishedEarlyIsNoLongerCounted() {
        LiftView v=view(LiftView.Stage.READY,turn(1,LiftTurn.Kind.REPS,10,0,false));
        assertEquals(2,LiftHud.here(v));
        v.gone=new boolean[]{false,true};
        assertEquals(1,LiftHud.here(v));
        assertTrue(LiftHud.describe(v,face(v)).startsWith("Bent Over Row"));
        v.gone=new boolean[]{false};                   // a view from the moment somebody joins
        assertEquals(2,LiftHud.here(v));
    }
    @Test public void aPausedClockShowsMinutesAndSeconds() {
        assertEquals("00:00",LiftPause.time(0));assertEquals("00:28",LiftPause.time(28));assertEquals("12:05",LiftPause.time(725));
    }
    @Test public void theListAlsoShowsRests() {
        List<LiftTurn> turns=new ArrayList<>();
        LiftTurn one=turn(1,LiftTurn.Kind.REPS,1,0,false),rest=turn(2,LiftTurn.Kind.REST,0,60,false),again=turn(3,LiftTurn.Kind.REPS,1,0,false),
                same=turn(4,LiftTurn.Kind.REST,0,60,false),other=turn(5,LiftTurn.Kind.REST,0,90,false);
        rest.movementId=same.movementId=other.movementId="rest";
        for(LiftTurn t:Arrays.asList(one,rest,again,same,other))t.sets=2;
        turns.addAll(Arrays.asList(one,rest,again,same,other));
        LiftView v=view(LiftView.Stage.READY,one);
        v.turns=turns;
        List<LiftSheet.Row> rows=LiftSheet.Row.of(v,true);
        assertEquals(3,rows.size());
        assertEquals("1 rep",rows.get(0).brief());assertEquals("60 sec",rows.get(1).brief());assertEquals("90 sec",rows.get(2).brief());
        one.status=LiftTurn.Status.DONE;
        assertEquals("1 rep · 1 of 2 done",LiftSheet.Row.of(v,true).get(0).brief());
    }
    @Test public void recordCardsShowWhatWasEarned() {
        LiftTurn before=turn(1,LiftTurn.Kind.REPS,2,0,true),t=turn(2,LiftTurn.Kind.REPS,2,0,true),later=turn(3,LiftTurn.Kind.REPS,2,0,true);
        for(LiftTurn x:Arrays.asList(before,t,later)) {
            x.status=LiftTurn.Status.DONE;x.endedWallMs=1000*x.id;
            RepResult r=new RepResult();
            r.base=50;r.volume=100;r.maxPower=1000;
            SetResult p=new SetResult();
            p.reps=new ArrayList<>(Arrays.asList(r,r));
            x.parts.add(p);
        }
        LiftView v=view(LiftView.Stage.GAP,t);
        v.turns=new ArrayList<>(Arrays.asList(before,t,later));
        t.records=Arrays.asList(Records.STRENGTH,Records.POWER,Records.VOLUME);
        Trophy.Card[] cards=LiftFlow.records(v,t);
        assertEquals("One-rep max "+(int)Math.floor(100/RepCounter.curve(2))+" lb after 0",cards[0].toString());
        assertEquals("Power 113 W after 0",cards[1].toString());
        assertEquals("this set and the one before it in the block","Block volume 400 lb after 0",cards[2].toString());
    }
    @Test public void theListOfMovementsCanBeSearchedAndFiltered() throws Exception {
        JSONObject about=new JSONObject("{\"onMachine\":true,\"onMachineInfo\":{\"accessory\":\"StraightBar\"},\"offMachineAccessories\":[\"Bench\"],\"bodyRegion\":\"UpperBody\",\"muscleGroups\":[\"Chest\",\"Triceps\"],\"pushPull\":\"Push\",\"skillLevel\":2}");
        MovementPage.Card c=new MovementPage.Card("m","Half-Kneeling Barbell Press","",about,null);
        assertEquals("Bar",c.tag());
        List<java.util.Set<String>> none=filters();
        for(String words:new String[]{"","  ","press half","half kneeling","half-kneeling BAR"})assertTrue(words,MovementList.fits(c,words,none));
        assertFalse(MovementList.fits(c,"press squat",none));
        String[] fits={"on","StraightBar","UpperBody","Triceps","Push","2"},not={"off","Rope","Core","Back","Pull","3"};
        List<java.util.Set<String>> all=filters();
        for(int i=0;i<6;i++) {
            List<java.util.Set<String>> one=filters();
            one.get(i).add(not[i]);
            assertFalse(not[i],MovementList.fits(c,"",one));
            one.get(i).add(fits[i]);
            assertTrue("one of several is enough",MovementList.fits(c,"",one));
            all.get(i).add(fits[i]);
        }
        assertTrue(MovementList.fits(c,"press",all));
        all.get(4).clear();all.get(4).add("Pull");
        assertFalse("every filter counts",MovementList.fits(c,"press",all));
        assertTrue("a movement nobody knows more about",MovementList.fits(new MovementPage.Card("x","Press","",null,null),"press",none));
    }
    private static List<java.util.Set<String>> filters() {
        List<java.util.Set<String>> all=new ArrayList<>();
        for(int i=0;i<MovementList.FILTERS.length;i++)all.add(new java.util.HashSet<String>());
        return all;
    }
    @Test public void aTimerRunsDownAndThenOver() {
        LiftView v=view(LiftView.Stage.READY,turn(1,LiftTurn.Kind.TIMED,0,30,false));
        assertEquals("Time goal :30",face(v).label+" "+face(v).number);
        v.stage=LiftView.Stage.LIFTING;clock(v,8000);
        assertEquals(":08 of 30",face(v).number+" "+face(v).under);
        assertEquals(22/30f,face(v).share,.001);
        clock(v,2500);
        assertEquals(LiftHud.Face.Ink.ALERT,face(v).ink);assertEquals(":03",face(v).number);
        clock(v,-7200);
        assertEquals("Over +7 Goal reached",face(v).label+" "+face(v).number+" "+face(v).under);
        assertTrue(face(v).hit);
    }
    @Test public void betweenSetsTheClockAndTheWayOnStandReady() {
        LiftTurn done=turn(1,LiftTurn.Kind.REPS,10,0,false),next=turn(2,LiftTurn.Kind.REPS,10,0,false);
        done.status=LiftTurn.Status.DONE;done.parts.add(new SetResult());done.parts.get(0).reps=new ArrayList<>();done.endedWallMs=9;
        LiftView v=view(LiftView.Stage.GAP,next);
        v.turns=Arrays.asList(done,next);clock(v,4000);
        LiftHud.Face f=face(v);
        assertEquals("Next in :04",f.label+" "+f.number);
        assertEquals("Next Set",f.pill);assertEquals(LiftIntent.Kind.SKIP_REST,f.wish);assertEquals(.2,f.pillShare,.001);
        next.movementId="m2";assertEquals("Next Movement",face(v).pill);
        next.movementId="m1";done.side=0;next.side=1;assertEquals("Other Side",face(v).pill);
        LiftTurn rest=turn(3,LiftTurn.Kind.REST,0,30,false);
        v=view(LiftView.Stage.REST,rest);clock(v,28000);
        assertEquals("Rest :28",face(v).label+" "+face(v).number);assertEquals("Skip Rest",face(v).pill);
        v=view(LiftView.Stage.SHORT,next);v.reps=7;clock(v,9000);
        assertEquals("End Set",face(v).pill);assertEquals(LiftIntent.Kind.END_SET,face(v).wish);
        assertEquals("3 to go · Set ends in 9",face(v).message);assertTrue(face(v).stay);
        v.clockEndsMs=0;v.clockRuns=false;
        assertEquals("no countdown any more","3 to go",face(v).message);assertFalse(face(v).stay);
        assertEquals("End Set",face(v).pill);assertEquals(LiftIntent.Kind.END_SET,face(v).wish);assertEquals(0,face(v).pillShare,.001);
        assertFalse(face(view(LiftView.Stage.REST,rest)).stay);
    }
    @Test public void handOverAsksForWeightOffAndHasNoWayAround() {
        LiftTurn t=turn(2,LiftTurn.Kind.REPS,10,0,true);
        t.lifter=1;
        LiftView v=view(LiftView.Stage.HANDOVER,t);
        v.lifter=1;v.weightOn=true;v.mayTurnOn=false;
        LiftHud.Face f=face(v);
        assertEquals("Turn weight off to switch",f.notice);assertEquals("Turn weight off",f.message);
        assertNull(f.wish);
        v.weightOn=false;clock(v,5000);
        assertEquals("Bo Is Next",face(v).pill);
    }
    @Test public void numbersReadWell() {
        assertEquals(":07",LiftHud.clock(7));assertEquals("1:02",LiftHud.clock(62));assertEquals(":00",LiftHud.clock(0));
        assertEquals("102",LiftHud.pounds(1020));assertEquals("102.5",LiftHud.pounds(1025));
        assertEquals("999",LiftHud.thousands(999));assertEquals("1,000",LiftHud.thousands(1000));assertEquals("12,345,678",LiftHud.thousands(12345678));
        assertArrayEquals(new String[]{"Seated Alternating","Biceps Curl"},LiftHud.twoLines("Seated Alternating Biceps Curl"));
        assertArrayEquals(new String[]{"Bent Over Row",""},LiftHud.twoLines("Bent Over Row"));
    }
    /** What the finger sets on the ring is what the board can hold: whole pounds on handles, half a pound per arm on the bar. */
    @Test public void theRingGivesValidWeightsOnly() {
        for(int i=0;i<=1000;i++)for(boolean bar:new boolean[]{false,true}) {
            int arm=LiftHud.perArm(i/1000.0,bar);
            new LoadSpec(arm,0,0,0,0);
            assertEquals(0,(bar?arm*2:arm)%10);
            assertEquals(i/1000f,LiftHud.dialShare(bar?arm*2:arm,bar),.0054);
        }
        assertEquals(50,LiftHud.perArm(-1,true));assertEquals(1000,LiftHud.perArm(2,false));
    }

    /** x, y of a place on the ring, from the middle of the dial. */
    private static float[] at(double share,double far){double a=Math.toRadians(147+246*share);return new float[]{(float)(far*Math.cos(a)),(float)(far*Math.sin(a))};}
    @Test public void aTouchOnTheRingNeverSetsAWeight() {
        for(int lb=5;lb<=100;lb++)for(int to=0;to<360;to++)for(int far=100;far<230;far+=10) {
            float has=(lb-5)/95f;
            LiftHud.Ring ring=new LiftHud.Ring();
            float x=(float)(far*Math.cos(Math.toRadians(to))),y=(float)(far*Math.sin(Math.toRadians(to)));
            float[] knob=at(has,168);
            boolean near=Math.hypot(x-knob[0],y-knob[1])<=LiftHud.Ring.GRIP;
            assertEquals(lb+" lb, "+to+"°, "+far,near,ring.down(x,y,has));
            assertEquals("a finger is never quite still",has,ring.move(x+4,y-4),0);
            assertFalse(ring.turning);
        }
    }
    @Test public void theKnobIsPulledRoundFromTheWeightItHas() {
        for(int from=5;from<=100;from+=5)for(int to=5;to<=100;to+=5)for(int off:new int[]{-20,0,20}) {
            LiftHud.Ring ring=new LiftHud.Ring();
            float a=(from-5)/95f,b=(to-5)/95f,share=a;
            float[] p=at(a,168+off);
            assertTrue(ring.down(p[0],p[1],a));
            for(int i=1;i<=50;i++){p=at(a+(b-a)*i/50,168+off);share=ring.move(p[0],p[1]);}
            assertEquals(from+" to "+to,to*10,LiftHud.perArm(share,false),from==to?0:15);     // the first 8 px only take hold
            assertTrue("no step is larger than the way of the finger",Math.abs(share-a)<=Math.abs(b-a)+.001);
        }
    }
    @Test public void theRingEndsAtItsEndsAndNeverJumpsOver() {
        LiftHud.Ring ring=new LiftHud.Ring();
        float[] p=at(.9,168);
        assertTrue(ring.down(p[0],p[1],.9f));
        float share=.9f;
        for(int i=1;i<=100;i++){p=at(.9+i*.0046,168);share=ring.move(p[0],p[1]);assertTrue(share>=.9f);}      // on through the gap below, to where 5 lb begin
        assertEquals(1,share,0);
        p=at(.05,168);
        assertTrue(ring.down(p[0],p[1],.05f));
        float before=.05f;
        // straight through the middle to the other side: never more than a few pounds from one reading of the finger to the next
        for(int i=1;i<=40;i++){share=ring.move(p[0]*(1-i/20f),p[1]*(1-i/20f)+3);assertTrue("step "+i+" "+(share-before),Math.abs(share-before)<.12);before=share;}
    }
    @Test public void aPageKnowsWhichSetItIsForNow() {
        LiftTurn a=turn(1,LiftTurn.Kind.REPS,10,0,false),b=turn(2,LiftTurn.Kind.REPS,10,0,false),c=turn(3,LiftTurn.Kind.REPS,10,0,false),d=turn(4,LiftTurn.Kind.REPS,10,0,false);
        b.lifter=d.lifter=1;                           // Ann, Bo, Ann, Bo
        LiftView v=view(LiftView.Stage.READY,a);
        v.turns=Arrays.asList(a,b,c,d);
        assertSame(a,LiftFlow.still(v,a));assertSame(d,LiftFlow.still(v,d));
        a.status=LiftTurn.Status.DONE;
        assertSame("the next one of the same person",c,LiftFlow.still(v,a));
        c.status=LiftTurn.Status.DONE;
        assertSame(b,LiftFlow.still(v,a));
        v.gone=new boolean[]{false,true};
        assertNull("the other one has left",LiftFlow.still(v,a));
        v.gone=null;d.block=2;b.movementId="m2";
        assertNull("the same movement in another block is another row of the list",LiftFlow.still(v,a));
    }
    @Test public void whatIsDoneOnTheFloorCountsForEverybodyWhoWasHere() {
        LiftTurn a=turn(1,LiftTurn.Kind.FLOOR,0,30,false),b=turn(2,LiftTurn.Kind.FLOOR,0,30,false),rest=turn(3,LiftTurn.Kind.REST,0,30,false),c=turn(4,LiftTurn.Kind.REPS,10,0,false);
        for(LiftTurn t:Arrays.asList(a,b,rest)){t.lifter=LiftTurn.EVERYONE;t.rows=new String[]{"r0","r1"};t.status=LiftTurn.Status.DONE;}
        b.rows=new String[]{"r0",null};                // Bo had left by then
        c.rows=new String[]{null,"r1"};c.lifter=1;c.status=LiftTurn.Status.SKIPPED;
        List<LiftTurn> all=Arrays.asList(a,b,rest,c);
        assertEquals(2,LiftSheet.sets(all,0));assertEquals(1,LiftSheet.sets(all,1));
        c.status=LiftTurn.Status.DONE;
        assertEquals(2,LiftSheet.sets(all,0));assertEquals(2,LiftSheet.sets(all,1));
    }
    @Test public void whatIsPlayedDifferentlyFitsInOneSentence() {
        List<LiftTurn> all=new ArrayList<>();
        for(int i=0;i<23;i++){LiftTurn t=turn(i+1,LiftTurn.Kind.FLOOR,10,30,false);t.name="Movement "+(i<2?0:i);all.add(t);}
        LiftTurn plain=turn(90,LiftTurn.Kind.REPS,10,0,false),flex=turn(91,LiftTurn.Kind.REPS,10,0,false);
        flex.planned=new Modes(0,0,0,4,0);flex.name="Pull";
        assertTrue(LiftFlow.notes(Arrays.asList(plain)).isEmpty());
        assertEquals("[Movement 0: Spring resistance is not in this app. Do it by hand or skip it.]",LiftFlow.notes(all.subList(0,2)).toString());
        all.add(plain);all.add(flex);
        assertEquals("[22 movements use springs, which are not in this app. They run by the clock: do them by hand or skip them., "
                +"Pull: Smart Flex is not ready for this movement. You get plain weight.]",LiftFlow.notes(all).toString());
    }

    @Test public void modesChangeOneThingAtATime() {
        Modes m=new Modes(0,0,0,0,LoadSpec.SPOTTER);
        m=LiftSheet.toggle(m,LiftSheet.Mode.ECCENTRIC,2);
        m=LiftSheet.toggle(m,LiftSheet.Mode.CHAINS,2);
        assertTrue(m.ecc==.25 && m.chains==.25 && m.flex==0 && m.spotter==LoadSpec.SPOTTER);
        m=LiftSheet.toggle(m,LiftSheet.Mode.FLEX,3);
        assertTrue("flex stands alone",m.ecc==0 && m.chains==0 && m.flex==.25 && m.curve==3 && m.spotter==LoadSpec.SPOTTER);
        m=LiftSheet.toggle(m,LiftSheet.Mode.BURNOUT,3);
        assertEquals(LoadSpec.BURNOUT,m.spotter);assertEquals(.25,m.flex,0);
        m=LiftSheet.toggle(m,LiftSheet.Mode.CHAINS,3);
        assertTrue(m.flex==0 && m.curve==0 && m.chains==.25 && m.spotter==LoadSpec.BURNOUT);
        m=LiftSheet.toggle(m,LiftSheet.Mode.BURNOUT,3);
        assertEquals(LoadSpec.SPOT_OFF,m.spotter);
    }
    @Test public void theCatalogueForbidsModes() throws Exception {
        JSONObject info=new JSONObject().put("romWeightMode",0).put("burnoutDisabled",true).put("chainsDisabled",false);
        JSONObject m=new JSONObject().put("onMachineInfo",info);
        assertFalse(LiftSheet.allowed(m,LiftSheet.Mode.FLEX));assertFalse(LiftSheet.allowed(m,LiftSheet.Mode.BURNOUT));
        assertTrue(LiftSheet.allowed(m,LiftSheet.Mode.CHAINS));assertTrue(LiftSheet.allowed(m,LiftSheet.Mode.SPOTTER));
        info.put("romWeightMode",3);
        assertTrue(LiftSheet.allowed(m,LiftSheet.Mode.FLEX));assertEquals(3,LiftSheet.curve(m));
        assertFalse("an unknown movement gets no shares",LiftSheet.allowed(null,LiftSheet.Mode.ECCENTRIC));
    }
    @Test public void theListHasOneRowPerMovementAndBlock() {
        List<LiftTurn> turns=new ArrayList<>();
        for(int set=1;set<=3;set++)for(int l=0;l<2;l++) {
            LiftTurn a=turn(turns.size()+1,LiftTurn.Kind.REPS,10,0,false);
            a.lifter=l;a.set=set;a.sets=3;turns.add(a);
            LiftTurn b=turn(turns.size()+1,LiftTurn.Kind.REPS,8,0,false);
            b.movementId="m2";b.name="Row two";b.lifter=l;b.set=set;b.sets=3;turns.add(b);
        }
        turns.get(0).status=turns.get(1).status=LiftTurn.Status.DONE;turns.get(2).status=LiftTurn.Status.DONE;
        LiftView v=view(LiftView.Stage.PAUSED,turns.get(3));
        v.turns=turns;
        List<LiftSheet.Row> rows=LiftSheet.Row.of(v);
        assertEquals(2,rows.size());
        assertEquals(6,rows.get(0).sets);assertEquals(5,rows.get(0).open.id);
        assertTrue(rows.get(1).now);
        assertEquals("3 × 10 reps · 1 of 3 done",rows.get(0).line());
        turns.get(8).goal=turns.get(10).goal=6;
        assertEquals("3 × 6–10 reps · 1 of 3 done",LiftSheet.Row.of(v).get(0).line());
    }
    @Test public void aBlockOfRestIsNotCountedInTheList() {
        List<LiftTurn> turns=new ArrayList<>();
        LiftTurn first=turn(1,LiftTurn.Kind.REPS,10,0,false),rest=turn(2,LiftTurn.Kind.REST,0,60,false),last=turn(3,LiftTurn.Kind.REPS,10,0,false);
        first.block=1;rest.block=2;last.block=3;first.blocks=rest.blocks=last.blocks=3;
        turns.add(first);turns.add(rest);turns.add(last);
        LiftView v=view(LiftView.Stage.PAUSED,first);
        v.turns=turns;
        List<LiftSheet.Row> rows=LiftSheet.Row.of(v);
        assertEquals(2,rows.size());
        assertEquals(1,rows.get(0).at);assertEquals(2,rows.get(1).at);
    }

    @Test public void theRedPageBeatsEverythingAndTroubleNeedsAGoodLink() {
        LiftView v=view(LiftView.Stage.TROUBLE,turn(1,LiftTurn.Kind.REPS,10,0,false));
        assertEquals(LiftPause.Page.RED,LiftPause.of(v,true));assertEquals(LiftPause.Page.RED,LiftPause.of(null,true));
        assertEquals(LiftPause.Page.TROUBLE,LiftPause.of(v,false));assertEquals(LiftPause.Page.NONE,LiftPause.of(null,false));
        assertFalse(LiftPause.healthy(null,NOW,0));
        for(LiftState.Phase p:LiftState.Phase.values())for(int bits=0;bits<16;bits++) {
            boolean racked=(bits&1)>0,guard=(bits&2)>0,fresh=(bits&4)>0,late=(bits&8)>0;
            LiftState s=trainer(p,"",racked,guard,fresh?0:1500);
            boolean may=racked && fresh && (guard || late && p==LiftState.Phase.FAULT) && p!=LiftState.Phase.LOST && p!=LiftState.Phase.CONNECTING && p!=LiftState.Phase.CLOSED;
            assertEquals(p+" "+bits,may,LiftPause.healthy(s,NOW,late?7000:0));
        }
        LiftView paused=view(LiftView.Stage.PAUSED,turn(1,LiftTurn.Kind.REPS,10,0,true));
        paused.reps=3;paused.weight=1020;
        assertEquals("Set 2 of 4 · 3 of 10 reps · 102 lb total",LiftPause.facts(paused));
    }

    @Test public void aHeldDialTapCannotStartALaterWeightOnTheSameSet() throws Exception {
        WatchDeskTest.Table t=WatchDeskTest.solo();
        LiftHud.Finger finger=new LiftHud.Finger();
        assertTrue(t.r.v.mayTurnOn);
        int token=t.r.v.token,old=t.r.v.weight;
        LoadSpec first=t.r.v.lift.spec;
        finger.down(t.r.v);
        assertEquals(WatchPackets.OK,t.run(WatchPackets.SET_WEIGHT,0,100));
        assertEquals(token,t.r.v.token);
        assertEquals(500,t.r.v.weight);
        assertTrue(old<t.r.v.weight && t.r.v.mayTurnOn);
        assertNull(finger.up(t.r.v));
        t.r.s.act(new LiftIntent(LiftIntent.Kind.ON,LiftState.Who.SCREEN,-1,token,0,first));
        assertFalse("a stale frame cannot start it either",t.r.m.on);
        finger.down(t.r.v);
        assertEquals(LiftIntent.Kind.ON,finger.up(t.r.v));
    }

    /** Review A3: a finger that came to turn the weight off never turns it on, whoever was faster. */
    @Test public void whatATapMeansIsSettledWhenTheFingerGoesDown() {
        LiftHud.Finger f=new LiftHud.Finger();
        LiftView on=view(LiftView.Stage.LIFTING,turn(1,LiftTurn.Kind.REPS,10,0,false)),ready=view(LiftView.Stage.READY,on.turn),next=view(LiftView.Stage.READY,turn(2,LiftTurn.Kind.REPS,10,0,false)),not=view(LiftView.Stage.READY,on.turn);
        on.weightOn=true;ready.mayTurnOn=next.mayTurnOn=true;not.mayTurnOn=on.mayTurnOn=false;on.token=ready.token=not.token=1;next.token=2;
        LiftView[][] both={{on,on},{on,ready},{on,not},{on,next},{ready,ready},{ready,on},{ready,not},{ready,next},{not,ready}};
        LiftIntent.Kind off=LiftIntent.Kind.OFF;
        LiftIntent.Kind[] means={off,off,off,off,LiftIntent.Kind.ON,null,null,null,null};
        for(int i=0;i<both.length;i++){f.down(both[i][0]);assertEquals("case "+i,means[i],f.up(both[i][1]));}
        assertEquals("a key or a screen reader has no finger",LiftIntent.Kind.ON,f.up(ready));assertEquals(off,f.up(on));
        f.down(on);f.away();assertEquals("slid away, pressed again",LiftIntent.Kind.ON,f.up(ready));
    }
    @Test public void armTargetsComeFromTheCatalogue() throws Exception {
        JSONObject info=new JSONObject().put("armAnglePosition",2).put("cartHeightPosition",1).put("armRotationPositions",new JSONArray("[4,5]"));
        ArmGuide.Target t=ArmGuide.Target.of(new JSONObject().put("onMachineInfo",info),0);
        assertEquals("4 5 2 1",t.turnFrom+" "+t.turnTo+" "+t.angle+" "+t.height);
        info.put("cartHeightPosition",-1).put("cartHeightFormulaSlope",.14873).put("cartHeightFormulaOffset",-5.23);
        assertEquals("not known without the lifter's height",0,ArmGuide.Target.of(new JSONObject().put("onMachineInfo",info),0).height);
        assertEquals(5,ArmGuide.Target.of(new JSONObject().put("onMachineInfo",info),70).height);
        assertEquals(1,ArmGuide.Target.of(new JSONObject().put("onMachineInfo",info),30).height);
        assertFalse(ArmGuide.Target.of(new JSONObject(),70).any());assertFalse(ArmGuide.Target.of(null,70).any());
    }

    @Test public void weightControlIsRefusedInPlainWords() {
        assertEquals("",LiftFlow.blocker(MotorEndpoint.SIMULATOR,Arming.Level.FULL,""));
        assertEquals("",LiftFlow.blocker(MotorEndpoint.TRAINER,Arming.Level.FULL,""));
        assertEquals("The app may only read this trainer. It cannot turn weight on.",LiftFlow.blocker(MotorEndpoint.TRAINER,Arming.Level.WATCH,""));
        assertFalse(LiftFlow.blocker(MotorEndpoint.TRAINER,Arming.Level.NEUTRAL,"").isEmpty());
        assertFalse(LiftFlow.blocker(MotorEndpoint.NONE,Arming.Level.WATCH,"").isEmpty());
        assertEquals("The original app is on, so this app gives no weight.",LiftFlow.blocker(MotorEndpoint.TRAINER,Arming.Level.FULL,"The original app is on"));
    }
    private static Model.Move move(String id){return new Model.Move("Move "+id,1,10,0,id,"");}
    private static JSONObject movement(String id) throws Exception {
        return new JSONObject().put("id",id).put("name","Move "+id).put("onMachine",true).put("countReps",true).put("isTwoSided","two".equals(id))
                .put("onMachineInfo",new JSONObject().put("accessory","bar".equals(id)?"StraightBar":"Handles").put("repStartsOnMin",true).put("trainerArmsPulledAtSameTime",true));
    }
    private static JSONObject detail(String... ids) throws Exception {
        JSONArray sets=new JSONArray();
        for(int i=0;i<ids.length;i++) {
            JSONObject row=new JSONObject().put("id","set"+i).put("movementId",ids[i]).put("blockNumber",1).put("round",1).put("repetition",1).put("repetitionTotal",1);
            if(ids[i].startsWith("00"))row.put("prescribedDuration",30);else row.put("prescribedReps",10);
            sets.put(row);
        }
        return new JSONObject().put("id","w").put("sets",sets);
    }
    private static final String REST="00000000-0000-0000-0000-000000000005";
    private static Workout solo(){return new Workout("s",new String[]{"a"},new String[]{"a"},new String[]{"Ann"},new String[]{"x"},new JSONObject(),"daily",0,true);}

    @Test public void editsOfTheWorkoutPageReachTheRightSets() throws Exception {
        Map<String,JSONObject> all=new HashMap<>();
        for(String id:new String[]{"one","two","bar","new"})all.put(id,movement(id));
        List<LiftTurn> turns=LiftPlan.read(detail("one",REST,"two","bar",REST,"one"),all,solo());
        Model.Plan source=new Model.Plan("w","w","",0,"","daily","",move("one"),move("two"),move("bar"),move("one"));
        LiftFlow.asShown(turns,source,new double[][]{{41,30,39.5,0},new double[4]},new int[][]{{0,220,315,0},new int[4]},false,LoadSpec.MAX);
        List<String> seen=new ArrayList<>();
        for(LiftTurn t:turns)if(t.changedByHand)seen.add(t.setId+"/"+t.side+"="+t.spec.base);
        assertEquals("[set2/0=220, set2/1=220, set3/-1=315]",seen.toString());
        assertEquals("what the page showed",410,turns.get(0).spec.base);
        assertNull("the page had no weight here",turns.get(turns.size()-1).spec);

        Model.Plan plan=new Model.Plan("w","w","",0,"","daily","",move("new"),move("two"),move("bar"),move("one"));
        List<LiftTurn> now=LiftFlow.swapped(turns,source,plan,all,true);
        assertEquals(turns.size(),now.size());
        assertEquals("only the changed row","new",now.get(0).movementId);
        assertEquals("one",now.get(0).originalMovementId);
        assertEquals("one",now.get(now.size()-1).movementId);
        java.util.Set<Integer> ids=new java.util.HashSet<>();
        for(LiftTurn t:now)assertTrue(ids.add(t.id));
        all.remove("new");
        try {LiftFlow.swapped(turns,source,plan,all,true);fail();}
        catch(LiftPlan.Refused e){assertTrue(e.getMessage().startsWith("Move new is new to this trainer"));}
    }
    /** Without the server a set gets the weight the workout page showed for this very set, also after rests, floor sets and two-sided sets. */
    @Test public void weightsShownBeforeStayWithTheirSets() throws Exception {
        Map<String,JSONObject> all=new HashMap<>();
        for(String id:new String[]{"one","two","bar"})all.put(id,movement(id));
        all.put("floor",new JSONObject().put("id","floor").put("name","Floor").put("onMachine",false));
        List<LiftTurn> turns=LiftPlan.read(detail("one",REST,"floor","two","bar","one"),all,solo());
        Model.Plan plan=new Model.Plan("w","w","",0,"","daily","",move("one"),move("floor"),move("two"),move("bar"),move("one"));
        Map<String,Double> known=LiftFlow.remember(turns,plan,new double[][]{{63,0,54,81.5,64},new double[5]});
        List<String> seen=new ArrayList<>();
        for(LiftTurn t:turns)if(t.onMachine())seen.add(t.movementId+"="+known.get(LiftFlow.place(t)));
        assertEquals("[one=63.0, two=54.0, two=54.0, bar=81.5, one=64.0]",seen.toString());
        turns.get(0).movementId="new";
        assertNull("not the weight of the movement it replaced",known.get(LiftFlow.place(turns.get(0))));
        assertTrue(LiftFlow.remember(turns.subList(0,3),plan,new double[][]{{63,0,54,81,64},new double[5]}).isEmpty());
    }
    @Test public void recoveryTakesEightyPercentOnce() {
        assertEquals(.8,LiftFlow.easier(100),1e-9);assertEquals(1,LiftFlow.easier(60),0);assertEquals(80/90.0,LiftFlow.easier(90),1e-9);
    }

    // ---- the real LiftSession with a trainer in memory: what the screen says from the first set to the last page
    private static final class Walk implements LiftHost {
        long now=NOW;
        final FakeLift motor=new FakeLift();
        final List<Cue> cues=new ArrayList<>();
        final LiftSession session;
        LiftView v;
        Walk(LiftView with,List<LiftTurn> turns) {
            motor.offAfterLast=true;
            LiftJournal none=(LiftJournal)java.lang.reflect.Proxy.newProxyInstance(LiftJournal.class.getClassLoader(),
                    new Class<?>[]{LiftJournal.class},(p,m,a)->null);
            motor.tick(now);
            session=new LiftSession(with.workout,turns,motor,none,this);
            session.start();
        }
        void run(long ms){for(long end=now+ms;now<end;){now+=20;motor.tick(now);if(now%100==0)session.tick();}}
        /** Until the stage is there; the time it took, or a failure after a minute. */
        long until(LiftView.Stage s) {
            long from=now;
            while(v.stage!=s && now-from<60000)run(20);
            assertEquals(s,v.stage);
            return now-from;
        }
        LiftHud.Face face(){return LiftHud.Face.of(v,now);}
        void tap(LiftIntent.Kind k){session.act(LiftIntent.screen(k));}
        @Override public long now(){return now;}
        @Override public long wall(){return 1700000000000L+now;}
        @Override public void changed(LiftView view){v=view;}
        @Override public void cue(Cue c,LiftTurn t){cues.add(c);}
        @Override public void refreshWeights(Workout w,List<LiftTurn> plan,List<LiftTurn> open){}
    }
    @Test public void fromTheFirstSetToTheLastPage() {
        LiftTurn a=turn(1,LiftTurn.Kind.REPS,6,0,false),b=turn(2,LiftTurn.Kind.REPS,6,0,false),rest=turn(3,LiftTurn.Kind.REST,0,20,false),floor=turn(4,LiftTurn.Kind.FLOOR,0,10,false);
        LiftView base=view(LiftView.Stage.READY,a);
        base.workout=new Workout("s",new String[]{"a"},new String[]{"a"},new String[]{"Ann"},new String[]{"x"},new JSONObject(),"daily",0,true);
        Walk w=new Walk(base,Arrays.asList(a,b,rest,floor));
        w.motor.pulls=6;
        assertEquals("One moment","Connecting to the trainer",w.face().message);
        w.run(1500);
        assertEquals("Start when ready",w.face().message);
        assertEquals("Rep goal",w.face().label);
        w.motor.press(false);
        w.run(200);
        assertEquals(LiftView.Stage.LIFTING,w.v.stage);
        assertTrue(w.face().waiting);
        w.until(LiftView.Stage.GAP);
        assertEquals(6,a.reps());
        assertEquals("Next Set",w.face().pill);
        assertEquals(":05",w.face().number);
        w.until(LiftView.Stage.READY);
        assertEquals(2,w.v.token);
        w.motor.press(false);
        w.run(4000);
        w.motor.lose();                                // no readings in the middle of the set
        w.run(200);
        assertEquals(LiftView.Stage.TROUBLE,w.v.stage);
        assertEquals(LiftPause.Page.TROUBLE,LiftPause.of(w.v,false));
        w.motor.recover();
        w.run(1500);
        assertEquals("nothing goes on by itself",LiftView.Stage.TROUBLE,w.v.stage);
        w.tap(LiftIntent.Kind.RESUME);
        w.run(1500);
        assertEquals(LiftView.Stage.READY,w.v.stage);
        w.motor.press(false);
        w.until(LiftView.Stage.REST);
        assertTrue(b.reps()>=6);
        assertEquals("Rest",w.face().label);
        assertEquals("Skip Rest",w.face().pill);
        w.tap(w.face().wish);
        assertEquals(LiftView.Stage.GET_READY,w.v.stage);
        assertEquals(":30",w.face().number);
        assertEquals(0,w.face().pillShare,.01f);
        w.tap(w.face().wish);
        assertEquals(LiftView.Stage.CLOCK,w.v.stage);
        w.until(LiftView.Stage.FINISHED);
        assertEquals(3,LiftSheet.sets(w.v.turns,0));
        assertTrue(w.cues.toString(),w.cues.containsAll(Arrays.asList(Cue.GOAL,Cue.GO,Cue.SET_START,Cue.SET_END)));
    }
    /** Nobody touches the weight: every set has the number the workout page showed, to the last one. One change by hand moves the later ones. */
    @Test public void theNumbersOfThePageStayThroughTheWorkout() throws Exception {
        Map<String,JSONObject> all=new HashMap<>();
        for(String id:new String[]{"bar","one"})all.put(id,movement(id));
        int[] goals={6,7,9,12};
        for(String id:new String[]{"bar","one"})for(double full=10;full<16;full+=.5)for(boolean hand:new boolean[]{false,true}) {
            JSONObject d=detail(id,id,id,id);
            Model.Move[] steps=new Model.Move[4];
            double[] totals=new double[4];
            for(int i=0;i<4;i++) {
                JSONObject row=d.getJSONArray("sets").getJSONObject(i).put("prescribedReps",goals[i]).put("blockNumber",i+1);
                if(i==0)row.put("weightPercentage",60).put("warmUp",true);
                if(i==2)row.put("chains",true);
                if(i==3)row.put("eccentric",true);
                steps[i]=new Model.Move("M",1,goals[i],0,id,"",0,0,i==0?60:100);
                totals[i]=Math.rint(full*RepCounter.curve(goals[i])/RepCounter.curve(6)*2)/2*(i==0?.6:1);
            }
            List<LiftTurn> turns=LiftPlan.read(d,all,solo());
            Model.Plan plan=new Model.Plan("w","w","",0,"","daily","",steps);
            LiftFlow.asShown(turns,plan,new double[][]{totals,new double[4]},new int[2][4],false,LoadSpec.MAX);
            List<Integer> page=new ArrayList<>(),dial=new ArrayList<>();
            for(LiftTurn t:turns)page.add(t.spec.base);
            LiftView v=view(LiftView.Stage.READY,turns.get(0));
            v.workout=solo();
            Walk w=new Walk(v,turns);
            for(int i=0;i<4;i++) {
                w.motor.pulls=goals[i];
                w.until(LiftView.Stage.READY);w.run(1500);
                if(hand && i==1)w.session.act(new LiftIntent(LiftIntent.Kind.STEP_WEIGHT,LiftState.Who.SCREEN,-1,w.v.token,4,null));
                w.run(400);
                dial.add(w.v.weight/("bar".equals(id)?2:1));
                w.motor.press("bar".equals(id));
                w.run(400);
                for(int k=0;k<300 && w.v.turn==turns.get(i) && w.v.stage!=LiftView.Stage.FINISHED;k++)w.run(200);
            }
            if(!hand)assertEquals(id+" "+full,page,dial);
            else {
                assertEquals("a warm-up says nothing",page.get(0),dial.get(0));
                assertTrue(page+" "+dial,dial.get(2)>page.get(2) && dial.get(3)>page.get(3));
            }
        }
    }
    @Test public void inARestTheDialSetsTheNextWeight() {
        LiftTurn a=turn(1,LiftTurn.Kind.REPS,6,0,false),rest=turn(2,LiftTurn.Kind.REST,0,20,false),b=turn(3,LiftTurn.Kind.REPS,6,0,true),floor=turn(4,LiftTurn.Kind.FLOOR,0,10,false);
        Walk w=new Walk(view(LiftView.Stage.READY,a),Arrays.asList(a,rest,b,floor));
        w.motor.pulls=6;
        w.run(1500);
        w.motor.press(false);
        w.until(LiftView.Stage.REST);
        LiftHud.Face f=w.face();
        assertFalse(f.floor);
        assertEquals("Rest lb total Weight off",f.label+" "+f.unit+" "+f.state);
        assertFalse(w.v.mayTurnOn);
        assertTrue(w.v.mayChangeWeight);
        int was=w.v.weight,base=b.spec.base;
        w.session.act(new LiftIntent(LiftIntent.Kind.STEP_WEIGHT,LiftState.Who.SCREEN,-1,w.v.token,1,null));
        assertTrue(b.spec.base>base);
        assertEquals(b.spec.base*2,w.v.weight);assertTrue(w.v.weight>was);
        assertEquals("the trainer still holds nothing",5,w.motor.state().sample.total,1);
        w.until(LiftView.Stage.READY);
        assertEquals(3,w.v.token);
        LiftView v=view(LiftView.Stage.REST,rest);
        v.next=floor;
        assertTrue("before a floor set there is no weight to set",face(v).floor);
    }
    @Test public void backOnThePausePageGoesWhereItsNameSays() {
        LiftTurn a=turn(1,LiftTurn.Kind.REPS,6,0,false),b=turn(2,LiftTurn.Kind.REPS,6,0,false);
        a.name="First";b.name="Second";
        Walk w=new Walk(view(LiftView.Stage.READY,a),Arrays.asList(a,b));
        w.motor.pulls=3;
        w.run(1500);
        assertTrue("nothing before the first set",LiftPause.again(w.v));
        w.motor.press(false);
        w.until(LiftView.Stage.SHORT);
        assertTrue("reps to do again",LiftPause.again(w.v));
        w.tap(LiftIntent.Kind.END_SET);
        w.until(LiftView.Stage.READY);
        assertEquals("Second",w.v.turn.name);
        w.tap(LiftIntent.Kind.PAUSE);
        w.run(5000);
        assertFalse(LiftPause.again(w.v));
        w.tap(LiftIntent.Kind.BACK);w.tap(LiftIntent.Kind.BACK);
        w.run(500);
        assertEquals("First",w.v.turn.name);
        assertEquals(LiftView.Stage.PAUSED,w.v.stage);
    }
    @Test public void theHandoverWaitsUntilTheWeightIsOff() {
        LiftTurn a=turn(1,LiftTurn.Kind.REPS,6,0,false),b=turn(2,LiftTurn.Kind.REPS,6,0,false);
        b.lifter=1;b.rows=a.rows=new String[]{"r","q"};
        Walk w=new Walk(view(LiftView.Stage.READY,a),Arrays.asList(a,b));
        w.motor.pulls=6;
        w.run(1500);
        w.motor.press(false);
        w.until(LiftView.Stage.HANDOVER);
        w.run(200);
        assertEquals("Bo Is Next",w.face().pill);
        w.run(1500);
        assertFalse("five pounds until the second person's time has come",w.v.mayTurnOn);
        assertEquals("the name of the movement stands there","",w.face().message);
        w.until(LiftView.Stage.READY);
        w.run(1000);
        assertTrue(w.v.mayTurnOn);
        w.motor.press(false);
        w.run(200);
        assertEquals(LiftView.Stage.LIFTING,w.v.stage);
        assertEquals(1,w.v.lifter);
    }
    private static LiftState trainer(LiftState.Phase p,String problem,boolean racked,boolean guard,int age) {
        MotorSample m;
        try{m=MotorFixtures.sample(LoadSpec.NEUTRAL,racked,5000,NOW-age);}catch(Exception e){throw new AssertionError(e);}
        return new LiftState(p,0,null,LiftState.Who.NOBODY,racked,true,guard,false,"",problem,m,5,0,0,0);
    }
    /** What the page of a trouble says, and when it offers the tap. */
    @Test public void aTroubleAlwaysShowsTheWayOn() {
        String sets="Your sets are saved.",keep="Keep clear of the handles.",fatal="Cable tension lost"+LoadTurn.FATAL;
        Object[][] all={
            {trainer(LiftState.Phase.FAULT,"Too much motor current",false,true,0),0,"Turning weight off",keep,false},
            {trainer(LiftState.Phase.FAULT,"Too much motor current",true,true,0),0,"Weight is off",sets,true},
            {trainer(LiftState.Phase.LOST,LoadTurn.LINK_LOST,true,true,1500),0,"No connection",sets+" Connecting again.",false},
            {trainer(LiftState.Phase.LOST,LoadTurn.LINK_LOST,true,true,1500),21000,"No connection",sets+" If this stays, switch the trainer off at the bottom, then on again.",false},
            {null,0,"No connection",sets+" Connecting again.",false},
            {trainer(LiftState.Phase.FAULT,fatal,true,true,0),0,"Weight is off",sets+" The workout waits for you after the restart.",false},
            {trainer(LiftState.Phase.FAULT,HouseholdOut.ON,true,false,0),0,"Weight is off","Switch it off, then go on here. "+sets,false},
            {trainer(LiftState.Phase.FAULT,HouseholdOut.ON,false,false,0),0,"Weight is on",keep,false},
            {trainer(LiftState.Phase.FAULT,"x",true,false,0),0,"Weight is off",sets+" Connecting again.",false},
            {trainer(LiftState.Phase.FAULT,"x",true,false,0),7000,"Weight is off",sets,true},
            {trainer(LiftState.Phase.FAULT,MotorLink.NO_HELPER,true,false,0),0,"Weight is off",sets,true}};
        for(Object[] o:all) {
            LiftState s=(LiftState)o[0];int waited=(Integer)o[1];String what=s==null?"nothing":s.phase+" "+s.problem;
            assertEquals(what,o[2],LiftPause.title(s,NOW));assertEquals(what,o[3],LiftPause.advice(s,NOW,waited));assertEquals(what,o[4],LiftPause.healthy(s,NOW,waited));
        }
        assertEquals("Trainer connection lost",LiftPause.weight(trainer(LiftState.Phase.LOST,"",true,true,1500),NOW));
        assertEquals("Weight is off",LiftPause.weight(trainer(LiftState.Phase.NEUTRAL,"",true,true,20),NOW));
    }
    @Test public void theFirstReasonOfATroubleStays() {
        String[][] steps={{"Trainer connection lost","Trainer connection lost"},{LiftState.STILL_ON,"Trainer connection lost"},{"","Trainer connection lost"},{LoadTurn.OFF_NOW,"Trainer connection lost"}};
        String why="";
        for(String[] step:steps)assertEquals(step[1],why=LiftPause.reason(why,trouble(step[0])));
        assertEquals("The trainer took too long to turn the weight off",why=LiftPause.reason("",trouble(LiftState.STILL_ON)));
        assertEquals("The trainer took too long to turn the weight off",LiftPause.reason(why,trouble(LoadTurn.OFF_NOW)));
        assertEquals("",LiftPause.reason("",null));
        assertEquals("Weight came on before it was ready",LiftPause.reason("",trouble("Weight came on before it was ready. Tap to continue")));
        assertEquals("the title says it already","",LiftPause.reason("",trouble(LoadTurn.OFF_NOW)));
    }
    private static LiftState trouble(String problem) {
        return new LiftState(LiftState.Phase.FAULT,0,null,LiftState.Who.NOBODY,true,true,true,false,"",problem,null,5,0,0,0);
    }
    @Test public void aFloorSetInAPauseShowsItsTime() {
        LiftView v=view(LiftView.Stage.PAUSED,turn(1,LiftTurn.Kind.FLOOR,0,30,false));
        assertEquals("Time goal :30",face(v).label+" "+face(v).number);
        v.clockEndsMs=NOW+12000;
        assertEquals(":12",face(v).number);
        v.turn=turn(2,LiftTurn.Kind.REST,0,60,false);
        assertEquals("Rest :12",face(v).label+" "+face(v).number);
    }
}
