package app.homegym;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import static org.junit.Assert.*;

/** Calories without a watch: the time that counts, who it is for, and a watch that was there for a part only. */
public class BurnTest {
    private static final long T=1450844800000L,MIN=60000;
    private static final Burn.Body MAN=Burn.Body.of(180,71,"1990-06-15","MALE",T),WOMAN=Burn.Body.of(130,64,"1990-06-15","FEMALE",T);

    /** Sets of one minute, one every `every` minutes. */
    private static JSONObject workout(int sets,int every) throws Exception {
        JSONArray list=new JSONArray();
        for(int i=0;i<sets;i++)list.put(set(T+i*every*MIN,T+i*every*MIN+MIN));
        return new JSONObject().put("UTCTimestamp",LiftPayload.utc(T)).put("endTime",LiftPayload.utc(T+((sets-1)*every+1)*MIN))
                .put("calories",new JSONArray()).put("movementSets",new JSONArray().put(new JSONObject().put("sets",list)));
    }
    private static JSONObject set(long a,long b) throws Exception {
        return new JSONObject().put("beginTime",LiftPayload.utc(a)).put("endTime",LiftPayload.utc(b)).put("duration",(b-a)/1000);
    }
    private static JSONObject watch(JSONObject s,double kcal,long firstBeat) throws Exception {
        return s.put("calories",new JSONArray().put(LiftPayload.calories(kcal))).put("workoutHeartRate",new JSONObject().put("avgHeartRate",110)
                .put("workoutHeartRateValues",new JSONArray().put(new JSONObject().put("timestamp",LiftPayload.utc(firstBeat)).put("heartRate",100))));
    }

    @Test public void timeAndBodyDecide() throws Exception {
        Burn one=Burn.of(workout(20,2),MAN,true),two=Burn.of(workout(40,2),MAN,true),her=Burn.of(workout(20,2),WOMAN,true);
        assertTrue(one.estimated);assertEquals(-1,one.measured);
        assertEquals(39*3.6*MAN.rate*Math.pow(MAN.rate/1.03,.66),one.kcal,1);
        assertEquals(79/39.,two.kcal/(double)one.kcal,.02);
        assertTrue(her.kcal<one.kcal && her.kcal>one.kcal/2);
        assertTrue(one.words.startsWith("Estimated"));
    }
    @Test public void aTrainerLeftAloneBurnsNothing() throws Exception {
        JSONObject s=workout(20,2);
        long before=Burn.of(s,MAN,true).kcal;
        s.put("endTime",LiftPayload.utc(T+600*MIN));
        long after=Burn.of(s,MAN,true).kcal;
        assertEquals((5*3.6+15*3.1)*MAN.busy(1),after-before,2);
        s.put("endTime",LiftPayload.utc(T+6000*MIN));
        assertEquals(after,Burn.of(s,MAN,true).kcal);
    }
    @Test public void twoArmsOrSetsAtOnceCountOnce() throws Exception {
        JSONObject s=workout(20,2);
        long before=Burn.of(s,MAN,true).kcal;
        s.getJSONArray("movementSets").put(new JSONObject().put("sets",new JSONArray().put(set(T,T+MIN)).put(set(T+MIN/2,T+2*MIN))));
        assertEquals(before,Burn.of(s,MAN,true).kcal);
    }
    @Test public void theWatchWins() throws Exception {
        Burn b=Burn.of(watch(workout(20,2),312,T+20000),MAN,true);
        assertEquals(312,b.kcal);assertFalse(b.estimated);assertTrue(b.words.contains("measured by your watch"));
        // An old one from the home server: nobody here knows who measured it.
        Burn old=Burn.of(watch(workout(20,2),312,T+20*MIN),MAN,false);
        assertEquals(312,old.kcal);assertFalse(old.estimated);assertEquals("As saved in your history.",old.words);
    }
    @Test public void aWatchThatCameLate() throws Exception {
        long whole=Burn.of(workout(20,2),MAN,true).kcal;
        Burn half=Burn.of(watch(workout(20,2),whole/2.,T+20*MIN),MAN,true);
        assertTrue(half.estimated);assertEquals(whole/2.,half.measured,1);assertEquals(whole,half.kcal,whole*.04);
        assertTrue(half.words,half.words.startsWith("Your watch joined after 20 minutes and measured"));
        // Only the link was late: the watch had counted all along.
        Burn all=Burn.of(watch(workout(20,2),whole,T+20*MIN),MAN,true);
        assertFalse(all.estimated);assertEquals(whole,all.kcal);
        assertFalse(Burn.of(watch(workout(20,2),whole/2.,T+2*MIN),MAN,true).estimated);
    }
    @Test public void aWatchThatWentAway() throws Exception {
        JSONObject s=workout(20,2);
        long whole=Burn.of(s,MAN,true).kcal;
        s.put("watchPart",new JSONObject().put("kcal",100).put("until",LiftPayload.utc(T+10*MIN)));
        Burn b=Burn.of(s,MAN,true);
        assertTrue(b.estimated);assertEquals(100,b.measured);assertEquals(100+whole*29/39.,b.kcal,2);
        assertTrue(b.words,b.words.startsWith("Your watch measured 100 Cal and left after 10 minutes"));
    }
    @Test public void nothingIsMadeUp() throws Exception {
        assertNull(Burn.of(workout(20,2),null,true));
        assertNull(Burn.of(new JSONObject(),MAN,true));
        assertNull(Burn.of(workout(0,2),MAN,true));
        assertNull(Burn.Body.of(0,70,"","",T));assertNull(Burn.Body.of(170,0,"","",T));
        assertNotNull(Burn.Body.of(170,70,"","",T));assertNotNull(Burn.Body.of(170,70,null,null,T));
        JSONObject bad=workout(2,2);
        bad.getJSONArray("movementSets").put(new JSONObject()).put(new JSONObject().put("sets",new JSONArray().put(new JSONObject().put("beginTime","0001-01-01T00:00:00Z"))));
        assertNotNull(Burn.of(bad,MAN,true));
    }
}
