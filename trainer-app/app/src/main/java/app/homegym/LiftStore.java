package app.homegym;

import android.app.Application;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;
import android.database.sqlite.SQLiteFullException;
import android.database.sqlite.SQLiteOpenHelper;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** Workouts lifted with weight, in lift.db. Each rep is on disk before the next one ends, and every request for the home
 *  server is written together with what it reports, so neither a kill nor a lost connection can separate the two.
 *  All access is on one thread, in call order. The static methods wait for it: never call them on the main thread. */
final class LiftStore implements LiftJournal {
    /** session: the newest checkpoint with "workout", the reps in every part, and "partial" for reps after the last part. */
    static final class Open {Workout workout;List<LiftTurn> turns;JSONObject session;}
    /** body: workoutId, beganWallMs and sets, a list of {info, set} in the order they were lifted, as sent to the server. */
    static final class Row {String activityId,title;long endedWallMs;JSONObject body;}
    enum Status {OPEN,SAVED_HERE,SENT,REFUSED}
    /** One request of one person, see LiftUploader. */
    static final class Item {
        long seq;
        String activity,kind,key,body,uid,profile;
        JSONObject info;                                       // to be sent before this set, null = the server knows its row
        JSONObject object() throws JSONException {return new JSONObject(body);}
    }

    static final String MARKER="workout-open";                 // there while a workout is open, for scripts on the trainer
    static final long FORGOTTEN_MS=12*3600000L;                // the home server stops counting it as running then, too
    // A workout with all its repetitions is half a megabyte. The home server has the older ones, and we keep their summaries.
    private static final int GHOSTS=24,KEPT=40;
    private static final int RESENT=1,ANEW=2;                  // activity.again: what was tried already
    private static final long NEAR_MS=60000,BORN=1767225600000L;       // no workout of this app is older: such a clock is wrong
    private static final String TAG="LiftStore",MINE="activity=? AND gone=0";
    private static final ScheduledExecutorService DISK=Executors.newSingleThreadScheduledExecutor(r->new Thread(r,"disk"));
    private static final Handler UI=new Handler(Looper.getMainLooper());

    // Disk thread only.
    private static Db helper;
    private static Boolean marked;
    private static boolean fresh,awake;
    private static volatile LiftStore live;

    private interface Job {void run(SQLiteDatabase d) throws JSONException;}
    private final Context app;
    private final LiftJournal.Trouble trouble;
    // Disk thread only. A write that failed keeps its place, so a full disk loses nothing while the app runs.
    private final ArrayDeque<Job> waiting=new ArrayDeque<>();
    private final List<long[]> beats=new ArrayList<>();
    private final List<double[]> burnt=new ArrayList<>();
    private Workout w;
    private List<LiftTurn> first=Collections.emptyList();
    private long clock;
    private boolean told,retrying;

    LiftStore(Context c,LiftJournal.Trouble t){app=c.getApplicationContext();trouble=t;live=this;}

    // ---- LiftJournal: main thread, copy and return

    @Override public void begin(Workout workout,List<LiftTurn> turns) {
        List<LiftTurn> all=copies(turns);
        long on=WorkoutClock.hold();
        DISK.execute(()->{w=workout;first=all;clock=on;});
        write(d->{});                                          // every write makes sure that the workout is there
    }
    @Override public void checkpoint(JSONObject session) {
        write(d->update(d,"workout",values("checkpoint",session.toString()),w.sessionId));
    }
    @Override public void rep(LiftTurn turn,RepResult rep) {
        int id=turn.id;
        write(d->rep(d,id,rep));
    }
    private void rep(SQLiteDatabase d,int id,RepResult rep) throws JSONException {
        ContentValues v=values("json",LiftJson.rep(rep).toString());
        v.put("workout",w.sessionId);v.put("turn",id);v.put("number",rep.number);
        d.insertWithOnConflict("rep",null,v,SQLiteDatabase.CONFLICT_REPLACE);
    }
    @Override public void set(LiftTurn turn,List<String> prs) {
        LiftTurn t=LiftJson.copy(turn);
        List<String> records=new ArrayList<>(prs);
        write(d->{if(!measured(d,w,t,records))say("The home server had this workout already. The last set is not in it");});
    }
    @Override public void cue(LiftTurn turn,JSONObject cue) {
        LiftTurn t=LiftJson.copy(turn);
        String said=cue.toString();                            // the caller may go on using it
        long at=WorkoutClock.now();
        write(d->{
            for(int i=0;i<w.activityIds.length;i++)if(LiftPayload.row(t,i)!=null)noted(d,w,i,t,new JSONObject(said),at);
        });
    }
    @Override public void replace(LiftTurn old,LiftTurn now,RepResult firstRep) {
        LiftTurn o=LiftJson.copy(old),n=now==null?null:LiftJson.copy(now);
        write(d->{
            if(n!=null)renew(d,w,o.id,n);
            if(firstRep!=null)rep(d,n.id,firstRep);
            for(int i=0;i<w.activityIds.length;i++) {
                String next=n==null?null:LiftPayload.row(n,i),last=LiftPayload.row(o,i);
                if(next!=null && !ended(d,w.activityIds[i]))planned(d,w,i,n,!LiftPayload.free(w.detail));
                if(last!=null && !last.equals(next))gone(d,w.activityIds[i],last);
            }
        });
    }
    @Override public void add(LiftTurn turn) {
        LiftTurn t=LiftJson.copy(turn);
        write(d->{
            for(int i=0;i<w.activityIds.length;i++)if(LiftPayload.row(t,i)!=null && !ended(d,w.activityIds[i]))planned(d,w,i,t,!LiftPayload.free(w.detail));
        });
    }
    @Override public void joined(Workout now,List<LiftTurn> turns){joined(now,turns,null);}
    @Override public void joined(Workout now,List<LiftTurn> turns,JSONObject state) {
        List<LiftTurn> all=copies(turns);
        write(d->{
            w=now;
            ContentValues saved=values("session",LiftJson.workout(now).toString());
            if(state!=null)saved.put("checkpoint",state.toString());
            update(d,"workout",saved,now.sessionId);
            String owner=now.activityIds[0],mate=now.activityIds[now.activityIds.length-1];
            if(Guest.among(now.uids)) {                        // a guest came, or somebody of the house joins one: saved as if alone
                if(!LiftPayload.free(now.detail))queue(d,activity(d,now,now.uids.length-1),"timeline","",new JSONObject().put("recipe",LiftPayload.recipe(now)).toString(),0);
                person(d,now,now.uids.length-1,all,null,0,Collections.<String>emptyList());
                return;
            }
            // Everything before this in the queue is on the server by then.
            List<String> done=strings(d,"SELECT DISTINCT setId FROM row WHERE "+MINE+" AND body IS NOT NULL LIMIT 400",owner);
            long join=0;
            if(!LiftPayload.free(now.detail)) {
                // The server joins people only in a workout whose timeline it keeps, and it drops ours when the owner's
                // store still has an older version of the recipe. Asked for again while the workout is open, it stays.
                queue(d,owner,"timeline","",new JSONObject().put("recipe",LiftPayload.recipe(now)).toString(),0);
                join=queue(d,owner,"join","",new JSONObject().put("ownerUserId",now.uids[0])
                        .put("ownerActivityId",owner).put("workoutId",now.detail.getString("id"))
                        .put("newcomerUserId",now.uids[now.uids.length-1]).put("doneSetIds",new JSONArray(done)).toString(),0);
            }
            person(d,now,now.uids.length-1,all,owner,join,done);
            update(d,"activity",values("waits",mate),owner);
        });
    }
    /** One a second: written ten at a time or with the next write. */
    @Override public void heart(int lifter,long wallMs,int bpm) {
        DISK.execute(()->{
            beats.add(new long[]{lifter,wallMs,bpm});
            if(beats.size()>=10)run(d->{});
        });
    }
    @Override public void energy(int lifter,double kcal) {
        double at=WorkoutClock.now();
        DISK.execute(()->burnt.add(new double[]{lifter,kcal,at}));
    }
    @Override public void finish(int lifter,long endWallMs,String reason) {
        write(d->close(d,w,lifter,endWallMs,reason));
    }
    /** One write: a kill in between would leave a workout that is over for one of two people. */
    @Override public void finish(List<Integer> lifters,long endWallMs,List<String> reasons) {
        write(d->{for(int i=0;i<lifters.size();i++)close(d,w,lifters.get(i),endWallMs,reasons.get(i));});
    }

