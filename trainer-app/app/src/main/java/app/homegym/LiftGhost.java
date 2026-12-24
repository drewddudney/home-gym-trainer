package app.homegym;

import android.content.Context;
import android.util.Log;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** The same set in the last workout, and the best one so far, for the card over the picture (LiftGraph.Ghost).
 *  The same set: movement, side, warm-up or not, and for LAST also the number of the set.
 *  Read from this trainer's own workouts and from the home server. The server's answers are kept in a file for a day without network. */
final class LiftGhost {
    static final int WORKOUTS=24,MOST=256;
    private static final int SETS=60;                  // of one movement, from this trainer
    private static final int LISTED=100,KEPT=80;
    private static final String TAG="HomeGymGhost";
    private static final ExecutorService work=Executors.newSingleThreadExecutor(r->new Thread(()->{
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
        r.run();
    },"ghost"));

    // ---------------------------------------------------------------- the past

    /** One lifted set. */
    static final class Past {
        final String activity,row,set,movement,way;
        final int number,side,reps;
        final boolean goal,warm,flex;                  // goal: it had a number of reps to reach
        final float base,volume;                       // pounds; base per arm. volume NaN = not measured
        /** Watts and inches by rep, NaN = not measured. null = not read yet. */
        volatile float[][] curves;
        Past(String activity,String row,String set,String movement,String way,int number,int side,int reps,boolean goal,boolean warm,
                boolean flex,double base,double volume) {
            this.activity=activity;this.row=row;this.set=set;this.movement=movement;this.way=way.isEmpty()?"Both":way;
            this.number=number;this.side=side;this.reps=reps;this.goal=goal;this.warm=warm;this.flex=flex;
            this.base=(float)base;this.volume=volume>=0?(float)volume:Float.NaN;
        }
        boolean whole(){return reps>=1 && reps<=MOST && base>0;}
        float[] watts(){float[][] c=curves;return c==null?new float[0]:c[0];}
        float[] ranges(){float[][] c=curves;return c==null?new float[0]:c[1];}
        float peak(){return peak(watts());}
        static float peak(float[] all){float best=0;for(float w:all)if(w>best && w<1e6f)best=w;return best;}
    }
    /** One finished workout. */
    static final class Day {
        final String activity;
        final long ended;
        final List<Past> sets=new ArrayList<>();
        Day(String activity,long ended){this.activity=activity;this.ended=ended;}
        boolean has(String movement){for(Past p:sets)if(p.movement.equals(movement))return true;return false;}
    }
    /** The set of now, as far as it is compared. */
    static final class Slot {
        final String set,movement,way;
        final int number,side;
        final boolean warm;
        private Slot(LiftTurn t) {
            set=t.setId;movement=t.movementId;number=t.set;side=t.side;warm=t.warmUp;
            way="Both";                                // the only one this app plays and saves
        }
        /** null: a set without a number of reps, one whose weight the plan changes along the way (flex), or a spring. */
        static Slot of(LiftTurn t) {
            return t==null || t.kind!=LiftTurn.Kind.REPS || t.goal<1 || t.movementId==null || t.recipe==null || t.recipe.optBoolean("flex") || t.spring()?null:new Slot(t);
        }
        private boolean like(Past p) {
            return p.goal && (!p.flex || p.set.equals(set)) && p.movement.equals(movement) && p.way.equals(way) && p.side==side && p.warm==warm;
        }
        String key(){return movement+"/"+set+"/"+number+"/"+side+"/"+warm;}
    }

