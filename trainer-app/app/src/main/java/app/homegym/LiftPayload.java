package app.homegym;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TimeZone;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The bodies for /local/homegym/v3. Pure functions.
 *  The ledger refuses impossible numbers for good reasons, so every value is brought into its range here:
 *  one odd reading must not keep a whole workout out of the history. */
final class LiftPayload {
    static final String SOURCE="homegym-powered",REST="00000000-0000-0000-0000-000000000005",
            FREE_LIFT=FreeLift.WORKOUT,CALORIES="HomeGym";
    static boolean ours(String algorithm){return CALORIES.equalsIgnoreCase(algorithm);}
    private static final Set<String> FREE=new HashSet<>(Arrays.asList(FREE_LIFT,"00000000-0000-0000-0000-000000000006"));
    private static final Set<String> TYPES=new HashSet<>(Arrays.asList("Linear","DailyLift","PT","Custom"));
    private static final Set<String> RECORDS=new HashSet<>(Arrays.asList("Strength","Power","BlockVolume"));
    private static final Set<String> ARMS=new HashSet<>(Arrays.asList("Grounded","ExtendedMoving","ExtendedNotMoving"));
    static final int MOST_REPS=256,SAMPLES=4000,MOST_CUES=64;
    private static final int LONGEST=7200,TOTAL=604800;
    private LiftPayload(){}

    // ---- the plan

    /** Free Lift plans while lifting: it starts empty and names each set before it is sent. */
    static boolean free(JSONObject detail){return FREE.contains(detail.optString("id"));}

    /** One lifter's rows in recipe order, both sides of a one-sided movement, and one for each recipe row he does not play
     *  or plays with another movement: the server looks for an equal recipe. done = the sets before he joined, not his. */
    static List<JSONObject> plan(Workout w,int lifter,List<LiftTurn> turns,Collection<String> done) throws JSONException {
        JSONArray sets=w.detail.optJSONArray("sets");
        List<JSONObject> rows=new ArrayList<>();
        for(int i=0;sets!=null && i<sets.length();i++) {
            JSONObject recipe=sets.getJSONObject(i);
            String set=recipe.getString("id");
            int before=rows.size();
            for(LiftTurn t:turns)if(set.equals(t.setId) && row(t,lifter)!=null && !swapped(t))rows.add(info(w,lifter,recipe,row(t,lifter),t));
            if(rows.size()==before && !done.contains(set))rows.add(info(w,lifter,recipe,unplayed(w,lifter,set),null));
        }
        return rows;
    }
    static boolean swapped(LiftTurn t){return !t.movementId.equals(t.recipe.optString("movementId"));}
    static String unplayed(Workout w,int lifter,String set){return name(w.activityIds[lifter]+"/"+set);}
    static String row(LiftTurn t,int lifter){return lifter<t.rows.length?t.rows[lifter]:null;}

    /** One planned row. turn null = a recipe row nobody plays. The server looks for an equal recipe, so the row has every field
     *  the server reads in one, and with the values of the recipe. */
    static JSONObject info(Workout w,int lifter,JSONObject recipe,String row,LiftTurn t) throws JSONException {
        if(t!=null && t.played!=null)recipe=t.played;      // reps and modes as they are with the other movement
        int seconds=recipe.optInt("prescribedDuration"),reps=recipe.optInt("prescribedReps"),goal=recipe.optInt("durationBasedRepGoal");
        JSONObject o=new JSONObject().put("id",row).put("workoutActivityId",w.activityIds[lifter]).put("workoutId",w.detail.getString("id"))
                .put("setId",recipe.getString("id")).put("movementId",t==null?recipe.getString("movementId"):t.movementId)
                .put("movementSide","Both").put("focus",text(recipe,"focus"))
                .put("durationBasedRepGoal",limit(goal>0?goal:Math.round(seconds/3.5),0,1000))
                .put("weightPercentage",limit(recipe.optInt("weightPercentage",100),0,200))
                .put("calibration",false).put("practice",false).put("progressive",recipe.optBoolean("progressive"));
        for(String key:new String[]{"blockNumber","repetition","repetitionTotal","round"})o.put(key,limit(recipe.optInt(key),0,1000));
        for(String key:new String[]{"sortOrder","setGroup"})o.put(key,limit(recipe.optInt(key),0,100000));
        for(String key:new String[]{"blockStart","burnout","spotter","dropSet","eccentric","chains","flex","skipSetup","skipDemo",
                "finalSet","warmUp"})o.put(key,recipe.optBoolean(key));
        same(recipe,o);
        if(reps>0)o.put("prescribedReps",limit(reps,1,1000));
        if(seconds>0)o.put("prescribedDuration",limit(seconds,1,LONGEST));
        if(t!=null && t.side>=0)o.put("sideNumber",t.side);
        String first=t!=null && t.originalMovementId!=null && !t.originalMovementId.isEmpty()?t.originalMovementId:text(recipe,"originalMovementId");
        if(id(first))o.put("originalMovementId",first);
        if(id(text(recipe,"blockId")))o.put("blockId",text(recipe,"blockId"));
        return o;
    }

