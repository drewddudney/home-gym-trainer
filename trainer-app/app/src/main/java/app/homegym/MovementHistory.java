package app.homegym;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** One transient, owner-scoped movement history. Only recorded values are displayed. */
final class MovementHistory {
    private static final int PAGE=50;
    private static final Pattern STAMP=Pattern.compile(
            "(\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2})(?:\\.(\\d{1,9}))?(Z|[+-]\\d{2}:?\\d{2})");
    private final SimpleDateFormat clock=new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSZ",Locale.US);
    private final String uid,mid;
    private final Set<String> setIds=new HashSet<>(),feedbackIds=new HashSet<>();
    private final Map<String,Cue> byText=new LinkedHashMap<>();
    final List<Cue> cues=new ArrayList<>();
    final List<Workout> workouts=new ArrayList<>();
    final Peak strength,power,volume;
    Lift strengthSet;

    static final class Peak {
        final long when;
        final int value;
        Peak(long when,int value){this.when=when;this.value=value;}
    }
    static final class Lift {
        int weight,reps,goal,seconds,each,level;           // level: of a spring, weight is 0 then
        boolean warmup;
        final List<String> awards=new ArrayList<>();
    }
    static final class Workout {
        long when,volume,work;
        boolean measuredVolume=true,measuredWork=true;
        final List<Lift> sets=new ArrayList<>();
    }
    static final class Cue {
        final String text;
        int count;
        long latest;
        Cue(String text){this.text=text;}
    }

    static MovementHistory read(Household.Member owner,String movement) throws Exception {
        String uid=PiClient.identifier(owner.uid),mid=PiClient.identifier(movement);
        try(HouseholdRoute.Snapshot store=new HouseholdRoute.Snapshot(true);
            PiClient client=new PiClient(owner.profileId,owner.name)) {
            if(!uid.equals(client.uid))throw new IOException("Profile changed");
            String base="/v6/api/users/"+uid+"/";
            JSONObject stats=(JSONObject)client.get(base+"statistics/movements/"+mid);
            store.requireIntact();
            MovementHistory result=new MovementHistory(uid,mid,stats);
            int total=-1;
            for(int offset=0;offset==0 || offset<total;offset+=PAGE) {
                if(Thread.currentThread().isInterrupted())throw new InterruptedException();
                JSONArray page=(JSONArray)client.get(base+"movements/"+mid+"/summaries",PAGE,offset);
                store.requireIntact();
                if(offset==0)total=client.total;
                if(total<0 || total>10000 || total!=client.total || page.length()!=Math.min(PAGE,total-offset))
                    throw new IOException("Movement history changed during load");
                for(int i=0;i<page.length();i++){LiftHistory.bars(page.getJSONObject(i),Recipes.bars());result.add(page.getJSONObject(i));}
            }
            result.finish();
            return result;
        }
    }

    MovementHistory(String uid,String mid,JSONObject stats) throws IOException {
        this.uid=uid;this.mid=mid;
        clock.setLenient(false);
        verify(stats,true);
        strength=peak(stats,"maxOneRepMax");
        power=peak(stats,"maxConcentricPower");
        volume=peak(stats,"maxBlockVolume");
    }
    private void verify(JSONObject row,boolean requireMovement) throws IOException {
        if(row==null || (!row.isNull("userId") && !uid.equals(row.opt("userId")))
                || (!row.isNull("userID") && !uid.equals(row.opt("userID")))
                || ((requireMovement || !row.isNull("movementId")) && !mid.equals(row.opt("movementId"))))
            throw new IOException("Movement history identity changed");
    }
    private long time(String raw) throws IOException {
        Matcher m=STAMP.matcher(raw);
        if(!m.matches())throw new IOException("Invalid movement time");
        String ms=((m.group(2)==null?"":m.group(2))+"000").substring(0,3);
        String zone="Z".equals(m.group(3))?"+0000":m.group(3).replace(":","");
        try{return clock.parse(m.group(1)+"."+ms+zone).getTime();}
        catch(ParseException invalid){throw new IOException("Invalid movement time");}
    }
    private static int number(JSONObject row,String key) {
        Object raw=row.opt(key);
        if(!(raw instanceof Number))return -1;
        double n=((Number)raw).doubleValue();
        return n>=0 && n<=Integer.MAX_VALUE?(int)Math.round(n):-1;
    }
    private Peak peak(JSONObject stats,String key) throws IOException {
        JSONObject p=stats.optJSONObject(key);
        if(p==null)return null;
        verify(p,false);
        int value=number(p,"value");
        // Historical peak power is in pound-force inches per second. The trainer
        // presents the whole-watt portion, after conversion at full precision.
        if(value>0 && "maxConcentricPower".equals(key))
            value=(int)(((Number)p.opt("value")).doubleValue()*0.1129848290276167);
        return value>0?new Peak(time(p.optString("date")),value):null;
    }

