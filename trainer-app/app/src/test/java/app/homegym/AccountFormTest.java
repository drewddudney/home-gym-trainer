package app.homegym;

import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.GregorianCalendar;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static app.homegym.AccountForm.Field.*;
import static org.junit.Assert.*;

public class AccountFormTest {
    private static final Calendar DAY=new GregorianCalendar(2015,Calendar.DECEMBER,23);
    private static final List<String> OTHERS=Collections.singletonList("Sam");
    private static String wrong(AccountForm.Field f,String s){return AccountForm.wrong(f,s,OTHERS,DAY);}

    @Test public void slipsOfTheFingerAreRefused() {
        for(String s:new String[]{"","49","601","999"})assertNotEquals(s,"",wrong(WEIGHT,s));
        for(String s:new String[]{"50","185","600"})assertEquals(s,"",wrong(WEIGHT,s));
        for(String s:new String[]{"","3","311","512","599","77","911"})assertNotEquals(s,"",wrong(HEIGHT,s));
        for(String s:new String[]{"4","57","511","76"})assertEquals(s,"",wrong(HEIGHT,s));
        for(String s:new String[]{"","0914","02301990","13011990","00101990","01012009","01011900","12242005"})assertNotEquals(s,"",wrong(BIRTH,s));
        for(String s:new String[]{"02291996","12232005","09141995"})assertEquals(s,"",wrong(BIRTH,s));
        for(String s:new String[]{""," ","sam","SAM "})assertNotEquals(s,"",wrong(FIRST,s));
        assertEquals("",wrong(FIRST,"Samuel"));
        assertEquals("",wrong(LAST,""));
    }

    @Test public void whatIsTypedReadsWell() {
        assertEquals("5' 11\"",AccountForm.shown(HEIGHT,"511"));
        assertEquals("5' ",AccountForm.shown(HEIGHT,"5"));
        assertEquals("09/1D/YYYY",AccountForm.shown(BIRTH,"091"));
        assertEquals("09/14/1995",AccountForm.shown(BIRTH,"09141995"));
        assertEquals("185 lb",AccountForm.shown(WEIGHT,"185"));
    }

    @Test public void storedValuesComeBackAsTyped() throws Exception {
        JSONObject a=new JSONObject().put("firstName","Alex").put("lastName",JSONObject.NULL).put("weightPounds",185).put("heightInches",70).put("dateOfBirth","1995-09-14");
        String[] typed={"Alex","","185","510","09141995"};
        for(AccountForm.Field f:AccountForm.Field.values()) {
            assertEquals(typed[f.ordinal()],AccountForm.typed(f,a));
            assertTrue(f+"",AccountForm.holds(a,AccountForm.body(f,typed[f.ordinal()])));
        }
        assertEquals("",AccountForm.typed(WEIGHT,new JSONObject().put("weightPounds",0)));
        assertEquals("",AccountForm.typed(HEIGHT,new JSONObject()));
    }

    @Test public void onlyTheChangedFieldIsSentAndLookedFor() throws Exception {
        assertEquals("{\"heightInches\":67}",AccountForm.body(HEIGHT,"57").toString());
        assertEquals("{\"firstName\":\"Al Bo\"}",AccountForm.body(FIRST,"  Al   Bo ").toString());
        assertEquals("{\"dateOfBirth\":\"1995-09-14\"}",AccountForm.body(BIRTH,"09141995").toString());
        assertEquals(2700,AccountForm.span(1).getInt("workoutDurationMax"));
        JSONObject sent=new JSONObject().put("weightPounds",185);
        assertTrue(AccountForm.holds(new JSONObject().put("weightPounds",185.0),sent));
        assertFalse(AccountForm.holds(new JSONObject().put("weightPounds",184),sent));
        assertFalse(AccountForm.holds(new JSONObject(),sent));
    }

    private static JSONObject goal(String id){try{return new JSONObject().put("id",id).put("name","N"+id).put("active",!id.equals("off"));}catch(Exception e){throw new AssertionError(e);}}
    private static JSONObject effects() throws Exception {
        JSONArray all=new JSONArray();
        for(String s:"lead one two three four five off".split(" "))all.put(goal(s));
        all.put(goal("other"));
        return new JSONObject().put("goals",all).put("relations",new JSONArray()
                .put(new JSONObject().put("id","lead").put("secondary",new JSONArray(Arrays.asList("one","two"))).put("tertiary",new JSONArray(Arrays.asList("two","three","four","five","off"))))
                .put(new JSONObject().put("id","other").put("secondary",new JSONArray(Arrays.asList("two"))).put("tertiary",new JSONArray(Arrays.asList("three")))));
    }
    @Test public void goalsStayWithinWhatGoesTogether() throws Exception {
        JSONObject a=new JSONObject().put("goalId","lead").put("goals",new JSONArray().put(new JSONObject().put("goalID","lead").put("tier",1))
                .put(new JSONObject().put("goalID","one").put("tier",2)).put(new JSONObject().put("goalID","three").put("tier",3)).put(new JSONObject().put("goalID","four").put("tier",3)));
        AccountForm.Goals g=new AccountForm.Goals(a,effects());
        assertEquals(AccountForm.Goals.key(a.getJSONArray("goals")),AccountForm.Goals.key(g.rows()));
        assertFalse(g.mores().contains("off"));
        assertFalse(g.more("five"));
        assertTrue(g.more("four"));
        assertTrue(g.more("two"));
        g.second("two");                               // one goal has one place
        assertEquals(Arrays.asList("three"),g.more);
        g.lead("other");
        assertEquals("two",g.second);assertEquals(Arrays.asList("three"),g.more);
        g.lead("lead");g.second("one");g.lead("other");
        assertEquals("",g.second);
        assertEquals(2,g.rows().length());
        assertTrue(g.ready());
        g.lead("off");assertFalse(g.ready());
    }

    /** What of a save reached the server; no = the answer to that part. */
    private static String sent(List<String> took,String bad,int no) throws Exception {
        java.util.function.Function<String,AccountSave.Part> part=name->()->{if(name.equals(bad))throw new PiClient.HttpError(no);took.add(name);};
        return AccountSave.send(part.apply("account"),null,part.apply("goals"));
    }
    @Test public void aRefusedSaveLeavesNothingBehindUnsaid() throws Exception {
        List<String> took=new java.util.ArrayList<>();
        assertEquals("",sent(took,"",0));assertEquals(Arrays.asList("account","goals"),took);
        took.clear();
        try {sent(took,"account",400);fail();} catch(PiClient.HttpError no) {assertTrue(AccountSave.refused(no));}
        assertEquals("no goals without the account",0,took.size());
        assertEquals(AccountSave.HALF,sent(took,"goals",422));assertEquals(Arrays.asList("account"),took);
        try {sent(took,"goals",503);fail();} catch(PiClient.HttpError no) {assertFalse("away is not refused",AccountSave.refused(no));}
    }
}
