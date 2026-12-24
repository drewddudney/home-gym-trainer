package app.homegym;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public class MotorSampleTest {
    private static final String[] REQUIRED={"base_weight_applied_lbs","total_weight_applied_lbs","motor_tension_lbs","position_motor_in",
            "position_cable_left_in","position_cable_right_in","speed_motor_ips","is_racked","is_grounded","control_mode"};
    private static JSONObject event() throws Exception {
        return new JSONObject().put("msgtype",4132).put("timestamp-mcb",5000).put("body",MotorFixtures.body(LoadSpec.NEUTRAL,true,.02));
    }
    @Test public void rackedReadings() throws Exception {
        JSONObject all=TestData.read("readings.json");
        assertTrue(MotorSample.parse(all.getJSONObject("event"),7).racked);
        JSONArray racked=all.getJSONArray("racked");
        assertEquals(16,racked.length());
        for(int i=0;i<racked.length();i++) {
            MotorSample s=MotorSample.parse(new JSONObject().put("timestamp-mcb",i*20).put("body",racked.getJSONObject(i)),7);
            assertTrue(s.racked);assertEquals(5,s.total,0);
        }
    }
    @Test public void bothTimestampNames() throws Exception {
        assertEquals(5000,MotorSample.parse(event(),9).boardMs);
        JSONObject old=event();old.remove("timestamp-mcb");old.put("timestampMcbMs",123);
        assertEquals(123,MotorSample.parse(old,9).boardMs);
        old.remove("timestampMcbMs");
        try{MotorSample.parse(old,9);fail();}catch(JSONException expected){}
    }
    @Test public void missingOrBrokenFieldsAreRefused() throws Exception {
        for(String key:REQUIRED) {
            JSONObject e=event();e.getJSONObject("body").remove(key);
            try{MotorSample.parse(e,9);fail(key);}catch(JSONException expected){}
            e=event();e.getJSONObject("body").put(key,"NaN");
            try{MotorSample.parse(e,9);fail(key);}catch(JSONException expected){}
        }
        assertTrue(MotorSample.parse(event(),9).linked);
    }
}
