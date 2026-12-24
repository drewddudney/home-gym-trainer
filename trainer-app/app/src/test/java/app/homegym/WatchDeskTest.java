package app.homegym;

import static org.junit.Assert.*;
import org.json.JSONObject;
import org.junit.Test;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

import app.homegym.LiftView.Stage;
import app.homegym.WatchPackets.Command;
import app.homegym.WatchPackets.Live;

/** What the wrist shows and what it may do, with the real LiftSession behind it. */
public class WatchDeskTest {
    private static final int OK=0,NO_WORKOUT=0x80,NOT_NOW=0x81,FAILED=0x82,UNKNOWN=0x83,PARTNERS_SET=0x84;
    /** A workout with the watches of these people on it. */
    static final class Table implements WatchLink.Owner {
        final LiftSessionTest.Rig r;
        final WatchDesk desk=new WatchDesk();
        final List<String> said=new ArrayList<>(),energy=new ArrayList<>(),music=new ArrayList<>();
        final List<LiftIntent> wishes=new ArrayList<>();
        final List<String> taps=new ArrayList<>();
        boolean front=true,phone;
        Table(int people,JSONObject... rows) throws Exception {
            JSONObject d=LiftPlanTest.detail(rows);
            String[] ids=people==1?new String[]{"u0"}:new String[]{"u0","u1"},names=Arrays.copyOf(new String[]{"River South","River North"},people);
            // Deliberately use the same first name for both people, with reversed slots.
            desk.assignments(people==1?assignments(0):assignments(1,0));
            Workout w=new Workout("s",ids,ids,names,ids,d,"custom",1000,true);
            r=new LiftSessionTest.Rig(w,LiftPlan.read(d,LiftPlanTest.MOVES,w));
            // The same table with the watches in between.
            LiftHost host=(LiftHost)Proxy.newProxyInstance(getClass().getClassLoader(),new Class<?>[]{LiftHost.class},(p,m,x)->{
                Object back=m.invoke(r,x);
                if(m.getName().equals("changed"))desk.show((LiftView)x[0],r.now);
                if(m.getName().equals("cue")){int[] tap=desk.cue((Cue)x[0],(LiftTurn)x[1],r.now);if(tap!=null)taps.add(Arrays.toString(tap));}
                return back;
            });
            LiftJournal journal=(LiftJournal)Proxy.newProxyInstance(getClass().getClassLoader(),new Class<?>[]{LiftJournal.class},(p,m,x)->{
                if(m.getName().equals("energy"))energy.add(x[0]+" "+x[1]);
                return m.invoke(r,x);
            });
            r.s=new LiftSession(w,LiftPlan.read(d,LiftPlanTest.MOVES,w),r.m,journal,host);
            r.start();r.run(2500);taps.clear();
        }
        int expectedSlot(int lifter) {return r.w.uids.length==1?0:1-lifter;}
        static WatchAssignments assignments(int... slots) {
            List<Household.Member> people=new ArrayList<>();
            for(int i=0;i<slots.length;i++)
                people.add(new Household.Member("u"+i,"u"+i,"Roster "+i,0,new JSONObject(),
                        java.util.Collections.emptyList(),java.util.Collections.emptyList(),slots[i]));
            return WatchAssignments.of(people);
        }
        @Override public boolean wish(LiftIntent i) {
            wishes.add(i);
            if(i.kind==LiftIntent.Kind.ON)assertTrue("only when the dial could, too",r.v.mayTurnOn && i.token==r.v.token && r.v.turn.lifter==i.lifter);
            assertEquals(LiftState.Who.WATCH,i.from);
            if(!front && i.kind!=LiftIntent.Kind.OFF && i.kind!=LiftIntent.Kind.PAUSE)return false;
            r.s.act(i);
            return true;
        }
        @Override public void heart(int lifter,long wallMs,int bpm){r.s.heart(lifter,bpm);}
        @Override public void energy(int lifter,double kcal){r.s.energy(lifter,kcal);}
        @Override public void say(String text){said.add(text);}
        int run(int what,int wearer,int value) throws Exception {
            int a=desk.run(new Command(what,wearer,value),this,k->{music.add(""+k);return phone;},r.now);
            r.run(500);
            return a;
        }
        Live live(){return desk.picture(1000,MusicNow.NOTHING,r.now);}
    }
    private static JSONObject row(String id,String move,int reps,int seconds,Object... more) throws Exception {return LiftPlanTest.row(id,move,reps,seconds,more);}
    static Table solo() throws Exception {return new Table(1,row("a","press",5,0),row("b","press",5,0),row("c","bar",5,0));}
    private static Table pair() throws Exception {return new Table(2,row("a","press",5,0),row("b","press",5,0));}

