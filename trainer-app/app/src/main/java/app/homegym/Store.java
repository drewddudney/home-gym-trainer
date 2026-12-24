package app.homegym;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import app.homegym.Model.Entry;
import app.homegym.Model.Move;
import app.homegym.Model.Plan;
import app.homegym.Model.Record;
import app.homegym.Model.Roster;

/** App-private workouts. The durable outbox is a state on the completed workout itself. */
final class Store extends SQLiteOpenHelper {
    private static final int PRIVATE=0,PENDING=1,VERIFIED=2;
    private static final String COLUMNS="id,finished,snapshot,sync,revision";
    private static final Object OPEN_LOCK=new Object();
    private final Context app;
    private final String primaryUid;
    private Record attached;
    private long revision;

    Store(Context context) {
        this(context,"simulator.db");
    }

    Store(Context context,String dbName) {
        // Android's default corruption handler deletes the DB. Preserve local
        // checkpoints and any unsent recordings for explicit recovery instead.
        super(context.getApplicationContext(),dbName,null,2,
                ignored->android.util.Log.e("GymLink","Workout storage damaged. Database retained."));
        app=context.getApplicationContext();
        primaryUid=uidFromName(dbName);
    }

    // SQLiteOpenHelper serializes upgrades only within one helper. Outbox
    // scans and session recovery use separate helpers for the same file.
    private SQLiteDatabase open(boolean writable) {
        synchronized(OPEN_LOCK) {
            return writable?getWritableDatabase():getReadableDatabase();
        }
    }

    private static String uidFromName(String name) {
        return name.matches("practice-[a-zA-Z0-9_-]{1,128}[.]db")?name.substring(9,name.length()-3):null;
    }
    private static String database(String uid) {
        if(!Roster.identifier(uid))throw new IllegalArgumentException("Invalid owner");
        return "practice-"+uid+".db";
    }
    private static List<String> databases(Context app) {
        List<String> names=new ArrayList<>();
        for(String name:app.databaseList())if(uidFromName(name)!=null)names.add(name);
        return names;
    }

    /** The original primary's database remains authoritative even when the partner reopens it. */
    static synchronized Store forOwner(Context app,String uid) {
        String selected=database(uid);
        boolean found=false;
        for(String name:databases(app)) {
            try(Store candidate=new Store(app,name)) {
                Record active=candidate.active();
                if(active==null || (active.ownerIndex(uid)<0 && !candidate.primaryUid.equals(uid)))continue;
                if(found)throw new IllegalStateException("Multiple open workouts for this lifter");
                selected=name;
                found=true;
            }
        }
        return new Store(app,selected);
    }

    static synchronized List<Record> activeHouseholds(Context app) {
        List<Record> active=new ArrayList<>();
        for(String name:databases(app)) {
            try(Store db=new Store(app,name)) {
                Record row=db.active();
                if(row!=null && row.roster!=null)active.add(row);
            }
        }
        return active;
    }

