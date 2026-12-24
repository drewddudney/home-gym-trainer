package app.homegym;

import static org.junit.Assert.*;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Random;
import java.util.Set;

/** Every body against the server's schema file and its rules (homegym_powered.py), also for readings that make no sense. */
public class LiftPayloadTest {
    private static final JSONObject DEFS=TestData.read("lift_schema.json").optJSONObject("$defs");
    private static final long BEGAN=1451325600000L;

    // ---- the server's checks

    static void shape(String name,Object body) throws Exception {
        // As it goes over the wire: 20.0 is written as 20.
        Object sent=body instanceof JSONArray?new JSONArray(body.toString()):new JSONObject(body.toString());
        check(DEFS.getJSONObject(name),sent,name);
    }
    private static void check(JSONObject s,Object v,String at) throws Exception {
        if(s.has("$ref")){check(DEFS.getJSONObject(s.getString("$ref").replaceAll(".*/","")),v,at);return;}
        if(s.has("const")){assertTrue(at+" "+v,same(s.get("const"),v));return;}
        if(s.has("enum")) {
            boolean any=false;
            for(int i=0;i<s.getJSONArray("enum").length();i++)any|=same(s.getJSONArray("enum").get(i),v);
            assertTrue(at+" "+v,any);
            return;
        }
        switch(s.getString("type")) {
            case "integer":assertTrue(at+" "+v,v instanceof Integer || v instanceof Long);
            case "number":
                double d=((Number)v).doubleValue();
                assertTrue(at+" "+v,d>=s.optDouble("minimum",-1e99) && d<=s.optDouble("maximum",1e99));
                if(s.has("multipleOf"))assertEquals(at,0,d/s.getDouble("multipleOf")%1,0);
                return;
            case "boolean":assertTrue(at,v instanceof Boolean);return;
            case "string":
                assertTrue(at+" "+v,v instanceof String && ((String)v).length()<=s.optInt("maxLength",65536));
                if(s.has("pattern"))assertTrue(at+" "+v,((String)v).matches(s.getString("pattern").replaceAll("^\\^|\\$$","")));
                return;
            case "array":
                JSONArray a=(JSONArray)v;
                assertTrue(at,a.length()>=s.optInt("minItems") && a.length()<=s.optInt("maxItems",1<<20));
                Set<String> seen=new HashSet<>();
                for(int i=0;i<a.length();i++) {
                    check(s.getJSONObject("items"),a.get(i),at);
                    if(s.optBoolean("uniqueItems"))assertTrue(at,seen.add(a.get(i).toString()));
                }
                return;
            default:
                JSONObject o=(JSONObject)v,fields=s.getJSONObject("properties");
                JSONArray need=s.getJSONArray("required");
                for(int i=0;i<need.length();i++)assertTrue(at+" misses "+need.get(i),o.has(need.getString(i)));
                for(Iterator<String> k=o.keys();k.hasNext();) {
                    String key=k.next();
                    assertTrue(at+" has unknown "+key,fields.has(key));
                    check(fields.getJSONObject(key),o.get(key),at+"."+key);
                }
        }
    }
    private static boolean same(Object a,Object b) {
        return a instanceof Number && b instanceof Number?((Number)a).doubleValue()==((Number)b).doubleValue():a.equals(b);
    }
    private static long ms(JSONObject o,String key) throws Exception {return Instant.parse(o.getString(key)).toEpochMilli();}
    private static void close(String what,double a,double b,double share,double least) {
        assertTrue(what+" "+a+" "+b,Math.abs(a-b)<=Math.max(least,share*Math.max(Math.abs(a),Math.abs(b))));
    }
    static void rules(JSONObject set,long began) throws Exception {
        shape("poweredSet",set);
        long from=ms(set,"beginTime"),to=ms(set,"endTime"),prior=from;
        assertTrue(began-5000<=from && from<to);
        assertTrue(set.getInt("duration")<=(to-from)/1000.+1);
        JSONArray reps=set.getJSONArray("reps");
        assertEquals(set.getInt("repCount"),reps.length());
        boolean spring=set.getInt("weightControlMode")==26;
        assertEquals(spring,set.getInt("resistanceLevel")!=0);assertTrue(spring || set.getInt("suggestedResistanceLevel")==0);
        if(spring) {
            assertEquals(5,set.getDouble("baseWeight"),0);assertEquals("OFF",set.getString("spotterMode"));
            for(String key:new String[]{"chainsWeight","eccentricWeight","romWeight","romWeightMode"})assertEquals(key,0,set.getDouble(key),0);
        }
        if(reps.length()==0) {
            assertEquals(0,set.getDouble("volume"),0);assertEquals(0,set.getDouble("concentricWork"),0);
            assertEquals(0,set.getJSONArray("prs").length());
            return;
        }
        double volume=0,work=0,spotted=0;
        Set<String> ids=new HashSet<>();
        JSONObject r=null;
        for(int i=0;i<reps.length();i++) {
            r=reps.getJSONObject(i);
            assertEquals(i+1,r.getInt("repNum"));
            assertEquals(set.getString("id"),r.getString("workoutSetActivityId"));
            assertTrue(ids.add(r.getString("id")));
            long first=ms(r,"beginTime"),last=ms(r,"endTime");
            assertTrue(prior<=first && first<last && last<=to);
            prior=first;
            close("power",r.getDouble("maxConcentricPower"),r.getDouble("speedAtMaxConcentricPower")*r.getDouble("weightAtMaxConcentricPower"),.01,.5);
            double base=r.getDouble("baseWeight"),most=2*(base+r.getDouble("chainsWeight")+r.getDouble("romWeight")+r.getDouble("eccentricWeight")/2);
            double v=r.getDouble("volume");
            assertTrue("volume "+v,base+r.getDouble("maxSpottedWeight")-.6<=v && v<=(spring?150:most)+.6);
            volume+=v;work+=r.getDouble("concentricWork");spotted=Math.min(spotted,r.getDouble("maxSpottedWeight"));
        }
        assertEquals(set.getDouble("baseWeight"),r.getDouble("baseWeight"),0);
        for(String key:new String[]{"chainsWeight","eccentricWeight","romWeight"})close(key,set.getDouble(key),r.getDouble(key),0,.01);
        close("spotted",set.getDouble("maxSpottedWeight"),spotted,0,.01);
        if(spring) {
            double all=set.getDouble("volume");
            assertTrue("volume "+all,all<=75*(set.getInt("duration")+1) && set.getDouble("concentricWork")<=all*200+1);
            return;
        }
        close("volume",set.getDouble("volume"),volume,.002,.5);
        close("work",set.getDouble("concentricWork"),work,.002,1);
    }

