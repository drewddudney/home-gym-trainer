package app.homegym;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** What a movement can be exchanged for during a workout: the home server's Best Matches, or, without it, the same ranking
 *  worked out from the stored catalogue. Pure but for fetch(). */
final class Matches {
    /** One choice. To swap: act(new LiftIntent(SWAP,...,pick.from(turnId))). */
    static final class Pick {
        final String movementId,name,assetId;
        final JSONObject movement;
        final boolean original;                            // the movement of the plan, to swap back
        Pick(JSONObject movement,boolean original) {
            this.movement=movement;this.original=original;
            movementId=movement.optString("id");name=movement.optString("name").trim();
            assetId=movement.isNull("imageAssetId")?"":movement.optString("imageAssetId");
        }
        /** turn 0 = the current one. Every open set of its movement from there on is exchanged. */
        LiftPlan.Swap from(int turn) {
            LiftPlan.Swap s=new LiftPlan.Swap();
            s.fromTurn=turn;s.movementId=movementId;s.movement=movement;
            return s;
        }
    }
    static final int MOST=4;
    /** They hold the body still in almost every movement and say little about it. */
    private static final Set<String> HOLDING=new HashSet<>(Arrays.asList("Abs","Obliques","Forearms"));
    static boolean holding(String muscle){return HOLDING.contains(muscle);}
    private static final String STRETCH="ActiveRecovery";
    private Matches(){}

    /** Network thread, quick. Never empty-handed because the server is away. */
    static List<Pick> best(Workout w,int lifter,LiftTurn t,Map<String,JSONObject> movements) {
        String from=t.originalMovementId.isEmpty()?t.movementId:t.originalMovementId;
        try(PiClient client=new PiClient(w.profileIds[lifter],w.names[lifter])) {
            if(w.uids[lifter].equals(client.uid)) {
                List<Pick> found=read(client.get("/v6/users/"+client.uid+"/movements/suggestions?replace="+PiClient.identifier(from)),t,movements);
                if(!found.isEmpty())return found;
            }
        } catch(Exception away){/* the same list from here */}
        return offline(t,movements);
    }
    static List<Pick> read(Object answer,LiftTurn t,Map<String,JSONObject> movements) {
        List<JSONObject> found=new ArrayList<>();
        JSONArray all=answer instanceof JSONObject?((JSONObject)answer).optJSONArray("suggestions"):null;
        for(int i=0;all!=null && i<all.length();i++) {
            JSONObject o=all.optJSONObject(i),m=o==null?null:movements.get(o.optString("movementId"));
            if(m!=null && playable(m) && !found.contains(m))found.add(m);
        }
        return picks(found,t,movements);
    }
    static List<Pick> offline(LiftTurn t,Map<String,JSONObject> movements) {
        JSONObject from=movements.get(t.originalMovementId.isEmpty()?t.movementId:t.originalMovementId);
        List<JSONObject> found=from==null?new ArrayList<JSONObject>():ranked(from,movements);
        return picks(found.subList(0,Math.min(MOST,found.size())),t,movements);
    }
    /** The way back first when the movement was exchanged already; the one that is played now is no choice. */
    private static List<Pick> picks(List<JSONObject> found,LiftTurn t,Map<String,JSONObject> movements) {
        List<Pick> out=new ArrayList<>();
        JSONObject first=t.originalMovementId.isEmpty()?null:movements.get(t.originalMovementId);
        if(first!=null)out.add(new Pick(first,true));
        for(JSONObject m:found)if(m!=first && !t.movementId.equals(m.optString("id")))out.add(new Pick(m,false));
        return out;
    }
    /** Every movement that may take the place of another one, by name. */
    static List<Pick> all(Map<String,JSONObject> movements) {
        List<Pick> out=new ArrayList<>();
        for(JSONObject m:movements.values())if(playable(m))out.add(new Pick(m,false));
        Collections.sort(out,(a,b)->{
            int by=a.name.toLowerCase(Locale.US).compareTo(b.name.toLowerCase(Locale.US));
            return by!=0?by:a.movementId.compareTo(b.movementId);
        });
        return out;
    }

