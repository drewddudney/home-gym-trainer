package app.homegym;

import app.homegym.Model.Plan;
import app.homegym.Model.Move;
import android.content.SharedPreferences;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import org.junit.Test;
import org.json.JSONObject;
import org.json.JSONArray;
import static org.junit.Assert.*;

public class WeightMemoryTest {
    private final Move cable=new Move("Press",1,10,0,"press","",0,15,100,false,true);
    private final Move hold=new Move("Hold",1,0,0,"hold","",30,0);
    private final Plan plan=new Plan("Partner","routine","",60,"","custom",String.format("%064d",1),cable,hold);
    private Household.Member member(String uid,String profile,String name){
        return new Household.Member(profile,uid,name,0,new JSONObject(),Collections.singletonList(plan),Collections.emptyList());
    }
    @Test public void aMatchingNameOrPickerPositionIsNeverEnough(){
        String a=WeightMemory.key(member("a","first","Same"),plan);
        assertFalse(a.isEmpty());
        assertNotEquals(a,WeightMemory.key(member("b","first","Same"),plan));
        assertNotEquals(a,WeightMemory.key(member("a","second","Same"),plan));
        assertEquals(a,WeightMemory.key(member("a","first","Renamed"),plan));
        assertEquals("",WeightMemory.key(null,plan));
    }
    @Test public void changedRecipeOrWrongLoadShapeCannotBeApplied(){
        double[] weights={27.5,0};
        String encoded=WeightMemory.encode(plan,weights);
        assertArrayEquals(weights,WeightMemory.decode(plan,encoded),0);
        Plan changed=new Plan("Partner","routine","",60,"","custom",String.format("%064d",2),cable,hold);
        assertNull(WeightMemory.decode(changed,encoded));
        assertNull(WeightMemory.decode(plan,encoded+",0"));
        assertNull(WeightMemory.decode(plan,encoded.replace(",27500,",",2000000,")));
        assertNull(WeightMemory.decode(plan,plan.recipeDigest+",27500,4000"));
        assertEquals("",WeightMemory.encode(plan,new double[]{27,4}));
        assertEquals("",WeightMemory.encode(plan,new double[]{0,0}));
        assertEquals("",WeightMemory.encode(plan,new double[]{Session.NEEDS_WEIGHT,0}));
        assertEquals("",WeightMemory.encode(plan,new double[]{Double.POSITIVE_INFINITY,0}));
    }
    /** Kept by an earlier version as whole pounds: still shown, and replaced by the next answer. */
    @Test public void olderWholePoundsStillOpen() {
        Map<String,String> kept=new HashMap<>();
        SharedPreferences prefs=memory(kept);
        Household.Member ann=member("a","first","Ann");
        String now=WeightMemory.key(ann,plan),before=now.replace("weights.2.","weights.1.");
        kept.put(before,plan.recipeDigest+",27,0");
        assertArrayEquals(new double[]{27,0},WeightMemory.read(prefs,ann,plan),0);
        kept.put(before,plan.recipeDigest+",27.5,0");
        assertNull(WeightMemory.read(prefs,ann,plan));
        kept.put(before,plan.recipeDigest+",27,0");
        WeightMemory.store(prefs,ann,plan,new double[]{Session.NEEDS_WEIGHT,0});
        assertEquals("nothing known never replaces something",1,kept.size());
        WeightMemory.store(prefs,ann,plan,new double[]{39.5,0});
        assertEquals("[39.5, 0.0]",Arrays.toString(WeightMemory.read(prefs,ann,plan)));
        assertEquals(java.util.Collections.singleton(now),kept.keySet());
    }
    private static SharedPreferences memory(Map<String,String> kept) {
        Object[] edit={null};
        edit[0]=Proxy.newProxyInstance(WeightMemoryTest.class.getClassLoader(),new Class<?>[]{SharedPreferences.Editor.class},(p,m,a)->{
            if("putString".equals(m.getName()))kept.put((String)a[0],(String)a[1]);
            if("remove".equals(m.getName()))kept.remove(a[0]);
            return "apply".equals(m.getName())?null:p;
        });
        return (SharedPreferences)Proxy.newProxyInstance(WeightMemoryTest.class.getClassLoader(),new Class<?>[]{SharedPreferences.class},
                (p,m,a)->"edit".equals(m.getName())?edit[0]:kept.getOrDefault(a[0],(String)a[1]));
    }
    @Test public void applyRecoveryCapOnceAndNeverToUnweightedRows(){
        assertEquals(22,WeightMemory.recovery(cable,27));
        assertEquals(10,WeightMemory.recovery(cable,12));
        assertEquals(9,WeightMemory.recovery(new Move("Warm up",1,10,0,"press","",0,15,60),9));
        assertEquals(0,WeightMemory.recovery(hold,0));
    }
    @Test public void aCreatedProfileNeedsExactlyOneMatchingDirectoryEntry() throws Exception {
        JSONObject member=new JSONObject().put("id","expected").put("displayName","Guest");
        JSONArray entries=new JSONArray().put(member);
        JSONObject response=new JSONObject().put("profiles",entries);
        PiClient.verifyCreatedProfile(response,"expected","Guest");
        assertThrows(Exception.class,()->PiClient.verifyCreatedProfile(response,"other","Guest"));
        assertThrows(Exception.class,()->PiClient.verifyCreatedProfile(response,"expected","Other"));
        entries.put(new JSONObject().put("id","other").put("displayName","guest"));
        assertThrows(Exception.class,()->PiClient.verifyCreatedProfile(response,"expected","Guest"));
    }
}
