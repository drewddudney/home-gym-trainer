package app.homegym;

import app.homegym.Model.Entry;
import app.homegym.Model.Move;
import app.homegym.Model.Plan;
import app.homegym.Model.Record;
import app.homegym.Model.Roster;
import app.homegym.RecordingSync.Activity;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import static org.junit.Assert.*;

public class RecordingSyncTest {
    private static String id() {return UUID.randomUUID().toString();}
    private static JSONObject row(String key,String movement) throws Exception {
        return new JSONObject().put("id",key).put("movementId",movement).put("workoutId","plan");
    }
    private static JSONObject workout() throws Exception {
        return new JSONObject().put("id","plan").put("level","Intermediate")
                .put("type","Custom").put("title","Workout").put("sets",new JSONArray()
                    .put(row("a","push").put("prescribedReps",2))
                    .put(row("b",PiPlans.REST).put("prescribedDuration",40))
                    .put(row("c","hold").put("prescribedDuration",5)));
    }
    private static Record record(int n,boolean manual) throws Exception {
        Plan plan=new Plan("Workout","plan","",0,"","custom",PiPlans.recipeDigest(workout(),"custom"),
                new Move("Push",1,2,0,"push","",0,40),new Move("Hold",1,0,0,"hold","",5,0));
        Roster roster=new Roster(new String[]{"first","second"},new String[]{"a","b"},new String[]{id(),id()},manual);
        List<Entry> entries=new ArrayList<>();
        for(int i=0;i<n;i++) {
            long begin=1000+i*5000;
            int load=i>=2?0:(i%2==0?24:11);
            entries.add(new Entry(i%2,i/2,0,load,i<2?2:5,i<2?2*load:0,-1,-1,id(),begin,begin+5000,5000));
        }
        return new Record(id(),plan,new String[]{"First","Second"},new int[][]{{24,24},{11,11}},
                1000,21000,entries,0,false,-1,-1,-1,-1,-1,-1,roster,false,0,0);
    }

    @Test public void repeatingSidesRequireConfirmedGoalAndUniqueReceipt() throws Exception {
        Record r=record(2,true);
        assertEquals("/local/homegym/v1",HouseholdRoute.version(r));
        r.plan.moves[0]=new Move("Push",1,2,0,"push","",0,40,100,false,true);
        Activity a=new Activity(r,0,2,workout(),"fixture");
        JSONObject row=new JSONObject().put("repCount",2).put("repGoal",2)
                .put("associatedSetActivityIds",new JSONArray().put(r.entries.get(0).id));
        JSONArray rows=new JSONArray().put(row);
        JSONObject overview=new JSONObject(a.done.toString()).put("id",r.activityIds[0])
                .put("userId",r.ownerUids[0]).put("workoutType","Custom")
                .put("completed",true).put("duration",a.done.getInt("totalDuration"))
                .put("totalVolume",r.volume(0))
                .put("movementSets",new JSONArray().put(new JSONObject().put("movementId","push").put("sets",rows)));
        assertThrows(IOException.class,()->a.verifySummary(overview));
        row.put("repGoal",4);
        a.verifySummary(overview);
        rows.put(row);
        assertThrows(IOException.class,()->a.verifySummary(overview));
    }

    @Test public void changedRestOrSourceIdentityCannotMasqueradeAsSameWorkout() throws Exception {
        String before=PiPlans.recipeDigest(workout(),"custom");
        assertFalse(before.isEmpty());
        JSONObject changed=workout();
        JSONObject rest=changed.getJSONArray("sets").getJSONObject(1);
        rest.put("prescribedDuration",10);
        assertNotEquals(before,PiPlans.recipeDigest(changed,"custom"));
        rest.put("prescribedDuration",40).put("id","replacement");
        assertNotEquals(before,PiPlans.recipeDigest(changed,"custom"));
        rest.put("id","a");
        assertEquals("",PiPlans.recipeDigest(changed,"custom"));
        assertEquals("",PiPlans.recipeDigest(workout(),"program"));
    }

    @Test public void rejectsPracticeAndChangedRosterBeforeOpeningTransport() throws Exception {
        assertThrows(IOException.class,()->RecordingSync.upload(record(4,false)));
        Record r=record(4,true);
        r.ownerUids[0]="another";
        assertThrows(IllegalArgumentException.class,()->RecordingSync.upload(r));
    }

    @Test public void partialSoloRetainsUnperformedPrescriptionButNoPartnerMeasurements() throws Exception {
        Record r=record(1,true);
        assertEquals(1,RecordingSync.participants(r));
        Activity a=new Activity(r,0,1,workout(),"lab");
        assertEquals(0,a.start.getJSONArray("partnerActivityIds").length());
        assertEquals(3,a.infos.size());
        assertEquals(1,a.sets.size());
        Activity retry=new Activity(r,0,1,workout(),"lab");
        assertEquals(a.start.toString(),retry.start.toString());
        assertEquals(a.done.toString(),retry.done.toString());
        assertEquals(a.sets.keySet(),retry.sets.keySet());
    }

