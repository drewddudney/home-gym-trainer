package app.homegym;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.AtomicFile;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Carries out what somebody wants of a program (ProgramWish), one at a time and until it is done, and keeps the lists of Programs.
 *  Everything here is called on the main thread. */
final class ProgramDesk {
    /** The page of the household. It learns at once what a changed program changes on Home. */
    interface House {
        Household.Member somebody(String uid);             // as he is shown now, null = not loaded yet
        boolean lifting();
        void follow(String uid,List<Model.Plan> plans,JSONObject dashboard);      // plans null = read everything again
    }
    interface Answer {void ready(JSONObject kept,Exception why);}      // kept may be there although why says that it is an old one

    private static final String TAG="GymLink",FILE="program-wish-";
    private static final int[] AGAIN_S={2,5,10,30,60};
    private static final int WAITS=4;                      // rounds in which finished workouts may go first
    private static final Handler UI=new Handler(Looper.getMainLooper());
    private static final ExecutorService WORK=Executors.newSingleThreadExecutor(),READ=Executors.newFixedThreadPool(2);
    private static final Map<String,ProgramWish> wishes=new HashMap<>();
    private static final Map<String,Integer> turns=new java.util.concurrent.ConcurrentHashMap<>();       // a slow old answer must not replace a new one
    private static final Map<String,String> refused=new HashMap<>();
    private static final List<Runnable> pages=new ArrayList<>();
    private static Context app;
    private static House house;
    private static boolean busy;
    private static int fails;
    private static final Runnable next=ProgramDesk::next;
    private ProgramDesk(){}

    static void open(Context c,House who) {
        house=who;
        if(app==null) {
            app=c.getApplicationContext();
            File[] left=app.getNoBackupFilesDir().listFiles((d,name)->name.startsWith(FILE));
            for(int i=0;left!=null && i<left.length;i++)try {
                File f=left[i];
                String plain=f.getName().replace(".bak","").replace(".new","");
                ProgramWish w=ProgramWish.of(new JSONObject(new String(new AtomicFile(new File(f.getParentFile(),plain)).readFully(),StandardCharsets.UTF_8)));
                wishes.put(w.uid,w);
            } catch(IOException | JSONException damaged){Log.w(TAG,"program wish "+damaged.getClass().getSimpleName());}
        }
        nudge();
    }
    static void close(House who){if(house==who)house=null;}

    /** Called when a wish was fulfilled, refused or taken back. */
    static void watch(Runnable page){if(!pages.contains(page))pages.add(page);}
    static void unwatch(Runnable page){pages.remove(page);}
    private static void tell(){for(Runnable r:new ArrayList<>(pages))r.run();}

    static ProgramWish wish(String uid){return wishes.get(uid);}
    /** The home server did not answer the last time. */
    static boolean stuck(){return fails>0;}
    /** Why the last wish of this person came to nothing, "" = there is nothing to say. Said once. */
    static String refusal(String uid){String s=refused.remove(uid);return s==null?"":s;}

    /** It is on the disk when this returns true: from then on it happens, whatever becomes of this app. */
    static boolean ask(Household.Member who,ProgramWish.Kind kind,String program,String name) {
        if(app==null || wishes.containsKey(who.uid))return false;
        ProgramWish w=new ProgramWish(who.uid,who.profileId,kind,program,name);
        try {keep(w);}
        catch(IOException full){Log.w(TAG,"program wish",full);return false;}
        refused.remove(who.uid);
        wishes.put(who.uid,w);
        hold(who.uid,true);
        nudge();
        return true;
    }
    /** False = the home server may know already. */
    static boolean cancel(String uid) {
        ProgramWish w=wishes.get(uid);
        if(w==null || !w.cancel())return false;
        drop(w);
        hold(uid,false);
        tell();
        return true;
    }
    /** Try now, not at the next of the growing pauses. */
    static void nudge() {
        fails=0;
        UI.removeCallbacks(next);
        next();
    }

    // The workout that comes next in the program one is leaving is an ordinary one from the tap on.
    private static void hold(String uid,boolean on) {
        Context c=app;
        Recipes.later(()->{Recipes.open(c);Recipes.hold(uid,on);});
    }
    private static File file(String uid){return new File(app.getNoBackupFilesDir(),FILE+uid);}
    private static void keep(ProgramWish w) throws IOException {
        synchronized(w) {
            if(w.cancelled())return;
            AtomicFile f=new AtomicFile(file(w.uid));
            FileOutputStream out=f.startWrite();
            try {
                out.write(w.json().toString().getBytes(StandardCharsets.UTF_8));
                f.finishWrite(out);                        // with fsync
            } catch(IOException | JSONException bad){f.failWrite(out);throw new IOException(bad);}
        }
    }
    private static void drop(ProgramWish w) {
        synchronized(w){new AtomicFile(file(w.uid)).delete();}
        wishes.remove(w.uid);
    }

