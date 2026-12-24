package app.homegym;

import app.homegym.Model.Entry;
import app.homegym.Model.Move;
import app.homegym.Model.Plan;
import app.homegym.Model.Record;
import org.json.JSONObject;
import org.junit.Test;

import java.util.Collections;
import java.util.HashSet;
import java.util.UUID;
import static org.junit.Assert.*;

public class HouseholdSessionTest {
    private final Plan plan=new Plan("Routine","plan","",60,"","custom","recipe",
            new Move("Press",1,8,0,"press",""),new Move("Stretch",1,0,0,"stretch","",20,0));
    private final int[][] loads={{44,1},{11,1}};
    private long elapsed;
    private final Session.Clock clock=()->elapsed;

    private Household.Member member(String uid,String profile,String name) {
        return new Household.Member(profile,uid,name,0,new JSONObject(),
                Collections.singletonList(plan),Collections.emptyList());
    }
    private Household.Member[] pair() {
        return new Household.Member[]{member("uid-a","p-a","A"),member("uid-b","p-b","B")};
    }
    private Session start(boolean recording) {
        return Session.startHousehold(plan,pair(),loads,1000,recording,clock);
    }
    private Record reload(Record saved,int sync) {
        return Store.decode(saved.id,saved.finishedMs,Store.encode(saved,-1,false),sync);
    }

    @Test public void localIdentifiersAllowOnlyTheOriginalAsciiAlphabetAndLengths() throws Exception {
        java.util.regex.Pattern prior=java.util.regex.Pattern.compile("[a-zA-Z0-9_-]{1,128}");
        for(int i=0;i<=Character.MAX_VALUE;i++) {
            String id="Z"+(char)i+"9";
            assertEquals(prior.matcher(id).matches(),Model.Roster.identifier(id));
        }
        String full=String.join("",Collections.nCopies(128,"_"));
        assertEquals(full,PiClient.identifier(full));
        for(String invalid:new String[]{null,"",full+"a","a/b","..","a\n"})
            assertThrows(java.io.IOException.class,()->PiClient.identifier(invalid));
    }

    @Test public void unknownWarmupAndDropSetRowsRequireSeparateWeightInput() throws Exception {
        JSONObject set=new JSONObject().put("blockNumber",1);
        assertEquals(0,PiPlans.repeatBlock(set));
        for(String flag:new String[]{"warmUp","dropSet","burnout","calibration","chains","eccentric",
                "flex","practice","progressive","spotter"})set.put(flag,false);
        assertEquals(1,PiPlans.repeatBlock(set));
        assertEquals(0,PiPlans.repeatBlock(set.put("warmUp",true)));
        assertEquals(0,PiPlans.repeatBlock(set.put("warmUp",false).put("dropSet",true)));
        assertEquals(0,PiPlans.repeatBlock(set.put("dropSet",false).put("blockNumber",0)));
    }

    @Test public void missingWeightCannotEnterASetOrCrossLifters() {
        Move press=new Move("Press",1,8,0,"press","",0,0,100,false,false,1);
        Move easier=new Move("Press",1,8,0,"press","",0,0,70);
        Plan circuit=new Plan("Lifts","plan","",60,"","custom","recipe",press,press,easier,press);
        int u=Session.NEEDS_WEIGHT;
        int[][] defaults={{u,u,u,29},{12,u,u,u}};
        Session s=Session.startHousehold(circuit,pair(),defaults,1000,true,clock);
        s.rep();
        s.observeReps(3,18,11);
        s.endSet(1100);
        assertTrue(s.snapshot().entries.isEmpty());
        assertEquals(0,s.snapshot().reps);
        s=Session.restore(reload(s.snapshot(),0),clock);
        s.resume(1100);
        s.adjust(27-u,1100);
        assertArrayEquals(new int[]{27,27,u,29},s.snapshot().weights[0]);
        assertArrayEquals(new int[]{12,u,u,u},s.snapshot().weights[1]);
        s.rep();elapsed=2000;s.endSet(3100);
        s.pause();
        Record pivot=reload(s.snapshot(),0);
        assertEquals(12,pivot.weights[pivot.owner()][pivot.move()]);
        pivot.weights[0][0]=u;
        assertThrows(IllegalArgumentException.class,()->Session.restore(pivot,clock));
    }

