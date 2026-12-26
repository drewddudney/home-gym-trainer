package app.homegym;

import android.content.Context;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

import app.homegym.Model.Record;

/** Finished workouts in the one form every page reads: the home server's "formatted summary". For a workout from lift.db it is made
 *  here, with the server's own grouping and rounding (native_saved_summary.project), so that the last page, the history and Home
 *  say the same without a connection and after the upload. Extra names the server does not have: "volume" and "barWeight" of a set, "lifters". */
final class LiftHistory {
    /** One person's saved workout on this trainer. */
    static final class Done {
        String activityId,uid,problem;
        long beganWallMs,endedWallMs;
        boolean simulated;
        volatile LiftStore.Status status;              // changes on the disk thread when it was sent
        volatile JSONObject summary;                   // changes only when the server needs more planned sets than he had
        /** Everybody who lifted: {id: activity, uid, name}. */
        JSONArray lifters(){JSONArray a=summary.optJSONArray("lifters");return a==null?new JSONArray():a;}
    }
    /** One stored row. set null = planned, never lifted. */
    static final class Row {
        final JSONObject info,face,set;
        Row(JSONObject info,JSONObject face,JSONObject set){this.info=info;this.face=face;this.set=set;}
    }
    static final double JOULE=4.4482216152605*.0254;           // one lb*in
    private static final int BEATS=360;                        // heart-rate points kept for the curve
    private LiftHistory(){}

    // ---- the summary of one person

    /** What a movement is, kept with its row so that no catalogue is needed later. */
    static JSONObject face(LiftTurn t) throws JSONException {
        boolean on=t.onMachine();
        return new JSONObject().put("name",t.name).put("on",on).put("counts",on && t.rules.counts).put("alt",on && t.rules.alternating)
                .put("bar",on && t.rules.bar);
    }

    /** finish, calories and heart as sent to the server; the last two may be null. rows in the order they were lifted. */
    static JSONObject summary(Workout w,int lifter,JSONObject finish,List<Row> rows,JSONObject calories,JSONObject heart) throws JSONException {
        Map<String,Map<String,List<Row>>> groups=new LinkedHashMap<>();
        double volume=0,work=0;
        for(Row r:rows)if(r.set!=null) {
            JSONObject i=r.info;
            String key=i.getString("movementId")+"/"+i.optInt("blockNumber")+"/"+i.optInt("setGroup");
            Map<String,List<Row>> group=groups.get(key);
            if(group==null)groups.put(key,group=new LinkedHashMap<>());
            List<Row> sides=group.get(i.getString("setId"));
            if(sides==null)group.put(i.getString("setId"),sides=new ArrayList<>());
            sides.add(r);
        }
        JSONArray movements=new JSONArray();
        for(Map<String,List<Row>> group:groups.values()) {
            Row first=group.values().iterator().next().get(0);
            JSONArray sets=new JSONArray();
            double v=0,j=0;
            int reps=0;
            for(List<Row> sides:group.values()) {
                Collections.sort(sides,(a,b)->Integer.compare(a.info.optInt("sideNumber"),b.info.optInt("sideNumber")));
                for(Row r:sides){v+=r.set.getDouble("volume");j+=r.set.getDouble("concentricWork");reps+=r.set.getInt("repCount");}
                sets.put(set(sides));
            }
            volume+=v;work+=j;
            if(LiftPayload.REST.equals(first.info.getString("movementId")) && v==0 && j==0 && reps==0)continue;
            movements.put(new JSONObject().put("movementId",first.info.getString("movementId")).put("movementName",first.face.optString("name","Movement"))
                    .put("totalVolume",round(v)).put("totalWork",round(j*JOULE)).put("blockStart",first.info.optBoolean("blockStart"))
                    .put("blockNumber",first.info.optInt("blockNumber")).put("sets",sets).put("offMachine",!first.face.optBoolean("on"))
                    .put("countReps",first.face.optBoolean("counts")).put("reps",reps).put("avgWeight",reps==0?0:v/reps));
        }
        JSONObject d=w.detail,o=new JSONObject().put("id",w.activityIds[lifter]).put("userId",w.uids[lifter]).put("workoutId",d.getString("id"));
        o.put("name",text(d,"title").isEmpty()?"Workout":text(d,"title")).put("UTCTimestamp",LiftPayload.utc(w.beganWallMs)).put("endTime",finish.getString("endTime"))
                .put("duration",finish.getInt("totalDuration")).put("timeUnderTension",finish.getInt("activeDuration"))
                .put("repGoalPercentage",reached(rows)).put("totalReps",finish.getInt("totalReps")).put("movementSets",movements)
                .put("totalVolume",round(volume)).put("totalWork",round(work*JOULE)).put("targetArea",text(d,"targetArea")).put("level",text(d,"level"))
                .put("workoutType",text(d,"type")).put("assetID",text(d,"assetId")).put("completed",true)
                .put("calories",calories==null?new JSONArray():new JSONArray().put(calories)).put("workoutHeartRate",heart==null?JSONObject.NULL:heart);
        for(String key:new String[]{"programId","programWorkoutId"})if(!text(d,key).isEmpty())o.put(key,text(d,key));
        JSONArray lifters=new JSONArray();
        for(int i=0;i<w.uids.length;i++)lifters.put(new JSONObject().put("id",w.activityIds[i]).put("uid",w.uids[i]).put("name",w.names[i]));
        return o.put("lifters",lifters);
    }

