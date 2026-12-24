package app.homegym;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public class MotorMessagesTest {
    private static int tenths(JSONObject b,String key) throws JSONException {return (int)Math.round(b.getDouble(key)*10);}

    private static LoadSpec spring(double pull) {
        for(int level=1;level<=10;level++)for(boolean both:new boolean[]{false,true})
            if(Math.abs(LoadSpec.spring(level,both).spring-pull*10000)<1e-6)return LoadSpec.spring(level,both);
        throw new AssertionError("no spring "+pull);
    }
    /** Byte for byte what the other version of the format writes. */
    @Test public void everyMessage() throws Exception {
        JSONArray all=TestData.read("messages.json").getJSONArray("messages");
        for(int i=0;i<all.length();i++) {
            JSONObject e=all.getJSONObject(i);
            String want=e.getString("json");
            JSONObject m=new JSONObject(want),b=m.getJSONObject("body");
            MotorMessages.Message got;
            switch(m.getInt("msgtype")) {
                case 19:got=MotorMessages.profile(b.getInt("control_mode")==26?spring(b.getDouble("pilates_spring_constant")):new LoadSpec(tenths(b,"base_weight_lbs"),tenths(b,"ecc_weight_lbs"),
                        tenths(b,"rom_weight_lbs"),b.getInt("rom_weight_mode"),b.getInt("spotter_mode")));break;
                case 4136:got=b.getBoolean("rack_en")?MotorMessages.RACK:MotorMessages.ENGAGE;break;
                case 18:got=MotorMessages.END_SET;break;
                case 20:
                    int start=b.getInt("mov_start_at_min_or_max");
                    got=MotorMessages.reps(start==0?RepRules.REST:new RepRules(start==-1,b.getBoolean("mov_dual_sided"),
                            b.getBoolean("mov_alternating"),true,b.getDouble("ext_min_speed_for_top_ips")==3,false,0));break;
                case 4138:got=b.getInt("feature_type")==6?MotorMessages.TIMED_OFF_DISABLED:MotorMessages.tilt(b.getInt("feature_en")==1);break;
                case 4139:got=MotorMessages.feature(b.getInt("feature_type"));break;
                case 4134:got=MotorMessages.info(b.getInt("component_type"));break;
                default:throw new AssertionError(e.getString("id"));
            }
            assertEquals(e.getString("id"),want,got.json);
            assertEquals(m.getInt("msgtype"),got.type);
        }
        assertTrue(all.length()>60);
    }
    @Test public void onlyKnownComponents() {
        for(int c:new int[]{-1,0,2,10})try{MotorMessages.info(c);fail();}catch(IllegalArgumentException expected){}
        assertTrue(MotorMessages.RACK.rack() && !MotorMessages.RACK.engage());
        assertTrue(MotorMessages.ENGAGE.engage() && !MotorMessages.ENGAGE.rack());
        assertTrue(MotorMessages.RACK.json.contains("\"rack_en\":true") && MotorMessages.ENGAGE.json.contains("\"rack_en\":false"));
    }
    /** Fields and order as the motor service takes them. */
    @Test public void linking() {
        String tail=",\"timestampMcbMs\":0,\"timestampServiceMs\":0}";
        assertEquals("{\"body\":{\"discover_bars\":true,\"discover_canoe_left\":false,\"discover_canoe_right\":false,\"discover_handles\":true,"
                +"\"link_on_discovery\":true},\"msgtype\":8194"+tail,MotorMessages.search(true,true,false,false).json);
        assertEquals("{\"body\":{\"discover_bars\":false,\"discover_canoe_left\":false,\"discover_canoe_right\":true,\"discover_handles\":false,"
                +"\"link_on_discovery\":true},\"msgtype\":8194"+tail,MotorMessages.search(false,false,false,true).json);
        assertEquals("{\"body\":{\"discover_bars\":false,\"discover_canoe_left\":false,\"discover_canoe_right\":false,\"discover_handles\":false,"
                +"\"link_on_discovery\":false},\"msgtype\":8194"+tail,MotorMessages.SEARCH_END.json);
        assertEquals("{\"body\":{\"accessory_id\":4711,\"action\":2,\"hw_rev\":3,\"part_num\":300},\"msgtype\":8197"+tail,MotorMessages.unlink(4711,300,3).json);
        assertTrue(MotorMessages.unlink(0xffffffffL,1100,2).json.contains("4294967295"));
        for(long[] x:new long[][]{{0,300,3},{-1,300,3},{1L<<32,300,3},{1,0,3},{1,65536,3},{1,300,-1}})
            try{MotorMessages.unlink(x[0],(int)x[1],(int)x[2]);fail();}catch(IllegalArgumentException expected){}
        for(MotorMessages.Message m:new MotorMessages.Message[]{MotorMessages.SEARCH_END,MotorMessages.search(true,true,false,false),MotorMessages.unlink(1,300,3)})
            assertFalse("not a question, so refused for the watch build",m.info() || m.rack() || m.engage() || m.spec!=null);
    }
}