    @Test public void requiredEntryExcludesSetupAcrossRestartSidesAndPartnerHandoff() {
        Move press=new Move("Press",1,1,0,"press","",0,10,100,false,true);
        Plan sided=new Plan("Routine","plan","",60,"","custom","recipe",press);
        int u=Session.NEEDS_WEIGHT;
        Session s=Session.startHousehold(sided,pair(),new int[][]{{u},{u}},1000,true,clock);
        elapsed=30_000;
        Record first=reload(s.snapshot(),0);
        assertEquals(0,first.activeMs);
        assertEquals(0,first.turnStartedMs);
        s=Session.restore(first,clock);
        elapsed+=60_000;
        s.resume(91_000);
        elapsed+=10_000;
        s.adjust(27-u,101_000);
        elapsed+=2000;
        s.rep();
        assertTrue(press.betweenSides(s.snapshot().reps));
        s=Session.restore(reload(s.snapshot(),0),clock);
        elapsed+=60_000;
        s.resume(163_000);
        s.awaitRequiredWeight(); // An already-started side cannot lose its clock.
        elapsed+=3000;
        s.rep();
        s.endSet(166_000);
        s.pause();
        s.addRest(4000);
        elapsed+=4000;
        s.resume(170_000);
        elapsed+=9000;
        s.pause();
        s.addRest(9000); // A paused keypad is not the between-set countdown.
        Record waiting=reload(s.snapshot(),0);
        assertEquals(5000,waiting.activeMs);
        assertEquals(4000,waiting.restMs);
        assertEquals(0,waiting.turnStartedMs);
        assertEquals(u,waiting.weights[1][0]);
        s=Session.restore(waiting,clock);
        s.resume(179_000);
        elapsed+=6000;
        s.adjust(11-u,185_000);
        elapsed+=3000;
        s.rep();
        s.pause();
        Record done=reload(s.finishPractice(188_000),1);
        assertTrue(Store.sameWorkout(first,done));
        assertEquals(101_000,done.entries.get(0).startedMs);
        assertEquals(5000,done.entries.get(0).activeMs);
        assertEquals(185_000,done.entries.get(1).startedMs);
        assertEquals(3000,done.entries.get(1).activeMs);
        assertEquals(12,RecordingSync.duration(done));
    }

    @Test public void onlyRequiredInputDefersAKnownLoad() {
        Session s=Session.startHousehold(plan,pair(),new int[][]{{3,0},{11,0}},1000,false,clock);
        s.awaitRequiredWeight();
        elapsed=5000;
        s.observeReps(2,3,4);
        s.rep();
        assertEquals(0,s.snapshot().reps);
        s=Session.restore(reload(s.snapshot(),0),clock);
        s.resume(6000);
        s.awaitRequiredWeight();
        elapsed+=6000;
        assertEquals(3,s.snapshot().weights[0][0]);
        assertEquals(0,s.snapshot().activeMs);
        s.adjust(5-3,12_000);
        elapsed+=2000;
        s.adjust(1,14_000); // An optional edit keeps the accepted turn's start.
        elapsed+=1000;
        s.rep();
        s.endSet(15_000);
        Entry set=s.snapshot().entries.get(0);
        assertEquals(6,set.weight);
        assertEquals(12_000,set.startedMs);
        assertEquals(3000,set.activeMs);
        Session manual=start(true);
        elapsed+=4000;
        manual.adjust(-1,5000);
        assertEquals(1000,manual.snapshot().turnStartedMs);
        assertEquals(4000,manual.snapshot().activeMs);
    }

    @Test public void perSideChangeSurvivesRestartAndPartialPartnerSet() {
        Move row=new Move("Press",1,10,0,"press","",0,18,100,false,true);
        Plan sided=new Plan("Routine","plan","",60,"","custom","recipe",row);
        Session s=Session.startHousehold(sided,pair(),new int[][]{{27},{12}},1000,true,clock);
        for(int i=0;i<10;i++)s.rep();
        Record saved=reload(s.snapshot(),0);
        assertTrue(saved.plan.moves[0].betweenSides(saved.reps));
        s=Session.restore(saved,clock);
        elapsed=2500;s.resume(3500);
        for(int i=0;i<11;i++)s.rep();
        elapsed+=6500;s.endSet(10000);
        s.pause();s=Session.restore(reload(s.snapshot(),0),clock);
        assertEquals(1,s.snapshot().owner());
        assertEquals(12,s.snapshot().weights[1][0]);
        assertEquals(0,s.snapshot().reps);
        s.resume(10000);
        for(int i=0;i<14;i++)s.rep();
        elapsed+=2000;s.endSet(12000);
        Record r=reload(s.snapshot(),1);
        assertEquals(2,r.entries.size());
        assertEquals(20,r.entries.get(0).reps);
        assertEquals(14,r.entries.get(1).reps);
        assertEquals(540,r.volume(0));
        assertEquals(168,r.volume(1));
        assertEquals("/local/homegym/v2",HouseholdRoute.version(r));
        assertTrue(r.complete());
    }

