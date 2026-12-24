package app.homegym;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** Turns, parts, reps and the workout as JSON for the database and the checkpoint. Field names are the class fields.
 *  Reps are left out of turns: they have their own rows, and a checkpoint must cost little on the screen thread. */
final class LiftJson {
    private LiftJson(){}
    // org.json refuses NaN and infinity. One bad reading must not lose a whole set.
    static double finite(double v){return Double.isNaN(v) || Double.isInfinite(v)?0:v;}

    static JSONObject workout(Workout w) throws JSONException {
        return new JSONObject().put("sessionId",w.sessionId).put("uids",strings(w.uids)).put("profileIds",strings(w.profileIds))
                .put("names",strings(w.names)).put("activityIds",strings(w.activityIds)).put("detail",w.detail)
                .put("kind",w.kind).put("beganWallMs",w.beganWallMs).put("simulated",w.simulated);
    }
    static Workout workout(JSONObject o) throws JSONException {
        return new Workout(o.getString("sessionId"),strings(o,"uids"),strings(o,"profileIds"),strings(o,"names"),
                strings(o,"activityIds"),o.getJSONObject("detail"),o.getString("kind"),o.getLong("beganWallMs"),
                o.getBoolean("simulated"));
    }

    static JSONArray turns(List<LiftTurn> all) throws JSONException {
        JSONArray a=new JSONArray();
        for(LiftTurn t:all)a.put(turn(t));
        return a;
    }
    static List<LiftTurn> turns(JSONArray a) throws JSONException {
        List<LiftTurn> all=new ArrayList<>(a.length());
        for(int i=0;i<a.length();i++)all.add(turn(a.getJSONObject(i)));
        return all;
    }

    /** Without reps: each part keeps their number under "count". The recipe row is shared, not copied. */
    static JSONObject turn(LiftTurn t) throws JSONException {
        JSONObject o=new JSONObject().put("id",t.id).put("kind",t.kind.name()).put("lifter",t.lifter).put("rows",strings(t.rows))
                .put("recipe",t.recipe).put("setId",t.setId).put("movementId",t.movementId)
                .put("originalMovementId",t.originalMovementId).put("name",t.name).put("assetId",t.assetId)
                .put("side",t.side).put("goal",t.goal).put("seconds",t.seconds).put("percent",t.percent)
                .put("warmUp",t.warmUp).put("openEnded",t.openEnded).put("rules",rules(t.rules))
                .put("planned",modes(t.planned)).put("modes",modes(t.modes))
                .put("block",t.block).put("blocks",t.blocks).put("round",t.round).put("rounds",t.rounds)
                .put("set",t.set).put("sets",t.sets).put("status",t.status.name()).put("suggested",finite(t.suggested))
                .put("spec",spec(t.spec)).put("changedByHand",t.changedByHand)
                .put("beganWallMs",t.beganWallMs).put("endedWallMs",t.endedWallMs);
        if(t.light)o.put("light",true);
        if(t.played!=null)o.put("played",t.played);
        if(t.effort>0)o.put("effort",finite(t.effort));
        if(t.test!=0)o.put("test",t.test);
        JSONArray parts=new JSONArray();
        for(SetResult p:t.parts)parts.put(part(p));
        if(!t.records.isEmpty())o.put("records",new JSONArray(t.records));
        return o.put("parts",parts);
    }
    static LiftTurn turn(JSONObject o) throws JSONException {
        LiftTurn t=new LiftTurn();
        t.id=o.getInt("id");t.kind=LiftTurn.Kind.valueOf(o.getString("kind"));t.lifter=o.getInt("lifter");t.rows=strings(o,"rows");
        t.recipe=o.optJSONObject("recipe");t.setId=text(o,"setId");t.movementId=text(o,"movementId");
        t.originalMovementId=text(o,"originalMovementId");t.name=text(o,"name");t.assetId=text(o,"assetId");
        t.side=o.getInt("side");t.goal=o.getInt("goal");t.seconds=o.getInt("seconds");t.percent=o.getInt("percent");
        t.light=o.optBoolean("light");t.played=o.optJSONObject("played");t.effort=o.optDouble("effort",-1);t.test=o.optInt("test");
        t.warmUp=o.getBoolean("warmUp");t.openEnded=o.getBoolean("openEnded");t.rules=rules(o.optJSONObject("rules"));
        t.planned=modes(o.optJSONObject("planned"));t.modes=modes(o.optJSONObject("modes"));
        t.block=o.getInt("block");t.blocks=o.getInt("blocks");t.round=o.getInt("round");t.rounds=o.getInt("rounds");
        t.set=o.getInt("set");t.sets=o.getInt("sets");t.status=LiftTurn.Status.valueOf(o.getString("status"));
        t.suggested=o.getDouble("suggested");t.spec=spec(o.optJSONObject("spec"));t.changedByHand=o.getBoolean("changedByHand");
        t.beganWallMs=o.getLong("beganWallMs");t.endedWallMs=o.getLong("endedWallMs");
        JSONArray parts=o.getJSONArray("parts");
        for(int i=0;i<parts.length();i++)t.parts.add(part(parts.getJSONObject(i)));
        if(o.has("records"))t.records=java.util.Arrays.asList(strings(o,"records"));
        return t;
    }
    /** The turn as it is now. The parts are finished and never change, so their list is enough. */
    static LiftTurn copy(LiftTurn t) {
        LiftTurn c=new LiftTurn();
        c.id=t.id;c.kind=t.kind;c.lifter=t.lifter;c.rows=t.rows==null?null:t.rows.clone();c.recipe=t.recipe;c.setId=t.setId;
        c.movementId=t.movementId;c.originalMovementId=t.originalMovementId;c.name=t.name;c.assetId=t.assetId;c.side=t.side;
        c.goal=t.goal;c.seconds=t.seconds;c.percent=t.percent;c.light=t.light;c.warmUp=t.warmUp;c.openEnded=t.openEnded;c.rules=t.rules;
        c.planned=t.planned;c.modes=t.modes;c.block=t.block;c.blocks=t.blocks;c.round=t.round;c.rounds=t.rounds;c.set=t.set;
        c.sets=t.sets;c.status=t.status;c.suggested=t.suggested;c.spec=t.spec;c.changedByHand=t.changedByHand;
        c.played=t.played;c.effort=t.effort;c.test=t.test;
        c.parts.addAll(t.parts);c.beganWallMs=t.beganWallMs;c.endedWallMs=t.endedWallMs;c.records=t.records;
        return c;
    }

