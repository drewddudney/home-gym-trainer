package app.homegym;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static app.homegym.ProgramWish.Kind.*;
import static org.junit.Assert.*;

public class ProgramWishTest {
    /** The home server's own rules: a start of a running program answers with the same enrollment, a start beside
     *  another one leaves both running, "current" is the newest running one, an end may be repeated. */
    private static final class Home implements ProgramWish.Server {
        final List<String[]> rows=new ArrayList<>();       // enrollment, program, status
        int calls,failAt=-1,serial;
        boolean after,refuse;                              // fail after the call had its effect: the answer was lost
        private interface Do {void it() throws Exception;}
        private void call(Do d) throws Exception {
            boolean hit=calls++==failAt;
            if(hit && !after)throw new IOException("away");
            d.it();
            if(hit)throw new IOException("answer lost");
        }
        void put(String program){rows.add(new String[]{"e"+serial++,program,"STARTED"});}
        String now(){for(int i=rows.size()-1;i>=0;i--)if("STARTED".equals(rows.get(i)[2]))return rows.get(i)[1];return "";}
        String place(){for(int i=rows.size()-1;i>=0;i--)if("STARTED".equals(rows.get(i)[2]))return rows.get(i)[0];return "";}
        int running(){int n=0;for(String[] r:rows)if("STARTED".equals(r[2]))n++;return n;}
        @Override public JSONArray list() throws Exception {
            JSONArray out=new JSONArray();
            call(()->{for(String[] r:rows)out.put(new JSONObject().put("id",r[0]).put("programId",r[1]).put("status",r[2]));});
            return out;
        }
        @Override public JSONObject current() throws Exception {
            JSONObject[] o=new JSONObject[1];
            call(()->{if(!now().isEmpty())o[0]=new JSONObject().put("programId",now());});
            return o[0];
        }
        @Override public void start(String program) throws Exception {
            if(refuse)throw new ProgramWish.Refused(501);
            call(()->{for(String[] r:rows)if(r[1].equals(program) && "STARTED".equals(r[2]))return;put(program);});
        }
        @Override public void end(String enrollment) throws Exception {
            call(()->{for(String[] r:rows)if(r[0].equals(enrollment))r[2]="ENDED";});
        }
    }
    private static Home home(String... programs){Home h=new Home();for(String p:programs)h.put(p);return h;}
    private static ProgramWish wish(ProgramWish.Kind k,String program){return new ProgramWish("u","p",k,program,"Name");}
    /** Tries until it is done. Every failure is also the end of the app: only what was kept goes on. */
    private static int carry(Home h,ProgramWish first) throws Exception {
        String[] paper={first.json().toString()};
        for(int i=1;i<=6;i++) {
            ProgramWish w=ProgramWish.of(new JSONObject(paper[0]));
            try {
                w.carry(h,()->{try{paper[0]=w.json().toString();}catch(JSONException e){throw new IOException(e);}});
                return i;
            } catch(IOException away){/* again */}
        }
        throw new AssertionError("never done");
    }

