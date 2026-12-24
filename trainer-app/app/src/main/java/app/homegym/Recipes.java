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
import java.lang.ref.SoftReference;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/** The workouts and movements as the home server sent them, for starting without it. Files only, never on the screen thread.
 *  Everything here can be fetched again, so a write that fails is not worth an error. */
final class Recipes {
    static final int MOST=192;
    private static final String MOVEMENTS="movements";
    private static File folder;                            // set by whoever has a context first
    private Recipes(){}

    static synchronized void open(Context c){folder=new File(c.getNoBackupFilesDir(),"recipes");}
    static synchronized boolean ready(){return folder!=null;}
    static synchronized void at(File where){folder=where;bars=null;prepared=null;}     // unit tests

    static JSONObject get(Context c,String workoutId){open(c);CustomStore.open(c);return get(workoutId);}
    static Map<String,JSONObject> movements(Context c){open(c);return movements();}

    // The household loader reads without a context.
    static void put(JSONObject detail) {
        if(!CustomStore.unsent(detail.optString("id")))store(detail);      // what was changed here is newer until the home server has it
    }
    private static synchronized void store(JSONObject detail) {
        String id=detail.optString("id");
        if(folder==null || !Model.Roster.identifier(id) || detail.optJSONArray("sets")==null)return;
        if(write("w-"+id,detail.toString()))trim();
    }
    /** A custom workout changed on this trainer comes from there, whatever list the home server gave last. */
    static JSONObject get(String workoutId) {
        JSONObject here=CustomStore.body(workoutId);
        return here!=null?here:stored(workoutId);
    }
    private static synchronized JSONObject stored(String workoutId) {
        String text=folder==null || !Model.Roster.identifier(workoutId)?null:read("w-"+workoutId);
        try {
            JSONObject o=text==null?null:new JSONObject(text);
            return o!=null && workoutId.equals(o.optString("id"))?o:null;
        } catch(JSONException damaged){return null;}
    }
    static synchronized void putMovements(JSONArray all) {
        bars=null;
        if(folder!=null && all.length()>0)write(MOVEMENTS,all.toString());
    }
    /** Movement id to its catalogue row. Empty when nothing was stored yet. */
    static synchronized Map<String,JSONObject> movements() {
        return parseMovements(folder==null?null:read(MOVEMENTS));
    }

    /** One-way handoff from the read-only preview to Start. No model is shared
     *  with another workout. Always reread the complete file under the lock.
     *  A collected preview, different text or failed read takes the normal path. */
    private static SoftReference<Preview> prepared;
    static final class Preview {
        private final String text;
        final Map<String,JSONObject> rows;
        private Preview(String text){this.text=text;rows=parseMovements(text);}
        // The producer stops using rows before publishing.
        void done(){
            synchronized(Recipes.class){
                prepared=text!=null && text.length()<=1024*1024 && !rows.isEmpty()?new SoftReference<>(this):null;
            }
        }
    }
    static synchronized Preview preview(){return new Preview(folder==null?null:read(MOVEMENTS));}
    static synchronized Map<String,JSONObject> forStart(){
        String text=folder==null?null:read(MOVEMENTS);
        Preview before=prepared==null?null:prepared.get();
        prepared=null;
        return before!=null && before.text.equals(text)?before.rows:parseMovements(text);
    }

    private static Map<String,JSONObject> parseMovements(String text) {
        Map<String,JSONObject> out=new HashMap<>();
        try {
            JSONArray all=text==null?new JSONArray():new JSONArray(text);
            for(int i=0;i<all.length();i++) {
                JSONObject m=all.optJSONObject(i);
                if(m!=null)out.put(m.optString("id"),m);
            }
        } catch(JSONException damaged){out.clear();}
        return out;
    }

    private static Map<String,Boolean> bars;               // kept: the history asks for every workout
    static Map<String,Boolean> bars(Context c){open(c);return bars();}
    /** The movements with the bar on both arms, true = its repetitions alternate. Empty when nothing was stored yet. */
    static synchronized Map<String,Boolean> bars() {
        if(bars!=null)return bars;
        Map<String,Boolean> all=new HashMap<>();
        Map<String,JSONObject> known=movements();
        for(JSONObject m:known.values()) {
            JSONObject info=m.optJSONObject("onMachineInfo");
            if(info!=null && "StraightBar".equals(info.optString("accessory")))all.put(m.optString("id"),m.optBoolean("countReps",true) && m.optBoolean("isAlternating"));
        }
        if(!known.isEmpty())bars=all;
        return all;
    }

    // ---- program days: a small file per person beside the recipes, because partners share a recipe and not an enrollment

    static final String DAYS="programDays";
    private static final String[] PLACE={"programId","programEnrollmentId","programWorkoutId"};

