package app.homegym;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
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

/** Personal records. The server stores what the trainer says, so they are found here, in the moment: a set counts against what
 *  the home server knew before the workout, the other sets of this workout, and earlier ones it has not got yet.
 *  The numbers of all movements come in one answer and are kept in a file for a start without the server.
 *  Also remembers the last weight of each movement, for sets the server cannot be asked about. Any thread. */
final class Records {
    static final String STRENGTH="Strength",POWER="Power",VOLUME="BlockVolume";
    static final List<String> NONE=Collections.emptyList();
    private static final int FEW=5,MOST=400;               // the first four sets of a movement are no records
    private static final long AGAIN_MS=30000;
    private Records(){}

    /** A person's bests in one movement, and up to when. */
    static final class Past {
        final int sets;final double strength,power,volume;final long last;
        Past(int sets,double strength,double power,double volume,long last){this.sets=sets;this.strength=strength;this.power=power;this.volume=volume;this.last=last;}
        static final Past NOTHING=new Past(0,0,0,0,0);
        /** One row of /v6/api/users/{uid}/statistics/movements. */
        static Past of(JSONObject o) {
            return new Past(Math.max(o.optInt("totalSets"),0),best(o,"maxOneRepMax"),best(o,"maxConcentricPower"),best(o,"maxBlockVolume"),
                    time(o.isNull("lastPerformedDate")?"":o.optString("lastPerformedDate")));
        }
        private static double best(JSONObject o,String key) {
            JSONObject b=o.optJSONObject(key);
            double v=b==null?0:b.optDouble("value",0);
            return Double.isNaN(v)?0:v;
        }
    }
    /** One lifted set. block names one block of one workout. */
    static final class Done {
        final String movement,block;final long at;final double strength,power,volume;
        Done(String movement,String block,long at,double strength,double power,double volume) {
            this.movement=movement;this.block=block;this.at=at;this.strength=strength;this.power=power;this.volume=volume;
        }
    }

    /** What this set has earned so far. earlier: sets of this workout or later ones than the server's, without this one. */
    static List<String> earned(Past past,List<Done> earlier,Done set,boolean drop) {
        Standing s=new Standing(past,earlier,set);
        if(s.sets+1<FEW)return NONE;
        List<String> out=new ArrayList<>();
        if(!drop && Math.floor(set.strength)>s.strength)out.add(STRENGTH);
        if(Math.floor(set.power)>s.power)out.add(POWER);
        boolean had=s.sets>=FEW && Math.floor(s.before)>s.volume;    // once in a block
        if(!had && Math.floor(s.before+set.volume)>s.volume)out.add(VOLUME);
        return out;
    }
    /** What there was to beat when this set began. before: what the block had by then. */
    static final class Standing {
        final int sets;final double strength,power,volume,before;
        Standing(Past past,List<Done> earlier,Done set) {
            int sets=past.sets;
            double strength=past.strength,power=past.power,volume=past.volume,before=0;
            Map<String,Double> blocks=new HashMap<>();
            for(Done d:earlier) {
                if(!d.movement.equals(set.movement))continue;
                if(d.at>past.last)sets++;
                strength=Math.max(strength,d.strength);power=Math.max(power,d.power);
                if(d.block.equals(set.block))before+=d.volume;
                else {
                    double sum=d.volume+(blocks.containsKey(d.block)?blocks.get(d.block):0);
                    blocks.put(d.block,sum);
                    volume=Math.max(volume,sum);
                }
            }
            this.sets=sets;this.strength=strength;this.power=power;this.volume=volume;this.before=before;
        }
    }

