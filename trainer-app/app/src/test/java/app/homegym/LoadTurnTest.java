package app.homegym;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import static org.junit.Assert.*;

public class LoadTurnTest {
    private static final LoadSpec PLAIN=new LoadSpec(300,0,0,0,LoadSpec.SPOTTER),OTHER=new LoadSpec(205,0,50,0,LoadSpec.SPOT_OFF),
            ECC=new LoadSpec(540,135,0,0,LoadSpec.SPOT_OFF),SPRING=LoadSpec.spring(6,true),ROUNDED=LoadSpec.spring(5,true);

    /** LoadTurn against a pretend board: 50 readings a second, answers after a delay. One step is one millisecond. */
    static class Rig {
        final LoadTurn turn=new LoadTurn(1000);
        final Random random;
        long now=100000,board=7000;
        LoadSpec loaded=new LoadSpec(450,0,0,0,LoadSpec.SPOTTER);      // left behind by somebody
        boolean racked=true,readings=true,dropSettings,dropRacks,dropEngage,ignoreRacks,muteEchoes,holdEngage;
        int rackDelay=15,echoDelay=5,engageDelay=15;
        int racks,settings,engages;
        private boolean lostTurn;
        long seenOff=-1;                                                // first of the racked readings since the last rack
        boolean trouble;                                                 // a fault, or a turn that was lost: nobody has tapped since
        long offSeen=-100000;boolean wasOn;                              // weight with permission went off, as a reading showed it
        int every=20,late;                                               // ms between readings; how long each lies before anybody looks at it
        long seen;                                                       // the newest reading
        long landed;                                                     // the service keeps the order of what it is given
        int hold;                                                        // so many settings are held back in the app: 1 ms later it says so
        int repeats;                                                     // the board says by itself what it holds, so often; ms
        long hangTill;                                                   // the service hangs: what is sent waits in the app and is out of date then
        final List<LoadSpec> sent=new ArrayList<>();
        private final List<long[]> times=new ArrayList<>();
        private final List<Runnable> jobs=new ArrayList<>();

        Rig(Random r){random=r;}
        Rig(){this(null);}
        void at(int in,Runnable r){times.add(new long[]{now+in});jobs.add(r);}
        void act(LoadTurn.Do d) {
            check();
            switch(d) {
                case RACK:racks++;seenOff=-1;if(!dropRacks)at(rackDelay,()->{if(!ignoreRacks)rack(true);});break;
                case SEND_SETTING:
                    settings++;
                    // The rule this class exists for: a setting leaves only on proven weight-off.
                    assertTrue("setting without proof",seenOff>=0 && now-seenOff>=LoadTurn.PROOF_MS);
                    assertTrue("setting on an old reading",now-seen<=60);
                    assertTrue(turn.offProven());assertFalse(turn.allow());
                    LoadSpec s=turn.want();sent.add(s);
                    assertTrue("only five pounds until somebody taps",!trouble || s.neutral());
                    landed=Math.max(landed+1,now+echoDelay);
                    int which=turn.sending();
                    if(hold>0 || now<hangTill){if(hold>0)hold--;settings--;sent.remove(sent.size()-1);at((int)Math.max(1,hangTill-now),()->turn.unsent(which));break;}
                    turn.dispatch(which);at(1,()->turn.gone(which));
                    if(!dropSettings)at((int)(landed-now),()->{
                        loaded=s.held(MotorFixtures.echo(s));
                        if(!muteEchoes){JSONObject e=MotorFixtures.echo(s);at(1,()->act(turn.echo(e,now)));}
                    });break;
                case ENGAGE:
                    engages++;
                    assertEquals(LiftState.Phase.READY,turn.phase());assertTrue(racked || random!=null);
                    assertTrue("not right after weight-off",now-offSeen>=LoadTurn.AFTER_OFF_MS-40);
                    if(!holdEngage)engage(engageDelay);break;
                default:
            }
        }
        void engage(int in) {
            at(in,()->{
                if(!dropEngage)rack(false);
                at(1,()->act(turn.engageLeft(true,now)));
            });
        }
        void rack(boolean r){racked=r;}
        void deliver() {
            for(int i=0;i<times.size();i++)if(times.get(i)[0]<=now) {
                Runnable r=jobs.remove(i);times.remove(i--);r.run();
            }
        }
        void step() {
            now++;board++;
            deliver();
            if(readings && now%every==0) {
                MotorSample s=MotorFixtures.sample(loaded,racked,board,now);
                Runnable look=()->{
                    seen=s.receivedMs;
                    if(!s.racked)seenOff=-1;else if(seenOff<0)seenOff=now;
                    act(turn.sample(s,now));
                };
                if(late>0)at(late,look);else look.run();
            }
            if(now%75==0)act(turn.tick(now));
            if(repeats>0 && now%repeats==0){JSONObject e=MotorFixtures.echo(loaded);at(1,()->act(turn.echo(e,now)));}
        }
        void run(int ms){for(int i=0;i<ms;i++)step();}
        Rig tap(){
            boolean was=turn.phase()==LiftState.Phase.FAULT;LoadTurn.Do d=turn.tapped(now);
            if(was && turn.phase()!=LiftState.Phase.FAULT)trouble=false;
            act(d);return this;
        }
        void check() {
            LiftState.Phase p=turn.phase();
            if(p==LiftState.Phase.FAULT || lostTurn && p==LiftState.Phase.LOST)trouble=true;
            lostTurn=turn.token()!=0;
            if(wasOn && p!=LiftState.Phase.ON)offSeen=now;
            wasOn=p==LiftState.Phase.ON;
            if(turn.allow() && !turn.busy())assertSame(turn.proven(),turn.allowed());
        }
        Rig neutral(){turn.open();act(turn.link(1,now));run(500);assertEquals(LiftState.Phase.NEUTRAL,turn.phase());return this;}
        Rig ready(int token,LoadSpec s){act(turn.prepare(token,s,now));run(400);assertEquals(LiftState.Phase.READY,turn.phase());assertEquals(token,turn.token());return this;}
        Rig rest(){for(int i=0;i<60 && !turn.rested(now);i++)run(20);return this;}
        Rig on(int token){rest();act(turn.on(token,now));run(60);assertEquals(LiftState.Phase.ON,turn.phase());return this;}
        void press(boolean on){rack(!on);}
        void phase(LiftState.Phase p){assertEquals(p,turn.phase());}
    }