    /** Newest workout first. A workout with several such sets says nothing, unless one of them is this very set of the plan. */
    static Past last(List<Day> days,Slot now) {
        int seen=0;
        for(Day d:days) {
            if(!d.has(now.movement))continue;
            if(++seen>WORKOUTS)return null;
            Past found=null;
            boolean several=false;
            for(Past p:d.sets) {
                if(!now.like(p) || p.number!=now.number)continue;
                if(p.set.equals(now.set)){found=p;several=false;break;}
                several=found!=null;
                if(!several)found=p;else break;
            }
            if(found!=null && !several && found.whole())return found;
        }
        return null;
    }
    /** The one with the most volume, whichever number it had. Of two equal ones the newer. */
    static Past best(List<Day> days,Slot now) {
        Past best=null;
        for(Day d:days)for(Past p:d.sets)
            if(now.like(p) && p.whole() && p.volume>0 && (best==null || p.volume>best.volume))best=p;
        return best;
    }

    // ---------------------------------------------------------------- reading

    /** Sets of this trainer as LiftStore keeps them, {info, set} with every rep, by workout. */
    static List<Day> own(List<JSONObject> sets) {
        Map<String,Day> days=new HashMap<>();
        for(JSONObject both:sets) {
            JSONObject info=both.optJSONObject("info"),set=both.optJSONObject("set");
            if(info==null || set==null || text(set,"endTime").isEmpty())continue;
            String id=text(info,"workoutActivityId");
            long ended=time(text(set,"endTime"));
            Day d=days.get(id);
            if(d==null || d.ended<ended) {
                Day later=new Day(id,ended);
                if(d!=null)later.sets.addAll(d.sets);
                days.put(id,d=later);
            }
            Past p=new Past(id,text(info,"id"),text(info,"setId"),text(info,"movementId"),text(info,"movementSide"),
                    info.optInt("repetition",-1),info.optInt("sideNumber",-1),set.optInt("repCount"),info.optInt("prescribedReps")>0,
                    info.optBoolean("warmUp"),info.optBoolean("flex"),number(set,"baseWeight"),number(set,"volume"));
            p.curves=curves(set,p);
            d.sets.add(p);
        }
        return new ArrayList<>(days.values());
    }
    /** A workout of the server: its list entry knows warm-ups and flex, the activity knows the numbers of the sets. */
    static Day server(JSONObject listed,JSONObject activity) throws IOException {
        String id=text(listed,"id");
        if(!id.equals(text(activity,"id")) || !activity.optBoolean("completed",true))throw new IOException("Another workout");
        Map<String,JSONObject> shown=new HashMap<>();
        JSONArray groups=listed.optJSONArray("movementSets");
        for(int i=0;groups!=null && i<groups.length();i++) {
            JSONArray sets=groups.optJSONObject(i)==null?null:groups.optJSONObject(i).optJSONArray("sets");
            for(int k=0;sets!=null && k<sets.length();k++) {
                JSONObject set=sets.optJSONObject(k);
                JSONArray ids=set==null?null:set.optJSONArray("associatedSetActivityIds");
                for(int n=0;ids!=null && n<ids.length();n++)shown.put(ids.optString(n),set);
            }
        }
        Day d=new Day(id,time(text(listed,"endTime")));
        JSONArray rows=activity.optJSONArray("workoutSetActivity");
        for(int i=0;rows!=null && i<rows.length();i++) {
            JSONObject row=rows.optJSONObject(i),face=row==null?null:shown.get(text(row,"id"));
            if(face==null || text(row,"endTime").isEmpty() || row.optInt("repCount")<1)continue;
            d.sets.add(new Past(id,text(row,"id"),text(row,"setId"),text(row,"movementId"),text(row,"movementSide"),row.optInt("repetition",-1),
                    row.optInt("sideNumber",-1),row.optInt("repCount"),row.optInt("prescribedReps")>0,face.optBoolean("warmUp"),
                    face.optDouble("flexWeight",0)>0,number(row,"baseWeight"),number(row,"volume")));
        }
        return d;
    }
    /** Watts and inches of every rep of a stored set. A set whose reps are not complete has none. */
    static float[][] curves(JSONObject set,Past p) {
        float[] watts=new float[Math.max(0,p.reps)],ranges=new float[watts.length];
        Arrays.fill(watts,Float.NaN);Arrays.fill(ranges,Float.NaN);
        JSONArray reps=set.optJSONArray("reps");
        if(reps!=null && reps.length()==p.reps && p.row.equals(text(set,"id")))for(int i=0;i<p.reps;i++) {
            JSONObject rep=reps.optJSONObject(i);
            if(rep==null || !rep.optBoolean("validRep") || rep.optInt("repNum")!=i+1 || !p.row.equals(text(rep,"workoutSetActivityId")))continue;
            float w=(float)(rep.optDouble("maxConcentricPower",Double.NaN)*LiftHud.METRIC),r=(float)number(rep,"maxRom");
            if(w>0 && !Float.isInfinite(w))watts[i]=w;
            ranges[i]=r;
        }
        return new float[][]{watts,ranges};
    }
    private static double number(JSONObject o,String key) {
        double v=o.optDouble(key,Double.NaN);
        return v>=0 && !Double.isInfinite(v)?v:Double.NaN;
    }
    private static String text(JSONObject o,String key){return o.isNull(key)?"":o.optString(key,"");}
    /** "2001-01-01T12:00:00.123+00:00", with or without parts of a second. 0 = no time. */
    static long time(String s) {
        try {
            String zone=s.endsWith("Z")?"+0000":s.substring(s.length()-6).replace(":","");
            SimpleDateFormat f=new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ",Locale.US);
            f.setTimeZone(TimeZone.getTimeZone("UTC"));
            return f.parse(s.substring(0,19)+zone).getTime();
        } catch(java.text.ParseException|RuntimeException no){return 0;}
    }