    void add(JSONObject workout) throws Exception {
        verify(workout,false);
        Workout w=new Workout();
        JSONArray groups=workout.getJSONArray("movementSets");
        for(int i=0;i<groups.length();i++) {
            JSONObject group=groups.getJSONObject(i);
            verify(group,true);
            // A group's totals already include both sides and all its sets.
            int pounds=number(group,"totalVolume"),joules=number(group,"totalWork");
            if(pounds<0)w.measuredVolume=false;else w.volume+=pounds;
            if(joules<0)w.measuredWork=false;else w.work+=joules;
            JSONArray rows=group.getJSONArray("sets");
            for(int j=0;j<rows.length();j++)
                addSet(w,rows.getJSONObject(j),group.optBoolean("offMachine"));
        }
        if(w.when>0)workouts.add(w);
    }
    private void addSet(Workout w,JSONObject row,boolean offMachine) throws Exception {
        verify(row,false);
        JSONArray ids=row.optJSONArray("associatedSetActivityIds");
        for(int i=0;ids!=null && i<ids.length();i++)
            if(!setIds.add(PiClient.identifier(ids.getString(i))))throw new IOException("Duplicate set");
        JSONObject left=row.optJSONObject("leftSideMovementSet"),right=row.optJSONObject("rightSideMovementSet");
        if(left!=null)verify(left,false);
        if(right!=null)verify(right,false);
        Lift lift=new Lift();
        w.sets.add(lift); // A skipped prescription still occupies its original column.
        if(row.isNull("endTime"))return;
        long end=time(row.getString("endTime"));
        lift.reps=number(row,"repCount");
        lift.weight=number(row,offMachine?"offMachineModifiedWeight":row.has("barWeight")?"barWeight":"weight");
        lift.level=Springs.level(row);
        if(lift.level>0)lift.weight=0;
        if(offMachine && number(row,"offMachineModifiedRepCount")>0)lift.reps=number(row,"offMachineModifiedRepCount");
        lift.goal=number(row,"repGoal");
        lift.seconds=number(row,"duration");
        lift.warmup=row.optBoolean("warmUp");
        if(lift.reps<=0 && lift.seconds<=0){lift.weight=0;return;}
        w.when=Math.max(w.when,end);
        if(left!=null && right!=null && number(left,"repCount")>0
                && number(left,"repCount")==number(right,"repCount")
                && 2*number(left,"repCount")==lift.reps)lift.each=number(left,"repCount");
        if(strength!=null && strength.when==end && strength.value==number(row,"oneRepMax")
                && lift.weight>0 && lift.reps>0)strengthSet=lift;
        badges(lift,row);
        feedback(row,ids);
        // Some archives keep annotations only on the individual sides.
        for(JSONObject side:new JSONObject[]{left,right})if(side!=null) {
            badges(lift,side);
            feedback(side,ids);
        }
    }
    private static void badges(Lift lift,JSONObject row) {
        JSONArray awards=row.optJSONArray("prs");
        for(int i=0;awards!=null && i<awards.length();i++){
            String key=awards.optString(i);
            String name="Strength".equals(key)?"Best strength":"Power".equals(key)?"Best power":
                    "BlockVolume".equals(key)?"Best volume":null;
            if(name!=null && !lift.awards.contains(name))lift.awards.add(name);
        }
    }
    private void feedback(JSONObject row,JSONArray ids) throws Exception {
        JSONArray items=row.optJSONArray("triggeredFeedback");
        for(int i=0;items!=null && i<items.length();i++) {
            JSONObject item=items.getJSONObject(i);
            verify(item,true);
            if(!uid.equals(item.opt("userId")))continue;
            boolean linked=false;
            for(int j=0;ids!=null && j<ids.length();j++)
                if(ids.getString(j).equals(item.opt("setActivityId")))linked=true;
            if(!linked || !(item.opt("feedback") instanceof String))continue;
            String label=item.getString("feedback").trim();
            if(label.isEmpty() || !feedbackIds.add(PiClient.identifier(item.getString("id"))))continue;
            Cue cue=byText.get(label);
            if(cue==null){cue=new Cue(label);byText.put(label,cue);}
            cue.count++;
            cue.latest=Math.max(cue.latest,time(item.getString("triggeredAt")));
        }
    }
    void finish() {
        cues.addAll(byText.values());
        Collections.sort(cues,(u,v)->Long.compare(v.latest,u.latest));
        setIds.clear();feedbackIds.clear();byText.clear();
    }
}
