package app.homegym;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.UUID;

import app.homegym.Model.Entry;
import app.homegym.Model.Move;
import app.homegym.Model.Record;

/** Replays one closed, explicitly recorded manual workout. Store owns acknowledgment.
 * Every request uses the original activity, set and clock values, including on lost replies. */
final class RecordingSync {
    static final class Conflict extends IOException {
        final boolean owner;
        Conflict(boolean owner){super(owner?"Profile changed":"Plan changed");this.owner=owner;}
    }

    static void upload(Record r) throws Exception {
        int count=participants(r);
        require(HouseholdRoute.scoped());
        if(!HouseholdRoute.authoritative())throw new HouseholdRoute.Unavailable();
        PiClient[] clients=new PiClient[r.owners.length];
        try {
            // Authenticate the original roster even if only the first lifter performed a set.
            for(int i=0;i<clients.length;i++) {
                clients[i]=PiClient.forRecording(r.profileIds[i],r.ownerUids[i]);
                require(r.ownerUids[i].equals(clients[i].uid));
            }
            Activity[] activities=new Activity[count];
            JSONObject[] prior=new JSONObject[count];
            boolean needsWrite=false,needsSource=false,needsCreate=false;
            for(int i=0;i<count;i++) {
                JSONObject saved=prior[i]=clients[i].priorActivity(r.activityIds[i]);
                if(saved==null)needsCreate=true;
                if(saved!=null)activities[i]=Activity.resume(r,i,count,clients[i].device,saved,
                        i==0?null:activities[0]);
                if(activities[i]==null)needsSource=true;
                if(activities[i]==null || !activities[i].completed)needsWrite=true;
            }
            JSONObject source=needsSource?PiPlans.checkedSource(clients[0],r.plan):null;
            for(int i=0;i<count;i++)if(activities[i]==null) {
                // A missing owner must still be created from a verified live
                // recipe. Old partial solo uploads may also need this fallback.
                activities[i]=new Activity(r,i,count,source,clients[i].device);
                if(prior[i]!=null)activities[i].verify(prior[i],false,false);
            }
            if(count==2)activities[0].verifyPair(activities[1]);
            if(needsWrite) {
                // Generating a new tandem timeline for an existing pair can be
                // interpreted as joining a different in-progress workout.
                if(needsCreate) {
                    JSONObject timeline=clients[0].timeline(source,count==2?clients[1].uid:null);
                    verifyTimeline(timeline,source,r.ownerUids,count);
                    // Establish every owner's immutable prescription before the
                    // first measurement, so a lost PUT never requires a new plan.
                    for(int i=0;i<count;i++)if(prior[i]==null)
                        prior[i]=activities[i].create(clients[i]);
                }
                for(int i=0;i<count;i++)if(!activities[i].completed)
                    activities[i].saveMissing(clients[i],prior[i]);
                // The backend has separate owner transactions. Never close either activity
                // until both owners' measurements are durably visible.
                for(int i=0;i<count;i++)activities[i].verify(clients[i].readActivity(activities[i].id),true,false);
                for(int i=0;i<count;i++)if(!activities[i].completed)
                    clients[i].finishActivity(activities[i].id,activities[i].done);
            }
            for(int i=0;i<count;i++) {
                Activity a=activities[i];
                a.verify(clients[i].readActivity(a.id),true,true);
                a.verifySummary(clients[i].readSummary(a.id));
            }
        } finally {
            for(PiClient c:clients)if(c!=null)c.close();
        }
        if(!HouseholdRoute.authoritative())throw new HouseholdRoute.Unavailable();
    }

    static int participants(Record r) throws IOException {
        require(r!=null && r.recording && !r.verified && r.complete() && !r.entries.isEmpty()
                && !r.paused && r.plan.recipeDigest.matches("[a-f0-9]{64}"));
        Session.validateIdentity(r);
        for(Entry e:r.entries) {
            Move m=r.plan.moves[e.move];
            require(m.sets==1 && e.peakW==-1 && e.peakRomIn==-1 && e.finishedMs>e.startedMs
                    && e.activeMs>0 && (m.unweighted?e.weight==0:e.weight>=1&&e.weight<=100)
                    && e.volume==(m.target==0?0:e.weight*e.reps));
        }
        return Math.min(r.entries.size(),r.owners.length);
    }

    // Total and partner rest must use the same whole-second measurements as each owner's rows.
    static long duration(Record r) {
        long total=r.restMs/1000;
        for(Entry e:r.entries)total+=r.plan.moves[e.move].target==0?e.reps:Math.max(1L,e.activeMs/1000);
        return total;
    }

