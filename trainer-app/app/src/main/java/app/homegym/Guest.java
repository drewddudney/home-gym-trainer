package app.homegym;

import android.content.SharedPreferences;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Somebody who is here once, alone or as the partner. The home server keeps no guests, so a guest never goes there: no question, no set.
 *  The sets stay in this trainer's own store under an id nobody else has, for the page at the end. Each guest is a new one, so the next
 *  one meets no numbers of the last. */
final class Guest {
    private Guest(){}
    static final String ID="guest-",NAME="Guest";
    static final int COLOR=0xff6fb7c4;                 // none of the eight colors a profile can have
    static final String KEPT="Kept on this trainer only, in nobody’s history",
            SHARED="The guest’s sets stay on this trainer and count for nobody. Yours are saved as always.",
            ALONE="No profile and no history. The first weight is 5 lb, or what you set. The sets stay on this trainer and count for nobody.",
            NO_HAND="A guest can only lift with weight from the trainer. Reps written down by hand need a profile.";

    static boolean is(String id){return id!=null && id.startsWith(ID);}
    static boolean among(String[] uids){for(String u:uids)if(is(u))return true;return false;}
    private static String id(){return ID+UUID.randomUUID();}

    static Household.Member partner() {
        String id=id();
        return new Household.Member(id,id,NAME,COLOR,new JSONObject(),Collections.<Model.Plan>emptyList(),Collections.<Model.Record>emptyList());
    }
    /** Alone: with the workouts everybody can have, without what belongs to a person of this house. */
    static Household.Member alone(List<Household.Member> people) {
        Household.Member from=people.get(0);
        String id=id();
        JSONObject dash=new JSONObject();
        try {
            for(String key:new String[]{"movementPicker","trainingLabels","workoutDisplay"})if(from.dashboard.has(key))dash.put(key,from.dashboard.get(key));
            dash.put("exploreRows",rows(from.dashboard.optJSONArray("exploreRows"))).put("savedIds",new JSONObject()).put("homeGoal","One workout");
        } catch(JSONException impossible){throw new IllegalStateException(impossible);}
        List<Model.Plan> all=plans(from.plans);
        if(all.isEmpty())for(Household.Member m:people)own(all,m.plans);
        return new Household.Member(id,id,NAME,COLOR,dash,all,Collections.<Model.Record>emptyList());
    }
    /** Where nothing is for everybody, a guest picks from what the people here have. Each of them has the same first workouts: once is enough. */
    static void own(List<Model.Plan> all,Model.Plan[] plans) {
        next:for(Model.Plan p:plans) {
            if(!"custom".equals(p.kind))continue;
            for(Model.Plan seen:all)if(seen.name.equalsIgnoreCase(p.name) && seen.moves.length==p.moves.length)continue next;
            all.add(shared(p));
        }
    }
    /** The same workout without its owner. */
    private static Model.Plan shared(Model.Plan p){return new Model.Plan(p.name,p.id,p.assetId,p.durationSeconds,p.targetArea,"class",p.recipeDigest,p.moves);}
    static List<Model.Plan> plans(Model.Plan[] all) {
        List<Model.Plan> out=new ArrayList<>();
        for(Model.Plan p:all) {
            if("custom".equals(p.kind) || "daily".equals(p.kind) || "program".equals(p.kind))continue;
            out.add("saved".equals(p.kind)?shared(p):p);
        }
        return out;
    }
    /** The shelves of Explore without "your ..." and without the ticks of somebody else. */
    static JSONArray rows(JSONArray shelves) throws JSONException {
        JSONArray out=new JSONArray();
        for(int i=0;shelves!=null && i<shelves.length();i++) {
            JSONObject shelf=shelves.optJSONObject(i);
            if(shelf==null || shelf.optString("title").toLowerCase(java.util.Locale.US).matches(".*\\b(your|you|daily)\\b.*"))continue;
            shelf=new JSONObject(shelf.toString());
            JSONArray cards=shelf.optJSONArray("cards");
            for(int k=0;cards!=null && k<cards.length();k++)if(cards.optJSONObject(k)!=null)
                for(String own:new String[]{"completed","last"})cards.getJSONObject(k).remove(own);
            out.put(shelf);
        }
        return out;
    }
    /** Small choices of guests who have gone. */
    static void tidy(SharedPreferences prefs) {
        SharedPreferences.Editor e=prefs.edit();
        for(String key:prefs.getAll().keySet())if(key.contains("."+ID))e.remove(key);
        e.apply();
    }
}