    @Test public void anotherPauseCancelsResumeWhileWaitingForTheRack() throws Exception {
        for(LiftState.Who from:new LiftState.Who[]{LiftState.Who.APP,LiftState.Who.WATCH,LiftState.Who.SCREEN}) {
            Table t=solo();
            t.r.act(LiftIntent.Kind.SET_WEIGHT,500);t.r.run(200);
            t.r.lift(1,false);t.r.m.stuck=true;
            t.r.act(LiftIntent.Kind.PAUSE);
            assertEquals(OK,t.run(WatchPackets.RESUME,0,0));
            assertEquals(Stage.PAUSED,t.r.v.stage);
            if(from==LiftState.Who.WATCH)assertEquals(OK,t.run(WatchPackets.PAUSE,0,0));
            else t.r.s.act(new LiftIntent(LiftIntent.Kind.PAUSE,from,-1,0,0,null));
            t.r.m.stuck=false;t.r.off();t.r.run(1000);
            assertEquals(from.name(),Stage.PAUSED,t.r.v.stage);
            assertEquals(LiftState.Phase.NEUTRAL,t.r.m.phase);
            assertEquals(1,t.r.v.reps);
        }
    }

    @Test public void theWristShowsTheWorkout() throws Exception {
        Table t=solo();
        Live l=t.live();
        assertTrue(l.open && l.known && l.mayChange && !l.paused && !l.on && !l.lifting && !l.bar);
        assertEquals(1,l.people);assertEquals("nobody else is here",0,l.turn);assertEquals(1,l.mode);
        assertEquals(t.r.v.weight/10.0,l.weight,0);assertEquals(5,l.low,0);assertEquals(100,l.high,0);
        assertEquals(t.r.v.turn.name,l.move);
        t.r.m.weightOn();t.r.run(500);
        l=t.live();
        assertTrue(l.on && l.lifting && !l.mayChange);
        t.r.off();
        t.r.act(LiftIntent.Kind.PAUSE);
        assertTrue(t.live().paused && t.live().open);
        t.r.act(LiftIntent.Kind.FINISH);
        l=t.live();
        assertFalse("the watch ends its workout too",l.open);assertEquals(0,l.people);
        assertFalse(new WatchDesk().picture(1000,MusicNow.NOTHING,0).open);
    }
    @Test public void endQuestionCoversTheDialEvenWhenAlreadyRacked() throws Exception {
        Table t=solo();
        Live before=t.live();
        assertEquals(1,before.eligible);
        t.desk.cover(true);
        Live hidden=t.live();
        assertNotEquals(before.generation,hidden.generation);
        assertEquals(0,hidden.eligible);
        assertEquals(NOT_NOW,t.run(WatchPackets.WEIGHT,0,1));
        assertEquals(NOT_NOW,t.run(WatchPackets.SET_WEIGHT,0,80));
        assertEquals(OK,t.run(WatchPackets.WEIGHT,0,0));
        t.desk.cover(false);
        assertEquals(1,t.live().eligible);
        assertNotEquals(hidden.generation,t.live().generation);
        t.desk.cover(true);
        assertEquals(OK,t.run(WatchPackets.PAUSE,0,0));
        assertEquals(OK,t.run(WatchPackets.END,0,0));
    }
    @Test public void aBarIsShownAndSetInTotalPounds() throws Exception {
        Table t=new Table(1,row("a","bar",5,0));
        assertTrue(t.live().bar);assertEquals(10,t.live().low,0);assertEquals(200,t.live().high,0);
        assertEquals(OK,t.run(WatchPackets.SET_WEIGHT,0,2*90));
        assertEquals("90 lb on the wrist, 45 a side",450,t.r.v.turn.spec.base);assertEquals(90,t.live().weight,0);
        assertTrue(t.r.motor().endsWith("450]"));
    }
    @Test public void theWristSetsTheWeightBetweenSetsOnly() throws Exception {
        Table t=solo();
        assertEquals(OK,t.run(WatchPackets.SET_WEIGHT,0,85));
        assertEquals(42,t.r.v.turn.spec.base/10);assertEquals(t.r.v.weight/10.0,t.live().weight,0);
        assertEquals(LiftState.Phase.READY,t.r.m.phase);assertEquals(t.r.v.turn.spec.base,t.r.m.spec.base);
        assertEquals("far too much is cut to the most this trainer gives",OK,t.run(WatchPackets.SET_WEIGHT,0,700));
        assertEquals(1000,t.r.v.turn.spec.base);
        for(int no:new int[]{0,801,65535})assertEquals(NOT_NOW,t.run(WatchPackets.SET_WEIGHT,0,no));
        t.run(WatchPackets.SET_WEIGHT,0,60);
        t.r.m.weightOn();t.r.run(500);
        assertEquals(NOT_NOW,t.run(WatchPackets.SET_WEIGHT,0,80));
        assertEquals(300,t.r.m.spec.base);
        t.r.off();
    }
    /** The wrist still shows the last movement for a moment. Its number must not land on the next one. */
    @Test public void rightAfterAnotherMovementNoWeightIsTaken() throws Exception {
        Table t=new Table(1,row("a","press",5,0),row("c","bar",5,0));
        t.r.act(LiftIntent.Kind.NEXT);t.r.run(500);
        assertEquals("bar",t.r.v.turn.movementId);
        assertEquals(NOT_NOW,t.run(WatchPackets.SET_WEIGHT,0,100));
        t.r.run(1600);
        assertEquals(OK,t.run(WatchPackets.SET_WEIGHT,0,100));
    }
    @Test public void weightComesOnFromTheWristWhereTheDialCouldTurnItOn() throws Exception {
        Table t=solo();
        t.r.motor();
        assertEquals(OK,t.run(WatchPackets.WEIGHT,0,1));
        assertTrue(t.r.m.on && t.live().on);assertEquals("[on 1 WATCH]",t.r.motor());assertEquals(Stage.LIFTING,t.r.v.stage);
        assertEquals("it is on already",OK,t.run(WatchPackets.WEIGHT,0,1));assertEquals("[]",t.r.motor());
        assertEquals(OK,t.run(WatchPackets.WEIGHT,0,0));assertFalse(t.r.m.on);
        assertEquals("the press was meant to take off what had just gone off",NOT_NOW,t.run(WatchPackets.WEIGHT,0,1));assertFalse(t.r.m.on);
        t.r.run(1500);
        assertEquals(OK,t.run(WatchPackets.WEIGHT,0,1));assertTrue(t.r.m.on);
        t.r.off();
    }
    /** The warm-up set moved on to the heavy one, or the partner turned the dial: the wrist may still show what was before. */
    @Test public void theWristTurnsOnOnlyWhatItShows() throws Exception {
        Table t=solo();
        t.r.act(LiftIntent.Kind.NEXT);
        for(int i=0;i<40 && !t.r.v.mayTurnOn;i++)t.r.run(50);
        assertEquals("the same movement, another set","press",t.r.v.turn.movementId);assertTrue(t.r.v.mayTurnOn);
        assertEquals(NOT_NOW,t.run(WatchPackets.WEIGHT,0,1));assertFalse(t.r.m.on);
        t.r.run(1600);
        t.r.s.act(LiftIntent.screen(LiftIntent.Kind.STEP_WEIGHT,50));
        for(int i=0;i<40 && !t.r.v.mayTurnOn;i++)t.r.run(50);
        assertTrue(t.r.v.mayTurnOn);
        assertEquals("another weight on the screen",NOT_NOW,t.run(WatchPackets.WEIGHT,0,1));assertFalse(t.r.m.on);
        t.r.run(1600);
        assertEquals(OK,t.run(WatchPackets.SET_WEIGHT,0,70));
        for(int i=0;i<40 && !t.r.v.mayTurnOn;i++)t.r.run(50);
        assertEquals("its own number is on the wrist already",OK,t.run(WatchPackets.WEIGHT,0,1));
        assertTrue(t.r.m.on);assertEquals(350,t.r.m.spec.base);
        t.r.off();
    }
    @Test public void noWeightFromTheWristAtAnyOtherMoment() throws Exception {
        Table t=new Table(1,row("a","press",5,0),LiftPlanTest.row("p",LiftPlanTest.REST,0,30),row("c","bar",5,0),row("f","plank",0,20));
        t.r.act(LiftIntent.Kind.PAUSE);
        assertEquals("in a pause",NOT_NOW,t.run(WatchPackets.WEIGHT,0,1));
        t.r.act(LiftIntent.Kind.RESUME);t.r.run(500);
        t.front=false;assertEquals("another app in front",NOT_NOW,t.run(WatchPackets.WEIGHT,0,1));t.front=true;
        t.r.v.mayTurnOn=false;t.r.v.blocked="Lock the arms";
        assertEquals("the trainer is not ready",NOT_NOW,t.run(WatchPackets.WEIGHT,0,1));
        assertEquals("and the screen says why","[Lock the arms]",t.said.toString());t.r.run(500);
        t.r.set(5);t.r.run(200);
        for(int i=0;i<60 && t.r.v.stage!=Stage.REST;i++)t.r.run(200);
        assertEquals("the dial shows the next set already",Stage.REST,t.r.v.stage);assertTrue(t.live().known);
        assertEquals(NOT_NOW,t.run(WatchPackets.WEIGHT,0,1));
        t.r.act(LiftIntent.Kind.NEXT);t.r.run(300);t.r.act(LiftIntent.Kind.NEXT);t.r.run(300);
        assertEquals("plank",t.r.v.turn.movementId);
        assertEquals("nothing to load on the floor",NOT_NOW,t.run(WatchPackets.WEIGHT,0,1));
        t.r.act(LiftIntent.Kind.BACK);t.r.act(LiftIntent.Kind.BACK);t.r.run(500);
        assertEquals("bar",t.r.v.turn.movementId);assertTrue(t.r.v.mayTurnOn);
        assertEquals("the wrist may still show the movement before",NOT_NOW,t.run(WatchPackets.WEIGHT,0,1));
        t.r.run(1600);assertEquals(OK,t.run(WatchPackets.WEIGHT,0,1));assertTrue(t.r.m.on);
        t.r.off();
        t.r.m.trouble(LiftState.Phase.FAULT,"Trainer error");t.r.run(2500);
        assertEquals(NOT_NOW,t.run(WatchPackets.WEIGHT,0,1));assertFalse(t.r.m.on);
        // An old wish that comes through after the set has changed: the session looks at the turn it was made for.
        Table u=solo();
        int old=u.r.v.token;
        u.r.act(LiftIntent.Kind.NEXT);u.r.run(3000);assertTrue(u.r.v.mayTurnOn);
        u.r.s.act(new LiftIntent(LiftIntent.Kind.ON,LiftState.Who.WATCH,0,old,0,null));u.r.run(300);
        assertFalse(u.r.m.on);
    }
    @Test public void theEndOnTheWristEndsTheWorkoutAndKeepsEverySet() throws Exception {
        Table t=solo();
        t.r.set(5);t.r.run(300);t.r.m.weightOn();t.r.run(2000);t.r.m.rep();t.r.run(2000);t.r.m.rep();t.r.motor();t.r.log();
        assertEquals(OK,t.run(WatchPackets.END,0,0));
        assertFalse("weight goes off first",t.r.m.on);assertTrue(t.r.motor().startsWith("[off WATCH"));
        assertEquals(Stage.FINISHED,t.r.v.stage);assertFalse(t.live().open);
        assertEquals("both sets are kept",2,t.r.v.turns.stream().filter(x->!x.parts.isEmpty()).count());
        assertTrue(t.r.log().contains("finish 0 null"));
        assertEquals(NO_WORKOUT,t.run(WatchPackets.END,0,0));
        t=solo();
        assertEquals("nothing lifted",OK,t.run(WatchPackets.END,0,0));assertTrue(t.r.log().contains("finish 0 NoCompletedSets"));
        t=solo();
        t.r.m.trouble(LiftState.Phase.FAULT,"Trainer error");t.r.run(200);
        assertEquals("also with the red page up",OK,t.run(WatchPackets.END,0,0));assertEquals(Stage.FINISHED,t.r.v.stage);
        assertEquals("a wearer who is not here",NO_WORKOUT,solo().run(WatchPackets.END,1,0));
    }
    @Test public void withAPartnerTheEndIsOnlyOnesOwn() throws Exception {
        Table t=pair();
        int first=t.r.v.lifter,mine=t.expectedSlot(first);
        t.r.m.weightOn();t.r.run(2000);t.r.m.rep();
        assertEquals("the partner goes home in the middle of my set",OK,t.run(WatchPackets.END,1-mine,0));
        assertTrue("and my weight stays on",t.r.m.on);assertTrue(t.live().open);assertEquals(1<<mine,t.live().people);
        assertTrue(t.r.log().contains("finish "+(1-first)));
        assertEquals(NO_WORKOUT,t.run(WatchPackets.END,1-mine,0));
        assertEquals(OK,t.run(WatchPackets.END,mine,0));
        assertFalse(t.r.m.on);assertEquals(Stage.FINISHED,t.r.v.stage);
        t=pair();first=t.r.v.lifter;mine=t.expectedSlot(first);
        t.r.m.weightOn();t.r.run(500);
        assertEquals(OK,t.run(WatchPackets.END,mine,0));t.r.run(6000);
        assertFalse(t.r.m.on);assertTrue("the other one goes on",t.live().open);assertEquals(1-first,t.r.v.lifter);
    }
    @Test public void eitherWatchTakesTheWeightOffAnyTime() throws Exception {
        Table t=pair();
        int mine=t.expectedSlot(t.r.v.lifter);
        for(int who:new int[]{mine,1-mine}) {
            t.r.m.weightOn();t.r.run(2000);t.r.m.rep();
            assertEquals(OK,t.run(WatchPackets.WEIGHT,who,0));
            assertFalse(t.r.m.on);
        }
        t.r.m.weightOn();t.r.run(500);t.front=false;
        assertEquals("also with another app in front",OK,t.run(WatchPackets.WEIGHT,mine,0));
        assertFalse(t.r.m.on);
        assertEquals(OK,t.run(WatchPackets.PAUSE,mine,0));
        assertEquals(Stage.PAUSED,t.r.v.stage);
    }
    @Test public void theWeightBelongsToTheOneWhoseSetItIs() throws Exception {
        Table t=pair();
        int mine=t.expectedSlot(t.r.v.lifter);
        assertEquals("lifter 0 wears watch 1",1,mine);
        assertEquals(1<<mine,t.live().turn);assertEquals(3,t.live().people);
        assertEquals(PARTNERS_SET,t.run(WatchPackets.SET_WEIGHT,1-mine,80));
        assertEquals(PARTNERS_SET,t.run(WatchPackets.WEIGHT,1-mine,1));assertFalse(t.r.m.on);
        assertEquals(OK,t.run(WatchPackets.SET_WEIGHT,mine,80));
        assertEquals("pause is for both",OK,t.run(WatchPackets.PAUSE,1-mine,0));
        assertEquals(Stage.PAUSED,t.r.v.stage);
        assertEquals(OK,t.run(WatchPackets.RESUME,mine,0));
        t.r.act(LiftIntent.Kind.LEAVE,0);t.r.run(6000);
        assertEquals("the one who left is off the list",1<<(1-mine),t.live().people);assertEquals(0,t.live().turn);
        assertEquals(NO_WORKOUT,t.run(WatchPackets.PAUSE,mine,0));
        assertEquals(NO_WORKOUT,t.run(WatchPackets.ENERGY,mine,50));
        assertEquals(OK,t.run(WatchPackets.PAUSE,1-mine,0));
    }
    @Test public void pauseResumeNextAndBack() throws Exception {
        Table t=solo();
        assertEquals("READY a:0",t.r.at());
        assertEquals(OK,t.run(WatchPackets.PAUSE,0,0));assertEquals(Stage.PAUSED,t.r.v.stage);
        assertEquals("twice does no harm",OK,t.run(WatchPackets.PAUSE,0,0));assertEquals(Stage.PAUSED,t.r.v.stage);
        assertEquals(OK,t.run(WatchPackets.RESUME,0,0));assertEquals("READY a:0",t.r.at());
        assertEquals(OK,t.run(WatchPackets.RESUME,0,0));
        assertEquals(OK,t.run(WatchPackets.NEXT,0,0));
        String second=t.r.at();
        assertNotEquals("READY a:0",second);
        assertEquals("nothing done here yet: to the set before",OK,t.run(WatchPackets.BACK,0,0));assertTrue(t.r.at(),t.r.at().endsWith("a:0"));
        t.r.run(6000);
        t.r.m.weightOn();for(int i=0;i<2;i++){t.r.run(2000);t.r.m.rep();}t.r.off();
        assertEquals("begun: this set again",OK,t.run(WatchPackets.BACK,0,0));
        assertTrue(t.r.at(),t.r.at().endsWith("a:0"));assertEquals(0,t.r.v.reps);
        t.r.m.weightOn();t.r.run(500);
        assertEquals("weight goes off first",OK,t.run(WatchPackets.NEXT,0,0));
        assertFalse(t.r.m.on);
    }
    @Test public void afterTroubleSomebodyHasToLookAtTheScreen() throws Exception {
        Table t=solo();
        t.r.m.trouble(LiftState.Phase.FAULT,"Weight could not be set. Tap to try again");t.r.run(200);
        assertEquals(Stage.TROUBLE,t.r.v.stage);assertTrue(t.live().paused);
        for(int c:new int[]{WatchPackets.RESUME,WatchPackets.NEXT,WatchPackets.BACK})assertEquals(FAILED,t.run(c,0,0));
        assertEquals(NOT_NOW,t.run(WatchPackets.SET_WEIGHT,0,80));
        assertEquals(Stage.TROUBLE,t.r.v.stage);
        assertEquals(OK,t.run(WatchPackets.WEIGHT,0,0));
        assertEquals("it stands still already",OK,t.run(WatchPackets.PAUSE,0,0));assertEquals(Stage.TROUBLE,t.r.v.stage);
        t.r.s.act(new LiftIntent(LiftIntent.Kind.PAUSE,LiftState.Who.APP,-1,0,0,null));t.r.run(100);
        assertEquals(FAILED,t.run(WatchPackets.RESUME,0,0));assertEquals(Stage.PAUSED,t.r.v.stage);assertEquals(LiftSession.TAP_THERE,t.r.v.notice);
    }
    @Test public void withoutAWorkoutOrAsAGuest() throws Exception {
        WatchDesk d=new WatchDesk();
        WatchDesk.Music m=k->true;
        Table t=solo();
        for(int c:new int[]{1,2,3,4,5,6,12})assertEquals(NO_WORKOUT,d.run(new Command(c,0,0),t,m,0));
        assertEquals("music needs no workout",OK,d.run(new Command(WatchPackets.MUSIC_NEXT,0,0),null,m,0));
        for(int c:new int[]{0,13,200})assertEquals(UNKNOWN,d.run(new Command(c,0,0),t,m,0));
        for(int c=1;c<=6;c++)assertEquals("this wearer does not lift",NO_WORKOUT,t.run(c,1,0));
        assertEquals("nor does a wearer nobody knows",NO_WORKOUT,t.run(WatchPackets.PAUSE,7,0));
        for(int c=7;c<=10;c++){t.phone=c>8;assertEquals(c>8?OK:FAILED,t.run(c,0,0));}
        assertEquals("[7, 8, 9, 10]",t.music.toString());
    }
    @Test public void heartRateAndCaloriesReachTheJournalOfTheRightLifter() throws Exception {
        Table t=pair();
        t.r.log();
        t.desk.heart(1,121,0,t);t.desk.heart(0,99,0,t);t.desk.heart(5,99,0,t);
        assertEquals("[heart 0 121, heart 1 99]",t.r.log());
        assertEquals(OK,t.run(WatchPackets.ENERGY,0,57));assertEquals(OK,t.run(WatchPackets.ENERGY,1,64));
        assertEquals("answered, and not kept",OK,t.run(WatchPackets.ENERGY,1,6000));
        assertEquals("[1 57.0, 0 64.0]",t.energy.toString());
    }
    @Test public void theLastThreeAreFelt() throws Exception {
        Table t=new Table(1,row("a","press",5,0),row("h","press",0,10),row("b","press",5,0));
        t.r.m.weightOn();for(int i=0;i<5;i++){t.r.run(2000);t.r.m.rep();}
        assertEquals("[[0, 2, 1], [0, 1, 1], [0, 0, 1]]",t.taps.toString());
        t.r.off();t.taps.clear();
        t.r.run(6000);
        assertEquals("h",t.r.v.turn.setId);
        t.r.m.weightOn();t.r.run(12000);t.r.off();
        assertEquals("a hold: with 3, 2 and 1 second to go","[[1, 2, 1], [1, 1, 1], [1, 0, 1]]",t.taps.toString());
    }
    @Test public void aRestIsCountedAndStopsInAPause() throws Exception {
        Table t=new Table(1,row("a","press",5,0),LiftPlanTest.row("p",LiftPlanTest.REST,0,30),row("b","press",5,0));
        t.r.set(5);t.r.run(200);
        for(int i=0;i<60 && t.r.v.stage!=Stage.REST;i++)t.r.run(200);
        assertEquals(Stage.REST,t.r.v.stage);
        Live l=t.live();
        assertTrue(l.rest>0 && !l.frozen);assertEquals(t.r.v.clockEndsMs,l.restEnds);
        assertEquals("the number for the next set can be turned already",OK,t.run(WatchPackets.SET_WEIGHT,0,70));
        t.r.run(5000);
        long left=t.r.v.clockEndsMs-t.r.now;
        assertEquals(OK,t.run(WatchPackets.PAUSE,0,0));
        l=t.live();
        assertTrue(l.frozen);assertEquals(left,l.restLeft,100);
        t.r.run(20000);
        assertEquals(OK,t.run(WatchPackets.RESUME,0,0));
        l=t.live();
        assertTrue(!l.frozen && l.rest>0);assertEquals(left-500,l.restEnds-t.r.now,150);
        t.taps.clear();
        t.r.run(left);
        assertEquals("[[1, 2, 1], [1, 1, 1], [1, 0, 1]]",t.taps.toString());
        assertEquals(0,t.live().rest);
    }