    private static void next() {
        if(busy || wishes.isEmpty())return;
        busy=true;
        List<ProgramWish> all=new ArrayList<>(wishes.values());
        boolean lifting=house!=null && house.lifting();
        List<Household.Member> people=new ArrayList<>();
        for(ProgramWish w:all)people.add(house==null || lifting?null:house.somebody(w.uid));
        WORK.execute(()->{
            boolean left=false;
            for(int i=0;i<all.size();i++) {
                ProgramWish w=all.get(i);
                Outcome o=new Outcome();
                try {
                    there();
                    if(!w.sent() && w.waits<WAITS && unsent(w.uid)) {
                        w.waits++;
                        left=true;
                        UI.post(RecordingQueue::flush);
                        continue;
                    }
                    carry(w,people.get(i),o);
                } catch(ProgramWish.Refused no) {
                    Log.w(TAG,"program "+no.status);
                    o.no="Your home server refused this: "+w.name+" is not there any more, or it cannot be started here.";
                } catch(Exception later) {
                    Log.w(TAG,"program waits: "+later.getClass().getSimpleName()+" "+(later instanceof PiClient.HttpError?((PiClient.HttpError)later).status:""));
                    left=true;
                    continue;
                }
                UI.post(()->settled(w,o));
            }
            boolean again=left;
            UI.post(()->{
                busy=false;
                if(again) {
                    UI.postDelayed(next,AGAIN_S[Math.min(fails++,AGAIN_S.length-1)]*1000L);
                    tell();
                }
                else next();                               // one that came meanwhile
            });
        });
    }
    private static final class Outcome {String no;List<Model.Plan> plans;JSONObject dashboard;}

    private static void settled(ProgramWish w,Outcome o) {
        if(w.cancelled() || wishes.get(w.uid)!=w)return;
        drop(w);
        if(o.no!=null) {
            refused.put(w.uid,o.no);
            hold(w.uid,false);
        } else if(house!=null)house.follow(w.uid,o.plans,o.dashboard);
        tell();
    }
    /** A finished workout that has not arrived belongs to the program it was lifted in: it goes first, if it can. */
    private static boolean unsent(String uid) {
        for(String activity:LiftStore.toSend(app)) {
            Workout w=LiftStore.over(app,activity)?LiftStore.workout(app,activity):null;
            if(w!=null && java.util.Arrays.asList(w.uids).contains(uid))return true;
        }
        return false;
    }

    // ---------------------------------------------------------------- worker

    private interface Ask {Object of() throws Exception;}
    /** Only an answer of the home server itself counts, never one of the stand-in on this trainer. */
    private static Object home(Ask ask) throws Exception {
        try(HouseholdRoute.Snapshot route=new HouseholdRoute.Snapshot(true)) {
            Object o=ask.of();
            route.requireIntact();
            return o;
        }
    }
    /** The name belongs to the sign-in, and it may have changed since the tap. */
    private static PiClient client(String profile,String uid) throws Exception {
        JSONArray all=PiClient.directory().getJSONArray("profiles");
        for(int i=0;i<all.length();i++) {
            JSONObject p=all.getJSONObject(i);
            if(!profile.equals(p.optString("id")))continue;
            PiClient c=new PiClient(profile,p.getString("displayName"));
            if(uid.equals(c.uid))return c;
            c.close();
            throw new ProgramWish.Refused(403);
        }
        throw new ProgramWish.Refused(404);
    }
    private static void there() throws IOException {if(!HouseholdRoute.authoritative())throw new HouseholdRoute.Unavailable();}