    /** Where past sets come from outside this trainer. */
    interface Server {
        JSONArray list(int most) throws Exception;     // finished workouts, newest first, with their sets as far as the server has them
        JSONObject activity(String id) throws Exception;
        /** One stored set with its reps, null when the server has none. */
        JSONObject set(String activity,String row) throws Exception;
    }
    /** The home server only: the trainer's own fallback knows other workouts. */
    private static final class Pi implements Server,AutoCloseable {
        private final String uid,profile,name;
        private PiClient plain,stored;
        Pi(String uid,String profile,String name){this.uid=uid;this.profile=profile;this.name=name;}
        private Object get(String path,int most) throws Exception {
            try(HouseholdRoute.Snapshot route=new HouseholdRoute.Snapshot(true)) {
                if(plain==null)plain=new PiClient(profile,name);
                if(!uid.equals(plain.uid))throw new IOException("Changed owner");
                Object answer=plain.get(path,most,0);
                route.requireIntact();
                return answer;
            }
        }
        @Override public JSONArray list(int most) throws Exception {return (JSONArray)get("/v6/api/formatted/users/"+uid+"/workout-summaries",most);}
        @Override public JSONObject activity(String id) throws Exception {return (JSONObject)get("/v6/users/"+uid+"/workout-activities/"+PiClient.identifier(id),0);}
        @Override public JSONObject set(String activity,String row) throws Exception {
            JSONObject[] found=new JSONObject[1];
            HouseholdRoute.powered(()->{
                if(stored==null)stored=PiClient.forRecording(profile,uid);
                try {found[0]=stored.readSet(activity,row);}
                catch(PiClient.HttpError none){if(none.status!=404 && none.status!=401)throw none;}
            });
            return found[0];
        }
        @Override public void close() {
            if(plain!=null)plain.close();
            if(stored!=null)try {HouseholdRoute.powered(stored::close);} catch(Exception gone){/* only our own short session */}
        }
    }

    // ---------------------------------------------------------------- one person during a workout

    static final class Person {
        final String uid,profile,name;
        volatile List<Day> days=Collections.emptyList();
        volatile boolean settled;                      // the server was asked, or cannot be
        String trouble="";                             // why the last question had no answer
        private Map<String,Day> all;                   // whole workouts, from the file and the server
        private final Map<String,Day> here=new HashMap<>();   // of this trainer: only the movements that were asked for
        private boolean listed;
        Person(String uid,String profile,String name){this.uid=uid;this.profile=profile;this.name=name;}

