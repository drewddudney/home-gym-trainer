package app.homegym;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/** The recipe rows as turns in playing order: one side of one lifter's set, a floor timer or a rest. */
final class LiftPlan {
    /** getMessage() is a sentence for the lifter. */
    static final class Refused extends Exception {Refused(String sentence){super(sentence);}}
    static final class Swap {int fromTurn;String movementId;JSONObject movement;}
    interface Movements {JSONObject movement(String id);}      // the catalogue, null = not known

    private static final String SPRING="Spring resistance is not in this app. Do it by hand or skip it";
    static final String CURVE="Smart Flex is not ready for this movement. You get plain weight";
    private static final String REST="00000000-0000-0000-0000-000000000005";
    private static final double SHARE=.25;
    private static final int MOST=1024;
    private static final RepRules BY_HAND=new RepRules(true,false,false,true,false,false,0);
    /** Movements with a very short way. The rep counter looks closer at them. */
    private static final Pattern SHORT_WAY=Pattern.compile("\\b((calf|heel) raises?|shrugs?)\\b",Pattern.CASE_INSENSITIVE);
    private LiftPlan(){}

    /** Why the app plays this turn differently from the plan, "" if it does not. For the page before the start and the turn itself. */
    static String note(LiftTurn t) {
        // Reps are never counted on the floor, so this marks Spring rows done by hand. A curve without flex marks the ones left out.
        return t.kind==LiftTurn.Kind.FLOOR && t.rules.counts?SPRING:t.planned.flex==0 && t.planned.curve>0?CURVE:"";
    }

    static List<LiftTurn> read(JSONObject detail,Map<String,JSONObject> movements,Workout w) throws Refused {
        JSONArray sets=detail==null?null:detail.optJSONArray("sets");
        if(sets==null || sets.length()==0)throw new Refused("This workout has no sets");
        if(sets.length()>MOST)throw new Refused("This workout has too many sets");
        boolean free="free".equals(w.kind);                // open sets: no reps, no time
        List<JSONObject> rows=new ArrayList<>();
        Map<Integer,Integer> rounds=new HashMap<>();
        Set<String> ids=new HashSet<>();
        int blocks=1;
        for(int i=0;i<sets.length();i++) {
            JSONObject row=sets.optJSONObject(i);
            String id=text(row,"id");
            if(id.isEmpty() || !ids.add(id))throw new Refused("The sets of this workout are damaged. Open it again");
            rows.add(row);
            int block=Math.max(row.optInt("blockNumber",1),1),round=Math.max(row.optInt("round",1),1);
            blocks=Math.max(blocks,block);
            if(!rounds.containsKey(block) || rounds.get(block)<round)rounds.put(block,round);
        }
        int[] everyone=new int[w.uids.length];
        for(int i=0;i<everyone.length;i++)everyone[i]=i;
        List<LiftTurn> all=new ArrayList<>();
        for(JSONObject row:rows) {
            String movement=text(row,"movementId");
            JSONObject about=movements.get(movement);
            if(REST.equals(movement)) {
                if(everyone.length>1)continue;             // partners rest while the other one lifts
                if(row.optInt("prescribedDuration")<1)throw new Refused("A rest in this workout has no time");
            } else {
                if(about==null)throw new Refused("This trainer does not know a movement of this workout yet. It learns it as soon as your home server answers");
                if(row.optBoolean("calibration") || row.optBoolean("practice") || row.optBoolean("progressive"))
                    throw new Refused(name(about)+" is a calibration or practice set. This app cannot play it");
                if(!free && row.optInt("prescribedReps")<1 && row.optInt("prescribedDuration")<1)
                    throw new Refused(name(about)+" has no reps and no time");
                if(row.optInt("prescribedReps")>1000 || row.optInt("prescribedDuration")>7200)
                    throw new Refused(name(about)+" has an impossible goal");
            }
            for(LiftTurn t:turns(row,movement,about,everyone,everyone.length,w.simulated)) {
                t.block=Math.max(row.optInt("blockNumber",1),1);t.blocks=blocks;
                t.round=Math.max(row.optInt("round",1),1);t.rounds=rounds.get(t.block);
                all.add(t);
            }
        }
        if(all.isEmpty())throw new Refused("This workout has no sets");
        number(all,1);
        return all;
    }