    /** Fields most recipes do not have. Also "" is a value. autoReplacementReason: the server exchanged this movement itself. */
    private static boolean same(JSONObject recipe,JSONObject row) throws JSONException {
        boolean more=false;
        for(String key:new String[]{"description","autoReplacementReason","progressiveType","modelId","prescribedResistanceLevel"}) {
            if(recipe.isNull(key) || row.has(key))continue;
            row.put(key,"prescribedResistanceLevel".equals(key)?(Object)limit(recipe.optInt(key),0,1000):text(recipe,key));
            more=true;
        }
        return more;
    }
    /** What a row says about its set once it is lifted: a set at recovery weight was one of 80 %, or its weight would count as
     *  the full one the next time. The start keeps the plan's number, the server knows the recipe by it. */
    static JSONObject lifted(JSONObject info,LiftTurn t) throws JSONException {
        return t.light?new JSONObject(info.toString()).put("weightPercentage",limit(t.percent,0,200)):info;
    }

    /** deviceId is added when it is sent. partner = the other activity or null.
     *  The home server knows a free lift only as the workout of one person: two people save two, each under an own session. */
    static JSONObject start(Workout w,int lifter,Collection<JSONObject> rows,String with) throws JSONException {
        JSONObject d=w.detail,card=new JSONObject();
        boolean own=free(d);
        String partner=own?null:with,session=own && lifter>0?w.activityIds[lifter]:w.sessionId;
        String type=TYPES.contains(text(d,"type"))?text(d,"type"):"Custom",play=text(d,"playbackType");
        if(play.isEmpty())play="Custom".equals(type) || "DailyLift".equals(type)?"MiniDemo":"FullScreenDemo";
        card.put("recordingSource",SOURCE).put("isGuidedWorkout",false).put("isActiveRecovery",false)
                .put("workoutTitle",text(d,"title")).put("style",text(d,"style"));
        for(String key:new String[]{"tags","goalIds","groupIds","trainingTypeIds"})card.put(key,strings(d.optJSONArray(key)));
        for(String key:new String[]{"assetId","coachId","level","targetArea"})if(!text(d,key).isEmpty())card.put(key,text(d,key));
        JSONObject o=new JSONObject().put("id",w.activityIds[lifter]).put("userId",w.uids[lifter]).put("workoutSessionId",session)
                .put("workoutId",d.getString("id")).put("workoutType",type).put("workoutPlaybackType",play)
                .put("beginTime",utc(w.beganWallMs)).put("partnerActivityIds",partner==null?new JSONArray():new JSONArray().put(partner))
                .put("hasAppleWatch",false).put("recoveryWeight",false).put("isDemo",false).put("resistanceProfileVersion","")
                .put("mcbServiceVersion","").put("workoutSetActivity",new JSONArray(rows)).put("contentCard",card);
        if(partner!=null)o.put("partnerActivityId",partner);
        // Only the day this person's own program is at moves it on; the partner does an ordinary workout.
        JSONObject days=d.optJSONObject(Recipes.DAYS),place=days==null?null:days.optJSONObject(w.uids[lifter]);
        if(place!=null && id(text(place,"programId")) && id(text(place,"programEnrollmentId")))
            for(String key:new String[]{"programId","programEnrollmentId","programWorkoutId"})if(id(text(place,key)))o.put(key,text(place,key));
        return o;
    }