    // ---- a workout

    static final String CURL="45b9b775-a1ad-53a9-b492-0402d8c3b5cc",PRESS="938af525-c5f8-5573-98f6-9c45173f0130",
            OTHER="f1796e5f-ddc2-545a-aa6e-f1dd0d06ace1";
    static JSONObject row(String id,String movement,int order) throws Exception {
        return new JSONObject().put("id",id).put("movementId",movement).put("blockNumber",1).put("blockStart",order==0)
                .put("sortOrder",order).put("repetition",1).put("repetitionTotal",1).put("round",1).put("setGroup",1)
                .put("burnout",false).put("spotter",false).put("dropSet",false).put("eccentric",order==0).put("chains",false)
                .put("flex",false).put("progressive",false).put("skipSetup",false).put("skipDemo",false).put("finalSet",false)
                .put("calibration",false).put("practice",false).put("warmUp",false).put("description","")
                .put("blockId",JSONObject.NULL).put("originalMovementId",JSONObject.NULL).put("autoReplacementReason",JSONObject.NULL);
    }
    static JSONObject detail() throws Exception {
        return new JSONObject().put("id","9e584399-6f01-5787-b1e0-1cffcfc6bba0").put("title","Example").put("type","Custom")
                .put("level","INTERMEDIATE").put("assetId",JSONObject.NULL).put("tags",JSONObject.NULL).put("style",JSONObject.NULL)
                .put("playbackType",JSONObject.NULL).put("goalIds",new JSONArray().put("g")).put("programId",JSONObject.NULL)
                .put("sets",new JSONArray().put(row("s0",PRESS,0).put("prescribedReps",8).put("prescribedDuration",JSONObject.NULL))
                        .put(row("s1",LiftPayload.REST,1).put("prescribedDuration",45))
                        .put(row("s2",CURL,2).put("prescribedDuration",30).put("weightPercentage",90)));
    }
    static Workout workout(int people) throws Exception {
        String[] ids={"40f9883c-f759-5418-a3ac-427b8dcdc6c5","06470c57-f2b1-5b21-91ca-29eb404bc394"};
        String[] uids={"c3a5889e-7ee4-5c97-bebd-b682934a1a80","c07b454e-e072-5d35-989b-56c29a50a5d0"},n={"one","two"};
        return new Workout("673baabc-26d6-55a7-ae50-99b05659fd31",Arrays.copyOf(uids,people),Arrays.copyOf(n,people),Arrays.copyOf(n,people),
                Arrays.copyOf(ids,people),detail(),"custom",BEGAN,true);
    }
    static LiftTurn turn(JSONObject recipe,int side,String... rows) throws Exception {
        LiftTurn t=new LiftTurn();
        t.recipe=recipe;t.setId=recipe.getString("id");t.movementId=recipe.getString("movementId");t.originalMovementId="";
        t.side=side;t.rows=rows;t.kind=LiftTurn.Kind.REPS;t.spec=new LoadSpec(300,0,0,0,LoadSpec.SPOTTER);
        t.modes=t.planned=new Modes(0,0,0,0,LoadSpec.SPOTTER);
        return t;
    }
    private static String id(int n){return LiftPayload.name("row"+n);}
    static RepResult rep(int number,long wall,Random r) {
        RepResult p=new RepResult();
        p.number=number;p.beginWallMs=wall;p.endWallMs=wall+2900;p.beginMs=5000+number*3000;p.endMs=p.beginMs+2900;
        p.base=30;p.averageWeight=p.maxWeight=30;p.averageSpeed=18;p.maxUp=40+r.nextInt(5);p.maxDown=-30;p.meanUp=22;p.meanDown=-15;p.boardMeanUp=23;
        p.speedAtMaxPower=35.127;p.weightAtMaxPower=30;p.maxPower=p.speedAtMaxPower*30;p.work=700.33;p.range=25;p.low=2;p.high=27;p.distance=50;
        p.upFrom=2;p.upTo=27;p.downFrom=27;p.downTo=2;p.highInRange=1;p.leftArm="ExtendedMoving";p.rightArm="ExtendedMoving";p.volume=60;
        return p;
    }
    static SetResult part(int first,int n,long wall,Random r) {
        List<RepResult> all=new ArrayList<>();
        for(int i=0;i<n;i++)all.add(rep(first+i,wall+i*3000L,r));
        SetResult s=RepCounter.sum(all,new LoadSpec(300,0,0,0,LoadSpec.SPOTTER),RepRules.REST,first-1,SetResult.End.WEIGHT_OFF);
        s.beginWallMs=wall-1000;s.endWallMs=wall+n*3000L+500;s.activeMs=n*3000L+1500;
        return s;
    }

