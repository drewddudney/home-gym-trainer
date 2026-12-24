package app.homegym;

import java.io.IOException;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public class AccountDataTest {
    @Test public void ownerCheckedBeforePersonalFieldsAndDurationsAreSeconds() throws Exception {
        AccountData data=new AccountData();
        JSONObject profile=new JSONObject().put("id","one").put("firstName","Sample")
                .put("email",JSONObject.NULL).put("heightInches",76).put("weightPounds",0)
                .put("gender","NON-BINARY").put("dateOfBirth","1995-09-14")
                .put("workoutsPerWeek",1).put("workoutDurationMin",1200).put("workoutDurationMax",1800);
        assertThrows(IOException.class,()->data.profile("another",profile));
        assertEquals("",data.first);
        data.profile("one",profile);
        assertEquals("Sample",data.first);
        assertEquals("",data.email);
        assertEquals("6' 4\"",data.height);
        assertEquals("",data.weight);
        assertEquals("09/14/95",data.birth);
        assertEquals("NB",data.gender);
        assertEquals("1 day per week",data.days);
        assertEquals("20-30 min",data.duration);
    }

    @Test public void programsCanBeMissingAndZeroIsNotUnknown() throws Exception {
        AccountData data=new AccountData();
        JSONObject stats=new JSONObject().put("userId","two")
                .put("programs",new JSONObject().put("total",JSONObject.NULL))
                .put("workouts",new JSONObject().put("total",0))
                .put("movements",new JSONObject().put("total",12));
        data.statistics("one",stats);
        assertEquals(-1,data.movements);
        data.statistics("two",stats);
        assertEquals(12,data.movements);
        assertEquals(-1,data.programs);
        assertEquals(-1,data.volume);
        assertEquals(0,data.workouts);
    }

    @Test public void goalLabelsOnlyUseTheSelectedProfileAndKnownChoices() throws Exception {
        AccountData data=new AccountData();
        JSONObject profile=new JSONObject().put("id","one").put("goalId","a")
                .put("goals",new JSONArray()
                    .put(new JSONObject().put("goalID","b").put("userID","one").put("tier",2))
                    .put(new JSONObject().put("goalID","c").put("userID","two").put("tier",3)));
        JSONArray labels=new JSONArray()
                .put(new JSONObject().put("id","a").put("name","Main").put("description","Selected"))
                .put(new JSONObject().put("id","b").put("name","Endurance"))
                .put(new JSONObject().put("id","c").put("name","Power"));
        data.goals("one",profile,labels);
        assertEquals("Main",data.goal);
        assertEquals("Selected\nSub Goals: Endurance",data.description);
    }

    @Test public void calibrationOnlyCurrentPositiveOwnerRowsFromPlayableCatalog() throws Exception {
        AccountData data=new AccountData();
        JSONArray catalog=new JSONArray()
                .put(new JSONObject().put("id","press").put("name","Press"))
                .put(new JSONObject().put("id","row").put("name","Row"))
                .put(new JSONObject().put("id",PiPlans.REST).put("name","Rest"))
                .put(new JSONObject().put("id","generic").put("name","Other").put("isGeneric",true));
        data.movements("one",catalog,new JSONArray()
                .put(target("one","row",true,2,23.75))
                .put(target("two","press",true,1,25))
                .put(target("one","press",false,1,35))
                .put(target("one","press",true,1,15))
                .put(target("one","generic",true,3,12))
                .put(target("one","press",true,4,0)));
        assertEquals(2,data.catalog);
        assertEquals(2,data.calibration.size());
        assertEquals("Press",data.calibration.get(0).name);
        assertEquals(15,data.calibration.get(0).pounds);
        assertEquals("Row",data.calibration.get(1).name);
        assertEquals(24,data.calibration.get(1).pounds);
    }

    private static JSONObject target(String uid,String id,boolean current,int order,double weight) throws Exception {
        return new JSONObject().put("userId",uid).put("movementId",id).put("current",current)
                .put("order",order).put("targetBaseWeight",weight);
    }
}