    private static JSONObject partial(Activity a,int measured) throws Exception {
        JSONObject raw=new JSONObject(a.start.toString()).put("completed",false);
        JSONArray rows=new JSONArray();
        raw.put("workoutSetActivity",rows);
        for(String key:a.sets.keySet()) {
            if(rows.length()==measured)break;
            JSONObject info=a.infos.get(key);
            rows.put(new JSONObject(a.sets.get(key).toString()).put("userId",a.uid)
                    .put("workoutActivityID",a.id).put("workoutId",info.getString("workoutId"))
                    .put("setId",info.getString("setId")).put("movementId",info.getString("movementId")));
        }
        return raw;
    }

    @Test public void createReplyLostBeforeFirstSetCanUseOriginalMapping() throws Exception {
        Record r=record(1,true);
        Activity original=new Activity(r,0,1,workout(),"lab");
        JSONObject raw=partial(original,0);
        Activity recovered=Activity.resume(r,0,1,"lab",raw,null);
        assertFalse(recovered.start.has("workoutSetActivity"));
        assertEquals(original.sets.keySet(),recovered.sets.keySet());
        assertEquals(original.done.toString(),recovered.done.toString());
        assertTrue(recovered.verify(raw,false,false).isEmpty());
        JSONObject card=raw.getJSONObject("contentCard");
        JSONArray ids=card.getJSONArray("sourceSetIds");
        assertEquals(1,ids.length()); // no rest or unperformed set
        ids.put(0,"other");
        assertThrows(IOException.class,()->Activity.resume(r,0,1,"lab",raw,null));
        card.remove("sourceSetIds");
        assertNull(Activity.resume(r,0,1,"lab",raw,null)); // legacy, exact recipe required
    }

    @Test public void partnerRetrySharesOnlyVerifiedSourceIdsAndPreservesDistinctLoads() throws Exception {
        Record r=record(4,true);
        Activity a=new Activity(r,0,2,workout(),"lab");
        Activity b=new Activity(r,1,2,workout(),"lab");
        JSONObject left=partial(a,2),right=partial(b,1);
        left.getJSONObject("contentCard").remove("sourceSetIds");
        Activity first=Activity.resume(r,0,2,"lab",left,null);
        JSONObject card=right.getJSONObject("contentCard");
        JSONArray ids=card.getJSONArray("sourceSetIds");
        assertEquals("c",ids.getString(1)); // skips the intervening rest row
        ids.put(1,"b");
        assertThrows(IOException.class,()->Activity.resume(r,1,2,"lab",right,first));
        card.remove("sourceSetIds");
        Activity second=Activity.resume(r,1,2,"lab",right,first);
        first.verifyPair(second);
        String push=r.entries.get(1).id,hold=r.entries.get(3).id;
        assertEquals(java.util.Collections.singleton(push),second.verify(right,false,false));
        assertEquals(11,second.sets.get(push).getInt("baseWeight"));
        assertEquals(5,second.sets.get(hold).getInt("duration"));
        assertEquals("c",second.infos.get(hold).getString("setId"));
        assertThrows(IOException.class,()->Activity.resume(r,1,2,"other",right,first));
        right.getJSONArray("workoutSetActivity").getJSONObject(0).put("baseWeight",24);
        assertThrows(IOException.class,()->Activity.resume(r,1,2,"lab",right,first));
    }

    @Test public void interruptedFirstOwnerResumesAfterBothStartsWithUnequalTurnCounts() throws Exception {
        Record r=record(3,true);
        Activity a=new Activity(r,0,2,workout(),"lab");
        Activity b=new Activity(r,1,2,workout(),"lab");
        JSONObject left=partial(a,1),right=partial(b,0);
        Activity first=Activity.resume(r,0,2,"lab",left,null);
        Activity second=Activity.resume(r,1,2,"lab",right,first);
        first.verifyPair(second);
        assertEquals(java.util.Collections.singleton(r.entries.get(0).id),first.verify(left,false,false));
        assertTrue(second.verify(right,false,false).isEmpty());
        assertEquals(2,first.sets.size());
        assertEquals(1,second.sets.size());
        assertThrows(IOException.class,()->Activity.resume(r,1,2,"lab",left,first));
        right.getJSONObject("contentCard").put("setMappingDigest","different");
        assertThrows(IOException.class,()->Activity.resume(r,1,2,"lab",right,first));
    }

    @Test public void partialReceiptRejectsNonPrefixAndMismatchedSourceAcrossOwners() throws Exception {
        Record r=record(4,true);
        Activity a=new Activity(r,0,2,workout(),"lab");
        JSONObject partial=partial(a,2);
        partial.getJSONArray("workoutSetActivity").remove(0);
        assertThrows(IOException.class,()->Activity.resume(r,0,2,"lab",partial,null));
        JSONObject changed=workout();
        changed.getJSONArray("sets").getJSONObject(2).put("id","different");
        Activity b=new Activity(r,1,2,changed,"lab");
        assertThrows(IOException.class,()->a.verifyPair(b));
    }

