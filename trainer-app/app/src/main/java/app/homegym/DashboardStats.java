package app.homegym;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import app.homegym.Model.Entry;
import app.homegym.Model.Record;

/** Per-profile dashboard aggregates. Use calendar days so DST doesn't move a set into another week. */
final class DashboardStats {
    static String initials(JSONObject dash) {
        return dash==null?"":dash.optString("homeInitials","");
    }

    private static String initial(JSONObject profile,String field) {
        String value=profile.isNull(field)?"":profile.optString(field).trim();
        return value.isEmpty()?"":value.substring(0,value.offsetByCodePoints(0,1)).toUpperCase(Locale.US);
    }

    // Only display labels and aggregates enter the snapshot. Optional fields
    // are never required to view a verified profile or its saved history.
    static void enrich(PiClient client,JSONObject dash) {
        try {
            JSONObject profile=(JSONObject)client.get("/v6/api/users/userinfo");
            if(client.uid.equals(profile.opt("id"))) {
                String initials=initial(profile,"firstName")+initial(profile,"lastName");
                if(!initials.isEmpty())dash.put("homeInitials",initials);
                if(!profile.isNull("goalId")) {
                    JSONArray goals=(JSONArray)client.get("/v6/api/goals");
                    for(int i=0;i<goals.length();i++) {
                        JSONObject goal=goals.optJSONObject(i);
                        if(goal!=null && profile.opt("goalId").equals(goal.opt("id")) && !goal.isNull("name"))
                            dash.put("homeGoal",goal.optString("name"));
                    }
                }
            }
        } catch(java.io.IOException | org.json.JSONException | ClassCastException unavailable) {
            // Use the local picker label on profiles without account metadata.
        }
    }

    static final class Lift {
        final String name;
        String movementId = "";
        final List<Integer> samples = new ArrayList<>();
        int best, previous;
        long bestDay;
        Lift(String name) { this.name = name; }

        void add(int weight, long day) {
            samples.add(weight);
            if (weight > best) {
                previous = best;
                best = weight;
                bestDay = day;
            }
        }
    }

    static long day(Calendar c) {
        long ms = c.getTimeInMillis();
        return (ms + c.getTimeZone().getOffset(ms)) / 86400000L;
    }

    final long today;
    final long monday;
    final Map<Long, Long> daily = new HashMap<>();
    final Map<Long, Record> sessions = new HashMap<>();
    final long[] weeks = new long[26];
    final int[] watts = new int[26];
    int bestCount;
    final List<Lift> recent = new ArrayList<>(), records = new ArrayList<>();
    long total, average;
    int workouts, streak, activeDays;

    DashboardStats(List<Record> history, String name, Calendar calendar, JSONObject dashboard) {
        this(history,name,calendar,dashboard,false);
    }

    DashboardStats(List<Record> history,String name,Calendar calendar,JSONObject dashboard,boolean localResults) {
        this(history,name,calendar,dashboard,localResults,java.util.Collections.<JSONObject>emptyList());
    }

