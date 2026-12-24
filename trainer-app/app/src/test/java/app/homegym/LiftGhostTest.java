package app.homegym;

import static org.junit.Assert.*;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;

/** Which set of the past stands on the Ghost card. */
public class LiftGhostTest {
    private static LiftGhost.Past past(String set,int number,int reps,double volume) {
        return new LiftGhost.Past("a","row"+set+number,set,"m","Both",number,-1,reps,true,false,false,40,volume);
    }
    private static LiftGhost.Day day(long ended,LiftGhost.Past... sets) {
        LiftGhost.Day d=new LiftGhost.Day("day"+ended,ended);
        d.sets.addAll(Arrays.asList(sets));
        return d;
    }
    private static LiftTurn turn(String set,int number) {
        LiftTurn t=new LiftTurn();
        t.kind=LiftTurn.Kind.REPS;t.goal=10;t.movementId="m";t.setId=set;t.set=number;t.recipe=new JSONObject();
        return t;
    }

    @Test public void lastIsTheSameSetOfTheNewestWorkoutThatHasIt() {
        LiftGhost.Past old=past("x",2,10,400),newer=past("y",2,8,320),first=past("y",1,9,360);
        List<LiftGhost.Day> days=Arrays.asList(day(30,past("z",3,10,400)),day(20,first,newer),day(10,old));
        assertSame(newer,LiftGhost.last(days,LiftGhost.Slot.of(turn("now",2))));
        assertSame(first,LiftGhost.last(days,LiftGhost.Slot.of(turn("now",1))));
        assertNull(LiftGhost.last(days,LiftGhost.Slot.of(turn("now",4))));
    }
    @Test public void twoSuchSetsInOneWorkoutSayNothingUnlessOneIsThisVerySet() {
        LiftGhost.Past a=past("x",1,10,400),b=past("y",1,5,200),before=past("w",1,7,280);
        List<LiftGhost.Day> days=Arrays.asList(day(20,a,b),day(10,before));
        assertSame(before,LiftGhost.last(days,LiftGhost.Slot.of(turn("now",1))));
        assertSame(b,LiftGhost.last(days,LiftGhost.Slot.of(turn("y",1))));
    }
    @Test public void bestIsTheMostVolumeWhicheverNumberItHad() {
        LiftGhost.Past small=past("x",1,10,400),big=past("x",3,12,480),same=past("y",2,12,480);
        List<LiftGhost.Day> days=Arrays.asList(day(20,small,big),day(10,same));
        assertSame("of two equal ones the newer",big,LiftGhost.best(days,LiftGhost.Slot.of(turn("now",1))));
        assertNull("no volume, no best",LiftGhost.best(Collections.singletonList(day(5,past("x",1,10,-1))),LiftGhost.Slot.of(turn("now",1))));
    }
    @Test public void onlySetsOfTheSameKind() {
        LiftTurn t=turn("now",1);
        LiftGhost.Past warm=new LiftGhost.Past("a","r","x","m","Both",1,-1,10,true,true,false,40,400),side=new LiftGhost.Past("a","r","x","m","Both",1,0,10,true,false,false,40,400);
        List<LiftGhost.Day> days=Collections.singletonList(day(1,warm,side));
        assertNull(LiftGhost.last(days,LiftGhost.Slot.of(t)));
        t.warmUp=true;assertSame(warm,LiftGhost.last(days,LiftGhost.Slot.of(t)));
        t.warmUp=false;t.side=0;assertSame(side,LiftGhost.last(days,LiftGhost.Slot.of(t)));
        t.goal=0;assertNull("nothing to compare with",LiftGhost.Slot.of(t));
        t.goal=10;t.kind=LiftTurn.Kind.TIMED;assertNull(LiftGhost.Slot.of(t));
    }
    @Test public void theCardSaysHowFarItIs() {
        LiftGhost.Past then=past("x",1,10,770);
        assertEquals("Last workout",LiftGhost.caption(0,0,then,Float.NaN,false));assertEquals("Your best set",LiftGhost.caption(0,0,then,Float.NaN,true));
        assertEquals("154 lb to match",LiftGhost.caption(8,616,then,77,false));
        assertEquals("One more rep to match",LiftGhost.caption(9,693,then,77,false));
        assertEquals("One more rep to lead",LiftGhost.caption(9,720,then,80,false));
        assertEquals("not when a rep was lighter","50 lb to match",LiftGhost.caption(9,720,then,81,false));
        assertEquals("Volume matched",LiftGhost.caption(10,770,then,77,false));assertEquals("77 lb ahead",LiftGhost.caption(11,847,then,77,false));
        LiftGhost.Past none=past("x",1,10,-1);
        assertEquals("1 rep to match",LiftGhost.caption(9,0,none,Float.NaN,false));assertEquals("Reps matched",LiftGhost.caption(10,0,none,Float.NaN,false));
        assertEquals("+2 reps",LiftGhost.caption(12,0,none,Float.NaN,false));
        assertArrayEquals(new String[]{"44.5","10","445","52"},LiftGhost.row(44.5f,10,445,52.4f));
        assertArrayEquals(new String[]{"5","0","0","–"},LiftGhost.row(5,0,0,0));
    }
    @Test public void timesOfTheServer() {
        assertEquals(978350400000L,LiftGhost.time("2001-01-01T12:00:00.123+00:00"));
        assertEquals(978350400000L,LiftGhost.time("2001-01-01T12:00:00Z"));
        assertEquals(978350400000L,LiftGhost.time("2001-01-01T08:00:00.8-04:00"));
        assertEquals(0,LiftGhost.time("yesterday"));assertEquals(0,LiftGhost.time(""));
    }

