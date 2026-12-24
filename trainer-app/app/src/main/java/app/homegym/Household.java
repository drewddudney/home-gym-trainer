package app.homegym;

import android.content.Context;
import android.util.AtomicFile;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.util.*;
import java.util.zip.CRC32;
import java.util.zip.CheckedOutputStream;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

import app.homegym.Model.Entry;
import app.homegym.Model.Record;
import app.homegym.Model.Plan;
import app.homegym.Model.Move;

/** Only the normalized display model is cached. No raw responses or credentials. */
final class Household {
    static final java.util.regex.Pattern DIGEST=java.util.regex.Pattern.compile("[a-f0-9]{64}");
    private static final Object CACHE_LOCK=new Object();
    private static final long CACHE_VERSION=1;
    static final class Member {
        final String profileId,uid,name;
        final int color,watchSlot;
        final JSONObject dashboard;
        Plan[] plans;                                      // CustomStore puts the ones made here into it
        final List<Record> records;
        private final Set<String> activityIds=new HashSet<>();
        private final List<Record> local=new ArrayList<>();        // newest first; what the dashboard of the server has not counted
        Member(String profileId,String uid,String name,int color,JSONObject dash,List<Plan> plans,List<Record> rows) {
            this(profileId,uid,name,color,dash,plans,rows,WatchAssignments.NONE);
        }
        Member(String profileId,String uid,String name,int color,JSONObject dash,List<Plan> plans,List<Record> rows,int watchSlot) {
            this.watchSlot=watchSlot;
            this.profileId=profileId;this.uid=uid;this.name=name;this.color=color;
            dashboard=dash;this.plans=plans.toArray(new Plan[0]);records=new ArrayList<>(rows);
            for(Record row:records)activityIds.add(row.id);
        }
        /** The same person with other plans. What was lifted here stays counted. */
        Member with(List<Plan> next,JSONObject dash) {
            Member m=new Member(profileId,uid,name,color,dash,next,records,watchSlot);
            m.local.addAll(local);
            return m;
        }
        boolean hasLocalResults() {return !local.isEmpty();}
        /** Summaries of the workouts lifted here that the dashboard does not know, oldest first. */
        List<JSONObject> lifted() {
            List<JSONObject> out=new ArrayList<>();
            for(Record row:local) {
                LiftHistory.Done d=row.recording?null:LiftHistory.known(LiftHistory.activity(row));
                if(d!=null && d.summary!=null)out.add(0,d.summary);
            }
            return out;
        }

        // Only add a single-owner display row, never the original paired record.
        // A server activity with this ID takes precedence, including corrected details.
        void include(Record saved) {add(HistoryProjection.forMember(this,saved));}
        void add(Record row) {
            if(row==null || !activityIds.add(row.id))return;
            int index=0;
            while(index<records.size() && records.get(index).startedMs>row.startedMs)index++;
            records.add(index,row);
            index=0;
            while(index<local.size() && local.get(index).startedMs>row.startedMs)index++;
            local.add(index,row);
        }
        /** The last set of this movement with weight and reps, null = none. */
        Entry last(Move move) {
            if(move.movementId.isEmpty())return null;
            for(Record row:records) for(int i=row.entries.size()-1;i>=0;i--) {
                Entry e=row.entries.get(i);
                Move prior=row.plan.moves[e.move];
                if(e.owner==0 && prior.target>0 && e.weight>0 && e.reps>0 && move.movementId.equals(prior.movementId))
                    return e;
            }
            return null;
        }
        Record detail(Record row) throws Exception {
            try(HouseholdRoute.Snapshot route=new HouseholdRoute.Snapshot(true)) {
                Record result;
                try(PiClient c=new PiClient(profileId,name)) {
                    if(!uid.equals(c.uid))throw new IOException("Changed owner");
                    result=PiHistory.detail(c,row);
                }
                route.requireIntact();
                return result;
            }
        }
    }

    final List<Member> members=new ArrayList<>();
    long updated;
    boolean offline;
    volatile String stamp;                                         // only on a live, complete read, never trusted from disk
    long revision;
    private long print;                                    // of all the server said, 0 = not known
    boolean same(Household other){return print!=0 && other!=null && !other.offline && print==other.print;}
    void localEdit(){stamp=null;print=0;}                 // neither comparison describes the visible shelves now