        /** wanted: the open sets in playing order. mine: this workout, which does not count. */
        void learn(List<Day> own,File file,Server server,List<Slot> wanted,Set<String> mine) {
            if(all==null) {
                all=new HashMap<>();
                for(Day d:read(file))all.put(d.activity,d);
            }
            for(Day d:own)here.put(d.activity,join(here.get(d.activity),d));
            all.keySet().removeAll(mine);
            here.keySet().removeAll(mine);
            publish();
            boolean news=false;
            trouble="";
            try {
                if(!listed) {
                    Set<String> soon=new HashSet<>();
                    for(Slot s:wanted)soon.add(s.movement);
                    List<JSONObject> open=new ArrayList<>(),later=new ArrayList<>();
                    JSONArray list=server.list(LISTED);
                    for(int i=0;i<list.length();i++) {
                        JSONObject o=list.optJSONObject(i);
                        String id=o==null?"":text(o,"id");
                        if(id.isEmpty() || all.containsKey(id) || mine.contains(id) || o.optJSONArray("movementSets")==null || !o.optBoolean("completed",true))continue;
                        (of(o,soon)?open:later).add(o);
                    }
                    int first=open.size();
                    open.addAll(later);
                    for(int i=0;i<open.size() && all.size()<KEPT;i++) {
                        JSONObject o=open.get(i);
                        Day d=server(o,server.activity(text(o,"id")));
                        all.put(d.activity,d);news=true;
                        if(i<first || i==open.size()-1)publish();
                    }
                    publish();
                    listed=true;
                }
                for(Slot s:wanted)for(Past p:new Past[]{last(days,s),best(days,s)}) {
                    if(p==null || p.curves!=null)continue;
                    JSONObject set=server.set(p.activity,p.row);
                    p.curves=curves(set==null?new JSONObject():set,p);
                    news|=set!=null;
                }
            } catch(Exception offline) {
                trouble=offline.getClass().getSimpleName();
            }
            settled=true;
            if(news)write(file,sorted(all));
        }
        /** The trainer's own sets of a movement take the place of what the server says about it. */
        private static Day join(Day old,Day own) {
            if(old==null)return own;
            Day d=new Day(old.activity,Math.max(old.ended,own.ended));
            for(Past p:old.sets)if(!own.has(p.movement))d.sets.add(p);
            d.sets.addAll(own.sets);
            return d;
        }
        private static boolean of(JSONObject listed,Set<String> movements) {
            JSONArray groups=listed.optJSONArray("movementSets");
            for(int i=0;i<groups.length();i++)if(groups.optJSONObject(i)!=null && movements.contains(text(groups.optJSONObject(i),"movementId")))return true;
            return false;
        }
        private void publish() {
            Map<String,Day> both=new HashMap<>(all);
            for(Day d:here.values())both.put(d.activity,join(both.get(d.activity),d));
            days=sorted(both);
        }
        private static List<Day> sorted(Map<String,Day> all) {
            List<Day> now=new ArrayList<>(all.values());
            Collections.sort(now,(x,y)->Long.compare(y.ended,x.ended));
            return now;
        }
    }

    // ---------------------------------------------------------------- the file

