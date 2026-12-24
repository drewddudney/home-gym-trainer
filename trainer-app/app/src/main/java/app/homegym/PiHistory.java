package app.homegym;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.text.ParsePosition;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import app.homegym.Model.Entry;
import app.homegym.Model.Move;
import app.homegym.Model.Plan;
import app.homegym.Model.Record;

/** Read-only projections for the selected profile. Never feed these rows into Session.restore or Store.save. */
final class PiHistory {
    private static final int PAGE = 100;
    private static final int ENRICH = 2;
    private static final Pattern STAMP = Pattern.compile(
            "(\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2})(?:\\.(\\d{1,9}))?(Z|[+-]\\d{2}:?\\d{2})");

    private final PiClient client;
    private final String prefix, route, uid, name;
    private final SimpleDateFormat clock = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSZ",Locale.US);

    private PiHistory(PiClient client) throws IOException {this(client,client.uid,client.name);}
    private PiHistory(PiClient client,String owner,String name) throws IOException {
        this.client = client;
        this.name = name;
        uid = safeId(owner);
        prefix = "pi:" + uid + ":";
        route = "/v6/api/formatted/users/" + uid + "/workout-summaries";
        clock.setTimeZone(TimeZone.getTimeZone("UTC"));
        clock.setLenient(false);
    }

    static List<Record> read(PiClient client) throws Exception {
        return new PiHistory(client).readPages();
    }

    /** One workout in the server's form, from this trainer or from the cache, as a row like those that are read here. */
    static Record row(String uid,String name,JSONObject summary) throws Exception {
        PiHistory history = new PiHistory(null,uid,name);
        history.requireOwner(summary);
        return history.project(summary,safeId(summary.getString("id")),false);
    }

    static boolean needsDetail(Record r) {
        if (r.plan.moves.length == 0) return true;
        for (Entry entry : r.entries) {
            if(entry.volume<0)return true;
            Move move=r.plan.moves[entry.move];
            if(entry.measuredSeconds<0 && (entry.goalSeconds>0
                    || (entry.goalSeconds<0 && move.target==0 && move.seconds>0)))return true;
        }
        return false;
    }

    /** Resolve by activity ID, never by the mutable workout template ID. */
    static Record detail(PiClient client, Record record) throws Exception {
        PiHistory history = new PiHistory(client);
        if (!record.id.startsWith(history.prefix)) throw new IOException("Different history owner");
        String id = safeId(record.id.substring(history.prefix.length()));
        return history.loadDetail(id);
    }

    private List<Record> readPages() throws Exception {
        List<Record> results = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        int total = -1;
        for (int offset = 0; ; offset += PAGE) {
            if (offset > 1000000) throw new IOException("History exceeds paging limit");
            Object body = client.get(route,PAGE,offset);
            int count = client.total;
            if (!(body instanceof JSONArray)) throw new IOException("Expected history list");
            JSONArray page = (JSONArray)body;
            if (total < 0) total = count;
            if (page.length() > PAGE || total >= 0 && (count != total ||
                    page.length() != Math.min(PAGE,total-offset)))
                throw new IOException("History changed while paging");
            for (int i = 0; i < page.length(); i++) {
                JSONObject row = page.getJSONObject(i);
                String id = safeId(row.getString("id"));
                requireOwner(row);
                if (!seen.add(id)) throw new IOException("Duplicate activity in history");
                if (!completed(row)) continue;
                // Older list pages deliberately omit movementSets. Avoid one request
                // per archived workout. The rest can be opened individually on demand.
                if (results.size() < ENRICH && row.optJSONArray("movementSets") == null) {
                    try {
                        results.add(loadDetail(id));
                        continue;
                    } catch (IOException unavailable) {
                        // A missing detail must not lose the verified summary.
                    }
                }
                results.add(project(row,id,results.size() < ENRICH));
            }
            if (page.length() < PAGE || seen.size() == total) return results;
        }
    }

    private Record loadDetail(String id) throws Exception {
        Object body = client.get(route + "/" + id);
        if (!(body instanceof JSONObject)) throw new IOException("Expected workout detail");
        JSONObject row = (JSONObject)body;
        requireOwner(row);
        if (!id.equals(row.getString("id")) || !completed(row))
            throw new IOException("Workout detail does not match the saved activity");
        return project(row,id,true);
    }

    private static boolean completed(JSONObject row) {
        return row.optBoolean("completed",true) && row.isNull("deletedAt");
    }

    private static String safeId(String id) throws IOException {
        if (!Model.Roster.identifier(id)) throw new IOException("Invalid history ID");
        return id;
    }

    private void requireOwner(JSONObject row) throws IOException {
        if (!uid.equals(row.optString("userId"))) throw new IOException("Different workout owner");
    }

    private long timestamp(String value) throws IOException {
        Matcher match = STAMP.matcher(value);
        if (!match.matches()) throw new IOException("Invalid workout time");
        String fraction = match.group(2);
        String ms = fraction == null ? "000" : (fraction + "000").substring(0,3);
        String zone = match.group(3);
        String normal = match.group(1) + "." + ms + ("Z".equals(zone) ? "+0000" : zone.replace(":",""));
        ParsePosition position = new ParsePosition(0);
        java.util.Date parsed = clock.parse(normal,position);
        if (parsed == null || position.getIndex() != normal.length())
            throw new IOException("Invalid workout time");
        return parsed.getTime();
    }

    private static String field(JSONObject o,String key) {
        return o.isNull(key) ? "" : o.optString(key).trim();
    }

    private static int number(JSONObject o,String key,int missing) {
        Object value = o.opt(key);
        if (!(value instanceof Number)) return missing;
        double n = ((Number)value).doubleValue();
        return n >= 0 && n <= Integer.MAX_VALUE ? (int)Math.round(n) : missing;
    }

