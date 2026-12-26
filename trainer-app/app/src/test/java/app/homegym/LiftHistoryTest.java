package app.homegym;

import static org.junit.Assert.*;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;

/** Our summary in the server's form. */
public class LiftHistoryTest {
    private static final long BEGAN=1451325600000L;

    static LiftHistory.Row row(Workout w,int recipe,int side,boolean bar,String name,SetResult part,String... prs) throws Exception {
        LiftTurn t=LiftPayloadTest.turn(w.detail.getJSONArray("sets").getJSONObject(recipe),side,LiftPayload.name("r"+recipe+"/"+side));
        t.name=name;t.rules=new RepRules(true,true,false,true,false,bar,8);
        JSONObject set=null;
        if(part!=null){t.parts.add(part);set=LiftPayload.set(t,t.rows[0],BEGAN,-1,Arrays.asList(prs));}
        return new LiftHistory.Row(LiftPayload.info(w,0,t.recipe,t.rows[0],t),LiftHistory.face(t),set);
    }
    static JSONObject summary(Workout w,List<LiftHistory.Row> rows,JSONObject kcal) throws Exception {
        List<JSONObject> infos=new ArrayList<>(),sets=new ArrayList<>();
        for(LiftHistory.Row r:rows)if(r.set!=null){infos.add(r.info);sets.add(r.set);}
        return LiftHistory.summary(w,0,LiftPayload.finish(BEGAN,BEGAN+600000,600000,null,infos,sets),rows,kcal,null);
    }

    @Test public void bothSidesAreOneSetAndRestIsHidden() throws Exception {
        Workout w=LiftPayloadTest.workout(2);
        Random r=new Random(5);
        List<LiftHistory.Row> rows=new ArrayList<>();
        rows.add(row(w,0,1,false,"Press",LiftPayloadTest.part(1,6,BEGAN+60000,r),"Power"));      // the second side was done first
        rows.add(row(w,0,0,false,"Press",LiftPayloadTest.part(1,8,BEGAN+20000,r),"Power","Strength"));
        SetResult rest=new SetResult();
        rest.spec=LoadSpec.NEUTRAL;rest.reps=Collections.emptyList();rest.beginWallMs=BEGAN+90000;rest.endWallMs=BEGAN+135000;rest.activeMs=45000;
        rows.add(row(w,1,-1,false,"Rest",rest));
        rows.add(row(w,2,-1,true,"Curl",null));
        JSONObject s=summary(w,rows,LiftPayload.calories(41.5));
        assertEquals(1,s.getJSONArray("movementSets").length());
        JSONObject m=s.getJSONArray("movementSets").getJSONObject(0),set=m.getJSONArray("sets").getJSONObject(0);
        assertEquals("Press",m.getString("movementName"));assertFalse(m.getBoolean("offMachine"));
        assertEquals(14,set.getInt("repCount"));assertEquals(16,set.getInt("repGoal"));
        assertEquals(30,set.getInt("weight"));assertEquals(14*60,set.getInt("volume"));assertEquals(14*60,s.getInt("totalVolume"));
        assertEquals(LiftHistory.round(14*700.33*LiftHistory.JOULE),s.getInt("totalWork"));
        assertEquals("[\"Power\",\"Strength\"]",new JSONArray(new java.util.TreeSet<>(Arrays.asList(set.getJSONArray("prs").getString(0),
                set.getJSONArray("prs").getString(1)))).toString());
        assertEquals(LiftPayload.name("r0/0"),set.getJSONArray("associatedSetActivityIds").getString(0));     // first side first
        assertEquals(14,s.getInt("totalReps"));
        // 8 of 8 and 6 of 8 reps, nothing of the 30 seconds; the rest does not count
        assertEquals((int)(100*(1+.75+0)/3),s.getInt("repGoalPercentage"));
        assertEquals(41.5,s.getJSONArray("calories").getJSONObject(0).getDouble("caloriesBurned"),0);
        assertEquals("two",s.getJSONArray("lifters").getJSONObject(1).getString("name"));
        assertTrue(s.isNull("workoutHeartRate"));
    }