    private static final List<String> NONE=Collections.emptyList();
    @Test public void startOfOnePerson() throws Exception {
        Workout w=workout(1);
        JSONArray sets=w.detail.getJSONArray("sets");
        List<LiftTurn> turns=Arrays.asList(turn(sets.getJSONObject(0),0,id(0)),turn(sets.getJSONObject(0),1,id(1)),
                turn(sets.getJSONObject(1),-1,id(2)),turn(sets.getJSONObject(2),-1,id(3)));
        List<JSONObject> rows=LiftPayload.plan(w,0,turns,NONE);
        JSONObject start=LiftPayload.start(w,0,rows,null).put("deviceId","EMU_0123456789");
        shape("start",start);
        assertEquals(4,rows.size());
        assertEquals("[0, 1, null, null]",Arrays.asList(rows.get(0).opt("sideNumber"),rows.get(1).opt("sideNumber"),
                rows.get(2).opt("sideNumber"),rows.get(3).opt("sideNumber")).toString());
        assertEquals(8,rows.get(0).getInt("prescribedReps"));assertFalse(rows.get(0).has("prescribedDuration"));
        assertTrue(rows.get(0).getBoolean("eccentric"));
        assertEquals(13,rows.get(2).getInt("durationBasedRepGoal"));     // 45 s
        assertEquals(9,rows.get(3).getInt("durationBasedRepGoal"));      // 30 s
        assertEquals(90,rows.get(3).getInt("weightPercentage"));assertEquals(100,rows.get(0).getInt("weightPercentage"));
        assertEquals("MiniDemo",start.getString("workoutPlaybackType"));
        assertEquals("2015-12-28T18:00:00.000Z",start.getString("beginTime"));
        assertFalse(start.has("partnerActivityId"));assertFalse(start.getJSONObject("contentCard").has("assetId"));
        assertFalse(start.has("programId"));
    }