    @Test public void unacknowledgedPairResumeRequiresEveryOriginalSetForEachOwner() throws Exception {
        Record r=record(4,true);
        Activity original=new Activity(r,0,2,workout(),"lab");
        JSONObject saved=new JSONObject(original.start.toString()).put("completed",false);
        JSONArray rows=new JSONArray();
        saved.put("workoutSetActivity",rows);
        for(String key:original.sets.keySet()) {
            JSONObject source=original.infos.get(key);
            rows.put(new JSONObject(original.sets.get(key).toString()).put("userId",original.uid)
                    .put("workoutActivityID",original.id).put("workoutId",r.plan.id)
                    .put("setId",source.getString("setId")).put("movementId",source.getString("movementId")));
        }
        Activity continued=Activity.bound(r,0,2,"lab",saved,false);
        assertFalse(continued.completed);
        assertEquals(original.done.toString(),continued.done.toString());
        assertThrows(IOException.class,()->Activity.receipt(r,0,2,"lab",saved));
        assertThrows(IOException.class,()->Activity.bound(r,1,2,"lab",saved,false));
        JSONObject card=saved.getJSONObject("contentCard");
        card.put("recordingRestSeconds",20);
        assertThrows(IOException.class,()->Activity.bound(r,0,2,"lab",saved,false));
        card.put("recordingRestSeconds",0);
        JSONArray partner=card.getJSONArray("recordingParticipants").getJSONObject(1).getJSONArray("setActivityIds");
        String key=partner.getString(0);
        partner.put(0,id());
        assertThrows(IOException.class,()->Activity.bound(r,0,2,"lab",saved,false));
        partner.put(0,key);
        JSONObject last=rows.getJSONObject(1);
        rows.put(1,rows.get(0));
        assertThrows(IOException.class,()->Activity.bound(r,0,2,"lab",saved,false));
        rows.put(1,last);
        rows.remove(0);
        assertThrows(IOException.class,()->Activity.bound(r,0,2,"lab",saved,false));
    }

    @Test public void distinctOwnersTimedSetsAndMissingOrForeignReadback() throws Exception {
        Record r=record(4,true);
        assertEquals(2,RecordingSync.participants(r));
        Activity a=new Activity(r,0,2,workout(),"lab"),b=new Activity(r,1,2,workout(),"lab");
        assertEquals(b.id,a.start.getJSONArray("partnerActivityIds").getString(0));
        assertEquals(a.id,b.start.getJSONArray("partnerActivityIds").getString(0));
        assertEquals(2,b.done.getInt("totalReps"));
        assertEquals(22,b.volume);
        JSONObject timed=b.sets.get(r.entries.get(3).id);
        assertEquals(5,timed.getInt("duration"));
        assertEquals(0,timed.getInt("baseWeight"));
        assertEquals(0,timed.getInt("repCount"));
        assertEquals(0,timed.getJSONArray("reps").length());

        JSONObject raw=new JSONObject(b.start.toString()).put("completed",true);
        java.util.Iterator<String> keys=b.done.keys();
        while(keys.hasNext()) {
            String key=keys.next();
            raw.put(key,b.done.get(key));
        }
        JSONArray rows=new JSONArray();
        raw.put("workoutSetActivity",rows);
        // Matching completion and summary counters alone cannot verify any set.
        assertThrows(IOException.class,()->b.verify(raw,true,true));
        for(String key:b.sets.keySet())rows.put(new JSONObject(b.sets.get(key).toString())
                .put("workoutActivityID",b.id).put("userId",b.uid)
                .put("workoutId",r.plan.id).put("setId",b.infos.get(key).getString("setId"))
                .put("movementId",b.infos.get(key).getString("movementId")));
        assertEquals(b.sets.keySet(),b.verify(raw,true,true));
        // Completion was durable but the response was lost. The workout template
        // and the old picker labels are no longer needed to verify this receipt.
        r.owners[1]="Renamed";
        Activity recovered=Activity.receipt(r,1,2,"lab",raw);
        assertTrue(recovered.completed);
        assertFalse(recovered.start.has("workoutSetActivity"));
        JSONObject card=raw.getJSONObject("contentCard");
        card.put("recordingSessionId",id());
        assertThrows(IOException.class,()->Activity.receipt(r,1,2,"lab",raw));
        card.put("recordingSessionId",r.id).put("recipeDigest","other");
        assertThrows(IOException.class,()->Activity.receipt(r,1,2,"lab",raw));
        card.put("recipeDigest",r.plan.recipeDigest);
        JSONObject first=rows.getJSONObject(0);
        String sourceId=first.getString("setId");
        first.put("setId","changed");
        assertThrows(IOException.class,()->Activity.receipt(r,1,2,"lab",raw));
        first.put("setId",sourceId);
        assertThrows(IOException.class,()->Activity.receipt(r,1,2,"other-device",raw));
        rows.getJSONObject(0).put("userId",a.uid);
        assertThrows(IOException.class,()->b.verify(raw,true,true));
        rows.getJSONObject(0).put("userId",b.uid).put("baseWeight",24);
        assertThrows(IOException.class,()->b.verify(raw,true,true));
        rows.put(0,rows.get(1));
        assertThrows(IOException.class,()->b.verify(raw,true,true));
    }
}
