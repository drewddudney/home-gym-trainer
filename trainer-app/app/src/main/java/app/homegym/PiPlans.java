package app.homegym;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashSet;
import java.util.TreeSet;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import app.homegym.Model.Move;
import app.homegym.Model.Plan;

/** Read one authenticated owner's native catalogue. Never shares a response across owners. */
final class PiPlans {
    static final String REST = "00000000-0000-0000-0000-000000000005";
    private static final int MAX_DETAILS = 192;
    private final PiClient client;
    private final Map<String,JSONObject> movements = new HashMap<>();
    private final JSONObject display=new JSONObject();
    private final Map<String,Plan> plans = new LinkedHashMap<>();
    private final Map<String,JSONObject> requested = new HashMap<>();

    private PiPlans(PiClient client) { this.client = client; }

    static List<Plan> read(PiClient client,JSONObject dashboard) throws IOException {
        return new PiPlans(client).load(dashboard);
    }

    private List<Plan> load(JSONObject dashboard) throws IOException {
        if (!Model.Roster.identifier(client.uid)) throw new IOException("Missing native profile");
        String user = "/v6/api/users/" + client.uid;
        readMovements();
        return loadPlans(dashboard,user);
    }

    private void readMovements() throws IOException {
        JSONArray catalog = array(client.get("/v6/api/movements"));
        for (int i=0; i<catalog.length(); i++) {
            JSONObject m = catalog.optJSONObject(i);
            String id = key(m,"id");
            if (!id.isEmpty() && movements.put(id,m)!=null)
                throw new IOException("Duplicate movement identity");
        }
        // A fresh server has an empty catalogue. Invalid or partial rows must still fail.
        if (movements.size()!=catalog.length()) throw new IOException("Incomplete movement catalog");
        Recipes.putMovements(catalog);
        CueBook.learn(client,movements.keySet());
    }

    // A different owner means this answer cannot replace the saved shelves. Skipping just
    // that row would make the current person's workout disappear until the next refresh.
    private boolean own(JSONObject row) throws IOException {
        if(row==null || row.isNull("userId"))return false;
        if(client==null)return false;                       // public program preview
        if(!client.uid.equals(key(row,"userId")))throw new IOException("Workout owner changed");
        return true;
    }

    private List<Plan> loadPlans(JSONObject dashboard,String user) throws IOException {
        // This collection already replaces the captured daily workout with today's assignment.
        JSONArray daily = array(optional(user + "/user-workouts?types=DailyLift"));
        for (int i=0; i<daily.length(); i++) {
            JSONObject w = daily.optJSONObject(i);
            if (own(w) &&
                    ("DailyLift".equals(text(w,"type")) || "Custom".equals(text(w,"type"))))
                include(key(w,"id"),"daily",w,null);
        }
        // First: its row carries the enrollment, whatever other shelf shows the same workout.
        program(optional(user + "/program-subscriptions/current"));
        try {
            if(daily.length()>0) dashboard.put("dailyLevel",text(daily.optJSONObject(0),"level"));
            calendar(dashboard);
        } catch(org.json.JSONException | IOException unavailable) {
            // A missing calendar must not hide a saved daily lift or the catalogue.
        }

        JSONArray groups = array(client.get("/v6/api/explore/custom-workouts"));
        Map<String,JSONObject> owned = new LinkedHashMap<>(), published = new LinkedHashMap<>();
        for (int i=0; i<groups.length(); i++) {
            JSONObject group = groups.optJSONObject(i);
            JSONArray tiles = group==null ? null : group.optJSONArray("tiles");
            if (tiles==null) continue;
            for (int j=0; j<tiles.length(); j++) {
                JSONObject tile = tiles.optJSONObject(j);
                String id = key(tile,"workoutId");
                if (id.isEmpty()) continue;
                String type = text(tile,"type");
                if ("CUSTOM_WORKOUT".equals(type)) owned.put(id,tile);
                else if ("WORKOUT".equals(type)) published.put(id,tile);
            }
        }
        includeTiles(owned,"custom");
        JSONArray saved = array(optional(user + "/favorites"));
        JSONObject savedIds=new JSONObject();
        for (int i=0; i<saved.length(); i++) {
            JSONObject row = saved.optJSONObject(i);
            if (!"workout".equals(text(row,"type")) || !own(row)) continue;
            String id = key(row,"contentId");
            include(id,"saved",null,published.get(id));
            if(!id.isEmpty())try {savedIds.put(id,true);}
            catch(org.json.JSONException invalid){throw new IOException("Invalid saved workout",invalid);}
        }
        includeTiles(published,"class");
        // The service owns row order, completion flags, labels and training types.
        // Keep this small projection with the profile's other display metadata.
        try {
            dashboard.put("savedIds",savedIds);
            dashboard.put("workoutDisplay",display);
            dashboard.put("movementPicker",PracticeMoves.catalogue(movements));
            JSONArray types=array(optional("/v6/api/training-types"));
            Map<String,String> names=new HashMap<>();
            JSONArray labels=new JSONArray();
            for(int i=0;i<types.length() && i<48;i++) {
                JSONObject type=types.optJSONObject(i);
                String name=text(type,"name"), id=key(type,"id");
                if(name.isEmpty()||id.isEmpty())continue;
                names.put(id,name);labels.put(name);
            }
            dashboard.put("trainingLabels",labels);
            dashboard.put("customRows",project(groups,names));
            dashboard.put("exploreRows",project(array(optional("/v6/api/explore/workouts")),names));
        } catch(org.json.JSONException invalid) {throw new IOException("Invalid library metadata",invalid);}
        return new ArrayList<>(plans.values());
    }