    /** lifted: summaries of workouts the home server had not counted yet when it sent the dashboard, oldest first. */
    DashboardStats(List<Record> history,String name,Calendar calendar,JSONObject dashboard,boolean localResults,List<JSONObject> lifted) {
        today = day(calendar);
        monday = today - (calendar.get(Calendar.DAY_OF_WEEK) + 5) % 7;
        Calendar date = (Calendar) calendar.clone();
        Map<String, Lift> lifts = new LinkedHashMap<>(16, .75f, true);
        Set<Long> activeWeeks = new HashSet<>();
        double[] work = new double[weeks.length], tension = new double[weeks.length];
        // Store returns newest first. Build movement trends in chronological order.
        for (int i = history.size() - 1; i >= 0; --i) {
            Record r = history.get(i);
            int owner = 0;
            while (owner < r.owners.length && !r.owners[owner].equals(name)) owner++;
            if (owner == r.owners.length) continue;
            date.setTimeInMillis(r.startedMs);
            long day = day(date);
            long volume = r.volume(owner);
            workouts++;
            total += volume;
            if (!daily.containsKey(day) && today - day < 30 && day <= today) activeDays++;
            daily.put(day, volume + (daily.containsKey(day) ? daily.get(day) : 0L));
            sessions.put(day, r);
            long week = day - (date.get(Calendar.DAY_OF_WEEK) + 5) % 7;
            activeWeeks.add(week);
            long age = (monday - week) / 7;
            if (age >= 0 && age < weeks.length) {
                weeks[25 - (int)age] += volume;
                work[25 - (int)age] += Math.max(0,r.work);
                tension[25 - (int)age] += Math.max(0,r.tension);
            }
            Map<String, Integer> maximum = new LinkedHashMap<>();
            for (Entry e : r.entries) {
                if (e.owner != owner || e.weight <= 0 || e.reps <= 0 || r.plan.moves[e.move].target==0) continue;
                String key = r.plan.moves[e.move].name;
                if (!maximum.containsKey(key) || maximum.get(key) < e.weight) maximum.put(key, e.weight);
            }
            for (Map.Entry<String, Integer> set : maximum.entrySet()) {
                String key = set.getKey();
                if (!lifts.containsKey(key)) lifts.put(key, new Lift(key));
                lifts.get(key).add(set.getValue(), day);
            }
        }
        for (Lift lift : lifts.values()) {
            recent.add(0, lift);
            if (lift.bestDay <= today && today - lift.bestDay < 60) records.add(0, lift);
        }
        for (int i = 14; i < weeks.length; i++) average += weeks[i];
        average = Math.round(average / 12.0);
        // Weeks in a row up to this or the last one: the home server's rule. Its own answer is not used, because for people who came
        // from the old service it stands still at the day they left (X-Local-Stats-Stale), and would jump with every new workout.
        long lastWeek = activeWeeks.contains(monday) ? monday : monday - 7;
        while (activeWeeks.contains(lastWeek - 7L * streak)) streak++;
        bestCount = records.size();
        if (dashboard != null) applyDashboard(dashboard,localResults);
        // Same rule as the home server: joules of the week over its time under tension.
        if (localResults) for (int i=0;i<weeks.length;i++) if (tension[i]>0) watts[i] = (int)Math.rint(work[i]/tension[i]);
        JSONObject bars = dashboard==null ? null : dashboard.optJSONObject(BarLifts.KEY);
        for (JSONObject one : lifted) add(one,bars);
        if (bars!=null) BarLifts.apply(this,bars,lifted);
    }

    /** Heaviest working set of every movement of a workout the server does not know yet, into its trends and bests. Which lifts are
     *  shown, and bests that are not among the four shown, wait for the server: only it knows all of them. bars: the movements that
     *  are counted from their whole history. */
    private void add(JSONObject summary,JSONObject bars) {
        Map<String,Double> top = new HashMap<>();
        JSONArray groups = summary.optJSONArray("movementSets");
        for (int i=0; groups!=null && i<groups.length(); i++) {
            JSONObject group = groups.optJSONObject(i);
            JSONArray sets = group==null || group.optBoolean("offMachine") ? null : group.optJSONArray("sets");
            for (int k=0; sets!=null && k<sets.length(); k++) {
                JSONObject set = sets.optJSONObject(k);
                double weight = set==null || set.optBoolean("warmUp") || Springs.level(set)>0 ? 0 : set.optDouble("barWeight",set.optDouble("weight",0));     // a bar as on the dial
                String id = group.optString("movementId");
                if (weight>0 && !id.isEmpty() && (bars==null || !bars.has(id)) && (!top.containsKey(id) || top.get(id)<weight)) top.put(id,weight);
            }
        }
        for (Lift lift : recent) {
            Double weight = top.get(lift.movementId);
            if (weight==null) continue;
            lift.samples.add((int)Math.rint(weight));
            if (lift.samples.size()>20) lift.samples.remove(0);
            lift.best = Math.max(lift.best,(int)Math.rint(weight));
        }
        for (Lift lift : records) {
            Double weight = top.get(lift.movementId);
            if (weight!=null) lift.best = Math.max(lift.best,(int)Math.rint(weight));
        }
        byGain(records);
    }
    static void byGain(List<Lift> bests) {
        java.util.Collections.sort(bests,(x,y) -> x.best-x.previous!=y.best-y.previous
                ? Integer.compare(y.best-y.previous,x.best-x.previous) : x.name.compareTo(y.name));
    }

