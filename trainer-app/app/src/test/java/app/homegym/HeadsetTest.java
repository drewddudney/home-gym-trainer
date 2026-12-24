package app.homegym;

import android.content.SharedPreferences;
import org.junit.Before;
import org.junit.Test;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import static org.junit.Assert.*;

/** Headphones never cost a watch its link, and everything that does not work ends in a sentence. */
public class HeadsetTest {
    private static final String STUDIO="1",EARBUDS="2",OLD="3";
    private long clock=1000000;
    private String mark="";
    private HeadsetJoin.Around around=HeadsetJoin.Around.NOTHING;
    private final FakeHeadset air=new FakeHeadset(()->clock);
    private final HeadsetJoin.Mark paper=new HeadsetJoin.Mark() {
        public String read(){return mark;}
        public void write(String s){mark=s;}
    };
    private HeadsetJoin join=new HeadsetJoin(air,paper);
    @Before public void around() {
        air.air.add(new FakeHeadset.Set(STUDIO,"Studio",HeadsetList.Kind.HEADPHONES));
        air.air.add(new FakeHeadset.Set(EARBUDS,"Earbuds",HeadsetList.Kind.HEADPHONES));
        air.air.add(new FakeHeadset.Set(OLD,"Old ones",HeadsetList.Kind.HEADPHONES));
        air.pairedBefore("Old ones");
    }
    /** Looks twice a second, as HeadsetDesk does, until it is over or the time is up. Seconds passed. */
    private double run(double seconds) {
        long from=clock;
        while(join.step!=HeadsetJoin.Step.IDLE && clock-from<seconds*1000){clock+=500;join.tick(around,clock);}
        return (clock-from)/1000.;
    }
    private void idle(double seconds){for(int i=0;i<seconds*2;i++){clock+=500;join.tick(around,clock);}}
    private void watches(int n,boolean workout){around=new HeadsetJoin.Around(n,n,workout);}
    private int count(String call){int n=0;for(String c:air.calls)if(c.equals(call))n++;return n;}
    private HeadsetPort.Link link(String who){return HeadsetList.find(air.devices(),who).link;}

    // ---- what is listed

    @Test public void onlyThingsToListenWith() {
        int[] ears={0x404,0x408,0x418},speakers={0x414,0x41c,0x428};
        for(int d:ears)assertEquals(HeadsetList.Kind.HEADPHONES,HeadsetList.kind(d,false));
        for(int d:speakers)assertEquals(HeadsetList.Kind.SPEAKER,HeadsetList.kind(d,false));
        assertEquals(HeadsetList.Kind.CAR,HeadsetList.kind(0x420,true));
        int[] never={0x704,0x700,0x20c,0x204,0x200,0x104,0x10c,0x500,0x540,0x410,0x424,0x43c,0x1f00,0};
        for(int d:never)assertNull(Integer.toHexString(d),HeadsetList.kind(d,false));    // wrist watch, phones, computers, keyboard, microphone, TV, nothing
        assertNull("a phone plays sound too",HeadsetList.kind(0x20c,true));
        assertNull("and a computer",HeadsetList.kind(0x10c,true));
        assertNull("and a TV",HeadsetList.kind(0x43c,true));
        assertEquals("a speaker that does not say what it is",HeadsetList.Kind.SPEAKER,HeadsetList.kind(0x1f00,true));
    }
    @Test public void theConnectedOneIsFirstAndTheNamelessLast() {
        air.air.add(new FakeHeadset.Set("4","",HeadsetList.Kind.SPEAKER));
        air.set("Studio").bond=HeadsetPort.Bond.PAIRED;air.set("Studio").link=HeadsetPort.Link.LINKED;
        for(FakeHeadset.Set s:air.air)s.found=true;
        List<HeadsetList.Row> r=HeadsetList.rows(air.devices());
        assertEquals("[Studio/HEADPHONES/PAIRED/LINKED, Old ones/HEADPHONES/PAIRED/AWAY, Earbuds/HEADPHONES/NEW/AWAY, Speaker without a name/SPEAKER/NEW/AWAY]",r.toString());
        assertEquals("Headphones  ·  Connected",r.get(0).words());
        assertEquals("Headphones  ·  Paired",r.get(1).words());
        assertEquals("Speaker  ·  New",r.get(3).words());
    }