    private static JSONArray participantsOf(Record r,int count) throws Exception {
        JSONArray roster=new JSONArray();
        for(int i=0;i<count;i++) {
            JSONArray ids=new JSONArray();
            for(Entry entry:r.entries)if(entry.owner==i)ids.put(entry.id);
            roster.put(new JSONObject().put("userId",r.ownerUids[i]).put("activityId",r.activityIds[i])
                    .put("setActivityIds",ids));
        }
        return roster;
    }

    private static void verifyParticipants(JSONObject expected,JSONObject actual) throws Exception {
        JSONArray a=expected.getJSONArray("recordingParticipants"), b=actual.getJSONArray("recordingParticipants");
        require(a.length()==b.length());
        for(int i=0;i<a.length();i++) {
            JSONObject x=a.getJSONObject(i),y=b.getJSONObject(i);
            same(x,y,"userId","activityId");
            JSONArray left=x.getJSONArray("setActivityIds"),right=y.getJSONArray("setActivityIds");
            require(left.length()==right.length());
            for(int k=0;k<left.length();k++)require(left.getString(k).equals(right.get(k)));
        }
    }

    private static void require(boolean ok) throws IOException {
        if(!ok)throw new IOException("Recording identity or measurements differ");
    }

    private static void verifyTimeline(JSONObject timeline,JSONObject source,String[] uids,int count)
            throws Exception {
        require(source.getString("id").equals(timeline.opt("workoutId")));
        PiClient.identifier(timeline.getString("id"));
        Set<String> participants=new HashSet<>();
        Map<String,String> prescription=new LinkedHashMap<>();
        JSONArray sets=source.getJSONArray("sets");
        for(int i=0;i<sets.length();i++) {
            JSONObject row=sets.getJSONObject(i);
            prescription.put(row.getString("id"),row.getString("movementId"));
        }
        Set<String> seen=new HashSet<>();
        JSONArray sections=timeline.getJSONArray("sections");
        for(int i=0;i<sections.length();i++) {
            JSONObject s=sections.getJSONObject(i);
            if("TandemUser".equals(s.opt("name")))participants.add(s.getString("title"));
            if(!"WorkoutSet".equals(s.opt("name")))continue;
            JSONObject row=s.getJSONObject("workoutSet");
            String id=row.getString("id");
            require(row.getString("movementId").equals(prescription.get(id)));
            seen.add(id);
        }
        require(seen.equals(prescription.keySet()));
        require(count==1?participants.isEmpty():participants.size()==2 &&
                participants.contains(uids[0]) && participants.contains(uids[1]));
    }

    static final class Activity {
        final String id,uid;
        final JSONObject start,done;
        final Map<String,JSONObject> sets=new LinkedHashMap<>();
        final Map<String,JSONObject> infos=new LinkedHashMap<>();
        final Map<String,Move> combined=new LinkedHashMap<>();
        private final ArrayList<String> sourceIds=new ArrayList<>();
        final int volume;
        boolean completed;

        private Activity(Record r,int owner,int count,String kind,String device) throws Exception {
            id=r.activityIds[owner];
            uid=r.ownerUids[owner];
            JSONArray partners=new JSONArray();
            if(count==2)partners.put(r.activityIds[1-owner]);
            require(kind.matches("Custom|Linear|PT|DailyLift"));
            start=new JSONObject().put("id",id).put("userId",uid).put("deviceId",device)
                    .put("workoutSessionId",r.id).put("workoutId",r.plan.id).put("workoutType",kind)
                    .put("beginTime",utc(r.startedMs)).put("partnerActivityIds",partners)
                    .put("hasAppleWatch",false).put("isDemo",false).put("recoveryWeight",false)
                    .put("resistanceProfileVersion","")
                    .put("contentCard",new JSONObject().put("isGuidedWorkout",false)
                            .put("recordingSource","homegym-manual").put("recordingSessionId",r.id)
                            .put("recordingRestSeconds",r.restMs/1000)
                            .put("recordingParticipants",participantsOf(r,count))
                            .put("recipeDigest",r.plan.recipeDigest));
            Set<String> movements=new HashSet<>();
            int reps=0,seconds=0;
            for(Entry e:r.entries)if(e.owner==owner) {
                Move move=r.plan.moves[e.move];
                boolean timed=move.target==0;
                int actual=timed?0:e.reps;
                int duration=timed?e.reps:seconds(e.activeMs);
                sets.put(e.id,measurement(e,actual,duration));
                if(move.perSide)combined.put(e.id,move);
                require(seconds<=Integer.MAX_VALUE-duration);
                seconds+=duration;
                reps+=actual;
                movements.add(move.movementId);
            }
            require(!sets.isEmpty());
            volume=r.volume(owner);
            long elapsed=duration(r);
            require(elapsed<=Integer.MAX_VALUE && elapsed>=seconds);
            int total=(int)elapsed;
            done=new JSONObject().put("endTime",utc(r.finishedMs)).put("discarded",false)
                    .put("totalDuration",total).put("activeDuration",seconds)
                    .put("restDuration",total-seconds).put("totalMovements",movements.size())
                    .put("totalSets",sets.size()).put("totalReps",reps);
        }