    /** The recipe as the server gave it. It refuses one with anything of ours in it. */
    static JSONObject recipe(Workout w) throws JSONException {
        if(!w.detail.has(Recipes.DAYS))return w.detail;
        JSONObject o=new JSONObject(w.detail.toString());
        o.remove(Recipes.DAYS);
        return o;
    }

    // What the start of a workout becomes when the server does not take it, from the most to the least it says. Each is false
    // when the start is like that already.

    /** With the fields an older version of this app left out. */
    static boolean mended(JSONObject start,Workout w) throws JSONException {
        JSONArray sets=w.detail.optJSONArray("sets"),his=start.getJSONArray("workoutSetActivity");
        boolean more=false;
        for(int i=0;sets!=null && i<sets.length();i++)for(int k=0;k<his.length();k++) {
            JSONObject recipe=sets.getJSONObject(i),row=his.getJSONObject(k);
            if(!recipe.getString("id").equals(row.getString("setId")))continue;
            more|=same(recipe,row);
            if(recipe.optBoolean("progressive") && !row.optBoolean("progressive")){row.put("progressive",true);more=true;}
        }
        return more;
    }
    /** As an ordinary workout: his program is at another day by now. */
    static boolean ordinary(JSONObject start) {
        boolean was=false;
        for(String key:new String[]{"programId","programEnrollmentId","programWorkoutId"})was|=start.remove(key)!=null;
        return was;
    }
    /** Without the partner. */
    static boolean alone(JSONObject start,Workout w) throws JSONException {
        if(start.remove("partnerActivityId")==null)return false;
        whole(start,w).put("partnerActivityIds",new JSONArray()).put("workoutSessionId",start.getString("id"));
        return true;
    }
    /** With the partner after all. done = the sets before he joined, when the server knows that he did; else null. */
    static boolean together(JSONObject start,Workout w,Collection<String> done) throws JSONException {
        if(w.activityIds.length<2 || Guest.among(w.uids) || loose(start) || start.has("partnerActivityId"))return false;
        String other=w.activityIds[1-Arrays.asList(w.activityIds).indexOf(start.getString("id"))];
        (done==null?whole(start,w):late(start,w,done)).put("partnerActivityId",other).put("partnerActivityIds",new JSONArray().put(other))
                .put("workoutSessionId",w.sessionId);
        return true;
    }
    /** Without a plan: a free lift under the plan's name, which plans nothing before it is lifted (see LiftStore.next). This is always
     *  taken, so a workout that was lifted never stays behind, whatever became of its plan. */
    static boolean loosened(JSONObject start) throws JSONException {
        if(loose(start))return false;
        ordinary(start);
        start.remove("partnerActivityId");
        start.put("workoutId",FREE_LIFT).put("workoutType","Custom").put("workoutPlaybackType","MiniDemo").put("partnerActivityIds",new JSONArray())
                .put("workoutSessionId",start.getString("id")).put("workoutSetActivity",new JSONArray());
        return true;
    }
    static boolean loose(JSONObject start){return FREE.contains(start.optString("workoutId"));}
    /** The row of a set in a free lift. Without the number of the side: the server takes none of them until the other side is there,
     *  and nobody has to lift that one. Both keep the same setId. */
    static JSONObject freed(JSONObject info) throws JSONException {info.remove("sideNumber");return info.put("workoutId",FREE_LIFT);}