    @Test public void partnersKeepTheRestRows() throws Exception {
        Workout w=workout(2);
        JSONArray sets=w.detail.getJSONArray("sets");
        // One floor row for both, none for the rest.
        List<LiftTurn> turns=Arrays.asList(turn(sets.getJSONObject(0),-1,id(0),null),turn(sets.getJSONObject(0),-1,null,id(1)),
                turn(sets.getJSONObject(2),-1,id(2),id(3)));
        for(int who=0;who<2;who++) {
            List<JSONObject> rows=LiftPayload.plan(w,who,turns,NONE);
            JSONObject start=LiftPayload.start(w,who,rows,w.activityIds[1-who]).put("deviceId","d");
            shape("start",start);
            assertEquals(3,rows.size());
            assertEquals(id(who),rows.get(0).getString("id"));assertEquals(id(2+who),rows.get(2).getString("id"));
            assertEquals(LiftPayload.REST,rows.get(1).getString("movementId"));
            assertEquals(w.activityIds[1-who],start.getString("partnerActivityId"));
            assertTrue(LiftPayload.alone(start,w));
            shape("start",start);
            assertFalse(start.has("partnerActivityId"));assertEquals(0,start.getJSONArray("partnerActivityIds").length());
            assertEquals(w.activityIds[who],start.getString("workoutSessionId"));
            assertFalse(LiftPayload.alone(start,w));
            assertEquals(rows.toString(),LiftPayload.plan(w,who,turns,NONE).toString());     // built again after a kill: the same ids
        }
        // Joined after the first set: the rest is his row too, or the server does not find the recipe.
        List<JSONObject> late=LiftPayload.plan(w,1,turns.subList(2,3),Collections.singletonList(sets.getJSONObject(0).getString("id")));
        assertEquals(2,late.size());
        assertEquals(LiftPayload.REST,late.get(0).getString("movementId"));assertEquals(id(3),late.get(1).getString("id"));
        // Saved alone after all: the first set is there again, as one he skipped.
        JSONObject start=LiftPayload.start(w,1,late,w.activityIds[0]).put("deviceId","d");
        assertTrue(LiftPayload.alone(start,w));
        shape("start",start);
        assertEquals(new JSONArray(LiftPayload.plan(w,1,turns.subList(2,3),NONE)).toString(),start.getJSONArray("workoutSetActivity").toString());
        assertEquals(3,start.getJSONArray("workoutSetActivity").length());
        // Nobody can save the plan of somebody else alone: he names his partner again and keeps every set of the recipe.
        assertTrue(LiftPayload.together(start,w,null));
        shape("start",start);
        assertEquals(w.activityIds[0],start.getString("partnerActivityId"));
        assertEquals("[\""+w.activityIds[0]+"\"]",start.getJSONArray("partnerActivityIds").toString());
        assertEquals(w.sessionId,start.getString("workoutSessionId"));
        assertEquals(3,start.getJSONArray("workoutSetActivity").length());
        assertFalse("once is enough",LiftPayload.together(start,w,null));
        // The server took him into the workout: its plan for him begins where he joined, so the first set is not his again.
        assertTrue(LiftPayload.alone(start,w));
        assertTrue(LiftPayload.together(start,w,Collections.singletonList("s0")));
        shape("start",start);
        assertEquals(new JSONArray(late).toString(),start.getJSONArray("workoutSetActivity").toString());
        Workout solo=workout(1);
        assertFalse(LiftPayload.together(LiftPayload.start(solo,0,LiftPayload.plan(solo,0,turns.subList(0,1),NONE),null),solo,null));
    }
    /** The server closes a free lift only for somebody who lifts alone: each of two has one of his own, with nobody named. */
    @Test public void aFreeLiftOfTwoIsTwoFreeLifts() throws Exception {
        Workout two=workout(2);
        two.detail.put("id",FreeLift.WORKOUT).put("sets",new JSONArray());
        java.util.Set<String> sessions=new java.util.HashSet<>();
        for(int who=0;who<2;who++) {
            JSONObject start=LiftPayload.start(two,who,Collections.<JSONObject>emptyList(),two.activityIds[1-who]).put("deviceId","d");
            shape("start",start);
            assertFalse(start.has("partnerActivityId"));assertEquals(0,start.getJSONArray("partnerActivityIds").length());
            assertEquals(two.activityIds[who],start.getString("id"));assertEquals(two.uids[who],start.getString("userId"));
            assertTrue(sessions.add(start.getString("workoutSessionId")));
            assertFalse(LiftPayload.alone(start,two));assertFalse(LiftPayload.together(start,two,null));
        }
        assertTrue("the first person keeps the session of the workout",sessions.contains(two.sessionId));
        // Kept by an app that still named the partner: it goes through as it is once the name is gone.
        JSONObject old=LiftPayload.start(two,1,Collections.<JSONObject>emptyList(),null).put("deviceId","d").put("workoutSessionId",two.sessionId)
                .put("partnerActivityId",two.activityIds[0]).put("partnerActivityIds",new JSONArray().put(two.activityIds[0]));
        assertTrue(LiftPayload.alone(old,two));
        shape("start",old);
        assertEquals(two.activityIds[1],old.getString("workoutSessionId"));assertEquals(0,old.getJSONArray("workoutSetActivity").length());
    }
    /** Exchanged on the workout page: the start is the recipe all the same, or the server does not find it. */
    @Test public void aSwapBeforeTheStartIsNotInTheStart() throws Exception {
        Workout w=workout(1);
        JSONArray sets=w.detail.getJSONArray("sets");
        LiftTurn t=turn(sets.getJSONObject(0),-1,id(7)),rest=turn(sets.getJSONObject(2),-1,id(8));
        List<LiftTurn> turns=Arrays.asList(t,rest);
        String planned=LiftPayload.plan(w,0,turns,NONE).toString();
        t.movementId=OTHER;t.originalMovementId=PRESS;
        List<JSONObject> rows=LiftPayload.plan(w,0,turns,NONE);
        assertTrue(LiftPayload.swapped(t));assertFalse(LiftPayload.swapped(rest));
        assertEquals(LiftPayload.unplayed(w,0,"s0"),rows.get(0).getString("id"));
        assertEquals(planned,rows.toString().replace(rows.get(0).getString("id"),id(7)));
    }
    /** The server compares the text too, and "" is not the same as nothing. */
    @Test public void descriptionAsInTheRecipe() throws Exception {
        Workout w=workout(1);
        JSONObject row=w.detail.getJSONArray("sets").getJSONObject(0);
        row.remove("description");
        assertFalse(LiftPayload.info(w,0,row,id(0),null).has("description"));
        assertFalse(LiftPayload.info(w,0,row.put("description",JSONObject.NULL),id(0),null).has("description"));
        assertEquals("",LiftPayload.info(w,0,row.put("description",""),id(0),null).get("description"));
        assertEquals("slow",LiftPayload.info(w,0,row.put("description","slow"),id(0),null).get("description"));
    }