    /** A starting weight may come from this, so it is always for one arm. A bar row that does not say
     *  what the whole bar had ("barWeight" missing) is taken as the whole bar: half as much rather than twice as much. */
    static int perArm(JSONObject set,boolean bar) {
        int load = number(set,"weight",0);
        return bar ? (int)LiftHistory.round(set.optInt("barWeight",load)/2.0) : load;
    }
    private Record project(JSONObject row,String id,boolean enrich) throws Exception {
        if (client != null) LiftHistory.keep(row);       // weights, modes and records of each set, for the summary page
        Map<String,Boolean> bars = client != null ? Recipes.bars() : new HashMap<>();
        LiftHistory.bars(row,bars);
        long start = timestamp(row.getString("UTCTimestamp"));
        int seconds = number(row,"duration",0);
        long finish = start + seconds*1000L;
        String title = field(row,"name");
        if (title.isEmpty()) title = "Workout";
        JSONArray groups = row.optJSONArray("movementSets");
        List<Move> moves = new ArrayList<>();
        List<Entry> entries = new ArrayList<>();
        Map<String,JSONObject> raw = null;
        for (int i = 0; groups != null && i < groups.length(); i++) {
            JSONObject group = groups.getJSONObject(i);
            JSONArray sets = group.optJSONArray("sets");
            if (sets == null || sets.length() == 0) continue;
            String called = field(group,"movementName");
            if (called.isEmpty()) called = "Movement " + (i + 1);
            int move = moves.size();
            int target = 0, weight = 0, durationGoal = 0;
            for (int j = 0; j < sets.length(); j++) {
                JSONObject set = sets.getJSONObject(j);
                int reps = number(set,"repCount",0);
                int load = perArm(set,bars.containsKey(group.optString("movementId")));
                if (group.optBoolean("offMachine")) {
                    int modified = number(set,"offMachineModifiedRepCount",0);
                    if (modified > 0) reps = modified;
                    load = number(set,"offMachineModifiedWeight",0);
                }
                // Never infer volume by multiplying base weight by repetitions.
                // Both cables, modifiers and assistance can all change that result.
                int volume = number(set,"totalVolume",number(set,"volume",-1));
                if (volume < 0 && sets.length() == 1) volume = number(group,"totalVolume",-1);
                if (volume < 0 && enrich) {
                    if (raw == null) raw = activitySets(id);
                    volume = linkedVolume(raw,group.optString("movementId"),set);
                }
                int goal=number(set,"durationGoal",0);
                entries.add(Entry.history(move,j,load,reps,volume,
                        goal>0?number(set,"duration",-1):-1,goal));
                target = Math.max(target,number(set,"repGoal",reps));
                durationGoal = Math.max(durationGoal,goal);
                if (load > 0 && reps > 0) weight = load;
            }
            moves.add(new Move(called,sets.length(),target,weight,field(group,"movementId"),
                    field(group,"assetId"),durationGoal,0));
        }
        int[] loads = new int[moves.size()];
        for (int i=0; i<loads.length; i++) loads[i] = moves.get(i).suggested;
        Plan plan = new Plan(title,field(row,"workoutId"),field(row,"assetID"),seconds,
                field(row,"targetArea"),"history",moves.toArray(new Move[0]));
        JSONArray estimates=row.optJSONArray("calories");
        int calories=-1;
        if(estimates!=null)for(int i=0;i<estimates.length();i++) {
            JSONObject item=estimates.optJSONObject(i);
            if(item!=null && (estimates.length()==1 || LiftPayload.ours(item.optString("algorithm")))) {
                calories=number(item,"caloriesBurned",-1);
                break;
            }
        }
        return new Record(prefix + id,plan,
                new String[]{name},new int[][]{loads},start,finish,entries,0,false,
                number(row,"totalVolume",0),number(row,"totalWork",-1),number(row,"timeUnderTension",-1),calories);
    }

    private Map<String,JSONObject> activitySets(String id) throws IOException, JSONException {
        Map<String,JSONObject> result = new HashMap<>();
        Object body;
        try {
            body = client.get("/v6/users/" + client.uid + "/workout-activities/" + id);
        } catch (IOException unavailable) {
            return result; // Retain summary fields when raw measurements are unavailable.
        }
        if (!(body instanceof JSONObject)) throw new IOException("Invalid workout activity");
        JSONObject activity = (JSONObject)body;
        requireOwner(activity);
        if (!id.equals(activity.getString("id")) || !completed(activity))
            throw new IOException("Mismatched workout activity");
        JSONArray sets = activity.optJSONArray("workoutSetActivity");
        for (int i=0; sets != null && i<sets.length(); i++) {
            JSONObject set = sets.getJSONObject(i);
            requireOwner(set);
            if (!id.equals(set.optString("workoutActivityID"))
                    || result.put(safeId(set.getString("id")),set) != null)
                throw new IOException("Mismatched workout set");
        }
        return result;
    }

    private static int linkedVolume(Map<String,JSONObject> raw,String move,JSONObject set)
            throws JSONException {
        JSONArray ids = set.optJSONArray("associatedSetActivityIds");
        if (ids == null || ids.length()==0 || move.isEmpty()) return -1;
        double sum = 0;
        Set<String> seen = new HashSet<>();
        for (int i=0; i<ids.length(); i++) {
            String key = ids.getString(i);
            JSONObject measurement = raw.get(key);
            if (measurement == null || !seen.add(key) || !move.equals(measurement.optString("movementId")))
                return -1;
            double n = measurement.optDouble("volume",Double.NaN);
            if (!(n >= 0)) return -1;
            sum += n;
        }
        return sum <= Integer.MAX_VALUE ? (int)Math.round(sum) : -1;
    }
}