    /** With the sets before he joined, as if he had been there and skipped them. */
    static JSONObject whole(JSONObject start,Workout w) throws JSONException {
        JSONArray sets=w.detail.getJSONArray("sets"),his=start.getJSONArray("workoutSetActivity"),all=new JSONArray();
        int lifter=Arrays.asList(w.activityIds).indexOf(start.getString("id"));
        for(int i=0;i<sets.length();i++) {
            String set=sets.getJSONObject(i).getString("id");
            int before=all.length();
            for(int k=0;k<his.length();k++)if(set.equals(his.getJSONObject(k).getString("setId")))all.put(his.getJSONObject(k));
            if(all.length()==before)all.put(info(w,lifter,sets.getJSONObject(i),unplayed(w,lifter,set),null));
        }
        return start.put("workoutSetActivity",all);
    }
    /** Without them: the timeline the server gave him begins where he joined. */
    private static JSONObject late(JSONObject start,Workout w,Collection<String> done) throws JSONException {
        JSONArray his=whole(start,w).getJSONArray("workoutSetActivity"),rest=new JSONArray();
        int lifter=Arrays.asList(w.activityIds).indexOf(start.getString("id"));
        for(int k=0;k<his.length();k++) {
            JSONObject row=his.getJSONObject(k);
            if(!done.contains(row.getString("setId")) || !row.getString("id").equals(unplayed(w,lifter,row.getString("setId"))))rest.put(row);
        }
        return start.put("workoutSetActivity",rest);
    }

    // ---- a measured set

    /** Every part of the turn joined. spotter = the mode of the other side when it is stored already, else -1:
     *  the summary shows both sides as one row and needs one mode. */
    static JSONObject set(LiftTurn t,String row,long beganWallMs,int spotter,List<String> prs) throws JSONException {
        SetResult head=t.parts.get(0),tail=t.parts.get(t.parts.size()-1);
        List<RepResult> all=new ArrayList<>();
        long active=0;
        double range=0,timed=0,done=0;
        for(SetResult p:t.parts) {
            active+=Math.max(p.activeMs,0);
            if(p.reps!=null)all.addAll(p.reps);
            if(p.range>0)range=p.range;
            if(p.spec!=null && p.spec.isSpring()){timed+=LiftJson.finite(p.volume);done+=LiftJson.finite(p.work);}
        }
        if(all.size()>MOST_REPS)all=all.subList(0,MOST_REPS);
        LoadSpec spec=tail.spec==null?LoadSpec.NEUTRAL:tail.spec;
        long begin=Math.max(head.beginWallMs,beganWallMs),end=begin+1,prior=begin;
        JSONArray reps=new JSONArray();
        double volume=0,work=0,weight=0,way=0,spotted=0;
        JSONObject last=null;
        for(RepResult r:all) {
            // The wall clock may be set in the middle of a set. Order counts more than the exact moment.
            long from=Math.max(prior,r.beginWallMs),to=Math.max(from+1,r.endWallMs);
            last=rep(r,row,reps.length()+1,from,to,spec.isSpring());
            reps.put(last);
            prior=from;end=Math.max(end,to);
            volume+=last.getDouble("volume");work+=last.getDouble("concentricWork");
            weight+=last.getDouble("avgWeight")*last.getDouble("totalDistanceTraveled");way+=last.getDouble("totalDistanceTraveled");
            spotted=Math.min(spotted,last.getDouble("maxSpottedWeight"));
        }
        end=Math.max(end,tail.endWallMs);
        long seconds=limit(Math.min(t.onMachine()?active/1000:Math.round(active/1000.),(end-begin)/1000+1),0,LONGEST);
        if(spec.isSpring()) {          // by its time, not by its reps
            volume=last==null?0:num(timed,0,Springs.MOST/10.*seconds);work=last==null?0:num(done,0,volume*200);
        }
        double base=last==null?spec.base/10.:last.getDouble("baseWeight"),chains=of(last,"chainsWeight"),
                ecc=of(last,"eccentricWeight"),flex=of(last,"romWeight");
        SetResult score=new SetResult();
        RepCounter.score(all,score);
        Modes m=t.modes==null?new Modes(0,0,0,0,LoadSpec.SPOT_OFF):t.modes;
        JSONArray records=new JSONArray();
        if(last!=null && prs!=null)for(String p:new HashSet<>(prs))if(RECORDS.contains(p))records.put(p);
        return new JSONObject().put("id",row).put("beginTime",utc(begin)).put("endTime",utc(end))
                .put("beginTimeMcb",board(head.beginMs)).put("endTimeMcb",board(Math.max(tail.endMs,head.beginMs)))
                .put("duration",seconds).put("repCount",reps.length())
                .put("baseWeight",base).put("avgWeight",way>0?num(weight/way,0,200):of(last,"avgWeight"))
                .put("chainsWeight",chains).put("chainsWeightFrac",chains>0?num(m.chains,0,1):0)
                .put("eccentricWeight",ecc).put("eccentricWeightFrac",ecc>0?num(m.ecc,0,1):0)
                .put("romWeight",flex).put("romWeightFrac",flex>0?num(m.flex,0,1):0).put("romWeightMode",flex>0?spec.romMode:0)
                .put("maxSpottedWeight",spotted).put("spotterMode",mode(spotter<0?spec.spotter:spotter))
                .put("weightControlMode",spec.isSpring()?Springs.MODE:10).put("isoModeSpeed",0).put("progressiveMaxWeight",0).put("cvRepCount",0)
                .put("offMachineModifiedWeight",0).put("offMachineModifiedRepCount",0).put("resistanceLevel",spec.level)
                .put("suggestedResistanceLevel",spec.isSpring()?limit(Math.round(t.suggested),0,Springs.HIGHEST):0)
                .put("rememberedWeight",-1).put("suggestedWeight",t.suggested>0 && !spec.isSpring()?num(t.suggested*100/Math.max(1,t.percent),0,200):-1)   // before the percent of the plan, as 13,000 recorded sets have it
                .put("rom",last==null?0:num(range,0,200)).put("volume",num(volume,0,60000)).put("concentricWork",num(work,0,1000000))
                .put("strugglingScore",share(score.struggling)).put("inconsistencyScore",share(score.inconsistent))
                .put("romStrugglingScore",share(score.rangeStruggling)).put("romInconsistencyScore",share(score.rangeInconsistent))
                .put("durationStrugglingScore",share(score.timeStruggling)).put("durationInconsistencyScore",share(score.timeInconsistent))
                .put("maxVelStrugglingScore",share(score.speedStruggling)).put("maxVelInconsistencyScore",share(score.speedInconsistent))
                .put("prs",records).put("triggeredFeedback",new JSONArray()).put("reps",reps);
    }