    @Test public void theBarCountsTwiceOnlyForTheBestSingle() throws Exception {
        Workout w=LiftPayloadTest.workout(1);
        List<LiftHistory.Row> one=Collections.singletonList(row(w,0,-1,false,"Press",LiftPayloadTest.part(1,8,BEGAN+20000,new Random(1)))),
                bar=Collections.singletonList(row(w,0,-1,true,"Press",LiftPayloadTest.part(1,8,BEGAN+20000,new Random(1))));
        JSONObject a=summary(w,one,null).getJSONArray("movementSets").getJSONObject(0).getJSONArray("sets").getJSONObject(0),
                b=summary(w,bar,null).getJSONArray("movementSets").getJSONObject(0).getJSONArray("sets").getJSONObject(0);
        assertEquals(a.getInt("weight"),b.getInt("weight"));
        assertEquals("the number on the dial",60,b.getInt("barWeight"));assertFalse(a.has("barWeight"));
        a.put("chainsWeight",7.5);b.put("chainsWeight",7.5);
        assertTrue(LiftSummary.chips(a).toString(),LiftSummary.chips(a).contains("CHAINS +8"));assertTrue(LiftSummary.chips(b).contains("CHAINS +15"));
        assertEquals("60 lbs",LiftSummary.cell(new JSONObject(),b));assertEquals("30 lbs",LiftSummary.cell(new JSONObject(),a));
        SetResult half=LiftPayloadTest.part(1,8,BEGAN+20000,new Random(1));
        for(RepResult x:half.reps)x.base=39.5;
        JSONObject odd=summary(w,Collections.singletonList(row(w,0,-1,true,"Press",half)),null).getJSONArray("movementSets").getJSONObject(0).getJSONArray("sets").getJSONObject(0);
        assertEquals("the server says 40 per arm",40,odd.getInt("weight"));assertEquals("79 lbs",LiftSummary.cell(new JSONObject(),odd));
        assertEquals(30/(Math.exp(-7*.048609)*.7+.3),a.getInt("oneRepMax"),.5);
        assertEquals(2*30/(Math.exp(-7*.048609)*.7+.3),b.getInt("oneRepMax"),.5);
    }

    /** Four reps with 30 lb and six with 45: neither ten with 45 nor a best single of ten with 45. */
    @Test public void aWeightChangedWithinTheSet() throws Exception {
        Workout w=LiftPayloadTest.workout(1);
        for(boolean bar:new boolean[]{false,true})for(boolean up:new boolean[]{true,false}) {
            SetResult part=LiftPayloadTest.part(1,10,BEGAN+20000,new Random(1));
            for(int i=0;i<10;i++)part.reps.get(i).base=(up?i<4:i>5)?30:45;
            JSONObject o=summary(w,Collections.singletonList(row(w,0,-1,bar,"Press",part)),null).getJSONArray("movementSets").getJSONObject(0).getJSONArray("sets").getJSONObject(0);
            int arms=bar?2:1;
            assertEquals(arms*45/RepCounter.curve(6),o.getInt("oneRepMax"),.5);
            assertEquals("the last weight",up?45:30,o.getInt("weight"));
            assertEquals(bar?"60–90 lbs":"30–45 lbs",LiftSummary.cell(new JSONObject(),o));
            assertEquals("the page",LiftHistory.round(Records.single(part.reps,new RepRules(true,true,false,true,false,false,10)))*1.,o.getInt("oneRepMax")/(double)arms,.6);
        }
        JSONObject same=summary(w,Collections.singletonList(row(w,0,-1,false,"Press",LiftPayloadTest.part(1,10,BEGAN+20000,new Random(1)))),null)
                .getJSONArray("movementSets").getJSONObject(0).getJSONArray("sets").getJSONObject(0);
        assertFalse(same.has("weightRange"));
    }