    /** Two watches press everything in every order for a while. Weight comes on by the handles, or by the watch of the one whose set it is,
     *  while the screen offers it and nothing has changed for two seconds. */
    @Test public void noOrderOfWishesTurnsWeightOnUnasked() throws Exception {
        int on=0,off=0,worn=0;
        for(int seed=0;seed<120;seed++) {
            Random x=new Random(seed);
            Table t=seed%2==0?pair():new Table(1,row("a","press",5,0),LiftPlanTest.row("p",LiftPlanTest.REST,0,20),row("c","bar",5,0),row("f","plank",0,20),row("b","press",8,0));
            long wentOff=-10000;
            for(int i=0;i<400;i++) {
                boolean was=t.r.m.on,may=t.r.v.mayTurnOn;
                int what=1+x.nextInt(11),who=x.nextInt(3),value=x.nextInt(4)==0?0:x.nextInt(300),turn=t.r.v.token,lifter=t.r.v.turn.lifter,answer=t.run(what,who,value);
                if(!was && t.r.m.on) {
                    worn++;
                    assertTrue("weight came on unasked",what==WatchPackets.WEIGHT && value!=0 && answer==OK && may && turn==t.r.v.token);
                    assertEquals("whose set it is",who,t.expectedSlot(lifter));
                    assertTrue("right after an off",t.r.now-wentOff>=WatchDesk.SETTLE_MS);
                }
                if(was && !t.r.m.on)wentOff=t.r.now-500;
                if(t.r.v.stage==Stage.FINISHED)break;
                if(!t.r.m.on && t.r.m.phase==LiftState.Phase.READY && t.r.v.mayTurnOn && x.nextInt(3)==0){t.r.m.weightOn();on++;}
                if(t.r.m.on && x.nextInt(2)==0){t.r.run(1500);if(t.r.m.on)t.r.m.rep();}
                t.r.run(x.nextInt(3000)/100*100);
            }
            if(t.r.motor().contains("off WATCH"))off++;
        }
        assertTrue("weight was on "+on+" times by the handles, "+worn+" by a wrist, taken off from the wrist in "+off+" of 120 rounds",on>500 && worn>20 && off>60);
    }