    /** A coaching cue as the server stores it. Null = it says nothing. number = how many this set had before. */
    static JSONObject cue(JSONObject c,String row,String movement,String uid,int number,long at) throws JSONException {
        String said=text(c,"feedback").trim(),own=text(c,"id"),when=text(c,"triggeredAt");
        if(said.isEmpty())return null;
        JSONObject o=new JSONObject().put("id",id(own)?own:name(row+"/cue/"+(text(c,"triggerId").isEmpty()?""+number:text(c,"triggerId")+"/"+c.optInt("repNumber"))))
                .put("setActivityId",row).put("movementId",movement).put("userId",uid).put("feedback",said).put("triggeredAt",when.isEmpty()?utc(at):when);
        for(String key:new String[]{"triggerId","version","category","expression","expressionEvaluated","sectionName"})if(!text(c,key).isEmpty())o.put(key,text(c,key));
        if(c.has("repNumber"))o.put("repNumber",limit(c.optInt("repNumber"),0,MOST_REPS));
        if(c.has("priority"))o.put("priority",limit(c.optInt("priority"),-1000,1000));
        if(c.has("shownInSetSummary"))o.put("shownInSetSummary",c.optBoolean("shownInSetSummary"));
        return o;
    }

    private static JSONObject rep(RepResult r,String row,int number,long from,long to,boolean spring) throws JSONException {
        // A spring is 5 lb and nothing else, whatever the board counts as what: the rest of its pull is in avgWeight and maxWeight.
        double base=spring?LoadSpec.MIN/10.:num(Math.round(LiftJson.finite(r.base)*2)/2.,0,100),chains=spring?0:num(r.chains,0,100),ecc=spring?0:num(r.ecc,0,100),
                flex=spring?0:num(r.flex,0,100),spotted=spring?0:num(r.spotted,-100,0);
        // Power is the product of the two numbers of its moment. The server checks that.
        double speed=num(r.speedAtMaxPower,0,400),weight=num(r.weightAtMaxPower,0,200),power=num(r.maxPower,0,40000);
        if(Math.abs(power-speed*weight)>Math.max(.4,.009*power))power=num(speed*weight,0,40000);
        if(speed*weight>40000)speed=num(40000/weight,0,400);
        double volume=num(r.volume,Math.max(base+spotted-.5,0),spring?2*Springs.MOST/10.:Math.min(2*(base+chains+flex+ecc/2)+.5,1000));
        return new JSONObject().put("id",name(row+"/"+number)).put("workoutSetActivityId",row).put("repNum",number).put("validRep",true)
                .put("beginTime",utc(from)).put("endTime",utc(to)).put("beginTimeMcb",board(r.beginMs)).put("endTimeMcb",board(r.endMs))
                .put("baseWeight",base).put("chainsWeight",chains).put("eccentricWeight",ecc).put("romWeight",flex)
                .put("maxSpottedWeight",spotted).put("avgWeight",num(r.averageWeight,0,200)).put("maxWeight",num(r.maxWeight,0,200))
                .put("isoModeSpeed",0).put("avgSpeed",num(r.averageSpeed,0,400)).put("maxConSpeed",num(r.maxUp,0,400))
                .put("maxEccSpeed",num(r.maxDown,-400,0)).put("meanConSpeed",num(r.meanUp,0,400)).put("meanEccSpeed",num(r.meanDown,-400,0))
                .put("meanMcbConSpeed",num(r.boardMeanUp,0,400)).put("maxConcentricPower",power).put("speedAtMaxConcentricPower",speed)
                .put("weightAtMaxConcentricPower",weight).put("maxPowerTimeMCB",board(r.maxPowerMs)).put("concentricWork",num(r.work,0,40000))
                .put("minPos",num(r.low,-10,200)).put("maxPos",num(r.high,-10,200)).put("maxRom",num(r.range,0,200))
                .put("maxROMTimeMCB",board(r.maxRangeMs)).put("totalDistanceTraveled",num(r.distance,0,1500))
                .put("conBeginPosition",num(r.upFrom,-10,200)).put("conEndPosition",num(r.upTo,-10,200))
                .put("eccBeginPosition",num(r.downFrom,-10,200)).put("eccEndPosition",num(r.downTo,-10,200))
                .put("conBeginTimeMcb",board(r.upFromMs)).put("conEndTimeMcb",board(r.upToMs))
                .put("eccBeginTimeMcb",board(r.downFromMs)).put("eccEndTimeMcb",board(r.downToMs))
                .put("minPosRelativeToBaselineNormalized",num(r.lowInRange,-100,100))
                .put("maxPosRelativeToBaselineNormalized",num(r.highInRange,-100,100))
                .put("leftArmUsage",ARMS.contains(r.leftArm)?r.leftArm:"Grounded").put("rightArmUsage",ARMS.contains(r.rightArm)?r.rightArm:"Grounded")
                .put("volume",volume);
    }