    /** Every open turn of the same movement, from that turn on, for everybody. Finished turns stay. */
    static List<LiftTurn> swap(List<LiftTurn> turns,Swap s){return swap(turns,s,false,next(turns),new boolean[0],id->null);}
    /** gone: by lifter, who has left. His turns stay as they are, and new ones are only for the others. */
    static List<LiftTurn> swap(List<LiftTurn> turns,Swap s,boolean simulated,int firstId,boolean[] gone,Movements known) {
        int from=0;
        while(from<turns.size() && turns.get(from).id!=s.fromTurn)from++;
        if(from==turns.size() || turns.get(from).kind==LiftTurn.Kind.REST || s.movement==null
                || s.movementId==null || s.movementId.equals(turns.get(from).movementId))return turns;
        String old=turns.get(from).movementId;
        List<LiftTurn> now=new ArrayList<>(turns.subList(0,from));
        Set<String> replaced=new HashSet<>();
        for(LiftTurn t:turns.subList(from,turns.size())) {
            if(!fresh(t) || !old.equals(t.movementId) || away(gone,t.lifter)){now.add(t);continue;}
            if(!replaced.add(t.setId))continue;            // the group was replaced at its first open turn
            Set<Integer> who=new HashSet<>();
            boolean begun=false;                           // its first side was lifted already
            for(LiftTurn x:turns) {
                if(!x.setId.equals(t.setId))continue;
                if(!fresh(x)){if(x.lifter==t.lifter)begun=true;continue;}
                for(int i=0;i<x.rows.length;i++)if(x.rows[i]!=null && !away(gone,i))who.add(i);
            }
            if(who.isEmpty()){now.add(t);replaced.remove(t.setId);continue;}      // floor work of somebody who has left
            int[] lifters=new int[who.size()];
            int n=0;
            for(int i=0;i<t.rows.length;i++)if(who.contains(i))lifters[n++]=i;
            JSONObject row=played(t.recipe,known.movement(text(t.recipe,"movementId")),s.movementId,s.movement);
            for(LiftTurn x:turns(row,s.movementId,s.movement,lifters,t.rows.length,simulated)) {
                if(row!=t.recipe){x.recipe=t.recipe;x.played=row;}
                if(begun && x.side==0 && (x.lifter==t.lifter))continue;
                String first=t.originalMovementId.isEmpty()?t.movementId:t.originalMovementId;
                x.originalMovementId=first.equals(s.movementId)?"":first;
                x.block=t.block;x.blocks=t.blocks;x.round=t.round;x.rounds=t.rounds;
                for(int i=0;i<x.rows.length;i++)if(away(gone,i))x.rows[i]=null;     // floor work is for everybody who is here
                if(t.light)x.light(true);
                now.add(x);
            }
        }
        number(now,firstId);
        return now;
    }

    /** One more lifter from the first set nobody has begun. Planned rests go: they rest while the others lift. */
    static List<LiftTurn> join(List<LiftTurn> turns,Workout now){return join(turns,now,next(turns));}
    static List<LiftTurn> join(List<LiftTurn> turns,Workout now,int firstId) {
        int newcomer=now.uids.length-1,from=0;
        for(int i=0;i<turns.size();i++) {
            LiftTurn t=turns.get(i);
            // A floor timer gets its first part only at the end. It already belongs to whoever started it.
            if(t.status!=LiftTurn.Status.DONE && t.parts.isEmpty() && !(t.kind==LiftTurn.Kind.FLOOR && t.beganWallMs>0))continue;
            String set=t.setId;
            for(from=i+1;from<turns.size() && turns.get(from).setId.equals(set);)from++;
        }
        List<LiftTurn> all=new ArrayList<>();
        for(int i=0;i<turns.size();) {
            String set=turns.get(i).setId;
            int end=i;
            while(end<turns.size() && turns.get(end).setId.equals(set))end++;
            List<LiftTurn> group=turns.subList(i,end);
            boolean open=false;
            for(LiftTurn t:group)open|=i>=from && t.status==LiftTurn.Status.OPEN;
            if(open && group.get(0).kind==LiftTurn.Kind.REST){i=end;continue;}
            for(LiftTurn t:group)t.rows=Arrays.copyOf(t.rows,now.uids.length);
            all.addAll(group);
            if(open)for(LiftTurn t:group) {
                if(t.lifter==LiftTurn.EVERYONE)t.rows[newcomer]=UUID.randomUUID().toString();
                else if(t.lifter==group.get(0).lifter)all.add(copy(t,newcomer,now.uids.length));
            }
            i=end;
        }
        number(all,firstId);
        return all;
    }

