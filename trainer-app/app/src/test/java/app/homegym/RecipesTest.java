package app.homegym;

import static org.junit.Assert.*;


import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;

public class RecipesTest {
    @Rule public final TemporaryFolder tmp=new TemporaryFolder();
    private File dir;
    @Before public void folder() throws Exception{dir=new File(tmp.getRoot(),"recipes");Recipes.at(dir);}
    @After public void none() throws Exception{Recipes.at(null);}
    private static JSONObject workout(String id,int reps) throws Exception {return LiftPlanTest.detail(LiftPlanTest.row("a","press",reps,0)).put("id",id).put("title","Kniebeugen é");}

    @Test public void aShortReadAfterTruncationAndLargeUtf8HasNoTail() throws Exception {
        char[] many=new char[90000];
        java.util.Arrays.fill(many,'é');
        String large=new String(many);
        assertTrue(Recipes.write("large",large));
        assertTrue(Recipes.write("small","短"));
        assertEquals(large,Recipes.read("large"));
        File f=new File(dir,"large.gz");
        try(java.io.RandomAccessFile rw=new java.io.RandomAccessFile(f,"rw")){rw.setLength(f.length()-3);}
        assertNull(Recipes.read("large"));
        assertEquals("短",Recipes.read("small"));
        assertFalse(Recipes.write("small","短"));
    }

    @Test public void comesBackAsItWasSent() throws Exception {
        JSONObject w=workout("w1",10);
        Recipes.put(w);
        assertEquals(w.toString(),Recipes.get("w1").toString());
        Recipes.put(workout("w1",12));
        assertEquals(12,Recipes.get("w1").getJSONArray("sets").getJSONObject(0).getInt("prescribedReps"));
        assertEquals("one file, nothing half written",1,dir.list().length);
        assertNull(Recipes.get("w2"));assertNull(Recipes.get("../w1"));assertNull(Recipes.get(null));
    }
    @Test public void tilesWithoutSetsAndBadIdsAreNotKept() throws Exception {
        Recipes.put(new JSONObject().put("id","tile").put("title","x"));Recipes.put(workout("../../x",3));
        assertFalse(dir.exists());
    }
    @Test public void movementsById() throws Exception {
        assertTrue(Recipes.movements().isEmpty());
        Recipes.putMovements(new JSONArray(LiftPlanTest.MOVES.values()));
        assertEquals(LiftPlanTest.MOVES.keySet(),Recipes.movements().keySet());
        Recipes.putMovements(new JSONArray());
        assertFalse("an empty answer does not wipe them",Recipes.movements().isEmpty());
    }
    @Test public void previewTransfersOnceOnlyAfterReadingIdenticalContent() throws Exception {
        Recipes.putMovements(new JSONArray(LiftPlanTest.MOVES.values()));
        Recipes.Preview page=Recipes.preview();
        assertNotSame("still in use",page.rows,Recipes.forStart());
        page.done();
        assertSame(page.rows,Recipes.forStart());
        assertNotSame(page.rows,Recipes.forStart());
        Recipes.Preview old=Recipes.preview();
        Recipes.putMovements(new JSONArray().put(new JSONObject().put("id","changed")));
        old.done();  // even an old page that finished after the write cannot win
        assertEquals(java.util.Collections.singleton("changed"),Recipes.forStart().keySet());
        Recipes.preview().done();
        try(FileOutputStream out=new FileOutputStream(new File(dir,"movements.gz"))){out.write(1);}
        assertTrue(Recipes.forStart().isEmpty());
    }

    @Test public void theOldestGoesAfter192() throws Exception {
        for(int i=0;i<Recipes.MOST;i++){Recipes.put(workout("w"+i,5));new File(dir,"w-w"+i+".gz").setLastModified(1000000L+i*1000);}
        Recipes.putMovements(new JSONArray(LiftPlanTest.MOVES.values()));
        Recipes.put(workout("w0",5));                      // seen again
        Recipes.put(workout("new",5));
        assertNotNull(Recipes.get("w0"));assertNull(Recipes.get("w1"));assertNotNull(Recipes.get("w2"));assertNotNull(Recipes.get("new"));
        assertFalse(Recipes.movements().isEmpty());
    }
    @Test public void aDamagedFileIsNoWorkout() throws Exception {
        Recipes.put(workout("w1",10));
        try(FileOutputStream o=new FileOutputStream(new File(dir,"w-w1.gz"))){o.write(new byte[]{1,2,3});}
        assertNull(Recipes.get("w1"));
        Recipes.put(workout("w1",10));assertNotNull(Recipes.get("w1"));
    }
    @Test public void withoutAFolderNothingHappens() throws Exception {
        Recipes.at(null);
        Recipes.put(workout("w1",10));Recipes.putMovements(new JSONArray().put(1));
        assertNull(Recipes.get("w1"));assertTrue(Recipes.movements().isEmpty());
    }
}
