package app.homegym;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import java.lang.reflect.Method;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import static org.junit.Assert.*;

/** Coaching cues in a running workout, on the session's own test stand. */
public class CueDeskTest {
    @Before @After public void clean(){Records.forget();}

    private static final class Stand {
        final LiftSessionTest.Rig r;
        final List<String> shown=new ArrayList<>(),saved=new ArrayList<>(),order=new ArrayList<>();
        final List<CueRules.Rule> rules=new ArrayList<>();
        /** One movement for all sets: {id, condition, priority}. */
        Stand(int people,JSONObject[] rows,String[]... cues) throws Exception {
            List<LiftTurn> turns=LiftPlanTest.plan(people,rows);
            r=new LiftSessionTest.Rig(LiftPlanTest.who(people,LiftPlanTest.detail(rows)),turns);
            JSONArray all=new JSONArray();
            for(String[] c:cues) {
                all.put(new JSONObject().put("id",c[0]).put("expression",c[1]).put("movementIds",new JSONArray().put(turns.get(0).movementId))
                        .put("category",new JSONObject().put("name","tempo").put("priority",Integer.parseInt(c[2]))).put("texts",new JSONArray().put(new JSONObject().put("text","Say "+c[0]))));
            }
            rules.addAll(CueRules.read(all));
            Object both=Proxy.newProxyInstance(getClass().getClassLoader(),new Class<?>[]{LiftHost.class,LiftJournal.class},(p,m,a)->{
                if(m.getName().equals("tips"))return rules;
                if(m.getName().equals("tip")){shown.add(((CueRules.Tip)a[0]).rule.id+" for "+((LiftTurn)a[1]).lifter);return null;}
                if(m.getName().equals("cue") && a[1] instanceof JSONObject) {
                    JSONObject o=(JSONObject)a[1];
                    order.add("cue");
                    saved.add(((LiftTurn)a[0]).id+":"+o.getString("triggerId")+"@"+o.getInt("repNumber")+(o.getBoolean("shownInSetSummary")?"!":""));
                    return null;
                }
                if(m.getName().equals("set"))order.add("set");
                try {return find(m).invoke(r,a);}catch(InvocationTargetException e){throw e.getCause();}
            });
            r.s=new LiftSession(r.w,turns,r.m,(LiftJournal)both,(LiftHost)both);
            r.start();
        }
        private static Method find(Method m) throws Exception {
            Method own=LiftSessionTest.Rig.class.getMethod(m.getName(),m.getParameterTypes());
            own.setAccessible(true);
            return own;
        }
    }
    private static JSONObject[] sets(int reps) throws Exception {
        return new JSONObject[]{LiftPlanTest.row("a","press",reps,0),LiftPlanTest.row("b","press",reps,0),LiftPlanTest.row("c","bar",reps,0)};
    }

    @Test public void fiveSecondsOnTheScreenAndSavedWithTheSet() throws Exception {
        Stand t=new Stand(1,sets(8),new String[]{"two","RepCountSinceSetResumed == 2","5"},new String[]{"four","RepCountSinceSetResumed == 4","5"},new String[]{"less","RepCountSinceSetResumed == 4","1"});
        t.r.lift(2,false);
        assertEquals("",t.r.v.tip);
        t.r.run(700);assertEquals("",t.r.v.tip);
        t.r.run(100);assertEquals("Say two",t.r.v.tip);
        t.r.m.rep();
        t.r.run(4900);assertEquals("Say two",t.r.v.tip);
        t.r.run(100);assertEquals("",t.r.v.tip);
        t.r.m.rep();t.r.run(1000);assertEquals("Say four",t.r.v.tip);
        for(int i=0;i<4;i++){t.r.m.rep();t.r.run(500);}
        t.r.off();
        assertEquals("the set is over","GAP b:0",t.r.at());assertEquals("",t.r.v.tip);
        assertEquals("[two for 0, four for 0]",t.shown+"");
        assertEquals("[1:two@2!, 1:four@4!, 1:less@4]",t.saved+"");
        assertEquals("the set leaves with its cues","[cue, cue, cue, set]",t.order+"");
        assertEquals(1,t.r.v.tipsOf);assertEquals(2,t.r.v.tips.size());
        assertEquals("nothing but the usual settings reached the motor","[load 2 50]",t.r.motor());
    }
    @Test public void aCueWaitsThroughWeightOffInTheMiddleOfASet() throws Exception {
        Stand t=new Stand(1,sets(8),new String[]{"one","RepCountSinceSetResumed == 1","5"});
        t.r.lift(1,true);
        assertEquals("SHORT a:0",t.r.at());assertEquals("decided at once","Say one",t.r.v.tip);
        t.r.m.weightOn();t.r.run(200);assertEquals("a new start clears it","",t.r.v.tip);
        t.r.m.rep();t.r.run(1000);
        assertEquals("once in a set","",t.r.v.tip);
        t.r.off();t.r.act(LiftIntent.Kind.NEXT);
        assertEquals("[one for 0]",t.shown+"");
        assertEquals("[1:one@1!, 1:one@2]",t.saved+"");
        assertEquals("READY b:0",t.r.at().replace("GAP","READY"));
    }
    @Test public void everybodyGetsTheirOwn() throws Exception {
        Stand t=new Stand(2,sets(3),new String[]{"one","RepCountSinceSetResumed == 1","5"});
        int first=t.r.v.lifter;
        t.r.lift(3,false);t.r.run(300);t.r.off();
        assertEquals("HANDOVER",t.r.v.stage.name());assertEquals("",t.r.v.tip);
        t.r.run(6000);
        assertEquals(1-first,t.r.v.lifter);assertEquals("",t.r.v.tip);
        t.r.lift(1,false);t.r.run(900);
        assertEquals("Say one",t.r.v.tip);
        assertEquals("[one for "+first+", one for "+(1-first)+"]",t.shown+"");
    }
    @Test public void goingBackKeepsTheCuesOfTheTryThatCounts() throws Exception {
        Stand t=new Stand(1,sets(8),new String[]{"one","RepCountSinceSetResumed == 1","5"});
        t.r.lift(2,true);assertEquals("SHORT a:0",t.r.at());
        t.r.act(LiftIntent.Kind.BACK);t.r.run(300);
        t.r.act(LiftIntent.Kind.NEXT);t.r.run(300);
        assertEquals("a+2 b?0 c?0",t.r.rows());
        assertEquals("[1:one@1!]",t.saved+"");
    }
    @Test public void withoutCuesNothingListens() throws Exception {
        Stand t=new Stand(1,sets(5));
        t.r.set(5);
        assertTrue(t.shown.isEmpty() && t.saved.isEmpty());
        assertEquals("",t.r.v.tip);
    }
}