    /** Rows of the server: the cloud's say the whole bar, the home server's pounds per arm. Both get the number that was on the dial. */
    @Test public void rowsOfTheServerSayTheWholeBar() throws Exception {
        for(int half=10;half<=200;half++)for(int n=1;n<=20;n++)for(double more:new double[]{0,.25})for(boolean alternating:new boolean[]{false,true})for(boolean cloud:new boolean[]{false,true}) {
            if(alternating && n==1)continue;               // half a repetition per side: two weights have the same best single
            double base=half/2.,ecc=Math.rint(base*more),chains=Math.rint(base*more*2)/2;
            double one=(base+Math.max(n-1,0)*.25/n*ecc+Math.max(n-2,0)*.35/n*chains)/RepCounter.curve(alternating?n/2.:n);
            JSONObject s=new JSONObject().put("repCount",n).put("oneRepMax",LiftHistory.round(2*one)).put("weight",LiftHistory.round(cloud?2*base:base))
                    .put("eccWeight",cloud?2*ecc:ecc).put("chainsWeight",cloud?2*chains:chains);
            JSONObject o=new JSONObject().put("movementSets",new JSONArray().put(new JSONObject().put("movementId","b").put("sets",new JSONArray().put(s))));
            LiftHistory.bars(o,Collections.singletonMap("other",false));
            assertFalse(s.has("barWeight"));
            LiftHistory.bars(o,Collections.singletonMap("b",alternating));
            String what=half+" lb x "+n+" +"+more+(cloud?" cloud":" home")+(alternating?" alternating":"");
            assertEquals(what,half,s.getInt("barWeight"));
            assertEquals(what,half+" lbs",LiftSummary.cell(new JSONObject(),s));
            assertEquals(what+": a starting weight is for one arm",LiftHistory.round(half/2.),PiHistory.perArm(s,true));
            if(ecc>0)assertTrue(what+LiftSummary.chips(s),LiftSummary.chips(s).contains("ECCENTRIC +"+Math.round(2*ecc)));
        }
        JSONObject none=new JSONObject().put("weight",40).put("repCount",0).put("oneRepMax",0);
        LiftHistory.bars(new JSONObject().put("movementSets",new JSONArray().put(new JSONObject().put("movementId","b").put("sets",new JSONArray().put(none)))),Collections.singletonMap("b",false));
        assertFalse(none.has("barWeight"));
        assertEquals("never twice as much",20,PiHistory.perArm(none,true));assertEquals(40,PiHistory.perArm(none,false));
    }
    @Test public void theHistoryRowHasTheSameNumbers() throws Exception {
        Workout w=LiftPayloadTest.workout(1);
        JSONObject s=summary(w,Arrays.asList(row(w,0,0,false,"Press",LiftPayloadTest.part(1,8,BEGAN+20000,new Random(1))),
                row(w,0,1,false,"Press",LiftPayloadTest.part(1,7,BEGAN+80000,new Random(1)))),LiftPayload.calories(12));
        Model.Record r=PiHistory.row(w.uids[0],"one",new JSONObject(s.toString()));
        assertEquals(s.getInt("totalVolume"),r.volume(0));assertEquals(s.getInt("totalWork"),r.work);assertEquals(12,r.calories);
        assertEquals("pi:"+w.uids[0]+":"+w.activityIds[0],r.id);assertEquals(w.activityIds[0],LiftHistory.activity(r));
        assertEquals(BEGAN,r.startedMs);assertEquals(1,r.entries.size());assertEquals(15,r.entries.get(0).reps);
        assertFalse(PiHistory.needsDetail(r));
        try {PiHistory.row("somebody-else","one",s);fail();}catch(java.io.IOException other){/* never another person's */}
    }

    @Test public void heartCurveStaysSmall() throws Exception {
        List<long[]> beats=new ArrayList<>();
        for(int i=0;i<4000;i++)beats.add(new long[]{BEGAN+i*1000L,100+i%40});
        JSONObject h=LiftHistory.heart(LiftPayload.heart(4000,4000*119L,100,139),beats,"a");
        assertEquals(119,h.getInt("avgHeartRate"));
        assertTrue(h.getJSONArray("workoutHeartRateValues").length()<=360 && h.getJSONArray("workoutHeartRateValues").length()>300);
        assertNull(LiftHistory.heart(null,beats,"a"));
    }