    /** Same first occurrence, priority, owner and detail budget as single reads. Keep only
     *  one small response at a time. Older servers never advertise the grouped route. */
    private void includeTiles(Map<String,JSONObject> tiles,String kind) throws IOException {
        List<String> batch=new ArrayList<>(8);
        for(String id:tiles.keySet()) {
            if(plans.containsKey(id))continue;
            batch.add(id);
            if(batch.size()==8){includeBatch(batch,tiles,kind);batch.clear();}
        }
        if(!batch.isEmpty())includeBatch(batch,tiles,kind);
    }

    private void includeBatch(List<String> batch,Map<String,JSONObject> tiles,String kind) throws IOException {
        prefetch(batch);
        for(String id:batch)include(id,kind,null,tiles.get(id));
    }

    private void prefetch(List<String> batch) throws IOException {
        if(client.groupedWorkouts && requested.size()<MAX_DETAILS) {
            List<String> need=new ArrayList<>(8);
            StringBuilder path=new StringBuilder("/v6/api/homegym-workouts?ids=");
            for(String id:batch) {
                if(requested.containsKey(id))continue;
                if(!need.isEmpty())path.append(',');
                path.append(id);
                need.add(id);
                if(requested.size()+need.size()==MAX_DETAILS)break;
            }
            if(need.size()>1)try {
                JSONArray details=array(client.get(path.toString()));
                checkDetails(need,details);
                for(int i=0;i<need.size();i++)requested.put(need.get(i),details.optJSONObject(i));
            } catch(PiClient.HttpError error) {
                // A response over the server's memory cap is read individually.
                if(error.status==404 || error.status==501)client.groupedWorkouts=false;
                else if(error.status!=413)throw error;
            }
        }
    }

    static void checkDetails(List<String> ids,JSONArray details) throws IOException {
        if(details.length()!=ids.size())throw new IOException("Incomplete workout list");
        for(int i=0;i<ids.size();i++)if(!details.isNull(i) && !ids.get(i).equals(key(details.optJSONObject(i),"id")))
            throw new IOException("Workout list identity changed");
    }

