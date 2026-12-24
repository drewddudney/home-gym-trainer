package app.homegym;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import java.util.ArrayList;
import java.util.List;
import static org.junit.Assert.*;

public class CueRulesTest {
    @Test public void unchangedShelvesStillNeedTheSixHourCueCheck() {
        long last=12345,after=last+6*3600000L;
        assertTrue(CueBook.due(0,last));
        assertFalse(CueBook.due(last,after-1));
        assertTrue(CueBook.due(last,after));
    }

    private static final String MOVE="11111111-1111-1111-1111-111111111111",VOICE="aaaaaaaa-0000-0000-0000-00000000000";
    private static final LoadSpec TWENTY=new LoadSpec(200,0,0,0,0);

    private static JSONObject rule(String id,String when,int priority) throws Exception {return rule(id,when,priority,MOVE);}
    private static JSONObject rule(String id,String when,int priority,String move) throws Exception {
        return new JSONObject().put("id",id).put("expression",when).put("movementIds",new JSONArray().put(move)).put("formFeedbackVersion","v1")
                .put("category",new JSONObject().put("name","position").put("priority",priority))
                .put("texts",new JSONArray().put(new JSONObject().put("text","Words of "+id).put("audios",JSONObject.NULL)));
    }
    private static List<CueRules.Rule> rules(JSONObject... of) throws Exception {
        JSONArray a=new JSONArray();
        for(JSONObject o:of)a.put(o);
        return CueRules.read(a);
    }
    private static CueRules cues(int goal,int seconds,JSONObject... of) throws Exception {
        CueRules c=new CueRules(7,MOVE,rules(of),true,goal,seconds);
        c.begin(0);
        return c;
    }
    private static RepResult rep(int number,double low,double high) {
        RepResult r=new RepResult();
        r.number=number;r.beginMs=number*3000L;r.endMs=r.beginMs+2900;r.low=2;r.high=30;r.lowInRange=low;r.highInRange=high;
        r.leftArm=r.rightArm="ExtendedMoving";
        return r;
    }
    private static String ids(CueRules c) throws Exception {
        StringBuilder s=new StringBuilder();
        for(CueRules.Tip t:c.said())s.append(t.rule.id).append('@').append(t.rep).append(' ');
        return s.toString().trim();
    }
    private static boolean yes(String when) throws Exception {
        CueRules c=cues(0,0,rule("x","("+when+") && RepCountSinceSetResumed == 1",1));
        c.rep(rep(1,.25,-.5),0,0);
        return !c.said().isEmpty();
    }

    @Test public void readsConditions() throws Exception {
        assertTrue(yes("MinROM > 0.2 && MinROM < 0.3"));
        assertFalse(yes("MinROM > 0.25"));
        assertTrue(yes("MinROM >= 0.25 && MinROM <= .25"));
        assertTrue("minus binds to the name",yes("-MaxROM == 0.5"));
        assertTrue("and before or",yes("1 == 1 || 1 == 0 && 1 == 0"));
        assertFalse(yes("(1 == 1 || 1 == 0) && 1 == 0"));
        assertTrue("times before plus before comparing",yes("1 + 2 * 3 == 7 && 7 - 2 - 1 == 4"));
        assertTrue("a number alone is a yes unless it is 0",yes("LeftArmUsage"));
        assertFalse(yes("0"));
        assertTrue(yes("LeftArmUsage == 1 && RightArmUsage==1"));
        assertFalse("a number nobody knows says no, wherever it stands",yes("1 == 1 || PhaseRom > 0"));
        assertTrue("five decimals",yes("MinROM == 0.25000"));
    }
    @Test public void leavesOutWhatItCannotRead() throws Exception {
        JSONObject bare=rule("bare","RepCountSinceSetResumed == 1",1);
        bare.remove("texts");
        List<CueRules.Rule> all=rules(rule("half","(RepCountSinceSetResumed == 1",1),rule("odd","RepCountSinceSetResumed % 2",1),rule("empty","",1),bare,rule("good","RepCountSinceSetResumed == 1",1));
        assertEquals(1,all.size());
        assertEquals("good",all.get(0).id);
        assertEquals("",all.get(0).male+all.get(0).female);
    }
    @Test public void findsBothVoices() throws Exception {
        JSONObject o=rule("a","1",1);
        o.getJSONArray("texts").getJSONObject(0).put("audios",new JSONArray().put(new JSONObject().put("id",VOICE+"1").put("type","male").put("mediaUrl","http://elsewhere/x.mp3"))
                .put(new JSONObject().put("id",VOICE+"2").put("type","female")).put(new JSONObject().put("id","../../etc").put("type","female")));
        CueRules.Rule r=rules(o).get(0);
        assertEquals(VOICE+"1",r.male);
        assertEquals(VOICE+"2",r.female);
    }
    @Test public void aMovementWithoutCuesListensToNothing() throws Exception {
        CueRules c=new CueRules(1,"22222222-2222-2222-2222-222222222222",rules(rule("a","RepCountSinceSetResumed == 1",1)),true,8,0);
        assertNull(c.motion);
        c.begin(0);c.rep(rep(1,0,0),0,0);
        assertNull(c.due(5000,true,0));
        assertTrue(c.said().isEmpty());
    }