    static String mode(int spotter) {
        return spotter==LoadSpec.BURNOUT?"BURNOUT":spotter==LoadSpec.SPOTTER?"SPOTTER":spotter==LoadSpec.DROP?"DROPSET":"OFF";
    }
    static int spotter(String mode) {
        return "BURNOUT".equals(mode)?LoadSpec.BURNOUT:"SPOTTER".equals(mode)?LoadSpec.SPOTTER:"DROPSET".equals(mode)?LoadSpec.DROP:LoadSpec.SPOT_OFF;
    }

    // ---- the end

    /** infos and sets: the measured rows, same order. ranMs = time without pauses. */
    static JSONObject finish(long beganWallMs,long endWallMs,long ranMs,String reason,List<JSONObject> infos,List<JSONObject> sets)
            throws JSONException {
        Set<String> movements=new HashSet<>();
        long reps=0,active=0;
        for(int i=0;i<sets.size();i++) {
            String movement=infos.get(i).getString("movementId");
            movements.add(movement);
            reps+=sets.get(i).getInt("repCount");
            if(!REST.equals(movement))active+=sets.get(i).getInt("duration");
        }
        if(reason==null && sets.isEmpty())reason="NoCompletedSets";
        long span=Math.max(endWallMs-beganWallMs,0)/1000,total=limit(Math.min(Math.max(ranMs/1000,active),span),0,TOTAL);
        JSONObject o=new JSONObject().put("endTime",utc(Math.max(endWallMs,beganWallMs))).put("discarded",reason!=null)
                .put("totalDuration",total).put("activeDuration",limit(active,0,TOTAL)).put("restDuration",limit(total-active,0,TOTAL))
                .put("totalMovements",movements.size()).put("totalSets",sets.size()).put("totalReps",limit(reps,0,TOTAL));
        return reason==null?o:o.put("discardReason",reason);
    }