    /** The recipe the server looks for has every field it has read, also the rare ones. Without the reason why the server
     *  had exchanged a movement itself, it would refuse the workout for good. */
    @Test public void rareFieldsOfTheRecipe() throws Exception {
        Workout w=workout(1);
        JSONObject row=w.detail.getJSONArray("sets").getJSONObject(2);
        JSONObject before=LiftPayload.start(w,0,LiftPayload.plan(w,0,Collections.<LiftTurn>emptyList(),NONE),null).put("deviceId","d");
        assertFalse(LiftPayload.mended(before,w));
        row.put("autoReplacementReason","DeprecatedMovement").put("originalMovementId",OTHER).put("progressive",true).put("progressiveType","x")
                .put("modelId","m").put("prescribedResistanceLevel",4);
        JSONObject now=LiftPayload.start(w,0,LiftPayload.plan(w,0,Collections.<LiftTurn>emptyList(),NONE),null).put("deviceId","d");
        shape("start",now);
        JSONObject last=now.getJSONArray("workoutSetActivity").getJSONObject(2);
        assertEquals("DeprecatedMovement x m 4 true",last.getString("autoReplacementReason")+" "+last.getString("progressiveType")+" "
                +last.getString("modelId")+" "+last.getInt("prescribedResistanceLevel")+" "+last.getBoolean("progressive"));
        before.getJSONArray("workoutSetActivity").getJSONObject(2).put("originalMovementId",OTHER);
        assertTrue("one that waits without it",LiftPayload.mended(before,w));
        shape("start",before);
        assertTrue(LiftUploader.agrees(now,before) && LiftUploader.agrees(before,now));
        assertFalse(LiftPayload.mended(before,w));
    }
    /** What the server cannot match comes in as the sets that were lifted, under the plan's name. */
    @Test public void withoutAPlan() throws Exception {
        Workout w=workout(2);
        w.detail.put(Recipes.DAYS,new JSONObject().put(w.uids[1],new JSONObject().put("programId","p1").put("programEnrollmentId","e1")));
        JSONArray sets=w.detail.getJSONArray("sets");
        List<LiftTurn> turns=Arrays.asList(turn(sets.getJSONObject(0),-1,id(0),id(1)),turn(sets.getJSONObject(2),-1,id(2),id(3)));
        JSONObject start=LiftPayload.start(w,1,LiftPayload.plan(w,1,turns,NONE),w.activityIds[0]).put("deviceId","d");
        assertFalse(LiftPayload.loose(start));
        assertTrue(LiftPayload.loosened(start));assertTrue(LiftPayload.loose(start));assertFalse(LiftPayload.loosened(start));
        shape("start",start);
        assertEquals("Example",start.getJSONObject("contentCard").getString("workoutTitle"));
        assertEquals(w.activityIds[1],start.getString("workoutSessionId"));assertEquals(0,start.getJSONArray("partnerActivityIds").length());
        for(String gone:new String[]{"partnerActivityId","programId","programEnrollmentId"})assertFalse(gone,start.has(gone));
        assertEquals("a free lift plans nothing before it is lifted",0,start.getJSONArray("workoutSetActivity").length());
        assertFalse(LiftPayload.together(start,w,null));
        // One side is a set of its own there: the server would wait for the other side for good.
        JSONObject side=LiftPayload.info(w,1,sets.getJSONObject(0),id(1),turn(sets.getJSONObject(0),1,id(0),id(1)));
        assertEquals(1,side.getInt("sideNumber"));
        JSONObject row=LiftPayload.freed(new JSONObject(side.toString()));
        shape("setInfo",row);
        assertFalse(row.has("sideNumber"));assertEquals(FreeLift.WORKOUT,row.getString("workoutId"));assertEquals(side.getString("setId"),row.getString("setId"));
    }
    /** 80 lb at recovery weight are not 80 lb the next time: the set says 80 %, the start keeps the plan's number. */
    @Test public void recoveryWeightSaysItsShare() throws Exception {
        Workout w=workout(1);
        LiftTurn t=turn(w.detail.getJSONArray("sets").getJSONObject(2),-1,id(0));
        JSONObject info=LiftPayload.info(w,0,t.recipe,id(0),t);
        assertSame(info,LiftPayload.lifted(info,t));
        t.light(true);
        assertEquals(90,LiftPayload.info(w,0,t.recipe,id(0),t).getInt("weightPercentage"));
        JSONObject own=LiftPayload.lifted(info,t);
        shape("setInfo",own);
        assertEquals(80,own.getInt("weightPercentage"));assertEquals(90,info.getInt("weightPercentage"));
    }
    /** The trainer's clock was two hours ahead: every time in a request is, and nothing else in it. */
    @Test public void allTimesMoveTogether() throws Exception {
        LiftTurn t=turn(workout(1).detail.getJSONArray("sets").getJSONObject(0),-1,id(0));
        Random r=new Random(3);
        t.parts.add(part(1,3,BEGAN+20000,r));
        JSONObject set=LiftPayload.set(t,id(0),BEGAN,-1,null),said=LiftPayload.cue(new JSONObject().put("feedback","at \"2015-12-22T10:00:00.000Z"),id(0),PRESS,"u",0,BEGAN);
        set.put("triggeredFeedback",new JSONArray().put(said));
        assertSame("",LiftPayload.moved("",0));
        t.parts.clear();t.parts.add(part(1,3,BEGAN+20000-7200000,new Random(3)));
        JSONObject wanted=LiftPayload.set(t,id(0),BEGAN-7200000,-1,null);
        wanted.put("triggeredFeedback",new JSONArray().put(new JSONObject(said.toString()).put("triggeredAt",LiftPayload.utc(BEGAN-7200000))));
        assertEquals(wanted.toString(),LiftPayload.moved(set.toString(),7200000));
        rules(new JSONObject(LiftPayload.moved(set.toString(),7200000)),BEGAN-7200000);
    }