    private JSONArray project(JSONArray groups,Map<String,String> types) throws IOException,org.json.JSONException {
        JSONArray rows=new JSONArray();
        for(int i=0;i<groups.length() && i<32;i++) {
            JSONObject group=groups.optJSONObject(i);
            JSONArray tiles=group==null?null:group.optJSONArray("tiles");
            if(tiles==null)continue;
            JSONArray cards=new JSONArray();
            for(int j=0;j<tiles.length() && j<192;j++) {
                JSONObject t=tiles.optJSONObject(j);
                String id=key(t,"workoutId");
                if(id.isEmpty())continue;
                if(!plans.containsKey(id) && "WORKOUT".equals(text(t,"type"))) {
                    if(client.groupedWorkouts && !requested.containsKey(id) && requested.size()<MAX_DETAILS) {
                        List<String> look=new ArrayList<>(8);
                        for(int k=j;k<tiles.length() && k<192 && look.size()<8;k++) {
                            JSONObject tile=tiles.optJSONObject(k);
                            String next=key(tile,"workoutId");
                            if(!next.isEmpty() && !plans.containsKey(next) && !requested.containsKey(next)
                                    && "WORKOUT".equals(text(tile,"type")) && !look.contains(next))look.add(next);
                        }
                        prefetch(look);
                    }
                    include(id,"class",null,t);
                }
                if(!plans.containsKey(id))continue;
                JSONArray chips=t.optJSONArray("chips"), ids=t.optJSONArray("trainingTypeIds");
                String label=chips==null?"":text(chips.optJSONObject(0),"label");
                JSONArray tags=new JSONArray();
                if(ids!=null)for(int k=0;k<ids.length();k++) {
                    String tag=types.get(ids.optString(k));
                    if(tag!=null)tags.put(tag);
                }
                cards.put(new JSONObject().put("id",id).put("chip",label).put("tags",tags)
                        .put("level",text(t,"level")).put("completed",t.optBoolean("completed",false))
                        .put("last",text(t,"lastCompletedAt")));
            }
            if(cards.length()>0)rows.put(new JSONObject().put("title",text(group,"title")).put("cards",cards));
        }
        return rows;
    }

    /** Only a missing local capture or an unsupported route is optional. */
    private Object optional(String path) throws IOException {
        try {
            Object response = client.get(path);
            return response == JSONObject.NULL ? null : response;
        }
        catch (PiClient.HttpError e) {
            if (e.status==404 || e.status==501 || e.status==204) return null;
            throw e;
        }
    }

    // Keep the calendar projection separate from workout recipes. A label
    // alone cannot authorize starting a class or changing its set order.
    private void calendar(JSONObject dashboard) throws IOException,org.json.JSONException {
        Object response=optional("/v6/users/"+client.uid+"/calendar/home?includeDailyLift=true");
        if(!(response instanceof JSONObject))return;
        calendar(dashboard,((JSONObject)response).optJSONArray("dailySchedules"),plans.keySet(),this::calendarWorkout);
    }

    private void calendarWorkout(String id,String type,JSONObject t,JSONObject meta) throws IOException {
        if(type.equals("PROGRAM_WORKOUT")) {
            String pid=key(meta,"programWorkoutId");
            if(pid.isEmpty() || key(meta,"programId").isEmpty())return;
            Object raw=optional("/v6/api/program-workouts/"+pid+"/workout");
            if(!(raw instanceof JSONObject))return;
            JSONObject detail=(JSONObject)raw;
            if(!pid.equals(key(detail,"programWorkoutId")) ||
                    !key(meta,"programId").equals(key(detail,"programId")))return;
            include(id,"program",detail,t);
        } else include(id,type.equals("CUSTOM_WORKOUT")?"custom":"class",null,t);
    }

    interface Lookup {void fetch(String id,String type,JSONObject tile,JSONObject meta) throws IOException;}
    // Only fetch a missing workout when it can fill one of today's two cards.
    static void calendar(JSONObject dashboard,JSONArray days,java.util.Set<String> known,Lookup lookup) throws IOException,org.json.JSONException {
        if(days==null || days.length()>32)return;
        JSONObject dates=new JSONObject();
        int remaining=12;
        for(int i=0;i<days.length();i++) {
            JSONObject day=days.optJSONObject(i);
            String date=text(day,"date");
            if(!date.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}"))continue;
            JSONArray tiles=day.optJSONArray("tiles");
            if(tiles==null)continue;
            JSONArray cards=new JSONArray();
            for(int j=0;j<tiles.length() && cards.length()<2;j++) {
                JSONObject t=tiles.optJSONObject(j);
                String id=key(t,"workoutId"),type=text(t,"type");
                if(id.isEmpty() || t.optBoolean("completed"))continue;
                boolean program=type.equals("PROGRAM_WORKOUT");
                if(!program && !type.equals("WORKOUT") && !type.equals("CUSTOM_WORKOUT") && !type.equals("DAILY_LIFT_WORKOUT"))continue;
                JSONObject meta=t.optJSONObject("programWorkoutsData");
                if(!known.contains(id)) {
                    if(remaining<=0)continue;
                    remaining--;
                    lookup.fetch(id,type,t,meta);
                }
                if(!known.contains(id))continue;
                JSONArray chips=t.optJSONArray("chips");
                JSONObject card=new JSONObject().put("id",id).put("title",text(t,"title"))
                        .put("level",text(t,"level")).put("program",text(meta,"programName"))
                        .put("chip",chips==null?"":text(chips.optJSONObject(0),"label"));
                cards.put(card);
            }
            dates.put(date,cards);
        }
        dashboard.put("homeCalendar",dates);
    }