    @Test public void startsWhereNothingRuns() throws Exception {
        Home h=home();
        assertEquals(1,carry(h,wish(START,"a")));
        assertEquals("a",h.now());
        assertEquals(1,h.running());
    }
    @Test public void changeEndsTheOldOne() throws Exception {
        Home h=home("a");
        carry(h,wish(START,"b"));
        assertEquals("b",h.now());
        assertEquals(1,h.running());
        carry(h,wish(START,"a"));                          // and back: a new enrollment, not the old one
        assertEquals("a",h.now());
        assertEquals(3,h.rows.size());
        assertEquals(1,h.running());
    }
    @Test public void startOfTheRunningOneChangesNothing() throws Exception {
        Home h=home("a");
        carry(h,wish(START,"a"));
        assertEquals("e0",h.place());
        assertEquals(1,h.rows.size());
    }
    @Test public void againIsANewEnrollment() throws Exception {
        Home h=home("a");
        carry(h,wish(AGAIN,"a"));
        assertEquals("a",h.now());
        assertEquals("e1",h.place());
        assertEquals(1,h.running());
    }
    @Test public void leaveBringsNoOlderOneBack() throws Exception {
        Home h=home("a","b");                              // as another app may leave it
        carry(h,wish(LEAVE,"b"));
        assertEquals(0,h.running());
        h=home("a","b");                                   // a page that did not know of b yet
        carry(h,wish(LEAVE,"a"));
        assertEquals("b",h.now());
        assertEquals(1,h.running());
    }
    @Test public void anOldForgottenEnrollmentIsNotContinued() throws Exception {
        Home h=home("a","b");
        carry(h,wish(START,"a"));
        assertEquals("a",h.now());
        assertEquals("e2",h.place());
        assertEquals(1,h.running());
    }
    /** At every call: no connection, or an answer that never came, and the app ends there. */
    @Test public void everyBreakEndsTheSame() throws Exception {
        for(ProgramWish.Kind k:ProgramWish.Kind.values())for(String[] have:new String[][]{{},{"a"},{"b"},{"a","b"},{"b","a"},{"b","c"}}) {
            Home plain=home(have);
            carry(plain,wish(k,"a"));
            for(int at=0;at<plain.calls;at++)for(boolean after:new boolean[]{false,true}) {
                Home h=home(have);
                h.failAt=at;h.after=after;
                String where=k+" "+Arrays.toString(have)+" call "+at+(after?" answer lost":" away");
                assertEquals(where,2,carry(h,wish(k,"a")));
                assertEquals(where,plain.now(),h.now());
                assertEquals(where,plain.running(),h.running());
                assertEquals(where,plain.rows.size(),h.rows.size());
            }
        }
    }
    @Test public void aRefusalLeavesTheOldOneRunning() throws Exception {
        Home h=home("a");
        h.refuse=true;
        try {carry(h,wish(START,"b"));fail();}
        catch(ProgramWish.Refused no){assertEquals(501,no.status);}
        assertEquals("a",h.now());
    }
    @Test public void takenBackOnlyBeforeItIsSent() throws Exception {
        Home h=home("a");
        ProgramWish w=wish(START,"b");
        assertTrue(w.cancel());
        w.carry(h,()->{});
        assertEquals("a",h.now());
        assertEquals(1,h.running());
        ProgramWish late=wish(START,"b");
        h=home("a");h.failAt=3;                            // the end of the old one
        Home house=h;
        assertThrows(IOException.class,()->late.carry(house,()->{}));
        assertTrue(late.sent());
        assertFalse(late.cancel());
        assertFalse(ProgramWish.of(late.json()).cancel());
    }
    @Test public void changedElsewhereMeanwhile() throws Exception {
        Home h=home("a");
        ProgramWish w=wish(START,"b");
        h.failAt=3;
        assertThrows(IOException.class,()->w.carry(h,()->{}));
        h.put("c");
        assertEquals(2,carry(h,w));                        // the first look finds c, the second one ends it
        assertEquals("b",h.now());
        assertEquals(1,h.running());
    }

    /** While a program is being left its next day is an ordinary workout; the partner's own day is not touched. */
    @Test public void aHeldDayIsAnOrdinaryWorkout() throws Exception {
        java.io.File dir=java.nio.file.Files.createTempDirectory("held").toFile();
        Recipes.at(dir);
        try {
            JSONObject day=LiftPlanTest.detail(LiftPlanTest.row("a","press",5,0)).put("programId","p1").put("programWorkoutId","pw3").put("programEnrollmentId","e1");
            Recipes.put(day);Recipes.putDay("u0",day);Recipes.putDay("u1",new JSONObject(day.toString()).put("programEnrollmentId","e2"));
            String[] both={"u0","u1"};
            assertEquals(2,Recipes.get("w",both).getJSONObject(Recipes.DAYS).length());
            Recipes.hold("u0",true);Recipes.hold("u0",true);Recipes.hold("nobody",true);
            JSONObject left=Recipes.get("w",both).getJSONObject(Recipes.DAYS);
            assertFalse(left.has("u0"));assertEquals("e2",left.getJSONObject("u1").getString("programEnrollmentId"));
            Recipes.hold("u0",false);
            assertTrue("taken back",Recipes.get("w",both).getJSONObject(Recipes.DAYS).has("u0"));
            Recipes.hold("u0",true);Recipes.putDay("u0",day);
            assertTrue("the server said what comes next",Recipes.get("w",both).getJSONObject(Recipes.DAYS).has("u0"));
        } finally {Recipes.at(null);Records.forget();}
    }
}