    @Test public void swappedRowNamesTheFirstMovement() throws Exception {
        Workout w=workout(1);
        LiftTurn t=turn(w.detail.getJSONArray("sets").getJSONObject(0),-1,id(7));
        t.movementId=OTHER;t.originalMovementId=PRESS;
        JSONObject info=LiftPayload.info(w,0,t.recipe,id(7),t);
        shape("setInfo",info);
        assertEquals("s0",info.getString("setId"));assertEquals(OTHER,info.getString("movementId"));assertEquals(PRESS,info.getString("originalMovementId"));
    }

    @Test public void programDayNeedsAnEnrollment() throws Exception {
        Workout w=workout(1);
        w.detail.put("programId","p1");
        assertFalse(LiftPayload.start(w,0,new ArrayList<JSONObject>(),null).has("programId"));
        w.detail.put(Recipes.DAYS,new JSONObject().put(w.uids[0],new JSONObject().put("programId","p1").put("programEnrollmentId","e1")));
        JSONObject o=LiftPayload.start(w,0,new ArrayList<JSONObject>(),null);
        assertEquals("p1e1",o.getString("programId")+o.getString("programEnrollmentId"));assertFalse(o.has("programWorkoutId"));
        String plain=LiftPayload.start(workout(1),0,new ArrayList<JSONObject>(),null).toString();
        assertTrue(LiftPayload.ordinary(o));assertEquals("his program has moved on",plain,o.toString());assertFalse(LiftPayload.ordinary(o));
    }