    /** After a program was started or left: the day it is at and the calendar are read, the other plans stay as they are. */
    static List<Plan> followed(PiClient client,Plan[] before,JSONObject dashboard) throws IOException {
        PiPlans p=new PiPlans(client);
        p.movements.putAll(Recipes.movements());
        if(p.movements.isEmpty())p.readMovements();
        for(Plan x:before)if("daily".equals(x.kind))p.plans.put(x.id,x);
        p.program(p.optional("/v6/api/users/"+client.uid+"/program-subscriptions/current"));
        for(Plan x:before)if(!"program".equals(x.kind) && !p.plans.containsKey(x.id))p.plans.put(x.id,x);
        dashboard.remove("homeCalendar");
        try {
            p.calendar(dashboard);
            JSONObject old=dashboard.optJSONObject("workoutDisplay"),all=old==null?new JSONObject():ProgramDesk.copy(old);
            for(java.util.Iterator<String> k=p.display.keys();k.hasNext();){String id=k.next();all.put(id,p.display.get(id));}
            dashboard.put("workoutDisplay",all);
        } catch(org.json.JSONException invalid){throw new IOException("Invalid calendar",invalid);}
        return new ArrayList<>(p.plans.values());
    }
    /** One workout of a program to look at. Its place in the program is not remembered with it. */
    static Plan day(JSONObject detail,JSONObject display) throws IOException,org.json.JSONException {
        PiPlans p=new PiPlans(null);
        p.movements.putAll(Recipes.movements());
        String id=key(detail,"id");
        p.include(id,"program",detail,null);
        if(p.display.has(id))display.put(id,p.display.get(id));
        return p.plans.get(id);
    }

    /** The day this person's program is at. Only this one is remembered with the enrollment: saving it moves the program on. */
    private void program(Object value) throws IOException {
        if (!(value instanceof JSONObject)) return;
        JSONObject sub = (JSONObject)value;
        if (!own(sub) || !"STARTED".equals(text(sub,"status"))) return;
        String program = key(sub,"programId"), id = key(sub,"nextWorkoutId");
        String scheduled = key(sub,"nextProgramWorkoutId");
        if (program.isEmpty() || id.isEmpty() || scheduled.isEmpty()) return;
        Object raw = optional("/v6/api/program-workouts/" + scheduled + "/workout");
        if (raw instanceof JSONObject) {
            JSONObject day = enrolled((JSONObject)raw,sub);
            if (day!=null) {Recipes.putDay(client.uid,day);include(id,"program",(JSONObject)raw,null);return;}
        }
        JSONArray entries = array(optional("/v6/api/program-workouts?programId=" + program));
        for (int i=0; i<entries.length(); i++) {
            JSONObject row = entries.optJSONObject(i);
            if (program.equals(key(row,"programId")) && scheduled.equals(key(row,"id"))
                    && id.equals(key(row,"workoutId"))) {
                include(id,"program",null,row);
                return;
            }
        }
    }
    /** The workout with its place in the program. Null when it is not the day the enrollment is at. */
    static JSONObject enrolled(JSONObject day,JSONObject sub) throws IOException {
        String enrollment=key(sub,"id");
        if(enrollment.isEmpty() || !key(sub,"nextWorkoutId").equals(key(day,"id"))
                || !key(sub,"nextProgramWorkoutId").equals(key(day,"programWorkoutId")) || !key(sub,"programId").equals(key(day,"programId")))return null;
        try {return new JSONObject(day.toString()).put("programEnrollmentId",enrollment);}
        catch(org.json.JSONException invalid){throw new IOException("Invalid program day",invalid);}
    }

