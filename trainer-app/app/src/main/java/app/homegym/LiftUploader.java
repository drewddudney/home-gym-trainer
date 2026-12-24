package app.homegym;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;

/** Sends what LiftStore has queued, during the workout as well: each person's requests in their order, one at a time.
 *  Runs on RecordingQueue's worker, which also decides when to try again. A repeated request changes nothing on the server. */
final class LiftUploader {
    /** left = something must be tried again later. moved = at least one request went through. finished = the server has a
     *  workout it did not have before. */
    static final class Round {boolean left,moved,finished;}
    enum Next {
        LATER,          // not now: keep it and try again
        EARLY,          // it lies in the server's future: one of the two clocks is wrong
        COMPARE,        // the server has something else under this id. Perhaps it is the same after all
        RESEND,         // it does not know the workout any more
        SKIP,           // only a help for the server; the rest can go on without it
        REFUSE,         // not in this form
        GONE            // there is nobody to save it for: it stays here until the next start of the app
    }
    private static final String TAG="GymLink";
    private static final int DEEPEST=6,TRIES=3,PATIENT=12;     // 12 are half an hour
    private static final long SOON_MS=300000,NOW_MS=60000;
    // One sign-in per person for the whole workout. Worker thread only.
    private static final Map<String,PiClient> people=new HashMap<>();
    private static final Map<String,Integer> paired=new HashMap<>();   // how often a start was tried as one of a pair again
    private LiftUploader(){}

    static Round send(Context c) {
        Round round=new Round();
        try {
            if(!LiftStore.toSend(c).isEmpty() || !people.isEmpty())HouseholdRoute.powered(()->round(c,round));
        } catch(Exception e) {                                 // no connection, or a server that is not ours
            round.left=true;
            Log.w(TAG,"Lifts wait: "+e);
        }
        return round;
    }
    private static void round(Context c,Round round) throws Exception {
        if(!HouseholdRoute.authoritative())throw new HouseholdRoute.Unavailable();
        Set<String> tired=new HashSet<>();
        for(boolean moved=true;moved;) {                       // one person's request may be waiting for the other's
            moved=false;
            for(String activity:LiftStore.toSend(c)) {
                if(tired.contains(activity))continue;
                for(LiftStore.Item i;(i=LiftStore.next(c,activity))!=null;) {
                    Next next=one(c,i);
                    // Some classes have no timeline on the server and it says "unavailable" every time.
                    if(next==Next.LATER && helps(i.kind) && LiftStore.tried(c,i)>=TRIES)next=Next.SKIP;
                    // The one who joined counts all the same, as somebody who lifted alone.
                    if(next==Next.SKIP && "join".equals(i.kind))LiftStore.alone(c,i);
                    if(next==null || next==Next.SKIP)round.finished|=LiftStore.sent(c,i);
                    else if(next==Next.LATER){round.left=true;tired.add(activity);break;}
                    else if(!settle(c,i,next,round)){tired.add(activity);break;}
                    moved=round.moved=true;
                }
            }
        }
        if(!LiftStore.running(c))signOut();
    }

