package app.homegym;

import static org.junit.Assert.*;
import org.json.JSONObject;
import org.junit.Test;

public class LiftUploaderTest {
    private static String after(String kind,int... codes) {
        StringBuilder b=new StringBuilder();
        for(int c:codes)b.append(LiftUploader.after(kind,c)).append(' ');
        return b.toString().trim();
    }
    @Test public void answers() {
        assertEquals("LATER LATER LATER LATER",after("set",503,500,408,429));
        assertEquals("REFUSE REFUSE REFUSE",after("set",400,501,401));
        assertEquals("COMPARE RESEND",after("set",409,404));
        assertEquals("GONE COMPARE REFUSE REFUSE",after("start",404,409,400,501));             // 404: this server does not know our way of saving
        assertEquals("EARLY EARLY EARLY",after("start",425)+" "+after("set",425)+" "+after("finish",425));         // a clock, not a mistake
        assertEquals("SKIP SKIP SKIP LATER",after("delete",409,400,404,503));                 // what is saved stays saved
        assertEquals("SKIP SKIP SKIP LATER",after("heart-rate-values",400)+" "+after("calories",409)+" "+after("unused",404)+" "+after("heart-rates",500));
        assertEquals("SKIP SKIP SKIP LATER",after("timeline",400,404,501,503));
        assertEquals("SKIP SKIP LATER",after("join",409,400,503));
    }
    @Test public void comparesWhatTheServerHas() throws Exception {
        JSONObject ours=new JSONObject("{\"endTime\":\"2015-12-28T18:00:00.000Z\",\"totalSets\":4,\"totalReps\":20,\"local\":1}");
        JSONObject same=new JSONObject("{\"endTime\":\"2015-12-28T18:00:00.000+00:00\",\"totalSets\":4.0,\"totalReps\":20,\"state\":\"completed\"}");
        assertTrue(LiftUploader.agrees(ours,same,"endTime","totalSets"));
        assertFalse(LiftUploader.agrees(ours,new JSONObject(same.toString()).put("totalReps",19),"endTime"));
        assertFalse(LiftUploader.agrees(ours,new JSONObject("{\"totalSets\":4}"),"endTime"));          // still open there
        JSONObject set=new JSONObject("{\"id\":\"a\",\"reps\":[{\"n\":1,\"w\":20.5},{\"n\":2,\"w\":20.5}]}");
        assertTrue(LiftUploader.agrees(set,new JSONObject(set.toString()),"id"));
        assertFalse(LiftUploader.agrees(set,new JSONObject(set.toString().replace("\"n\":2","\"n\":3")),"id"));
        assertFalse(LiftUploader.agrees(set,new JSONObject("{\"id\":\"a\",\"reps\":[]}"),"id"));
    }
}