    // ---- reading, any thread but the main thread

    /** The workout that was open when the app went away. One that nobody touched for half a day is finished instead. */
    static Open unfinished(Context c) {
        return on(()->{
            SQLiteDatabase d=open(c);
            Open found=null;
            for(String id:running(d)) {
                try {
                    long last=touched(d,id);
                    if(found==null && System.currentTimeMillis()-last<FORGOTTEN_MS){found=read(d,id);resumed(d,id,last);continue;}
                } catch(JSONException damaged){Log.w(TAG,"open workout",damaged);}
                within(d,()->abandon(d,id));
            }
            settled(c.getApplicationContext(),d);
            return found;
        });
    }
    /** Ends whatever is open with the reps that are stored, for a workout that cannot be shown again. */
    static void endOpen(Context c) {
        on(()->{
            SQLiteDatabase d=open(c);
            for(String id:running(d))within(d,()->abandon(d,id));
            settled(c.getApplicationContext(),d);
            return null;
        });
    }
    /** The newest saved workouts of one person, with every rep, for Ghost and history. Newest first. */
    static List<Row> finished(Context c,String uid) {
        return on(()->{
            SQLiteDatabase d=open(c);
            List<Row> all=new ArrayList<>();
            try(Cursor a=d.rawQuery("SELECT a.id,a.ended,w.session FROM activity a JOIN workout w ON w.id=a.workout WHERE a.uid=? AND "
                    +"a.ended>0 AND a.reason IS NULL ORDER BY a.ended DESC LIMIT "+GHOSTS,new String[]{uid})) {
                while(a.moveToNext())try {
                    Workout w=LiftJson.workout(new JSONObject(a.getString(2)));
                    Row r=new Row();
                    r.activityId=a.getString(0);r.endedWallMs=a.getLong(1);r.title=w.detail.optString("title");
                    JSONArray sets=new JSONArray();
                    for(JSONObject[] s:sets(d,r.activityId))sets.put(new JSONObject().put("info",s[0]).put("set",s[1]));
                    r.body=new JSONObject().put("workoutId",w.detail.getString("id")).put("beganWallMs",w.beganWallMs).put("sets",sets);
                    all.add(r);
                } catch(JSONException damaged){Log.w(TAG,"saved workout",damaged);}
            }
            return all;
        });
    }
    /** The workouts of one person that this trainer still knows, newest first; activityId null = all. Without repetitions. */
    static List<LiftHistory.Done> done(Context c,String uid,String activityId) {
        return on(()->{
            SQLiteDatabase d=open(c);
            List<LiftHistory.Done> all=new ArrayList<>();
            List<String> bare=new ArrayList<>();
            String which=activityId==null?"":" AND a.id=?";
            String[] args=activityId==null?new String[]{uid}:new String[]{uid,LiftHistory.id(activityId)};
            try(Cursor a=d.rawQuery("SELECT a.id FROM activity a WHERE a.uid=?"+which+" AND a.ended>0 AND a.reason IS NULL AND a.summary IS NULL",args)) {
                while(a.moveToNext())bare.add(a.getString(0));
            }
            for(String id:bare)try {within(d,()->summarize(c,d,id));}
            catch(Exception damaged){Log.w(TAG,"summary",damaged);}
            try(Cursor a=d.rawQuery("SELECT a.id,w.began,a.ended,w.simulated,a.sent,a.blocked,a.problem,a.summary,a.shift FROM activity a JOIN workout w "
                    +"ON w.id=a.workout WHERE a.uid=?"+which+" AND a.ended>0 AND a.reason IS NULL AND a.summary IS NOT NULL ORDER BY w.began DESC",args)) {
                while(a.moveToNext())try {
                    LiftHistory.Done o=new LiftHistory.Done();
                    long shift=a.getLong(8);                   // the clock of the trainer was wrong by this
                    o.activityId=a.getString(0);o.uid=uid;o.beganWallMs=a.getLong(1)-shift;o.endedWallMs=a.getLong(2)-shift;o.simulated=a.getInt(3)>0;
                    o.status=a.getInt(5)>0?Status.REFUSED:a.getInt(4)>0?Status.SENT:Status.SAVED_HERE;
                    o.problem=a.getString(6);
                    LiftHistory.Done old=LiftHistory.known(o.activityId);           // reading the text is what costs time
                    o.summary=old!=null && old.beganWallMs==o.beganWallMs?old.summary:new JSONObject(LiftPayload.moved(a.getString(7),shift));
                    all.add(o);
                } catch(JSONException damaged){Log.w(TAG,"saved summary",damaged);}
            }
            return all;
        });
    }
    /** One stored set with its repetitions, as sent. Null = not here, or not any more. */
    static JSONObject set(Context c,String row) {
        return on(()->{
            List<String> body=strings(open(c),"SELECT body FROM row WHERE id=? AND gone=0 AND body IS NOT NULL",row);
            return body.isEmpty()?null:new JSONObject(body.get(0));
        });
    }
    /** The newest stored sets of one movement, {info, set} with repetitions, newest first, for Ghost and records. */
    static List<JSONObject> sets(Context c,String uid,String movementId,int most) {
        return on(()->{
            List<JSONObject> all=new ArrayList<>();
            try(Cursor r=open(c).rawQuery("SELECT r.info,r.body FROM row r JOIN activity a ON a.id=r.activity WHERE a.uid=? AND r.gone=0 AND "
                    +"r.body IS NOT NULL AND a.reason IS NULL AND r.info LIKE ? ORDER BY r.ended DESC LIMIT CAST(? AS INTEGER)",
                    new String[]{uid,"%\"movementId\":\""+movementId+"\"%",""+most})) {
                while(r.moveToNext())try {all.add(new JSONObject().put("info",new JSONObject(r.getString(0))).put("set",new JSONObject(r.getString(1))));}
                catch(JSONException damaged){Log.w(TAG,"saved set",damaged);}
            }
            return all;
        });
    }
    /** Behind the finish write on the disk thread. A full disk can leave it queued for retry. */
    static boolean waitingForDisk(String activityId) {
        return on(()->{
            LiftStore s=live;
            return s!=null && !s.waiting.isEmpty() && s.w!=null && java.util.Arrays.asList(s.w.activityIds).contains(activityId);
        });
    }
    static Status status(Context c,String activityId) {
        return on(()->{
            try(Cursor a=open(c).rawQuery("SELECT ended,sent,blocked FROM activity WHERE id=?",new String[]{LiftHistory.id(activityId)})) {
                if(!a.moveToFirst())return Status.OPEN;
                return a.getInt(2)>0?Status.REFUSED:a.getLong(0)==0?Status.OPEN:a.getInt(1)>0?Status.SENT:Status.SAVED_HERE;
            }
        });
    }

    // ---- the queue, for LiftUploader