    @Test public void newOnesStayWhereTheyWereFound() {
        air.air.add(new FakeHeadset.Set("4","Another",HeadsetList.Kind.SPEAKER));
        air.set("Studio").found=true;air.set("Another").found=true;
        assertEquals("[Old ones/HEADPHONES/PAIRED/AWAY, Studio/HEADPHONES/NEW/AWAY, Another/SPEAKER/NEW/AWAY]",HeadsetList.rows(air.devices()).toString());
    }

    // ---- searching

    @Test public void openingThePageRespectsMusicAndPhoneLinks() {
        air.music=true;
        join.opened(around,0,clock);
        air.music=false;
        join.opened(around,2,clock);
        watches(2,false);
        join.opened(around,0,clock);
        assertEquals(0,count("search"));
        watches(0,false);
        join.opened(around,0,clock);
        assertEquals(1,count("search"));
        run(9);
        air.music=true;
        join.search(around,clock);
        assertEquals(2,count("search"));
    }

    @Test public void aSearchEndsAfterEightSeconds() {
        join.search(around,clock);
        assertEquals(HeadsetJoin.Step.SEARCHING,join.step);
        double s=run(60);
        assertEquals(8,s,.5);
        assertFalse("it does not go on in Android",air.searching());
        assertEquals("",join.news);
        assertEquals(3,air.devices().size());
        join.search(around,clock);run(60);
        assertEquals("the same ones again: they are there","",join.news);
        idle(120);
        assertEquals("never again by itself",2,count("search"));
    }
    @Test public void nothingFoundIsSaid() {
        for(FakeHeadset.Set s:air.air)s.mode=false;
        join.search(around,clock);run(60);
        assertTrue(join.news,join.news.startsWith("Nothing new was found."));
    }
    @Test public void aSearchStopsWhenAWatchDropsOut() {
        watches(2,false);
        join.search(around,clock);
        idle(2);
        assertEquals(HeadsetJoin.Step.SEARCHING,join.step);
        around=new HeadsetJoin.Around(2,1,false);              // the hub still expects it back and counts it
        idle(.5);
        assertEquals(HeadsetJoin.Step.IDLE,join.step);
        assertFalse(air.searching());
        assertTrue(join.news,join.news.startsWith("A watch dropped out"));
    }
    @Test public void noSearchWithAWorkoutOpen() {
        watches(0,true);
        join.search(around,clock);
        assertEquals(HeadsetJoin.Step.IDLE,join.step);
        assertEquals(0,count("search"));
        assertEquals("New headphones can be added when no workout is open.",join.news);
        watches(0,false);
        join.search(around,clock);
        watches(0,true);                                       // one is opened meanwhile, from a watch
        idle(.5);
        assertEquals(HeadsetJoin.Step.IDLE,join.step);assertFalse(air.searching());
    }
    @Test public void closingThePageEndsWhatItDid() {
        join.search(around,clock);idle(2);join.closed();
        assertEquals(HeadsetJoin.Step.IDLE,join.step);assertFalse(air.searching());
        air.set("Studio").found=true;
        join.connect(STUDIO,around,clock);idle(1);
        assertEquals(HeadsetJoin.Step.PAIRING,join.step);
        join.closed();
        assertEquals(1,count("unpair"));assertEquals(HeadsetJoin.Step.IDLE,join.step);
        join.connect(OLD,around,clock);idle(1);
        assertEquals(HeadsetJoin.Step.CONNECTING,join.step);
        join.closed();
        assertEquals(1,count("disconnect"));assertEquals("",join.news);
        idle(10);
        assertEquals(HeadsetPort.Link.AWAY,link(OLD));
    }

    // ---- pairing and connecting