    @Test public void savesEverythingThatCameTrueOncePerRep() throws Exception {
        CueRules c=cues(8,0,rule("low","MinROM > 0.12",5),rule("high","MaxROM < -0.12",9));
        c.rep(rep(1,.2,0),0,1000);c.rep(rep(2,.2,-.2),3000,4000);c.rep(rep(3,.2,-.2),6000,7000);
        assertEquals("a number that did not change is not looked at again","low@1 high@2",ids(c));
        c.rep(rep(4,.3,0),9000,10000);
        assertEquals("low@1 high@2 low@4",ids(c));
        JSONObject o=c.said().get(1).json(1);
        assertEquals("the rep number is never above what was counted",1,o.getInt("repNumber"));
        assertEquals("MaxROM(-0.2) < -u 0.12 ",o.getString("expressionEvaluated"));
        assertEquals("MaxROM < -0.12",o.getString("expression"));
        assertEquals("Words of high",o.getString("feedback"));
        assertEquals("high",o.getString("triggerId"));
        assertEquals("v1",o.getString("version"));
        assertEquals("position",o.getString("category"));
        assertEquals("MovementFormFeedback",o.getString("sectionName"));
        assertEquals(9,o.getInt("priority"));
        assertFalse(o.getBoolean("shownInSetSummary"));
        assertEquals(LiftPayload.utc(4000),o.getString("triggeredAt"));
    }
    @Test public void theMostImportantOneIsShownAfterAMoment() throws Exception {
        CueRules c=cues(12,0,rule("a","RepCountSinceSetResumed >= 1 && MinROM > 0.1",5),rule("b","RepCountSinceSetResumed >= 1",9),rule("c","CompletedRepsSinceSetResumed >= 1",9));
        assertNull(c.due(0,false,0));
        c.rep(rep(1,.2,0),1000,1000);
        assertNull(c.due(1799,false,0));
        CueRules.Tip t=c.due(1800,false,0);
        assertEquals("of two alike the first","b",t.rule.id);
        c.seen(t);
        assertNull("asked once",c.due(1900,false,0));
        c.rep(rep(2,.2,0),4000,4000);
        t=c.due(4800,false,0);
        assertEquals("every cue once in a set","c",t.rule.id);
        c.seen(t);
        c.rep(rep(3,.2,0),7000,7000);
        t=c.due(7800,false,0);
        assertEquals("a",t.rule.id);
        c.seen(t);
        c.rep(rep(4,.2,0),9000,9000);
        assertNull(c.due(9800,false,0));
        int shown=0;
        for(CueRules.Tip x:c.said())if(x.json(4).getBoolean("shownInSetSummary"))shown++;
        assertEquals(3,shown);
        assertEquals(12,c.said().size());
    }
    @Test public void aSetGoesOnAfterWeightWasOff() throws Exception {
        CueRules c=cues(12,0,rule("a","RepCountSinceSetResumed == 1",5),rule("b","RepCountSinceSetResumed == 2",5));
        c.rep(rep(1,0,0),0,0);
        assertNotNull("the end does not wait",c.due(10,true,0));
        c.begin(1);
        c.rep(rep(2,0,0),20000,20000);
        assertEquals("the count of the stretch begins again, the rep number does not","a@1 a@2",ids(c));
        assertNull("that cue had its turn",c.due(21000,false,0));
        c.rep(rep(3,0,0),23000,23000);
        assertEquals("b",c.due(24000,false,0).rule.id);
    }
    @Test public void theGoalCountsFromTheNextNumbersOn() throws Exception {
        CueRules c=cues(2,0,rule("before","RepCountSinceSetResumed >= 1 && CompletedSetGoal == 0",5),rule("after","RepCountSinceSetResumed >= 1 && CompletedSetGoal",5));
        for(int i=1;i<=4;i++)c.rep(rep(i,0,0),i*3000,i*3000);
        assertEquals("nothing is known at the first rep","before@2 after@3 after@4",ids(c));
        c=cues(0,8,rule("after","RepCountSinceSetResumed >= 1 && CompletedSetGoal",5));
        for(int i=1;i<=5;i++)c.rep(rep(i,0,0),i*3000,i*3000);     // began at 3.0 s, rep 3 ends at 11.9 s
        assertEquals("after@4 after@5",ids(c));
    }
    @Test public void theLastRepsAreNotTalkedOver() throws Exception {
        for(int n=1;n<=6;n++) {
            CueRules c=cues(5,0,rule("a","RepCountSinceSetResumed == "+n,5));
            for(int i=1;i<=n;i++)c.rep(rep(i,0,0),0,0);
            assertEquals("rep "+n+" of 5",n<4,c.due(1000,false,0).aloud);
        }
        CueRules c=cues(0,30,rule("a","RepCountSinceSetResumed == 1",5),rule("b","RepCountSinceSetResumed == 2",5));
        c.rep(rep(1,0,0),0,0);
        assertTrue(c.due(1000,false,5001).aloud);
        c.rep(rep(2,0,0),2000,0);
        assertFalse(c.due(3000,false,5000).aloud);
    }
    @Test public void withoutCountingOneCueIsEnough() throws Exception {
        CueRules c=new CueRules(7,MOVE,rules(rule("a","PhaseRom > 0",5),rule("b","PhaseRom > 1",9)),false,0,30);
        c.begin(0);
        CueMotion m=c.motion;
        m.begin(100);m.point(1,0,1);m.point(3,1,2);m.phase(true,0);
        c.begin(0);c.moved(0,1000,1000);
        assertEquals("a@0 b@0",ids(c));
        assertEquals("b",c.due(1800,false,20000).rule.id);
        m.point(1,0,1);m.point(9,1,2);m.phase(false,0);
        c.moved(0,5000,5000);
        assertNull(c.due(6000,false,20000));
        assertEquals("a@0 b@0 a@0 b@0",ids(c));
        assertNotEquals(c.said().get(0).json(0).getString("id"),c.said().get(2).json(0).getString("id"));
    }