    private static boolean loose(SQLiteDatabase d,String activity) throws JSONException {
        List<String> start=strings(d,"SELECT body FROM outbox WHERE activity=? AND kind='start'",activity);
        return !start.isEmpty() && LiftPayload.loose(new JSONObject(start.get(0)));
    }
    /** People with something to send, oldest first. Simulated weight never reaches the household's own store. */
    static List<String> toSend(Context c) {
        return on(()->{
            SQLiteDatabase d=open(c);
            // A refused workout gets another chance after each start of the app: the server may be a newer one.
            if(!awake){d.execSQL("UPDATE activity SET blocked=0,again=again&"+ANEW+" WHERE sent=0");awake=true;}
            return strings(d,"SELECT o.activity FROM outbox o JOIN activity a ON a.id=o.activity JOIN workout w ON w.id=a.workout "
                    +"WHERE o.state=0 AND a.blocked=0"+(HouseholdEndpoint.EMULATOR?"":" AND w.simulated=0")
                    +" GROUP BY o.activity ORDER BY MIN(o.seq)");
        });
    }
    static boolean running(Context c){return on(()->!running(open(c)).isEmpty());}
    /** The oldest request of this person. Null = none, or it waits for one of the partner's. */
    static Item next(Context c,String activity) {
        return on(()->{
            try(Cursor o=open(c).rawQuery("SELECT o.seq,o.kind,o.key,o.body,a.uid,a.profile,(SELECT COUNT(*) FROM outbox n JOIN activity b "
                    +"ON b.id=n.activity WHERE n.seq=o.needs AND n.state=0 AND b.blocked=0) FROM outbox o JOIN activity a ON a.id=o.activity "
                    +"WHERE o.activity=? AND o.state=0 AND a.blocked=0 ORDER BY o.seq LIMIT 1",new String[]{activity})) {
                if(!o.moveToFirst() || o.getInt(6)>0)return null;
                Item i=new Item();
                i.activity=activity;i.seq=o.getLong(0);i.kind=o.getString(1);i.key=o.getString(2);i.body=o.getString(3);
                i.uid=o.getString(4);i.profile=o.getString(5);
                // A workout can become a free lift after this was written. That one names a set when it is lifted, not before.
                if(("info".equals(i.kind) || "set".equals(i.kind)) && loose(open(c),activity)) {
                    if("info".equals(i.kind))i.body=LiftPayload.freed(i.object()).toString();
                    else i.info=LiftPayload.freed(new JSONObject(strings(open(c),"SELECT info FROM row WHERE id=?",i.key).get(0)));
                }
                return i;
            }
        });
    }
    /** The server has it, or does not need it. True when this was the last one of a finished workout. */
    static boolean sent(Context c,Item i) {
        return on(()->{
            SQLiteDatabase d=open(c);
            boolean[] last={false};
            within(d,()->{
                d.execSQL("UPDATE outbox SET state=1 WHERE seq=?",new Object[]{i.seq});
                last[0]=complete(d,i.activity);
            });
            return last[0];
        });
    }
    /** Counts the answers "not now". */
    static long tried(Context c,Item i) {
        return on(()->{
            SQLiteDatabase d=open(c);
            d.execSQL("UPDATE outbox SET tries=tries+1 WHERE seq=?",new Object[]{i.seq});
            return number(d,"SELECT tries FROM outbox WHERE seq=CAST(? AS INTEGER)",""+i.seq);
        });
    }
    /** The server shows the finished workout as we have it. */
    static void allSent(Context c,String activity) {
        on(()->{
            SQLiteDatabase d=open(c);
            within(d,()->{
                d.execSQL("UPDATE outbox SET state=1 WHERE activity=?",new Object[]{activity});
                complete(d,activity);
            });
            return null;
        });
    }
    // The start of this item, or the one that waits for this join, in another form. False when it has that form already.
    static boolean mended(Context c,Item i){return change(c,i,LiftPayload::mended);}
    static boolean alone(Context c,Item i){return change(c,i,LiftPayload::alone);}
    static boolean ordinary(Context c,Item i){return change(c,i,(start,w)->LiftPayload.ordinary(start));}
    static boolean loosened(Context c,Item i){return change(c,i,(start,w)->LiftPayload.loosened(start));}
    /** The server refused this join: his start has a row for every set of the recipe. */
    static void whole(Context c,Item i) throws JSONException {
        String join=i.object().put("refused",true).toString();
        on(()->open(c).update("outbox",values("body",join),"seq="+i.seq,null));
        change(c,i,(start,w)->LiftPayload.whole(start,w)!=null);
    }
    /** Names the partner again. other = the way that does not fit what we know about his joining: a reply can have been lost. */
    static boolean together(Context c,Item i,boolean other) {
        List<String> join=on(()->strings(open(c),"SELECT j.body FROM outbox j JOIN outbox s ON s.needs=j.seq WHERE s.seq=? AND j.kind='join'",""+i.seq));
        if(join.isEmpty())return !other && change(c,i,(start,w)->LiftPayload.together(start,w,null));
        return change(c,i,(start,w)->{
            JSONObject o=new JSONObject(join.get(0));
            List<String> done=new ArrayList<>();
            for(int k=0;k<o.getJSONArray("doneSetIds").length();k++)done.add(o.getJSONArray("doneSetIds").getString(k));
            return LiftPayload.together(start,w,o.optBoolean("refused")!=other?null:done);
        });
    }
    static Workout workout(Context c,String activity){return on(()->workoutOf(open(c),activity));}
    private interface Change {boolean to(JSONObject start,Workout w) throws JSONException;}
    private static boolean change(Context c,Item i,Change change) {
        return on(()->{
            SQLiteDatabase d=open(c);
            String which=("join".equals(i.kind)?"needs":"seq")+"=CAST(? AS INTEGER) AND kind='start'";
            List<String> body=strings(d,"SELECT body FROM outbox WHERE "+which,""+i.seq);
            if(body.isEmpty())return false;
            JSONObject start=new JSONObject(body.get(0));
            String a=start.getString("id");
            Workout w=workoutOf(d,a);
            if(!change.to(start,w))return false;
            d.update("outbox",values("body",start.toString()),which,new String[]{""+i.seq});
            List<String> finish=strings(d,"SELECT body FROM outbox WHERE activity=? AND kind='finish'",a);
            if(!finish.isEmpty())summarize(d,w,java.util.Arrays.asList(w.activityIds).indexOf(a),new JSONObject(finish.get(0)));
            return true;
        });
    }
    static JSONObject recipe(Context c,String activity){return on(()->LiftPayload.recipe(workoutOf(open(c),activity)));}
    /** Stops this person's queue and keeps everything. */
    static void refused(Context c,String activity,String why) {
        on(()->{
            ContentValues v=values("problem",why);
            v.put("blocked",1);
            update(open(c),"activity",v,activity);
            LiftHistory.now(activity,Status.REFUSED);
            return null;
        });
        LiftStore s=live;
        if(s!=null)s.say("Your home server did not take this workout. It is kept on this trainer");
    }
    /** The server does not know this workout any more: send it from the start, once. */
    static boolean again(Context c,String activity) {
        return on(()->{
            SQLiteDatabase d=open(c);
            if((number(d,"SELECT again FROM activity WHERE id=?",activity)&RESENT)>0)return false;
            within(d,()->{
                d.execSQL("UPDATE outbox SET state=0 WHERE activity=?",new Object[]{activity});
                d.execSQL("UPDATE activity SET again=again|"+RESENT+" WHERE id=?",new Object[]{activity});
            });
            return true;
        });
    }
    /** Nobody lifts in this workout any more. */
    static boolean over(Context c,String activity) {
        return on(()->number(open(c),"SELECT w.ended FROM workout w JOIN activity a ON a.workout=w.id WHERE a.id=?",activity)>0);
    }
    /** The last resort for a workout that is over: everything once more under a new id, as a free lift with the plan's name. What
     *  the server has under the old id is closed there as unused. server = its time when its clock was behind ours, else 0.
     *  False when this was done before. */
    static boolean anew(Context c,String old,long server) {
        return on(()->{
            SQLiteDatabase d=open(c);
            if((number(d,"SELECT again FROM activity WHERE id=?",old)&ANEW)>0)return false;
            Workout w=workoutOf(d,old);
            String now=LiftPayload.name(old+"/anew");
            within(d,()->{
                // Both ids are UUIDs, which are nowhere by chance.
                for(String[] text:new String[][]{{"outbox","body","activity"},{"row","info","activity"},{"activity","summary","id"}})
                    d.execSQL("UPDATE "+text[0]+" SET "+text[1]+"=REPLACE("+text[1]+",?,?) WHERE "+text[2]+"=?",new Object[]{old,now,old});
                d.execSQL("UPDATE workout SET session=REPLACE(session,?,?) WHERE id=?",new Object[]{old,now,w.sessionId});
                for(String table:new String[]{"outbox","row","heart"})d.execSQL("UPDATE "+table+" SET activity=? WHERE activity=?",new Object[]{now,old});
                d.execSQL("UPDATE activity SET waits=? WHERE waits=?",new Object[]{now,old});
                d.execSQL("UPDATE activity SET id=?,again=again|"+ANEW+" WHERE id=?",new Object[]{now,old});
                d.execSQL("UPDATE outbox SET state=0,needs=0 WHERE activity=? AND kind NOT IN ('timeline','join','unused')",new Object[]{now});
                for(String start:strings(d,"SELECT body FROM outbox WHERE activity=? AND kind='start'",now)) {
                    JSONObject o=new JSONObject(start);
                    LiftPayload.loosened(o);
                    d.update("outbox",values("body",o.put("workoutSessionId",now).toString()),"activity=? AND kind='start'",new String[]{now});
                }
                queue(d,now,"unused",old,"",0);
                if(server>0)d.execSQL("UPDATE activity SET shift=? WHERE id=?",new Object[]{last(d,now)-server,now});
            });
            LiftHistory.renamed(old,now);
            shown(d,now);
            return true;
        });
    }
    /** The times of this request as the server's clock would have shown them. server = its time now, 0 = not known. */
    static void timed(Context c,Item i,long server) {
        i.body=on(()->{
            SQLiteDatabase d=open(c);
            String a=i.activity;
            if(server>0 && number(d,"SELECT shift IS NULL FROM activity WHERE id=?",a)>0) {
                // Once for the whole workout, and the same for both people. One that is on its way already stays as it began.
                String pair="SELECT %s FROM activity WHERE workout=(SELECT workout FROM activity WHERE id=?)";
                boolean on=number(d,"SELECT COUNT(*) FROM outbox WHERE activity=? AND kind='start' AND state=1",a)>0;
                long shift=on?0:number(d,String.format(pair,"COUNT(shift)"),a)>0?number(d,String.format(pair,"MAX(shift)"),a):ahead(d,a,server);
                d.execSQL("UPDATE activity SET shift=? WHERE id=?",new Object[]{shift,a});
                if(shift!=0)shown(d,a);
            }
            return LiftPayload.moved(i.body,number(d,"SELECT shift FROM activity WHERE id=?",a));
        });
    }
    /** The server says that this start has not come yet, so our clock is not what we took it for: the workout ended, or is, now. */
    static boolean earlier(Context c,Item i,long server) {
        return on(()->{
            SQLiteDatabase d=open(c);
            long shift=last(d,i.activity)-server;
            if(server<=0 || shift<=number(d,"SELECT shift FROM activity WHERE id=?",i.activity))return false;
            d.execSQL("UPDATE activity SET shift=? WHERE id=?",new Object[]{shift,i.activity});
            shown(d,i.activity);
            return true;
        });
    }
    /** How long until the server's clock has reached everything that was lifted. */
    static long early(Context c,String activity,long server) {
        return on(()->last(open(c),activity)-number(open(c),"SELECT shift FROM activity WHERE id=?",activity)-server);
    }
    /** What the finish of this workout says, as it is sent; null while it is open. */
    static JSONObject finish(Context c,String activity) {
        return on(()->{
            SQLiteDatabase d=open(c);
            List<String> body=strings(d,"SELECT body FROM outbox WHERE kind='finish' AND activity=?",activity);
            return body.isEmpty()?null:new JSONObject(LiftPayload.moved(body.get(0),number(d,"SELECT shift FROM activity WHERE id=?",activity)));
        });
    }