    /** The set as the server will read it. open = reps that are not in a part yet. */
    static Done done(Workout w,LiftTurn t,List<RepResult> open) {
        List<RepResult> reps=new ArrayList<>();
        for(SetResult p:t.parts)reps.addAll(p.reps);
        reps.addAll(open);
        double power=0,volume=0;
        if(t.rules.spring!=null) {                             // only volume: the server keeps no other best of a spring
            for(SetResult p:t.parts)volume+=p.volume;
            for(RepResult r:open)volume+=r.averageWeight;
            return new Done(t.movementId,w.sessionId+"/"+t.block,t.endedWallMs,0,0,volume);
        }
        for(RepResult r:reps){power=Math.max(power,r.maxPower);volume+=r.volume;}
        return new Done(t.movementId,w.sessionId+"/"+t.block,t.endedWallMs,single(reps,t.rules),power,volume);
    }
    /** The weight can change in a break: four reps at 30 lb and six at 45 are ten at 30 or six at 45, and never ten at 45.
     *  So each weight counts with the reps that had at least as much, and the best one is it. LiftHistory and the server do the same. */
    static double single(List<RepResult> reps,RepRules rules) {
        double best=0;
        Set<Double> seen=new HashSet<>();
        for(int i=reps.size()-1;i>=0;i--) {
            RepResult r=reps.get(i);
            if(!seen.add(r.base))continue;
            int n=0;
            for(RepResult o:reps)if(o.base>=r.base)n++;
            best=Math.max(best,single(r,n,rules));
        }
        return best;
    }
    private static double single(RepResult last,int reps,RepRules rules) {
        double lb=last.base+.25*Math.max(reps-1,0)/reps*last.ecc+.35*Math.max(reps-2,0)/reps*(last.chains+last.flex);
        return lb/RepCounter.curve(rules.alternating && rules.counts?reps/2.0:reps)*(rules.bar?2:1);
    }

    // ---- what is known of each person

    private static final class Shelf {
        Map<String,Past> past;                             // null = the server was never reached
        List<Done> own=new ArrayList<>();                  // sets of finished workouts the server's numbers do not hold yet
        final Map<String,double[]> used=new HashMap<>();   // movement to {full weight per arm, reps, time}
        String fresh="";                                   // the workout these numbers were fetched for
        long tried;
    }
    private static final Map<String,Shelf> shelves=new HashMap<>();
    private static ExecutorService work;

    /** For the current set, on the screen thread. Empty while the numbers are not known. */
    static List<String> earned(Workout w,List<LiftTurn> turns,LiftTurn t,List<RepResult> open) {
        return t.reps()+open.size()==0?NONE:earned(w,turns,t,done(w,t,open));
    }
    /** Would the planned reps with this weight be a new best single? */
    static boolean likely(Workout w,List<LiftTurn> turns,LiftTurn t) {
        int reps=Math.max(t.goal,t.reps());
        return t.goal>0 && t.spec!=null && earned(w,turns,t,new Done(t.movementId,"",0,RepCounter.oneRepMax(t.spec,reps,t.rules),0,0)).contains(STRENGTH);
    }
    private static synchronized List<String> earned(Workout w,List<LiftTurn> turns,LiftTurn t,Done now) {
        Shelf s=t.lifter<0 || !t.onMachine() || !t.rules.counts?null:shelves.get(w.uids[t.lifter]);
        if(s==null || s.past==null)return NONE;
        Past past=s.past.get(t.movementId);
        return earned(past==null?Past.NOTHING:past,earlier(s,w,turns,t),now,t.modes.spotter==LoadSpec.DROP);
    }
    private static List<Done> earlier(Shelf s,Workout w,List<LiftTurn> turns,LiftTurn t) {
        List<Done> earlier=new ArrayList<>(s.own);
        for(LiftTurn o:turns)if(o!=t && o.lifter==t.lifter && o.status==LiftTurn.Status.DONE && o.movementId.equals(t.movementId) && o.reps()>0)
            earlier.add(done(w,o,Collections.<RepResult>emptyList()));
        return earlier;
    }
    /** The bests this set was up against, null = not known. */
    static synchronized Standing standing(Workout w,List<LiftTurn> turns,LiftTurn t) {
        Shelf s=t.lifter<0?null:shelves.get(w.uids[t.lifter]);
        if(s==null || s.past==null)return null;
        Past past=s.past.get(t.movementId);
        return new Standing(past==null?Past.NOTHING:past,earlier(s,w,turns,t),done(w,t,Collections.<RepResult>emptyList()));
    }
    /** Changes when other numbers came in. */
    static int news(){return news;}
    private static volatile int news;

