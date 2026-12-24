package app.homegym;

import static org.junit.Assert.*;
import org.junit.Before;
import org.junit.Test;
import java.util.ArrayList;
import java.util.List;

/** The clock is moved by hand in 10 ms steps: a reading every 20 ms, a tick every 50 ms, the app beats by itself. */
public class GuardPolicyTest {
    private static final long A=11,B=22;
    private GuardPolicy p;
    private long now,board,lastBeat;
    private final long[] wire=new long[16];
    private final List<Long> sent=new ArrayList<>();
    private boolean racked,readings,ticks,work,ui,takes;
    private double base,in,odd;                              // in: cable out, inches; odd: pounds the board adds without a reason
    private LoadSpec spring;                                // the board holds this instead of base
    private int changes;
    private long takesAfter,rackAt;

    @Before public void fresh() {
        now=1000000;board=500;racked=readings=ticks=work=ui=takes=true;base=5;in=.1;odd=0;spring=null;changes=0;takesAfter=rackAt=0;sent.clear();
        java.util.Arrays.fill(wire,0);
        p=new GuardPolicy();
        p.start(false,false,true,true,now);
        p.connected();p.link(1);
    }
    private static long plain(int tenths){return new LoadSpec(tenths,0,0,0,0).packed();}
    private void app(long session,int token,int tenths,boolean ok) {
        wire[GuardWire.EPOCH]=session;wire[GuardWire.TOKEN]=token;wire[GuardWire.BASE]=tenths;wire[GuardWire.SPEC]=plain(tenths);wire[GuardWire.ALLOW]=ok?1:0;
        wire[GuardWire.CHANGES]=++changes;
        p.app(wire,now);
    }
    /** Session open, level 6 for both arms proven, weight on. */
    private void springing() {
        p.open(A,false,now);app(A,0,50,false);run(400);p.arm(A,now);
        LoadSpec s=LoadSpec.spring(6,true);
        wire[GuardWire.TOKEN]=1;wire[GuardWire.BASE]=s.peak();wire[GuardWire.SPEC]=s.packed();wire[GuardWire.ALLOW]=1;wire[GuardWire.CHANGES]=++changes;p.app(wire,now);
        spring=s;run(1000);racked=false;run(1000);
        assertTrue(p.armed() && p.on() && sent.isEmpty());
    }
    private void step() {
        now+=10;board+=10;
        if(work)wire[GuardWire.WORK_MS]=now;
        if(ui)wire[GuardWire.UI_MS]=now;
        if(rackAt>0 && now>=rackAt){racked=true;rackAt=0;}
        p.app(wire,now);
        if(readings && now%20==0)p.sample(spring==null?MotorFixtures.sample(new LoadSpec((int)(base*10),0,0,0,0),racked,board,now)
                :MotorFixtures.sample(spring,racked,in+(racked?0:odd*10000/spring.spring),board,now,in));
        if(ticks && now%50==0 && p.tick(now)){sent.add(now);if(takes && rackAt==0)rackAt=now+Math.max(10,takesAfter);}
    }
    private void run(long ms){for(long end=now+ms;now<end;)step();}
    /** Session open, 30 lb proven, weight on. */
    private void lifting() {
        p.open(A,false,now);app(A,0,50,false);run(400);
        assertTrue(p.mayArm(now));
        p.arm(A,now);
        assertTrue(p.armed());
        app(A,1,300,true);base=30;run(1000);
        racked=false;run(1000);
        assertTrue(p.armed() && p.on() && sent.isEmpty());
    }
    /** Weight goes off within ms, counted from now, and the reason is right. */
    private void off(GuardPolicy.Why why,long ms) {
        long from=now;
        while(!racked && now-from<=ms)step();
        assertTrue("still on after "+(now-from),racked);
        run(600);
        assertTrue("proof",p.proven());
        assertFalse(p.racking());
        assertEquals(why,p.why());
        assertEquals(A,p.tripped());
        assertFalse(p.armed());
    }