    @Test public void aNewOneIsPairedAndConnected() {
        join.search(around,clock);idle(3);
        join.connect(STUDIO,around,clock);                     // the search is over then: the fake throws if one goes on
        assertEquals(HeadsetJoin.Step.PAIRING,join.step);
        double s=run(60);
        assertTrue("took "+s,s<8);
        assertTrue(join.good);assertEquals("",join.news);
        assertEquals(HeadsetPort.Link.LINKED,link(STUDIO));
        assertEquals(STUDIO,mark);
        assertTrue(air.heard());
    }
    @Test public void aNewOneOutOfPairingMode() {
        air.set("Studio").found=true;air.set("Studio").mode=false;
        join.connect(STUDIO,around,clock);
        double s=run(60);
        assertTrue("took "+s,s<8);
        assertEquals("“Studio” did not pair. Put it in pairing mode again and hold it near the trainer.",join.news);
        assertEquals("",mark);
    }
    @Test public void noPairingWithAWorkoutOpenButAPairedOneConnects() {
        air.set("Studio").found=true;watches(2,true);
        join.connect(STUDIO,around,clock);
        assertEquals(0,count("pair"));assertEquals("New headphones can be added when no workout is open.",join.news);
        join.connect(OLD,around,clock);run(60);
        assertTrue(join.good);assertEquals(HeadsetPort.Link.LINKED,link(OLD));
    }
    @Test public void theFirstCallMayComeTooEarly() {
        air.early=1;
        join.connect(OLD,around,clock);
        double s=run(60);
        assertTrue(join.good);assertEquals(2,count("connect"));assertTrue("took "+s,s<12);
    }
    @Test public void switchedOffHeadphonesGiveUpInTime() {
        air.set("Old ones").on=false;
        join.connect(OLD,around,clock);
        double s=run(60);
        assertTrue("took "+s,s<=HeadsetJoin.CONNECT_MS/1000.);
        assertEquals("“Old ones” did not answer. Is it switched on, near the trainer, and not connected to a phone?",join.news);
        assertEquals(2,count("connect"));assertEquals("",mark);
    }
    @Test public void aMissingOrRefusedCallIsASentence() {
        air.missing=true;
        join.connect(OLD,around,clock);
        assertEquals(HeadsetJoin.Step.IDLE,join.step);
        assertTrue(join.news,join.news.startsWith("This Android cannot connect headphones from here."));
        air.missing=false;air.refuse=true;
        join.connect(OLD,around,clock);
        double s=run(60);
        assertTrue("took "+s,s<=5);
        assertEquals("Android did not connect “Old ones”. Switch it off and on, and try again.",join.news);
        air.refuse=false;air.ready=false;                      // the sound service does not come
        join.connect(OLD,around,clock);run(60);
        assertEquals("Android did not connect “Old ones”. Switch it off and on, and try again.",join.news);
        air.ready=true;air.refuse=true;
        join.search(around,clock);
        assertTrue(join.news,join.news.startsWith("Android did not start the search."));
        join.disconnect(OLD,clock);
        assertTrue(join.news,join.news.startsWith("Android did not let go"));
        join.forget(OLD);
        assertEquals("Android did not forget “Old ones”.",join.news);
    }
    /** Every call takes the radio for seconds, and the watch needs it to come back. */
    @Test public void aWatchThatDropsOutEndsTheCall() {
        air.set("Old ones").on=false;watches(2,true);
        join.connect(OLD,around,clock);idle(1);
        assertEquals(HeadsetJoin.Step.CONNECTING,join.step);
        around=new HeadsetJoin.Around(2,1,true);idle(.5);
        assertEquals(HeadsetJoin.Step.IDLE,join.step);
        assertEquals(1,count("connect"));assertEquals(1,count("disconnect"));
        assertEquals("A watch dropped out, so “Old ones” was not called any longer. The watch links again by itself.",join.news);
        assertFalse(join.good);
        watches(2,false);air.set("Studio").found=true;
        join.connect(STUDIO,around,clock);idle(1);
        assertEquals(HeadsetJoin.Step.PAIRING,join.step);
        around=new HeadsetJoin.Around(2,1,false);idle(.5);
        assertEquals(HeadsetJoin.Step.IDLE,join.step);assertEquals(1,count("unpair"));
        assertTrue(join.news,join.news.startsWith("A watch dropped out, so “Studio”"));
    }
    @Test public void inAWorkoutTheyAreCalledOnce() {
        air.set("Old ones").on=false;watches(2,true);
        join.connect(OLD,around,clock);
        double s=run(60);
        assertEquals(1,count("connect"));assertTrue("took "+s,s<=8);
        assertTrue(join.news,join.news.startsWith("“Old ones” did not answer."));
    }
    /** Right after pairing Android connects by itself, and refuses a second call. */
    @Test public void aCallThatIsUnderWayIsWaitedFor() {
        air.refuse=true;
        air.set("Old ones").link=HeadsetPort.Link.CALLING;air.set("Old ones").at=clock+5000;
        join.connect(OLD,around,clock);
        double s=run(60);
        assertTrue(join.news,join.good);assertEquals(HeadsetPort.Link.LINKED,link(OLD));
        assertEquals(0,count("connect"));assertTrue("took "+s,s<8);
    }
    @Test public void bluetoothGoesOffInBetween() {
        join.connect(OLD,around,clock);idle(1);
        air.radio=HeadsetPort.Radio.OFF;idle(.5);
        assertEquals(HeadsetJoin.Step.IDLE,join.step);assertEquals("",join.news);
        join.search(around,clock);
        assertEquals("Bluetooth is off.",join.news);
        air.radio=HeadsetPort.Radio.ON;idle(.5);
        join.news="something older";
        air.radio=HeadsetPort.Radio.OFF;idle(.5);
        assertEquals("",join.news);
        join.news="Android could not turn Bluetooth on.";idle(.5);
        assertEquals("what is said while it is off stays","Android could not turn Bluetooth on.",join.news);
        assertEquals("nothing here switches Bluetooth",0,count("on"));
    }
    /** A class that has the calls, one that lacks them, and one that throws. */
    public static class Calls {
        public boolean yes(){return true;}
        public boolean no(){return false;}
        public void nothing(){}
        public boolean throwing(){throw new SecurityException("not for you");}
    }
    @Test public void hiddenCallsNeverThrow() {
        Calls c=new Calls();
        assertEquals(HeadsetPort.Answer.OK,HeadsetAndroid.hidden(Calls.class,c,"yes"));
        assertEquals(HeadsetPort.Answer.OK,HeadsetAndroid.hidden(Calls.class,c,"nothing"));
        assertEquals(HeadsetPort.Answer.REFUSED,HeadsetAndroid.hidden(Calls.class,c,"no"));
        assertEquals(HeadsetPort.Answer.REFUSED,HeadsetAndroid.hidden(Calls.class,c,"throwing"));
        assertEquals(HeadsetPort.Answer.MISSING,HeadsetAndroid.hidden(Calls.class,c,"gone"));
    }