    /** Get the numbers of everybody in this workout: from the file at once, from the server when it answers. Asked again after each
     *  set until it did. A server that comes back in the middle knows nothing of this workout before its end. */
    static synchronized void want(Workout w,long now) {
        if(!Recipes.ready())return;                        // unit tests
        for(int i=0;i<w.uids.length;i++) {
            if(Guest.is(w.uids[i]))continue;
            Shelf s=shelves.get(w.uids[i]);
            if(s!=null && (s.fresh.equals(w.sessionId) || s.tried>0 && now-s.tried<AGAIN_MS))continue;
            if(s!=null)s.tried=now;
            int lifter=i;
            if(work==null)work=Executors.newSingleThreadExecutor();
            work.execute(()->load(w,lifter,now));
        }
    }
    /** Only the files: quick, but not on the screen thread. */
    static void recall(Workout w) {
        for(String uid:w.uids) {
            synchronized(Records.class){if(!Recipes.ready() || shelves.containsKey(uid))continue;}
            Shelf s=read(Recipes.read(file(uid)));
            synchronized(Records.class){if(!shelves.containsKey(uid))shelves.put(uid,s);}
            news++;
        }
    }
    private static void load(Workout w,int lifter,long now) {
        String uid=w.uids[lifter];
        recall(w);
        try(PiClient client=new PiClient(w.profileIds[lifter],w.names[lifter])) {
            if(uid.equals(client.uid))learned(uid,w.sessionId,(JSONArray)client.get("/v6/api/users/"+uid+"/statistics/movements"));
        } catch(Exception away){/* the numbers of the last time stay */}
    }
    static void learned(String uid,String session,JSONArray all) {
        Map<String,Past> past=new HashMap<>();
        for(int i=0;i<all.length();i++) {
            JSONObject o=all.optJSONObject(i);
            if(o!=null)past.put(o.optString("movementId"),Past.of(o));
        }
        synchronized(Records.class) {
            Shelf s=shelf(uid);
            s.past=past;s.fresh=session;
            List<Done> missing=new ArrayList<>();
            for(Done d:s.own) {
                Past p=past.get(d.movement);
                if(p==null || d.at>p.last)missing.add(d);
            }
            s.own=missing;
        }
        news++;
        keep(uid);
    }
    private static Shelf shelf(String uid) {
        Shelf s=shelves.get(uid);
        if(s==null)shelves.put(uid,s=new Shelf());
        return s;
    }

    /** The workout is over and saved: its sets count from now on, also before the server has them. */
    static void finished(Workout w,List<LiftTurn> turns) {
        Set<String> who=new HashSet<>();
        synchronized(Records.class) {
            for(LiftTurn t:turns) {
                if(t.lifter<0 || !t.onMachine() || t.reps()==0 && (t.rules.spring==null || t.parts.isEmpty()))continue;
                Shelf s=shelf(w.uids[t.lifter]);
                if(who.add(w.uids[t.lifter]))s.fresh="";
                if(t.rules.counts)s.own.add(done(w,t,Collections.<RepResult>emptyList()));
                if(!t.warmUp || !s.used.containsKey(t.movementId))
                    s.used.put(t.movementId,new double[]{t.spring()?t.spec.level:LiftWeights.whole(t,LiftWeights.full(t)),LiftWeights.full(t),t.endedWallMs});
            }
            for(String uid:who) {
                List<Done> own=shelf(uid).own;
                if(own.size()>MOST)shelf(uid).own=new ArrayList<>(own.subList(own.size()-MOST,own.size()));
            }
        }
        if(Recipes.ready())for(String uid:who)Recipes.later(()->keep(uid));
    }

    /** The weight for a set nobody was asked about, from the last time this person did the movement here: pounds per arm, -1 = never. */
    static synchronized double guess(Workout w,LiftTurn t) {
        Shelf s=t.lifter<0?null:shelves.get(w.uids[t.lifter]);
        double[] u=s==null?null:s.used.get(t.movementId);
        if(u==null)return -1;
        if(t.spring())return u[0];                       // the level
        int reps=WeightRule.repsFor(t.goal,t.seconds);
        double part=t.rules.alternating?2:1,ratio=reps==0?1:LiftWeights.more(RepCounter.curve(reps/part)/RepCounter.curve(u[1]/part));
        return Math.max(Math.rint(u[0]*t.percent/100*ratio*2)/2,.5);
    }