    @Test public void connectRacksProvesAndLoadsFivePounds() {
        Rig r=new Rig();r.turn.open();
        r.run(500);r.phase(LiftState.Phase.CONNECTING);
        assertEquals("nothing leaves before status 1",0,r.racks);
        r.racked=false;                                                 // weight left on by a dead app
        r.act(r.turn.link(1,r.now));
        assertEquals(1,r.racks);assertFalse(r.turn.allow());
        r.run(200);assertEquals("no proof yet",0,r.settings);
        r.run(300);r.phase(LiftState.Phase.NEUTRAL);
        assertEquals(1,r.settings);assertEquals(LoadSpec.NEUTRAL,r.sent.get(0));assertEquals(LoadSpec.NEUTRAL,r.loaded);
        assertTrue(r.turn.allow());assertEquals(LoadSpec.NEUTRAL,r.turn.proven());
    }
    @Test public void aTurnIsReadyOnlyWithEchoAndReading() {
        Rig r=new Rig().neutral();
        r.echoDelay=300;r.act(r.turn.prepare(1,ECC,r.now));
        assertFalse(r.turn.allow());r.phase(LiftState.Phase.SETTING);
        r.run(250);r.phase(LiftState.Phase.SETTING);
        r.run(120);r.phase(LiftState.Phase.READY);
        assertEquals("echoed eccentric counts",130,r.turn.proven().ecc);assertEquals(540,r.turn.proven().base);
        assertEquals("racked already, no rack needed",1,r.racks);assertEquals(2,r.settings);
    }
    @Test public void onAndOffByDial() {
        Rig r=new Rig().neutral().ready(1,PLAIN).on(1);
        assertEquals(1,r.engages);
        r.run(3000);r.phase(LiftState.Phase.ON);
        int racks=r.racks;
        r.act(r.turn.off(r.now));
        r.run(40);r.phase(LiftState.Phase.READY);assertTrue(r.racked);
        r.run(300);assertTrue(r.turn.offProven());assertTrue(r.turn.allow());
        assertEquals("one rack is enough when it works",racks+1,r.racks);
        assertFalse("somebody else may be pressing for the same reason",r.turn.rested(r.now));assertEquals(LoadTurn.Do.NOTHING,r.turn.on(1,r.now));
        r.run(700);r.on(1);                                                        // same turn goes on
        assertEquals(2,r.engages);assertEquals(2,r.settings);
    }
    @Test public void onAndOffByHandle() {
        Rig r=new Rig().neutral().ready(3,PLAIN);
        int racks=r.racks;
        for(int i=0;i<3;i++) {
            r.press(true);r.run(1000);r.phase(LiftState.Phase.ON);assertTrue(r.turn.allow());
            r.press(false);r.run(30);r.phase(LiftState.Phase.READY);r.run(500);
        }
        assertEquals("the app sent nothing",racks,r.racks);assertEquals(0,r.engages);
        r.press(true);r.run(1000);r.press(false);r.run(40);
        r.act(r.turn.prepare(4,OTHER,r.now));
        r.run(150);assertEquals("an observed rack needs proof too",2,r.settings);
        r.run(100);r.phase(LiftState.Phase.READY);assertEquals(racks,r.racks);assertEquals(OTHER,r.loaded);
    }
    @Test public void handleOnInEveryForbiddenPhaseIsUndone() {
        // at rest
        Rig r=new Rig().neutral();r.turn.note();
        r.press(true);r.run(100);assertTrue(r.racked);assertEquals(LoadTurn.NOT_YET,r.turn.note());assertEquals("told once","",r.turn.note());
        r.run(500);r.phase(LiftState.Phase.NEUTRAL);assertTrue("the guard need not trip",r.turn.allow());
        // while the setting is on its way
        r.echoDelay=600;r.act(r.turn.prepare(1,PLAIN,r.now));r.run(100);r.phase(LiftState.Phase.SETTING);
        r.press(true);r.run(60);assertTrue(r.racked);assertFalse(r.turn.allow());
        r.echoDelay=5;r.run(1500);r.phase(LiftState.Phase.READY);assertEquals(PLAIN,r.loaded);
        // in a fault
        r.act(r.turn.fault("x",false,r.now));r.run(500);
        r.press(true);r.run(60);assertTrue(r.racked);r.run(300);r.phase(LiftState.Phase.FAULT);
        // lost, then back
        r.tap().run(500);r.phase(LiftState.Phase.NEUTRAL);r.readings=false;r.run(400);r.phase(LiftState.Phase.LOST);
        r.press(true);r.run(200);assertTrue("rack loop runs blind",r.racked);
        // while connecting
        Rig c=new Rig();c.turn.open();c.racked=false;c.act(c.turn.link(1,c.now));c.run(100);assertTrue(c.racked);
    }
    @Test public void lostEchoIsTriedOnceMoreThenFault() {
        Rig r=new Rig().neutral();
        r.muteEchoes=true;long from=r.now;
        r.act(r.turn.prepare(1,PLAIN,r.now));
        r.run(1600);assertEquals(2,r.settings);r.phase(LiftState.Phase.SETTING);
        while(r.turn.phase()==LiftState.Phase.SETTING && r.now-from<5000)r.step();
        r.phase(LiftState.Phase.FAULT);assertEquals(LoadTurn.NOT_SET,r.turn.problem());
        assertTrue("after "+(r.now-from),r.now-from<3400);assertFalse(r.turn.allow());
        // a tap tries again
        r.run(500);r.muteEchoes=false;r.act(r.turn.prepare(2,PLAIN,r.now));r.phase(LiftState.Phase.FAULT);r.tap().ready(2,PLAIN);
        // second try alone is enough
        Rig s=new Rig().neutral();s.dropSettings=true;s.act(s.turn.prepare(1,PLAIN,s.now));s.run(1000);s.dropSettings=false;s.run(1200);
        s.phase(LiftState.Phase.READY);
    }
    @Test public void lateEchoOfAnOlderSettingIsNotForeign() {
        Rig r=new Rig().neutral();
        r.echoDelay=120;r.act(r.turn.prepare(1,PLAIN,r.now));r.run(20);
        r.act(r.turn.prepare(2,OTHER,r.now));                           // changed its mind before the answer
        r.run(400);r.phase(LiftState.Phase.READY);assertEquals(2,r.turn.token());assertEquals(OTHER,r.turn.proven());assertEquals(OTHER,r.loaded);
    }
    /** Every 60 s by its own clock the board says what it holds, without being asked. */
    @Test public void theBoardRepeatsItsSetting() {
        for(LoadSpec s:new LoadSpec[]{LoadSpec.NEUTRAL,PLAIN,ECC,new LoadSpec(300,0,75,2,1),new LoadSpec(300,25,0,0,2),new LoadSpec(300,0,75,1,0),new LoadSpec(300,0,75,4,2),SPRING,ROUNDED}) {
            Rig r=new Rig().neutral();r.repeats=500;
            r.run(1600);r.phase(LiftState.Phase.NEUTRAL);
            r.ready(1,s);r.run(1600);r.phase(LiftState.Phase.READY);
            int racks=r.racks,settings=r.settings;
            r.on(1);r.run(5000);r.phase(LiftState.Phase.ON);assertFalse(r.racked);
            assertEquals("nothing goes out for it",racks,r.racks);assertEquals(settings,r.settings);assertEquals("",r.turn.problem());
            r.press(false);r.run(3000);r.phase(LiftState.Phase.READY);assertEquals("",r.turn.note());
            LoadSpec theirs=s.isSpring()?LoadSpec.spring(s.level+1,true):new LoadSpec(s.base+100,s.ecc,s.rom,s.romMode,s.spotter);
            r.repeats=0;r.loaded=theirs;r.act(r.turn.echo(MotorFixtures.echo(theirs),r.now));
            r.phase(LiftState.Phase.FAULT);assertEquals(LoadTurn.FOREIGN,r.turn.problem());
        }
    }
    /** The repeat comes at any moment of a change: before the new setting leaves, on its way, right after it landed. */
    @Test public void aRepeatInTheMiddleOfAChange() {
        for(int at=0;at<450;at+=3)for(boolean mute:new boolean[]{false,true}) {
            Rig r=new Rig().neutral().ready(1,ECC).on(1);
            r.echoDelay=40;r.act(r.turn.prepare(2,PLAIN,r.now));
            r.muteEchoes=mute;                                          // the answer got lost: the repeat is as good
            r.at(at+1,()->r.act(r.turn.echo(MotorFixtures.echo(r.loaded),r.now)));
            r.run(at+20);r.muteEchoes=false;r.run(4000);
            r.phase(LiftState.Phase.READY);assertEquals(at+" ms",PLAIN,r.turn.proven());assertEquals(PLAIN,r.loaded);assertEquals("",r.turn.problem());
        }
    }
    /** What somebody left behind is repeated too. It is no reason for a red page, and it proves nothing. */
    @Test public void aRepeatBeforeOurFirstSetting() {
        for(LoadSpec left:new LoadSpec[]{new LoadSpec(800,0,0,0,0),LoadSpec.NEUTRAL}) {
            Rig r=new Rig();r.loaded=left;r.turn.open();r.act(r.turn.echo(MotorFixtures.echo(left),r.now));
            r.act(r.turn.link(1,r.now));r.act(r.turn.echo(MotorFixtures.echo(left),r.now));
            assertNull(r.turn.proven());assertFalse(r.turn.allow());assertFalse(r.turn.expects(MotorFixtures.echo(left)));
            r.run(500);r.phase(LiftState.Phase.NEUTRAL);assertEquals(LoadSpec.NEUTRAL,r.loaded);assertEquals("",r.turn.problem());
            assertTrue(r.turn.expects(MotorFixtures.echo(LoadSpec.NEUTRAL)));
            r.act(r.turn.link(0,r.now));r.run(100);r.loaded=left;r.act(r.turn.link(1,r.now));     // switched off and on: it may hold anything
            r.act(r.turn.echo(MotorFixtures.echo(left),r.now));assertNull(r.turn.proven());
            r.run(500);r.phase(LiftState.Phase.NEUTRAL);assertEquals(LoadSpec.NEUTRAL,r.loaded);
        }
    }
    @Test public void foreignEchoLocks() {
        for(boolean weightOn:new boolean[]{false,true}) {
            Rig r=new Rig().neutral().ready(1,PLAIN);
            if(weightOn)r.on(1);
            LoadSpec theirs=new LoadSpec(800,0,0,0,0);
            r.loaded=theirs;r.act(r.turn.echo(MotorFixtures.echo(theirs),r.now));
            r.phase(LiftState.Phase.FAULT);assertEquals(LoadTurn.FOREIGN,r.turn.problem());assertFalse(r.turn.allow());
            r.run(60);assertTrue(r.racked);
            r.run(500);assertEquals("five pounds again, still locked",LoadSpec.NEUTRAL,r.loaded);r.phase(LiftState.Phase.FAULT);
            r.act(r.turn.neutral(r.now));r.act(r.turn.prepare(2,PLAIN,r.now));r.run(1000);
            r.phase(LiftState.Phase.FAULT);assertEquals("only a tap ends it",LoadSpec.NEUTRAL,r.loaded);
            r.tap().run(50);r.phase(LiftState.Phase.NEUTRAL);r.ready(3,PLAIN);
        }
    }
    @Test public void heavierReadingWithoutEchoLocks() {
        Rig r=new Rig().neutral().ready(1,PLAIN).on(1);
        r.loaded=new LoadSpec(305,0,0,0,LoadSpec.SPOTTER);
        r.run(25);r.phase(LiftState.Phase.FAULT);r.run(40);assertTrue(r.racked);
        // any other setting while on is not ours, also a lighter one
        for(LoadSpec s:new LoadSpec[]{new LoadSpec(100,0,0,0,LoadSpec.SPOTTER),new LoadSpec(300,0,0,0,LoadSpec.DROP)}) {
            r=new Rig().neutral().ready(1,PLAIN).on(1);r.loaded=s;r.run(25);r.phase(LiftState.Phase.FAULT);
        }
        // lighter while racked: our own setting is loaded again
        r=new Rig().neutral().ready(1,PLAIN);
        r.loaded=new LoadSpec(100,0,0,0,LoadSpec.SPOTTER);r.run(25);assertFalse(r.turn.allow());
        r.run(300);r.phase(LiftState.Phase.READY);assertEquals(PLAIN,r.loaded);
    }
    @Test public void onIsRefusedWithoutFreshEvidence() {
        Rig r=new Rig().neutral();
        assertEquals(LoadTurn.Do.NOTHING,r.turn.on(0,r.now));
        r.ready(5,PLAIN).rest();
        assertEquals("another turn",LoadTurn.Do.NOTHING,r.turn.on(4,r.now));
        r.readings=false;long late=r.now+301;
        assertEquals("old reading",LoadTurn.Do.NOTHING,r.turn.on(5,late));
        r.readings=true;r.run(20);
        assertEquals(LoadTurn.Do.ENGAGE,r.turn.on(5,r.now));
        assertEquals("sent once",LoadTurn.Do.NOTHING,r.turn.on(5,r.now));
    }
    @Test public void weightThatDoesNotComeOnIsRacked() {
        Rig r=new Rig().neutral().ready(1,PLAIN).rest();
        r.dropEngage=true;int racks=r.racks;
        r.act(r.turn.on(1,r.now));r.run(1500);
        assertEquals(1,r.engages);assertTrue(r.racks>racks);r.phase(LiftState.Phase.READY);assertEquals(LoadTurn.NO_WEIGHT,r.turn.note());
        r.dropEngage=false;r.on(1);
        // the service refused it: nothing to wait for
        r=new Rig().neutral().ready(1,PLAIN).rest();r.holdEngage=true;r.act(r.turn.on(1,r.now));
        r.act(r.turn.engageLeft(false,r.now));r.phase(LiftState.Phase.READY);assertFalse(r.turn.busy());
    }
    @Test public void offOvertakingAStuckOn() {
        Rig r=new Rig().neutral().ready(1,PLAIN).rest();
        r.holdEngage=true;r.act(r.turn.on(1,r.now));r.run(30);
        r.act(r.turn.off(r.now));
        r.run(700);assertTrue(r.racked);
        assertFalse("not settled while weight-on may still arrive",r.turn.offProven());
        assertEquals(LoadTurn.Do.NOTHING,r.turn.on(1,r.now));
        int racks=r.racks;
        r.engage(1);r.run(3);assertFalse(r.racked);
        r.run(60);assertTrue("racked again at once",r.racked);assertTrue(r.racks>racks);
        r.run(400);r.phase(LiftState.Phase.READY);assertTrue(r.turn.offProven());
    }
    @Test public void rackIsRepeatedUntilProvenAndThenAlarms() {
        Rig r=new Rig().neutral().ready(1,PLAIN).on(1);
        r.dropRacks=true;int racks=r.racks;
        r.act(r.turn.off(r.now));
        r.run(1950);assertTrue(""+(r.racks-racks),r.racks-racks>=13);r.phase(LiftState.Phase.ON);
        r.run(150);r.phase(LiftState.Phase.FAULT);assertEquals(LiftState.STILL_ON,r.turn.problem());assertTrue(r.turn.maybeOn());
        r.act(r.turn.prepare(2,OTHER,r.now));r.act(r.turn.neutral(r.now));
        assertEquals("a tap does not hide it",LiftState.STILL_ON,r.turn.problem());
        racks=r.racks;r.run(4000);assertTrue(""+(r.racks-racks),r.racks-racks>=12 && r.racks-racks<=17);
        r.run(6000);racks=r.racks;r.run(5000);assertTrue(""+(r.racks-racks),r.racks-racks>=4 && r.racks-racks<=5);
        r.dropRacks=false;r.run(1500);assertTrue(r.racked);r.phase(LiftState.Phase.FAULT);assertNotEquals(LiftState.STILL_ON,r.turn.problem());
        r.tap().run(500);r.phase(LiftState.Phase.NEUTRAL);
    }
    /** Two people turn the weight off in the same moment: one on the screen, one on a handle. The board switches at each press. */
    @Test public void aPressThatCrossesWithAWeightOffIsUndone() {
        for(int after:new int[]{60,250,500,900}) {
            Rig r=new Rig().neutral().ready(1,PLAIN).on(1);r.run(1000);r.turn.note();
            r.act(r.turn.off(r.now));r.run(after);r.press(true);r.run(60);
            assertTrue("after "+after,r.racked);assertNotEquals("",r.turn.note());
            r.run(1100);r.phase(LiftState.Phase.READY);r.press(true);r.run(400);r.phase(LiftState.Phase.ON);assertFalse(r.racked);
        }
        // both handles at once: the second press would turn it on again
        Rig r=new Rig().neutral().ready(1,PLAIN);r.press(true);r.run(1500);r.press(false);r.run(200);r.press(true);r.run(60);
        assertTrue(r.racked);assertEquals(LoadTurn.AGAIN,r.turn.note());
        // half a second later it is meant
        r.press(true);r.run(1500);r.press(false);r.run(500);r.press(true);r.run(400);r.phase(LiftState.Phase.ON);
    }
    /** Nobody knows how long the weight is off already: a second from the first reading, also after readings that were missing. */
    @Test public void aNewConnectionWaitsASecondToo() {
        Rig r=new Rig();r.turn.open();long at=r.now;r.act(r.turn.link(1,r.now));r.run(400);r.ready(1,PLAIN);
        while(r.turn.on(1,r.now)==LoadTurn.Do.NOTHING && r.now<at+5000)r.run(10);
        assertTrue(""+(r.now-at),r.now-at>=LoadTurn.AFTER_OFF_MS && r.now-at<LoadTurn.AFTER_OFF_MS+100);
        r=new Rig().neutral().rest();r.readings=false;r.run(LoadTurn.FRESH_MS+30);r.readings=true;r.run(300);r.act(r.turn.neutral(r.now));r.run(200);
        assertFalse(r.turn.rested(r.now));r.run(900);assertTrue(r.turn.rested(r.now));
    }
    /** Another app had the trainer in between. */
    @Test public void aNewConnectionCanStartWithAFault() {
        Rig r=new Rig();r.turn.open();r.turn.hold("Another app");r.act(r.turn.link(1,r.now));r.run(600);
        r.phase(LiftState.Phase.FAULT);assertEquals("Another app",r.turn.problem());assertEquals(LoadSpec.NEUTRAL,r.loaded);
        r.act(r.turn.prepare(1,PLAIN,r.now));r.run(500);assertEquals(LoadSpec.NEUTRAL,r.loaded);
        r.tap().ready(1,PLAIN);
    }
    @Test public void slowRackNeedsFewMessages() {
        Rig r=new Rig().neutral().ready(1,PLAIN).on(1);
        r.rackDelay=400;int racks=r.racks;
        r.act(r.turn.off(r.now));r.run(1200);
        assertTrue(r.racked);assertTrue(""+(r.racks-racks),r.racks-racks<=5);assertTrue(r.turn.offProven());
    }
    @Test public void readingsStop() {
        Rig r=new Rig().neutral().ready(1,PLAIN).on(1);
        r.readings=false;r.run(400);
        r.phase(LiftState.Phase.LOST);assertEquals(LoadTurn.READING_LOST,r.turn.problem());assertFalse(r.turn.allow());assertTrue(r.racked);
        r.run(5000);r.phase(LiftState.Phase.LOST);
        r.readings=true;r.run(600);r.phase(LiftState.Phase.FAULT);assertEquals("said until somebody taps",LoadTurn.READING_LOST,r.turn.problem());
        r.act(r.turn.prepare(2,PLAIN,r.now));r.run(600);assertEquals("a wish from before the tap is dropped",LoadSpec.NEUTRAL,r.loaded);
        r.tap().run(100);r.phase(LiftState.Phase.NEUTRAL);assertEquals(0,r.turn.token());assertEquals(LoadSpec.NEUTRAL,r.loaded);
        // at rest there was nothing to take away: it comes back by itself
        r.readings=false;r.run(400);r.phase(LiftState.Phase.LOST);r.readings=true;r.run(600);r.phase(LiftState.Phase.NEUTRAL);
        // one gap below the limit changes nothing
        r.ready(2,PLAIN).on(2);r.readings=false;r.run(270);r.readings=true;r.run(200);r.phase(LiftState.Phase.ON);
    }
    /** The handle is pressed just as the readings stop: nobody knows it yet, and nothing may be loaded meanwhile. */
    @Test public void nothingIsLoadedOnAnOldReading() {
        for(int age:new int[]{80,150,280})for(int how=0;how<3;how++) {
            String what=how+" after "+age+" ms";
            Rig r=new Rig().neutral();
            if(how==1){r.act(r.turn.fault("Too hot",false,r.now));r.run(600);r.phase(LiftState.Phase.FAULT);}
            if(how==2)r.ready(1,PLAIN);
            while(r.now%20!=0)r.step();
            r.readings=false;r.press(true);r.run(age);
            int settings=r.settings;
            if(how==1)r.tap();
            r.act(r.turn.prepare(2,OTHER,r.now));r.run(5);
            assertEquals(what,settings,r.settings);
            r.readings=true;r.run(60);assertTrue(what,r.racked);assertEquals(what,settings,r.settings);
            r.run(700);assertEquals(what,LiftState.Phase.READY,r.turn.phase());assertEquals(what,2,r.turn.token());
        }
    }
    /** Somebody presses the handle again and again while the setting is on its way. Two tries are for a board that is silent, not for that. */
    @Test public void pressesWhileLoadingNeverUseUpTheTries() {
        for(int in:new int[]{1,3,8,15})for(int echo:new int[]{5,60}) {
            Rig r=new Rig().neutral();r.echoDelay=echo;r.act(r.turn.prepare(1,PLAIN,r.now));
            for(int i=0;i<5;i++) {
                int before=r.settings;r.run(in);r.press(true);r.run(40);assertTrue(r.racked);
                for(int k=0;k<600 && r.settings==before;k++)r.step();
            }
            r.run(1000);String what="pressed "+in+" ms after the setting left, echo after "+echo;
            assertEquals(what,LiftState.Phase.READY,r.turn.phase());assertEquals(what,PLAIN,r.loaded);
            r.on(1);
        }
        Rig r=new Rig().neutral();r.act(r.turn.fault("Too hot",false,r.now));
        for(int i=0;i<4;i++){int before=r.settings;for(int k=0;k<600 && r.settings==before;k++)r.step();r.press(true);r.run(40);}
        r.run(1000);assertTrue("five pounds in a fault",r.loaded.neutral());r.tap().run(50);r.phase(LiftState.Phase.NEUTRAL);r.ready(1,PLAIN);
    }
    /** Readings that come seldom or a little late only make a setting wait. If all of them come too late, that is said, and it ends by itself. */
    @Test public void lateReadingsNeverLeaveATurnWaitingForGood() {
        for(int every:new int[]{20,100,250}) {
            Rig r=new Rig().neutral();r.every=every;r.act(r.turn.prepare(1,PLAIN,r.now));
            for(int i=0;i<4000 && r.turn.phase()!=LiftState.Phase.READY;i++)r.step();
            assertEquals("a reading every "+every+" ms",LiftState.Phase.READY,r.turn.phase());
        }
        Rig r=new Rig().neutral();r.late=120;r.run(200);int settings=r.settings;
        r.act(r.turn.prepare(1,PLAIN,r.now));r.run(1500);r.phase(LiftState.Phase.SETTING);assertEquals(settings,r.settings);
        r.run(3000);assertEquals(settings,r.settings);assertEquals("said",LoadTurn.READING_LATE,r.turn.problem());
        r.late=0;r.run(1000);r.phase(LiftState.Phase.FAULT);
        r.tap().run(300);r.phase(LiftState.Phase.NEUTRAL);r.ready(1,PLAIN);
    }
    @Test public void oldReadingsAreNotReadings() {
        // Frozen service: readings queue up for 5 s and arrive together. They must not prove weight-off.
        Rig r=new Rig().neutral().ready(1,PLAIN).on(1);
        r.act(r.turn.off(r.now));r.racked=true;
        long board=r.board;r.readings=false;r.dropRacks=true;
        for(int i=0;i<5000;i++){r.now++;if(r.now%75==0)r.act(r.turn.tick(r.now));}
        r.phase(LiftState.Phase.LOST);assertEquals(LiftState.STILL_ON,r.turn.problem());
        for(int i=20;i<=4000;i+=20) {
            if(i%200==0)r.now++;
            r.act(r.turn.sample(MotorFixtures.sample(PLAIN,true,board+i,r.now),r.now));
        }
        assertFalse(r.turn.offProven());
        // The same reading again and again
        r=new Rig().neutral().ready(1,PLAIN);r.readings=false;board=r.board;
        for(int i=0;i<1000;i++){r.now++;if(i%20==0)r.act(r.turn.sample(MotorFixtures.sample(PLAIN,true,board,r.now),r.now));if(i%75==0)r.act(r.turn.tick(r.now));}
        r.phase(LiftState.Phase.LOST);assertFalse(r.turn.offProven());
        // A callback that waited too long in our own queue
        r=new Rig().neutral();MotorSample old=MotorFixtures.sample(LoadSpec.NEUTRAL,false,r.board+20,r.now-400);
        assertEquals(LoadTurn.Do.NOTHING,r.turn.sample(old,r.now));assertNotSame(old,r.turn.last());
    }
    @Test public void restartedBoardClockIsAcceptedAfterAWhile() {
        Rig r=new Rig().neutral().ready(1,PLAIN);
        r.board=3;r.run(1000);r.phase(LiftState.Phase.LOST);
        r.run(3500);r.phase(LiftState.Phase.FAULT);r.tap().run(100);r.phase(LiftState.Phase.NEUTRAL);
        // with a new link at once
        r.ready(2,PLAIN);r.act(r.turn.link(0,r.now));r.phase(LiftState.Phase.LOST);r.board=5;
        r.run(200);r.act(r.turn.link(1,r.now));r.run(500);r.phase(LiftState.Phase.FAULT);assertEquals(LoadTurn.LINK_LOST,r.turn.problem());
    }
    private static final JSONObject IDLE=body();
    private static JSONObject body(){try{return new JSONObject().put("body",MotorFixtures.body(LoadSpec.NEUTRAL,true,0));}catch(Exception e){throw new AssertionError(e);}}
    private static MotorSample fast(long board,long received){try{return MotorSample.parse(IDLE.put("timestamp-mcb",board),received);}catch(Exception e){throw new AssertionError(e);}}
    @Test public void clocksMayDrift() {
        LoadTurn.Clock c=new LoadTurn.Clock();
        for(double rate:new double[]{.9995,1,1.0005}) {
            c.reset();
            for(long t=0;t<4*3600*1000L;t+=20)assertTrue(rate+" "+t,c.fresh(fast(5000+(long)(t*rate),900000+t)));
        }
    }
    /** How late a reading came is the board's clock against ours, and never what the last late ones made of it. */
    @Test public void latenessFollowsTheClocks() {
        LoadTurn.Clock c=new LoadTurn.Clock();MotorSample s=null;
        for(double rate:new double[]{.9995,1,1.0005}) {
            c.reset();
            for(long t=0;t<4*3600*1000L;t+=20) {
                int way=t%60000==40?250:t%1000==500?40:3+(int)(t/20%4);            // once a minute a long one, once a second a short one
                s=fast(5000+(long)(t*rate),900000+t+way);if(!c.fresh(s))fail(rate+" "+t);
                assertTrue(rate+" at "+t+": "+way+" ms on its way, said to be "+s.lateMs+" ms late",s.lateMs<=way && s.lateMs>=way-9);
            }
        }
        // the first ones after a connection are late: nothing to compare them with, until one comes in time
        c.reset();for(int i=0;i<12;i++)assertTrue(c.fresh(fast(1000+i*20,50240)));
        assertTrue(c.fresh(fast(1240,50243)));s=fast(1260,50463);assertTrue(c.fresh(s));assertEquals(200,s.lateMs);
        // a restarted board, or its counter begins again at 0: nothing for three seconds, then a new beginning, and lateness counts again
        c.reset();for(long t=0;t<2000;t+=20)assertTrue(c.fresh(fast(4294960000L+t,900000+t)));
        int refused=0;long t=0;for(;!c.fresh(s=fast(t,902000+t));t+=20)refused++;
        assertTrue("refused "+refused,refused>=90 && refused<200);assertEquals(0,s.lateMs);
        s=fast(t+20,902000+t+20+180);assertTrue(c.fresh(s));assertEquals(180,s.lateMs);
        // time that goes back or stands still: refused
        assertFalse(c.fresh(fast(t+20,902000+t+400)));assertFalse(c.fresh(fast(t,902000+t+420)));
    }
    /** Without the board's time there is no reading, so nothing is sent, and the page says why. */
    @Test public void aReadingWithoutTheBoardsTimeIsNone() throws Exception {
        try{MotorSample.parse(new JSONObject().put("msgtype",4132).put("body",MotorFixtures.body(LoadSpec.NEUTRAL,true,0)),1000);fail();}catch(org.json.JSONException right){}
        Rig r=new Rig().neutral().ready(1,PLAIN);int before=r.settings;
        r.readings=false;r.run(400);assertEquals(LoadTurn.READING_LOST,r.turn.problem());r.act(r.turn.prepare(2,OTHER,r.now));assertEquals(before,r.settings);
        // and a clock that stands still
        r=new Rig().neutral().ready(1,PLAIN);before=r.settings;for(int i=0;i<400;i++){r.step();r.board--;}
        assertEquals(LoadTurn.READING_LOST,r.turn.problem());r.act(r.turn.prepare(2,OTHER,r.now));assertEquals(before,r.settings);
    }
    @Test public void linkDown() {
        for(int status:new int[]{0,2}) {
            Rig r=new Rig().neutral().ready(1,PLAIN).on(1);
            r.dropRacks=true;                                           // the service throws everything away now
            r.act(r.turn.link(status,r.now));r.phase(LiftState.Phase.LOST);r.run(1000);r.phase(LiftState.Phase.LOST);
            r.dropRacks=false;int racks=r.racks;
            r.act(r.turn.link(1,r.now));assertEquals("again at once",racks+1,r.racks);
            r.run(600);r.phase(LiftState.Phase.FAULT);assertTrue(r.racked);assertEquals(LoadSpec.NEUTRAL,r.loaded);
            r.tap().run(50);r.phase(LiftState.Phase.NEUTRAL);
        }
    }
    /** The board names an error (4137), and a moment later the service reports the same one without a name (4135). */
    @Test public void aNamedErrorKeepsItsName() {
        Rig r=new Rig().neutral().ready(1,PLAIN).on(1);
        r.act(r.turn.fault("Left cable problem",false,r.now));r.act(r.turn.fault(LoadTurn.ERROR,false,r.now));
        assertEquals("Left cable problem",r.turn.problem());
        r.act(r.turn.fault(LoadTurn.ERROR,true,r.now));assertEquals("Left cable problem"+LoadTurn.FATAL,r.turn.problem());
        r.run(500);r.tap();r.phase(LiftState.Phase.FAULT);
        // the red page, and afterwards the reason again
        r=new Rig().neutral().ready(1,PLAIN).on(1);r.dropRacks=true;
        r.act(r.turn.fault("Left cable problem",false,r.now));r.run(2300);assertEquals(LiftState.STILL_ON,r.turn.problem());
        r.act(r.turn.fault(LoadTurn.ERROR,false,r.now));assertEquals("still not off",LiftState.STILL_ON,r.turn.problem());
        r.dropRacks=false;r.run(600);assertEquals("Left cable problem",r.turn.problem());r.tap().ready(2,PLAIN);
    }
    /** Fatal: no tap helps, but the switch at the bottom does. Whatever comes back is racked, holds 5 lb and waits for the tap. */
    @Test public void aFatalErrorEndsWithANewConnection() {
        Rig r=new Rig().neutral().ready(1,PLAIN).on(1);
        r.act(r.turn.link(4,r.now));r.run(500);assertEquals(LoadTurn.ERROR+LoadTurn.FATAL,r.turn.problem());
        r.tap().run(300);r.phase(LiftState.Phase.FAULT);
        r.act(r.turn.link(0,r.now));r.run(500);r.act(r.turn.link(1,r.now));r.run(600);
        r.phase(LiftState.Phase.FAULT);assertEquals(LoadTurn.ERROR,r.turn.problem());assertEquals(LoadSpec.NEUTRAL,r.loaded);
        r.tap().ready(2,PLAIN).on(2);
    }
    @Test public void anUpdateOfTheTrainerIsNamed() {
        Rig r=new Rig().neutral().ready(1,PLAIN);
        r.act(r.turn.link(2,r.now));assertEquals(LoadTurn.UPDATING,r.turn.problem());r.run(500);assertEquals(LoadTurn.UPDATING,r.turn.problem());
        r.act(r.turn.link(1,r.now));r.run(600);r.tap().ready(2,PLAIN);
    }
    /** Held back in the app (out of date, or a weight-off went out since): sent again with the next reading, not after the time of an echo. */
    @Test public void aSettingHeldBackGoesOutAgainAtOnce() {
        Rig r=new Rig().neutral();
        for(int n=1;n<8;n++){r.hold=n;r.ready(n,PLAIN);assertEquals(0,r.hold);assertEquals(PLAIN,r.loaded);r.act(r.turn.neutral(r.now));r.run(400);r.phase(LiftState.Phase.NEUTRAL);}
        // The 5 lb of a trouble and somebody's weight-off in the same moment.
        for(int in=0;in<4;in++) {
            r=new Rig().neutral().ready(1,PLAIN);int before=r.settings;
            r.act(r.turn.fault("Motor hot",false,r.now));r.hold=1;
            for(int i=0;i<500 && r.hold>0;i++)r.step();
            assertEquals(0,r.hold);r.run(in);r.act(r.turn.off(r.now));
            r.run(300);assertEquals("5 lb after "+in,LoadSpec.NEUTRAL,r.loaded);assertEquals("once",before+1,r.settings);
            r.tap().ready(2,PLAIN).on(2);
        }
    }
    /** Nothing gets out for two seconds: that is trouble like any other late trainer, and a tap goes on. */
    @Test public void aSettingThatNeverLeavesIsTrouble() {
        Rig r=new Rig().neutral();r.hold=100000;
        r.act(r.turn.prepare(1,PLAIN,r.now));r.run(1000);r.phase(LiftState.Phase.SETTING);assertTrue(r.turn.late(r.now));
        r.run(1300);assertEquals(LoadTurn.READING_LATE,r.turn.problem());assertFalse(r.turn.unconfirmed());
        r.run(9000);r.phase(LiftState.Phase.FAULT);assertFalse("it has not gone out yet",r.turn.unconfirmed());assertEquals(LoadSpec.NEUTRAL,r.loaded);
        r.hold=0;r.run(300);r.tap().ready(2,PLAIN);assertFalse(r.turn.late(r.now));
    }
    /** An answer about an older setting changes nothing. */
    @Test public void onlyTheNewestSettingCanBeHeldBack() {
        Rig r=new Rig().neutral();
        r.act(r.turn.prepare(1,PLAIN,r.now));int old=r.turn.sending();
        r.act(r.turn.prepare(2,PLAIN,r.now));r.turn.unsent(old);r.run(200);r.phase(LiftState.Phase.READY);assertEquals(2,r.turn.token());
        r.turn.unsent(r.turn.sending());r.run(100);r.phase(LiftState.Phase.READY);
    }
    /** Before another app gets the board, 5 lb is loaded, or it has really gone out twice. */
    @Test public void fivePoundsAreUnconfirmedOnlyAfterTwoTries() {
        Rig r=new Rig().neutral().ready(1,PLAIN);
        r.act(r.turn.fault("Another app",false,r.now));r.run(1000);assertFalse(r.turn.unconfirmed());assertTrue(r.turn.proven().neutral());
        r=new Rig().neutral().ready(1,PLAIN);int before=r.settings;r.muteEchoes=true;r.hold=5;
        r.act(r.turn.fault("Another app",false,r.now));
        long from=r.now;while(!r.turn.unconfirmed() && r.now<from+9000){assertTrue(r.settings-before<=2);r.step();}
        assertEquals(2,r.settings-before);assertTrue(""+(r.now-from),r.now-from<4000);
        r.run(3000);assertTrue(r.turn.unconfirmed());assertEquals("given up",2,r.settings-before);
    }
    /** The tap on the dial hangs in the service; the handle turns weight on meanwhile. What comes out late must not turn it on again. */
    @Test public void aStuckWeightOnIsOverWithTheSet() {
        for(int held:new int[]{40,300,2000})for(int late:new int[]{25,60,120,700,1500,4000}) {
            Rig r=new Rig().neutral().ready(1,PLAIN).rest();r.holdEngage=true;r.act(r.turn.on(1,r.now));r.run(500);
            assertFalse(r.turn.late(r.now));r.press(true);r.run(held);r.phase(LiftState.Phase.ON);r.press(false);r.run(late);assertTrue(r.racked);
            assertEquals("the page says why the dial is locked",500+held+late>LoadTurn.ENGAGE_MS,r.turn.late(r.now));
            r.rack(false);r.run(3);r.act(r.turn.engageLeft(true,r.now));r.run(60);
            assertTrue("weight stays on, held "+held+", late "+late,r.racked);r.run(1200);assertTrue(r.racked);
            r.holdEngage=false;
            r.phase(LiftState.Phase.READY);r.on(1);
        }
        // Gone again before a reading showed it: a moment without weight-on follows all the same.
        Rig q=new Rig().neutral().ready(1,PLAIN).rest();q.holdEngage=true;q.act(q.turn.on(1,q.now));q.run(3000);
        q.act(q.turn.engageLeft(true,q.now));int left=0;while(!q.turn.rested(q.now) || q.turn.busy()){q.step();left++;}
        assertTrue(""+left,left>=LoadTurn.AFTER_OFF_MS && left<LoadTurn.AFTER_OFF_MS+100);q.phase(LiftState.Phase.READY);
        // Off and on again between two readings: only the button tells.
        for(int gap=1;gap<20;gap++) {
            Rig r=new Rig().neutral().ready(1,PLAIN).rest();r.holdEngage=true;r.act(r.turn.on(1,r.now));r.run(500);
            r.press(true);r.run(16);r.act(r.turn.button(r.now));r.run(400+gap);r.phase(LiftState.Phase.ON);
            r.press(false);r.run(1);r.rack(false);r.act(r.turn.engageLeft(true,r.now));r.run(15);r.act(r.turn.button(r.now));r.run(1500);
            assertTrue("weight stays on "+gap,r.racked);
        }
        // It changes nothing for somebody who still lifts.
        Rig r=new Rig().neutral().ready(1,PLAIN).rest();r.holdEngage=true;r.act(r.turn.on(1,r.now));r.run(500);r.press(true);r.run(2000);
        r.act(r.turn.engageLeft(true,r.now));r.run(500);r.phase(LiftState.Phase.ON);assertFalse(r.racked);
    }
    /** The service hangs until both 5 lb of a trouble are given up: neither has left the app, so both are still to come. */
    @Test public void fivePoundsFollowAServiceThatHung() {
        for(int hang=200;hang<8000;hang+=70) {
            Rig r=new Rig().neutral().ready(1,PLAIN);r.hangTill=r.now+hang;int before=r.settings;
            r.act(r.turn.fault("Another app",false,r.now));
            while(r.now<r.hangTill){r.step();assertFalse("nothing has gone out after "+hang,r.turn.unconfirmed());}
            r.run(700);assertEquals("5 lb after "+hang,LoadSpec.NEUTRAL,r.loaded);assertTrue(r.turn.proven().neutral());assertEquals(before+1,r.settings);
            r.phase(LiftState.Phase.FAULT);r.tap().ready(2,PLAIN).on(2);
        }
        // And if it hangs for good, a tap is still a way on as soon as it answers.
        Rig r=new Rig().neutral().ready(1,PLAIN);r.hangTill=r.now+60000;r.act(r.turn.fault("Motor hot",false,r.now));r.run(20000);r.tap();r.run(20000);
        r.hangTill=0;r.run(100);r.tap();r.run(400);r.ready(2,PLAIN).on(2);
    }
    @Test public void boardErrors() {
        Rig r=new Rig().neutral().ready(1,PLAIN).on(1);
        r.act(r.turn.fault("Motor hot",false,r.now));r.run(500);
        r.phase(LiftState.Phase.FAULT);assertTrue(r.racked);assertEquals("Motor hot",r.turn.problem());
        r.tap().ready(2,PLAIN);
        r.act(r.turn.link(4,r.now));r.run(500);
        r.act(r.turn.prepare(3,PLAIN,r.now));r.act(r.turn.neutral(r.now));r.tap().run(500);r.phase(LiftState.Phase.FAULT);
        r.act(r.turn.link(1,r.now));r.run(3000);r.phase(LiftState.Phase.FAULT);
        r.act(r.turn.prepare(3,PLAIN,r.now));r.run(500);r.phase(LiftState.Phase.FAULT);
        r.turn.close();r.phase(LiftState.Phase.CLOSED);r.trouble=false;r.neutral();
    }
    @Test public void tooHeavyIsRefused() {
        Rig r=new Rig().neutral();r.turn.cap(100);
        r.act(r.turn.prepare(1,new LoadSpec(80,0,25,0,0),r.now));r.run(500);
        r.phase(LiftState.Phase.FAULT);assertEquals(LoadTurn.TOO_HEAVY,r.turn.problem());assertEquals(LoadSpec.NEUTRAL,r.loaded);
        r.tap().ready(2,new LoadSpec(80,0,20,0,0));
        try{r.turn.prepare(0,PLAIN,r.now);fail();}catch(IllegalArgumentException expected){}
    }
    @Test public void prepareWithWeightOnRacksFirst() {
        Rig r=new Rig().neutral().ready(1,PLAIN).on(1);
        int racks=r.racks,settings=r.settings;
        r.act(r.turn.prepare(2,OTHER,r.now));
        assertEquals(racks+1,r.racks);assertEquals(settings,r.settings);assertEquals("still on",PLAIN,r.turn.allowed());assertNull(r.turn.proven());
        r.run(450);r.phase(LiftState.Phase.READY);assertEquals(OTHER,r.loaded);
        r.run(700);r.on(2);r.act(r.turn.neutral(r.now));r.run(450);r.phase(LiftState.Phase.NEUTRAL);assertEquals(LoadSpec.NEUTRAL,r.loaded);
        settings=r.settings;r.act(r.turn.neutral(r.now));r.run(100);assertEquals("nothing to do twice",settings,r.settings);
    }
    /** Real weight-offs took up to 354 ms. The guard acts 300 ms after "nothing may be on". */
    @Test public void nextSettingWaitsForASlowWeightOff() {
        for(int delay:new int[]{0,354,1500})for(int next=0;next<2;next++) {
            Rig r=new Rig().neutral().ready(1,PLAIN).on(1);
            r.rackDelay=delay;
            r.act(next==0?r.turn.neutral(r.now):r.turn.prepare(2,OTHER,r.now));
            while(!r.racked){assertEquals(PLAIN,r.turn.allowed());r.phase(LiftState.Phase.SETTING);r.step();}
            r.run(600);
            r.phase(next==0?LiftState.Phase.NEUTRAL:LiftState.Phase.READY);assertEquals(next==0?LoadSpec.NEUTRAL:OTHER,r.turn.allowed());
        }
        Rig r=new Rig().neutral().ready(1,PLAIN).on(1);                 // it never goes off
        r.ignoreRacks=true;r.act(r.turn.neutral(r.now));r.run(LoadTurn.ALARM_MS+100);
        assertNull(r.turn.allowed());assertEquals(LiftState.STILL_ON,r.turn.problem());
        r=new Rig().neutral().ready(1,PLAIN).on(1);                     // somebody changes it meanwhile
        r.rackDelay=1000;r.act(r.turn.neutral(r.now));r.loaded=ECC;r.run(60);
        assertNull(r.turn.allowed());assertEquals(LoadTurn.FOREIGN,r.turn.problem());
    }
    @Test public void nothingHappensClosed() {
        LoadTurn t=new LoadTurn(1000);
        assertEquals(LoadTurn.Do.NOTHING,t.off(1));assertEquals(LoadTurn.Do.NOTHING,t.tick(1));assertEquals(LoadTurn.Do.NOTHING,t.link(1,1));
        assertEquals(LoadTurn.Do.NOTHING,t.prepare(1,PLAIN,1));assertEquals(LoadTurn.Do.NOTHING,t.neutral(1));assertEquals(LoadTurn.Do.NOTHING,t.on(1,1));
        assertEquals(LoadTurn.Do.NOTHING,t.sample(MotorFixtures.sample(PLAIN,false,1,1),1));assertEquals(LoadTurn.Do.NOTHING,t.echo(MotorFixtures.echo(PLAIN),1));
        assertFalse(t.allow());
    }
    /** Every racked reading proves weight-off, whatever tension, position or speed it shows. */
    @Test public void rackedReadingsAreAccepted() throws Exception {
        JSONArray racked=TestData.read("readings.json").getJSONArray("racked");
        assertEquals(16,racked.length());
        for(int k=0;k<racked.length();k++) {
            JSONObject body=racked.getJSONObject(k);
            LoadTurn t=new LoadTurn(1000);t.open();t.link(1,1000);
            LoadTurn.Do d=LoadTurn.Do.NOTHING;
            for(int i=1;i<=12 && d!=LoadTurn.Do.SEND_SETTING;i++)try {
                d=t.sample(MotorSample.parse(new JSONObject().put("timestamp-mcb",500+i*20).put("body",body),1000+i*20),1000+i*20);
            } catch(Exception e){throw new AssertionError(e);}
            assertEquals(body.toString(),LoadTurn.Do.SEND_SETTING,d);
        }
    }
    /** Weight comes up slowly: base shows the setting at once, total climbs to it. Never a fault. */
    @Test public void engageRampIsAccepted() throws Exception {
        JSONArray all=TestData.read("readings.json").getJSONArray("ramp");
        for(int i=0;i<all.length();i++) {
            JSONArray v=all.getJSONArray(i);
            int base=v.getInt(0)*10;
            Rig r=new Rig().neutral().ready(1,new LoadSpec(base,0,0,0,LoadSpec.SPOT_OFF));
            r.readings=false;long from=r.now;int end=v.getInt(2);
            double top=v.getDouble(1);
            for(int t=20;t<=end;t+=20) {
                r.now=from+t;r.board+=20;
                JSONObject body=MotorFixtures.body(r.loaded,false,10).put("total_weight_applied_lbs",5+(top-5)*t/end);
                r.act(r.turn.sample(MotorSample.parse(new JSONObject().put("timestamp-mcb",r.board).put("body",body),r.now),r.now));
                r.phase(LiftState.Phase.ON);
            }
        }
    }