    @Test public void timedGoalsStopAtSideBoundaryWithoutCreditingUnperformedTime() {
        Move stretch=new Move("Stretch",1,0,0,"stretch","",20,0,100,true,true);
        Plan sided=new Plan("Workout","plan","",60,"","custom","recipe",stretch);
        Session s=Session.startHousehold(sided,new Household.Member[]{pair()[0]},new int[][]{{0}},1000,true,clock);
        elapsed=20000;s.elapsed(40);
        assertEquals(20,s.snapshot().reps);
        assertTrue(stretch.betweenSides(s.snapshot().reps));
        s=Session.restore(reload(s.snapshot(),0),clock);
        assertEquals(40,s.snapshot().plan.moves[0].timedGoal());
        assertEquals(20,s.snapshot().reps);
        elapsed=80000;s.resume(81000);
        elapsed+=7000;s.elapsed(27);s.endSet(88000);
        Record r=reload(s.snapshot(),1);
        assertEquals(27000,r.activeMs);
        assertEquals(0,r.volume(0));
        assertEquals(27,r.entries.get(0).reps);
        assertEquals("/local/homegym/v2",HouseholdRoute.version(r));
    }

    @Test public void checkpointsRetainIdentityAndExcludePausedTimeAcrossRestartAndRest() throws Exception {
        Session s=start(true);
        Record first=s.snapshot();
        assertFalse(Store.eligible(first,false));
        elapsed=1000;
        s.rep();
        Record saved=reload(s.snapshot(),0);
        elapsed=8000;
        s=Session.restore(saved,clock);
        assertTrue(s.snapshot().paused);
        assertEquals(1000,s.snapshot().activeMs);
        s.resume(9000);
        elapsed+=500;
        s.rep();
        s.endSet(9500);
        s.pause();
        Record rest=s.snapshot();
        String checkpoint=Store.encode(rest,17,false);
        Record restored=Store.decode(rest.id,0,checkpoint,0);
        assertEquals(17,Store.remaining(restored,checkpoint));
        assertEquals(1,restored.ownerIndex("uid-b"));
        assertEquals(-1,restored.ownerIndex("B"));
        assertEquals(11,restored.weights[restored.owner()][restored.move()]);
        assertEquals(first.id,restored.id);
        assertArrayEquals(first.activityIds,restored.activityIds);
        assertArrayEquals(first.profileIds,restored.profileIds);
        assertEquals("recipe",restored.plan.recipeDigest);
        elapsed+=17000;
        s=Session.restore(restored,clock);
        s.resume(26500);
        elapsed+=2000;
        s.rep();
        s.pause();
        elapsed+=9000;
        Record ended=reload(s.finishPractice(37500),1);
        assertEquals(3500,ended.activeMs);
        Entry a=ended.entries.get(0),b=ended.entries.get(1);
        assertEquals(1000,a.startedMs);
        assertEquals(9500,a.finishedMs);
        assertEquals(1500,a.activeMs);
        assertEquals(26500,b.startedMs);
        assertEquals(2000,b.activeMs);
        assertEquals(88,ended.volume(0));
        assertEquals(11,ended.volume(1));
        HashSet<UUID> ids=new HashSet<>();
        for(String id:new String[]{first.id,first.activityIds[0],first.activityIds[1],a.id,b.id})
            assertTrue(ids.add(UUID.fromString(id)));
        assertEquals(rest.entries.get(0).id,a.id);
        assertTrue(Store.eligible(ended,false));
        assertFalse(Store.eligible(ended,true));
        Record receipt=reload(ended,2);
        assertTrue(receipt.verified);
        assertFalse(Store.eligible(receipt,false));
        assertFalse(Store.continues(ended,restored));
        assertFalse(Store.continues(restored,saved));
    }

