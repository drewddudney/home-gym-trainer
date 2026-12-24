package app.homegym;

import org.junit.Test;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.*;
import static org.junit.Assert.*;

public class HouseholdRouteTest {
    private static final String MARKER="X-HomeGym-Store";
    private static final class Response extends HttpURLConnection {
        final Map<String,List<String>> fields=new HashMap<>();
        Response(String store) throws Exception {
            super(new URL("http://127.0.0.1/"));
            if(store!=null)fields.put(MARKER,Collections.singletonList(store));
        }
        public Map<String,List<String>> getHeaderFields(){return fields;}
        public String getHeaderField(String key){return fields.containsKey(key)?fields.get(key).get(0):null;}
        public void disconnect(){}
        public boolean usingProxy(){return false;}
        public void connect(){}
    }
    @Test public void completedCalendarEntriesLeaveTheDetailBudgetForPrivateWorkouts() throws Exception {
        org.json.JSONObject dashboard=new org.json.JSONObject();
        org.json.JSONArray days=new org.json.JSONArray();
        for(int d=1;d<=8;d++) {
            org.json.JSONArray tiles=new org.json.JSONArray();
            for(int j=0;j<27;j++)tiles.put(new org.json.JSONObject().put("workoutId","day"+d+"_"+j)
                    .put("type","WORKOUT").put("completed",j<24));
            days.put(new org.json.JSONObject().put("date","2015-01-0"+d).put("tiles",tiles));
        }
        Set<String> read=new LinkedHashSet<>();
        PiPlans.calendar(dashboard,days,read,(id,type,tile,meta)->{
            assertFalse(tile.optBoolean("completed"));
            assertTrue(read.add(id));
        });
        assertEquals(12,read.size());
        assertTrue(read.contains("day6_25"));
        assertFalse(read.contains("day1_26"));
        assertEquals(2,dashboard.getJSONObject("homeCalendar").getJSONArray("2015-01-01").length());
        assertEquals(0,dashboard.getJSONObject("homeCalendar").getJSONArray("2015-01-07").length());
    }

    @Test public void failedMovementWriteNeedsAnotherFullRead() throws Exception {
        java.io.File dir=java.nio.file.Files.createTempDirectory("catalogue").toFile();
        Recipes.at(dir);
        java.io.File blocked=new java.io.File(dir,"movements.part");
        try(HouseholdRoute.Snapshot s=new HouseholdRoute.Snapshot(true)) {
            String stamp=String.join("",Collections.nCopies(64,"a"));
            Response good=new Response(HouseholdEndpoint.STORE);
            good.fields.put("X-HomeGym-Catalogue",Collections.singletonList(stamp));
            s.trackCatalogue();
            HouseholdRoute.response("/v6/api/users/userinfo",good);
            Recipes.putMovements(new org.json.JSONArray("[{id:'old'}]"));
            assertEquals(stamp,s.stamp());
            assertTrue(blocked.mkdir());
            Recipes.putMovements(new org.json.JSONArray("[{id:'new'}]"));
            assertTrue(Recipes.forStart().containsKey("old"));
            assertNull(s.stamp());
        } finally {
            Recipes.at(null);blocked.delete();new java.io.File(dir,"movements.gz").delete();dir.delete();
        }
    }

    @Test public void catalogueBufferKeepsLengthChecksAndNeverReturnsAPreviousTail() throws Exception {
        PiClient.CatalogueBuffer b=new PiClient.CatalogueBuffer();
        class Body extends HttpURLConnection {
            final int length;
            final byte[] body;
            Body(String text,int size) throws Exception {
                super(new URL("http://127.0.0.1/"));
                body=text.getBytes("UTF-8");
                length=size;
            }
            public int getContentLength(){return length;}
            public java.io.InputStream getInputStream(){return new java.io.ByteArrayInputStream(body);}
            public void disconnect(){}
            public boolean usingProxy(){return false;}
            public void connect(){}
        }
        String big=new String(new char[1100000]).replace('\0','a');
        assertEquals(big,b.read(new Body(big,-1)));
        assertThrows(IOException.class,()->b.read(new Body("partial",9)));
        assertThrows(IOException.class,()->b.read(new Body("",-1)));
        assertThrows(IOException.class,()->b.read(new Body("bad",1)));
        assertThrows(IOException.class,()->b.read(new Body("x",16777217)));
        assertEquals("é",b.read(new Body("é",2)));
        assertEquals("x",b.read(new Body("x",-1)));
    }

