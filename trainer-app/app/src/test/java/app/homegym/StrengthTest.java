package app.homegym;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.*;

/** The strength answer of the home server, read for the pages. */
public class StrengthTest {
    private static final long T=1450844800000L;
    private static JSONObject point(double day,int all,boolean estimated,String activity) throws JSONException {
        return new JSONObject().put("activityTime",LiftPayload.utc(T+(long)(day*Strength.DAY))).put("workoutActivityId",activity).put("estimated",estimated)
                .put("overall",all).put("upper",all+10).put("lower",all-10).put("core",all);
    }
    private static JSONObject answer(JSONObject... points) throws JSONException {
        JSONArray h=new JSONArray();
        for(JSONObject p:points)h.put(p);
        JSONObject now=points.length==0?null:new JSONObject(points[points.length-1].toString()).put("muscles",new JSONObject().put("Chest",700).put("Abs",400));
        return new JSONObject().put("version",1).put("anchored",true).put("missing",new JSONArray()).put("current",now==null?JSONObject.NULL:now).put("history",h);
    }

    @Test public void whatItSays() throws Exception {
        Strength s=new Strength(answer(point(0,500,false,"a"),point(10,520,false,"b"),point(45,530,true,"c")),T);
        assertEquals(530,s.now.score[Strength.WHOLE]);assertEquals(540,s.now.score[Strength.UPPER]);assertEquals(520,s.now.score[Strength.LOWER]);
        assertTrue(s.now.estimated);assertEquals(700,(int)s.muscles.get("Chest"));
        assertEquals(10,s.change(Strength.WHOLE,30));assertEquals(30,s.change(Strength.WHOLE,40));assertEquals(0,s.change(Strength.WHOLE,90));
        assertEquals(520,s.of("c")[0].score[0]);assertEquals(530,s.of("c")[1].score[0]);
        assertNull(s.of("a")[0]);assertNull(s.of("nobody"));
    }
    @Test public void theCurveStartsAtTheEdgeWithOnePointADay() throws Exception {
        Strength s=new Strength(answer(point(0,500,true,"a"),point(5,505,true,"b"),point(20,510,true,"c"),point(20.01,512,true,"d"),point(27,520,true,"e")),T);
        List<Strength.Point> l=s.since(T+10*Strength.DAY);
        assertEquals(3,l.size());assertEquals("b",l.get(0).activity);assertEquals("d",l.get(1).activity);assertEquals("e",l.get(2).activity);
        assertEquals(4,s.since(0).size());
    }
    @Test public void theFirstWeekIsLeftOutOfALongCurve() throws Exception {
        Strength s=new Strength(answer(point(0,500,true,"a"),point(1,900,true,"b"),point(8,510,true,"c"),point(40,520,true,"d")),T);
        assertEquals(2,s.since(0).size());assertEquals("c",s.since(0).get(0).activity);
        assertEquals(900,s.of("b")[1].score[0]);                // after that workout it still says what the server said
        s=new Strength(answer(point(0,500,false,"a"),point(1,505,true,"b"),point(40,520,true,"c")),T);
        assertEquals(2,s.since(0).size());assertEquals("a",s.since(0).get(0).activity);      // one the server did not work out itself stays
    }
    @Test public void nobodyLiftedYet() throws Exception {
        JSONObject o=answer();
        o.put("missing",new JSONArray().put("lower").put("core"));
        Strength s=new Strength(o,T);
        assertNull(s.now);assertEquals(2,s.missing.size());assertEquals(0,s.change(0,30));assertNull(s.of("a"));assertTrue(s.since(0).isEmpty());
    }
    @Test public void aStrangeAnswerIsRefused() throws Exception {
        for(int i=0;i<4;i++) {
            JSONObject o=answer(point(0,500,true,"a"));
            if(i==0)o.put("version",2);
            if(i==1)o.getJSONArray("history").getJSONObject(0).put("upper",-1);
            if(i==2)o.remove("history");
            if(i==3)o.getJSONObject("current").remove("muscles");
            try {new Strength(o,T);fail("case "+i);}catch(JSONException right){/* the page keeps the last good answer */}
        }
    }
    @Test public void linesAtRoundNumbers() {
        assertEquals(5,StrengthPage.step(0));assertEquals(5,StrengthPage.step(24));assertEquals(10,StrengthPage.step(25));assertEquals(100,StrengthPage.step(440));
        assertEquals(500,StrengthPage.step(2400));
    }
}