    /** Thousands of random stories: presses, taps, lost and late answers, foreign settings, broken links. What must hold at
     *  every step is checked here from what the board really did, not from what LoadTurn believes. */
    @Test public void randomOrdersNeverAllowAnUnprovenSetting() {
        int ready=0,on=0;
        for(int seed=0;seed<3000;seed++) {
            Random x=new Random(seed);
            Rig r=new Rig(x);
            LoadSpec[] specs={PLAIN,OTHER,ECC,new LoadSpec(50,0,0,0,2),new LoadSpec(300,0,75,2,1),new LoadSpec(100,0,0,0,4)};
            Fuzz f=new Fuzz(r,seed);
            if(seed%3!=0)r.repeats=300+seed%2000;
            r.turn.open();r.racked=x.nextBoolean();r.act(r.turn.link(1,r.now));
            int token=0;
            for(int i=0;i<40;i++) {
                int before=r.engages;
                switch(x.nextInt(21)) {
                    case 0:case 1:case 2:case 3:r.act(r.turn.prepare(++token,specs[x.nextInt(specs.length)],r.now));break;
                    case 4:case 5:case 6:r.act(r.turn.on(x.nextInt(6)==0?token+1:token,r.now));break;
                    case 7:case 8:r.press(true);break;
                    case 9:r.press(false);break;
                    case 10:r.act(r.turn.off(r.now));break;
                    case 11:r.act(r.turn.neutral(r.now));break;
                    case 12:r.muteEchoes=x.nextInt(3)==0;r.dropSettings=x.nextInt(4)==0;break;
                    case 13:r.dropRacks=x.nextInt(3)==0;r.rackDelay=x.nextInt(400);break;
                    case 14:r.echoDelay=x.nextInt(x.nextBoolean()?50:1800);r.engageDelay=x.nextInt(x.nextBoolean()?30:1500);break;
                    case 15:r.readings=x.nextInt(3)!=0;break;
                    case 16:f.foreign(specs[x.nextInt(specs.length)],x.nextBoolean());break;
                    case 17:r.act(r.turn.link(x.nextInt(4)==0?0:1,r.now));break;
                    case 18:r.dropEngage=x.nextInt(3)==0;r.hold=x.nextInt(4)==0?x.nextInt(5):0;if(x.nextInt(4)==0)r.hangTill=r.now+x.nextInt(5000);break;
                    case 19:r.tap();break;
                    default:if(x.nextInt(4)==0)r.act(r.turn.fault("x",false,r.now));
                }
                assertTrue("one weight-on per wish",r.engages-before<=1);
                f.run(x.nextInt(x.nextBoolean()?60:900));
                if(r.turn.phase()==LiftState.Phase.READY)ready++;
                if(r.turn.phase()==LiftState.Phase.ON)on++;
            }
            // Everything works again and nobody touches anything: off, five pounds, usable.
            r.muteEchoes=r.dropSettings=r.dropRacks=r.dropEngage=false;r.readings=true;r.hangTill=0;r.rackDelay=r.echoDelay=r.engageDelay=10;
            r.act(r.turn.link(1,r.now));r.act(r.turn.off(r.now));f.run(6000);
            r.tap();r.act(r.turn.neutral(r.now));f.run(2500);
            String story="seed "+seed+" "+r.turn.problem();
            assertEquals(story,LiftState.Phase.NEUTRAL,r.turn.phase());assertTrue(story,r.racked);assertEquals(story,LoadSpec.NEUTRAL,r.loaded);
            r.ready(++token,PLAIN).on(token);
        }
        assertTrue("stories reach READY "+ready+" and ON "+on,ready>5000 && on>1000);
    }
    /** Watches one Rig from the board's side. */
    private static final class Fuzz {
        final Rig r;
        LoadSpec foreign;                       // changed behind our back
        long foreignMs,wrongMs=-1;
        final int seed;
        Fuzz(Rig r,int seed){this.r=r;this.seed=seed;}
        void foreign(LoadSpec s,boolean echo) {
            r.loaded=s;foreign=s;foreignMs=r.now;
            if(echo)r.at(3,()->r.act(r.turn.echo(MotorFixtures.echo(s),r.now)));
        }
        void run(int ms){for(int i=0;i<ms;i++){r.step();look();}}
        void look() {
            LoadTurn t=r.turn;
            if(foreign!=null && r.now-foreignMs>60)foreign=null;
            LoadSpec p=t.allowed();
            if(p!=null) {
                assertTrue("a turn's setting or five pounds, or the old one while it goes off",t.proven()==null?t.busy():p.neutral() || t.token()>0);
                // Allowed means loaded, except in the few ms before a foreign change can be seen, or while readings
                // are missing and the 300 ms limit runs.
                boolean blind=foreign!=null || !r.readings || r.now-t.last().receivedMs>25;
                if(!blind && !same(p,r.loaded)) {
                    if(wrongMs<0)wrongMs=r.now;
                    assertTrue("seed "+seed+" allowed "+p.base+" but loaded "+r.loaded.base+" at "+r.now,r.now-wrongMs<=45);
                } else wrongMs=-1;
            } else wrongMs=-1;
            if(t.phase()==LiftState.Phase.ON)assertTrue(t.token()>0 && t.allow());
            if(t.phase()==LiftState.Phase.READY)assertTrue(t.token()>0 && t.proven()!=null);
        }
        /** Eccentric and chains cannot be told from a racked reading, only from the echo. */
        private static boolean same(LoadSpec a,LoadSpec b){return a.base==b.base && a.spotter==b.spotter && a.romMode==b.romMode;}
    }

