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
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import app.homegym.Model.Move;
import app.homegym.Model.Plan;

/** The custom workouts made, changed or deleted on this trainer that the home server does not have yet, and the drafts. One small file each.
 *  They lie over the household's own list until a list that was read after they were sent shows the same. */
final class CustomStore {
    private static final Object LOCK=new Object();
    /** One request to the home server. Every version somebody could have lifted goes there, in its order. */
    static final class Op {
        static final String MAKE="make",CHANGE="change",DELETE="delete";
        final String kind,base;                            // base: what the server must still have, for a change
        final JSONObject body;                             // null for a deletion
        Op(String kind,JSONObject body,String base){this.kind=kind;this.body=body;this.base=base;}
        private JSONObject json() throws JSONException {return new JSONObject().put("kind",kind).put("base",base).put("body",body==null?JSONObject.NULL:body);}
    }
    /** One workout. */
    static final class Entry {
        final String id,uid,profile;
        final List<Op> ops=new ArrayList<>();
        JSONObject body;                                   // as it is now, null = deleted
        long sent;                                         // when the home server had all of it
        private Plan plan;                                 // made from body where the disk may be read
        private JSONObject display;
        private final JSONObject card=new JSONObject();
        Entry(String id,String uid,String profile){this.id=id;this.uid=uid;this.profile=profile;}
        boolean waits(){return !ops.isEmpty();}
        private JSONObject json() throws JSONException {
            JSONArray all=new JSONArray();
            for(Op o:ops)all.put(o.json());
            return new JSONObject().put("id",id).put("uid",uid).put("profile",profile).put("sent",sent).put("body",body==null?JSONObject.NULL:body).put("ops",all);
        }
        private static Entry read(JSONObject o) throws JSONException {
            Entry e=new Entry(o.getString("id"),o.getString("uid"),o.getString("profile"));
            e.sent=o.getLong("sent");e.body=o.optJSONObject("body");
            JSONArray all=o.getJSONArray("ops");
            for(int i=0;i<all.length();i++){JSONObject x=all.getJSONObject(i);e.ops.add(new Op(x.getString("kind"),x.optJSONObject("body"),x.getString("base")));}
            return e;
        }
    }

    /** The workout was changed here after this draft was begun. base: what is there now. */
    static final class Behind extends IOException {
        final String base;
        Behind(String base){super("Changed in the meantime");this.base=base;}
    }
    /** Nobody whom the home server knows (Guest.ID): nothing of theirs is kept or sent. */
    static boolean guest(String uid){return uid==null || uid.startsWith("guest-");}

    private static File folder;
    private static Map<String,Entry> entries;              // by workout, null = not read yet
    private static final Map<String,Map<String,CustomDraft>> drafts=new TreeMap<>();   // by person and workout
    private CustomStore(){}

    /** Reads the files, so not on the screen thread the first time. */
    static void open(Context c){synchronized(LOCK){if(entries==null)at(new File(c.getNoBackupFilesDir(),"customs"));}}
    static void at(File where) {
        synchronized(LOCK) {
            folder=where;entries=new TreeMap<>();drafts.clear();
            File[] all=where.listFiles();
            if(all!=null)for(File f:all)try {
                if(f.getName().startsWith("send-")){Entry e=Entry.read(new JSONObject(text(f)));entries.put(e.id,e);}
                else if(f.getName().startsWith("draft-")) {
                    JSONObject o=new JSONObject(text(f));
                    of(o.getString("uid")).put(o.getJSONObject("draft").getString("id"),CustomDraft.read(o.getJSONObject("draft")));
                }
            } catch(Exception damaged) {
                android.util.Log.w("GymLink","A stored custom workout is damaged");       // the file stays for somebody to look at
            }
            for(Entry e:entries.values()) {                // cut off between storing a new workout and dropping its draft
                CustomDraft made=of(e.uid).get(e.id);
                if(made!=null && made.base.isEmpty()){of(e.uid).remove(e.id);draft(e.uid,e.id).delete();}
            }
        }
    }
    private static Map<String,CustomDraft> of(String uid) {
        Map<String,CustomDraft> own=drafts.get(uid);
        if(own==null)drafts.put(uid,own=new TreeMap<>());
        return own;
    }

