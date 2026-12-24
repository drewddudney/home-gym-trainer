package app.homegym;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

import app.homegym.LiftSheet.Mode;

/** A custom workout while it is built: blocks of places, each place a movement or a rest with its own sets. It is read from and written as the rows
 *  that the home server and the phone share, too: round by round, one place after the other. No screen, no files. */
final class CustomDraft {
    static final String REST=PiPlans.REST;
    /** As far as the phone's builder goes, so that it can show whatever is made here. ROWS is the server's own limit. */
    static final int NAME=60,ROUNDS=10,TOGETHER=12,BLOCKS=20,ROWS=512,REPS=100,SECONDS=600,PERCENT=150;
    static final int PAUSE=30,WARM_UP=60;
    /** Names of the weight modes in a row, in the order of LiftSheet.Mode. */
    static final String[] FLAGS={"flex","eccentric","chains","spotter","burnout","dropSet"};
    private static final String[] PLAIN={"calibration","practice","progressive","skipSetup","skipDemo","finalSet"};
    /** What the server takes back for a workout and for a row. The other fields of older workouts are its own notes. */
    private static final Set<String> FIELDS=words("id title shortDescription description chips level assetId duration tags bodyRegions groupIds coachId programId"
            +" programWeek programDay workoutNumber targetArea type userId publishState trainingTypeIds style sets goalIds publishedAt isImported live programWorkoutId"
            +" recoveryWeight playbackType trainingEffectGoals supportedDevices createdSource accessories estimatedVolume"),
            ROW=words("id workoutId originalMovementId movementId prescribedReps prescribedDuration blockStart sortOrder modelId repetition repetitionTotal blockNumber burnout"
            +" spotter eccentric chains flex skipSetup skipDemo finalSet practice calibration progressive weightPercentage warmUp focus setGroup round description movementSide"
            +" progressiveType autoReplacementReason dropSet prescribedResistanceLevel");

    /** One set. */
    static final class Dose {
        String id;
        int reps,seconds,percent;                          // percent of the suggested weight
        boolean warmUp;
        final boolean[] modes=new boolean[6];
        JSONObject row;                                    // as it was stored, for what is not shown here. null = made here
        Dose(int reps,int seconds){id=UUID.randomUUID().toString();this.reps=reps;this.seconds=seconds;percent=100;}
        private Dose(Dose d) {
            id=d.id;reps=d.reps;seconds=d.seconds;percent=d.percent;warmUp=d.warmUp;row=d.row;
            System.arraycopy(d.modes,0,modes,0,6);
        }
        Dose again(){Dose d=new Dose(this);d.id=UUID.randomUUID().toString();return d;}
        boolean like(Dose o){return reps==o.reps && seconds==o.seconds && percent==o.percent && warmUp==o.warmUp && Arrays.equals(modes,o.modes);}
    }
    static final class Place {
        final String movement;
        final List<Dose> sets=new ArrayList<>();           // may hold more than are played: they come back with the rounds
        int count;
        Place(String movement,Dose first,int count){this.movement=movement;if(first!=null)sets.add(first);fit(count);}
        boolean rest(){return REST.equals(movement);}
        void fit(int n){while(sets.size()<n)sets.add(sets.get(sets.size()-1).again());count=n;}
        List<Dose> played(){return sets.subList(0,count);}
    }
    static final class Block {
        final List<Place> places=new ArrayList<>();
        int rounds=1;
        int movements(){int n=0;for(Place p:places)if(!p.rest())n++;return n;}
        String kind(){int n=movements();return n==0?"REST":n==1?"SINGLE":n==2?"SUPERSET":"CIRCUIT";}
        private boolean paused(){return !places.isEmpty() && places.get(places.size()-1).rest();}
        private boolean pausedInside(){for(int i=0;i+1<places.size();i++)if(places.get(i).rest())return true;return false;}
        void rounds(int n) {
            for(Place p:places)p.fit(p.count==rounds?n:Math.min(p.count,n));
            rounds=n;
        }
    }