    /** The app stands still (garbage collection, a busy tablet). The readings of that time come in one go afterwards, and Android tells
     *  the app that they arrived just now. In the meantime somebody may have pressed the button on a handle. */
    @Test public void readingsFromAStandstillAreNotNew() {
        for(int still=20;still<=280;still+=20)for(boolean press:new boolean[]{true,false}) {
            String what=still+" ms still"+(press?", pressed":"")+": ";
            LoadTurn t=new LoadTurn(1000);long lag=93000,now=100000;
            LoadSpec one=new LoadSpec(300,0,0,0,LoadSpec.SPOTTER),two=new LoadSpec(500,0,0,0,LoadSpec.SPOTTER),is=LoadSpec.NEUTRAL;
            t.open();t.link(1,now);t.tick(now);
            for(int i=0;i<100;i++) {
                now+=20;LoadTurn.Do d=t.sample(MotorFixtures.sample(is,true,now-lag,now),now);
                if(i==30)d=t.prepare(1,one,now);
                if(d==LoadTurn.Do.SEND_SETTING){is=t.want();t.dispatch(t.sending());t.gone(t.sending());t.echo(MotorFixtures.echo(is),now);}
            }
            assertEquals(LiftState.Phase.READY,t.phase());
            long from=now,left=0,made=from;now+=still;                   // pressed 25 ms after the last reading that came through in time
            if(t.prepare(2,two,now)==LoadTurn.Do.SEND_SETTING)left=now;
            for(long at=from+20,end=now+20;left==0 && at<=end;at+=20) {          // all at once, and the first one in time after them
                if(at>now)now=at;
                if(t.sample(MotorFixtures.sample(is,!press || at<from+25,at-lag,now),now)==LoadTurn.Do.SEND_SETTING){left=now;made=at;}
            }
            assertTrue(what+"a setting leaves on a reading that is "+(left-made)+" ms old",left==0 || left-made<=LoadTurn.NEW_MS);
            assertTrue(what+"it does not wait for more than the first reading in time",press || left!=0);
        }
    }
    /** The app stood still, and meanwhile somebody turned the weight on and off at a handle. The tap on the dial comes to its turn first. */
    @Test public void aTapAfterAStandstillWaitsForNewReadings() {
        for(int still=120;still<=280;still+=20) {
            Rig r=new Rig().neutral().ready(1,PLAIN).rest();
            r.readings=false;r.run(still);
            assertEquals(still+" ms still",LoadTurn.Do.NOTHING,r.turn.on(1,r.now));
            r.readings=true;r.run(60);
            assertEquals("the next tap",LoadTurn.Do.ENGAGE,r.turn.on(1,r.now));
        }
    }