    /** The whole way: two watches in the made-up air, their bytes, the hub, the real session, and back to both wrists. */
    @Test public void fromOneWristThroughTheSessionToBothWrists() throws Exception {
        Table t=pair();
        WatchHubTest.World w=new WatchHubTest.World(){
            @Override public void command(Command c,WatchHub.Answer a){if(!a.begin(t.desk.generation(),t.desk.sessionId()))return;try{int s=t.run(c.what,c.wearer,c.value);later(()->a.send(s),10);}catch(Exception e){throw new AssertionError(e);}}
            @Override public void heart(int wearer,int bpm){t.desk.heart(wearer,bpm,0,t);}
        };
        WatchHubTest.Air air=new WatchHubTest.Air(w);
        WatchHub hub=air.hub=new WatchHub(w,air);
        hub.ready();hub.show(t.live());
        new WatchModel(air,"A",0);new WatchModel(air,"B",1);
        w.run(4000);
        assertEquals("0 020103",air.read("A",WatchPackets.STATE_OUT,0));
        assertTrue(t.r.log().contains("heart 0 101"));
        String[] asked={"040101a000","0402010000","0402010100","0402000100","0403000000","0404000000","0406010000","0405010000","0407000000","040b015500"};
        String[] answer={"0 ","0 ",NOT_NOW+" ",NOT_NOW+" ","0 ","0 ","0 ","0 ",FAILED+" ","0 "};
        for(int i=0;i<asked.length;i++) {
            String from=asked[i].substring(4,6).equals("00")?"A":"B";
            assertEquals(asked[i],answer[i],air.write(from,WatchPackets.COMMAND_IN,WatchPacketsTest.bytes(asked[i])));
            if(i==2){
                assertFalse("an unproved ON cannot load",t.r.m.on);
                t.r.m.weightOn();t.r.run(500);       // local handle, then the same state on both wrists
            }
            hub.show(t.live());w.run(600);
            String a=air.read("A",WatchPackets.LIVE_OUT,0),b=air.read("B",WatchPackets.LIVE_OUT,0);
            assertEquals("both wrists show the same",a,b);
            if(i==0){byte[] l=WatchPacketsTest.bytes(a.substring(2));assertEquals("80 lb",160,l[4]&255);}
            assertEquals(asked[i],i==2 || i==3,t.r.m.on);
            if(i==2)assertEquals("weight on",8,WatchPacketsTest.bytes(a.substring(2))[1]&8);
            if(i==4)assertEquals("paused",2,WatchPacketsTest.bytes(a.substring(2))[1]&2);
        }
        assertEquals("[0 85.0]",t.energy.toString());
        t.r.act(LiftIntent.Kind.FINISH);hub.show(t.live());w.run(600);
        assertTrue(air.told.contains("A 3 020000") && air.told.contains("B 3 020000"));
        assertEquals(NO_WORKOUT+" ",air.write("A",WatchPackets.COMMAND_IN,WatchPacketsTest.bytes("0406000000")));
    }
}