    // ---------------------------------------------------------------- drafts

    /** Newest first. */
    static List<CustomDraft> drafts(String uid) {
        synchronized(LOCK) {
            List<CustomDraft> all=new ArrayList<>(of(uid).values());
            Collections.sort(all,(a,b)->Long.compare(b.changed,a.changed));
            return all;
        }
    }
    /** By file: what has to be written there next. A long workout takes longer to write than two taps are apart. */
    private static final java.util.concurrent.ConcurrentMap<File,CustomDraft> newest=new java.util.concurrent.ConcurrentHashMap<>();
    /** After every tap: only a copy is made on this thread, the file is written behind it. */
    static void keep(String uid,CustomDraft d) {
        if(guest(uid))return;
        CustomDraft still=d.still();
        File to=draft(uid,d.id);
        synchronized(LOCK){of(uid).put(d.id,d);}
        newest.put(to,still);
        Recipes.later(()->{try{write(to,uid,still);}catch(IOException full){android.util.Log.w("GymLink","A draft could not be stored");}});
    }
    private static void write(File to,String uid,CustomDraft still) throws IOException {
        synchronized(newest) {
            if(newest.get(to)!=still)return;               // there was another tap already
            try {write(to,new JSONObject().put("uid",uid).put("draft",still.json()).toString());}
            catch(JSONException impossible){throw new IOException(impossible);}
            finally {newest.remove(to,still);}
        }
    }
    static CustomDraft find(String uid,String id){synchronized(LOCK){return of(uid).get(id);}}
    static void drop(String uid,String id) {
        File gone=draft(uid,id);
        synchronized(LOCK){of(uid).remove(id);}
        newest.remove(gone);
        Recipes.later(()->{synchronized(LOCK){if(!of(uid).containsKey(id))gone.delete();}});         // unless it was begun again
    }
    private static File draft(String uid,String id){return new File(folder,"draft-"+uid+"-"+id+".json");}

    // ---------------------------------------------------------------- what goes to the home server

    /** The workout as it is here, before the home server's list shows the same. null = not changed here. */
    static JSONObject body(String id) {
        synchronized(LOCK) {
            Entry e=entries==null || id==null?null:entries.get(id);
            try {return e==null || e.body==null?null:new JSONObject(e.body.toString());}
            catch(JSONException impossible){throw new IllegalStateException(impossible);}
        }
    }
    static boolean unsent(String id){synchronized(LOCK){Entry e=entries==null || id==null?null:entries.get(id);return e!=null && e.waits();}}