    @Test public void cuesFitTheServersForm() throws Exception {
        String row=LiftPayload.name("x");
        JSONObject c=LiftPayload.cue(new JSONObject().put("feedback"," Slow down. ").put("triggerId","t").put("repNumber",4).put("extra",1),row,
                LiftPayloadTest.PRESS,"u",0,BEGAN);
        LiftPayloadTest.shape("cue",c);
        assertEquals("Slow down.",c.getString("feedback"));assertFalse(c.has("extra"));
        assertEquals(c.toString(),LiftPayload.cue(new JSONObject().put("feedback","Slow down.").put("triggerId","t").put("repNumber",4),row,
                LiftPayloadTest.PRESS,"u",3,BEGAN).toString());                  // the same cue twice is one cue
        assertNull(LiftPayload.cue(new JSONObject().put("feedback"," "),row,LiftPayloadTest.PRESS,"u",0,BEGAN));
    }

    // ---- muscles

    private static Muscles muscles() throws Exception {
        InputStream packed=LiftHistoryTest.class.getResourceAsStream("/assets/muscles.json");      // tools/ut.sh; Gradle runs in the module's folder
        try(InputStream in=packed!=null?packed:new java.io.FileInputStream("src/main/assets/muscles.json")){return new Muscles(in);}
    }
    @Test public void repsMakeTheMuscleMap() throws Exception {
        Muscles m=muscles();
        String curl="45b9b775-a1ad-53a9-b492-0402d8c3b5cc";                      // biceps 1.5, forearms .4 per rep
        JSONObject sets=new JSONObject().put("movementId",curl).put("offMachine",false)
                .put("sets",new JSONArray().put(new JSONObject().put("repCount",20)).put(new JSONObject().put("repCount",10)));
        JSONObject s=new JSONObject().put("movementSets",new JSONArray().put(sets));
        int[] worked=m.worked(s);
        List<String> names=Arrays.asList(Muscles.GROUPS);
        assertEquals(45,worked[names.indexOf("Biceps")]);assertEquals(12,worked[names.indexOf("Forearms")]);assertEquals(0,worked[names.indexOf("Chest")]);
        sets.put("offMachine",true);
        assertFalse(Muscles.any(m.worked(s)));
        // A movement the app was built without is not in the table: its row names the muscles.
        sets.put("offMachine",false).put("movementId","elsewhere");
        assertFalse(Muscles.any(m.worked(s)));
        m.learn(Collections.singletonMap("elsewhere",new JSONObject().put("muscleGroups",new JSONArray().put("Chest").put("Triceps").put("Moon"))));
        worked=m.worked(s);
        assertEquals(45,worked[names.indexOf("Chest")]);assertEquals(27,worked[names.indexOf("Triceps")]);assertEquals(0,worked[names.indexOf("Biceps")]);
    }
    @Test public void readinessComesBackInFourDays() throws Exception {
        double[] load=new double[12];
        load[0]=50;load[4]=200;load[8]=100;
        List<Muscles.Past> past=Collections.singletonList(new Muscles.Past(BEGAN,load));
        int[] now=Muscles.ready(past,BEGAN),later=Muscles.ready(past,BEGAN+Muscles.WINDOW_MS/2),gone=Muscles.ready(past,BEGAN+Muscles.WINDOW_MS);
        assertEquals(50,now[0]);assertEquals(0,now[4]);assertEquals(0,now[8]);assertEquals("not used",100,now[1]);
        assertEquals(75,later[0]);assertEquals("200 points are not worse than 100",50,later[4]);
        for(int g=0;g<12;g++)assertEquals(100,gone[g]);
    }
    @Test public void anOpenListHearsThatAWorkoutWasSent() {
        LiftHistory.Done d=new LiftHistory.Done();
        d.activityId="sent-later";d.status=LiftStore.Status.SAVED_HERE;
        LiftHistory.now("sent-later",LiftStore.Status.SENT);                  // not known yet: nothing to tell
        assertEquals(LiftStore.Status.SAVED_HERE,d.status);
        LiftHistory.learn(d);
        LiftHistory.now("sent-later",LiftStore.Status.SENT);
        assertEquals(LiftStore.Status.SENT,LiftHistory.known("sent-later").status);
    }
}