        Activity(Record r,int owner,int count,JSONObject source,String device) throws Exception {
            this(r,owner,count,source.getString("type"),device);
            String kind=start.getString("workoutType");
            String playback=source.isNull("playbackType")?
                    ("Custom".equals(kind)||"DailyLift".equals(kind)?"MiniDemo":"FullScreenDemo"):
                    source.getString("playbackType");
            JSONArray prescriptions=new JSONArray();
            start.put("workoutPlaybackType",playback).put("workoutSetActivity",prescriptions);
            int move=0;
            JSONArray rows=source.getJSONArray("sets");
            for(int i=0;i<rows.length();i++) {
                JSONObject row=rows.getJSONObject(i);
                String setId=row.getString("id"),movement=row.getString("movementId");
                Entry e=null;
                if(!PiPlans.REST.equals(movement)) {
                    require(move<r.plan.moves.length && movement.equals(r.plan.moves[move].movementId));
                    int index=move*r.owners.length+owner;
                    if(index<r.entries.size())e=r.entries.get(index);
                    move++;
                }
                // Rest and unperformed rows are required for recipe binding, never for measurements.
                String key=e!=null?e.id:UUID.nameUUIDFromBytes((id+"/"+setId)
                        .getBytes(StandardCharsets.UTF_8)).toString();
                JSONObject info=new JSONObject(row.toString()).put("id",key)
                        .put("setId",setId).put("workoutActivityId",id);
                for(String field:new String[]{"blockNumber","repetition","repetitionTotal"})
                    if(!info.has(field))info.put(field,0);
                for(String field:new String[]{"blockStart","warmUp","dropSet"})
                    if(!info.has(field))info.put(field,false);
                require(infos.put(key,info)==null);
                prescriptions.put(info);
            }
            require(move==r.plan.moves.length);
            bindMapping();
            // The server only returns measured rows on readback. Keep the ordered
            // source IDs covered by setMappingDigest for a partial PUT retry.
            JSONObject card=start.getJSONObject("contentCard");
            card.put("sourceSetIds",new JSONArray(sourceIds));
            // Do not make a previously accepted large prescription exceed
            // the native activity limit. It retains the exact-source fallback.
            if(start.toString().getBytes(StandardCharsets.UTF_8).length>2*1024*1024)
                card.remove("sourceSetIds");
        }

        // Recover an existing activity only. The returned object's start DTO
        // cannot create another activity. Always recheck the digest the server checked
        // against this owner's local set IDs, movement order and original plan.
        static Activity resume(Record r,int owner,int count,String device,JSONObject raw,Activity first)
                throws Exception {
            int expected=0;
            for(Entry e:r.entries)if(e.owner==owner)expected++;
            boolean finished=Boolean.TRUE.equals(raw.opt("completed"));
            int measured=raw.getJSONArray("workoutSetActivity").length();
            if(finished || measured==expected)return bound(r,owner,count,device,raw,finished);
            require(measured<expected);
            JSONObject card=raw.getJSONObject("contentCard");
            JSONArray ids=card.optJSONArray("sourceSetIds");
            if(ids==null) {
                require(!card.has("sourceSetIds"));
                // Old clients sent the first owner's sets before starting the
                // partner. Only source row IDs are shared, never measurements.
                if(first==null)return null;
                require(owner==1 && count==2 && r.activityIds[0].equals(first.id)
                        && first.sourceIds.size()>=expected);
            } else require(ids.length()==expected);
            Activity a=new Activity(r,owner,count,raw.getString("workoutType"),device);
            int index=0;
            for(Entry e:r.entries)if(e.owner==owner) {
                Object source=ids==null?first.sourceIds.get(index):ids.get(index);
                require(source instanceof String);
                a.infos.put(e.id,new JSONObject().put("setId",source).put("workoutId",r.plan.id)
                        .put("movementId",r.plan.moves[e.move].movementId));
                index++;
            }
            a.bindMapping();
            a.verify(raw,false,false);
            return a;
        }