    // The home server groups work by local calendar date. Key the chart by
    // its actual dates so a cached response never shifts to a newer week.
    private void applyDashboard(JSONObject data,boolean localResults) {
        // All completed activities are paged into history. When a manual result
        // is missing on the server, retain the merged totals, days and weekly bins.
        JSONObject summary = data.optJSONObject("summary");
        if (!localResults && summary != null) {
            workouts = summary.optInt("totalWorkouts",workouts);
            total = summary.optLong("totalVolume",total);
            average = summary.optLong("avgWeekVolume12",average);
            activeDays = summary.optInt("activeDays30",activeDays);
        }
        SimpleDateFormat iso = new SimpleDateFormat("yyyy-MM-dd",Locale.US);
        iso.setLenient(false);
        iso.setTimeZone(TimeZone.getTimeZone("UTC"));
        JSONArray trend = data.optJSONArray("trend");
        for (int i=0; trend != null && i<trend.length(); i++) {
            JSONObject row = trend.optJSONObject(i);
            if (row == null) continue;
            long diff = day(iso,row.optString("start")) - monday;
            if (diff > 0 || diff < -175 || diff % 7 != 0) continue;
            int week = weeks.length - 1 + (int)(diff / 7);
            if(!localResults)weeks[week] = row.optLong("volume",weeks[week]);
            watts[week] = Math.max(0,row.optInt("power"));
        }
        JSONArray days = localResults?null:data.optJSONArray("days");
        for (int i=0; days != null && i<days.length(); i++) {
            JSONObject row = days.optJSONObject(i);
            if (row == null) continue;
            long date = day(iso,row.optString("date"));
            if (date < monday - 175 || date > today) continue;
            if (row.optInt("workouts")>0) daily.put(date,row.optLong("volume"));
            else daily.remove(date);
        }

        // Older list records are intentionally sparse. Prefer the backend's
        // full-archive analysis over deriving bests from a few hydrated rows.
        JSONArray lifts = data.optJSONArray("lifts");
        if (lifts != null) {
            recent.clear();
            for (int i=0;i<lifts.length();i++) {
                JSONObject row=lifts.optJSONObject(i);
                if (row==null) continue;
                Lift lift=new Lift(row.optString("name"));
                lift.movementId=row.optString("movementId");
                JSONArray points=row.optJSONArray("series");
                for (int j=0;points!=null && j<points.length();j++)
                    if (points.optInt(j)>0) lift.add(points.optInt(j),0);
                lift.best=Math.max(lift.best,row.optInt("best"));
                if (!lift.samples.isEmpty() && !lift.name.isEmpty()) recent.add(lift);
            }
        }
        JSONObject bests=data.optJSONObject("bests");
        if (bests!=null) {
            records.clear();
            JSONArray items=bests.optJSONArray("items");
            for (int i=0;items!=null && i<items.length();i++) {
                JSONObject row=items.optJSONObject(i);
                if (row==null) continue;
                Lift lift=new Lift(row.optString("name"));
                lift.movementId=row.optString("movementId");
                lift.previous=row.optInt("before");
                lift.best=row.optInt("after");
                if (lift.best>lift.previous && !lift.name.isEmpty()) records.add(lift);
            }
            bestCount=bests.optInt("count",records.size());
        }
    }

    static long day(SimpleDateFormat iso,String value) {
        try {
            Date date=iso.parse(value);
            return date.getTime()/86400000L;
        } catch (java.text.ParseException invalid) {
            return -1;
        }
    }
}