    /** One line of the table: both sides of a set together. */
    private static JSONObject set(List<Row> sides) throws JSONException {
        JSONObject meta=sides.get(0).info;
        double weight=0,chains=0,ecc=0,flex=0,spotted=-1e9,volume=0,work=0,top=0,strongest=0,least=1e9,most=0;
        boolean mixed=false;
        long reps=0,seconds=0,repGoal=0,timeGoal=0,maxima=0;
        JSONObject power=null;
        Set<String> records=new LinkedHashSet<>();
        JSONArray ids=new JSONArray(),cues=new JSONArray();
        String begin="",end="";
        for(Row r:sides) {
            JSONObject s=r.set;
            int goal=r.info.optInt("prescribedReps"),n=sides.size();
            reps+=s.getInt("repCount");seconds+=s.getInt("duration");
            repGoal+=goal>0?goal:r.info.optInt("durationBasedRepGoal");timeGoal+=r.info.optInt("prescribedDuration");
            weight+=s.getDouble("baseWeight")/n;chains+=s.getDouble("chainsWeight")/n;ecc+=s.getDouble("eccentricWeight")/n;flex+=s.getDouble("romWeight")/n;
            spotted=Math.max(spotted,s.getDouble("maxSpottedWeight"));volume+=s.getDouble("volume");work+=s.getDouble("concentricWork");
            all(records,s.optJSONArray("prs"));
            ids.put(r.info.getString("id"));
            JSONArray said=s.optJSONArray("triggeredFeedback"),list=s.optJSONArray("reps");
            for(int i=0;said!=null && i<said.length();i++)cues.put(said.get(i));
            for(int i=0;list!=null && i<list.length();i++) {
                JSONObject rep=list.getJSONObject(i);
                double lb=rep.getDouble("baseWeight");
                least=Math.min(least,lb);most=Math.max(most,lb);mixed|=lb!=s.getDouble("baseWeight");
                top+=rep.getDouble("maxWeight");maxima++;
                if(rep.getDouble("maxConcentricPower")>(power==null?0:power.getDouble("maxConcentricPower")))power=rep;
            }
            String b=s.getString("beginTime"),e=s.getString("endTime");
            if(begin.isEmpty() || b.compareTo(begin)<0)begin=b;
            if(e.compareTo(end)>0)end=e;
            strongest=Math.max(strongest,single(s,r.face.optBoolean("counts") && r.face.optBoolean("alt")));
        }
        JSONObject o=new JSONObject().put("repetition",meta.optInt("repetition")).put("repetitionTotal",meta.optInt("repetitionTotal"))
                .put("repCount",reps).put("repGoal",repGoal).put("duration",seconds).put("durationGoal",timeGoal).put("weight",round(weight))
                .put("chainsWeight",chains).put("eccWeight",ecc).put("flexWeight",flex).put("spottedWeight",spotted)
                .put("spotterMode",sides.get(0).set.getString("spotterMode")).put("weightControlMode",sides.get(0).set.optInt("weightControlMode"))
                .put("prs",new JSONArray(records)).put("associatedSetActivityIds",ids).put("beginTime",begin).put("endTime",end)
                .put("warmUp",meta.optBoolean("warmUp")).put("dropSet",meta.optBoolean("dropSet")).put("totalWork",round(work*JOULE))
                .put("volume",round(volume)).put("triggeredFeedback",cues);
        int level=Math.max(level(sides.get(0)),level(sides.get(sides.size()-1)));
        if(level>0)o.put("resistanceLevel",level);
        if(maxima>0)o.put("avgMaxWeight",round(top/maxima));
        if(sides.get(0).face.optBoolean("bar"))o.put("barWeight",round(weight*2));       // the number on the dial
        if(mixed) {                                         // changed in a break: from and to, as on the dial
            int arms=sides.get(0).face.optBoolean("bar")?2:1;
            o.put("weightRange",new JSONArray().put(round(least*arms)).put(round(most*arms)));
        }
        if(strongest>0)o.put("oneRepMax",round(strongest*(sides.get(0).face.optBoolean("bar")?2:1)));
        if(power!=null && power.getDouble("speedAtMaxConcentricPower")>0 && power.getDouble("weightAtMaxConcentricPower")>0)
            o.put("maxConPower",power.getDouble("maxConcentricPower")).put("velAtMaxConPower",power.getDouble("speedAtMaxConcentricPower"))
                    .put("weightAtMaxConPower",power.getDouble("weightAtMaxConcentricPower"));
        return o;
    }
    private static int level(Row r){return Springs.level(r.set);}
    /** Best single this side stands for, per arm. 0 = no reps or a spring. Same curve as RepCounter and the server, and each weight with
     *  the reps that had at least as much, as Records. */
    private static double single(JSONObject s,boolean alternating) throws JSONException {
        if(Springs.level(s)>0)return 0;
        JSONArray reps=s.optJSONArray("reps");
        Map<Double,JSONObject> last=new LinkedHashMap<>();
        for(int i=0;reps!=null && i<reps.length();i++)last.put(reps.getJSONObject(i).getDouble("baseWeight"),reps.getJSONObject(i));
        if(last.size()<2)return single(s,s.getInt("repCount"),alternating);
        double best=0;
        for(Map.Entry<Double,JSONObject> e:last.entrySet()) {
            int n=0;
            for(int i=0;i<reps.length();i++)if(reps.getJSONObject(i).getDouble("baseWeight")>=e.getKey())n++;
            best=Math.max(best,single(e.getValue(),n,alternating));
        }
        return best;
    }
    private static double single(JSONObject s,int n,boolean alternating) throws JSONException {
        double base=s.getDouble("baseWeight");
        if(base<=0 || n<=0)return 0;
        double more=Math.max(n-2,0)*.35/n,value=Math.max(n-1,0)*.25/n*s.getDouble("eccentricWeight")
                +more*(s.getDouble("chainsWeight")+s.getDouble("romWeight"))+base;
        return value/(Math.exp(((alternating?n/2.:n)-1)*-.048609)*.7+.3);
    }
    /** Rows of the server get the number of the dial, too ("barWeight"). "weight" is whole pounds per arm. "oneRepMax" is for the
     *  whole bar: it gives back the half pound that was rounded away, and tells a row apart whose "weight" is the whole bar already.
     *  Not on the screen thread. */
    static void bars(JSONObject summary,Map<String,Boolean> bars) throws JSONException {
        JSONArray groups=summary.optJSONArray("movementSets");
        for(int i=0;groups!=null && i<groups.length();i++) {
            Boolean alternating=bars.get(groups.getJSONObject(i).optString("movementId"));
            JSONArray sets=alternating==null?null:groups.getJSONObject(i).optJSONArray("sets");
            for(int k=0;sets!=null && k<sets.length();k++) {
                JSONObject s=sets.getJSONObject(k);
                int lb=s.has("barWeight")?0:bar(s,alternating);
                if(lb>0)s.put("barWeight",lb);
            }
        }
    }
    /** 0 = the row does not say. */
    private static int bar(JSONObject s,boolean alternating) {
        int lb=s.optInt("weight"),n=s.optInt("repCount"),best=s.optInt("oneRepMax");
        if(lb<=0 || n<=0 || best<=0)return 0;
        double all=best*RepCounter.curve(alternating?n/2.:n);          // the bar and what the modes added
        if(all<1.5*lb)return lb;
        double added=Math.max(n-1,0)*.25/n*s.optDouble("eccWeight",0)+Math.max(n-2,0)*.35/n*(s.optDouble("chainsWeight",0)+s.optDouble("flexWeight",0));
        return all-2*added<2*lb-.5+1e-6?2*lb-1:2*lb;       // half goes up
    }
    /** Percent of the planned reps and seconds that were done, each planned row with the same weight. */
    static int reached(List<Row> rows) {
        double sum=0;
        int all=0;
        for(Row r:rows) {
            int seconds=r.info.optInt("prescribedDuration"),goal=seconds>0?seconds:r.info.optInt("prescribedReps");
            if(goal<=0 || LiftPayload.REST.equals(r.info.optString("movementId")))continue;
            all++;
            if(r.set!=null)sum+=Math.min(r.set.optInt(seconds>0?"duration":"repCount"),goal)/(double)goal;
        }
        return all==0?0:(int)(100*sum/all+1e-9);
    }
    /** Average, lowest and highest as sent, and a curve thin enough to keep. */
    static JSONObject heart(JSONObject sent,List<long[]> beats,String activity) throws JSONException {
        if(sent==null)return null;
        JSONArray some=new JSONArray();
        int step=Math.max(1,(beats.size()+BEATS-1)/BEATS);
        for(int i=0;i<beats.size();i+=step)
            some.put(new JSONObject().put("timestamp",LiftPayload.utc(beats.get(i)[0])).put("heartRate",beats.get(i)[1]));
        return new JSONObject(sent.toString()).put("workoutActivityId",activity).put("workoutHeartRateValues",some);
    }

