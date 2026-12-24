package app.homegym;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import app.homegym.Model.Move;
import app.homegym.Model.Plan;

/** Read a single lifter's calculated display weights. Zero means no verified suggestion.
 * The calculation includes no workoutActivityId and never records an activity or a set. */
final class PiWeights {
    private static final String REST = "00000000-0000-0000-0000-000000000005";

    // Load the shared recipe only through the owner. Each lifter then supplies
    // their own authenticated context for a calculation over the same set IDs.
    static JSONObject recipe(PiClient owner, Plan plan) throws IOException {
        if(!Model.Roster.identifier(plan.id))return null;
        Object detail=owner.get("/v6/api/workouts/"+plan.id);
        if(!(detail instanceof JSONObject))return null;
        JSONObject workout=(JSONObject)detail;
        if(!plan.id.equals(workout.opt("id")))return null;
        if(!owner.uid.equals(workout.opt("userId")) && (!workout.isNull("userId") ||
                "custom".equals(plan.kind) || "daily".equals(plan.kind)))return null;
        if(!plan.recipeDigest.isEmpty() && !plan.recipeDigest.equals(PiPlans.recipeDigest(workout,plan.kind)))
            return null;
        return workout;
    }

    static int[] read(PiClient client, Plan plan, JSONObject workout) throws Exception {
        int[] empty=new int[plan.moves.length];
        if(empty.length==0 || workout==null || !plan.id.equals(workout.opt("id")))return empty;
        try {
            // The simulator flattens working sets and folds ordered rest rows into the preceding set.
            JSONArray rows=workout.optJSONArray("sets");
            if (rows==null || rows.length()>1024) return empty;
            Map<String,Integer> index=new HashMap<>();
            Set<String> all=new HashSet<>();
            int step=0, rest=0;
            for (int i=0;i<rows.length();i++) {
                JSONObject row=rows.optJSONObject(i);
                if (row==null || (!row.isNull("workoutId") && !plan.id.equals(row.opt("workoutId")))
                        || (!row.isNull("userId") && !client.uid.equals(row.opt("userId")))
                        || integer(row,"sortOrder",i)!=i) return empty;
                String id=row.optString("id","");
                if (!Model.Roster.identifier(id) || !(row.opt("id") instanceof String) || !all.add(id)) return empty;
                int reps=integer(row,"prescribedReps",0), seconds=integer(row,"prescribedDuration",0);
                if (REST.equals(row.opt("movementId"))) {
                    if (step==0 || seconds<1 || seconds>3600 || reps!=0) return empty;
                    rest+=seconds;
                    continue;
                }
                if (step>=empty.length || (step>0 && rest!=plan.moves[step-1].restSeconds)) return empty;
                rest=0;
                Move m=plan.moves[step];
                if (m.sets!=1 || !m.movementId.equals(row.opt("movementId")) || m.target!=reps
                        || m.seconds!=seconds || integer(row,"weightPercentage",100)!=m.weightPercentage)
                    return empty;
                if (!m.unweighted && reps>0 && m.weightPercentage>0 && m.weightPercentage<=200
                        && row.isNull("prescribedResistanceLevel") && !row.optBoolean("calibration")
                        && !row.optBoolean("progressive") && !row.optBoolean("practice"))
                    index.put(id,step);
                step++;
            }
            if (step!=empty.length || rest!=plan.moves[step-1].restSeconds || index.isEmpty()) return empty;
            JSONObject recipe=new JSONObject().put("id",plan.id).put("sets",rows);
            Object answer=client.suggestions(new JSONObject().put("resistanceProfileVersion","")
                    .put("workout",recipe));
            if (!(answer instanceof JSONArray)) return empty;
            JSONArray result=(JSONArray)answer;
            int[] weights=new int[empty.length];
            Set<String> seen=new HashSet<>();
            for (int i=0;i<result.length();i++) {
                JSONObject value=result.optJSONObject(i);
                if (value==null || !(value.opt("setId") instanceof String)) return empty;
                String id=value.getString("setId");
                if (!all.contains(id) || !seen.add(id)
                        || (!value.isNull("userId") && !client.uid.equals(value.opt("userId")))
                        || (!value.isNull("workoutId") && !plan.id.equals(value.opt("workoutId"))))
                    return empty;
                Integer slot=index.get(id);
                if (slot==null) continue; // The service also answers timed sets.
                Move m=plan.moves[slot];
                Object raw=value.opt("weight");
                if (!m.movementId.equals(value.opt("movementId"))
                        || integer(value,"prescribedReps",-1)!=m.target
                        || integer(value,"setWeightPercentage",-1)!=m.weightPercentage
                        || !value.isNull("resistanceLevel") || !(raw instanceof Number)) continue;
                // The server returns a 100% basis. Apply this set's percentage exactly once.
                double pounds=((Number)raw).doubleValue()*m.weightPercentage/100.0;
                if (pounds>=1 && pounds<=100) weights[slot]=(int)Math.round(pounds);
            }
            return weights;
        } catch (IOException unavailable) {
            // An unavailable/private workout must never fall back to a different owner's response.
            return empty;
        }
    }

    private static int integer(JSONObject row,String key,int absent) {
        if (!row.has(key) || row.isNull(key)) return absent;
        Object raw=row.opt(key);
        if (!(raw instanceof Number)) return -1;
        Number n=(Number)raw;
        return n.doubleValue()==n.intValue()?n.intValue():-1;
    }
}
