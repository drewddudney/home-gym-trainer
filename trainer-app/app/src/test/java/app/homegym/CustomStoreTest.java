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
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import app.homegym.CustomStore.Op;
import app.homegym.Model.Plan;

public class CustomStoreTest {
    @Rule public final TemporaryFolder tmp=new TemporaryFolder();
    private static final Map<String,JSONObject> M=LiftPlanTest.MOVES;
    private File dir;
    @Before public void folder() throws Exception {
        dir=new File(tmp.getRoot(),"customs");CustomStore.at(dir);
        Recipes.at(new File(tmp.getRoot(),"recipes"));Recipes.putMovements(new JSONArray(M.values()));
    }
    @After public void none(){Recipes.at(null);CustomStore.at(new File(tmp.getRoot(),"none"));}

    private static CustomDraft draft(String title) {
        CustomDraft d=new CustomDraft();
        d.title=title;d.add(Collections.singletonList(M.get("press")),false);
        return d;
    }
    private static Household house(long updated,boolean offline,String... ids) throws Exception {
        Household h=new Household();
        h.updated=updated;h.offline=offline;
        for(String uid:new String[]{"u1","u2"}) {
            List<Plan> plans=new ArrayList<>();
            JSONArray cards=new JSONArray();
            if(uid.equals("u1"))for(String id:ids){plans.add(new Plan("Old "+id,id,"",60,"CORE","custom","x"));cards.put(new JSONObject().put("id",id).put("last","2015-12-01").put("completed",true));}
            JSONObject board=new JSONObject().put("workoutDisplay",new JSONObject());
            if(cards.length()>0)board.put("customRows",new JSONArray().put(new JSONObject().put("title","Custom Workouts").put("cards",cards)).put(new JSONObject().put("title","Custom Classes").put("cards",new JSONArray())));
            h.members.add(new Household.Member("p-"+uid,uid,uid,0,board,plans,new ArrayList<>()));
        }
        return h;
    }
    private static String shelf(Household h,int who) {
        StringBuilder s=new StringBuilder();
        JSONArray rows=h.members.get(who).dashboard.optJSONArray("customRows");
        for(int i=0;rows!=null && i<rows.length();i++)for(int k=0;k<rows.optJSONObject(i).optJSONArray("cards").length();k++) {
            JSONObject c=rows.optJSONObject(i).optJSONArray("cards").optJSONObject(k);
            s.append(c.optString("id")).append(c.has("chip")?" "+c.optString("chip"):"").append(';');
        }
        for(Plan p:h.members.get(who).plans)s.append(' ').append(p.name);
        return s.toString();
    }

    @Test public void aNewOneIsThereAtOnceAndUntilTheListKnowsIt() throws Exception {
        CustomDraft d=draft("New");
        JSONObject body=d.body("u1",M);
        CustomStore.add("u1","p-u1",d.id,Op.MAKE,body,"",M);
        Household h=house(5,true,"a");
        CustomStore.overlay(h,true);
        assertEquals(d.id+" Saved here;a; Old a New",shelf(h,0));assertEquals("the other person has no part in it","",shelf(h,1).trim());
        Plan p=h.members.get(0).plans[1];
        assertEquals(PiPlans.recipeDigest(Recipes.get(d.id),"custom"),p.recipeDigest);assertEquals(3,p.moves.length);
        assertEquals("nothing twice",d.id+" Saved here;a; Old a New",again(h));
        // the app was killed: all of it is on the disk
        CustomStore.at(dir);
        h=house(5,true);
        CustomStore.overlay(h,true);
        assertEquals("also without a shelf for it",d.id+" Saved here; New",shelf(h,0));
        assertEquals(1,CustomStore.waiting().size());
        CustomStore.sent(d.id);
        assertNull(CustomStore.next(d.id));assertTrue(CustomStore.waiting().isEmpty());
        assertEquals(d.id+" Custom; New",again(h));
        // read before it was sent, or an old copy: it still lies over it
        h=house(1,false,"a");h.stamp="before";CustomStore.overlay(h,true);
        assertNull("a local overlay needs a full read",h.stamp);
        assertEquals(d.id+" Custom;a; Old a New",shelf(h,0));
        // read after it: the server's list is the truth, even when somebody deleted it there
        h=house(System.currentTimeMillis()+1000,false,"a");CustomStore.overlay(h,true);
        assertEquals("a; Old a",shelf(h,0));
        assertEquals("nothing is left of it",0,dir.list().length);
    }
    private static String again(Household h){CustomStore.overlay(h,false);return shelf(h,0);}

