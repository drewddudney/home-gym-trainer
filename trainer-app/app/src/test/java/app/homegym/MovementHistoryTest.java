package app.homegym;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import java.io.IOException;
import static org.junit.Assert.*;

public class MovementHistoryTest {
    private static final String WHEN="2015-02-03T15:00:00.450Z";

    private JSONObject stats() throws Exception {
        return new JSONObject().put("movementId","press").put("maxOneRepMax",
                new JSONObject().put("value",44).put("date",WHEN));
    }
    private JSONObject page(JSONObject set) throws Exception {
        return new JSONObject().put("movementSets",new JSONArray().put(new JSONObject()
                .put("movementId","press").put("totalVolume",620).put("totalWork",1520)
                .put("sets",new JSONArray().put(set).put(new JSONObject().put("repGoal",16)))));
    }
    private JSONObject cue() throws Exception {
        return new JSONObject().put("id","cue").put("movementId","press").put("userId","one")
                .put("setActivityId","left").put("triggeredAt",WHEN).put("feedback","Sample cue");
    }
    private JSONObject combined() throws Exception {
        return new JSONObject().put("weight",38).put("repCount",16).put("repGoal",16)
                .put("oneRepMax",44).put("endTime","2015-02-03T09:00:00.450620-06:00")
                .put("associatedSetActivityIds",new JSONArray().put("left").put("right"))
                .put("prs",new JSONArray().put("Strength").put("BlockVolume"))
                .put("triggeredFeedback",new JSONArray().put(cue()))
                .put("leftSideMovementSet",new JSONObject().put("repCount",8)
                        .put("triggeredFeedback",new JSONArray().put(cue()))
                        .put("prs",new JSONArray().put("Strength")))
                .put("rightSideMovementSet",new JSONObject().put("repCount",8));
    }

    @Test public void recordedPowerUsesWholeWattsAfterConversion() throws Exception {
        JSONObject pr=new JSONObject().put("date",WHEN).put("value",2362.2299423217773);
        MovementHistory h=new MovementHistory("owner","press",stats().put("maxConcentricPower",pr));
        assertEquals(266,h.power.value);
    }

    @Test public void preservesSideCountsWithoutDoubleCountingVolumeFeedbackOrRecords() throws Exception {
        MovementHistory records=new MovementHistory("one","press",stats());
        records.add(page(combined()));
        records.finish();
        MovementHistory.Workout row=records.workouts.get(0);
        assertEquals(620,row.volume);
        assertEquals(1520,row.work);
        assertEquals(2,row.sets.size());
        assertEquals(0,row.sets.get(1).weight);
        assertEquals(0,row.sets.get(1).reps);
        assertSame(row.sets.get(0),records.strengthSet);
        assertEquals(8,records.strengthSet.each);
        assertEquals(16,records.strengthSet.reps);
        assertEquals(2,records.strengthSet.awards.size());
        assertEquals(1,records.cues.size());
        assertEquals(1,records.cues.get(0).count);
    }

    @Test public void noInferredStrengthOrPerSideCounts() throws Exception {
        MovementHistory records=new MovementHistory("one","press",stats());
        JSONObject row=combined().put("oneRepMax",41);
        row.getJSONObject("leftSideMovementSet").put("repCount",6);
        records.add(page(row));
        assertEquals(0,records.workouts.get(0).sets.get(0).each);
        assertNull(records.strengthSet);
        assertNull(records.power);
        assertNull(records.volume);
    }

    @Test public void mismatchedOwnerMovementAndDuplicateSetPagesFailClosed() throws Exception {
        assertThrows(IOException.class,()->new MovementHistory("one","row",stats()));
        MovementHistory records=new MovementHistory("one","press",stats());
        JSONObject wrong=page(combined());
        wrong.getJSONArray("movementSets").getJSONObject(0).put("movementId","row");
        assertThrows(IOException.class,()->records.add(wrong));
        JSONObject crossed=combined().put("triggeredFeedback",new JSONArray().put(cue().put("userId","two")));
        assertThrows(IOException.class,()->records.add(page(crossed)));
        MovementHistory another=new MovementHistory("one","press",stats());
        another.add(page(combined()));
        assertThrows(IOException.class,()->another.add(page(combined())));
    }
}