    /** Only a number the watch measured. Null = send nothing. */
    static JSONObject calories(double kcal) throws JSONException {
        return !(kcal>0) || kcal>5000?null:new JSONObject().put("algorithm",CALORIES).put("caloriesBurned",num(kcal,0,5000));
    }
    static JSONObject heart(long count,long sum,int low,int high) throws JSONException {
        return new JSONObject().put("avgHeartRate",sum/count).put("minHeartRate",low).put("maxHeartRate",high)
                .put("caloriesBurned",0).put("heartRateSource","AppleWatch");
    }
    static JSONObject beat(long wallMs,int bpm) throws JSONException {
        return new JSONObject().put("timestamp",utc(wallMs)).put("heartRate",bpm).put("sensorContact","ok");
    }

    // ---- small things

    static String utc(long millis) {
        SimpleDateFormat format=new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",Locale.US);
        format.setTimeZone(TimeZone.getTimeZone("UTC"));
        return format.format(new Date(millis));
    }
    private static final Pattern TIME=Pattern.compile("(?<!\\\\)\"\\d{4}-\\d\\d-\\d\\dT\\d\\d:\\d\\d:\\d\\d\\.\\d{3}Z\"");
    /** Every time in this text earlier by ms: the trainer's clock was ahead. */
    static String moved(String json,long ms) {
        if(ms==0)return json;
        SimpleDateFormat format=new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",Locale.US);
        format.setTimeZone(TimeZone.getTimeZone("UTC"));
        Matcher m=TIME.matcher(json);
        StringBuffer out=new StringBuffer(json.length());
        while(m.find())try {m.appendReplacement(out,'"'+format.format(new Date(format.parse(m.group().substring(1,25)).getTime()-ms))+'"');}
        catch(ParseException impossible){throw new IllegalStateException(impossible);}
        return m.appendTail(out).toString();
    }
    /** The same row gets the same id each time it is built, so a set sent again is a newer version and not a second one. */
    static String name(String of){return UUID.nameUUIDFromBytes(of.getBytes(StandardCharsets.UTF_8)).toString();}
    private static double num(double v,double low,double high) {
        return Math.min(Math.max(Math.round(LiftJson.finite(v)*1000)/1000.,low),high)+0.;     // +0: no "-0" in the text
    }
    private static double share(double v){return v<0 || Double.isNaN(v)?-1:num(v,0,1);}
    private static double of(JSONObject rep,String key) throws JSONException {return rep==null?0:rep.getDouble(key);}
    private static long limit(long v,long low,long high){return Math.min(Math.max(v,low),high);}
    private static long board(long ms){return limit(ms,0,9007199254740991L);}
    private static boolean id(String v){return v.matches("[A-Za-z0-9_-]{1,128}");}
    private static String text(JSONObject o,String key){return o.isNull(key)?"":o.optString(key,"");}
    private static JSONArray strings(JSONArray a) {
        JSONArray out=new JSONArray();
        for(int i=0;a!=null && i<a.length() && out.length()<256;i++)if(a.opt(i) instanceof String)out.put(a.opt(i));
        return out;
    }
}