    static JSONObject part(SetResult p) throws JSONException {
        return new JSONObject().put("end",p.end==null?null:p.end.name()).put("beginWallMs",p.beginWallMs).put("endWallMs",p.endWallMs)
                .put("beginMs",p.beginMs).put("endMs",p.endMs).put("activeMs",p.activeMs).put("tensionMs",p.tensionMs)
                .put("spec",spec(p.spec)).put("count",p.reps==null?0:p.reps.size()).put("volume",finite(p.volume))
                .put("work",finite(p.work)).put("averageWeight",finite(p.averageWeight)).put("range",finite(p.range))
                .put("spotted",finite(p.spotted)).put("maxPower",finite(p.maxPower)).put("oneRepMax",finite(p.oneRepMax))
                .put("struggling",finite(p.struggling)).put("inconsistent",finite(p.inconsistent))
                .put("rangeStruggling",finite(p.rangeStruggling)).put("rangeInconsistent",finite(p.rangeInconsistent))
                .put("timeStruggling",finite(p.timeStruggling)).put("timeInconsistent",finite(p.timeInconsistent))
                .put("speedStruggling",finite(p.speedStruggling)).put("speedInconsistent",finite(p.speedInconsistent));
    }
    /** "reps" is there only after LiftStore put it back. */
    static SetResult part(JSONObject o) throws JSONException {
        SetResult p=new SetResult();
        p.end=o.has("end")?SetResult.End.valueOf(o.getString("end")):null;
        p.beginWallMs=o.getLong("beginWallMs");p.endWallMs=o.getLong("endWallMs");p.beginMs=o.getLong("beginMs");
        p.endMs=o.getLong("endMs");p.activeMs=o.getLong("activeMs");p.tensionMs=o.getLong("tensionMs");
        p.spec=spec(o.optJSONObject("spec"));p.volume=o.getDouble("volume");p.work=o.getDouble("work");
        p.averageWeight=o.getDouble("averageWeight");p.range=o.getDouble("range");p.spotted=o.getDouble("spotted");
        p.maxPower=o.getDouble("maxPower");p.oneRepMax=o.getDouble("oneRepMax");p.struggling=o.getDouble("struggling");
        p.inconsistent=o.getDouble("inconsistent");p.rangeStruggling=o.getDouble("rangeStruggling");
        p.rangeInconsistent=o.getDouble("rangeInconsistent");p.timeStruggling=o.getDouble("timeStruggling");
        p.timeInconsistent=o.getDouble("timeInconsistent");p.speedStruggling=o.getDouble("speedStruggling");
        p.speedInconsistent=o.getDouble("speedInconsistent");
        p.reps=reps(o.optJSONArray("reps"));
        return p;
    }