    /** By how much the clock this workout was lifted with is ahead of the server's. The time since it was lifted is known as long as
     *  the trainer was not switched off; after that only what cannot be is put right. */
    private static long ahead(SQLiteDatabase d,String activity,long server) {
        long off=0;
        try(Cursor c=d.rawQuery("SELECT w.steady,w.boot,w.began FROM workout w JOIN activity a ON a.workout=w.id WHERE a.id=?",new String[]{activity})) {
            c.moveToFirst();
            if(!c.isNull(0) && !WorkoutClock.boot().isEmpty() && WorkoutClock.boot().equals(c.getString(1)))
                off=c.getLong(0)+SystemClock.elapsedRealtime()-server;
            else if(last(d,activity)>server || c.getLong(2)<BORN)off=last(d,activity)-server;
        }
        return Math.abs(off)<NEAR_MS?0:off;
    }
    private static long last(SQLiteDatabase d,String activity) {
        return number(d,"SELECT MAX(w.began,a.ended,IFNULL((SELECT MAX(ended) FROM row WHERE activity=a.id),0),IFNULL((SELECT MAX(at) FROM heart "
                +"WHERE activity=a.id),0)) FROM activity a JOIN workout w ON w.id=a.workout WHERE a.id=?",activity);
    }
    /** The page that shows this workout reads it again. */
    private static void shown(SQLiteDatabase d,String activity) {
        LiftHistory.Done now=LiftHistory.known(activity);
        List<String> text=strings(d,"SELECT summary FROM activity WHERE id=?",activity);
        if(now==null || text.isEmpty())return;
        try {now.summary=new JSONObject(LiftPayload.moved(text.get(0),number(d,"SELECT shift FROM activity WHERE id=?",activity)));}
        catch(JSONException damaged){Log.w(TAG,"summary",damaged);}
    }

    // ---- disk thread

    private void write(Job j){DISK.execute(()->run(j));}
    private void run(Job j) {
        waiting.add(j);
        try {
            SQLiteDatabase d=open(app);
            while(!waiting.isEmpty()) {
                Job now=waiting.peek();
                try {within(d,()->{bind(d);watch(d);now.run(d);});}
                catch(JSONException | IllegalStateException wrong) {      // trying again would not help
                    Log.e(TAG,"write",wrong);
                    say("A part of this workout could not be saved");
                }
                waiting.remove();
                beats.clear();burnt.clear();
            }
            told=false;
            settled(app,d);
        } catch(SQLiteException problem) {
            if(!told) {                                        // once, not for every rep
                Log.e(TAG,"write waits",problem);
                say(problem instanceof SQLiteFullException?"The storage of this trainer is full. The workout is not saved yet"
                        :"The workout is not saved yet. Trying again");
            }
            told=true;
            if(!retrying) {
                retrying=true;
                DISK.schedule(()->{retrying=false;run(d->{});},5,TimeUnit.SECONDS);
            }
        }
    }
    private void say(String text){UI.post(()->trouble.journal(text));}

    /** The workout of this store. Without begin() it is the one that was left open. */
    private void bind(SQLiteDatabase d) throws JSONException {
        if(w==null) {
            List<String> open=running(d);
            if(open.isEmpty())throw new IllegalStateException("No open workout");
            w=workout(d,open.get(0));
        } else if(number(d,"SELECT COUNT(*) FROM workout WHERE id=?",w.sessionId)==0) {
            // Now, or again after a damaged file was put aside.
            for(String old:running(d))abandon(d,old);
            ContentValues v=values("id",w.sessionId);
            v.put("session",LiftJson.workout(w).toString());v.put("began",w.beganWallMs);v.put("simulated",w.simulated?1:0);
            v.put("checkpoint",new JSONObject().put("turns",LiftJson.turns(first)).toString());
            v.put("steady",clock);v.put("boot",WorkoutClock.boot());
            d.insertOrThrow("workout",null,v);
            boolean two=w.uids.length>1 && !Guest.among(w.uids);       // beside a guest somebody of the house is saved as if alone
            int one=Guest.is(w.uids[0])?w.uids.length-1:0;
            // The server takes the recipe of both people from this request. It must be there before the partner starts.
            long plan=LiftPayload.free(w.detail)?0:queue(d,activity(d,w,one),"timeline","",
                    new JSONObject().put("recipe",LiftPayload.recipe(w)).put("partner",two?w.uids[1]:null).toString(),0);
            for(int i=0;i<w.uids.length;i++)person(d,w,i,first,two?w.activityIds[1-i]:null,i==one?0:plan,Collections.<String>emptyList());
        }
    }
    private void watch(SQLiteDatabase d) {
        for(long[] b:beats)d.execSQL("INSERT OR IGNORE INTO heart(activity,at,bpm) VALUES(?,?,?)",
                new Object[]{w.activityIds[(int)b[0]],b[1],b[2]});
        for(double[] k:burnt)d.execSQL("UPDATE activity SET kcal=?,kcalAt=? WHERE id=? AND ended=0",
                new Object[]{k[1],(long)k[2],w.activityIds[(int)k[0]]});
    }