    private static List<Day> read(File file) {
        List<Day> days=new ArrayList<>();
        if(file==null)return days;
        try(InputStream in=new FileInputStream(file)) {
            ByteArrayOutputStream all=new ByteArrayOutputStream();
            byte[] part=new byte[16384];
            for(int n;(n=in.read(part))>0;)all.write(part,0,n);
            JSONArray list=new JSONObject(all.toString("UTF-8")).getJSONArray("days");
            for(int i=0;i<list.length();i++) {
                JSONObject o=list.getJSONObject(i);
                Day d=new Day(o.getString("id"),o.getLong("ended"));
                JSONArray sets=o.getJSONArray("sets");
                for(int k=0;k<sets.length();k++) {
                    JSONObject s=sets.getJSONObject(k);
                    Past p=new Past(d.activity,s.getString("id"),s.getString("set"),s.getString("move"),s.getString("way"),s.getInt("no"),s.getInt("side"),
                            s.getInt("reps"),s.getBoolean("goal"),s.getBoolean("warm"),s.getBoolean("flex"),s.getDouble("base"),s.optDouble("volume",-1));
                    if(s.has("watts"))p.curves=new float[][]{floats(s.getJSONArray("watts")),floats(s.getJSONArray("ranges"))};
                    d.sets.add(p);
                }
                days.add(d);
            }
        } catch(java.io.FileNotFoundException first){/* nothing kept yet */}
        catch(IOException|JSONException damaged){days.clear();}       // the server has them all
        return days;
    }
    private static void write(File file,List<Day> days) {
        if(file==null)return;
        File next=new File(file.getPath()+".new");
        try {
            JSONArray list=new JSONArray();
            for(Day d:days.subList(0,Math.min(KEPT,days.size()))) {
                JSONArray sets=new JSONArray();
                for(Past p:d.sets) {
                    JSONObject s=new JSONObject().put("id",p.row).put("set",p.set).put("move",p.movement).put("way",p.way).put("no",p.number).put("side",p.side)
                            .put("reps",p.reps).put("goal",p.goal).put("warm",p.warm).put("flex",p.flex).put("base",p.base>0?p.base:0);
                    if(p.volume>=0)s.put("volume",p.volume);
                    float[][] c=p.curves;
                    if(c!=null && c[0].length==p.reps)s.put("watts",numbers(c[0])).put("ranges",numbers(c[1]));
                    sets.put(s);
                }
                list.put(new JSONObject().put("id",d.activity).put("ended",d.ended).put("sets",sets));
            }
            File folder=file.getParentFile();
            if(folder!=null)folder.mkdirs();
            try(FileOutputStream out=new FileOutputStream(next)) {
                out.write(new JSONObject().put("days",list).toString().getBytes("UTF-8"));
                out.getFD().sync();
            }
            if(!next.renameTo(file))next.delete();
        } catch(IOException|JSONException full){next.delete();}                          // asked for again next time
    }
    private static float[] floats(JSONArray a) {
        float[] v=new float[a.length()];
        for(int i=0;i<v.length;i++)v[i]=(float)a.optDouble(i,Double.NaN);
        return v;
    }
    private static JSONArray numbers(float[] v) throws JSONException {
        JSONArray a=new JSONArray();
        for(float x:v)a.put(Float.isNaN(x)?JSONObject.NULL:(Object)(double)x);
        return a;
    }

    // ---------------------------------------------------------------- for the screen, main thread

    private final Context context;
    private final Map<String,Person> people=new HashMap<>();
    private final Set<String> asked=new HashSet<>();
    private Slot slot;
    private Person who;
    private List<Day> from;
    private boolean wasBest,wasSettled;
    private Past answer;
    private int turn;

    LiftGhost(Context c){context=c.getApplicationContext();}

