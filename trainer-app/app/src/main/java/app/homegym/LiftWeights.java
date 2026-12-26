package app.homegym;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Starting weights: asked from the home server before a movement is lifted, carried from set to set by the app itself after that.
 *  All weights are effective pounds per arm, after the percentage of the set. */
final class LiftWeights {
    private LiftWeights(){}

    /** Network thread. Turn id to weight; turns it knows nothing about are absent. */
    static Map<Integer,Double> fetch(Workout w,int lifter,List<LiftTurn> turns) throws Exception {
        try(PiClient client=new PiClient(w.profileIds[lifter],w.names[lifter])) {
            if(!w.uids[lifter].equals(client.uid))throw new IOException("Changed owner");
            return read(client.suggestions(ask(w.detail.optString("id"),turns)),client.uid,lifter,turns);
        }
    }

    /** The whole plan as it is played now: the home server moves the first set of a movement along the rep curve to the later ones. */
    static JSONObject ask(String workoutId,List<LiftTurn> turns) throws JSONException {
        JSONArray rows=new JSONArray();
        Set<String> seen=new HashSet<>();
        boolean levels=false;
        for(LiftTurn t:turns) {
            levels|=t.spring();
            if(!seen.add(t.setId))continue;
            JSONObject row=t.row();
            if(!t.originalMovementId.isEmpty()) {
                row=new JSONObject(row.toString()).put("movementId",t.movementId).put("originalMovementId",t.originalMovementId);
                row.remove("prescribedReps");row.remove("prescribedDuration");
                if(t.goal>0)row.put("prescribedReps",t.goal);
                if(t.seconds>0)row.put("prescribedDuration",t.seconds);
            }
            rows.put(row);
        }
        // The server gives the levels of springs only to who asks for them. An older one takes any word here.
        return new JSONObject().put("resistanceProfileVersion",levels?"homegym-levels":"").put("workout",new JSONObject().put("id",workoutId).put("sets",rows));
    }

    /** At the percentage of the plan: the one for recovery weight comes after that. A spring gets its level instead. */
    static Map<Integer,Double> read(Object answer,String uid,int lifter,List<LiftTurn> turns) throws IOException {
        if(!(answer instanceof JSONArray))throw new IOException("Invalid weight answer");
        Map<String,Double> bySet=new HashMap<>(),levels=new HashMap<>();
        Map<String,String> move=new HashMap<>();
        JSONArray all=(JSONArray)answer;
        for(int i=0;i<all.length();i++) {
            JSONObject o=all.optJSONObject(i);
            Object lb=o==null?null:o.opt("weight"),level=o==null?null:o.opt("resistanceLevel");
            if(o!=null && !o.isNull("userId") && !uid.equals(o.opt("userId")) && (lb instanceof Number || level instanceof Number))
                throw new IOException("Weights of another person");
            if(level instanceof Number)levels.put(o.optString("setId")+" "+o.optString("movementId"),((Number)level).doubleValue());
            if(!(lb instanceof Number) || !o.isNull("resistanceLevel"))continue;
            bySet.put(o.optString("setId"),((Number)lb).doubleValue());
            move.put(o.optString("setId"),o.optString("movementId")+" "+o.optInt("prescribedReps",-1)+" "+o.optInt("setWeightPercentage",-1));
        }
        Map<Integer,Double> out=new HashMap<>();
        for(LiftTurn t:turns) {
            if(t.spring()) {
                Double level=levels.get(t.setId+" "+t.movementId);
                if(level!=null && t.lifter==lifter && t.onMachine() && level>=Springs.LOWEST && level<=Springs.HIGHEST)out.put(t.id,level);
                continue;
            }
            Double full=bySet.get(t.setId);                 // on a 100 % basis
            int percent=LiftPlan.percent(t.recipe);
            if(full==null || t.lifter!=lifter || !t.onMachine()
                    || !(t.movementId+" "+reps(t)+" "+percent).equals(move.get(t.setId)))continue;
            double lb=full*percent/100;
            if(lb>0 && lb<=1000)out.put(t.id,lb);
        }
        return out;
    }