    static LiftTurn copy(LiftTurn t,int lifter,int all) {
        LiftTurn c=new LiftTurn();
        c.kind=t.kind;c.recipe=t.recipe;c.played=t.played;c.setId=t.setId;c.movementId=t.movementId;c.originalMovementId=t.originalMovementId;
        c.name=t.name;c.assetId=t.assetId;c.side=t.side;c.goal=t.goal;c.seconds=t.seconds;c.percent=t.percent;c.light=t.light;
        c.warmUp=t.warmUp;c.openEnded=t.openEnded;c.rules=t.rules;c.planned=t.planned;c.modes=t.planned;
        c.block=t.block;c.blocks=t.blocks;c.round=t.round;c.rounds=t.rounds;c.set=t.set;c.sets=t.sets;
        owner(c,lifter,all);
        return c;
    }

    /** The same set with another movement: 8 reps are 16 of a movement that takes the arms in turn, a mode it forbids
     *  is gone, and after work by the clock come 8 reps with the spotter. */
    static JSONObject played(JSONObject row,JSONObject was,String id,JSONObject now) {
        if(was==null || id.equals(text(row,"movementId")))return row;
        boolean counted=was.optBoolean("countReps",true),counts=now.optBoolean("countReps",true);
        JSONObject info=now.optJSONObject("onMachineInfo");
        String kind=kind(now);
        boolean plain="Standard".equals(kind),drop=row.optBoolean("dropSet");
        int reps=Math.max(row.optInt("prescribedReps"),0),seconds=Math.max(row.optInt("prescribedDuration"),0),goal=0;
        if((!counted || reps>0) && counts && (plain || kind.equals(kind(was))))
            goal=Math.round((reps>0?reps:drop?10:8)*(now.optBoolean("isAlternating")?2f:1f)/(counted && was.optBoolean("isAlternating")?2f:1f));
        if(!counted || seconds==0)seconds=plain && counts?0:seconds>0?seconds:30;
        try {
            JSONObject o=new JSONObject(row.toString());
            o.remove("prescribedReps");o.remove("prescribedDuration");
            if(goal>0)o.put("prescribedReps",goal);
            if(seconds>0)o.put("prescribedDuration",seconds);
            for(String mode:new String[]{"spotter","burnout","dropSet","eccentric","chains","flex"})
                o.put(mode,counts && info!=null && !info.optBoolean(OFF.get(mode)) && (row.optBoolean(mode) || "spotter".equals(mode) && !counted));
            return o;
        } catch(JSONException impossible){throw new IllegalStateException(impossible);}
    }
    private static final Map<String,String> OFF=new HashMap<>();
    static {
        OFF.put("spotter","spotterDisabled");OFF.put("burnout","burnoutDisabled");OFF.put("dropSet","dropSetsDisabled");
        OFF.put("eccentric","eccentricDisabled");OFF.put("chains","chainsDisabled");OFF.put("flex","smartFlexDisabled");
    }
    /** What pulls: weight ("Standard"), a spring, or nothing, which counts as plain. */
    private static String kind(JSONObject movement) {
        JSONObject info=movement.optJSONObject("onMachineInfo");
        return info==null?"Standard":info.optString("resistanceType","Standard");
    }

    /** Of the full weight, as planned. */
    static int percent(JSONObject row){int p=row==null?100:row.optInt("weightPercentage",100);return p<1 || p>300?100:p;}

