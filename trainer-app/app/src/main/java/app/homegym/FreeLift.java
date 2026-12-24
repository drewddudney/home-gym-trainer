package app.homegym;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Free lift: sets without a plan, one after the other until somebody ends it. An open set has no goal; it is over
 *  when the weight goes off. LiftSession plays it like any workout and asks here for the next set. Nothing is stored
 *  and nothing sent before the first weight, so looking at the page leaves no trace. */
final class FreeLift {
    static final String KIND="free",WORKOUT="00000000-0000-0000-0000-000000000001",HANDLE="00000000-0000-0000-0000-000000000002";
    private static final Modes PLAIN=new Modes(0,0,0,0,LoadSpec.SPOT_OFF);     // weight and nothing else
    private FreeLift(){}

    /** For LiftSession: the workout, its first set and the catalogue. */
    static final class Ready {
        final Workout workout;final List<LiftTurn> turns;final Map<String,JSONObject> movements;
        Ready(Workout workout,List<LiftTurn> turns,Map<String,JSONObject> movements){this.workout=workout;this.turns=turns;this.movements=movements;}
    }
    /** Reads files, not on the screen thread. movementId null = any movement with the handles. */
    static Ready open(Context c,Household.Member[] people,String movementId,long wallMs,boolean simulated) throws LiftPlan.Refused {
        Map<String,JSONObject> all=open(Recipes.movements(c));
        Workout w=workout(people,wallMs,simulated);
        Records.recall(w);
        return new Ready(w,first(w,movementId==null?HANDLE:movementId,all),all);
    }

    /** The movements that need no list: free lift works before the home server ever answered. */
    static Map<String,JSONObject> open(Map<String,JSONObject> all) {
        String[][] any={{"2","Any Move with Handles","Handles"},{"3","Any Move with the Bar","StraightBar"},{"4","Any Move with the Rope","Rope"},{"6","Any Move with Ankle Straps","AnkleStraps"}};
        try {
            for(String[] a:any) {
                String id="00000000-0000-0000-0000-00000000000"+a[0];
                if(!all.containsKey(id))all.put(id,new JSONObject().put("id",id).put("name",a[1]).put("shortName",a[1]).put("onMachine",true).put("inFreeLift",true)
                        .put("isGeneric",true).put("countReps",true).put("isBilateral",true).put("secondsPerRep",4).put("muscleGroups",new JSONArray())
                        .put("onMachineInfo",new JSONObject().put("accessory",a[2]).put("resistanceType","Standard").put("trainerArmsPulledAtSameTime",true)
                                .put("repStartsOnMin",true).put("eccentricDisabled",true).put("chainsDisabled",true).put("smartFlexDisabled",true).put("romWeightMode",0)));
            }
        } catch(JSONException impossible){throw new IllegalStateException(impossible);}
        return all;
    }

    static boolean is(Workout w){return KIND.equals(w.kind);}
    /**
     * "Any movement with the handles" (bar, rope, ...) starts at 5 lb whatever was lifted last: a press at Home opens it,
     * and the next press must not find a weight that nobody has read yet.
     */
    static boolean light(Workout w,LiftTurn t){return is(w) && t.movementId.startsWith("00000000-");}
    /** Floor work has no clock without a plan. The generic movements (any with the handles, the bar, ...) are welcome here. */
    static boolean fits(JSONObject movement) {
        JSONObject info=movement.optJSONObject("onMachineInfo");
        return movement.optBoolean("onMachine") && (info==null || "Standard".equals(info.optString("resistanceType","Standard")));
    }
    static Workout workout(Household.Member[] people,long wallMs,boolean simulated) {
        int n=people.length;
        String[] uids=new String[n],profiles=new String[n],names=new String[n],ids=new String[n];
        for(int i=0;i<n;i++) {
            uids[i]=people[i].uid;profiles[i]=people[i].profileId;names[i]=people[i].name;ids[i]=UUID.randomUUID().toString();
        }
        try {
            JSONObject detail=new JSONObject().put("id",WORKOUT).put("title","Free Lift").put("type","Custom").put("sets",new JSONArray());
            return new Workout(UUID.randomUUID().toString(),uids,profiles,names,ids,detail,KIND,wallMs,simulated);
        } catch(JSONException impossible){throw new IllegalStateException(impossible);}
    }