    String id=UUID.randomUUID().toString(),title="";
    final List<Block> blocks=new ArrayList<>();
    JSONObject source;                                     // the stored workout it was read from, null = none
    String base="";                                        // print() of the one it takes the place of, "" = it is a new one
    /** Why it is a draft again: what the home server said when it was sent. */
    String note="";
    long changed;

    // ---------------------------------------------------------------- the stored workout and back

    static CustomDraft of(JSONObject detail) throws JSONException {
        CustomDraft d=new CustomDraft();
        d.id=detail.getString("id");d.title=detail.optString("title").trim();
        d.source=kept(detail);d.base=print(detail);
        JSONArray rows=d.source.getJSONArray("sets");
        for(int i=0;i<rows.length();) {
            int end=i+1,number=rows.getJSONObject(i).optInt("blockNumber",1);
            while(end<rows.length() && rows.getJSONObject(end).optInt("blockNumber",1)==number)end++;
            List<JSONObject> own=new ArrayList<>();
            for(;i<end;i++)own.add(rows.getJSONObject(i));
            Block b=tidy(own,end==rows.length());
            d.blocks.add(b!=null?b:loose(own));
        }
        return d;
    }
    /** The same under new names. */
    static CustomDraft copy(JSONObject detail,String title) throws JSONException {
        CustomDraft d=of(detail);
        d.title=title;d.anew();
        return d;
    }
    /** From now on a workout of its own. */
    void anew() throws JSONException {
        id=UUID.randomUUID().toString();base="";
        if(source!=null){source=new JSONObject(source.toString()).put("createdSource","WorkoutBuilder");source.remove("publishedAt");}
        for(Block b:blocks)for(Place p:b.places)for(Dose s:p.sets)s.id=UUID.randomUUID().toString();
    }
    /** As it is now, for the thread that writes it down. The stored rows are never changed, so both may have them. */
    CustomDraft still() {
        CustomDraft d=new CustomDraft();
        d.id=id;d.title=title;d.source=source;d.base=base;d.note=note;d.changed=changed;
        for(Block b:blocks) {
            Block to=new Block();
            to.rounds=b.rounds;d.blocks.add(to);
            for(Place p:b.places) {
                Place q=new Place(p.movement,null,0);
                for(Dose s:p.sets)q.sets.add(new Dose(s));
                q.count=p.count;to.places.add(q);
            }
        }
        return d;
    }
    /** The stored workout under another name and else untouched, also where its sets are counted in a way this page would not write. */
    static JSONObject named(JSONObject detail,String title) throws JSONException {
        JSONObject o=new JSONObject(detail.toString());
        only(o,FIELDS);
        JSONArray rows=o.getJSONArray("sets");
        for(int i=0;i<rows.length();i++)only(rows.getJSONObject(i),ROW);
        return o.put("title",title.trim());
    }
    /** The same once more, for uid. */
    static JSONObject twin(JSONObject detail,String title,String uid) throws JSONException {
        String id=UUID.randomUUID().toString();
        JSONObject o=named(detail,title).put("id",id).put("userId",uid).put("type","Custom").put("live",false).put("createdSource","WorkoutBuilder").put("publishedAt",today());
        JSONArray rows=o.getJSONArray("sets");
        for(int i=0;i<rows.length();i++)rows.getJSONObject(i).put("id",UUID.randomUUID().toString()).put("workoutId",id);
        return o;
    }
    private static String today() {
        java.text.SimpleDateFormat utc=new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'000Z'",Locale.US);
        utc.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
        return utc.format(new java.util.Date());
    }
    /** Without what the server adds by itself. */
    static JSONObject kept(JSONObject detail) throws JSONException {
        JSONObject o=new JSONObject(detail.toString());
        only(o,FIELDS);
        JSONArray rows=o.optJSONArray("sets");
        if(rows==null)throw new JSONException("no sets");
        for(int i=0;i<rows.length();i++){only(rows.getJSONObject(i),ROW);rows.getJSONObject(i).put("sortOrder",i);}
        return o;
    }
    private static void only(JSONObject o,Set<String> names) {
        List<String> gone=new ArrayList<>();
        for(java.util.Iterator<String> i=o.keys();i.hasNext();){String k=i.next();if(!names.contains(k))gone.add(k);}
        for(String k:gone)o.remove(k);
    }
    /** null when these rows are not whole rounds of the same places. */
    private static Block tidy(List<JSONObject> rows,boolean last) {
        TreeMap<Integer,Place> places=new TreeMap<>();
        Block b=new Block();
        for(JSONObject r:rows) {
            int at=r.optInt("setGroup");
            Place p=places.get(at);
            if(p==null)places.put(at,p=new Place(r.optString("movementId"),null,0));
            if(!p.movement.equals(r.optString("movementId")))return null;
            p.sets.add(dose(r));p.count++;
            b.rounds=Math.max(b.rounds,p.count);
        }
        b.places.addAll(places.values());
        // Nobody rests after the last set, so its row was left out. It is needed again when a block follows.
        Place end=b.places.get(b.places.size()-1);
        JSONObject first=rows.get(0);
        if(last && end.rest() && end.count==b.rounds-1 && end.sets.get(0).row.optInt("repetitionTotal")==b.rounds) {
            Dose more=end.sets.get(0).again();
            more.row=null;end.sets.add(more);end.count++;
        }
        List<JSONObject> again=new ArrayList<>();
        try {
            rows(b,first.optInt("blockNumber",1),first.optString("workoutId"),again);
            trim(again);
            if(again.size()!=rows.size())return null;
            for(int i=0;i<again.size();i++)if(!row(again.get(i)).toString().equals(row(rows.get(i)).toString()))return null;
        } catch(JSONException odd){return null;}
        return b;
    }
    /** Every row a place of its own: nothing is lost, only the rounds are written out. */
    private static Block loose(List<JSONObject> rows) {
        Block b=new Block();
        for(JSONObject r:rows)b.places.add(new Place(r.optString("movementId"),dose(r),1));
        return b;
    }
    private static Dose dose(JSONObject r) {
        Dose d=new Dose(Math.max(0,r.optInt("prescribedReps")),Math.max(0,r.optInt("prescribedDuration")));
        d.id=r.optString("id");d.percent=r.optInt("weightPercentage",100);d.warmUp=r.optBoolean("warmUp");d.row=r;
        for(int i=0;i<6;i++)d.modes[i]=r.optBoolean(FLAGS[i]);
        return d;
    }