    @Test public void zeroLoadOnlyForExplicitlyUnweightedMovesAcrossPauseAndPartnerChange() throws Exception {
        Plan p=new Plan("Mix","plan","",60,"","custom","recipe",
                new Move("Bodyweight",1,5,0,"air","",0,0,100,true),
                new Move("Press",1,4,0,"press",""),new Move("Stretch",1,0,0,"stretch","",20,0));
        int[][] starts={{55,44,20},{27,11,10}};
        Session s=Session.startHousehold(p,pair(),starts,1000,true,clock);
        s.adjust(55);
        s.observeReps(10,3,1);
        assertEquals(0,s.snapshot().reps);
        assertEquals(0,s.snapshot().weights[0][0]);
        assertEquals(55,starts[0][0]);
        for(int turn=0;turn<6;turn++) {
            elapsed+=4000;
            if(turn<4)s.rep();else s.elapsed(4);
            s.endSet(1000+elapsed);
            if(turn<5) {
                s.pause();
                s=Session.restore(reload(s.snapshot(),0),clock);
                s.resume(1000+elapsed);
            }
        }
        Record ended=reload(s.snapshot(),1);
        assertEquals(44,ended.volume(0));
        assertEquals(11,ended.volume(1));
        for(int index:new int[]{0,1,4,5}) {
            assertEquals(0,ended.entries.get(index).weight);
            assertEquals(0,ended.entries.get(index).volume);
        }
        starts[1][1]=0;
        assertThrows(IllegalArgumentException.class,()->Session.startHousehold(p,pair(),starts,1000,true,clock));
        JSONObject meta=new JSONObject().put("onMachine",false);
        assertTrue(PiPlans.loggable(meta,5));
        meta.put("onMachine",true).put("onMachineInfo",new JSONObject().put("resistanceType","Spring"));
        assertFalse(PiPlans.loggable(meta,5));
        assertTrue(PiPlans.loggable(meta,0));
        assertFalse(PiPlans.loggable(new JSONObject(),1));
    }

    @Test public void onlyExplicitManualRecordingEntersOutbox() throws Exception {
        Session practice=start(false);
        practice.rep();
        practice.pause();
        Record privateRow=reload(practice.finishPractice(2000),0);
        assertFalse(privateRow.recording);
        assertFalse(Store.eligible(privateRow,false));
        assertThrows(IllegalStateException.class,()->reload(privateRow,1));
        Session session=start(true);
        session.rep();
        session.pause();
        Record ended=session.finishPractice(2000);
        assertEquals(1,ended.entries.size());
        assertEquals(0,ended.volume(1));
        assertThrows(IllegalStateException.class,()->reload(ended,0));
        assertThrows(IllegalStateException.class,()->Store.decode(ended.id,ended.finishedMs,
                Store.encode(ended,-1,true),1));
        assertThrows(IllegalArgumentException.class,()->Session.startHousehold(
                new Plan("Undigested",plan.moves),pair(),loads,1000,true));
    }

    @Test public void legacyPracticeStaysPrivateEvenWhenNamesMatch() throws Exception {
        Session s=Session.start(plan,new String[]{"A","B"},loads,1000);
        s.rep();
        s.pause();
        Record original=s.snapshot();
        JSONObject old=new JSONObject(Store.encode(original,-1,false));
        for(String key:new String[]{"household","recording","turnStarted","turnActive","recipeDigest"})
            old.remove(key);
        Record legacy=Store.decode(original.id,0,old.toString(),0);
        assertEquals(-1,legacy.ownerIndex("uid-a"));
        Record ended=Session.restore(legacy).finishPractice(3000);
        assertFalse(Store.eligible(ended,false));
        assertEquals(44,ended.volume(0));
    }