    static List<LiftTurn> first(Workout w,String movementId,Map<String,JSONObject> movements) throws LiftPlan.Refused {
        JSONObject about=movements.get(movementId);
        if(about==null)throw new LiftPlan.Refused("This movement is not in your list any more. Choose another one");
        if(!fits(about))throw new LiftPlan.Refused("Free lift is for movements with weight");
        List<LiftTurn> turns=group(movementId,about,here(new boolean[w.uids.length]),w,1,0);
        for(int i=0;i<turns.size();i++)turns.get(i).id=i+1;
        return turns;
    }

    /** The same movement once more for everybody who is still here, with the weight and modes each one used last. */
    static List<LiftTurn> more(List<LiftTurn> turns,Workout w,boolean[] gone,int firstId,int cap) {
        LiftTurn like=turns.get(turns.size()-1);
        List<LiftTurn> sides=new ArrayList<>(),all=new ArrayList<>(turns);
        for(LiftTurn t:turns)if(t.setId.equals(like.setId) && t.lifter==like.lifter)sides.add(t);
        JSONObject row=row(like.movementId,like.block,like.round+1,sort(turns));
        for(int who:here(gone))for(LiftTurn side:sides) {
            LiftTurn c=LiftPlan.copy(side,who,w.uids.length),used=null;
            c.recipe=row;c.setId=row.optString("id");c.round=c.set=c.sets=like.round+1;c.rounds=c.round;
            for(LiftTurn o:turns)if(o.lifter==who && o.movementId.equals(c.movementId) && (used==null || !o.parts.isEmpty() || used.parts.isEmpty()))used=o;
            if(used!=null) {
                c.modes=used.modes;c.openEnded=used.openEnded;c.rules=used.rules;c.spec=used.spec;
                c.suggested=used.suggested;c.changedByHand=used.changedByHand && used.parts.isEmpty();
                if(!used.parts.isEmpty())LiftWeights.carry(used,c,cap);
            }
            c.id=firstId++;
            all.add(c);
        }
        return all;
    }

    /** Another movement from now on. Sets that were lifted stay; a new movement begins a new block. */
    static List<LiftTurn> change(List<LiftTurn> turns,LiftPlan.Swap s,Workout w,boolean[] gone,int firstId) {
        List<LiftTurn> all=new ArrayList<>();
        for(LiftTurn t:turns)if(t.status==LiftTurn.Status.DONE || !t.parts.isEmpty())all.add(t);
        LiftTurn last=all.isEmpty()?null:all.get(all.size()-1);
        for(LiftTurn t:group(s.movementId,s.movement,here(gone),w,last==null?1:last.block+1,sort(all))) {
            t.id=firstId++;
            all.add(t);
        }
        return all;
    }

    private static List<LiftTurn> group(String movementId,JSONObject about,int[] lifters,Workout w,int block,int sort) {
        List<LiftTurn> out=LiftPlan.turns(row(movementId,block,1,sort),movementId,about,lifters,w.uids.length,w.simulated);
        for(LiftTurn t:out) {
            t.block=t.blocks=block;t.round=t.rounds=t.set=t.sets=1;
            if(t.onMachine())t.planned=t.modes=PLAIN;
        }
        return out;
    }
    /** A row like those of a planned workout. */
    private static JSONObject row(String movementId,int block,int set,int sort) {
        try {
            JSONObject o=new JSONObject().put("id",UUID.randomUUID().toString()).put("movementId",movementId).put("movementSide","Both")
                    .put("blockNumber",block).put("blockStart",set==1).put("repetition",set).put("repetitionTotal",0).put("round",set)
                    .put("setGroup",1).put("sortOrder",sort).put("weightPercentage",100).put("durationBasedRepGoal",0).put("spotter",true).put("focus","");
            for(String key:new String[]{"burnout","dropSet","eccentric","chains","flex","skipSetup","skipDemo","finalSet","warmUp"})o.put(key,false);
            return o;
        } catch(JSONException impossible){throw new IllegalStateException(impossible);}
    }
    private static int sort(List<LiftTurn> turns) {
        int n=0;
        for(LiftTurn t:turns)n=Math.max(n,t.recipe.optInt("sortOrder")+1);
        return n;
    }
    private static int[] here(boolean[] gone) {
        int n=0;
        for(boolean g:gone)if(!g)n++;
        int[] out=new int[n];
        n=0;
        for(int i=0;i<gone.length;i++)if(!gone[i])out[n++]=i;
        return out;
    }
}