    @Test public void aQueuedStartNeedsTheSameProofAndNoLaterStop() {
        Rig r=new Rig().neutral().ready(1,PLAIN).rest();
        LoadSpec shown=r.turn.proven();
        MotorLink.Engage tap=new MotorLink.Engage(r.now);
        r.act(r.turn.prepare(1,ECC,r.now));r.run(60);
        assertEquals(LiftState.Phase.READY,r.turn.phase());
        assertEquals(LoadTurn.Do.NOTHING,tap.begin(r.turn,1,shown,r.now));
        shown=r.turn.proven();
        tap=new MotorLink.Engage(r.now);
        assertTrue(tap.cancel()); // OFF reaches main before motor handles ON
        assertEquals(LoadTurn.Do.NOTHING,tap.begin(r.turn,1,shown,r.now));
        assertEquals(LoadTurn.Do.ENGAGE,new MotorLink.Engage(r.now).begin(r.turn,1,shown,r.now));
    }

    @Test public void offJustAfterTheHandleStillProtectsTheWholeSecond() {
        Rig r=new Rig().neutral().ready(1,PLAIN).on(1);
        r.press(false);r.run(60);
        r.act(r.turn.off(r.now));
        r.run(500);r.press(true);r.run(80);
        assertTrue("a crossed handle press left the weight on",r.racked);
        r.run(1100);r.press(true);r.run(100);
        assertFalse(r.racked);
    }