    static List<RepResult> reps(JSONArray a) throws JSONException {
        List<RepResult> all=new ArrayList<>();
        for(int i=0;a!=null && i<a.length();i++)all.add(rep(a.getJSONObject(i)));
        return all;
    }
    static JSONObject rep(RepResult r) throws JSONException {
        return new JSONObject().put("number",r.number).put("beginWallMs",r.beginWallMs).put("endWallMs",r.endWallMs)
                .put("beginMs",r.beginMs).put("endMs",r.endMs).put("base",finite(r.base)).put("chains",finite(r.chains))
                .put("ecc",finite(r.ecc)).put("flex",finite(r.flex)).put("spotted",finite(r.spotted))
                .put("averageWeight",finite(r.averageWeight)).put("maxWeight",finite(r.maxWeight))
                .put("averageSpeed",finite(r.averageSpeed)).put("maxUp",finite(r.maxUp)).put("maxDown",finite(r.maxDown))
                .put("meanUp",finite(r.meanUp)).put("meanDown",finite(r.meanDown)).put("boardMeanUp",finite(r.boardMeanUp))
                .put("maxPower",finite(r.maxPower)).put("speedAtMaxPower",finite(r.speedAtMaxPower))
                .put("weightAtMaxPower",finite(r.weightAtMaxPower)).put("work",finite(r.work))
                .put("maxPowerMs",r.maxPowerMs).put("maxRangeMs",r.maxRangeMs).put("low",finite(r.low)).put("high",finite(r.high))
                .put("range",finite(r.range)).put("distance",finite(r.distance)).put("upFrom",finite(r.upFrom))
                .put("upTo",finite(r.upTo)).put("downFrom",finite(r.downFrom)).put("downTo",finite(r.downTo))
                .put("upFromMs",r.upFromMs).put("upToMs",r.upToMs).put("downFromMs",r.downFromMs).put("downToMs",r.downToMs)
                .put("lowInRange",finite(r.lowInRange)).put("highInRange",finite(r.highInRange))
                .put("leftArm",r.leftArm).put("rightArm",r.rightArm).put("volume",finite(r.volume))
                .put("tension",curve(r.tension)).put("power",curve(r.power));
    }
    static RepResult rep(JSONObject o) throws JSONException {
        RepResult r=new RepResult();
        r.number=o.getInt("number");r.beginWallMs=o.getLong("beginWallMs");r.endWallMs=o.getLong("endWallMs");
        r.beginMs=o.getLong("beginMs");r.endMs=o.getLong("endMs");r.base=o.getDouble("base");r.chains=o.getDouble("chains");
        r.ecc=o.getDouble("ecc");r.flex=o.getDouble("flex");r.spotted=o.getDouble("spotted");
        r.averageWeight=o.getDouble("averageWeight");r.maxWeight=o.getDouble("maxWeight");
        r.averageSpeed=o.getDouble("averageSpeed");r.maxUp=o.getDouble("maxUp");r.maxDown=o.getDouble("maxDown");
        r.meanUp=o.getDouble("meanUp");r.meanDown=o.getDouble("meanDown");r.boardMeanUp=o.getDouble("boardMeanUp");
        r.maxPower=o.getDouble("maxPower");r.speedAtMaxPower=o.getDouble("speedAtMaxPower");
        r.weightAtMaxPower=o.getDouble("weightAtMaxPower");r.work=o.getDouble("work");r.maxPowerMs=o.getLong("maxPowerMs");
        r.maxRangeMs=o.getLong("maxRangeMs");r.low=o.getDouble("low");r.high=o.getDouble("high");r.range=o.getDouble("range");
        r.distance=o.getDouble("distance");r.upFrom=o.getDouble("upFrom");r.upTo=o.getDouble("upTo");
        r.downFrom=o.getDouble("downFrom");r.downTo=o.getDouble("downTo");r.upFromMs=o.getLong("upFromMs");
        r.upToMs=o.getLong("upToMs");r.downFromMs=o.getLong("downFromMs");r.downToMs=o.getLong("downToMs");
        r.lowInRange=o.getDouble("lowInRange");r.highInRange=o.getDouble("highInRange");
        r.leftArm=text(o,"leftArm");r.rightArm=text(o,"rightArm");r.volume=o.getDouble("volume");
        r.tension=curve(o.optJSONArray("tension"));r.power=curve(o.optJSONArray("power"));
        return r;
    }