    private void include(String id, String kind, JSONObject detail, JSONObject tile) throws IOException {
        if (id.isEmpty() || plans.containsKey(id)) return;
        if (detail==null) {
            if (!requested.containsKey(id) && requested.size()<MAX_DETAILS) {
                Object response = optional("/v6/api/workouts/" + id);
                if (response!=null && !(response instanceof JSONObject)) throw new IOException("Invalid workout response");
                requested.put(id,(JSONObject)response);
            }
            detail = requested.get(id);
        }
        // A custom tile has no owner field. A missing detail (including a null in a batch)
        // cannot vouch for it, for example after the workout was deleted.
        if (detail==null && "custom".equals(kind)) return;
        if (detail!=null) {
            if (!id.equals(key(detail,"id"))) throw new IOException("Workout identity changed");
            // Only this person's own shelves may take a stranger's workout for a crossed answer and stop the refresh.
            // One among the saved or published ones stays away alone, or the list would never be renewed again.
            boolean own = "custom".equals(kind) || "daily".equals(kind) ? own(detail)
                    : client!=null && client.uid.equals(key(detail,"userId"));
            if (!own && !detail.isNull("userId")) return;
            if ("custom".equals(kind) && (!own || !"Custom".equals(text(detail,"type")))) return;
            Recipes.put(detail);
        }
        String title = text(detail,"title");
        if (title.isEmpty()) title = text(tile,"title");
        if (title.isEmpty()) title = text(tile,"workoutTitle");
        if (title.isEmpty()) return; // Favorites can contain just an ID with no captured recipe.
        String asset = key(detail,"assetId");
        if (asset.isEmpty()) asset = key(tile,"assetId");
        String area = text(detail,"targetArea");
        if (area.isEmpty()) area = text(tile,"targetArea");
        int duration = number(detail,"duration",0);
        if (duration<=0) duration = Math.max(0,number(tile,"duration",0));
        Move[] recipe = detail==null ? null : steps(id,detail.optJSONArray("sets"),movements);
        String digest=recipe==null?"":recipeDigest(detail,kind);
        // A spring level cannot be represented as pounds in a manual recording, and reps against a clock not by hand.
        if(recipe!=null)for(Move step:recipe) {
            JSONObject metadata=movements.get(step.movementId);
            if(!loggable(metadata,step.target) || (step.target>0 && step.seconds>0)) { digest="";break; }
        }
        plans.put(id,new Plan(title,id,asset,duration,area,kind,digest,recipe==null ? new Move[0] : recipe));
        if(requested.containsKey(id))requested.put(id,null);   // never read again, and 192 of them fill the whole heap
        try {
            String level=text(detail,"level");
            if(level.isEmpty())level=text(tile,"level");
            display.put(id,displayData(detail,movements,level,area,recipe));
        }catch(org.json.JSONException malformed){throw new IOException("Workout display data",malformed);}
    }

    // Preserve the order of the normalized non-rest steps. This display
    // projection does not rewrite or shorten the recording prescription.
    static JSONObject displayData(JSONObject detail,Map<String,JSONObject> metadata,
            String level,String area,Move[] recipe) throws org.json.JSONException {
        JSONObject info=new JSONObject().put("level",level).put("targetArea",area);
        JSONArray sets=new JSONArray(),equipment=new JSONArray();
        JSONArray accessories=detail==null?null:detail.optJSONArray("accessories");
        for(int i=0;accessories!=null && i<accessories.length() && i<24;i++) {
            Object item=accessories.opt(i);
            if(item instanceof String && ((String)item).length()<=48)equipment.put(item);
        }
        info.put("accessories",equipment);
        if(recipe==null || detail==null)return info;
        JSONArray source=detail.optJSONArray("sets");
        if(source==null)return info;
        for(int i=0;i<source.length();i++) {
            JSONObject r=source.optJSONObject(i);
            String id=key(r,"movementId");
            if(REST.equals(id))continue;
            if(r==null || sets.length()>=recipe.length || !id.equals(recipe[sets.length()].movementId))return info;
            JSONObject row=new JSONObject();
            for(String field:new String[]{"blockNumber","repetition","repetitionTotal","round"})
                row.put(field,Math.max(0,number(r,field,0)));
            for(String field:new String[]{"blockStart","warmUp","dropSet"})
                row.put(field,Boolean.TRUE.equals(r.opt(field)));
            row.put("perSide",recipe[sets.length()].perSide);
            sets.put(row);
        }
        if(sets.length()==recipe.length)info.put("sets",sets);
        return info;
    }