    /** One person's row and start. done: the sets before he joined. */
    private static void person(SQLiteDatabase d,Workout w,int lifter,List<LiftTurn> turns,String partner,long needs,List<String> done)
            throws JSONException {
        String a=activity(d,w,lifter);
        boolean free=LiftPayload.free(w.detail);
        Set<String> swapped=new LinkedHashSet<>();
        for(LiftTurn t:turns)if(LiftPayload.row(t,lifter)!=null) {
            insert(d,w,lifter,t,!free && !LiftPayload.swapped(t));
            if(!free && LiftPayload.swapped(t))swapped.add(t.setId);
        }
        List<JSONObject> rows=free?Collections.<JSONObject>emptyList():LiftPayload.plan(w,lifter,turns,done);
        queue(d,a,"start","",LiftPayload.start(w,lifter,rows,partner).toString(),needs);
        // The start is the recipe itself. Movements that were exchanged before it follow like those exchanged during the workout.
        for(LiftTurn t:turns)if(swapped.contains(t.setId) && LiftPayload.row(t,lifter)!=null)planned(d,w,lifter,t,true);
        for(String set:swapped)queue(d,a,"delete",LiftPayload.unplayed(w,lifter,set),"",0);
    }
    private static String activity(SQLiteDatabase d,Workout w,int lifter) {
        ContentValues v=values("id",w.activityIds[lifter]);
        v.put("workout",w.sessionId);v.put("lifter",lifter);v.put("uid",w.uids[lifter]);v.put("profile",w.profileIds[lifter]);
        d.insertWithOnConflict("activity",null,v,SQLiteDatabase.CONFLICT_IGNORE);
        return w.activityIds[lifter];
    }
    private static void insert(SQLiteDatabase d,Workout w,int lifter,LiftTurn t,boolean named) throws JSONException {
        ContentValues v=values("id",t.rows[lifter]);
        v.put("activity",w.activityIds[lifter]);v.put("setId",t.setId);v.put("named",named?1:0);
        v.put("info",LiftPayload.info(w,lifter,t.recipe,t.rows[lifter],t).toString());v.put("face",LiftHistory.face(t).toString());
        d.insertOrThrow("row",null,v);
    }
    /** A row of this turn that the server hears of before its numbers. */
    private static void planned(SQLiteDatabase d,Workout w,int lifter,LiftTurn t,boolean now) throws JSONException {
        String row=t.rows[lifter];
        if(number(d,"SELECT COUNT(*) FROM row WHERE id=?",row)==0)insert(d,w,lifter,t,false);
        if(!now || number(d,"SELECT named FROM row WHERE id=?",row)>0)return;
        queue(d,w.activityIds[lifter],"info",row,strings(d,"SELECT info FROM row WHERE id=?",row).get(0),0);
        d.execSQL("UPDATE row SET named=1 WHERE id=?",new Object[]{row});
    }
    /** Reps write no checkpoint, so the newest one must know the turn that takes the place of a deleted one. */
    private static void renew(SQLiteDatabase d,Workout w,int old,LiftTurn now) throws JSONException {
        List<String> saved=strings(d,"SELECT checkpoint FROM workout WHERE id=? AND checkpoint IS NOT NULL",w.sessionId);
        if(saved.isEmpty())return;
        JSONObject s=new JSONObject(saved.get(0));
        JSONArray turns=s.getJSONArray("turns");
        for(int i=0;i<turns.length();i++)if(turns.getJSONObject(i).getInt("id")==old) {
            turns.put(i,LiftJson.turns(Collections.singletonList(now)).getJSONObject(0));
            if(s.optInt("at")==old)s.put("at",now.id);
            s.put("ids",Math.max(s.optInt("ids"),now.id));
            update(d,"workout",values("checkpoint",s.toString()),w.sessionId);
        }
    }
    private static void gone(SQLiteDatabase d,String activity,String row) {
        if(ended(d,activity))return;                           // what he did stays as he left it
        d.execSQL("DELETE FROM outbox WHERE activity=? AND kind='set' AND key=? AND state=0",new Object[]{activity,row});
        if(number(d,"SELECT COUNT(*) FROM row WHERE id=? AND named=1 AND gone=0",row)>0)queue(d,activity,"delete",row,"",0);
        d.execSQL("UPDATE row SET gone=1 WHERE id=?",new Object[]{row});
    }
    /** False when somebody's workout is over and with the server, so that his set cannot go there any more. */
    private static boolean measured(SQLiteDatabase d,Workout w,LiftTurn t,List<String> records) throws JSONException {
        boolean all=true;
        if(t.parts.isEmpty())return true;
        for(int i=0;i<w.activityIds.length;i++) {
            String row=LiftPayload.row(t,i),a=w.activityIds[i];
            if(row==null)continue;
            long over=number(d,"SELECT ended FROM activity WHERE id=?",a);
            if(over>0) {
                // The session never lifts for somebody who left. Should it happen all the same, the set still belongs to him.
                if(number(d,"SELECT COUNT(*) FROM outbox WHERE activity=? AND kind='finish' AND state=0",a)==0){all=false;continue;}
                d.execSQL("DELETE FROM outbox WHERE activity=? AND state=0 AND kind IN ('finish','calories','heart-rates','heart-rate-values')",new Object[]{a});
                d.execSQL("UPDATE activity SET ended=0,reason=NULL WHERE id=?",new Object[]{a});
            }
            planned(d,w,i,t,true);
            // The start has the plan's percentage. What was lifted says its own, for the next weight.
            JSONObject info=new JSONObject(strings(d,"SELECT info FROM row WHERE id=?",row).get(0)),own=LiftPayload.lifted(info,t);
            if(own.getInt("weightPercentage")!=info.getInt("weightPercentage")) {
                update(d,"row",values("info",own.toString()),row);
                queue(d,a,"info",row,own.toString(),0);
            }
            List<String> side=strings(d,"SELECT spotter FROM row WHERE "+MINE+" AND setId=? AND id<>? AND spotter IS NOT NULL",a,t.setId,row);
            JSONObject body=LiftPayload.set(t,row,w.beganWallMs,side.isEmpty()?-1:LiftPayload.spotter(side.get(0)),records);
            List<String> said=strings(d,"SELECT cues FROM row WHERE id=?",row);
            if(!said.isEmpty())body.put("triggeredFeedback",new JSONArray(said.get(0)));
            ContentValues v=values("body",body.toString());
            v.put("spotter",body.getString("spotterMode"));v.put("ended",t.parts.get(t.parts.size()-1).endWallMs);
            update(d,"row",v,row);
            // The newest version wins on the server, so an older one must not arrive later.
            d.execSQL("DELETE FROM outbox WHERE activity=? AND kind='set' AND key=? AND state=0",new Object[]{a,row});
            queue(d,a,"set",row,body.toString(),0);
            if(over>0)close(d,w,i,over,null);
        }
        return all;
    }