    static JSONObject spec(LoadSpec s) throws JSONException {
        if(s==null)return null;
        JSONObject o=new JSONObject().put("base",s.base).put("ecc",s.ecc).put("rom",s.rom).put("romMode",s.romMode).put("spotter",s.spotter);
        return s.isSpring()?o.put("level",s.level).put("spring",s.spring):o;
    }
    static LoadSpec spec(JSONObject o) throws JSONException {
        return o==null?null:o.has("level")?LoadSpec.stored(o.getInt("level"),o.getInt("spring")):new LoadSpec(o.getInt("base"),o.getInt("ecc"),o.getInt("rom"),o.getInt("romMode"),o.getInt("spotter"));
    }
    static JSONObject modes(Modes m) throws JSONException {
        if(m==null)return null;
        JSONObject o=new JSONObject().put("ecc",m.ecc).put("chains",m.chains).put("flex",m.flex).put("curve",m.curve).put("spotter",m.spotter);
        return m.spring>0?o.put("spring",m.spring):o;
    }
    static Modes modes(JSONObject o) throws JSONException {
        return o==null?null:o.has("spring")?Modes.spring(o.getInt("spring")==2):new Modes(o.getDouble("ecc"),o.getDouble("chains"),o.getDouble("flex"),o.getInt("curve"),o.getInt("spotter"));
    }
    static JSONObject rules(RepRules r) throws JSONException {
        if(r==null)return null;
        JSONObject o=new JSONObject().put("startsLow",r.startsLow).put("together",r.together).put("alternating",r.alternating)
                .put("counts",r.counts).put("smallRange",r.smallRange).put("bar",r.bar).put("goal",r.goal);
        return r.spring==null?o:o.put("spring",r.spring.seconds).put("perRep",r.spring.perRep);
    }
    static RepRules rules(JSONObject o) throws JSONException {
        if(o==null)return null;
        RepRules r=new RepRules(o.getBoolean("startsLow"),o.getBoolean("together"),o.getBoolean("alternating"),
                o.getBoolean("counts"),o.getBoolean("smallRange"),o.getBoolean("bar"),o.getInt("goal"));
        return o.has("spring")?r.with(new Springs.Rules(o.getInt("spring"),o.getDouble("perRep"))):r;
    }

    private static JSONArray strings(String[] all) {
        if(all==null)return new JSONArray();
        JSONArray a=new JSONArray();
        for(String s:all)a.put(s==null?JSONObject.NULL:s);
        return a;
    }
    private static String[] strings(JSONObject o,String key) throws JSONException {
        JSONArray a=o.getJSONArray(key);
        String[] all=new String[a.length()];
        for(int i=0;i<all.length;i++)all[i]=a.isNull(i)?null:a.getString(i);
        return all;
    }
    private static String text(JSONObject o,String key){return o.isNull(key)?null:o.optString(key,null);}
    private static JSONArray curve(float[] v) throws JSONException {
        if(v==null)return null;
        JSONArray a=new JSONArray();
        for(float x:v)a.put(Math.round(finite(x)*10)/10.0);
        return a;
    }
    private static float[] curve(JSONArray a) throws JSONException {
        if(a==null)return null;
        float[] v=new float[a.length()];
        for(int i=0;i<v.length;i++)v[i]=(float)a.getDouble(i);
        return v;
    }
}