    // Attach only after a cache read or a durable write of the server's answer. The database remains
    // authoritative for local work and projections never enter the household cache.
    void attachLocal(Context context) {
        CustomStore.open(context);CustomStore.overlay(this,true);
        // Lifted with weight: also on a test device, where the page says that the weight was simulated.
        for(Member member:members)
            for(Record lifted:LiftHistory.records(context,member.uid,member.name))member.add(lifted);
        for(Member member:members)
            for(Record saved:Store.historyFor(context,member.uid,true))member.include(saved);
    }
    void include(Record saved) {
        for(Member member:members)member.include(saved);
    }
    Household with(String uid,List<Plan> plans,JSONObject dash) {
        Household next=new Household();
        next.updated=updated;next.offline=offline;         // changed here: not what the server said any more
        for(Member m:members)next.members.add(m.uid.equals(uid)?m.with(plans,dash):m);
        return next;
    }

    private static final java.util.concurrent.atomic.AtomicLong requests=new java.util.concurrent.atomic.AtomicLong();
    private static long savedRequest;
    static Household fetch(Context context) throws Exception {
        LiftHistory.open(context);
        long request=requests.incrementAndGet();
        long started=System.currentTimeMillis();
        boolean fromPi=authoritative();
        if(!fromPi) {
            // During a fallback only a first launch without a valid cache needs to browse it.
            try {return cached(context);} catch(Exception missing) { /* try the fallback */ }
            try(HouseholdRoute.Snapshot snapshot=new HouseholdRoute.Snapshot(false)) {
                Household fallback=readProfiles(started);
                snapshot.requireIntact();
                if(authoritative())throw new IOException("Household returned during fallback refresh");
                fallback.offline=true;
                return fallback;
            }
        }
        try(HouseholdRoute.Snapshot snapshot=new HouseholdRoute.Snapshot(true)) {
            snapshot.trackCatalogue();
            Household next=readProfiles(started);
            next.stamp=snapshot.stamp();
            snapshot.requireIntact();
            if(!authoritative())throw new IOException("Household disconnected");
            synchronized(CACHE_LOCK) {
                // Wall clocks can move backwards. Never discard an authoritative newer
                // directory because a previous fetch completed with a later wall time.
                if(request<savedRequest)return readCache(context);
                next.save(context);
                savedRequest=request;
            }
            return next;
        }
    }

    /** Verify the whole roster in order. Each sign-in still checks the selected
     *  identity, name and colour, and revokes its own session on close. */
    boolean unchanged() {
        String expected=stamp;
        if(offline || expected==null || members.isEmpty() || CueBook.due())return false;
        try(HouseholdRoute.Snapshot route=new HouseholdRoute.Snapshot(true)) {
            route.trackCatalogue();
            JSONObject directory=PiClient.directory();
            JSONArray list=directory.getJSONArray("profiles");
            if(list.length()!=members.size())return false;
            for(int i=0;i<list.length();i++) {
                Member m=members.get(i);
                JSONObject p=list.getJSONObject(i);
                if(!m.profileId.equals(p.getString("id")) || !m.name.equals(p.getString("displayName")))return false;
                if(WatchAssignments.read(directory,p,m.uid)!=m.watchSlot)return false;
                try(PiClient c=new PiClient(m.profileId,m.name)) {
                    if(!m.uid.equals(c.uid) || m.color!=c.color || !expected.equals(route.stamp()))return false;
                }
            }
            return expected.equals(route.stamp()) && authoritative() && expected.equals(stamp);
        } catch(Exception unavailable){return false;}
    }