    // ---------------------------------------------------------------- with the rep counter

    /** Two cables that move alike but for `uneven` inches at the far end. */
    private static final class Lifter {
        final CueRules cues;final RepCounter counter;final boolean far;
        final List<Integer> reps=new ArrayList<>();
        long ms=1000;int taken;
        Lifter(CueRules cues,boolean startsLow) {
            this.cues=cues;far=!startsLow;
            counter=new RepCounter(new RepRules(startsLow,true,false,true,false,false,10).with(cues.motion),TWENTY,0);
        }
        void at(double at,double speed,double uneven) throws Exception {
            RepCounter.Step s=counter.sample(RepCounterTest.sample(ms,at,speed,at/2+uneven/2,false,at<=0,TWENTY,20,0),ms);
            if(s==RepCounter.Step.BEGAN)cues.begin(0);
            for(RepResult r:counter.take()){cues.rep(r,ms,ms);taken=r.number;reps.add(r.number);}
            cues.moved(counter.reps(),ms,ms);
            ms+=20;
        }
        void still(double at,int msLong) throws Exception {for(int i=0;i<msLong/20;i++)at(at,0,0);}
        void way(double from,double to,int msLong,double uneven) throws Exception {
            int n=msLong/20;
            for(int i=1;i<=n;i++) {
                double x=(1-Math.cos(Math.PI*i/n))/2;
                at(from+(to-from)*x,(to-from)*Math.PI/2*Math.sin(Math.PI*i/n)/(msLong/1000.0),uneven*(to>from?x:1-x));
            }
        }
        void rep(double uneven) throws Exception {
            way(far?40:4,far?4:40,1200,uneven);still(far?4:40,200);way(far?4:40,far?40:4,1200,uneven);still(far?40:4,200);
        }
    }
    @Test public void cablesThatRunApart() throws Exception {
        CueRules c=cues(10,0,rule("apart","RepCountSinceSetResumed >= 1 && AfterConcentric && LeftRightCableDiff > 4",5));
        Lifter l=new Lifter(c,true);
        l.still(4,600);
        l.rep(0);l.rep(0);l.rep(0);l.rep(6);l.rep(0);l.rep(0);
        assertEquals("[1, 2, 3, 4, 5]",l.reps+"");
        assertEquals("the way up of rep 4 comes before rep 4 is over","apart@4",ids(c));
        String why=c.said().get(0).json(5).getString("expressionEvaluated");
        assertTrue(why,why.startsWith("RepCountSinceSetResumed(3) >= 1 && AfterConcentric(1) && LeftRightCableDiff("));
        double most=Double.parseDouble(why.substring(why.indexOf("Diff(")+5,why.lastIndexOf(") >")));
        assertEquals(6,most,.1);
    }
    @Test public void whatAWayIsMadeOf() throws Exception {
        CueMotion m=new CueMotion(false);
        m.begin(0);
        m.point(2,1,1);m.point(6,2,4);m.point(10,3,7);
        m.phase(true,3);
        assertEquals(0,m.begun());
        assertNull("belongs after rep 3",m.next(2));
        java.util.Map<String,Object> v=m.next(3).values;
        assertEquals("{PhaseRom=8.0, PhaseMinPosition=2.0, PhaseLeftCableMin=1.0, PhaseLeftCableMax=3.0, PhaseLeftCableRom=2.0, PhaseLeftCableStd=1.0, "
                +"PhaseRightCableMin=1.0, PhaseRightCableMax=7.0, PhaseRightCableRom=6.0, PhaseRightCableStd=3.0, LeftRightCableDiff=4.0, AfterConcentric=1, AfterEccentric=0}",v+"");
        assertNull(m.next(3));
        m.point(1,1,0);m.phase(false,3);
        v=m.next(3).values;
        assertNull("one reading has no spread",v.get("PhaseLeftCableStd"));
        assertEquals(1,v.get("AfterEccentric"));
        m.phase(true,3);
        assertNull("no readings, no way",m.next(3));
    }
    @Test public void startPositionOfAMovementThatStartsFarOut() throws Exception {
        CueRules c=cues(10,0,rule("start","SetStartPosition > 30 && RepCountSinceSetResumed == 1",5),rule("fast","SlowSetStart && RepCountSinceSetResumed == 1",5));
        Lifter l=new Lifter(c,false);
        l.still(40,600);
        l.rep(0);l.rep(0);l.rep(0);
        assertEquals("start@1",ids(c));
        c=cues(10,0,rule("start","SetStartPosition > 30 && RepCountSinceSetResumed == 1",5),rule("fast","SlowSetStart && RepCountSinceSetResumed == 1",5));
        l=new Lifter(c,false);
        l.rep(0);l.rep(0);l.rep(0);
        assertEquals("start@1 fast@1",ids(c));
        c=cues(10,0,rule("start","SetStartPosition > 0 || 1",5));
        l=new Lifter(c,true);
        l.still(4,600);
        l.rep(0);l.rep(0);l.rep(0);
        assertEquals("only there","",ids(c));
    }
    @Test public void handsThatSinkWhileHolding() throws Exception {
        String hold="hold";
        for(int n=0;n<3;n++) {                         // steady, sinking slowly, moving up and down
            CueRules c=new CueRules(1,hold,rules(rule("sinks","HandsLoweringSlowly",5,hold)),false,0,60);
            RepCounter k=new RepCounter(new RepRules(true,true,false,false,false,false,0).with(c.motion),TWENTY,0);
            for(int i=0;i<2000;i++) {
                double at=n==0?40:n==1?40-Math.max(i-500,0)*.02:40+4*Math.sin(i/40.0),speed=n==0?0:n==1?i<500?0:-1:5*Math.cos(i/40.0);
                if(k.sample(RepCounterTest.sample(1000+i*20,at,speed,at/2,false,false,TWENTY,20,0),0)==RepCounter.Step.BEGAN)c.begin(0);
                c.moved(k.reps(),i*20,i*20);
            }
            assertEquals("case "+n,n==1?1:0,c.said().size());
        }
    }
    @Test public void aNewStretchForgetsTheMotionOfTheOld() throws Exception {
        CueRules c=cues(10,0,rule("a","PhaseRom > 0",5));
        c.motion.begin(500);c.motion.point(1,1,1);c.motion.point(5,1,1);c.motion.phase(true,0);
        c.motion.begin(9000);
        c.begin(0);                                    // main thread, late: the first stretch is over already
        c.moved(0,0,0);
        assertEquals("the first stretch","a@1",ids(c));
        c.begin(0);
        c.moved(0,0,0);
        assertEquals("a@1",ids(c));
    }
}