    private static void rows(Block b,int number,String workout,List<JSONObject> out) throws JSONException {
        for(int round=1;round<=b.rounds;round++)for(int i=0;i<b.places.size();i++) {
            Place p=b.places.get(i);
            if(round>p.count)continue;
            Dose d=p.sets.get(round-1);
            JSONObject r=d.row==null?new JSONObject():new JSONObject(d.row.toString());
            r.put("id",d.id).put("workoutId",workout).put("movementId",p.movement);
            goal(r,"prescribedReps",d.reps);goal(r,"prescribedDuration",d.seconds);
            r.put("repetition",round).put("repetitionTotal",p.count).put("blockNumber",number).put("setGroup",i+1).put("round",round);
            for(int k=0;k<6;k++)r.put(FLAGS[k],d.modes[k]);
            if(d.row==null){for(String k:PLAIN)r.put(k,false);r.put("description","");}
            r.put("weightPercentage",d.percent).put("warmUp",d.warmUp);
            if(r.isNull("focus"))r.put("focus","");
            if(r.isNull("movementSide"))r.put("movementSide","Both");
            for(String k:ROW)if(!r.has(k))r.put(k,JSONObject.NULL);        // as the server gives it back: the same recipe before and after
            if(d.row==null)r.put(MADE,true);
            out.add(r);
        }
    }
    private static final String MADE="made here";          // only between rows() and trim()
    private static void goal(JSONObject r,String key,int value) throws JSONException {
        if(value>0)r.put(key,value);else if(!r.isNull(key))r.remove(key);
    }
    /** No rest before the first set and none added after the last one. */
    private static void trim(List<JSONObject> rows) throws JSONException {
        while(!rows.isEmpty() && REST.equals(rows.get(0).optString("movementId")))rows.remove(0);
        for(int n;(n=rows.size()-1)>=0 && REST.equals(rows.get(n).optString("movementId")) && rows.get(n).has(MADE);)rows.remove(n);
        int block=-1;
        for(int i=0;i<rows.size();i++) {
            JSONObject r=rows.get(i);
            r.remove(MADE);
            r.put("sortOrder",i).put("blockStart",r.getInt("blockNumber")!=block);
            block=r.getInt("blockNumber");
        }
    }
    JSONArray rows() throws JSONException {
        List<JSONObject> out=new ArrayList<>();
        int number=0;
        for(Block b:blocks)if(!b.places.isEmpty())rows(b,++number,id,out);
        trim(out);
        JSONArray all=new JSONArray();
        for(JSONObject r:out)all.put(r);
        return all;
    }