    @Test public void groupedWorkoutsRequireTheSameIdentityAndOrder() throws Exception {
        List<String> ids=Arrays.asList("a","b");
        PiPlans.checkDetails(ids,new org.json.JSONArray("[{id:'a'},null]"));
        for(String invalid:new String[]{"[]","[{id:'a'}]","[{id:'b'},{id:'a'}]","[null,1]","[null,{}]","[null,null,null]"})
            assertThrows(IOException.class,()->PiPlans.checkDetails(ids,new org.json.JSONArray(invalid)));
    }

    @Test public void renewNeedsOneConsistentStampThroughAllOwners() throws Exception {
        String key="X-HomeGym-Catalogue",path="/v6/api/users/userinfo";
        String stamp=String.join("",Collections.nCopies(64,"a"));
        Response good=new Response(HouseholdEndpoint.STORE);
        good.fields.put(key,Collections.singletonList(stamp));
        try(HouseholdRoute.Snapshot s=new HouseholdRoute.Snapshot(true)) {
            s.trackCatalogue();
            HouseholdRoute.response("/local/profiles",new Response(HouseholdEndpoint.STORE));
            assertNull(s.stamp());
            HouseholdRoute.response(path,good);
            HouseholdRoute.response(path,good);
            assertEquals(stamp,s.stamp());
            HouseholdRoute.incomplete();
            assertNull(s.stamp());
        }
        for(List<String> values:Arrays.asList(Collections.<String>emptyList(),Collections.singletonList("short"),
                Collections.singletonList(stamp.replace('a','b')),Arrays.asList(stamp,stamp))) {
            Response bad=new Response(HouseholdEndpoint.STORE);
            if(!values.isEmpty())bad.fields.put(key,values);
            try(HouseholdRoute.Snapshot s=new HouseholdRoute.Snapshot(true)) {
                s.trackCatalogue();
                HouseholdRoute.response(path,good);
                HouseholdRoute.response(path,bad);
                HouseholdRoute.response(path,good);
                assertNull(s.stamp());
            }
        }
        try(HouseholdRoute.Snapshot s=new HouseholdRoute.Snapshot(true)) {
            s.trackCatalogue();
            HouseholdRoute.response(path,good);
            good.fields.put(key,Collections.singletonList("retry"));
            HouseholdRoute.response("/v6/api/explore/workouts",good);
            assertNull(s.stamp());
        }
    }

    @Test public void fallbackDuringOptionalReadInvalidatesEntireReplacement() throws Exception {
        Response primary=new Response(HouseholdEndpoint.STORE),fallback=new Response(null);
        try(HouseholdRoute.Snapshot s=new HouseholdRoute.Snapshot(true)){
            HouseholdRoute.identify(primary);
            assertEquals("v1",primary.getRequestProperty("X-HomeGym-Snapshot"));
            HouseholdRoute.validate(primary);
            assertThrows(IOException.class,()->HouseholdRoute.validate(fallback));
            HouseholdRoute.validate(primary);
            assertThrows(IOException.class,s::requireIntact);
        }
        try(HouseholdRoute.Snapshot s=new HouseholdRoute.Snapshot(false)){
            HouseholdRoute.validate(fallback);
            assertThrows(IOException.class,()->HouseholdRoute.validate(primary));
            assertThrows(IOException.class,s::requireIntact);
        }
        try(HouseholdRoute.Snapshot s=new HouseholdRoute.Snapshot(true)){
            HouseholdRoute.validate(primary);
            s.requireIntact();
        }
    }
    @Test public void ambiguousStoreAndWrongEnvironmentRemainUntrusted() throws Exception {
        Response r=new Response("pi-v1");
        assertTrue(HouseholdRoute.matches(r.fields,"pi-v1"));
        assertFalse(HouseholdRoute.matches(r.fields,"lab-v1"));
        r.fields.put("x-homegym-store",Collections.singletonList("pi-v1"));
        assertFalse(HouseholdRoute.matches(r.fields,"pi-v1"));
        r.fields.clear();
        r.fields.put(MARKER,Arrays.asList("pi-v1","pi-v1"));
        assertFalse(HouseholdRoute.matches(r.fields,"pi-v1"));
    }
}