    @Test public void lostProofWhileOnIsQueuedCancelsTheSend() {
        Rig r=new Rig().neutral().ready(1,PLAIN).rest();
        r.holdEngage=true;r.act(r.turn.on(1,r.now));
        r.loaded=LoadSpec.NEUTRAL;
        r.run(20);
        assertNull(r.turn.proven());
        assertTrue("RACK cancels the pending send",r.turn.racking());
        r.act(r.turn.engageLeft(false,r.now));r.run(500);
        r.phase(LiftState.Phase.READY);
        assertEquals(PLAIN,r.turn.proven());
    }

    @Test public void handleCannotBypassABlockedDial() {
        Rig r=new Rig().neutral().ready(1,PLAIN).rest();
        MotorSample s=MotorFixtures.sample(PLAIN,false,r.board+20,r.now+20);
        assertEquals(LoadTurn.Do.RACK,r.turn.sample(s,r.now+20,"Bar protection not confirmed"));
        assertNotEquals(LiftState.Phase.ON,r.turn.phase());
    }

    @Test public void unlockedArmsBlockTheDialAndAHandleStart() throws Exception {
        for(boolean racked:new boolean[]{false,true}) {
            Rig r=new Rig().neutral().ready(1,PLAIN).rest();
            MotorSample s=MotorSample.parse(new JSONObject().put("timestamp-mcb",r.board+20)
                    .put("body",MotorFixtures.body(PLAIN,racked,2).put("is_cart_unlocked",true)),r.now+20);
            LoadTurn.Do d=r.turn.sample(s,r.now+20,racked?"":"Lock the arms");
            if(!racked)assertEquals(LoadTurn.Do.RACK,d);
            assertNotEquals(LiftState.Phase.ON,r.turn.phase());
            assertEquals(LoadTurn.Do.NOTHING,r.turn.on(1,r.now+20));
        }
    }

    @Test public void lockFlagThatComesWithTheWeightDoesNotTakeItOffAgain() throws Exception {
        Rig r=new Rig().neutral().ready(1,PLAIN).rest();
        for(int i=1;i<4;i++)assertEquals(LoadTurn.Do.NOTHING,r.turn.sample(MotorSample.parse(new JSONObject().put("timestamp-mcb",r.board+20*i)
                .put("body",MotorFixtures.body(PLAIN,false,2).put("is_cart_unlocked",true)),r.now+20*i),r.now+20*i));
        r.phase(LiftState.Phase.ON);
    }
}