    @Test public void partsBecomeOneSet() throws Exception {
        Workout w=workout(1);
        Random r=new Random(3);
        LiftTurn t=turn(w.detail.getJSONArray("sets").getJSONObject(0),-1,id(0));
        t.suggested=31.5;
        t.parts.add(part(1,3,BEGAN+20000,r));
        JSONObject first=LiftPayload.set(t,id(0),BEGAN,-1,null);
        t.parts.add(part(4,5,BEGAN+90000,r));
        JSONObject both=LiftPayload.set(t,id(0),BEGAN,-1,Arrays.asList("Power","Nonsense"));
        rules(first,BEGAN);rules(both,BEGAN);
        assertEquals(3,first.getInt("repCount"));assertEquals(8,both.getInt("repCount"));
        assertEquals(-1,first.getDouble("strugglingScore"),0);assertTrue(both.getDouble("strugglingScore")>=0);
        assertEquals(480,both.getDouble("volume"),0);assertEquals(30,both.getDouble("avgWeight"),0);
        assertEquals(27,both.getInt("duration"));                        // the parts, not the pause between them
        assertEquals("SPOTTER",both.getString("spotterMode"));assertEquals("[\"Power\"]",both.getJSONArray("prs").toString());
        assertEquals(first.getJSONArray("reps").getJSONObject(0).toString(),both.getJSONArray("reps").getJSONObject(0).toString());
        assertEquals(31.5,both.getDouble("suggestedWeight"),0);
        t.percent=80;t.suggested=41;                                     // stored as it was before the percent of the plan
        assertEquals(51.25,LiftPayload.set(t,id(0),BEGAN,-1,null).getDouble("suggestedWeight"),0);t.percent=100;
        assertEquals("OFF",LiftPayload.set(t,id(0),BEGAN,LoadSpec.SPOT_OFF,null).getString("spotterMode"));     // the other side came first
    }

    @Test public void restAndFloorRows() throws Exception {
        Workout w=workout(1);
        LiftTurn t=turn(w.detail.getJSONArray("sets").getJSONObject(1),-1,id(0));
        t.kind=LiftTurn.Kind.REST;t.spec=null;t.modes=null;
        SetResult p=new SetResult();
        p.spec=LoadSpec.NEUTRAL;p.reps=Collections.emptyList();p.beginWallMs=BEGAN+1000;p.endWallMs=BEGAN+46000;p.activeMs=45000;
        t.parts.add(p);
        JSONObject set=LiftPayload.set(t,id(0),BEGAN,-1,Collections.singletonList("Power"));
        rules(set,BEGAN);
        assertEquals(5,set.getDouble("baseWeight"),0);assertEquals(45,set.getInt("duration"));assertEquals("OFF",set.getString("spotterMode"));
    }

    @Test public void modesAreSharesOnlyWhenTheyWereThere() throws Exception {
        Workout w=workout(1);
        LiftTurn t=turn(w.detail.getJSONArray("sets").getJSONObject(0),-1,id(0));
        t.modes=new Modes(0,0,.25,3,LoadSpec.BURNOUT);
        SetResult p=part(1,4,BEGAN+5000,new Random(1));
        p.spec=new LoadSpec(300,0,75,3,LoadSpec.BURNOUT);
        for(RepResult r:p.reps){r.flex=7.5;r.spotted=-3.2;r.volume=2*(30-3.2);}
        t.parts.add(p);
        JSONObject set=LiftPayload.set(t,id(0),BEGAN,-1,null);
        rules(set,BEGAN);
        assertEquals("7.5 0.25 3 BURNOUT -3.2",set.get("romWeight")+" "+set.get("romWeightFrac")+" "+set.get("romWeightMode")+" "
                +set.get("spotterMode")+" "+set.get("maxSpottedWeight"));
        assertEquals(0,set.getDouble("chainsWeightFrac"),0);
    }