    /** The whole workout for the home server. */
    JSONObject body(String uid,Map<String,JSONObject> movements) throws JSONException {
        JSONArray rows=rows();
        JSONObject o=source==null?new JSONObject():new JSONObject(source.toString());
        if(source==null) {
            o.put("shortDescription","").put("description","").put("level","").put("tags",JSONObject.NULL).put("publishState","published")
                    .put("groupIds",new JSONArray()).put("coachId","00000000-0000-0000-0000-000000000000")
                    .put("trainingTypeIds",new JSONArray()).put("goalIds",new JSONArray()).put("trainingEffectGoals",new JSONArray())
                    .put("playbackType","MiniDemo").put("isImported",false).put("recoveryWeight",false)
                    .put("createdSource","WorkoutBuilder")
                    .put("chips",new JSONArray().put(new JSONObject().put("label","Custom").put("icon",JSONObject.NULL)));
        }
        if(o.isNull("publishedAt"))o.put("publishedAt",today());
        o.put("id",id).put("title",title.trim()).put("type","Custom").put("userId",uid).put("live",false).put("sets",rows);
        if(source==null || !print(rows,false).equals(print(source.getJSONArray("sets"),false))) {
            About about=about(movements);
            o.put("duration",about.seconds).put("targetArea",about.area).put("bodyRegions",new JSONArray(about.muscles)).put("accessories",new JSONArray(about.kit));
        }
        return o;
    }