    /** Called with every new view; reads only for people and sets it has not seen yet. */
    void follow(LiftView v) {
        if(v==null || v.workout==null || v.turns==null)return;
        Workout w=v.workout;
        for(int i=0;i<w.uids.length;i++) {
            List<Slot> wanted=new ArrayList<>();
            boolean news=false;
            for(LiftTurn t:v.turns) {
                Slot s=t.lifter==i && t.status==LiftTurn.Status.OPEN?Slot.of(t):null;
                if(s!=null){wanted.add(s);news|=asked.add(w.uids[i]+"/"+s.key());}
            }
            if(!news)continue;
            Person p=people.get(w.uids[i]);
            if(p==null)people.put(w.uids[i],p=new Person(w.uids[i],w.profileIds[i],w.names[i]));
            Person person=p;
            Set<String> mine=new HashSet<>(Arrays.asList(w.activityIds));
            person.settled=false;
            work.execute(()->{
                List<JSONObject> own=new ArrayList<>();
                Set<String> read=new HashSet<>();
                try {
                    for(Slot s:wanted)if(read.add(s.movement))own.addAll(LiftStore.sets(context,person.uid,s.movement,SETS));
                    try(Pi pi=new Pi(person.uid,person.profile,person.name)) {
                        person.learn(own(own),new File(context.getNoBackupFilesDir(),"ghost/"+PiClient.identifier(person.uid)+".json"),pi,wanted,mine);
                        if(!person.trouble.isEmpty())Log.i(TAG,"server "+person.trouble);
                    }
                } catch(IOException|RuntimeException broken) {Log.w(TAG,"past sets",broken);person.settled=true;}
            });
        }
    }
    /** The set to beat. null = none, or not found yet (see busy). */
    Past find(LiftView v,boolean best) {
        LiftTurn t=v.turn;
        if(t.id!=turn || slot==null || !t.movementId.equals(slot.movement)){turn=t.id;slot=Slot.of(t);from=null;}
        Person p=slot==null || v.lifter<0?null:people.get(v.workout.uids[v.lifter]);
        if(p==null){who=null;return null;}
        if(p!=who || p.days!=from || best!=wasBest || p.settled!=wasSettled) {
            who=p;from=p.days;wasBest=best;wasSettled=p.settled;
            answer=best?best(from,slot):last(from,slot);
        }
        return answer;
    }
    boolean busy(){return who!=null && !who.settled;}

    // ---------------------------------------------------------------- the words

    private static boolean positive(float v){return v>0 && v<1e6f;}
    static String value(float v){return positive(v)?Integer.toString(Math.round(v)):"–";}
    static String pounds(float v) {
        if(!positive(v))return "–";
        float tenths=Math.round(v*10f)*.1f;
        if(tenths==0)return "<0.1";
        return tenths==(int)tenths?Integer.toString((int)tenths):Float.toString(Math.round(v*10f)/10f);
    }
    static String[] row(float load,int reps,float volume,float watts) {
        return new String[]{pounds(load),Integer.toString(reps),volume==0 && reps==0?"0":pounds(volume),value(watts)};
    }
    /** What one more rep adds, when every rep so far was plain: same weight, no help, nothing on top. Else NaN. */
    static float each(List<RepResult> reps,float load,float volume,float goal,boolean bar) {
        int n=reps==null?0:reps.size();
        if(!(goal>volume) || goal-volume>load || n<1 || !(load>0) || Math.abs(volume-n*load)>.01f)return Float.NaN;
        for(RepResult r:reps)
            if(Math.abs(r.volume-load)>.01 || Math.abs(r.base*(bar?2:1)-load)>.01 || r.spotted!=0 || r.chains!=0 || r.ecc!=0 || r.flex!=0)return Float.NaN;
        return load;
    }
    static String caption(int reps,float volume,Past then,float each,boolean best) {
        if(reps==0)return best?"Your best set":"Last workout";
        if(!positive(volume) || !positive(then.volume)) {
            int gap=reps-then.reps;
            if(gap==1)return "+1 rep";
            if(gap==-1)return "1 rep to match";
            return gap==0?"Reps matched":gap>0?"+"+gap+" reps":-gap+" reps to match";
        }
        float gap=then.volume-volume;
        if(Math.abs(gap)<.05f)return "Volume matched";
        if(gap>0 && positive(each) && Math.abs(volume-reps*each)<=.01f && gap<=each)return gap==each?"One more rep to match":"One more rep to lead";
        return gap>0?pounds(gap)+" lb to match":pounds(-gap)+" lb ahead";
    }
}