    private static void carry(ProgramWish w,Household.Member shown,Outcome out) throws Exception {
        PiClient c=(PiClient)home(()->client(w.profile,w.uid));
        try {
            String mine="/v6/api/users/"+c.uid+"/program-subscriptions";
            w.carry(new ProgramWish.Server() {
                @Override public JSONArray list() throws Exception {
                    Object all=home(()->c.get(mine));
                    if(!(all instanceof JSONArray))throw new IOException("Programs of this person");
                    return (JSONArray)all;
                }
                @Override public JSONObject current() throws Exception {
                    Object now=home(()->{
                        try {return c.get(mine+"/current");}
                        catch(PiClient.HttpError none){if(none.status==404)return null;throw none;}
                    });
                    return now instanceof JSONObject?(JSONObject)now:null;
                }
                @Override public void start(String program) throws Exception {
                    there();
                    try {home(()->{c.startProgram(program);return null;});}
                    catch(PiClient.HttpError e) {
                        if(e.status==501 || e.status>=400 && e.status<500 && e.status!=401 && e.status!=408 && e.status!=429)throw new ProgramWish.Refused(e.status);
                        throw e;
                    }
                }
                // The server does not mark its answer to a DELETE. The list that is read afterwards proves it.
                @Override public void end(String enrollment) throws Exception {
                    there();
                    try {c.leaveProgram(enrollment);}
                    catch(PiClient.HttpError e){if(e.status!=404 && e.status!=409)throw e;}       // 409: its last workout arrived meanwhile and has finished it
                }
            },()->keep(w));
            if(w.cancelled())return;
            // The wish is fulfilled. What follows makes Home follow at once; without it the next full reading does.
            try {
                JSONObject run=(JSONObject)home(()->Programs.run(c));
                Recipes.open(app);
                turn(w.uid);
                JSONObject kept=read("programs-"+w.uid);
                if(kept!=null)Recipes.write("programs-"+w.uid,kept.put("run",run==null?JSONObject.NULL:run).toString());
                if(shown==null)return;
                JSONObject dash=copy(shown.dashboard);
                home(()->out.plans=PiPlans.followed(c,shown.plans,dash));
                out.dashboard=dash;
            } catch(Exception later) {
                out.plans=null;
                Log.w(TAG,"program shown later: "+later.getClass().getSimpleName());
            }
        } finally {c.close();}
    }
    static JSONObject copy(JSONObject from) throws JSONException {
        JSONObject to=new JSONObject();
        for(java.util.Iterator<String> k=from.keys();k.hasNext();){String key=k.next();to.put(key,from.get(key));}
        return to;
    }

    // ---------------------------------------------------------------- lists

    private static synchronized int turn(String uid) {
        int n=turns.containsKey(uid)?turns.get(uid)+1:1;
        turns.put(uid,n);
        return n;
    }
    private static JSONObject read(String name) {
        String text=Recipes.read(name);
        try {return text==null?null:new JSONObject(text);}
        catch(JSONException damaged){return null;}
    }
    private static void answer(Answer to,JSONObject kept,Exception why){UI.post(()->to.ready(kept,why));}

    /** The programs for this person: first as they were kept, then as they are. */
    static void shelf(Household.Member who,Answer to) {
        int mine=turn(who.uid);
        READ.execute(()->{
            Recipes.open(app);
            JSONObject kept=read("programs-"+who.uid);
            if(kept!=null)answer(to,kept,null);
            try {
                JSONObject now=(JSONObject)home(()->{
                    try(PiClient c=client(who.profileId,who.uid)){return Programs.shelf(c,kept,System.currentTimeMillis());}
                });
                if(turns.get(who.uid)==mine)Recipes.write("programs-"+who.uid,now.toString());
                answer(to,now,null);
            } catch(Exception away){answer(to,kept,away);}
        });
    }
    static void program(Household.Member who,String id,Answer to) {
        READ.execute(()->{
            Recipes.open(app);
            JSONObject kept=read("program-"+id);
            if(kept!=null)answer(to,kept,null);
            try {
                JSONObject now=(JSONObject)home(()->{
                    try(PiClient c=client(who.profileId,who.uid)){return Programs.program(c,id);}
                });
                Recipes.write("program-"+id,now.toString());
                answer(to,now,null);
            } catch(Exception away){answer(to,kept,away);}
        });
    }
    interface Opened {void ready(Model.Plan plan,JSONObject display,Exception why);}
    /** One workout of a program for its page. Without the home server the one that was read before. */
    static void day(Household.Member who,Programs.Day day,Opened to) {
        READ.execute(()->{
            Exception why=null;
            Model.Plan plan=null;
            JSONObject display=new JSONObject();
            try {
                Recipes.open(app);
                JSONObject detail=null;
                try {
                    detail=(JSONObject)home(()->{
                        try(PiClient c=client(who.profileId,who.uid)){return c.get("/v6/api/program-workouts/"+PiClient.identifier(day.id)+"/workout");}
                    });
                    if(!day.workout.equals(detail.opt("id")))throw new IOException("Not this workout");
                } catch(Exception away) {
                    why=away;
                    detail=Recipes.get(day.workout);
                }
                if(detail!=null)plan=PiPlans.day(detail,display);
            } catch(Exception damaged){why=damaged;}
            Model.Plan p=plan;
            Exception e=why;
            UI.post(()->to.ready(p,display,e));
        });
    }
}