        void verifyPair(Activity partner) throws Exception {
            same(start,partner.start,"workoutId","workoutType","deviceId","beginTime");
            int n=partner.sourceIds.size();
            require(n<=sourceIds.size() && sourceIds.size()-n<=1
                    && sourceIds.subList(0,n).equals(partner.sourceIds));
        }

        // A lost completion reply must remain recoverable after the workout is edited
        // or removed from the library. This read-only path never rebuilds a prescription.
        static Activity receipt(Record r,int owner,int count,String device,JSONObject raw) throws Exception {
            return bound(r,owner,count,device,raw,true);
        }
        static Activity bound(Record r,int owner,int count,String device,JSONObject raw,boolean terminal) throws Exception {
            Activity a=new Activity(r,owner,count,raw.getString("workoutType"),device);
            JSONArray rows=raw.getJSONArray("workoutSetActivity");
            require(rows.length()==a.sets.size());
            for(int i=0;i<rows.length();i++) {
                JSONObject row=rows.getJSONObject(i);
                require(a.infos.put(row.getString("id"),row)==null);
            }
            for(Entry e:r.entries)if(e.owner==owner) {
                JSONObject row=a.infos.get(e.id);
                require(row!=null && r.plan.id.equals(row.opt("workoutId"))
                        && r.plan.moves[e.move].movementId.equals(row.opt("movementId")));
            }
            a.bindMapping();
            a.verify(raw,true,terminal);
            return a;
        }

        private void bindMapping() throws Exception {
            MessageDigest digest=MessageDigest.getInstance("SHA-256");
            digest.update(start.getString("workoutType").getBytes(StandardCharsets.UTF_8));
            Set<String> unique=new HashSet<>();
            for(String id:sets.keySet()) {
                JSONObject info=infos.get(id);
                String sourceId=PiClient.identifier(info.getString("setId"));
                require(unique.add(sourceId));
                sourceIds.add(sourceId);
                String pair="/"+id+"/"+sourceId+"/"+PiClient.identifier(info.getString("movementId"));
                digest.update(pair.getBytes(StandardCharsets.UTF_8));
            }
            StringBuilder hex=new StringBuilder(64);
            for(byte b:digest.digest())hex.append(Integer.toHexString((b&255)+256).substring(1));
            start.getJSONObject("contentCard").put("setMappingDigest",hex.toString());
        }

        JSONObject create(PiClient client) throws Exception {
            require(start.has("workoutSetActivity"));
            boolean conflict=false;
            try {client.createActivity(start);}
            catch(PiClient.HttpError failure) {
                if(failure.status!=409)throw failure;
                // A retry after completion returns 409. Require the exact finished recording.
                conflict=true;
            }
            JSONObject saved=client.readActivity(id);
            verify(saved,false,conflict);
            return saved;
        }

        void saveMissing(PiClient client,JSONObject prior) throws Exception {
            Set<String> present=verify(prior,false,false);
            for(Map.Entry<String,JSONObject> row:sets.entrySet())
                if(!present.contains(row.getKey()))client.saveSet(id,row.getValue());
        }

        Set<String> verify(JSONObject raw,boolean all,boolean finished) throws Exception {
            same(start,raw,"id","userId","workoutId","workoutType","deviceId","beginTime");
            require(raw.isNull("deletedAt") && raw.opt("completed") instanceof Boolean);
            same(start.getJSONObject("contentCard"),raw.getJSONObject("contentCard"),
                    "recordingSource","isGuidedWorkout","recordingSessionId","recipeDigest","setMappingDigest",
                    "recordingRestSeconds");
            JSONObject card=raw.getJSONObject("contentCard");
            verifyParticipants(start.getJSONObject("contentCard"),card);
            if(card.has("sourceSetIds")) {
                JSONArray ids=card.optJSONArray("sourceSetIds");
                require(ids!=null && ids.length()==sourceIds.size());
                for(int i=0;i<ids.length();i++)require(sourceIds.get(i).equals(ids.get(i)));
            }
            JSONArray expected=start.getJSONArray("partnerActivityIds"),other=raw.getJSONArray("partnerActivityIds");
            require(other.length()==expected.length() && (other.length()==0 || expected.get(0).equals(other.get(0))));
            boolean complete=raw.getBoolean("completed");
            require(!finished || complete);
            if(complete)same(done,raw,"endTime","totalDuration","activeDuration","restDuration",
                    "totalMovements","totalSets","totalReps");
            Set<String> seen=new HashSet<>();
            Iterator<String> ordered=sets.keySet().iterator();
            JSONArray actual=raw.getJSONArray("workoutSetActivity");
            for(int i=0;i<actual.length();i++) {
                JSONObject row=actual.getJSONObject(i);
                String key=row.getString("id");
                require(ordered.hasNext() && key.equals(ordered.next()) && seen.add(key) && uid.equals(row.opt("userId"))
                        && id.equals(row.opt("workoutActivityID")));
                same(infos.get(key),row,"setId","movementId","workoutId");
                same(sets.get(key),row,"id","repCount","baseWeight","duration","volume","beginTime","endTime",
                        "weightControlMode","concentricWork","spotterMode","chainsWeight","eccentricWeight",
                        "maxSpottedWeight","resistanceLevel");
            }
            require(!(all||complete) || seen.size()==sets.size());
            completed=complete;
            return seen;
        }

