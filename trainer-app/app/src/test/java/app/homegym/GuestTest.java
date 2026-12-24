package app.homegym;

import static org.junit.Assert.*;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import app.homegym.LiftSessionTest.Rig;
import app.homegym.WatchPackets.Command;
import app.homegym.WatchPackets.Live;

/** Somebody without a profile, with the real LiftSession and the watch of the one who lives here. */
public class GuestTest {
    @Before @After public void clean(){Records.forget();}
    private static JSONObject row(String id,String move,int reps,Object... more) throws Exception {return LiftPlanTest.row(id,move,reps,0,more);}

    /** Lifter 0 wears watch 0, lifter 1 is the guest. */
    private static final class Pair implements WatchLink.Owner {
        final Rig r;
        final WatchDesk desk=new WatchDesk();
        Pair() throws Exception {
            JSONObject d=LiftPlanTest.detail(row("a","press",5),row("b","press",5));
            desk.assignments(WatchDeskTest.Table.assignments(0));
            String id=Guest.partner().uid,name="Casey";
            Workout w=new Workout("s",new String[]{"u0",id},new String[]{"u0",id},new String[]{name.substring(0,1).toUpperCase(java.util.Locale.US)+name.substring(1),Guest.NAME},new String[]{"a0","a1"},d,"custom",1000,true);
            r=new Rig(w,LiftPlan.read(d,LiftPlanTest.MOVES,w));
            LiftHost host=(LiftHost)Proxy.newProxyInstance(getClass().getClassLoader(),new Class<?>[]{LiftHost.class},(p,m,x)->{
                Object back=m.invoke(r,x);
                if(m.getName().equals("changed"))desk.show((LiftView)x[0],r.now);
                return back;
            });
            r.s=new LiftSession(w,LiftPlan.read(d,LiftPlanTest.MOVES,w),r.m,r,host);
            r.start();r.run(2500);
        }
        @Override public boolean wish(LiftIntent i){r.s.act(i);return true;}
        @Override public void heart(int lifter,long wallMs,int bpm){}
        @Override public void energy(int lifter,double kcal){}
        @Override public void say(String text){}
        int run(int what,int value) throws Exception {int a=desk.run(new Command(what,0,value),this,k->false,r.now);r.run(500);return a;}
        Live live(){return desk.picture(1000,MusicNow.NOTHING,r.now);}
    }

    @Test public void nobodysWatchActsForTheGuest() throws Exception {
        Pair p=new Pair();
        assertTrue("the own set, as always",p.live().known && p.live().mayChange);assertEquals("only one watch is here",1,p.live().people);
        p.r.set(5);p.r.run(12000);
        assertEquals("READY a:1",p.r.at());assertTrue(p.r.v.mayTurnOn);
        Live l=p.live();
        assertFalse("not even the number",l.known || l.mayChange);assertEquals(0,l.turn);
        p.r.m.log.clear();
        assertEquals(WatchPackets.PARTNERS_SET,p.run(WatchPackets.WEIGHT,1));
        assertEquals(WatchPackets.PARTNERS_SET,p.run(WatchPackets.SET_WEIGHT,80));
        assertEquals(WatchPackets.PARTNERS_SET,p.run(WatchPackets.NEXT,0));
        assertEquals(WatchPackets.PARTNERS_SET,p.run(WatchPackets.BACK,0));
        assertEquals("[]",p.r.motor());assertEquals("READY a:1",p.r.at());assertFalse(p.r.v.weightOn);
        p.r.act(LiftIntent.Kind.ON);p.r.run(500);
        assertTrue(p.r.v.weightOn);assertTrue("the red button stays",p.live().on);
        assertEquals("weight off always works",WatchPackets.OK,p.run(WatchPackets.WEIGHT,0));assertFalse(p.r.v.weightOn);
        p.r.set(5);p.r.run(12000);assertEquals("READY b:0",p.r.at());assertTrue(p.live().known);
        assertEquals("only the wearer leaves",WatchPackets.OK,p.run(WatchPackets.END,0));
        p.r.run(1000);assertEquals("the guest goes on",1,p.r.v.lifter);
    }
    @Test public void nothingGoesToTheServer() throws Exception {
        Household.Member a=Guest.partner(),b=Guest.partner();
        assertTrue(Guest.is(a.uid) && Guest.is(a.profileId));assertNotEquals("each one is new",a.uid,b.uid);
        assertTrue(Guest.among(new String[]{"u0",a.uid}));assertFalse(Guest.among(new String[]{"u0","u1"}));assertFalse(Guest.is(null));
        try(PiClient c=new PiClient(a.profileId,a.name)){fail("a guest signed in");}
        catch(java.io.IOException refused){assertEquals("A guest is not at home here",refused.getMessage());}
        JSONObject d=LiftPlanTest.detail(row("a","press",5));
        Workout two=new Workout("s",new String[]{"u0",a.uid},new String[]{"u0",a.uid},new String[]{"Ann",Guest.NAME},new String[]{"a0","a1"},d,"custom",1000,true);
        JSONObject start=new JSONObject().put("id","a0").put("workoutId","w");
        String before=start.toString();
        assertFalse(LiftPayload.together(start,two,null));assertEquals("the own workout names no partner",before,start.toString());
        Records.want(two,1);assertEquals(-1,Records.guess(two,LiftPlan.read(d,LiftPlanTest.MOVES,two).get(1)),0);
    }
    @Test public void onlyWhatEverybodyMayHave() throws Exception {
        List<Model.Plan> all=new ArrayList<>();
        for(String kind:new String[]{"class","custom","daily","program","saved"})all.add(new Model.Plan(kind,"id-"+kind,"",600,"",kind,"d"));
        List<Model.Plan> left=Guest.plans(all.toArray(new Model.Plan[0]));
        assertEquals(2,left.size());assertEquals("id-saved",left.get(1).id);assertEquals("somebody else's mark is gone","class",left.get(1).kind);
        List<Model.Plan> house=new ArrayList<>();
        for(String person:new String[]{"a","b"})Guest.own(house,new Model.Plan[]{new Model.Plan("Press Day",person,"",600,"","custom","d"),
                new Model.Plan("Day of "+person,person+"2","",600,"","custom","d"),new Model.Plan("Today","t","",600,"","daily","d")});
        StringBuilder picks=new StringBuilder();
        for(Model.Plan p:house)picks.append(p.name).append(' ').append(p.kind).append(';');
        assertEquals("the same first workout once","Press Day class;Day of a class;Day of b class;",picks.toString());
        JSONArray rows=new JSONArray().put(new JSONObject().put("title","Your favorites").put("cards",new JSONArray()))
                .put(new JSONObject().put("title","Core").put("cards",new JSONArray().put(new JSONObject().put("id","x").put("completed",true).put("last","2015"))));
        JSONArray shown=Guest.rows(rows);
        assertEquals(1,shown.length());assertEquals("{\"id\":\"x\"}",shown.getJSONObject(0).getJSONArray("cards").getJSONObject(0).toString());
        assertTrue("the shelf of the person stays as it was",rows.getJSONObject(1).getJSONArray("cards").getJSONObject(0).has("completed"));
        assertFalse(Arrays.asList(ProfileCreator.COLORS).toString().contains(String.format("%06x",Guest.COLOR&0xffffff)));
    }
}