    /** Null = the server has it. No connection and a foreign server end the round by exception. */
    private static Next one(Context c,LiftStore.Item i) throws Exception {
        for(boolean again=false,timed=false;;again=true) {
            PiClient p=people.get(i.uid);
            if(p==null)try {people.put(i.uid,p=PiClient.forRecording(i.profile,i.uid));}
            catch(RecordingSync.Conflict gone){return Next.GONE;}        // this profile is not in the household any more
            catch(PiClient.HttpError e){return Next.LATER;}
            if(!timed)LiftStore.timed(c,i,PiClient.serverNow());
            timed=true;
            try {
                request(c,p,i);
                return null;
            } catch(PiClient.HttpError e) {
                if(e.status==401 && !again) {                  // the sign-in ran out
                    people.remove(i.uid);
                    p.close();
                    continue;
                }
                Log.w(TAG,"Lift "+i.kind+" "+e.status);
                return after(i.kind,e.status);
            } catch(JSONException damaged) {
                Log.w(TAG,"Lift "+i.kind,damaged);
                return Next.GONE;
            } catch(IOException e) {
                if(e instanceof HouseholdRoute.Unavailable || e instanceof SocketException || e instanceof SocketTimeoutException)throw e;
                Log.w(TAG,"Lift "+i.kind,e);                   // an answer nobody can read
                return Next.LATER;
            }
        }
    }
    private static void request(Context c,PiClient p,LiftStore.Item i) throws Exception {
        switch(i.kind) {
            case "timeline":
                JSONObject o=i.object();
                p.timeline(o.getJSONObject("recipe"),o.isNull("partner")?null:o.getString("partner"));
                break;
            case "start":
                JSONObject start=i.object().put("deviceId",p.device);
                try {p.createActivity(start);}
                catch(PiClient.HttpError e) {
                    // The server knows a recipe by the timeline it gave to this person. He has none when he was planned as
                    // somebody's partner, or when the server was too busy the first time.
                    if(after(i.kind,e.status)!=Next.REFUSE || start.has("partnerActivityId"))throw e;
                    try {p.timeline(LiftStore.recipe(c,i.activity),null);}
                    catch(PiClient.HttpError none){throw none.status==401 || after(i.kind,none.status)==Next.LATER && LiftStore.tried(c,i)<PATIENT?none:e;}
                    p.createActivity(start);
                }
                break;
            case "join":
                String mate=i.object().getString("newcomerUserId");
                boolean late=true;
                try {p.join(i.object());}
                catch(PiClient.HttpError e) {
                    if(e.status==401 || after("start",e.status)==Next.LATER)throw e;
                    late=false;                                // it takes nobody into a running workout of the library
                }
                p.timeline(LiftStore.recipe(c,i.activity),mate);
                if(!late)LiftStore.whole(c,i);
                break;
            case "info":p.saveInfo(i.activity,i.object());break;
            case "delete":p.deleteSet(i.activity,i.key);break;
            case "set":
                if(i.info!=null)p.saveInfo(i.activity,i.info);
                p.saveSet(i.activity,i.object());
                break;
            case "finish":p.finishActivity(i.activity,i.object());break;
            case "unused":                                     // what is left under the id this workout had before
                p.finishActivity(i.key,LiftPayload.finish(0,PiClient.serverNow()+NOW_MS,0,"UserChoice",Collections.<JSONObject>emptyList(),
                        Collections.<JSONObject>emptyList()));
                break;
            case "heart-rate-values":p.watched(i.activity,i.kind,new JSONArray(i.body));break;
            default:p.watched(i.activity,i.kind,i.object());
        }
    }

    /** The server can save a workout without these. */
    private static boolean helps(String kind){return "timeline".equals(kind) || "join".equals(kind) || "unused".equals(kind);}
    /** These say more about a workout that is there without them. A row nobody lifted is only a skipped set. */
    private static boolean extra(String kind){return "delete".equals(kind) || "calories".equals(kind) || kind.startsWith("heart-");}
    static Next after(String kind,int status) {
        if(status==425)return Next.EARLY;
        if(status==408 || status==429 || (status>=500 && status!=501))return Next.LATER;
        if(helps(kind))return Next.SKIP;
        if(status==404)return "start".equals(kind)?Next.GONE       // a server that does not know this kind of saving
                :"delete".equals(kind)?Next.SKIP:Next.RESEND;                            // the row is not there, as it should be
        return extra(kind)?Next.SKIP:status==409?Next.COMPARE:Next.REFUSE;
    }

