package app.homegym;

import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public class LoadSpecTest {
    private static void refused(int base,int ecc,int rom,int mode,int spotter) {
        try{new LoadSpec(base,ecc,rom,mode,spotter);}catch(IllegalArgumentException expected){return;}
        fail(base+" "+ecc+" "+rom+" "+mode+" "+spotter);
    }
    @Test public void limits() {
        new LoadSpec(50,0,0,0,0);new LoadSpec(1000,0,0,0,4);new LoadSpec(975,25,0,0,2);new LoadSpec(800,0,200,2,1);
        refused(45,0,0,0,0);refused(1005,0,0,0,0);refused(52,0,0,0,0);refused(0,0,0,0,0);refused(-50,0,0,0,0);
        refused(980,25,0,0,0);refused(100,-5,0,0,0);refused(100,3,0,0,0);refused(100,0,-5,0,0);refused(100,0,7,0,0);
        refused(100,0,0,2,0);refused(100,25,25,2,0);refused(100,0,25,5,0);refused(100,0,0,0,3);refused(100,0,0,0,5);
        assertEquals(1000,new LoadSpec(600,200,200,0,0).peak());
        assertTrue(LoadSpec.NEUTRAL.neutral());assertFalse(new LoadSpec(50,0,5,0,0).neutral());assertFalse(new LoadSpec(55,0,0,0,0).neutral());
    }
    @Test public void echoMayOnlyCutEccentric() throws Exception {
        LoadSpec s=new LoadSpec(540,135,0,0,LoadSpec.SPOTTER);
        JSONObject e=MotorFixtures.echo(s);
        assertEquals(13,e.getInt("ecc_weight_lbs"));
        assertTrue(s.echoed(e));
        assertTrue(s.echoed(MotorFixtures.echo(s).put("ecc_weight_lbs",13.5)));
        assertFalse(s.echoed(MotorFixtures.echo(s).put("ecc_weight_lbs",12)));
        assertFalse(s.echoed(MotorFixtures.echo(s).put("ecc_weight_lbs",14)));
        for(String key:new String[]{"base_weight_lbs","ecc_weight_lbs","rom_weight_lbs","rom_weight_mode","spotter_mode","control_mode"}) {
            JSONObject missing=MotorFixtures.echo(s),wrong=MotorFixtures.echo(s);
            missing.remove(key);wrong.put(key,77);
            assertFalse(key,s.echoed(missing));assertFalse(key,s.echoed(wrong));
        }
    }
    @Test public void equality() {
        LoadSpec s=new LoadSpec(300,0,75,3,1);
        assertEquals(s,new LoadSpec(300,0,75,3,1));assertEquals(s.hashCode(),new LoadSpec(300,0,75,3,1).hashCode());
        for(LoadSpec o:new LoadSpec[]{new LoadSpec(305,0,75,3,1),new LoadSpec(300,0,70,3,1),new LoadSpec(300,0,75,2,1),new LoadSpec(300,0,75,3,2),
                new LoadSpec(300,5,0,0,1)})assertNotEquals(s,o);
    }
}