    /** Only its name. A draft of it goes on under the new name. */
    static void rename(String uid,String profile,JSONObject detail,String name,Map<String,JSONObject> movements) throws IOException, JSONException {
        String id=detail.getString("id"),base=CustomDraft.print(detail);
        JSONObject body=CustomDraft.named(detail,name);
        add(uid,profile,id,Op.CHANGE,body,base,movements);
        CustomDraft begun=find(uid,id);
        if(begun==null)return;
        begun.title=name;
        if(begun.base.equals(base))begun.base=CustomDraft.print(body);
        keep(uid,begun);
    }
    /** Stored when this returns, never on the screen thread. body null = delete. base: print() of the workout it was made from. */
    static void add(String uid,String profile,String id,String kind,JSONObject body,String base,Map<String,JSONObject> movements) throws IOException {
        if(guest(uid))throw new IOException("A guest has no workouts");
        Entry e=new Entry(id,uid,profile);
        e.body=body;e.ops.add(new Op(kind,body,base));
        dress(e,movements);
        synchronized(LOCK) {
            Entry old=entries.get(id);
            if(old!=null && old.body!=null && !base.isEmpty()) {
                String now=CustomDraft.print(old.body);
                if(!now.equals(base))throw new Behind(now);                // it would undo that one without a word
            }
            if(old!=null)e.ops.addAll(0,old.ops);
            store(e);
            entries.put(id,e);
        }
    }
    static List<Entry> waiting() {
        synchronized(LOCK) {
            List<Entry> all=new ArrayList<>();
            if(entries!=null)for(Entry e:entries.values())if(e.waits())all.add(e);
            return all;
        }
    }
    static Op next(String id){synchronized(LOCK){Entry e=entries.get(id);return e==null || !e.waits()?null:e.ops.get(0);}}
    /** The home server has the first request. */
    static void sent(String id) throws IOException {
        synchronized(LOCK) {
            Entry e=entries.get(id);
            e.ops.remove(0);
            if(!e.waits())e.sent=System.currentTimeMillis();
            store(e);
            if(e.body!=null)try{e.card.put("chip",chip(e));}catch(JSONException impossible){/* it is a word */}
        }
    }
    /** A guest's, from before they could make none. */
    static void forget(String id){synchronized(LOCK){entries.remove(id);file(id).delete();}}
    /** The home server will never take it. What was made is a draft again, with the reason. now: what the server has, null = nothing.
     *  The draft is on the disk before the workout leaves it: cut off between the two, or with a full disk, this is done once more. */
    static void refused(String id,String why,JSONObject now) throws IOException {
        synchronized(LOCK) {
            Entry e=entries.get(id);
            if(e==null)return;
            if(e.body==null && e.ops.size()>1) {           // deleted here since: that still goes
                e.ops.subList(0,e.ops.size()-1).clear();
                store(e);
                return;
            }
            if(e.body!=null)try {
                String made=CustomDraft.print(e.body),base=now==null?"":CustomDraft.print(now);
                CustomDraft begun=of(e.uid).get(id),d;
                if(now!=null && begun!=null && (begun.base.equals(made) || begun.base.equals(base) && begun.note.equals(why)))d=begun.still();    // it went on from this one, or it is this one
                else if(now!=null && begun==null)d=CustomDraft.of(e.body);
                else {
                    d=CustomDraft.copy(e.body,e.body.getString("title"));
                    d.id=java.util.UUID.nameUUIDFromBytes((id+made).getBytes(StandardCharsets.UTF_8)).toString();       // the same if done once more
                    if(now!=null)why="Another version of it was saved in the meantime. Save this one as a workout of its own.";
                    base="";
                }
                d.base=base;d.note=why;d.changed=System.currentTimeMillis();
                File to=draft(e.uid,d.id);
                newest.put(to,d);
                write(to,e.uid,d);
                if(begun!=null && begun.id.equals(d.id)){begun.base=base;begun.note=why;}      // the page may have it open
                else of(e.uid).put(d.id,d);
            } catch(JSONException odd){throw new IOException(odd);}
            entries.remove(id);
            file(id).delete();
        }
    }
    static String chip(Entry e){return e.waits()?"Saved here":"Custom";}

    /** How the pages show it. */
    private static void dress(Entry e,Map<String,JSONObject> movements) throws IOException {
        if(e.body==null){e.plan=null;return;}
        try {
            JSONArray rows=e.body.getJSONArray("sets");
            Move[] steps=PiPlans.steps(e.id,rows,movements);
            String digest=steps==null?"":PiPlans.recipeDigest(e.body,"custom"),area=e.body.optString("targetArea"),level=e.body.isNull("level")?"":e.body.optString("level");
            if(steps!=null)for(Move m:steps)if(!PiPlans.loggable(movements.get(m.movementId),m.target) || m.target>0 && m.seconds>0)digest="";      // as PiPlans.include
            e.plan=new Plan(e.body.getString("title"),e.id,e.body.isNull("assetId")?"":e.body.optString("assetId"),e.body.optInt("duration"),area,"custom",digest,steps==null?new Move[0]:steps);
            e.display=PiPlans.displayData(e.body,movements,level,area,steps);
            e.card.put("id",e.id).put("chip",chip(e)).put("tags",new JSONArray()).put("level",level).put("completed",e.card.optBoolean("completed")).put("last",e.card.optString("last"));
        } catch(JSONException odd){throw new IOException(odd);}
    }