    /** The same workout to a lifter, whatever order or empty fields the home server gives it. */
    static String print(JSONObject detail) {
        JSONArray rows=detail.optJSONArray("sets");
        return hash(detail.optString("id")+"\n"+detail.optString("title").trim()+"\n"+(rows==null?"":print(rows,true)));
    }
    private static String print(JSONArray rows,boolean ids) {
        StringBuilder s=new StringBuilder();
        for(int i=0;i<rows.length();i++){JSONObject r=rows.optJSONObject(i);s.append(r==null?"":(ids?r.optString("id")+" ":"")+row(r)).append('\n');}
        return s.toString();
    }
    private static StringBuilder row(JSONObject r) {
        StringBuilder s=new StringBuilder(r.optString("movementId"));
        for(String k:new String[]{"prescribedReps","prescribedDuration","blockNumber","setGroup","round","repetition","repetitionTotal"})s.append(' ').append(r.optInt(k));
        s.append(' ').append(r.optInt("weightPercentage",100)).append(r.optBoolean("warmUp")?" W":" ");
        for(String k:FLAGS)s.append(r.optBoolean(k)?'x':'-');
        return s;
    }
    private static String hash(String text) {
        try {
            StringBuilder hex=new StringBuilder();
            for(byte b:MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)))hex.append(Integer.toHexString((b&255)+256).substring(1));
            return hex.toString();
        } catch(java.security.NoSuchAlgorithmException missing){throw new IllegalStateException(missing);}
    }

    // ---------------------------------------------------------------- what may be asked of a movement

    static boolean machine(JSONObject m){return m!=null && m.optBoolean("onMachine");}
    /** The trainer counts its repetitions. Everything else goes by the clock. */
    static boolean counted(JSONObject m) {
        JSONObject info=m==null?null:m.optJSONObject("onMachineInfo");
        return machine(m) && m.optBoolean("countReps",true) && (info==null || "Standard".equals(info.optString("resistanceType","Standard")));
    }
    /** Smart Flex only with the two curves this app gives on the trainer (LiftPlan): with another one the set would be plain weight. */
    static boolean allowed(JSONObject m,Mode w,Dose d) {
        if(!counted(m) || !LiftSheet.allowed(m,w))return false;
        if(w==Mode.FLEX)return LiftSheet.curve(m)==2 || LiftSheet.curve(m)==3;
        return w!=Mode.DROP || d.reps>0;                   // a drop set ends by itself: without reps there is nothing to weigh it by
    }
    /** As beside the dial: flex stands alone, one kind of help at a time. */
    static void mode(Dose d,Mode w,boolean on) {
        int k=w.ordinal();
        if(on && k==0)d.modes[1]=d.modes[2]=false;
        if(on && (k==1 || k==2))d.modes[0]=false;
        if(on && k>2)d.modes[3]=d.modes[4]=d.modes[5]=false;
        d.modes[k]=on;
    }
    /** From reps to the clock or back. */
    static void timed(Dose d,boolean clock,JSONObject m) {
        if(clock==(d.reps==0))return;
        d.reps=clock?0:first(m);d.seconds=clock?30:0;
        if(clock)d.modes[Mode.DROP.ordinal()]=false;
    }
    /** Alternating movements count both arms. */
    private static int first(JSONObject m){return m!=null && m.optBoolean("isAlternating")?20:10;}
    private static Dose fresh(JSONObject m){return counted(m)?new Dose(first(m),0):new Dose(0,30);}

    // ---------------------------------------------------------------- building

    /** Picked movements at the end: each a block of its own, or all of them one block. */
    void add(List<JSONObject> picked,boolean together) {
        Block all=null;
        for(JSONObject m:picked) {
            if(all==null || !together)blocks.add(all=new Block());
            all.places.add(new Place(m.optString("id"),fresh(m),1));
            if(!together)pause(all);
        }
        if(together && all!=null)pause(all);
        for(int i=blocks.size()-1,n=together?1:picked.size();i>=0 && n>0;i--,n--)blocks.get(i).rounds(3);
    }
    private static void pause(Block b){b.places.add(new Place(REST,new Dose(0,PAUSE),b.rounds));}
    /** Picked movements into a block that is there. */
    void add(Block to,List<JSONObject> picked) {
        for(JSONObject m:picked) {
            Block one=new Block();
            one.places.add(new Place(m.optString("id"),fresh(m),1));
            one.rounds(to.rounds);
            if(!to.pausedInside() && to.paused())one.places.add(to.places.remove(to.places.size()-1));   // the rest stays behind everything
            to.places.addAll(one.places);
        }
    }
    /** The block below becomes part of this one. */
    void join(int at) {
        Block a=blocks.get(at),b=blocks.remove(at+1);
        b.rounds(a.rounds);
        if(!a.pausedInside() && a.paused() && b.paused())a.places.remove(a.places.size()-1);
        a.places.addAll(b.places);
    }
    /** Every movement on its own, with the rest behind it, or the one at the end of the round. */
    void split(int at) {
        Block b=blocks.remove(at);
        Dose rest=b.paused()?b.places.get(b.places.size()-1).sets.get(0):null;
        for(int i=0;i<b.places.size();i++) {
            Place p=b.places.get(i);
            if(p.rest())continue;
            Block one=new Block();
            one.rounds=p.count;one.places.add(p);
            if(i+1<b.places.size() && b.places.get(i+1).rest())one.places.add(b.places.get(i+1));
            else if(rest!=null){Dose d=new Dose(0,rest.seconds);one.places.add(new Place(REST,d,p.count));}
            for(Place x:one.places)x.fit(one.rounds);
            blocks.add(at++,one);
        }
    }
    /** Two movements change places, the rests between them stay. */
    void move(Block b,Place p,int way) {
        int from=b.places.indexOf(p),to=from+way;
        while(to>=0 && to<b.places.size() && b.places.get(to).rest())to+=way;
        if(from>=0 && to>=0 && to<b.places.size())Collections.swap(b.places,from,to);
    }
    void move(int block,int way){if(block+way>=0 && block+way<blocks.size())Collections.swap(blocks,block,block+way);}
    void remove(Block b,Place p) {
        int at=b.places.indexOf(p);
        if(at<0)return;
        boolean behindRest=at==0 || b.places.get(at-1).rest();
        b.places.remove(at);
        if(!p.rest() && behindRest && at<b.places.size() && b.places.get(at).rest())b.places.remove(at);
        if(b.movements()==0)blocks.remove(b);
        else {
            int most=0;                                    // the longest place may be the one that is gone
            for(Place x:b.places)if(!x.rest())most=Math.max(most,x.count);
            if(most<b.rounds)b.rounds(most);
        }
    }
    /** seconds 0 = no rest behind this movement. */
    void rest(Block b,Place after,int seconds) {
        int at=b.places.indexOf(after)+1;
        Place r=at<b.places.size() && b.places.get(at).rest()?b.places.get(at):null;
        if(seconds<=0){if(r!=null)b.places.remove(r);return;}
        if(r==null)b.places.add(at,r=new Place(REST,new Dose(0,seconds),after.count));
        for(Dose d:r.sets)d.seconds=seconds;
    }
    static Place restAfter(Block b,Place p) {
        int at=b.places.indexOf(p)+1;
        return at<b.places.size() && b.places.get(at).rest()?b.places.get(at):null;
    }
    int movements(){int n=0;for(Block b:blocks)n+=b.movements();return n;}

    // ---------------------------------------------------------------- what it comes to

    static final class About {
        int seconds;
        String area="";
        final List<String> muscles=new ArrayList<>(),kit=new ArrayList<>();
        int minutes(){return Math.max(1,Math.round(seconds/60f));}
    }
    /** Time, muscles and equipment as the workouts there are have them. Time: 15 s to change over and 5 s for a rep. */
    About about(Map<String,JSONObject> movements) {
        About a=new About();
        Map<String,Integer> seen=new LinkedHashMap<>();
        Set<String> regions=new HashSet<>();
        int sets=0,rest=0;
        for(Block b:blocks)for(Place p:b.places) {
            JSONObject m=movements.get(p.movement);
            int sides=m!=null && m.optBoolean("isTwoSided")?2:1;
            rest=0;
            for(Dose d:p.played())if(p.rest())a.seconds+=rest=d.seconds;else a.seconds+=sides*(15+(d.seconds>0?d.seconds:5*d.reps));
            if(p.rest() || m==null)continue;
            sets+=p.count;
            if(!m.isNull("bodyRegionDisplay"))regions.add(m.optString("bodyRegionDisplay"));
            JSONArray own=m.optJSONArray("muscleGroups"),more=m.optJSONArray("offMachineAccessories");
            for(int i=0;own!=null && i<own.length();i++){Integer n=seen.get(own.optString(i));seen.put(own.optString(i),(n==null?0:n)+p.count);}
            String kit=MovementPage.accessory(m);
            if(!kit.isEmpty() && !a.kit.contains(kit))a.kit.add(kit);
            for(int i=0;more!=null && i<more.length();i++)if(!a.kit.contains(more.optString(i)))a.kit.add(more.optString(i));
        }
        a.seconds-=rest;                                   // nobody rests after the last set
        boolean up=regions.contains("UPPER BODY"),down=regions.contains("LOWER BODY");
        a.area=up && down?"FULL BODY":up?"UPPER BODY":down?"LOWER BODY":regions.contains("CORE")?"CORE":"FULL BODY";
        // Abs, obliques and forearms hold the body in almost everything. They are named only where the workout is for them.
        for(Map.Entry<String,Integer> e:seen.entrySet())
            if(e.getValue()*10>=sets && ("CORE".equals(a.area) || !Matches.holding(e.getKey())))a.muscles.add(e.getKey());
        if(a.muscles.isEmpty())a.muscles.addAll(seen.keySet());
        return a;
    }
    int sets(){int n=0;for(Block b:blocks)for(Place p:b.places)if(!p.rest())n+=p.count;return n;}

    /** What is missing, in a sentence; "" = nothing that can be seen at once. */
    String lacks() {
        if(movements()==0)return "Add a movement first.";
        if(title.trim().isEmpty())return "Give the workout a name.";
        return blocks.size()>BLOCKS?"There are "+blocks.size()+" blocks. "+BLOCKS+" is the most.":"";
    }
    /** "" = it can be saved. The same readers that start it later have the last word. */
    String problem(String uid,Map<String,JSONObject> movements) {
        String no=lacks();
        if(!no.isEmpty())return no;
        try {
            JSONObject body=body(uid,movements);
            JSONArray rows=body.getJSONArray("sets");
            if(rows.length()>ROWS)return "That is too long: "+rows.length()+" sets and rests. "+ROWS+" is the most.";
            LiftPlan.read(body,movements,new Workout("",new String[]{uid},new String[]{""},new String[]{""},new String[]{""},body,"custom",0,false));
            if(PiPlans.steps(id,rows,movements)==null)return "This app could not play it like this.";
            return "";
        } catch(LiftPlan.Refused why){return why.getMessage()+".";}
        catch(Exception odd){return "This workout could not be put together.";}
    }

    // ---------------------------------------------------------------- words

    static String clock(int seconds){return seconds%60==0 && seconds>=60?seconds/60+" min":seconds>90?seconds/60+":"+(seconds%60<10?"0":"")+seconds%60+" min":seconds+" sec";}
    static String goal(Dose d){return d.reps>0?d.reps+" reps"+(d.seconds>0?" in "+clock(d.seconds):""):clock(d.seconds);}
    static String sides(JSONObject m){return m!=null && m.optBoolean("isTwoSided")?" per side":"";}
    static String line(Dose d,JSONObject m) {
        StringBuilder s=new StringBuilder(goal(d)).append(sides(m));
        if(d.percent!=100 && counted(m))s.append("  •  ").append(d.percent).append(" %");
        if(d.warmUp)s.append("  •  Warm-up");
        for(Mode w:Mode.values())if(d.modes[w.ordinal()])s.append("  •  ").append(word(w));
        return s.toString();
    }
    static String word(Mode w){return word(LiftSheet.NAMES[w.ordinal()]);}
    static String word(String caps){String n=caps.toLowerCase(Locale.US);return n.substring(0,1).toUpperCase(Locale.US)+n.substring(1);}
    /** All sets of a place in one line: what they share, and what only some have. */
    static String line(Place p,JSONObject m) {
        List<Dose> all=p.played();
        Dose one=all.get(0);
        boolean same=true;
        for(Dose d:all)same&=d.like(one);
        if(same)return line(one,m);
        StringBuilder s=new StringBuilder();
        boolean reps=true,goals=true;
        int low=1000,high=0;
        for(Dose d:all){reps&=d.reps>0 && d.seconds==0;goals&=goal(d).equals(goal(one));low=Math.min(low,d.percent);high=Math.max(high,d.percent);}
        if(goals)s.append(goal(one));
        else if(reps)for(int i=0;i<all.size();i++)s.append(i==0?"":", ").append(all.get(i).reps).append(i+1==all.size()?" reps":"");
        else for(int i=0,to;i<all.size();i=to) {             // "9 × 10 reps, 30 sec": the same goal in a row is said once
            String g=goal(all.get(i));
            for(to=i+1;to<all.size() && goal(all.get(to)).equals(g);)to++;
            s.append(i==0?"":", ").append(to-i>1?to-i+" × ":"").append(g);
        }
        s.append(sides(m));
        if((low!=100 || high!=100) && counted(m))s.append("  •  ").append(low==high?"":low+"–").append(high).append(" %");
        for(int k=-1;k<6;k++) {
            StringBuilder which=new StringBuilder();
            int n=0;
            for(int i=0;i<all.size();i++)if(k<0?all.get(i).warmUp:all.get(i).modes[k]){which.append(n++==0?"":", ").append(i+1);}
            if(n>0)s.append("  •  ").append(k<0?"Warm-up":word(Mode.values()[k])).append(n==all.size()?"":(n==1?" in set ":" in sets ")+which);
        }
        return s.toString();
    }

    // ---------------------------------------------------------------- the file

    JSONObject json() throws JSONException {
        JSONArray all=new JSONArray();
        for(Block b:blocks) {
            JSONArray places=new JSONArray();
            for(Place p:b.places) {
                JSONArray sets=new JSONArray();
                for(Dose d:p.sets) {
                    StringBuilder modes=new StringBuilder();
                    for(boolean on:d.modes)modes.append(on?'x':'-');
                    sets.put(new JSONObject().put("id",d.id).put("reps",d.reps).put("seconds",d.seconds).put("percent",d.percent).put("warmUp",d.warmUp)
                            .put("modes",modes.toString()).put("row",d.row==null?JSONObject.NULL:d.row));
                }
                places.put(new JSONObject().put("movement",p.movement).put("count",p.count).put("sets",sets));
            }
            all.put(new JSONObject().put("rounds",b.rounds).put("places",places));
        }
        return new JSONObject().put("id",id).put("title",title).put("note",note).put("changed",changed).put("base",base).put("source",source==null?JSONObject.NULL:source).put("blocks",all);
    }
    static CustomDraft read(JSONObject o) throws JSONException {
        CustomDraft d=new CustomDraft();
        d.id=o.getString("id");d.title=o.getString("title");d.note=o.optString("note");d.changed=o.optLong("changed");d.base=o.getString("base");d.source=o.optJSONObject("source");
        JSONArray all=o.getJSONArray("blocks");
        for(int i=0;i<all.length();i++) {
            Block b=new Block();
            b.rounds=all.getJSONObject(i).getInt("rounds");
            JSONArray places=all.getJSONObject(i).getJSONArray("places");
            for(int k=0;k<places.length();k++) {
                JSONObject from=places.getJSONObject(k);
                Place p=new Place(from.getString("movement"),null,0);
                JSONArray sets=from.getJSONArray("sets");
                for(int n=0;n<sets.length();n++) {
                    JSONObject s=sets.getJSONObject(n);
                    Dose x=new Dose(s.getInt("reps"),s.getInt("seconds"));
                    x.id=s.getString("id");x.percent=s.getInt("percent");x.warmUp=s.getBoolean("warmUp");x.row=s.optJSONObject("row");
                    for(int f=0;f<6;f++)x.modes[f]=s.getString("modes").charAt(f)=='x';
                    p.sets.add(x);
                }
                p.count=from.getInt("count");
                if(p.count<1 || p.count>p.sets.size())throw new JSONException("sets");
                b.places.add(p);
            }
            d.blocks.add(b);
        }
        return d;
    }
    private static Set<String> words(String s){return new HashSet<>(Arrays.asList(s.split(" ")));}
}