    /** True = go on with this person. Nothing that was lifted stays here because the server cannot match it: each step says less
     *  about the plan, the last one only what was lifted, by whom and under which name. */
    private static boolean settle(Context c,LiftStore.Item i,Next next,Round round) throws Exception {
        boolean start="start".equals(i.kind);
        if(next==Next.EARLY) {
            long server=PiClient.serverNow();
            if(start && LiftStore.earlier(c,i,server))return true;
            // A few minutes pass by themselves. Hours mean that our clock jumped while the workout was on its way.
            if(!start && LiftStore.over(c,i.activity) && LiftStore.early(c,i.activity,server)>SOON_MS && LiftStore.anew(c,i.activity,server))return round.moved=round.left=true;
            round.left=true;
            return false;
        }
        if(next==Next.RESEND && LiftStore.again(c,i.activity))return true;
        if(extra(i.kind)) {
            LiftStore.sent(c,i);
            return true;
        }
        if(next==Next.COMPARE)try {
            PiClient p=people.get(i.uid);
            JSONObject done=LiftStore.finish(c,i.activity),theirs=p.readActivity(i.activity);
            if(done!=null && agrees(done,theirs,"endTime","totalSets","totalReps")) {
                LiftStore.allSent(c,i.activity);
                round.finished=true;
                return false;
            }
            // It has the workout, under a start that says the same in another way.
            if(start || "set".equals(i.kind) && agrees(i.object(),p.readSet(i.activity,i.key),"id","beginTime","endTime","repCount")) {
                LiftStore.sent(c,i);
                return true;
            }
        } catch(PiClient.HttpError unknown) {
            Log.w(TAG,"Lift compare "+unknown.status);
            if(after(i.kind,unknown.status)==Next.LATER){round.left=true;return false;}
        }
        if(start && next!=Next.GONE) {
            // A program that has moved on since then answers 501, 401 or 400.
            if(LiftStore.mended(c,i) || LiftStore.ordinary(c,i) || LiftStore.alone(c,i))return true;
            int times=paired.containsKey(i.activity)?paired.get(i.activity):0;
            if(times<2) {
                Next pair=pair(c,i);
                if(pair==Next.LATER && LiftStore.tried(c,i)<2*PATIENT){round.left=true;return false;}
                paired.put(i.activity,pair==null?times+1:2);
                if(pair==null && LiftStore.together(c,i,times>0))return true;
            }
            // The plan is worth asking for more than once.
            if(LiftStore.tried(c,i)<TRIES){round.left=true;return false;}
            if(LiftStore.loosened(c,i))return true;
        }
        if(!start && next!=Next.GONE) {
            if(!LiftStore.over(c,i.activity)){round.left=true;return false;}       // nothing is lost, and the rest is still to come
            // It has everything and cannot show it: it did not know the plan when the workout began there. Sent from the start
            // once more, which changes nothing it has, it looks for the plan again.
            if("finish".equals(i.kind) && LiftStore.again(c,i.activity))return true;
            if(LiftStore.anew(c,i.activity,0))return round.left=round.moved=true;
        }
        LiftStore.refused(c,i.activity,i.kind+" "+next);
        return false;
    }
    /** Alone nobody can save the plan of somebody else. The server gives it to both of a pair, whatever became of the join.
     *  Null = it did now. */
    private static Next pair(Context c,LiftStore.Item i) throws Exception {
        Workout w=LiftStore.workout(c,i.activity);
        if(w.uids.length<2 || w.uids[0].equals(i.uid) || Guest.among(w.uids))return Next.REFUSE;
        LiftStore.Item first=new LiftStore.Item();
        first.kind="timeline";first.activity=w.activityIds[0];first.uid=w.uids[0];first.profile=w.profileIds[0];
        first.body=new JSONObject().put("recipe",LiftPayload.recipe(w)).put("partner",i.uid).toString();
        return one(c,first);
    }
    /** These are there and equal, and no other field of ours is stored with another value. */
    static boolean agrees(JSONObject ours,JSONObject theirs,String... needed) {
        for(String key:needed)if(!theirs.has(key))return false;
        for(Iterator<String> k=ours.keys();k.hasNext();) {
            String key=k.next();
            if(theirs.has(key) && !same(ours.opt(key),theirs.opt(key),0))return false;
        }
        return true;
    }
    private static boolean same(Object a,Object b,int depth) {
        if(a instanceof Number && b instanceof Number)return Math.abs(((Number)a).doubleValue()-((Number)b).doubleValue())<1e-6;
        if(a instanceof String && b instanceof String)return time((String)a).equals(time((String)b));
        if(depth>DEEPEST)return false;
        if(a instanceof JSONArray && b instanceof JSONArray) {
            JSONArray x=(JSONArray)a,y=(JSONArray)b;
            if(x.length()!=y.length())return false;
            for(int i=0;i<x.length();i++)if(!same(x.opt(i),y.opt(i),depth+1))return false;
            return true;
        }
        if(a instanceof JSONObject && b instanceof JSONObject) {
            JSONObject x=(JSONObject)a,y=(JSONObject)b;
            if(x.length()!=y.length())return false;
            for(Iterator<String> k=x.keys();k.hasNext();){String key=k.next();if(!same(x.opt(key),y.opt(key),depth+1))return false;}
            return true;
        }
        return a!=null && a.equals(b);
    }
    private static String time(String t){return t.endsWith("+00:00")?t.substring(0,t.length()-6)+"Z":t;}

    private static void signOut() {
        for(PiClient p:people.values())p.close();
        people.clear();
    }
}