    // ---- the file

    private static String file(String uid){return "past-"+uid;}
    private static void keep(String uid) {
        if(Guest.is(uid))return;
        String text;
        synchronized(Records.class){text=write(shelf(uid));}
        if(text!=null && Recipes.ready())Recipes.write(file(uid),text);
    }
    private static String write(Shelf s) {
        try {
            JSONObject past=new JSONObject(),used=new JSONObject();
            JSONArray own=new JSONArray();
            if(s.past!=null)for(Map.Entry<String,Past> e:s.past.entrySet()) {
                Past p=e.getValue();
                past.put(e.getKey(),new JSONArray().put(p.sets).put(p.strength).put(p.power).put(p.volume).put(p.last));
            }
            for(Done d:s.own)own.put(new JSONArray().put(d.movement).put(d.block).put(d.at).put(LiftJson.finite(d.strength)).put(LiftJson.finite(d.power)).put(LiftJson.finite(d.volume)));
            for(Map.Entry<String,double[]> e:s.used.entrySet())used.put(e.getKey(),new JSONArray().put(e.getValue()[0]).put(e.getValue()[1]).put(e.getValue()[2]));
            return new JSONObject().put("past",s.past==null?null:past).put("own",own).put("used",used).toString();
        } catch(JSONException impossible){return null;}
    }
    private static Shelf read(String text) {
        Shelf s=new Shelf();
        if(text==null)return s;
        try {
            JSONObject o=new JSONObject(text),past=o.optJSONObject("past"),used=o.getJSONObject("used");
            JSONArray own=o.getJSONArray("own"),names=past==null?null:past.names();
            if(past!=null)s.past=new HashMap<>();
            for(int i=0;names!=null && i<names.length();i++) {
                JSONArray p=past.getJSONArray(names.getString(i));
                s.past.put(names.getString(i),new Past(p.getInt(0),p.getDouble(1),p.getDouble(2),p.getDouble(3),p.getLong(4)));
            }
            for(int i=0;i<own.length();i++) {
                JSONArray d=own.getJSONArray(i);
                s.own.add(new Done(d.getString(0),d.getString(1),d.getLong(2),d.getDouble(3),d.getDouble(4),d.getDouble(5)));
            }
            names=used.names();
            for(int i=0;names!=null && i<names.length();i++) {
                JSONArray u=used.getJSONArray(names.getString(i));
                s.used.put(names.getString(i),new double[]{u.getDouble(0),u.getDouble(1),u.getDouble(2)});
            }
            return s;
        } catch(JSONException damaged){return new Shelf();}
    }
    static synchronized void forget(){shelves.clear();}     // unit tests

    /** The server's times, in UTC, with or without fractions. */
    static long time(String iso) {
        if(iso.length()<19)return 0;
        try {
            SimpleDateFormat f=new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss",Locale.US);
            f.setTimeZone(TimeZone.getTimeZone("UTC"));
            java.util.regex.Matcher m=java.util.regex.Pattern.compile("(\\.\\d{1,9})?(Z|[+-]\\d\\d:?\\d\\d)?").matcher(iso.substring(19));
            if(!m.matches())return 0;
            long ms=f.parse(iso.substring(0,19)).getTime();
            if(m.group(1)!=null)ms+=Math.round(Double.parseDouble("0"+m.group(1))*1000);
            String zone=m.group(2);
            if(zone!=null && zone.length()>1) {
                String z=zone.replace(":","");
                ms-=(z.charAt(0)=='-'?-1:1)*(Integer.parseInt(z.substring(1,3))*60+Integer.parseInt(z.substring(3)))*60000L;
            }
            return ms;
        } catch(ParseException | NumberFormatException bad){return 0;}
    }
}