    static boolean loggable(JSONObject movement,int target) {
        if(movement==null || !(movement.opt("onMachine") instanceof Boolean))return false;
        if(target==0 || !movement.optBoolean("onMachine"))return true;
        JSONObject info=movement.optJSONObject("onMachineInfo");
        return info!=null && "Standard".equals(info.opt("resistanceType"));
    }

    // Retain source identities, order and prescriptions, including rows folded into a rest timer.
    // No response payload or credentials go into the cache or retry queue.
    static String recipeDigest(JSONObject detail,String kind) throws IOException {
        String type=text(detail,"type"),id=key(detail,"id");
        if ("program".equals(kind) || id.isEmpty() || !type.matches("Custom|DailyLift|Linear|PT")
                || text(detail,"title").isEmpty() || !(detail.opt("level") instanceof String)
                || !detail.isNull("programEnrollmentId") || !detail.isNull("programWorkoutId")) return "";
        JSONArray sets=detail.optJSONArray("sets");
        if(sets==null || sets.length()==0 || sets.length()>1024)return "";
        HashSet<String> ids=new HashSet<>();
        for(int i=0;i<sets.length();i++) {
            JSONObject row=sets.optJSONObject(i);
            String source=key(row,"id");
            if(source.isEmpty() || !ids.add(source) || !id.equals(key(row,"workoutId"))
                    || key(row,"movementId").isEmpty() || !row.isNull("sideNumber")
                    || row.optBoolean("practice") || row.optBoolean("calibration"))return "";
        }
        try {
            MessageDigest hash=MessageDigest.getInstance("SHA-256");
            for(String field:new String[]{"id","type","userId","title","level","playbackType","sets"})
                hashValue(hash,detail.opt(field));
            StringBuilder hex=new StringBuilder(64);
            for(byte b:hash.digest())hex.append(Integer.toHexString((b&255)+256).substring(1));
            return hex.toString();
        } catch(NoSuchAlgorithmException missing) {throw new IOException(missing);}
    }

    private static void hashValue(MessageDigest hash,Object value) {
        if(value instanceof JSONObject) {
            JSONObject row=(JSONObject)value;
            TreeSet<String> keys=new TreeSet<>();
            java.util.Iterator<String> it=row.keys();
            while(it.hasNext())keys.add(it.next());
            hash.update((byte)'{');
            for(String k:keys) {hashValue(hash,k);hashValue(hash,row.opt(k));}
            hash.update((byte)'}');
        } else if(value instanceof JSONArray) {
            JSONArray rows=(JSONArray)value;
            hash.update((byte)'[');
            for(int i=0;i<rows.length();i++)hashValue(hash,rows.opt(i));
            hash.update((byte)']');
        } else {
            String text=value instanceof String?JSONObject.quote((String)value):String.valueOf(value);
            hash.update(text.getBytes(StandardCharsets.UTF_8));
            hash.update((byte)0);
        }
    }

    static JSONObject checkedSource(PiClient client,Plan saved) throws IOException {
        Object fresh;
        try { fresh=client.get("/v6/api/workouts/"+PiClient.identifier(saved.id)); }
        catch(PiClient.HttpError unavailable){
            if(unavailable.status==404 || unavailable.status==501)throw new RecordingSync.Conflict(false);
            throw unavailable;
        }
        if(!(fresh instanceof JSONObject))throw new IOException("Missing workout source");
        JSONObject source=(JSONObject)fresh;
        if(!source.isNull("userId") && !client.uid.equals(source.opt("userId")))
            throw new RecordingSync.Conflict(true);
        PiPlans plans=new PiPlans(client);
        plans.readMovements();
        plans.include(saved.id,saved.kind,source,null);
        Plan current=plans.plans.get(saved.id);
        if(!matches(saved,current))throw new RecordingSync.Conflict(false);
        return source;
    }

    static boolean matches(Plan saved,Plan current) {
        if(current==null || saved.recipeDigest.isEmpty() || !saved.recipeDigest.equals(current.recipeDigest)
                || !saved.name.equals(current.name) || !saved.id.equals(current.id)
                || saved.moves.length!=current.moves.length)return false;
        for(int i=0;i<current.moves.length;i++) {
            Move a=saved.moves[i],b=current.moves[i];
            if(a.sets!=1 || !a.movementId.equals(b.movementId) || !a.name.equals(b.name)
                    || a.target!=b.target || a.seconds!=b.seconds || a.restSeconds!=b.restSeconds
                    // A queued set can contain genuine progress for one side only.
                    // A new two-sided session must never expand a now single-sided row.
                    || (a.perSide && !b.perSide) || a.unweighted!=b.unweighted || a.weightPercentage!=b.weightPercentage)return false;
        }
        return true;
    }