    // ---- this trainer's own workouts, for lists

    /** Last known, by activity id. Any thread. */
    private static final Map<String,Done> KNOWN=new ConcurrentHashMap<>();
    /** A workout sent once more got another id. A page that was open keeps the old one. */
    private static final Map<String,String> RENAMED=new ConcurrentHashMap<>();
    static String id(String activityId){String now=RENAMED.get(activityId);return now==null?activityId:now;}
    static void renamed(String old,String now) {
        Done d=KNOWN.remove(old);
        RENAMED.put(old,now);
        if(d!=null){d.activityId=now;KNOWN.put(now,d);}
    }
    static Done known(String activityId){return KNOWN.get(id(activityId));}
    static void learn(Done d){KNOWN.put(d.activityId,d);}
    /** So that a list already open says where a workout is, without asking the home server for everything again. */
    static void now(String activityId,LiftStore.Status status){Done d=known(activityId);if(d!=null)d.status=status;}
    /** One person's workouts from lift.db as rows of the history. Never on the main thread. */
    static List<Record> records(Context c,String uid,String name) {
        open(c);
        List<Record> all=new ArrayList<>();
        for(Done d:LiftStore.done(c,uid,null)) {
            learn(d);
            Record r=record(d,name);
            if(r!=null)all.add(r);
        }
        return all;
    }
    static Record record(Done d,String name) {
        try {return PiHistory.row(d.uid,name,d.summary);}
        catch(Exception damaged){android.util.Log.w("LiftStore","history row",damaged);return null;}
    }
    static String activity(Record r){return r.id.substring(r.id.lastIndexOf(':')+1);}