    /** A coaching cue of this set. It may come before the set is saved or after. */
    private static void noted(SQLiteDatabase d,Workout w,int lifter,LiftTurn t,JSONObject cue,long at) throws JSONException {
        String row=t.rows[lifter],a=w.activityIds[lifter];
        if(ended(d,a))return;
        if(number(d,"SELECT COUNT(*) FROM row WHERE id=?",row)==0)insert(d,w,lifter,t,false);
        List<String> before=strings(d,"SELECT cues FROM row WHERE id=?",row),body=strings(d,"SELECT body FROM row WHERE id=?",row);
        JSONArray all=before.isEmpty()?new JSONArray():new JSONArray(before.get(0));
        JSONObject one=LiftPayload.cue(cue,row,t.movementId,w.uids[lifter],all.length(),at);
        if(one==null || all.length()>=LiftPayload.MOST_CUES)return;
        for(int i=0;i<all.length();i++)if(all.getJSONObject(i).getString("id").equals(one.getString("id")))return;
        ContentValues v=values("cues",all.put(one).toString());
        if(!body.isEmpty()) {
            String now=new JSONObject(body.get(0)).put("triggeredFeedback",all).toString();
            v.put("body",now);
            d.execSQL("DELETE FROM outbox WHERE activity=? AND kind='set' AND key=? AND state=0",new Object[]{a,row});
            queue(d,a,"set",row,now,0);
        }
        update(d,"row",v,row);
    }

    private static void close(SQLiteDatabase d,Workout w,int lifter,long end,String reason) throws JSONException {
        String a=w.activityIds[lifter];
        if(ended(d,a))return;
        List<JSONObject> infos=new ArrayList<>(),sets=new ArrayList<>();
        for(JSONObject[] s:sets(d,a)){infos.add(s[0]);sets.add(s[1]);}
        end=Math.max(Math.max(end,w.beganWallMs),number(d,"SELECT IFNULL(MAX(ended),0) FROM row WHERE "+MINE,a));
        long ran=end-w.beganWallMs;
        List<String> saved=strings(d,"SELECT checkpoint FROM workout WHERE id=?",w.sessionId);
        if(!saved.isEmpty()) {                                 // pauses do not count
            try {
                JSONObject s=new JSONObject(saved.get(0));
                if(s.has("ran"))ran=s.getLong("ran")+Math.max(end-s.optLong("wall",end),0);
            } catch(JSONException damaged){Log.w(TAG,"pauses",damaged);}
        }
        JSONObject done=LiftPayload.finish(w.beganWallMs,end,ran,reason,infos,sets);
        // The partner who joined can only start on the server while this workout is open there.
        long mate=number(d,"SELECT IFNULL(MAX(o.seq),0) FROM outbox o JOIN activity a ON a.waits=o.activity WHERE a.id=? AND o.kind='start'",a);
        queue(d,a,"finish","",done.toString(),mate);
        if(!done.getBoolean("discarded"))watched(d,w,a,end);
        summarize(d,w,lifter,done);
        ContentValues v=values("reason",done.has("discardReason")?done.getString("discardReason"):null);
        v.put("ended",end);
        update(d,"activity",v,a);
        if(Guest.is(w.uids[lifter]))complete(d,a);             // nothing of it goes anywhere
        if(number(d,"SELECT COUNT(*) FROM activity WHERE workout=? AND ended=0",w.sessionId)>0)return;
        v=values("checkpoint",null);
        v.put("ended",end);
        update(d,"workout",v,w.sessionId);
        d.execSQL("DELETE FROM rep WHERE workout=?",new Object[]{w.sessionId});       // they are in the rows now
    }
    /** What the last page and the history show, kept when everything else has been sent and forgotten. */
    private static void summarize(SQLiteDatabase d,Workout w,int lifter,JSONObject finish) throws JSONException {
        if(finish.getBoolean("discarded"))return;
        String a=w.activityIds[lifter];
        List<String> kcal=strings(d,"SELECT body FROM outbox WHERE activity=? AND kind='calories'",a);
        List<String> heart=strings(d,"SELECT body FROM outbox WHERE activity=? AND kind='heart-rates'",a);
        List<long[]> beats=new ArrayList<>();
        try(Cursor h=d.rawQuery("SELECT at,bpm FROM heart WHERE activity=? ORDER BY at",new String[]{a})) {
            while(h.moveToNext())beats.add(new long[]{h.getLong(0),h.getLong(1)});
        }
        List<LiftHistory.Row> rows=new ArrayList<>();
        Set<String> known=new HashSet<>(strings(d,"SELECT key FROM outbox WHERE activity=? AND kind='delete'",a));
        String lifted=loose(d,a) && !LiftPayload.free(w.detail)?" AND body IS NOT NULL":"";       // the server knows of no others then
        try(Cursor r=d.rawQuery("SELECT info,face,body FROM row WHERE "+MINE+lifted+" ORDER BY body IS NULL,ended",new String[]{a})) {
            while(r.moveToNext()) {
                JSONObject info=new JSONObject(r.getString(0));
                known.add(info.getString("id"));
                rows.add(new LiftHistory.Row(info,r.isNull(1)?new JSONObject():new JSONObject(r.getString(1)),r.isNull(2)?null:new JSONObject(r.getString(2))));
            }
        }
        // A start that had to name the sets before he joined as well: the server counts them as missed.
        for(String start:strings(d,"SELECT body FROM outbox WHERE activity=? AND kind='start'",a)) {
            JSONArray plan=new JSONObject(start).getJSONArray("workoutSetActivity");
            for(int i=0;i<plan.length();i++)if(known.add(plan.getJSONObject(i).getString("id")))
                rows.add(new LiftHistory.Row(plan.getJSONObject(i),new JSONObject(),null));
        }
        JSONObject all=LiftHistory.summary(w,lifter,finish,rows,kcal.isEmpty()?null:new JSONObject(kcal.get(0)),
                LiftHistory.heart(heart.isEmpty()?null:new JSONObject(heart.get(0)),beats,a));
        if(kcal.isEmpty())try(Cursor k=d.rawQuery("SELECT kcal,kcalAt FROM activity WHERE id=? AND kcal>0",new String[]{a})) {
            if(k.moveToFirst())all.put("watchPart",new JSONObject().put("kcal",k.getDouble(0)).put("until",LiftPayload.utc(k.getLong(1))));     // it went away before the end: Burn
        }
        update(d,"activity",values("summary",all.toString()),a);
        shown(d,a);
    }
    /** The same for a workout saved by 0.14.0, which kept no names of movements and forgot the finish once it was sent. */
    private static void summarize(Context c,SQLiteDatabase d,String activity) throws JSONException {
        Workout w=workoutOf(d,activity);
        int lifter=java.util.Arrays.asList(w.activityIds).indexOf(activity);
        java.util.Map<String,JSONObject> movements=null;
        try(Cursor r=d.rawQuery("SELECT id,info FROM row WHERE activity=? AND face IS NULL",new String[]{activity})) {
            while(r.moveToNext()) {
                if(movements==null)movements=FreeLift.open(Recipes.movements(c));
                JSONObject m=movements.get(new JSONObject(r.getString(1)).getString("movementId")),on=m==null?null:m.optJSONObject("onMachineInfo");
                JSONObject face=new JSONObject().put("name",m==null?"Movement":m.optString("name","Movement").trim()).put("on",m!=null && m.optBoolean("onMachine"))
                        .put("counts",m!=null && m.optBoolean("countReps",true)).put("alt",m!=null && m.optBoolean("isAlternating"))
                        .put("bar",on!=null && "StraightBar".equals(on.optString("accessory")));
                update(d,"row",values("face",face.toString()),r.getString(0));
            }
        }
        List<String> finish=strings(d,"SELECT body FROM outbox WHERE kind='finish' AND activity=?",activity);
        JSONObject end;
        if(!finish.isEmpty())end=new JSONObject(finish.get(0));
        else {
            List<JSONObject> infos=new ArrayList<>(),sets=new ArrayList<>();
            for(JSONObject[] s:sets(d,activity)){infos.add(s[0]);sets.add(s[1]);}
            long at=number(d,"SELECT ended FROM activity WHERE id=?",activity);
            end=LiftPayload.finish(w.beganWallMs,at,at-w.beganWallMs,null,infos,sets);
        }
        summarize(d,w,lifter,end);
    }
    /** Calories and heart rate, only what the watch measured. */
    private static void watched(SQLiteDatabase d,Workout w,String a,long end) throws JSONException {
        try(Cursor k=d.rawQuery("SELECT kcal FROM activity WHERE id=? AND kcalAt>=?",new String[]{a,""+(end-180000)})) {
            JSONObject kcal=k.moveToFirst()?LiftPayload.calories(k.getDouble(0)):null;
            if(kcal!=null)queue(d,a,"calories","",kcal.toString(),0);
        }
        String[] range={a,""+w.beganWallMs,""+end};
        try(Cursor h=d.rawQuery("SELECT COUNT(*),SUM(bpm),MIN(bpm),MAX(bpm) FROM heart WHERE activity=? AND at BETWEEN CAST(? AS INTEGER) "
                +"AND CAST(? AS INTEGER)",range)) {
            h.moveToFirst();
            if(h.getLong(0)==0)return;
            queue(d,a,"heart-rates","",LiftPayload.heart(h.getLong(0),h.getLong(1),h.getInt(2),h.getInt(3)).toString(),0);
        }
        JSONArray some=new JSONArray();
        try(Cursor h=d.rawQuery("SELECT at,bpm FROM heart WHERE activity=? AND at BETWEEN CAST(? AS INTEGER) AND CAST(? AS INTEGER) "
                +"ORDER BY at",range)) {
            while(h.moveToNext()) {
                some.put(LiftPayload.beat(h.getLong(0),h.getInt(1)));
                if(some.length()<LiftPayload.SAMPLES && !h.isLast())continue;
                queue(d,a,"heart-rate-values","",some.toString(),0);
                some=new JSONArray();
            }
        }
    }