    // ---- letting go, and coming back

    @Test public void letGoByHandItIsNotCalledAgain() {
        join.connect(OLD,around,clock);run(60);
        assertEquals(OLD,mark);
        join.disconnect(OLD,clock);run(60);
        assertTrue(join.good);assertEquals("“Old ones” is disconnected. The sound comes from the trainer again.",join.news);
        assertEquals("",mark);assertFalse(air.heard());
        clock+=3600000;join.woke(around,clock);
        assertEquals(1,count("connect"));
    }
    @Test public void onceAWakeTheLastOneIsCalled() {
        mark=OLD;
        join.woke(around,clock);
        assertEquals(HeadsetJoin.Step.CONNECTING,join.step);
        run(60);
        assertEquals(HeadsetPort.Link.LINKED,link(OLD));assertEquals("silently","",join.news);
        air.power("Old ones",false);idle(1);
        clock+=HeadsetJoin.WOKE_MS;join.woke(around,clock);
        double s=run(60);
        assertTrue("took "+s,s<=8);
        assertEquals("",join.news);assertEquals("one call, not two",2,count("connect"));
        join.woke(around,clock);
        assertEquals("not again within a minute",2,count("connect"));
        assertEquals("still the last one",OLD,mark);
    }
    @Test public void neverByItselfWhileAWatchIsLinkedOrAWorkoutIsOpen() {
        mark=OLD;
        watches(1,false);join.woke(around,clock);
        around=new HeadsetJoin.Around(1,0,false);join.woke(around,clock);      // away for a moment: it is calling just now
        watches(0,true);join.woke(around,clock);
        assertEquals(0,count("connect"));
        watches(0,false);air.set("Old ones").on=false;join.woke(around,clock);
        assertEquals(1,count("connect"));
        idle(1);watches(1,false);idle(.5);                     // a watch comes while it is calling
        assertEquals(HeadsetJoin.Step.IDLE,join.step);assertEquals(1,count("disconnect"));assertEquals("",join.news);
    }
    @Test public void headphonesThatComeByThemselvesAreRemembered() {
        air.power("Old ones",true);idle(1);
        assertEquals(OLD,mark);assertTrue(air.calls.isEmpty());
        air.power("Old ones",false);idle(1);
        assertFalse(air.heard());assertEquals("they may come back",OLD,mark);
    }
    @Test public void forgotten() {
        join.connect(OLD,around,clock);run(60);
        join.forget(OLD);
        assertTrue(join.good);assertEquals("“Old ones” is forgotten. To use it again, pair it again.",join.news);
        assertEquals("",mark);assertNull(HeadsetList.find(air.devices(),OLD));
    }