    // ---- summaries of the home server, kept for reading without it

    private static final int MOST=400;
    private static File folder;
    static synchronized void open(Context c){folder=new File(c.getNoBackupFilesDir(),"summaries");}
    private static final Map<String,Integer> WRITTEN=new ConcurrentHashMap<>();
    /** Only rows that carry their sets. Everything here can be fetched again. */
    static synchronized void keep(JSONObject row) {
        String id=row.optString("id");
        if(folder==null || row.optJSONArray("movementSets")==null || !Model.Roster.identifier(id))return;
        String text=row.toString();
        Integer last=WRITTEN.put(id,text.hashCode());
        File to=new File(folder,id+".gz"),part=new File(folder,id+".part");
        if(last!=null && last==text.hashCode() && to.exists())return;
        if(!folder.isDirectory() && !folder.mkdirs())return;
        try {
            boolean fresh=!to.exists();
            try(FileOutputStream raw=new FileOutputStream(part);GZIPOutputStream out=new GZIPOutputStream(raw)) {
                out.write(text.getBytes(StandardCharsets.UTF_8));
            }
            if(part.renameTo(to) && fresh)trim();
        } catch(IOException full){part.delete();}
    }
    static synchronized JSONObject kept(String activityId,String uid) {
        if(folder==null || !Model.Roster.identifier(activityId))return null;
        try(InputStream in=new GZIPInputStream(new FileInputStream(new File(folder,activityId+".gz")))) {
            ByteArrayOutputStream out=new ByteArrayOutputStream(32768);
            byte[] b=new byte[16384];
            for(int n;(n=in.read(b))>0;)out.write(b,0,n);
            JSONObject o=new JSONObject(new String(out.toByteArray(),StandardCharsets.UTF_8));
            return activityId.equals(o.optString("id")) && uid.equals(o.optString("userId"))?o:null;
        } catch(IOException | JSONException absent){return null;}
    }
    private static void trim() {
        File[] all=folder.listFiles((d,name)->name.endsWith(".gz"));
        if(all==null || all.length<=MOST)return;
        Map<File,Long> age=new LinkedHashMap<>();              // read once: a date that changes while sorting breaks the sort
        for(File f:all)age.put(f,f.lastModified());
        java.util.Arrays.sort(all,(a,b)->Long.compare(age.get(b),age.get(a)));
        for(int i=MOST;i<all.length;i++)all[i].delete();
    }

    // ---- small things

    /** The server's rounding: half goes up. */
    static long round(double v){return (long)Math.floor(v+.5);}
    private static void all(Set<String> to,JSONArray a){for(int i=0;a!=null && i<a.length();i++)to.add(a.optString(i));}
    private static String text(JSONObject o,String key){return o.isNull(key)?"":o.optString(key,"");}
}