    private void requireAvailable(Record start) {
        // Include legacy rows only under their original primary. Names confer no rights.
        for(String name:databases(app)) {
            try(Store db=new Store(app,name)) {
                Record row=db.active();
                if(row==null)continue;
                for(String uid:start.ownerUids)if(uid.equals(db.primaryUid) || row.ownerIndex(uid)>=0)
                    throw new IllegalStateException("Resume or finish the open workout first");
            }
        }
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE workouts (id TEXT PRIMARY KEY NOT NULL, "
                + "finished INTEGER NOT NULL, snapshot TEXT NOT NULL)");
        db.execSQL("CREATE UNIQUE INDEX one_active ON workouts(finished) WHERE finished=0");
        db.execSQL("CREATE INDEX by_finish ON workouts(finished)");
        addOutbox(db);
    }

    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        if(oldVersion!=1 || newVersion!=2)throw new IllegalStateException("Unsupported workout migration");
        addOutbox(db);
    }
    private static void addOutbox(SQLiteDatabase db) {
        db.execSQL("ALTER TABLE workouts ADD COLUMN sync INTEGER NOT NULL DEFAULT 0");
        db.execSQL("ALTER TABLE workouts ADD COLUMN revision INTEGER NOT NULL DEFAULT 0");
        db.execSQL("CREATE INDEX by_sync ON workouts(sync,finished)");
        db.execSQL("CREATE TABLE discarded (id TEXT PRIMARY KEY NOT NULL)");
    }

    private int savedRest=-1;
    private boolean savedBoard;
    boolean savedBoard(){return savedBoard;}
    int savedRest() {return savedRest;}

    void save(Record record,int restSeconds,boolean board) {
        // Serialize across primary databases so two starts cannot both claim the same partner.
        synchronized(Store.class) { saveLocked(record,restSeconds,board); }
    }
    private void saveLocked(Record record,int restSeconds,boolean board) {
        Session.validateIdentity(record);
        if(record.roster!=null && record.ownerIndex(primaryUid)!=0)
            throw new IllegalStateException("Wrong workout database");
        if(record.recording && (board || record.verified))
            throw new IllegalStateException("Invalid recording source");
        boolean inserting=attached==null;
        if(inserting) {
            if(record.complete() || record.paused || !record.entries.isEmpty() || record.reps!=0)
                throw new IllegalStateException("Missing active checkpoint");
            if(record.roster!=null)requireAvailable(record);
        } else if(!continues(attached,record)) {
            throw new IllegalStateException("Stale workout checkpoint");
        }
        ContentValues row = new ContentValues();
        row.put("id", record.id);
        row.put("finished", record.finishedMs);
        row.put("snapshot", encode(record,restSeconds,board));
        row.put("sync",eligible(record,board)?PENDING:PRIVATE);
        row.put("revision",revision+1);
        SQLiteDatabase db=open(true);
        db.beginTransaction();
        try {
            if(inserting) {
                if(DatabaseUtils.queryNumEntries(db,"discarded","id=?",new String[]{record.id})!=0)
                    throw new IllegalStateException("Workout already discarded");
                db.insertOrThrow("workouts",null,row);
            } else if(db.update("workouts",row,"id=? AND finished=0 AND revision=?",
                    new String[]{record.id,Long.toString(revision)})!=1)
                throw new IllegalStateException("Workout changed during save");
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        revision++;
        attached=record;
    }

    static boolean sameWorkout(Record a,Record b) {
        return a.id.equals(b.id) && a.startedMs==b.startedMs && a.recording==b.recording
                && a.plan.id.equals(b.plan.id) && a.plan.recipeDigest.equals(b.plan.recipeDigest)
                && a.identitiesIntact() && b.identitiesIntact()
                && Arrays.equals(a.ownerUids,b.ownerUids) && Arrays.equals(a.profileIds,b.profileIds)
                && Arrays.equals(a.activityIds,b.activityIds);
    }
    static boolean continues(Record previous,Record next) {
        if(previous.complete() || !sameWorkout(previous,next) || next.restMs<previous.restMs
                || next.entries.size()<previous.entries.size())return false;
        for(int i=0;i<previous.entries.size();i++) {
            if(!previous.entries.get(i).id.equals(next.entries.get(i).id))return false;
        }
        return next.entries.size()>previous.entries.size() || next.reps>=previous.reps;
    }
    static boolean eligible(Record r,boolean board) {
        return r.recording && r.identitiesIntact() && !r.verified && !board && r.complete()
                && !r.paused && r.reps==0 && !r.entries.isEmpty();
    }

    void discard(String id) {
        synchronized(Store.class) {
            if(attached==null || !attached.id.equals(id))throw new IllegalStateException("Stale discard");
            SQLiteDatabase db=open(true);
            db.beginTransaction();
            try {
                if(db.delete("workouts","id=? AND finished=0 AND revision=?",
                        new String[]{id,Long.toString(revision)})!=1)
                    throw new IllegalStateException("Workout changed during discard");
                db.execSQL("INSERT INTO discarded(id) VALUES(?)",new Object[]{id});
                db.setTransactionSuccessful();
            } finally {db.endTransaction();}
            attached=null;
            revision=0;
        }
    }

    Record active() {
        try (Cursor c = open(false).rawQuery(
                "SELECT "+COLUMNS+" FROM workouts WHERE finished=0", null)) {
            attached=null;revision=0;
            savedRest=-1;savedBoard=false;
            if(!c.moveToFirst())return null;
            Record r=decode(c);
            try {savedBoard=new JSONObject(c.getString(2)).optBoolean("simulatedBoard",false);}
            catch(JSONException invalid){throw new IllegalStateException(invalid);}
            savedRest=remaining(r,c.getString(2));
            revision=c.getLong(4);
            attached=r;
            return r;
        }
    }
    static int remaining(Record r,String snapshot) {
        if(r.complete() || !r.paused || r.entries.isEmpty() || r.reps!=0)return -1;
        try {return Math.max(-1,Math.min(3600,new JSONObject(snapshot).optInt("restRemaining",-1)));}
        catch(JSONException invalid){throw new IllegalStateException(invalid);}
    }

    private Cursor completed() {
        return open(false).rawQuery("SELECT "+COLUMNS+" FROM workouts "
                + "WHERE finished<>0 ORDER BY finished DESC, rowid DESC", null);
    }

    List<Record> history() {
        List<Record> records = new ArrayList<>();
        try (Cursor c = completed()) {
            while (c.moveToNext()) records.add(decode(c));
        }
        return records;
    }

    /** A damaged archive row must stay on disk and must not hide the rest of the queue. */
    static final class Rows extends ArrayList<Record> {
        private static final long serialVersionUID=1L;
        int unreadable;
        void collect(String primary,String uid,String id,long finished,String snapshot,int sync) {
            try {
                Record row=decode(id,finished,snapshot,sync);
                requirePrimary(row,primary);
                if(uid==null || row.ownerIndex(uid)>=0 || (row.roster==null && primary.equals(uid)))add(row);
            } catch(RuntimeException damaged) {
                unreadable++;
            }
        }
        private void report() {
            if(unreadable>0)android.util.Log.w("GymLink","Unreadable workout rows or databases retained: "+unreadable);
        }
    }

    static Rows historyFor(Context app,String uid,boolean recorded) {
        database(uid);
        Rows rows=new Rows();
        for(String name:databases(app)) {
            try(Store db=new Store(app,name); Cursor c=db.completed()) {
                while(c.moveToNext()) {
                    if((c.getInt(3)!=PRIVATE)!=recorded)continue;
                    rows.collect(db.primaryUid,uid,c.getString(0),c.getLong(1),c.getString(2),c.getInt(3));
                }
            } catch(RuntimeException unavailable) {
                rows.unreadable++;
            }
        }
        Collections.sort(rows,(a,b)->Long.compare(b.finishedMs,a.finishedMs));
        rows.report();
        return rows;
    }

    static Rows pending(Context app) {
        Rows rows=new Rows();
        for(String name:databases(app)) {
            // Read each pending snapshot in its own cursor. One value larger
            // than Android's cursor window cannot stall later recordings.
            try(Store db=new Store(app,name); Cursor ids=db.open(false).rawQuery(
                    "SELECT rowid FROM workouts WHERE sync=1",null)) {
                while(ids.moveToNext()) {
                    try(Cursor c=db.open(false).rawQuery("SELECT "+COLUMNS+" FROM workouts WHERE rowid=? AND sync=1",
                            new String[]{ids.getString(0)})) {
                        if(c.moveToFirst())
                            rows.collect(db.primaryUid,null,c.getString(0),c.getLong(1),c.getString(2),c.getInt(3));
                    } catch(RuntimeException unreadableRow) {
                        rows.unreadable++;
                    }
                }
            } catch(RuntimeException unavailable) {
                rows.unreadable++;
            }
        }
        Collections.sort(rows,(a,b)->Long.compare(a.finishedMs,b.finishedMs));
        rows.report();
        return rows;
    }

    static void markVerified(Context app,Record r) {
        if(!eligible(r,false))throw new IllegalArgumentException("Not a pending workout");
        try(Store store=new Store(app,database(r.ownerUids[0]))) {
            SQLiteDatabase db=store.open(true);
            db.beginTransaction();
            try(Cursor c=db.rawQuery("SELECT "+COLUMNS+" FROM workouts WHERE id=? AND finished<>0",
                    new String[]{r.id})) {
                if(!c.moveToFirst() || !sameWorkout(store.decode(c),r) || c.getLong(1)!=r.finishedMs)
                    throw new IllegalStateException("Recording identity changed");
                db.execSQL("UPDATE workouts SET sync=2 WHERE id=? AND sync=1",new Object[]{r.id});
                db.setTransactionSuccessful();
            } finally {db.endTransaction();}
        }
    }

    int[][] defaults(Plan plan, String[] owners) {
        int[][] loads = new int[owners.length][plan.moves.length];
        int missing = owners.length * plan.moves.length;
        // Match actual names, since partner order and movement order can both change.
        try (Cursor c = completed()) {
            while (missing > 0 && c.moveToNext()) {
                Record previous = decode(c);
                for (int i = previous.entries.size() - 1; i >= 0 && missing > 0; i--) {
                    Entry e = previous.entries.get(i);
                    for (int o = 0; o < owners.length; o++) {
                        if (!owners[o].equals(previous.owners[e.owner])) continue;
                        for (int m = 0; m < plan.moves.length; m++) {
                            if (loads[o][m] == 0 && plan.moves[m].name.equals(previous.plan.moves[e.move].name)) {
                                loads[o][m] = e.weight;
                                missing--;
                            }
                        }
                    }
                }
            }
        }
        for (int[] row : loads) {
            for (int m = 0; m < row.length; m++) {
                if (row[m] == 0) row[m] = plan.moves[m].suggested;
            }
        }
        return loads;
    }

    // Include the whole plan so changing the library cannot change a saved workout.
    static String encode(Record r,int restSeconds,boolean board) {
        if(!r.identitiesIntact())throw new IllegalArgumentException("Household identity changed");
        try {
            JSONArray moves = new JSONArray(), people = new JSONArray(), sets = new JSONArray();
            for (Move m : r.plan.moves) {
                moves.put(new JSONObject().put("name", m.name).put("sets", m.sets)
                        .put("target",m.target).put("suggested",m.suggested)
                        .put("seconds",m.seconds).put("rest",m.restSeconds).put("percent",m.weightPercentage).put("unweighted",m.unweighted).put("perSide",m.perSide).put("repeatBlock",m.repeatBlock)
                        .put("movementId",m.movementId).put("assetId",m.assetId));
            }
            for (int o = 0; o < r.owners.length; o++) {
                JSONArray loads = new JSONArray();
                for (int w : r.weights[o]) loads.put(w);
                JSONObject person=new JSONObject().put("name",r.owners[o]).put("weights",loads);
                if(r.roster!=null)person.put("uid",r.ownerUids[o]).put("profileId",r.profileIds[o])
                        .put("activityId",r.activityIds[o]);
                people.put(person);
            }
            for (Entry e : r.entries) {
                sets.put(new JSONObject().put("owner", e.owner).put("move", e.move)
                        .put("round",e.round).put("weight",e.weight).put("reps",e.reps).put("volume",e.volume)
                        .put("id",e.id).put("started",e.startedMs).put("finished",e.finishedMs).put("active",e.activeMs)
                        .put("peakW",e.peakW).put("peakRomIn",e.peakRomIn));
            }
            return new JSONObject().put("plan",r.plan.name).put("planId",r.plan.id)
                    .put("recipeDigest",r.plan.recipeDigest).put("household",r.roster!=null).put("recording",r.recording)
                    .put("turnStarted",r.turnStartedMs).put("turnActive",r.turnActiveMs).put("restMs",r.restMs)
                    .put("kind",r.plan.kind).put("assetId",r.plan.assetId).put("area",r.plan.targetArea)
                    .put("duration",r.plan.durationSeconds).put("moves", moves).put("people", people)
                    .put("sets", sets).put("started", r.startedMs).put("reps", r.reps)
                    .put("turnPeakW",r.turnPeakW).put("turnPeakRomIn",r.turnPeakRomIn)
                    .put("simulatedBoard",board).put("restRemaining",restSeconds).put("paused", r.paused).toString();
        } catch (JSONException ex) {
            throw new IllegalStateException("Could not encode workout", ex);
        }
    }

    private Record decode(Cursor c) {
        Record record=decode(c.getString(0),c.getLong(1),c.getString(2),c.getInt(3));
        requirePrimary(record,primaryUid);
        return record;
    }

    private static void requirePrimary(Record record,String uid) {
        if(record.roster!=null && record.ownerIndex(uid)!=0)
            throw new IllegalStateException("Unexpected primary identity");
    }

    static Record decode(String id,long finished,String snapshot,int sync) {
        try {
            JSONObject data = new JSONObject(snapshot);
            JSONArray moves = data.getJSONArray("moves"), people = data.getJSONArray("people");
            JSONArray sets = data.getJSONArray("sets");
            if (people.length() < 1 || people.length() > 2 || moves.length() == 0) {
                throw new JSONException("Unexpected workout shape");
            }
            Move[] exercises = new Move[moves.length()];
            for (int i = 0; i < exercises.length; i++) {
                JSONObject m = moves.getJSONObject(i);
                exercises[i] = new Move(m.getString("name"), m.getInt("sets"), m.getInt("target"),
                        m.getInt("suggested"),m.optString("movementId"),m.optString("assetId"),
                        m.optInt("seconds"),m.optInt("rest",45),m.optInt("percent",100),
                        m.optBoolean("unweighted"),m.optBoolean("perSide"),m.optInt("repeatBlock",0));
            }
            String[] owners = new String[people.length()];
            boolean household=data.optBoolean("household",false);
            String[] uids=new String[owners.length],profiles=new String[owners.length],activities=new String[owners.length];
            int[][] weights = new int[owners.length][exercises.length];
            for (int o = 0; o < owners.length; o++) {
                JSONObject person = people.getJSONObject(o);
                owners[o] = person.getString("name");
                if(household) {
                    uids[o]=person.getString("uid");
                    profiles[o]=person.getString("profileId");
                    activities[o]=person.getString("activityId");
                }
                JSONArray loads = person.getJSONArray("weights");
                if (loads.length() != exercises.length) throw new JSONException("Missing load");
                for (int i = 0; i < exercises.length; i++) {
                    int value=loads.getInt(i);
                    // Only target slots can be unresolved. Session.validateIdentity
                    // rejects this marker on measured, timed and off-machine sets.
                    weights[o][i]=household && value==Session.NEEDS_WEIGHT?value:load(value,exercises[i]);
                }
            }
            List<Entry> entries = new ArrayList<>();
            for (int i = 0; i < sets.length(); i++) {
                JSONObject e = sets.getJSONObject(i);
                int o = e.getInt("owner"), m = e.getInt("move");
                if (o < 0 || o >= owners.length || m < 0 || m >= exercises.length) {
                    throw new JSONException("Unexpected set index");
                }
                entries.add(new Entry(o, m, e.getInt("round"), load(e.getInt("weight"),exercises[m]), e.getInt("reps"),
                        e.optInt("volume", e.getInt("weight")*e.getInt("reps")),
                        (float)e.optDouble("peakW",-1),(float)e.optDouble("peakRomIn",-1),
                        e.optString("id",""),e.optLong("started",0),e.optLong("finished",0),e.optLong("active",0)));
            }
            Roster roster=household?new Roster(uids,profiles,activities,data.getBoolean("recording")):null;
            Object rest=data.has("restMs")?data.get("restMs"):0;
            if(!(rest instanceof Integer || rest instanceof Long))throw new JSONException("Invalid rest time");
            Record record=new Record(id, new Plan(data.getString("plan"),data.optString("planId"),
                    data.optString("assetId"),data.optInt("duration"),data.optString("area"),
                    data.optString("kind","local"),data.optString("recipeDigest",""),exercises), owners, weights,
                    data.getLong("started"),finished,entries,data.getInt("reps"),data.getBoolean("paused"),
                    -1,-1,-1,-1,(float)data.optDouble("turnPeakW",-1),(float)data.optDouble("turnPeakRomIn",-1),
                    roster,sync==VERIFIED,data.optLong("turnStarted",0),data.optLong("turnActive",0),
                    ((Number)rest).longValue());
            boolean board=data.optBoolean("simulatedBoard",false);
            Session.validateIdentity(record);
            if(sync<PRIVATE || sync>VERIFIED || (record.recording && board)
                    || (sync==PENDING)!=eligible(record,board)
                    || (sync==VERIFIED && (!record.recording || !record.complete() || record.entries.isEmpty())))
                throw new JSONException("Invalid workout outbox state");
            return record;
        } catch (JSONException ex) {
            throw new IllegalStateException("Could not read stored workout", ex);
        }
    }

    private static int load(int weight,Move move) throws JSONException {
        if(move.unweighted && weight==0)return 0;
        if (weight < 1 || weight > 100) throw new JSONException("Unexpected simulated weight");
        return weight;
    }
}