    private static Household readProfiles(long started) throws Exception {
        JSONObject directory=PiClient.directory();
        JSONArray profiles=directory.getJSONArray("profiles");
        if(profiles.length()<1 || profiles.length()>32)throw new IOException("Unexpected profile list");
        Household next=new Household();
        Set<String> ids=new HashSet<>(),names=new HashSet<>(),profileIds=new HashSet<>();
        for(int i=0;i<profiles.length();i++) {
            JSONObject p=profiles.getJSONObject(i);
            String name=p.getString("displayName");
            if(!profileIds.add(PiClient.identifier(p.getString("id"))))
                throw new IOException("Duplicate profile ID");
            if(name.trim().isEmpty() || !names.add(name.trim().toLowerCase(Locale.US)))
                throw new IOException("Ambiguous profile names");
            try(PiClient client=new PiClient(p.getString("id"),name)) {
                if(!ids.add(client.uid))throw new IOException("Duplicate profile");
                client.beginCatalogue();
                JSONObject dash=(JSONObject)client.get("/local/home/dashboard/"+client.uid);
                DashboardStats.enrich(client,dash);
                List<Plan> plans=PiPlans.read(client,dash);      // first: it stores the catalogue that says which movements use the bar
                List<Record> history=PiHistory.read(client);
                BarLifts.read(client,dash,history);
                int slot=WatchAssignments.read(directory,p,client.uid);
                next.members.add(new Member(client.profileId,client.uid,name,client.color,dash,plans,history,slot));
            }
        }
        next.updated=started;
        return next;
    }
    static boolean authoritative() {
        try {return HouseholdRoute.authoritative();} catch(IOException unavailable){return false;}
    }