    /** The next workout of this person's program, with the enrollment in it. */
    static synchronized void putDay(String uid,JSONObject day) {
        if(folder==null || !Model.Roster.identifier(uid))return;
        try {
            JSONObject o=new JSONObject().put("workout",day.getString("id")),old=day(uid);
            for(String key:PLACE)o.put(key,day.getString(key));
            boolean same=old!=null;
            for(String key:PLACE)same&=old!=null && o.getString(key).equals(old.optString(key));
            if(same)o.put("done",old.optBoolean("done"));       // the home server may not know yet that it was done
            write("day-"+uid,o.toString());
        } catch(JSONException incomplete) { /* it is played without its program */ }
    }
    private static JSONObject day(String uid) {
        String text=folder==null || !Model.Roster.identifier(uid)?null:read("day-"+uid);
        try {return text==null?null:new JSONObject(text);}
        catch(JSONException damaged){return null;}
    }
    /** The recipe for these people, and under "programDays" the place in the program for everybody whose next day this is.
     *  Only a workout started with it moves the program on. */
    static JSONObject get(Context c,String workoutId,Household.Member... people) {
        open(c);CustomStore.open(c);
        String[] uids=new String[people.length];
        for(int i=0;i<uids.length;i++)uids[i]=people[i].uid;
        return get(workoutId,uids);
    }
    static JSONObject get(String workoutId,String[] uids) {
        JSONObject detail=get(workoutId);                  // not under this lock: CustomStore has its own
        return detail==null?null:placed(detail,workoutId,uids);
    }
    private static synchronized JSONObject placed(JSONObject detail,String workoutId,String[] uids) {
        JSONObject days=new JSONObject();
        try {
            for(String uid:uids) {
                JSONObject d=day(uid);
                if(d==null || d.optBoolean("done") || d.optBoolean("held") || !workoutId.equals(d.optString("workout")))continue;
                JSONObject place=new JSONObject();
                for(String key:PLACE)place.put(key,d.getString(key));
                days.put(uid,place);
            }
            return days.length()==0?detail:detail.put(DAYS,days);
        } catch(JSONException damaged){return detail;}
    }
    /** Its program is being left: this day is an ordinary workout until the home server says what comes next. */
    static synchronized void hold(String uid,boolean on) {
        JSONObject d=day(uid);
        if(d==null || d.optBoolean("held")==on)return;
        try{write("day-"+uid,d.put("held",on).toString());}catch(JSONException impossible){/* a boolean is a value */}
    }
    /** This workout is saved: started once more it is an ordinary one, also while the home server is away. */
    static void saved(JSONObject detail,String uid) {
        JSONObject days=detail.optJSONObject(DAYS),place=days==null?null:days.optJSONObject(uid);
        if(place==null || !ready())return;
        later(()->{
            synchronized(Recipes.class) {
                JSONObject d=day(uid);
                if(d==null)return;
                for(String key:PLACE)if(!place.optString(key).equals(d.optString(key)))return;
                try{write("day-"+uid,d.put("done",true).toString());}catch(JSONException impossible){/* true is a value */}
            }
        });
    }
    private static java.util.concurrent.ExecutorService files;
    /** Small writes the screen thread may not wait for, in their order. */
    static synchronized void later(Runnable job) {
        if(files==null)files=java.util.concurrent.Executors.newSingleThreadExecutor();
        files.execute(job);
    }

    private static File file(String name){return new File(folder,name+".gz");}

    /** True when there is a new file. An unchanged one only becomes the newest again. */
    static synchronized boolean write(String name,String text) {
        File to=file(name),part=new File(folder,name+".part");
        boolean known=to.exists();
        if(known && text.equals(read(name))){to.setLastModified(System.currentTimeMillis());return false;}
        if(!folder.isDirectory() && !folder.mkdirs()){HouseholdRoute.incomplete();return false;}
        try {
            try(FileOutputStream raw=new FileOutputStream(part);GZIPOutputStream out=new GZIPOutputStream(raw)) {
                out.write(text.getBytes(StandardCharsets.UTF_8));
                out.finish();
                raw.getFD().sync();                        // a power cut must leave the old one or the new one
            }
            if(part.renameTo(to))return !known;
        } catch(IOException full) { /* the old one stays */ }
        // A matching server revision cannot repair a missing recipe or stale movement rules.
        HouseholdRoute.incomplete();
        part.delete();
        return false;
    }
    // Only read() uses this scratch space, under the existing class lock. Decode exactly
    // the bytes from this file, even after a short read. Do not retain an oversized array.
    private static final class Scratch extends ByteArrayOutputStream {
        final byte[] block=new byte[16384];
        Scratch(){super(32768);}
        void clear(){
            Arrays.fill(block,(byte)0);
            if(buf.length>131072)buf=new byte[32768];
            else Arrays.fill(buf,0,count,(byte)0);
            reset();
        }
    }
    private static final Scratch scratch=new Scratch();
    static synchronized String read(String name) {
        try(FileInputStream raw=new FileInputStream(file(name));InputStream in=new GZIPInputStream(raw)) {
            for(int n;(n=in.read(scratch.block))>0;) {
                scratch.write(scratch.block,0,n);
                if(scratch.size()>16<<20)return null;
            }
            return scratch.toString("UTF-8");
        } catch(IOException absent){return null;}
        finally {scratch.clear();}
    }
    private static void trim() {
        File[] all=folder.listFiles((d,name)->name.startsWith("w-") && name.endsWith(".gz"));
        if(all==null || all.length<=MOST)return;
        Map<File,Long> age=new HashMap<>();                // read once: a date that changes while sorting breaks the sort
        for(File f:all)age.put(f,f.lastModified());
        Arrays.sort(all,(a,b)->Long.compare(age.get(b),age.get(a)));
        for(int i=MOST;i<all.length;i++)all[i].delete();
    }
}