    /** Each row already represents one repetition of the circuit, in its exact playback order.
     * Keeping A,B,A,B distinct preserves changing targets and prevents accidental A,A,B,B.
     * An unsupported set makes the entire routine browse-only rather than silently shortening it. */
    static Move[] steps(String workoutId,JSONArray rows,Map<String,JSONObject> movements) {
        if (rows==null || rows.length()<1 || rows.length()>1024) return null;
        List<Move> out = new ArrayList<>();
        for (int i=0; i<rows.length(); i++) {
            JSONObject s = rows.optJSONObject(i);
            if (s==null || (!s.isNull("workoutId") && !workoutId.equals(key(s,"workoutId")))) return null;
            if (number(s,"sortOrder",i)!=i) return null;
            String id = key(s,"movementId");
            int reps = number(s,"prescribedReps",0), seconds = number(s,"prescribedDuration",0);
            if (REST.equals(id)) {
                if (out.isEmpty() || reps!=0 || seconds<1 || seconds>3600) return null;
                int last = out.size()-1;
                Move m = out.get(last);
                if (m.restSeconds+seconds>3600) return null;
                out.set(last,new Move(m.name,1,m.target,m.suggested,m.movementId,m.assetId,
                        m.seconds,m.restSeconds+seconds,m.weightPercentage,m.unweighted,m.perSide,m.repeatBlock));
                continue;
            }
            JSONObject metadata = movements.get(id);
            String name = text(metadata,"name");
            if (name.isEmpty() || reps<0 || reps>1000 || seconds<0 || seconds>3600
                    || (reps==0 && seconds==0)) return null;       // both = reps against a clock
            String side = text(s,"movementSide");
            if ("Left".equals(side) || "Right".equals(side)) name += " (" + side + ")";
            else if (!side.isEmpty() && !"Both".equals(side)) return null;
            int percent = number(s,"weightPercentage",100);
            if (percent<1 || percent>200) return null;
            // The percentage in a recipe is not a pound value. History is resolved by the lifter.
            boolean withoutLoad=reps==0 || !metadata.optBoolean("onMachine") || !loggable(metadata,reps);
            boolean perSide=Boolean.TRUE.equals(metadata.opt("isTwoSided")) && s.isNull("sideNumber")
                    && (side.isEmpty() || "Both".equals(side));
            if(perSide && reps>500)return null;
            out.add(new Move(name,1,reps,0,id,key(metadata,"imageAssetId"),seconds,0,percent,withoutLoad,perSide,withoutLoad?0:repeatBlock(s)));
        }
        return out.toArray(new Move[0]);
    }

    static int repeatBlock(JSONObject row) {
        // Only ordinary, fully specified repeats within one source block may
        // reuse the first explicit entry. Legacy or changing prescriptions ask again.
        for(String flag:new String[]{"warmUp","dropSet","burnout","calibration","chains","eccentric",
                "flex","practice","progressive","spotter"})
            if(!Boolean.FALSE.equals(row.opt(flag)))return 0;
        if(!row.isNull("prescribedResistanceLevel") || !row.isNull("originalMovementId"))return 0;
        return Math.max(0,number(row,"blockNumber",0));
    }

    private static int number(JSONObject row,String field,int fallback) {
        if (row==null || row.isNull(field)) return fallback;
        Object raw = row.opt(field);
        if (!(raw instanceof Number)) return -1;
        Number value=(Number)raw;
        return value.doubleValue()==value.intValue() ? value.intValue() : -1;
    }

    private static JSONArray array(Object data) throws IOException {
        if (data==null) return new JSONArray();
        if (!(data instanceof JSONArray)) throw new IOException("Expected a catalogue list");
        return (JSONArray)data;
    }

    private static String key(JSONObject row,String field) {
        String value=text(row,field);
        return Model.Roster.identifier(value) ? value : "";
    }
    private static String text(JSONObject row,String field) {
        Object raw = row==null ? null : row.opt(field);
        return raw instanceof String ? ((String)raw).trim() : "";
    }
}