    /** Ends a workout nobody goes on with, at its last set. Reps that never became a set become one first. */
    private static void abandon(SQLiteDatabase d,String id) throws JSONException {
        Workout w;
        try {w=workout(d,id);}
        catch(JSONException damaged) {                         // it must not keep the next workout from being saved
            Log.e(TAG,"open workout",damaged);
            d.execSQL("UPDATE workout SET ended=began+1 WHERE id=?",new Object[]{id});
            d.execSQL("UPDATE activity SET ended=1,reason='Damaged',blocked=1 WHERE workout=? AND ended=0",new Object[]{id});
            return;
        }
        try {
            JSONObject session=read(d,id).session,cut=session.optJSONObject("partial");
            for(LiftTurn t:LiftJson.turns(session.getJSONArray("turns"))) {
                boolean more=cut!=null && cut.getInt("turn")==t.id;
                if(more)t.parts.add(RepCounter.sum(LiftJson.reps(cut.getJSONArray("reps")),t.spec,t.rules,t.reps(),SetResult.End.LOST));
                boolean stored=true;
                for(String row:t.rows)if(row!=null)stored&=number(d,"SELECT COUNT(*) FROM row WHERE id=? AND (body IS NOT NULL OR gone=1)",row)>0;
                if(more || !stored)measured(d,w,t,Collections.<String>emptyList());
            }
        } catch(JSONException | IllegalArgumentException damaged){Log.w(TAG,"last set",damaged);}      // the stored rows still count
        for(int i=0;i<w.uids.length;i++) {
            boolean any=number(d,"SELECT COUNT(*) FROM row WHERE "+MINE+" AND body IS NOT NULL AND info NOT LIKE ?",
                    w.activityIds[i],"%\"movementId\":\""+LiftPayload.REST+"\"%")>0;
            close(d,w,i,0,any?null:"NoCompletedSets");
        }
    }

    private static Workout workoutOf(SQLiteDatabase d,String activity) throws JSONException {
        return workout(d,strings(d,"SELECT workout FROM activity WHERE id=?",activity).get(0));
    }
    private static Workout workout(SQLiteDatabase d,String id) throws JSONException {
        return LiftJson.workout(new JSONObject(strings(d,"SELECT session FROM workout WHERE id=?",id).get(0)));
    }
    private static Open read(SQLiteDatabase d,String id) throws JSONException {
        Open o=new Open();
        o.workout=workout(d,id);
        o.session=new JSONObject(strings(d,"SELECT checkpoint FROM workout WHERE id=?",id).get(0)).put("workout",LiftJson.workout(o.workout));
        JSONArray turns=o.session.getJSONArray("turns");
        o.session.remove("partial");
        for(int i=0;i<turns.length();i++) {
            JSONObject t=turns.getJSONObject(i);
            List<String> reps=strings(d,"SELECT json FROM rep WHERE workout=? AND turn=CAST(? AS INTEGER) ORDER BY number",id,""+t.getInt("id"));
            JSONArray parts=t.getJSONArray("parts"),rest=new JSONArray();
            int n=0;
            for(int p=0;p<parts.length();p++) {
                JSONArray own=new JSONArray();
                for(int k=parts.getJSONObject(p).getInt("count");k>0 && n<reps.size();k--)own.put(new JSONObject(reps.get(n++)));
                parts.getJSONObject(p).put("reps",own);
            }
            while(n<reps.size())rest.put(new JSONObject(reps.get(n++)));
            if(rest.length()>0)o.session.put("partial",new JSONObject().put("turn",t.getInt("id")).put("reps",rest));
        }
        o.turns=LiftJson.turns(turns);
        // A kill between two people's ends: he whose workout is over has left.
        JSONArray away=o.session.optJSONArray("gone"),gone=new JSONArray();
        for(int i=0;i<o.workout.activityIds.length;i++)gone.put(away!=null && away.optBoolean(i) || ended(d,o.workout.activityIds[i]));
        o.session.put("gone",gone);
        return o;
    }
    /** Somebody goes on with it, perhaps after the trainer was off. */
    private static void resumed(SQLiteDatabase d,String id,long last) {
        String boot=WorkoutClock.boot();
        boolean same=!boot.isEmpty() && boot.equals(strings(d,"SELECT IFNULL(boot,'') FROM workout WHERE id=?",id).get(0));
        d.execSQL("UPDATE workout SET steady=?,boot=? WHERE id=?",
                new Object[]{WorkoutClock.goOn(number(d,"SELECT steady FROM workout WHERE id=?",id),same,last),boot,id});
    }
    /** When something was last written about this workout. */
    private static long touched(SQLiteDatabase d,String id) throws JSONException {
        long at=number(d,"SELECT MAX(began,IFNULL((SELECT MAX(r.ended) FROM row r JOIN activity a ON a.id=r.activity WHERE a.workout=w.id),0)) "
                +"FROM workout w WHERE id=?",id);
        List<String> saved=strings(d,"SELECT checkpoint FROM workout WHERE id=?",id);
        if(!saved.isEmpty())at=Math.max(at,new JSONObject(saved.get(0)).optLong("wall"));
        List<String> rep=strings(d,"SELECT json FROM rep WHERE workout=? ORDER BY rowid DESC LIMIT 1",id);
        return rep.isEmpty()?at:Math.max(at,new JSONObject(rep.get(0)).optLong("endWallMs"));
    }
    private static List<String> running(SQLiteDatabase d){return strings(d,"SELECT id FROM workout WHERE ended=0 ORDER BY began DESC");}
    private static boolean ended(SQLiteDatabase d,String activity){return number(d,"SELECT ended FROM activity WHERE id=?",activity)>0;}
    /** Info and numbers of every measured row, in the order they were lifted. */
    private static List<JSONObject[]> sets(SQLiteDatabase d,String activity) throws JSONException {
        List<JSONObject[]> all=new ArrayList<>();
        try(Cursor c=d.rawQuery("SELECT info,body FROM row WHERE "+MINE+" AND body IS NOT NULL ORDER BY ended",new String[]{activity})) {
            while(c.moveToNext())all.add(new JSONObject[]{new JSONObject(c.getString(0)),new JSONObject(c.getString(1))});
        }
        return all;
    }