    /** Puts them into the lists of these people. fresh: just read, not shown yet and not on the screen thread. */
    static void overlay(Household h,boolean fresh) {
        synchronized(LOCK){if(entries==null || entries.isEmpty())return;}
        Map<String,JSONObject> movements=fresh?Recipes.movements():null;   // much to read: not while the screen may wait for the lock
        synchronized(LOCK) {
            for(Entry e:new ArrayList<>(entries.values()))for(Household.Member m:h.members)if(m.uid.equals(e.uid))try {
                if(!e.waits() && !h.offline && h.updated>e.sent) {        // this list was read after it was sent: it knows better
                    entries.remove(e.id);file(e.id).delete();
                    continue;
                }
                h.localEdit();  // a local overlay can disappear even without another server write
                if(fresh && e.body!=null && e.plan==null)dress(e,movements);
                if(e.body==null || e.plan!=null)lay(e,m);
            } catch(IOException | JSONException odd){android.util.Log.w("GymLink","A custom workout is not shown",odd);}
        }
    }
    private static void lay(Entry e,Household.Member m) throws JSONException {
        List<Plan> all=new ArrayList<>();
        boolean in=e.body==null;
        for(Plan p:m.plans) {
            if(!p.id.equals(e.id))all.add(p);
            else if(!in){all.add(e.plan);in=true;}
        }
        if(!in)all.add(e.plan);
        m.plans=all.toArray(new Plan[0]);
        JSONObject display=m.dashboard.optJSONObject("workoutDisplay");
        if(display==null)m.dashboard.put("workoutDisplay",display=new JSONObject());
        if(e.body==null)display.remove(e.id);else display.put(e.id,e.display);
        JSONArray rows=m.dashboard.optJSONArray("customRows"),next=new JSONArray();
        boolean placed=e.body==null;
        for(int i=-1;i<(rows==null?0:rows.length());i++) {
            JSONObject row=i<0?null:rows.optJSONObject(i);
            if(i<0) {                                      // a new one stands first, on a shelf that may not be there yet
                boolean there=false,shelf=false;
                for(int k=0;rows!=null && k<rows.length();k++) {
                    JSONObject r=rows.optJSONObject(k);
                    if(r==null)continue;
                    shelf|=TITLE.equalsIgnoreCase(r.optString("title"));
                    there|=card(r,e.id)!=null;
                }
                if(!there && !shelf && !placed){next.put(new JSONObject().put("title",TITLE).put("cards",new JSONArray().put(e.card)));placed=true;}
                if(there)placed=true;
                continue;
            }
            if(row==null)continue;
            JSONArray cards=row.optJSONArray("cards"),now=new JSONArray();
            if(!placed && TITLE.equalsIgnoreCase(row.optString("title"))){now.put(e.card);placed=true;}
            for(int k=0;cards!=null && k<cards.length();k++) {
                JSONObject c=cards.optJSONObject(k);
                if(c==null || !e.id.equals(c.optString("id")))now.put(c);
                else if(e.body!=null){if(c!=e.card)e.card.put("completed",c.optBoolean("completed")).put("last",c.optString("last"));now.put(e.card);}
            }
            next.put(new JSONObject().put("title",row.optString("title")).put("cards",now));
        }
        m.dashboard.put("customRows",next);
    }
    private static final String TITLE="Custom Workouts";
    private static JSONObject card(JSONObject row,String id) {
        JSONArray cards=row.optJSONArray("cards");
        for(int i=0;cards!=null && i<cards.length();i++)if(cards.optJSONObject(i)!=null && id.equals(cards.optJSONObject(i).optString("id")))return cards.optJSONObject(i);
        return null;
    }

    // ---------------------------------------------------------------- files

    private static File file(String id){return new File(folder,"send-"+id+".json");}
    private static void store(Entry e) throws IOException {
        try {write(file(e.id),e.json().toString());} catch(JSONException impossible){throw new IOException(impossible);}
    }
    /** After a power cut there is the old one or the new one. */
    private static void write(File to,String text) throws IOException {
        if(!folder.isDirectory() && !folder.mkdirs() && !folder.isDirectory())throw new IOException("No folder");
        File part=new File(folder,"part-"+to.getName());
        try(FileOutputStream out=new FileOutputStream(part)){out.write(text.getBytes(StandardCharsets.UTF_8));out.getFD().sync();}
        if(!part.renameTo(to))throw new IOException("Not stored");
    }
    private static String text(File f) throws IOException {
        try(FileInputStream in=new FileInputStream(f)) {
            ByteArrayOutputStream out=new ByteArrayOutputStream();
            byte[] b=new byte[16384];
            for(int n;(n=in.read(b))>0;)out.write(b,0,n);
            return new String(out.toByteArray(),StandardCharsets.UTF_8);
        }
    }
}