    // ---- the volume follows

    private int room=12,ears=15;
    private boolean on;
    private final VolumeSync.Device tablet=new VolumeSync.Device() {     // as Android: a level for each output
        public int steps(){return 15;}
        public int step(){return on?ears:room;}
        public void step(int v){if(on)ears=v;else room=v;}
        @Override public boolean ears(){return on;}
    };
    @Test public void headphonesHaveALevelOfTheirOwn() {
        SharedPreferences prefs=new AroundTest.Prefs();
        VolumeSync v=new VolumeSync(tablet,prefs);
        v.person("a");
        v.move(VolumeSync.OVERALL,80,true);
        on=true;v.moved();
        assertEquals("never loud the first time",40,v.percent(VolumeSync.OVERALL));
        v.move(VolumeSync.OVERALL,60,true);
        assertEquals("the room keeps its own",80,prefs.getInt("a.overall",0));
        on=false;v.moved();
        assertEquals(80,v.percent(VolumeSync.OVERALL));
        ears=15;on=true;v.moved();
        assertEquals("as a left it",60,v.percent(VolumeSync.OVERALL));
        v.person("b");
        assertEquals("b never chose: not as loud as a",40,v.percent(VolumeSync.OVERALL));
        v.person("a");
        assertEquals(60,v.percent(VolumeSync.OVERALL));
        assertEquals(12,room);
    }
    /** The room is silent while headphones are on: the level of who signed in meanwhile is set when they come off. */
    @Test public void whoeverSignedInHasTheRoomAfterwards() {
        VolumeSync v=new VolumeSync(tablet,new AroundTest.Prefs());
        v.person("b");v.move(VolumeSync.OVERALL,20,true);
        v.person("a");v.move(VolumeSync.OVERALL,80,true);
        on=true;v.moved();v.person("b");
        assertEquals(12,room);
        on=false;v.moved();
        assertEquals(20,v.percent(VolumeSync.OVERALL));assertEquals(3,room);
        room=9;on=true;v.moved();on=false;v.moved();
        assertEquals("nobody new: the room is left alone",9,room);
    }
    @Test public void quietHeadphonesStayQuiet() {
        VolumeSync v=new VolumeSync(tablet,new AroundTest.Prefs());
        ears=2;on=true;v.moved();
        assertEquals(2,ears);
        on=false;v.moved();
        assertEquals(12,room);
    }

    // ---- restart and power off: what the page says

    @Test public void restartAnswers() {
        assertNull(PowerRequest.after("TAKEN afterMs=300",""));
        assertEquals(PowerRequest.NO_HELPER,PowerRequest.after("NO_HELPER",""));
        assertEquals(PowerRequest.WEIGHT,PowerRequest.after("REFUSED ON racked=false",PowerRequest.WEIGHT));
        assertEquals(PowerRequest.WEIGHT,PowerRequest.after("TAKEN_BACK ON",PowerRequest.WEIGHT));
        assertTrue(PowerRequest.after("WRITE_FAILED",PowerRequest.WEIGHT).contains("could not store"));
    }
    @Test public void everyFileHasANameOfItsOwn() {
        Set<String> names=new TreeSet<>();
        for(String s:new String[]{SleepRequest.FILE,OldApp.FILE,PowerRequest.RESTART,PowerRequest.OFF})assertTrue(s,names.add(s));
    }
}