    /** One recipe row played with this movement: both sides of one lifter before the next lifter; floor work together. */
    static List<LiftTurn> turns(JSONObject row,String id,JSONObject about,int[] lifters,int all,boolean simulated) {
        boolean rest=REST.equals(id),machine=!rest && about.optBoolean("onMachine");
        JSONObject info=machine?about.optJSONObject("onMachineInfo"):null;
        String pull=info==null?"Standard":info.optString("resistanceType","Standard");
        boolean spring="Spring".equals(pull) && ModeLock.open(ModeLock.SPRING,simulated),hand=!spring && !"Standard".equals(pull);
        boolean counts=machine && !hand && about.optBoolean("countReps",true);
        int reps=Math.max(row.optInt("prescribedReps"),0),seconds=Math.max(row.optInt("prescribedDuration"),0);
        if(!counts) {                                      // nothing to count: the clock decides
            if(seconds==0)seconds=(int)Math.round(reps*3.5);
            reps=0;
        }
        String way=text(row,"movementSide");
        boolean two=!rest && about.optBoolean("isTwoSided") && (way.isEmpty() || "Both".equals(way));
        Modes modes=spring?Modes.spring(info.optBoolean("trainerArmsPulledAtSameTime")):machine && !hand?modes(row,info,simulated):new Modes(0,0,0,0,LoadSpec.SPOT_OFF);
        boolean drop=modes.spotter==LoadSpec.DROP;
        List<LiftTurn> out=new ArrayList<>();
        for(int who:machine && !hand?lifters:new int[]{LiftTurn.EVERYONE})for(int side=two?0:-1;side<(two?2:0);side++) {
            LiftTurn t=new LiftTurn();
            t.kind=rest?LiftTurn.Kind.REST:!machine || hand?LiftTurn.Kind.FLOOR:reps>0 || seconds==0?LiftTurn.Kind.REPS:LiftTurn.Kind.TIMED;
            t.recipe=row;t.setId=text(row,"id");t.movementId=id;t.originalMovementId="";
            t.name=rest?"Rest":name(about);t.assetId=rest?"":text(about,"imageAssetId");
            t.side=side;t.goal=reps;t.seconds=seconds;t.openEnded=drop && reps>0 || reps==0 && seconds==0;
            t.percent=spring?100:percent(row);             // a level has no percentage
            t.warmUp=row.optBoolean("warmUp");
            t.planned=t.modes=modes;
            t.rules=t.onMachine()?new RepRules(info==null || info.optBoolean("repStartsOnMin",true),
                    info!=null && info.optBoolean("trainerArmsPulledAtSameTime"),about.optBoolean("isAlternating"),counts,
                    SHORT_WAY.matcher(name(about)).find(),info!=null && "StraightBar".equals(info.optString("accessory")),
                    t.openEnded?0:reps):hand?BY_HAND:RepRules.REST;
            if(spring)t.rules=t.rules.with(new Springs.Rules(seconds,about.optDouble("secondsPerRep",0)));
            t.set=Math.max(row.optInt("repetition",1),1);t.sets=Math.max(row.optInt("repetitionTotal",1),t.set);
            if(who==LiftTurn.EVERYONE) {
                t.lifter=who;t.rows=new String[all];
                for(int i:lifters)t.rows[i]=UUID.randomUUID().toString();
            } else owner(t,who,all);
            out.add(t);
        }
        return out;
    }

    /** What the plan asks for and the movement allows. Without a word in the plan nothing helps: so the household server gives every set its mode.
     *  Where it has no answer (a drop set or burnout the movement forbids) its app turns the spotter on. */
    private static Modes modes(JSONObject row,JSONObject info,boolean simulated) {
        boolean drop=row.optBoolean("dropSet"),burn=row.optBoolean("burnout");
        int spotter=drop && !off(info,"dropSetsDisabled")?LoadSpec.DROP:burn && !off(info,"burnoutDisabled")?LoadSpec.BURNOUT
                :(drop || burn || row.optBoolean("spotter")) && !off(info,"spotterDisabled")?LoadSpec.SPOTTER:LoadSpec.SPOT_OFF;
        int curve=info==null?0:info.optInt("romWeightMode");
        // Curves 1 and 4 never ran on this trainer with a set: see ModeLock.
        if(row.optBoolean("flex") && !off(info,"smartFlexDisabled")) {
            return new Modes(0,0,ModeLock.curve(curve,simulated)?SHARE:0,curve,spotter);
        }
        return new Modes(row.optBoolean("eccentric") && !off(info,"eccentricDisabled")?SHARE:0,
                row.optBoolean("chains") && !off(info,"chainsDisabled")?SHARE:0,0,0,spotter);
    }

    private static void owner(LiftTurn t,int lifter,int all) {
        t.lifter=lifter;t.rows=new String[all];t.rows[lifter]=UUID.randomUUID().toString();
    }
    static boolean away(boolean[] gone,int lifter){return lifter>=0 && lifter<gone.length && gone[lifter];}
    private static boolean fresh(LiftTurn t){return t.status!=LiftTurn.Status.DONE && t.parts.isEmpty();}
    private static int next(List<LiftTurn> turns){int n=0;for(LiftTurn t:turns)n=Math.max(n,t.id);return n+1;}
    private static void number(List<LiftTurn> turns,int id){for(LiftTurn t:turns)if(t.id==0)t.id=id++;}
    private static boolean off(JSONObject info,String key){return info!=null && info.optBoolean(key);}
    private static String name(JSONObject movement){String n=text(movement,"name").trim();return n.isEmpty()?"This movement":n;}
    private static String text(JSONObject o,String key){return o==null || o.isNull(key)?"":o.optString(key,"");}
}