        void verifySummary(JSONObject summary) throws Exception {
            same(start,summary,"id","userId","workoutType");
            same(done,summary,"totalReps","endTime");
            require(Boolean.TRUE.equals(summary.opt("completed")) && number(summary,"totalVolume")==volume
                    && number(summary,"duration")==done.getInt("totalDuration"));
            if(combined.isEmpty())return;
            Set<String> confirmed=new HashSet<>();
            JSONArray groups=summary.getJSONArray("movementSets");
            for(int i=0;i<groups.length();i++) {
                JSONObject group=groups.getJSONObject(i);
                JSONArray rows=group.getJSONArray("sets");
                for(int j=0;j<rows.length();j++) {
                    JSONObject row=rows.getJSONObject(j);
                    JSONArray ids=row.getJSONArray("associatedSetActivityIds");
                    for(int k=0;k<ids.length();k++) {
                        String key=ids.getString(k);
                        Move step=combined.get(key);
                        if(step==null)continue;
                        // One independently measured aggregate. Never infer the second
                        // side from a missing entry or accept a single-side denominator.
                        require(ids.length()==1 && confirmed.add(key)
                                && step.movementId.equals(group.opt("movementId")));
                        JSONObject logged=sets.get(key);
                        require(number(row,"repCount")==logged.getInt("repCount"));
                        if(step.target>0)require(number(row,"repGoal")==step.repGoal());
                        else require(number(row,"durationGoal")==step.timedGoal()
                                && number(row,"duration")==logged.getInt("duration"));
                    }
                }
            }
            require(confirmed.equals(combined.keySet()));
        }
    }

    private static int seconds(long ms) throws IOException {
        require(ms>=0 && ms/1000<=Integer.MAX_VALUE);
        // A positive interval shorter than one second still represents a performed set.
        return ms==0?0:(int)Math.max(1,ms/1000);
    }

    private static String utc(long millis) {
        SimpleDateFormat format=new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",Locale.US);
        format.setTimeZone(TimeZone.getTimeZone("UTC"));
        return format.format(new Date(millis));
    }

    // The summary projection requires numeric fields for disabled modes and an array for
    // sensor samples. Manual records supply no samples, PRs, work or resistance telemetry.
    private static JSONObject measurement(Entry e,int reps,int duration) throws Exception {
        JSONObject row=new JSONObject().put("id",e.id).put("baseWeight",e.weight)
                .put("beginTime",utc(e.startedMs)).put("endTime",utc(e.finishedMs))
                .put("duration",duration).put("repCount",reps).put("volume",e.volume)
                .put("spotterMode","OFF").put("reps",new JSONArray())
                .put("prs",new JSONArray()).put("triggeredFeedback",new JSONArray());
        for(String field:new String[]{"cvRepCount","concentricWork","chainsWeight","eccentricWeight",
                "maxSpottedWeight","romWeight","weightControlMode","offMachineModifiedWeight",
                "offMachineModifiedRepCount","resistanceLevel"})row.put(field,0);
        return row;
    }

    private static double number(JSONObject row,String key) throws Exception {
        Object value=row.get(key);
        require(value instanceof Number);
        return ((Number)value).doubleValue();
    }

    private static void same(JSONObject expected,JSONObject actual,String... fields) throws Exception {
        for(String field:fields) {
            Object value=expected.get(field);
            require(value instanceof Number?number(actual,field)==((Number)value).doubleValue():
                    value.equals(actual.get(field)));
        }
    }
}