    /** Whatever the board, the clock or a bug delivers: the body is one the server takes, and good numbers stay as they are. */
    @Test public void anyReadingGivesAValidSet() throws Exception {
        Workout w=workout(1);
        Random r=new Random(11);
        double[] odd={Double.NaN,Double.POSITIVE_INFINITY,Double.NEGATIVE_INFINITY,-1e300,1e300,-0.,0,Double.MIN_VALUE,-7.77777,1234.5678,99999};
        long[] times={Long.MIN_VALUE/4,-1,0,1,BEGAN-3600000,BEGAN,BEGAN+3600000,Long.MAX_VALUE/1000000};
        for(int round=0;round<800;round++) {
            LiftTurn t=turn(w.detail.getJSONArray("sets").getJSONObject(0),-1,id(0));
            t.suggested=odd[r.nextInt(odd.length)];
            for(int parts=1+r.nextInt(3),n=1;parts>0;parts--) {
                SetResult p=part(n,r.nextInt(round%50==0?200:5),BEGAN+n*3000L,r);
                n+=p.reps.size();
                for(int hits=r.nextInt(6);hits>0;hits--)spoil(p,odd,times,r);
                for(RepResult one:p.reps)for(int hits=r.nextInt(6);hits>0;hits--)spoil(one,odd,times,r);
                t.parts.add(p);
            }
            JSONObject set=LiftPayload.set(t,id(0),BEGAN,r.nextInt(4)-1,null);
            assertTrue(set.toString().indexOf("NaN")<0 && set.toString().indexOf("-0,")<0);
            rules(set,BEGAN);
            assertTrue(set.toString().length()<400000);
        }
    }
    private static void spoil(Object o,double[] odd,long[] times,Random r) throws Exception {
        java.lang.reflect.Field[] all=o.getClass().getDeclaredFields();
        java.lang.reflect.Field f=all[r.nextInt(all.length)];
        f.setAccessible(true);
        if(f.getType()==double.class)f.setDouble(o,odd[r.nextInt(odd.length)]);
        else if(f.getType()==long.class)f.setLong(o,times[r.nextInt(times.length)]);
        else if(f.getType()==String.class)f.set(o,r.nextBoolean()?null:"Else");
    }

    @Test public void totals() throws Exception {
        Workout w=workout(1);
        List<JSONObject> infos=new ArrayList<>(),sets=new ArrayList<>();
        assertEquals("NoCompletedSets",LiftPayload.finish(BEGAN,BEGAN+9000,9000,null,infos,sets).getString("discardReason"));
        JSONArray recipe=w.detail.getJSONArray("sets");
        for(int i=0;i<3;i++) {
            LiftTurn t=turn(recipe.getJSONObject(i),-1,id(i));
            SetResult p=part(1,i==1?0:6,BEGAN+20000+i*60000,new Random(i));
            if(i==1){p.beginWallMs=BEGAN+80000;p.endWallMs=BEGAN+110000;p.activeMs=30000;}
            t.parts.add(p);
            infos.add(LiftPayload.info(w,0,t.recipe,id(i),t));sets.add(LiftPayload.set(t,id(i),BEGAN,-1,null));
        }
        JSONObject done=LiftPayload.finish(BEGAN,BEGAN+400000,300500,null,infos,sets);
        shape("completion",done);
        assertEquals("{3, 12, 3, 300, 38, 262}","{"+done.get("totalSets")+", "+done.get("totalReps")+", "+done.get("totalMovements")+", "
                +done.get("totalDuration")+", "+done.get("activeDuration")+", "+done.get("restDuration")+"}");     // a pause is not counted
        assertFalse(done.getBoolean("discarded"));assertFalse(done.has("discardReason"));
        for(long ran:new long[]{0,Long.MAX_VALUE}) {
            JSONObject o=LiftPayload.finish(BEGAN,BEGAN+150000,ran,"UserChoice",infos,sets);
            shape("completion",o);
            assertTrue(o.getInt("totalDuration")<=150 && o.getInt("totalDuration")>=38 && o.getInt("restDuration")>=0);
        }
        shape("completion",LiftPayload.finish(BEGAN,BEGAN-5000,0,"NoCompletedSets",infos,sets));     // the clock went back
    }

    @Test public void watchNumbers() throws Exception {
        assertNull(LiftPayload.calories(0));assertNull(LiftPayload.calories(Double.NaN));assertNull(LiftPayload.calories(5001));
        shape("calories",LiftPayload.calories(212.34567));
        JSONObject h=LiftPayload.heart(3,310,95,114);
        shape("heartRates",h);assertEquals(103,h.getInt("avgHeartRate"));
        shape("heartRateValues",new JSONArray().put(LiftPayload.beat(BEGAN+1,95)));
    }
}