    /** The server's rule for a movement that may stand in for another one. */
    static boolean selectable(JSONObject m) {
        return !LiftPayload.REST.equals(m.optString("id")) && "published".equals(m.optString("publishState")) && Boolean.FALSE.equals(m.opt("customMovement"))
                && !m.optBoolean("isGeneric") && !m.optBoolean("hiddenInMovePicker") && !"Rest".equals(m.optString("family")) && !muscles(m).isEmpty();
    }
    /** And this app can give its weight. */
    static boolean playable(JSONObject m) {
        JSONObject info=m.optJSONObject("onMachineInfo");
        String pull=info==null?"Standard":info.optString("resistanceType","Standard");
        return selectable(m) && (!m.optBoolean("onMachine") || "Standard".equals(pull) || "Spring".equals(pull) && ModeLock.open(ModeLock.SPRING,false));
    }

    private static List<JSONObject> ranked(JSONObject from,Map<String,JSONObject> movements) {
        boolean stretch=STRETCH.equals(from.optString("family"));
        Map<JSONObject,double[]> rank=new HashMap<>();
        List<JSONObject> pool=new ArrayList<>();
        for(JSONObject m:movements.values()) {
            if(!playable(m) || from.optString("id").equals(m.optString("id")) || (STRETCH.equals(m.optString("family")) && !stretch))continue;
            double[] r=rank(from,m);
            if(r[0]<0){rank.put(m,r);pool.add(m);}         // never pad with a movement that shares no muscle
        }
        Collections.sort(pool,(a,b)->{
            double[] x=rank.get(a),y=rank.get(b);
            for(int i=0;i<x.length;i++)if(x[i]!=y[i])return Double.compare(x[i],y[i]);
            int by=a.optString("name").compareTo(b.optString("name"));
            return by!=0?by:a.optString("id").compareTo(b.optString("id"));
        });
        return pool;
    }
    /** Small is better: muscles, equipment, push or pull, on the trainer, overlap, family, region, order of the catalogue. */
    private static double[] rank(JSONObject a,JSONObject b) {
        Set<String> all=muscles(a),other=muscles(b),main=main(all),its=main(other);
        double overlap=share(all,other),mains=share(main,its);
        int muscle=main.equals(its) && overlap>=.5?3:mains>=.5?2:overlap>0?1:0;
        String way=a.optString("pushPull");
        return new double[]{-muscle,yes(equipment(a).equals(equipment(b))),yes(("Push".equals(way) || "Pull".equals(way)) && way.equals(b.optString("pushPull"))),
                yes(b.optBoolean("onMachine")),-Math.round(overlap*1000),yes(same(a,b,"family")),yes(same(a,b,"bodyRegion")),
                b.opt("sortOrder") instanceof Number?b.optDouble("sortOrder"):1e9};
    }
    private static int yes(boolean v){return v?0:1;}
    private static boolean same(JSONObject a,JSONObject b,String key){return !a.isNull(key) && !a.optString(key).isEmpty() && a.optString(key).equals(b.optString(key));}
    private static Set<String> muscles(JSONObject m) {
        Set<String> out=new HashSet<>();
        JSONArray all=m.optJSONArray("muscleGroups");
        for(int i=0;all!=null && i<all.length();i++)if(!all.optString(i).isEmpty())out.add(all.optString(i));
        return out;
    }
    private static Set<String> main(Set<String> all) {
        Set<String> out=new HashSet<>(all);
        out.removeAll(HOLDING);
        return out.isEmpty()?all:out;
    }
    private static double share(Set<String> a,Set<String> b) {
        if(a.isEmpty() || b.isEmpty())return 0;
        Set<String> both=new HashSet<>(a),any=new HashSet<>(a);
        both.retainAll(b);any.addAll(b);
        return both.size()/(double)any.size();
    }
    private static String equipment(JSONObject m) {
        JSONObject info=m.optBoolean("onMachine")?m.optJSONObject("onMachineInfo"):null;
        String kind=info==null || info.isNull("accessory")?"":info.optString("accessory");
        return kind.isEmpty()?"none":kind;
    }
}