    @Test public void duplicateIdentitiesAndMutatedCheckpointsFailClosed() throws Exception {
        Household.Member[] duplicate=pair();
        duplicate[1]=member("uid-a","p-b","B");
        assertThrows(IllegalArgumentException.class,()->Session.startHousehold(plan,duplicate,loads,1000,true));
        duplicate[1]=member("uid-b","p-a","B");
        assertThrows(IllegalArgumentException.class,()->Session.startHousehold(plan,duplicate,loads,1000,true));
        Session s=start(true);
        Record stale=s.snapshot();
        stale.ownerUids[0]="uid-b";
        assertThrows(IllegalArgumentException.class,()->Session.restore(stale));
        assertEquals("uid-a",s.snapshot().ownerUids[0]);
        s.rep();
        s.endSet(2000);
        s.pause();
        Record checkpoint=s.snapshot();
        JSONObject tampered=new JSONObject(Store.encode(checkpoint,30,false));
        tampered.getJSONArray("sets").getJSONObject(0).put("owner",1);
        assertThrows(IllegalArgumentException.class,()->Store.decode(checkpoint.id,0,tampered.toString(),0));
    }

    @Test public void onlyVisibleBetweenTurnRestAccumulatesAcrossCheckpoints() throws Exception {
        Session s=start(true);
        s.pause();
        s.addRest(500);
        s.resume(1000);
        elapsed=2000;
        s.rep();
        s.pause();
        s.addRest(1000);
        s.resume(3000);
        s.endSet(3000);
        s.addRest(1000);
        s.pause();
        assertEquals(0,s.snapshot().restMs);
        s.addRest(-100);
        s.addRest(Long.MAX_VALUE);
        s.addRest(1750);
        Record first=s.snapshot();
        assertEquals(1750,first.restMs);
        String saved=Store.encode(first,9,false);
        Record restored=Store.decode(first.id,0,saved,0);
        assertEquals(9,Store.remaining(restored,saved));
        assertEquals(1750,restored.restMs);
        elapsed+=60_000;
        s=Session.restore(restored,clock);
        s.addRest(250);
        assertFalse(Store.continues(s.snapshot(),first));
        s.resume(65000);
        s.pause();
        s.addRest(4000); // explicit pause before a rep is not a rest
        s.resume(70000);
        elapsed+=1000;
        s.rep();
        s.pause();
        Record finalRow=reload(s.finishPractice(71000),1);
        assertEquals(2000,finalRow.restMs);
        assertEquals(3000,finalRow.activeMs);
        assertEquals(2000,reload(finalRow,2).restMs);
        JSONObject legacy=new JSONObject(saved);
        legacy.remove("restMs");
        assertEquals(0,Store.decode(first.id,0,legacy.toString(),0).restMs);
    }

    @Test public void backwardWallClockUsesMeasuredTimeWithoutCountingPause() {
        Session s=start(true);
        elapsed=900;
        s.rep();
        s.pause();
        elapsed+=30000;
        s.resume(200);
        elapsed+=500;
        s.endSet(300);
        s.pause();
        s.addRest(600);
        s.resume(400);
        elapsed+=250;
        s.rep();
        s.pause();
        Record r=reload(s.finishPractice(500),1);
        assertEquals(1400,r.entries.get(0).activeMs);
        assertEquals(2400,r.entries.get(0).finishedMs);
        assertEquals(3000,r.entries.get(1).startedMs);
        assertEquals(3250,r.entries.get(1).finishedMs);
        assertEquals(3250,r.finishedMs);
        assertEquals(1650,r.activeMs);
        assertEquals(600,r.restMs);
    }

    @Test public void damagedRecordingDoesNotHideValidPendingRowsOrLeakBetweenOwners() throws Exception {
        Session s=start(true);
        elapsed=5000;
        s.rep();
        s.pause();
        Record record=s.finishPractice(6000);
        String data=Store.encode(record,-1,false);
        Store.Rows pending=new Store.Rows();
        pending.collect("uid-a",null,record.id,record.finishedMs,"{",1);
        pending.collect("uid-b",null,record.id,record.finishedMs,data,1);
        pending.collect("uid-a",null,record.id,record.finishedMs,
                new JSONObject(data).put("restMs",-1).toString(),1);
        pending.collect("uid-a",null,record.id,record.finishedMs,data,1);
        assertEquals(3,pending.unreadable);
        assertEquals(1,pending.size());
        assertEquals(record.id,pending.get(0).id);
        Store.Rows history=new Store.Rows();
        history.collect("uid-a","unknown",record.id,record.finishedMs,data,1);
        assertTrue(history.isEmpty());
        history.collect("uid-a","uid-b",record.id,record.finishedMs,data,1);
        assertEquals(1,history.size());
    }
}