    /** needs: a request of the partner that has to be answered first. */
    private static long queue(SQLiteDatabase d,String activity,String kind,String key,String body,long needs) {
        if(number(d,"SELECT COUNT(*) FROM activity WHERE id=? AND uid LIKE '"+Guest.ID+"%'",activity)>0)return 0;     // a guest stays here
        ContentValues v=values("activity",activity);
        v.put("kind",kind);v.put("key",key);v.put("body",body);v.put("needs",needs);
        fresh=true;
        return d.insertOrThrow("outbox",null,v);
    }
    /** Nothing left of a finished workout: its requests go, its rows stay for Ghost. */
    private static boolean complete(SQLiteDatabase d,String activity) {
        if(!ended(d,activity) || number(d,"SELECT COUNT(*) FROM outbox WHERE activity=? AND state=0",activity)>0)return false;
        d.execSQL("UPDATE activity SET sent=1 WHERE id=?",new Object[]{activity});
        LiftHistory.now(activity,Status.SENT);
        d.execSQL("DELETE FROM outbox WHERE activity=?",new Object[]{activity});
        d.execSQL("DELETE FROM heart WHERE activity=?",new Object[]{activity});
        // The home server has them for good. Here the newest are enough.
        String old="SELECT a.id FROM activity a WHERE a.workout IN (SELECT w.id FROM workout w WHERE w.ended>0 AND NOT EXISTS (SELECT 1 FROM "
                +"activity b WHERE b.workout=w.id AND b.sent=0) ORDER BY w.ended DESC LIMIT -1 OFFSET "+KEPT+")";
        for(String id:strings(d,old)) {
            d.execSQL("DELETE FROM row WHERE activity=?",new Object[]{id});
            // Nothing else knows for good that a workout was simulated.
            d.execSQL("DELETE FROM activity WHERE id=? AND workout IN (SELECT id FROM workout WHERE simulated=0)",new Object[]{id});
        }
        d.execSQL("DELETE FROM workout WHERE ended>0 AND id NOT IN (SELECT workout FROM activity)");
        return true;
    }

    /** After a commit: the marker file, and the uploader if there is something new. */
    private static void settled(Context app,SQLiteDatabase d) {
        boolean open=!running(d).isEmpty();
        if(!open)WorkoutClock.release(number(d,"SELECT steady FROM workout ORDER BY ended DESC LIMIT 1"));
        if(marked==null || marked!=open) {
            File f=new File(app.getFilesDir(),MARKER);
            if(!open)f.delete();
            else try(FileOutputStream out=new FileOutputStream(f)){out.write((System.currentTimeMillis()+"\n").getBytes("US-ASCII"));}
            catch(IOException full){Log.w(TAG,"marker",full);}
            marked=open;
        }
        if(!fresh)return;
        fresh=false;
        UI.post(()->RecordingQueue.saved((Application)app));
    }

    private interface Work {void run() throws JSONException;}
    private static void within(SQLiteDatabase d,Work work) throws JSONException {
        d.beginTransaction();
        try {work.run();d.setTransactionSuccessful();}
        finally {d.endTransaction();}
    }
    private static <T> T on(Callable<T> work) {
        try {return DISK.submit(work).get();}
        catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}
        catch(ExecutionException e){throw new IllegalStateException("Saved workouts cannot be read",e.getCause());}
    }
    private static SQLiteDatabase open(Context c) {
        if(helper==null)helper=new Db(c.getApplicationContext());
        return helper.getWritableDatabase();
    }
    private static List<LiftTurn> copies(List<LiftTurn> turns) {
        List<LiftTurn> all=new ArrayList<>(turns.size());
        for(LiftTurn t:turns)all.add(LiftJson.copy(t));
        return all;
    }
    private static ContentValues values(String key,String value){ContentValues v=new ContentValues();v.put(key,value);return v;}
    private static void update(SQLiteDatabase d,String table,ContentValues v,String id){d.update(table,v,"id=?",new String[]{id});}
    private static long number(SQLiteDatabase d,String sql,String... args) {
        try(Cursor c=d.rawQuery(sql,args)){return c.moveToFirst()?c.getLong(0):0;}
    }
    private static List<String> strings(SQLiteDatabase d,String sql,String... args) {
        List<String> all=new ArrayList<>();
        try(Cursor c=d.rawQuery(sql,args)){while(c.moveToNext())if(!c.isNull(0))all.add(c.getString(0));}
        return all;
    }

    private static final class Db extends SQLiteOpenHelper {
        Db(Context c){super(c,"lift.db",null,3,Db::aside);setWriteAheadLoggingEnabled(true);}
        /** Android deletes a damaged file. This one may be the only copy of a workout, so it is put aside. */
        private static void aside(SQLiteDatabase broken) {
            String path=broken.getPath(),to=path+".damaged-"+System.currentTimeMillis();
            Log.e(TAG,"damaged, kept as "+to);
            try {broken.close();}catch(SQLiteException ignored){ /* it is damaged */ }
            for(String tail:new String[]{"","-wal","-shm"})new File(path+tail).renameTo(new File(to+tail));
        }
        @Override public void onCreate(SQLiteDatabase d) {
            d.execSQL("CREATE TABLE workout(id TEXT PRIMARY KEY,session TEXT NOT NULL,checkpoint TEXT,began INTEGER NOT NULL,"
                    +"ended INTEGER NOT NULL DEFAULT 0,simulated INTEGER NOT NULL,steady INTEGER,boot TEXT)");
            d.execSQL("CREATE TABLE activity(id TEXT PRIMARY KEY,workout TEXT NOT NULL,lifter INTEGER NOT NULL,uid TEXT NOT NULL,"
                    +"profile TEXT NOT NULL,ended INTEGER NOT NULL DEFAULT 0,reason TEXT,kcal REAL NOT NULL DEFAULT 0,"
                    +"kcalAt INTEGER NOT NULL DEFAULT 0,waits TEXT,sent INTEGER NOT NULL DEFAULT 0,blocked INTEGER NOT NULL DEFAULT 0,"
                    +"again INTEGER NOT NULL DEFAULT 0,problem TEXT,summary TEXT,shift INTEGER)");
            d.execSQL("CREATE TABLE row(id TEXT PRIMARY KEY,activity TEXT NOT NULL,setId TEXT NOT NULL,info TEXT NOT NULL,body TEXT,"
                    +"spotter TEXT,ended INTEGER NOT NULL DEFAULT 0,named INTEGER NOT NULL DEFAULT 0,gone INTEGER NOT NULL DEFAULT 0,"
                    +"face TEXT,cues TEXT)");
            d.execSQL("CREATE INDEX row_activity ON row(activity)");
            d.execSQL("CREATE TABLE rep(workout TEXT NOT NULL,turn INTEGER NOT NULL,number INTEGER NOT NULL,json TEXT NOT NULL,"
                    +"PRIMARY KEY(workout,turn,number))");
            d.execSQL("CREATE TABLE outbox(seq INTEGER PRIMARY KEY AUTOINCREMENT,activity TEXT NOT NULL,kind TEXT NOT NULL,key TEXT NOT NULL,"
                    +"body TEXT NOT NULL,needs INTEGER NOT NULL DEFAULT 0,state INTEGER NOT NULL DEFAULT 0,tries INTEGER NOT NULL DEFAULT 0)");
            d.execSQL("CREATE INDEX outbox_activity ON outbox(activity,state)");
            d.execSQL("CREATE TABLE heart(activity TEXT NOT NULL,at INTEGER NOT NULL,bpm INTEGER NOT NULL,PRIMARY KEY(activity,at)) WITHOUT ROWID");
        }
        /** Only new columns: whatever 0.14.0 saved, sent or not, stays as it is. */
        @Override public void onUpgrade(SQLiteDatabase d,int from,int to) {
            if(from<2) {
                d.execSQL("ALTER TABLE activity ADD COLUMN summary TEXT");
                d.execSQL("ALTER TABLE row ADD COLUMN face TEXT");
                d.execSQL("ALTER TABLE row ADD COLUMN cues TEXT");
            }
            if(from<3) {
                d.execSQL("ALTER TABLE workout ADD COLUMN steady INTEGER");
                d.execSQL("ALTER TABLE workout ADD COLUMN boot TEXT");
                d.execSQL("ALTER TABLE activity ADD COLUMN shift INTEGER");
            }
        }
        /** An older version put back keeps working: it never looks at the columns it does not know. */
        @Override public void onDowngrade(SQLiteDatabase d,int from,int to){}
    }
}