    // ---- one person: this trainer, the server and the file

    private static final class Fake implements LiftGhost.Server {
        boolean away;
        int lists,activities,sets;
        @Override public JSONArray list(int most) throws Exception {
            lists++;
            if(away)throw new java.io.IOException("away");
            JSONObject set=new JSONObject().put("associatedSetActivityIds",new JSONArray().put("r1")).put("warmUp",false);
            return new JSONArray().put(new JSONObject().put("id","w1").put("endTime","2015-12-01T10:00:00Z")
                    .put("movementSets",new JSONArray().put(new JSONObject().put("movementId","m").put("sets",new JSONArray().put(set)))))
                    .put(new JSONObject().put("id","older").put("endTime","2014-12-01T10:00:00Z"));      // without its sets: of no use
        }
        @Override public JSONObject activity(String id) throws Exception {
            activities++;
            return new JSONObject().put("id",id).put("completed",true).put("workoutSetActivity",new JSONArray().put(new JSONObject().put("id","r1")
                    .put("setId","x").put("movementId","m").put("movementSide","Both").put("repetition",1).put("endTime","2015-12-01T09:59:00Z")
                    .put("prescribedReps",2).put("repCount",2).put("baseWeight",40).put("volume",80)));
        }
        @Override public JSONObject set(String activity,String row) throws Exception {
            sets++;
            return LiftGhostTest.set(row,2);
        }
    }
    private static JSONObject set(String row,int n) throws Exception {
        JSONArray reps=new JSONArray();
        for(int i=1;i<=n;i++)reps.put(new JSONObject().put("workoutSetActivityId",row).put("repNum",i).put("validRep",true).put("maxConcentricPower",1000*i).put("maxRom",20+i));
        return new JSONObject().put("id",row).put("endTime","2015-12-05T10:00:00.5Z").put("repCount",n).put("baseWeight",45).put("volume",45*n).put("reps",reps);
    }
    private static LiftGhost.Person person(){return new LiftGhost.Person("u","p","Ann");}

    @Test public void theServersSetsStayInAFileForADayWithoutNetwork() throws Exception {
        File file=new File(File.createTempFile("ghost","").getPath()+"d","u.json");
        List<LiftGhost.Slot> wanted=Collections.singletonList(LiftGhost.Slot.of(turn("now",1)));
        Fake server=new Fake();
        LiftGhost.Person p=person();
        p.learn(new ArrayList<>(),file,server,wanted,new HashSet<>());
        LiftGhost.Past found=LiftGhost.last(p.days,wanted.get(0));
        assertTrue(p.settled);assertEquals(2,found.reps);assertEquals(226,Math.round(found.peak()));assertEquals(22f,found.ranges()[1],.001);
        p.learn(new ArrayList<>(),file,server,wanted,new HashSet<>());
        assertEquals("asked once","1 1 1",server.lists+" "+server.activities+" "+server.sets);
        server.away=true;
        LiftGhost.Person later=person();
        later.learn(new ArrayList<>(),file,server,wanted,new HashSet<>());
        assertEquals(226,Math.round(LiftGhost.last(later.days,wanted.get(0)).peak()));
        LiftGhost.Person now=person();
        now.learn(new ArrayList<>(),file,server,wanted,new HashSet<>(Collections.singleton("w1")));
        assertNull("this workout itself does not count",LiftGhost.last(now.days,wanted.get(0)));
        assertTrue(file.delete());assertTrue(file.getParentFile().delete());
    }
    @Test public void ownSetsNeedNoServer() throws Exception {
        Fake away=new Fake();
        away.away=true;
        JSONObject info=new JSONObject().put("id","r9").put("workoutActivityId","w9").put("setId","y").put("movementId","m").put("movementSide","Both").put("repetition",1).put("prescribedReps",10);
        List<LiftGhost.Day> own=LiftGhost.own(Collections.singletonList(new JSONObject().put("info",info).put("set",set("r9",3))));
        LiftGhost.Person p=person();
        LiftGhost.Slot slot=LiftGhost.Slot.of(turn("now",1));
        p.learn(own,null,away,Collections.singletonList(slot),new HashSet<>());
        assertEquals(3,LiftGhost.last(p.days,slot).reps);assertTrue(p.settled);
        // Back with the network: the server's older workout joins, the newer own one still wins.
        away.away=false;
        p.learn(own,null,away,Collections.singletonList(slot),new HashSet<>());
        assertEquals(2,p.days.size());assertEquals("w9",LiftGhost.last(p.days,slot).activity);
    }

    @Test public void zonesOfTheHeart() {
        assertEquals(1,(int)LiftGraph.zone(95));
        int before=0;
        for(int bpm=40;bpm<220;bpm++){int z=(int)LiftGraph.zone(bpm);assertTrue(""+bpm,z>=Math.max(before,1) && z<=5);before=z;}
        assertEquals(5,before);
    }
}