    private static AtomicFile cache(Context c) {
        return new AtomicFile(new File(c.getNoBackupFilesDir(),"household.gz"));
    }
    private static void writePlan(DataOutputStream out,Plan p) throws IOException {
        out.writeUTF(p.name); out.writeUTF(p.id); out.writeUTF(p.assetId);
        out.writeInt(p.durationSeconds); out.writeUTF(p.targetArea); out.writeUTF(p.kind);
        out.writeUTF(p.recipeDigest);
        out.writeInt(p.moves.length);
        for(Move m:p.moves) {
            out.writeUTF(m.name); out.writeInt(m.sets); out.writeInt(m.target); out.writeInt(m.suggested);
            out.writeUTF(m.movementId); out.writeUTF(m.assetId); out.writeInt(m.seconds);
            out.writeInt(m.restSeconds); out.writeInt(m.weightPercentage); out.writeBoolean(m.unweighted); out.writeBoolean(m.perSide); out.writeInt(m.repeatBlock);
        }
    }
    private static int count(DataInputStream in,int max) throws IOException {
        int n=in.readInt();
        if(n<0||n>max)throw new IOException("Invalid cache length");
        return n;
    }
    private static Plan readPlan(DataInputStream in) throws IOException {
        String title=in.readUTF(), id=in.readUTF(),asset=in.readUTF();
        int duration=in.readInt();
        String area=in.readUTF(),kind=in.readUTF();
        String digest=in.readUTF();
        if(!digest.isEmpty() && !DIGEST.matcher(digest).matches())throw new IOException("Invalid recipe");
        Move[] steps=new Move[count(in,8192)];
        for(int i=0;i<steps.length;i++) steps[i]=new Move(in.readUTF(),in.readInt(),in.readInt(),
            in.readInt(),in.readUTF(),in.readUTF(),in.readInt(),in.readInt(),in.readInt(),
            in.readBoolean(),in.readBoolean(),in.readInt());
        return new Plan(title,id,asset,duration,area,kind,digest,steps);
    }
    private void save(Context context) throws IOException {
        AtomicFile file=cache(context);
        FileOutputStream stream=file.startWrite();
        try {
            GZIPOutputStream zip=new GZIPOutputStream(stream);
            CheckedOutputStream sum=new CheckedOutputStream(zip,new CRC32());
            DataOutputStream out=new DataOutputStream(new BufferedOutputStream(sum));
            out.writeLong(CACHE_VERSION);
            out.writeLong(updated);
            out.flush();sum.getChecksum().reset();
            out.writeInt(members.size());
            for(Member m:members) {
                out.writeUTF(m.profileId);out.writeUTF(m.uid);out.writeUTF(m.name);out.writeInt(m.color);
                out.writeByte(m.watchSlot);
                byte[] dashboard=m.dashboard.toString().getBytes("UTF-8");
                out.writeInt(dashboard.length);out.write(dashboard);
                out.writeInt(m.plans.length);
                for(Plan p:m.plans)writePlan(out,p);
                out.writeInt(m.records.size());
                for(Record r:m.records) {
                    out.writeUTF(r.id);out.writeLong(r.startedMs);out.writeLong(r.finishedMs);
                    out.writeInt(r.volume(0));out.writeInt(r.work);out.writeInt(r.tension);out.writeInt(r.calories);
                    writePlan(out,r.plan);
                    out.writeInt(r.entries.size());
                    for(Entry e:r.entries) {
                        out.writeInt(e.move);out.writeInt(e.round);out.writeInt(e.weight);
                        out.writeInt(e.reps);out.writeInt(e.volume);
                        out.writeInt(e.measuredSeconds);out.writeInt(e.goalSeconds);
                    }
                }
            }
            out.flush();zip.finish();file.finishWrite(stream);
            print=sum.getChecksum().getValue();
        } catch(IOException|RuntimeException bad) {file.failWrite(stream);throw bad;}
    }
    static Household cached(Context context) throws Exception {
        synchronized(CACHE_LOCK) {return readCache(context);}
    }
    private static Household readCache(Context context) throws Exception {
        Household data=new Household();
        data.offline=true;
        try(DataInputStream in=new DataInputStream(new BufferedInputStream(new GZIPInputStream(cache(context).openRead())))) {
            if(in.readLong()!=CACHE_VERSION)throw new IOException("Unknown household version");
            data.updated=in.readLong();
            if(data.updated<=0)throw new IOException("Missing cache timestamp");
            int size=count(in,32);
            if(size==0)throw new IOException("Empty cache");
            Set<String> profiles=new HashSet<>(),users=new HashSet<>(),names=new HashSet<>();
            for(int k=0;k<size;k++) {
                String profile=PiClient.identifier(in.readUTF()),uid=PiClient.identifier(in.readUTF()),name=in.readUTF();
                if(!profiles.add(profile) || !users.add(uid) || name.trim().isEmpty()
                        || !names.add(name.trim().toLowerCase(Locale.US)))throw new IOException("Ambiguous cached household");
                int color=in.readInt();
                int slot=in.readByte();
                if(slot < -1 || slot>=WatchAssignments.SIZE)throw new IOException("Invalid cached Watch slot");
                byte[] bytes=new byte[count(in,16777216)];
                in.readFully(bytes);
                JSONObject dash=new JSONObject(new String(bytes,"UTF-8"));
                List<Plan> plans=new ArrayList<>();
                Set<String> planIds=new HashSet<>(),recordIds=new HashSet<>();
                for(int i=count(in,4096);i>0;i--) {
                    Plan plan=readPlan(in);
                    if(!planIds.add(PiClient.identifier(plan.id)))throw new IOException("Duplicate cached workout");
                    plans.add(plan);
                }
                List<Record> records=new ArrayList<>();
                for(int i=count(in,100000);i>0;i--) {
                    String id=in.readUTF();
                    String prefix="pi:"+uid+":";
                    if(!id.startsWith(prefix)||!recordIds.add(id))throw new IOException("Cache identity changed");
                    PiClient.identifier(id.substring(prefix.length()));
                    long start=in.readLong(),finish=in.readLong();
                    int volume=in.readInt(),work=in.readInt(),tension=in.readInt(),calories=in.readInt();
                    Plan p=readPlan(in);
                    List<Entry> entries=new ArrayList<>();
                    int[] weights=new int[p.moves.length];
                    for(int j=count(in,8192);j>0;j--) {
                        Entry e=Entry.history(count(in,p.moves.length-1),in.readInt(),in.readInt(),in.readInt(),in.readInt(),
                                in.readInt(),in.readInt());
                        weights[e.move]=e.weight; entries.add(e);
                    }
                    records.add(new Record(id,p,new String[]{name},new int[][]{weights},start,finish,entries,0,false,volume,work,tension,calories));
                }
                data.members.add(new Member(profile,uid,name,color,dash,plans,records,slot));
            }
            if(in.read()!=-1)throw new IOException("Unexpected cache contents");
        }
        return data;
    }
}