    @Test public void refusedEditCannotKeepTheServerFingerprint() throws Exception {
        Household shown=house(5,false,"a"),fresh=house(10,false,"a");
        // Identical server snapshots. Android computes this value before applying local changes.
        java.lang.reflect.Field checksum=Household.class.getDeclaredField("print");
        checksum.setAccessible(true);
        checksum.setLong(shown,123);checksum.setLong(fresh,123);
        assertTrue(fresh.same(shown));
        CustomDraft d=draft("Local");d.id="a";
        CustomStore.add("u1","p-u1","a",Op.CHANGE,d.body("u1",M),"was",M);
        CustomStore.overlay(shown,false);
        CustomStore.refused("a","Rejected",null);
        CustomStore.overlay(fresh,true);
        assertNotEquals(shelf(fresh,0),shelf(shown,0));
        assertFalse("a renewal must replace the local title",fresh.same(shown));
    }

    @Test public void aChangeKeepsItsPlaceAndADeletionTakesItAway() throws Exception {
        CustomDraft d=draft("Changed");
        d.id="b";
        CustomStore.add("u1","p-u1","b",Op.CHANGE,d.body("u1",M),"was",M);
        Household h=house(5,true,"a","b","c");
        CustomStore.overlay(h,true);
        assertEquals("a;b Saved here;c; Old a Changed Old c",shelf(h,0));
        JSONObject card=h.members.get(0).dashboard.getJSONArray("customRows").getJSONObject(0).getJSONArray("cards").getJSONObject(1);
        assertTrue(card.getBoolean("completed"));assertEquals("2015-12-01",card.getString("last"));
        CustomStore.add("u1","p-u1","b",Op.DELETE,null,"",M);
        assertEquals("a;c; Old a Old c",again(h));
        assertEquals("one after the other",Op.CHANGE,CustomStore.next("b").kind);
        CustomStore.sent("b");
        assertEquals(Op.DELETE,CustomStore.next("b").kind);
        CustomStore.at(dir);
        h=house(5,true,"a","b","c");CustomStore.overlay(h,true);
        assertEquals("a;c; Old a Old c",shelf(h,0));
    }
    @Test public void whatIsRefusedIsADraftAgain() throws Exception {
        CustomDraft d=draft("Mine");
        JSONObject body=d.body("u1",M),other=draft("Other").body("u1",M).put("id",d.id);
        CustomStore.add("u1","p-u1",d.id,Op.CHANGE,body,"was",M);
        CustomStore.refused(d.id,"Because",other);
        CustomDraft back=CustomStore.drafts("u1").get(0);
        assertEquals("Because",back.note);assertEquals(d.id,back.id);assertEquals("saving it again replaces that one",CustomDraft.print(other),back.base);
        assertTrue(CustomStore.waiting().isEmpty());assertTrue(CustomStore.drafts("u2").isEmpty());
        CustomStore.drop("u1",d.id);
        CustomStore.add("u1","p-u1",d.id,Op.MAKE,body,"",M);
        CustomStore.refused(d.id,"Because",null);
        back=CustomStore.drafts("u1").get(0);
        assertNotEquals("a new one under a new id",d.id,back.id);assertEquals("",back.base);
        files();
        CustomStore.at(dir);
        assertEquals("Mine",CustomStore.drafts("u1").get(0).title);assertEquals(1,CustomStore.drafts("u1").size());
    }
    /** Waits for the thread that writes the drafts. */
    private static void files() throws Exception {
        java.util.concurrent.CountDownLatch done=new java.util.concurrent.CountDownLatch(1);
        Recipes.later(done::countDown);
        assertTrue(done.await(10,java.util.concurrent.TimeUnit.SECONDS));
    }
    @Test public void draftsAreNewestFirstAndSurvive() throws Exception {
        CustomDraft a=draft("A"),b=draft("B");
        a.changed=1;b.changed=2;
        CustomStore.keep("u1",a);CustomStore.keep("u1",b);
        assertEquals("B",CustomStore.drafts("u1").get(0).title);
        a.title="A2";a.changed=3;CustomStore.keep("u1",a);
        files();
        CustomStore.at(dir);
        assertEquals("A2",CustomStore.drafts("u1").get(0).title);assertEquals(2,CustomStore.drafts("u1").size());
        CustomStore.drop("u1",a.id);CustomStore.drop("u1",b.id);files();
        assertEquals(0,dir.list().length);
    }
    /** As it comes back from the home server. */
    private static JSONObject server(CustomDraft d) throws Exception {return new JSONObject(d.body("u1",M).toString());}
    private static CustomDraft heavier(JSONObject of,int percent) throws Exception {
        CustomDraft d=CustomDraft.of(of);
        for(CustomDraft.Dose x:d.blocks.get(0).places.get(0).sets)x.percent=percent;
        return d;
    }
    private static int percent(JSONObject w) throws Exception {return w.getJSONArray("sets").getJSONObject(0).getInt("weightPercentage");}
    private static void change(CustomDraft d) throws Exception {CustomStore.add("u1","p-u1",d.id,Op.CHANGE,d.body("u1",M),d.base,M);}