    /** The same effort in a later set of this movement: from the weight really used, along the curve of the plan.
     *  The server's answer after a set starts from the bare base weight, so chains, flex and eccentric sets would get lighter every time. */
    private static double next(LiftTurn used,LiftTurn open) {
        if(used.spec.isSpring())return used.spec.level;     // the same spring for every set
        int a=reps(used),b=reps(open);
        double ratio=more(a==0 || b==0 || a==b?1:curve(b,open)/curve(a,used));
        if(missed(used))ratio=Math.min(ratio,1);
        double lifted=WeightRule.total(used.spec,a),lb=lifted*share(used,open)*ratio;
        if(open.percent>used.percent && open.suggested>0)lb=Math.min(lb,Math.max(open.suggested,lifted));
        return Math.max(Math.rint(lb*2)/2,.5);                  // half pounds, as the home server
    }
    /** Fewer repetitions may be heavier, but no leap: a single after thirty would be twice the weight. The server has the same limit. */
    static double more(double ratio){return Math.min(ratio,1.15);}
    /** Repetitions are missing, or were done with less than the weight at the end: nothing after this set gets heavier for it. */
    private static boolean missed(LiftTurn t){return t.goal>0 && t.rules.counts && !t.parts.isEmpty() && full(t)<t.goal;}
    /** Repetitions with at least the weight of the last one. */
    static int full(LiftTurn t) {
        int n=0,last=t.parts.get(t.parts.size()-1).spec.base;
        for(SetResult p:t.parts)if(p.spec==null || p.spec.base>=last)n+=p.reps.size();
        return n;
    }
    /** From the percentage of one set to that of another. A light set says little about a heavy one: twice at most,
     *  and nothing at all when it was at the lowest weight there is, where 10 % and 50 % feel the same. */
    private static double share(LiftTurn used,LiftTurn open) {
        double by=(double)open.percent/used.percent;
        return by<=1?by:used.spec.base<=LoadSpec.MIN?1:Math.min(by,2);
    }
    /** The whole weight behind a set, by the same caution. */
    static double whole(LiftTurn t,int reps) {
        double lb=WeightRule.total(t.spec,reps);
        return t.percent>=100?lb*100/t.percent:t.spec.base<=LoadSpec.MIN?lb:lb*Math.min(100.0/t.percent,2);
    }
    static void carry(LiftTurn used,LiftTurn open,int cap) {
        open.suggested=next(used,open);
        Modes a=used.modes,b=open.modes;
        boolean same=reps(used)==reps(open) && used.percent==open.percent && a.ecc==b.ecc && a.chains==b.chains && a.flex==b.flex
                && a.curve==b.curve && a.spotter==b.spotter && used.spec.peak()<=cap;
        open.spec=same?used.spec:spec(open,cap);
    }
    /** One row of sets in the plan: same block and set group, 0 = any. */
    static boolean together(LiftTurn a,LiftTurn b) {
        int x=a.recipe.optInt("setGroup"),y=b.recipe.optInt("setGroup");
        return a.block==b.block && (x==0 || y==0 || x==y);
    }
    /** After a set nobody knew a weight for: the weight really used once more, by the percentage and in whole pounds, not along the curve.
     *  The turn keeps "no suggestion", so the next one is treated the same way. tried: it was a try of the weight test, a whole weight already
     *  and not the lighter share this set was planned with. */
    static void same(LiftTurn used,LiftTurn open,int cap,boolean tried) {
        if(used.spec.isSpring()){open.effort=used.spec.level;open.spec=used.spec;return;}
        double unit=open.rules.bar?.5:1,full=Math.floor((tried && used.percent<100?WeightRule.total(used.spec,reps(used)):whole(used,reps(used)))/unit+.5)*unit;
        open.effort=full*open.percent/100;
        open.spec=WeightRule.spec(open.effort,reps(open),open.modes,open.rules.bar,cap);
    }
    /** The setting for the suggestion of this turn, 5 lb without one. */
    static LoadSpec spec(LiftTurn t,int cap){return WeightRule.spec(t.suggested,reps(t),t.modes,t.rules.bar,cap);}
    /** This turn would be heavier without the owner's limit. */
    static boolean cut(LiftTurn t,int cap) {
        return cap<LoadSpec.MAX && t.onMachine() && !t.changedByHand && t.suggested>0 && spec(t,LoadSpec.MAX).peak()>cap;
    }
    static int reps(LiftTurn t){return WeightRule.repsFor(t.goal,t.seconds);}
    private static double curve(int reps,LiftTurn t){return RepCounter.curve(t.rules.alternating?reps/2.0:reps);}
}