    @Test public void quietWhileTheAppIsWell() {
        lifting();
        run(300000);                                        // five minutes under load
        for(int i=0;i<20;i++){racked=true;run(700);racked=false;run(700);}      // handle button on and off
        racked=true;app(A,0,50,true);run(1000);base=5;racked=false;run(250);racked=true;run(2000);    // pressed at rest
        assertTrue(p.armed());
        assertTrue(sent.isEmpty());
    }
    @Test public void aShortGapIsNothing() {
        lifting();
        readings=false;run(280);readings=true;run(2000);
        assertTrue(p.armed() && sent.isEmpty());
    }
    @Test public void deadApp() {
        lifting();
        p.appGone(A,now);off(GuardPolicy.Why.APP_GONE,120);
        assertEquals(1,sent.size());
        assertTrue(p.reopen(now));
        assertFalse(p.reopen(now));
        assertFalse(p.mustKill(now+10000));
    }
    @Test public void appAsks(){lifting();p.ask(A);off(GuardPolicy.Why.APP_ASKED,120);assertFalse(p.reopen(now));}
    @Test public void wrongSessionCannotAsk(){lifting();p.ask(B);p.appGone(B,now);run(500);assertTrue(p.armed());}
    @Test public void stuckWorker() {
        lifting();work=false;off(GuardPolicy.Why.APP_STUCK,760);
        assertFalse(p.mustKill(now));
        run(3000);
        assertTrue(p.mustKill(now));
        p.appGone(A,now);
        assertFalse(p.mustKill(now));
        assertTrue(p.reopen(now));
    }
    @Test public void stuckScreen(){lifting();ui=false;off(GuardPolicy.Why.SCREEN_STUCK,1660);p.acknowledge(A);run(4000);assertFalse(p.mustKill(now));}
    @Test public void unreadableApp(){lifting();wire[GuardWire.EPOCH]=99;off(GuardPolicy.Why.APP_STUCK,760);}
    @Test public void notAllowed(){lifting();app(A,2,250,false);off(GuardPolicy.Why.NOT_READY,420);}
    @Test public void theAppMayTakeItsTimeToRack(){lifting();app(A,1,300,false);run(250);racked=true;run(3000);assertTrue(p.armed() && sent.isEmpty());}
    @Test public void otherWeight(){lifting();base=32;off(GuardPolicy.Why.TOO_HEAVY,1120);}
    @Test public void lighterOrAPoundMoreIsFine(){lifting();base=31;run(3000);base=20;run(3000);assertTrue(p.armed());}
    @Test public void aSpringPullsMoreTheFartherItIsOut() {
        springing();
        for(int rep=0;rep<20;rep++)for(double at=0;at<=80;at+=2){in=at;run(20);}
        odd=9;in=40;run(5000);
        assertTrue("a reading may stand ten pounds above the setting for a moment",p.armed() && sent.isEmpty());
        odd=11;off(GuardPolicy.Why.TOO_HEAVY,1120);
    }
    /** Everything that takes a weight off takes a spring off, just as fast. */
    @Test public void aSpringIsGuardedLikeAWeight() {
        springing();in=30;p.appGone(A,now);off(GuardPolicy.Why.APP_GONE,120);
        fresh();springing();in=30;p.ask(A);off(GuardPolicy.Why.APP_ASKED,120);
        fresh();springing();in=30;work=false;off(GuardPolicy.Why.APP_STUCK,760);
        fresh();springing();in=30;ui=false;off(GuardPolicy.Why.SCREEN_STUCK,1660);
        fresh();springing();in=30;p.dark(true);off(GuardPolicy.Why.DARK,120);
        fresh();springing();in=30;p.ending();off(GuardPolicy.Why.ENDING,120);
        fresh();springing();in=30;p.error();off(GuardPolicy.Why.ERROR,120);
        fresh();springing();in=30;app(A,2,250,false);off(GuardPolicy.Why.NOT_READY,420);
        fresh();springing();in=30;readings=false;run(700);assertEquals(GuardPolicy.Why.READING,p.why());assertFalse(sent.isEmpty());
        fresh();springing();in=30;p.link(0);run(200);assertEquals(GuardPolicy.Why.LINK,p.why());assertFalse(sent.isEmpty());
    }
    @Test public void anotherSettingThanTheSpringIsForeign() {
        LoadSpec own=LoadSpec.spring(6,true);
        for(long theirs:new long[]{LoadSpec.spring(7,true).packed(),LoadSpec.spring(5,true).packed(),LoadSpec.spring(6,false).packed(),plain(50),plain(750),-1}) {
            GuardPolicyTest t=new GuardPolicyTest();t.fresh();
            t.springing();t.p.echo(own.packed(),t.now);t.run(700);assertTrue(t.p.armed());
            t.p.echo(theirs,t.now);t.off(GuardPolicy.Why.FOREIGN,120);
        }
        // a spring where a weight was allowed
        lifting();p.echo(LoadSpec.spring(1,true).packed(),now);off(GuardPolicy.Why.FOREIGN,120);
        fresh();lifting();spring=LoadSpec.spring(10,false);in=40;off(GuardPolicy.Why.TOO_HEAVY,1120);
        // and a weight, also a light one, where a spring was allowed
        fresh();springing();in=30;spring=null;base=10;off(GuardPolicy.Why.TOO_HEAVY,1120);
    }
    @Test public void readingsStop() {
        lifting();readings=false;
        run(700);
        assertEquals(GuardPolicy.Why.READING,p.why());
        assertEquals("sent although nobody may hear it",3,sent.size(),1);
        run(5000);
        assertTrue(p.racking());
        assertTrue(p.alarm(now));
        readings=true;run(600);
        assertTrue(p.proven());
        assertFalse(p.alarm(now));
    }
    @Test public void repeatedReadingsAreNoReadings() {
        lifting();readings=false;takes=false;
        MotorSample old=MotorFixtures.sample(new LoadSpec(300,0,0,0,0),false,board,now);
        for(int i=0;i<30;i++){p.sample(MotorFixtures.sample(new LoadSpec(300,0,0,0,0),false,old.boardMs,now));run(20);}
        run(50);
        assertEquals(GuardPolicy.Why.READING,p.why());
    }
    @Test public void linkGoneAndBack() {
        lifting();takes=false;
        p.link(0);readings=false;run(2000);
        assertEquals(GuardPolicy.Why.LINK,p.why());
        long before=sent.size();
        assertTrue(before>=15);
        run(30);
        p.link(1);readings=true;takes=true;long back=now;
        run(60);
        assertTrue("again at once",sent.get(sent.size()-1)>=back);
        run(600);
        assertTrue(p.proven());
    }
    @Test public void serviceComesBackWithWeightOn() {
        lifting();takes=false;readings=false;p.link(0);run(1000);
        p.connected();long back=now;run(50);
        assertTrue(sent.get(sent.size()-1)>back);
    }
    @Test public void error(){lifting();p.error();off(GuardPolicy.Why.ERROR,120);}
    @Test public void errorAtRestIsTheAppsBusiness() {
        lifting();racked=true;run(500);p.error();run(500);
        assertTrue(p.armed());
        app(A,1,300,false);app(A,1,300,true);racked=false;run(1000);
        assertTrue("the app proved a new setting after it",p.armed());
    }
    @Test public void foreignSetting() {
        for(long theirs:new long[]{plain(500),plain(50),-1,new LoadSpec(300,50,0,0,0).packed(),new LoadSpec(300,0,50,1,0).packed(),new LoadSpec(300,0,0,0,2).packed()}) {
            GuardPolicyTest t=new GuardPolicyTest();t.fresh();
            t.lifting();t.p.echo(theirs,t.now);t.off(GuardPolicy.Why.FOREIGN,120);
        }
    }
    /** The board says every 60 s by itself what it holds. */
    @Test public void theBoardRepeatsTheSetting() {
        lifting();
        for(int i=0;i<5;i++){p.echo(plain(300),now);run(700);assertTrue(p.armed() && p.on() && sent.isEmpty());}
        racked=true;run(700);p.echo(plain(300),now);run(700);assertTrue(p.armed() && sent.isEmpty());
        racked=false;run(700);p.echo(plain(305),now);off(GuardPolicy.Why.FOREIGN,120);
    }
    @Test public void foreignSettingWhileRacked() {
        lifting();racked=true;run(500);p.echo(plain(500),now);run(500);
        assertTrue(p.armed());
        racked=false;off(GuardPolicy.Why.FOREIGN,120);
    }
    @Test public void ownSettings() {
        lifting();racked=true;run(500);
        app(A,2,250,false);p.echo(plain(250),now);app(A,2,250,true);p.echo(plain(250),now);base=25;racked=false;run(3000);
        assertTrue(p.armed() && sent.isEmpty());
    }
    @Test public void screenOff(){lifting();p.dark(true);off(GuardPolicy.Why.DARK,120);}
    /** The tablet sleeps with the weight off: no readings, the processor stands still and wakes for a moment every 20 s. The app may be
     *  slower than the guard then. 24 December: a red page and the alarm in the middle of the morning, with nobody there. */
    private void night() {
        lifting();racked=true;run(1000);app(A,0,50,false);base=5;run(1000);assertTrue(p.armed() && !p.awake());
        p.dark(true);p.link(0);readings=false;run(1000);
        for(int i=0;i<90;i++) {
            now+=20000;work=ui=false;run(700);
            assertTrue("minute "+i/3,p.armed());assertFalse(p.racking() || p.alarm(now) || p.awake());
            work=ui=true;run(300);
        }
        now+=20000;work=ui=false;
    }
    @Test public void asleep() {
        night();p.dark(false);run(900);ui=work=true;run(400);p.link(1);readings=true;run(1000);
        assertTrue(p.armed() && sent.isEmpty());assertFalse(p.alarm(now));
    }
    @Test public void asleepAndTheAppHangsAfterwards(){night();p.dark(false);run(5000);assertEquals(A,p.tripped());assertFalse(sent.isEmpty());}
    @Test public void asleepAndWeightComesOn(){night();p.link(1);racked=false;readings=true;off(GuardPolicy.Why.DARK,120);}
    @Test public void asleepAndTheAppDies(){night();p.appGone(A,now);run(100);assertEquals(GuardPolicy.Why.APP_GONE,p.why());}
    @Test public void screenOffAtRest(){lifting();racked=true;run(500);p.dark(true);run(500);assertTrue(p.armed());assertFalse(p.mayArm(now));}
    @Test public void shutdown(){lifting();p.ending();off(GuardPolicy.Why.ENDING,120);}
    @Test public void otherAppSwitchedOn() {
        lifting();p.zero(false);off(GuardPolicy.Why.HOUSEHOLD,120);
        int n=sent.size();
        racked=false;run(5000);
        assertEquals("from now on it is the other app's weight",n,sent.size());
        p.open(B,false,now);app(B,0,50,true);racked=true;run(1000);
        assertFalse(p.mayArm(now));
        p.zero(true);run(400);
        assertTrue(p.mayArm(now));
    }
    @Test public void ruleZeroWithoutASession() {
        p=new GuardPolicy();p.start(true,true,false,false,now);p.connected();p.link(1);
        racked=false;run(5000);
        assertTrue(sent.isEmpty());
        assertTrue(p.idle());
        assertFalse(p.alarm(now) || p.awake());
    }
    @Test public void lateRackIsNotSentTooOften() {
        lifting();takesAfter=400;p.appGone(A,now);off(GuardPolicy.Why.APP_GONE,520);
        assertTrue("sent "+sent.size(),sent.size()<=5);
    }
    @Test public void keepsTrying() {
        lifting();takes=false;p.appGone(A,now);
        run(2000);assertEquals(20,sent.size(),1);
        assertTrue(p.alarm(now+50));
        assertTrue("help is needed, the app may show it too",p.reopen(now+50));
        run(8000);assertEquals(52,sent.size(),2);
        run(10000);assertEquals(62,sent.size(),2);
        takes=true;run(2000);
        assertTrue(p.proven());
        assertFalse(p.racking() || p.alarm(now));
    }
    @Test public void lateWeightOnWithoutSession() {
        lifting();work=false;off(GuardPolicy.Why.APP_STUCK,760);
        int n=sent.size();
        racked=false;run(100);
        assertTrue(racked);
        assertEquals(n+1,sent.size());
        assertEquals(GuardPolicy.Why.NO_SESSION,p.cause());
        assertEquals("the trip stays what it was",GuardPolicy.Why.APP_STUCK,p.why());
    }
    @Test public void newSessionAfterATrip() {
        lifting();p.ask(A);off(GuardPolicy.Why.APP_ASKED,120);
        p.open(A,false,now);
        assertEquals("a dead session stays dead",0,p.session());
        p.open(B,false,now);app(B,0,50,true);base=5;run(400);
        assertTrue(p.mayArm(now));p.arm(B,now);
        assertTrue(p.armed() && p.seeing(now));
    }
    /** Its other threads may go on and even begin a new session: with a dead screen that is worth nothing. */
    @Test public void aNewSessionDoesNotHideAHangingScreen() {
        lifting();ui=false;off(GuardPolicy.Why.SCREEN_STUCK,1660);
        p.open(B,false,now);app(B,0,50,true);run(1000);
        assertFalse(p.mayArm(now));
        run(1500);
        assertTrue(p.mustKill(now));
        ui=true;p.acknowledge(A);run(100);
        assertTrue(p.mayArm(now) && !p.mustKill(now));
    }
    @Test public void lateDeathIsForTheSessionThatDied() {
        lifting();p.ask(A);off(GuardPolicy.Why.APP_ASKED,120);
        p.open(B,false,now);app(B,1,300,true);run(300);p.arm(B,now);
        racked=false;run(500);
        assertTrue(p.armed() && p.on());
        p.appGone(A,now);run(500);
        assertTrue(p.armed() && !racked);
    }
    @Test public void armsOnlyOnEvidence() {
        racked=false;
        p.open(A,false,now);app(A,1,300,true);run(60);
        assertEquals("nobody asked for this weight",1,sent.size());
        assertFalse(p.mayArm(now));
        run(400);assertTrue(p.mayArm(now));
        work=false;run(700);assertFalse(p.mayArm(now));
        work=true;run(50);assertTrue(p.mayArm(now));
        p.link(0);assertFalse(p.mayArm(now));
        p.arm(A,now);assertFalse(p.armed());
        p.link(1);readings=false;run(400);assertFalse(p.mayArm(now));
    }
    @Test public void guardRestartedDuringASet() {
        p=new GuardPolicy();p.start(true,true,true,true,now);p.connected();p.link(1);
        racked=false;base=30;run(300);
        p.open(A,true,now);app(A,1,300,true);run(20);
        assertTrue(p.mayArm(now));p.arm(A,now);
        run(5000);
        assertTrue(p.armed() && sent.isEmpty());
    }
    @Test public void guardRestartedAndTheAppIsSilent() {
        p=new GuardPolicy();p.start(true,true,true,true,now);p.connected();p.link(1);
        racked=false;base=30;run(950);
        assertTrue(sent.isEmpty());
        run(150);assertTrue(racked);
        assertEquals(GuardPolicy.Why.NO_SESSION,p.cause());
    }
    @Test public void guardRestartedAlone() {
        p=new GuardPolicy();p.start(true,true,false,true,now);
        readings=false;run(500);readings=true;
        assertTrue("before the service answers too",sent.size()>=3);
        p.connected();p.link(1);racked=false;run(60);
        assertTrue(racked);
        run(400);assertFalse(p.racking());
        assertTrue("both died together: nobody else opens the app",p.reopen(now));
        assertFalse(p.reopen(now));
    }
    @Test public void guardRestartedNextToTheApp() {
        p=new GuardPolicy();p.start(true,true,true,true,now);p.connected();p.link(1);run(3000);
        assertFalse(p.reopen(now));
        p=new GuardPolicy();p.start(true,false,false,true,now);p.connected();p.link(1);run(3000);
        assertFalse("another start of the tablet",p.reopen(now));
        p=new GuardPolicy();p.start(false,true,false,true,now);p.connected();p.link(1);run(3000);
        assertFalse("nothing was left open",p.reopen(now));
    }
    @Test public void markerFromAnotherStart() {
        readings=false;p=new GuardPolicy();p.start(true,false,false,true,now);p.connected();p.link(0);
        run(6000);
        assertFalse("no reading says that weight is on",p.alarm(now));
        p.link(1);readings=true;racked=false;takes=false;run(300);
        assertTrue(p.alarm(now));
    }
    @Test public void lateTickLetsTheAppCatchUp() {
        lifting();
        ticks=false;work=ui=false;run(1700);ticks=true;run(60);
        assertTrue("judged too early",p.armed());
        work=ui=true;run(3000);
        assertTrue(p.armed() && sent.isEmpty());
        ticks=false;work=false;run(700);ticks=true;run(260);
        assertEquals(GuardPolicy.Why.APP_STUCK,p.why());
    }
    @Test public void goodbye() {
        lifting();
        app(A,0,50,true);p.close(A,now);
        run(100);assertTrue("not with weight on",racked);
        assertFalse(p.closed(now));
        run(500);assertTrue(p.closed(now) && p.proven());
        p.done();
        assertEquals(0,p.session());
    }
    @Test public void goodbyeWithoutReadings() {
        lifting();racked=true;run(500);
        readings=false;run(400);p.close(A,now);run(5000);
        assertFalse(p.closed(now));
        run(5100);assertTrue(p.closed(now));
        assertFalse("the marker must stay",p.proven());
    }
    @Test public void appDiesWithWeightOff() {
        lifting();racked=true;run(500);
        p.appGone(A,now);run(100);
        assertTrue(sent.isEmpty());
        assertTrue(p.reopen(now));
        racked=false;run(100);
        assertTrue("a handle pressed with no app",racked);
    }
    @Test public void screenStaysOnForWeight() {
        p.open(A,false,now);app(A,0,50,true);run(400);p.arm(A,now);
        assertFalse(p.awake());
        app(A,1,300,true);run(50);assertTrue(p.awake());
        app(A,0,50,true);run(50);assertFalse(p.awake());
        racked=false;run(50);assertTrue(p.awake());
    }
}