    @Test public void aSecondEditGoesOnFromTheFirstWhateverTheServerSaysMeanwhile() throws Exception {
        JSONObject old=server(draft("Mine"));
        String id=old.getString("id");
        Recipes.put(old);
        CustomDraft early=heavier(old,70);                 // begun before the first edit
        change(heavier(Recipes.get(id),80));
        Recipes.put(old);                                  // a refresh before the change was sent
        assertEquals(80,percent(Recipes.get(id)));assertEquals("also to start it",80,percent(Recipes.get(id,new String[]{"u1","u2"})));
        Household h=house(5,false,id);CustomStore.overlay(h,true);
        assertEquals("the page and the start mean the same one",h.members.get(0).plans[0].recipeDigest,PiPlans.recipeDigest(Recipes.get(id),"custom"));
        CustomDraft next=CustomDraft.of(Recipes.get(id));
        next.title="Mine too";change(next);
        assertEquals(80,percent(Recipes.get(id)));
        try{change(early);fail("undoes the first edit");}catch(CustomStore.Behind newer){assertEquals(CustomDraft.print(Recipes.get(id)),newer.base);}
        assertEquals("each follows the one before",CustomDraft.print(old),CustomStore.next(id).base);
        String first=CustomDraft.print(CustomStore.next(id).body);
        CustomStore.sent(id);
        assertEquals(first,CustomStore.next(id).base);
        CustomStore.at(dir);
        assertEquals("after a kill",80,percent(Recipes.get(id)));
        JSONObject last=CustomStore.next(id).body;
        CustomStore.sent(id);
        Recipes.put(old);
        assertEquals("a list from before it was sent",80,percent(Recipes.get(id)));
        Recipes.put(heavier(last,90).body("u1",M));        // the phone changed it afterwards, and a new list says so
        CustomStore.overlay(house(System.currentTimeMillis()+1000,false,id),true);
        assertEquals(90,percent(Recipes.get(id)));
    }
    @Test public void aNewNameLeavesTheRestAlone() throws Exception {
        JSONObject old=server(draft("Mine"));
        String id=old.getString("id");
        JSONArray rows=old.getJSONArray("sets");
        for(int i=0;i<rows.length();i++)rows.getJSONObject(i).put("setGroup",1).put("round",1).put("repetition",i+1).put("repetitionTotal",4);      // as some older ones count
        String was=rows.toString();
        CustomDraft begun=heavier(old,70);
        CustomStore.keep("u1",begun);
        CustomStore.rename("u1","p-u1",old,"Yours",M);
        JSONObject now=CustomStore.next(id).body;
        assertEquals("Yours",now.getString("title"));assertEquals(was,now.getJSONArray("sets").toString());
        assertEquals("Mine",old.getString("title"));assertEquals(CustomDraft.print(old),CustomStore.next(id).base);
        files();CustomStore.at(dir);
        CustomDraft kept=CustomStore.find("u1",id);
        assertEquals("Yours",kept.title);assertEquals(70,kept.blocks.get(0).places.get(0).sets.get(0).percent);
        change(kept);                                      // it goes on from the renamed one
        assertEquals(70,percent(Recipes.get(id)));
        // a copy: the same rows under ids of their own
        JSONObject twin=CustomDraft.twin(old,"Mine copy","u1");
        assertNotEquals(id,twin.getString("id"));
        assertEquals(PiPlans.recipeDigest(old,"custom").isEmpty(),PiPlans.recipeDigest(twin,"custom").isEmpty());
        for(int i=0;i<rows.length();i++) {
            JSONObject a=new JSONObject(rows.getJSONObject(i).toString()),b=twin.getJSONArray("sets").getJSONObject(i);
            assertNotEquals(a.getString("id"),b.getString("id"));assertEquals(twin.getString("id"),b.getString("workoutId"));
            assertEquals(a.put("id",b.getString("id")).put("workoutId",twin.getString("id")).toString(),b.toString());
        }
    }
    @Test public void aGuestMakesNothing() throws Exception {
        CustomDraft d=draft("Guest");
        try{CustomStore.add("guest-1","guest-1",d.id,Op.MAKE,d.body("guest-1",M),"",M);fail();}catch(java.io.IOException no){/* so it is */}
        CustomStore.keep("guest-1",d);files();
        assertTrue(CustomStore.drafts("guest-1").isEmpty());assertTrue(dir.list()==null || dir.list().length==0);
    }
    @Test public void oneThatFailsKeepsNobodyElsesWaiting() throws Exception {
        String[] ids={"a","b","c","d"};
        for(String id:ids){CustomDraft d=draft(id);d.id=id;CustomStore.add("u"+(id.equals("a")?1:2),"p",id,Op.MAKE,d.body("u1",M),"",M);}
        File guest=new File(dir,"send-a.json");            // left by a version that let guests make one
        java.nio.file.Files.write(guest.toPath(),new String(java.nio.file.Files.readAllBytes(guest.toPath()),"UTF-8").replace("\"uid\":\"u1\"","\"uid\":\"guest-1\"").getBytes("UTF-8"));
        CustomStore.at(dir);
        List<String> asked=new ArrayList<>();
        boolean[] there={true};
        CustomSync.Home home=new CustomSync.Home() {
            @Override public boolean there(){return there[0];}
            @Override public boolean refuses(CustomStore.Entry e,Op op) throws Exception {
                asked.add(e.id);
                if(e.id.equals("b"))throw new java.io.IOException("A guest is not at home here");
                if(e.id.equals("c"))throw new IllegalStateException("odd");
                CustomStore.sent(e.id);return false;
            }
        };
        CustomSync.Round r=CustomSync.send(home);
        assertEquals("[b, c, d]",asked.toString());assertTrue(r.left && r.done);
        assertFalse(guest.exists());assertEquals(2,CustomStore.waiting().size());assertNull(CustomStore.next("d"));
        there[0]=false;asked.clear();
        assertTrue(CustomSync.send(home).left);assertTrue("without a home server nobody is asked",asked.isEmpty());
    }
    @Test public void aRefusedOneIsNeverNowhere() throws Exception {
        CustomDraft d=draft("Mine");
        CustomStore.add("u1","p-u1",d.id,Op.MAKE,d.body("u1",M),"",M);
        File send=new File(dir,"send-"+d.id+".json");
        byte[] was=java.nio.file.Files.readAllBytes(send.toPath());
        CustomStore.refused(d.id,"Because",null);
        String draft=CustomStore.drafts("u1").get(0).id;
        assertFalse(send.exists());assertTrue("on the disk when this returns",new File(dir,"draft-u1-"+draft+".json").exists());
        java.nio.file.Files.write(send.toPath(),was);      // killed between the two
        CustomStore.at(dir);
        assertEquals(1,CustomStore.waiting().size());
        CustomStore.refused(d.id,"Because",null);
        assertEquals("not twice",1,CustomStore.drafts("u1").size());assertEquals(draft,CustomStore.drafts("u1").get(0).id);
        // a full disk: the draft cannot be written
        CustomStore.drop("u1",draft);files();
        java.nio.file.Files.write(send.toPath(),was);CustomStore.at(dir);
        File full=new File(dir,"part-draft-u1-"+draft+".json");
        assertTrue(full.mkdir());
        try{CustomStore.refused(d.id,"Because",null);fail();}catch(java.io.IOException no){/* tried again later */}
        assertTrue(send.exists());assertEquals(1,CustomStore.waiting().size());assertTrue(CustomStore.drafts("u1").isEmpty());
        assertTrue(full.delete());
        CustomStore.refused(d.id,"Because",null);
        assertEquals("Mine",CustomStore.drafts("u1").get(0).title);assertTrue(CustomStore.waiting().isEmpty());
    }
    @Test public void aDeletionOutlivesARefusedChange() throws Exception {
        JSONObject old=server(draft("Mine")),other=server(draft("Other")).put("id",old.getString("id"));
        String id=old.getString("id");
        CustomDraft sent=heavier(old,80);
        CustomStore.add("u1","p-u1",id,Op.CHANGE,sent.body("u1",M),sent.base,M);
        CustomStore.add("u1","p-u1",id,Op.DELETE,null,"",M);
        assertEquals(Op.CHANGE,CustomStore.next(id).kind);
        CustomStore.refused(id,"Because",other);
        for(int again=0;again<2;again++) {
            assertEquals(Op.DELETE,CustomStore.next(id).kind);assertEquals(1,CustomStore.waiting().size());assertTrue(CustomStore.drafts("u1").isEmpty());
            CustomStore.at(dir);
        }
        CustomStore.refused(id,"Because",null);
        assertNull("a deletion that is refused is over",CustomStore.next(id));
    }
    @Test public void aStoredWorkoutHasNoDraftOfItself() throws Exception {
        CustomDraft d=draft("Mine"),later=draft("Later");
        CustomStore.keep("u1",d);CustomStore.keep("u1",later);
        CustomStore.add("u1","p-u1",d.id,Op.MAKE,d.body("u1",M),"",M);
        files();CustomStore.at(dir);                       // killed before the draft was dropped
        assertEquals("[Later]",titles("u1"));assertFalse(new File(dir,"draft-u1-"+d.id+".json").exists());
        CustomDraft more=heavier(Recipes.get(d.id),90);
        CustomStore.keep("u1",more);files();CustomStore.at(dir);
        assertEquals("one that goes on from it stays",2,CustomStore.drafts("u1").size());
    }
    private static String titles(String uid){java.util.List<String> all=new java.util.ArrayList<>();for(CustomDraft d:CustomStore.drafts(uid))all.add(d.title);return all.toString();}
    @Test public void aRefusedOneDoesNotTakeThePlaceOfADraft() throws Exception {
        JSONObject old=server(draft("Mine")),other=server(draft("Other")).put("id",old.getString("id"));
        String id=old.getString("id");
        CustomDraft early=heavier(old,70);
        CustomStore.keep("u1",early);
        CustomDraft sent=heavier(old,80);
        CustomStore.add("u1","p-u1",id,Op.CHANGE,sent.body("u1",M),sent.base,M);
        CustomStore.refused(id,"Because",other);
        assertEquals("both are there",2,CustomStore.drafts("u1").size());assertEquals(70,CustomStore.find("u1",id).blocks.get(0).places.get(0).sets.get(0).percent);
        // one that went on from it has all of it
        for(CustomDraft x:CustomStore.drafts("u1"))CustomStore.drop("u1",x.id);
        CustomStore.add("u1","p-u1",id,Op.CHANGE,sent.body("u1",M),sent.base,M);
        CustomDraft later=heavier(Recipes.get(id),90);
        CustomStore.keep("u1",later);
        CustomStore.refused(id,"Because",other);
        assertEquals(1,CustomStore.drafts("u1").size());assertSame("the page may have it open",later,CustomStore.find("u1",id));
        assertEquals(CustomDraft.print(other),later.base);assertEquals("Because",later.note);
        files();CustomStore.at(dir);
        assertEquals(CustomDraft.print(other),CustomStore.find("u1",id).base);assertEquals(90,CustomStore.find("u1",id).blocks.get(0).places.get(0).sets.get(0).percent);
    }
    @Test public void theLastTapIsTheOneOnTheDisk() throws Exception {
        CustomDraft d=draft("A");
        java.util.concurrent.CountDownLatch go=new java.util.concurrent.CountDownLatch(1);
        Recipes.later(()->{try{go.await();}catch(InterruptedException e){/* go on */}});         // the disk is slow
        for(int i=1;i<=40;i++){d.title="T"+i;d.blocks.get(0).places.get(0).sets.get(0).reps=i;d.changed=i;CustomStore.keep("u1",d);}
        d.title="not kept";
        go.countDown();files();
        CustomStore.at(dir);
        CustomDraft back=CustomStore.find("u1",d.id);
        assertEquals("T40",back.title);assertEquals(40,back.blocks.get(0).places.get(0).sets.get(0).reps);assertEquals(40,back.changed);
        assertEquals("ids and all",d.blocks.get(0).places.get(0).sets.get(1).id,back.blocks.get(0).places.get(0).sets.get(1).id);
        CustomStore.keep("u1",back);CustomStore.drop("u1",back.id);files();
        assertEquals(0,dir.list().length);
    }
    @Test public void theListOfTheServer() throws Exception {
        JSONArray groups=new JSONArray().put(new JSONObject().put("tiles",new JSONArray().put(new JSONObject().put("workoutId","a"))));
        assertTrue(CustomSync.listed(groups,"a"));assertFalse(CustomSync.listed(groups,"b"));assertFalse(CustomSync.listed(JSONObject.NULL,"a"));
    }
}
