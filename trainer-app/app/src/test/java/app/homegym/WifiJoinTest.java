package app.homegym;

import org.junit.Before;
import org.junit.Test;
import java.util.Arrays;
import java.util.Collections;
import static org.junit.Assert.*;

/** The trainer never ends up without a network because somebody tried another one. */
public class WifiJoinTest {
    private long clock=1000000;
    private String mark="";
    private int marks;
    private final FakeWifi wifi=new FakeWifi(()->clock);
    private final WifiJoin.Mark paper=new WifiJoin.Mark() {
        public String read(){return mark;}
        public void write(String s){mark=s;marks++;}
    };
    private WifiJoin join=new WifiJoin(wifi,paper);
    @Before public void around() {
        wifi.air.add(new FakeWifi.Net("Home",WifiPort.WPA,"home-pass",-50,5200,false,true));      // as on the trainer: no internet, but the server
        wifi.air.add(new FakeWifi.Net("Home 2",WifiPort.WPA,"second-pass",-60,2437,true,true));
        wifi.air.add(new FakeWifi.Net("Cafe",WifiPort.OPEN,"",-70,2412,false,false));
        wifi.air.add(new FakeWifi.Net("Old",WifiPort.WPA,"changed-pass",-65,2412,true,true));
        wifi.old("Home");wifi.old("Old");
        wifi.known("Old").password="the-pass-before";
        wifi.settle("Home");
    }
    /** Looks twice a second, as WifiDesk does, until it is over or the time is up. Seconds passed. */
    private double run(double seconds) {
        long from=clock;
        while(join.step!=WifiJoin.Step.IDLE && clock-from<seconds*1000){clock+=500;join.tick(wifi.internet() || wifi.server(),clock);}
        return (clock-from)/1000.;
    }
    private void add(String name,String password){join.start(name,password.isEmpty()?WifiPort.OPEN:WifiPort.WPA,password,false,-1,clock);}
    private void allAllowed(){for(FakeWifi.Known k:wifi.known)assertTrue(k.name,k.on);}

    @Test public void listenerGetsTheJoinStateAtTheTimeOfTheUpdate() {
        add("Home 2","second-pass");
        WifiJoin.Step step=join.step;
        WifiDesk.Look now=new WifiDesk.Look(wifi.now(),Collections.emptyList(),"",false,null,join,false,clock);
        run(60);
        assertEquals(WifiJoin.Step.IDLE,join.step);
        assertNotEquals(join.step,now.step);
        assertEquals(step,now.step);
        assertEquals("Home 2",now.target);
    }

    @Test public void aGoodPasswordStays() {
        add("Home 2","second-pass");
        assertEquals("1 Home",mark);                           // before anything can go wrong
        double s=run(60);
        assertTrue(join.good);assertEquals("Connected to “Home 2”.",join.news);
        assertTrue("took "+s,s<=6);
        assertEquals("Home 2",wifi.now().name);
        assertEquals("",mark);
        allAllowed();                                          // the old one may be used again when this one is gone
        assertEquals("save",wifi.calls.get(wifi.calls.size()-1));
    }
    /** The root helper that brings the trainer back takes the highest priority, whatever was joined here last week. */
    @Test public void theHelperComesBackToTheOneInUse() {
        assertEquals("Home",wifi.helper());
        add("Home 2","second-pass");run(60);
        assertEquals("Home 2",wifi.helper());
        join.start("Home",WifiPort.WPA,null,false,wifi.known("Home").id,clock);run(60);
        assertEquals("Home",wifi.now().name);
        assertEquals("back home by hand","Home",wifi.helper());
        assertEquals(42,wifi.known("Home").priority);          // not ours: never changed
    }
    @Test public void theHelperDoesNotChooseANetworkThatFailed() {
        add("Home 2","second-pass");run(60);
        join.start("Home",WifiPort.WPA,null,false,wifi.known("Home").id,clock);run(60);
        add("Home 2","second-pasS");run(60);                   // stays in the list
        assertEquals("Home",wifi.now().name);assertNotNull(wifi.known("Home 2"));
        assertEquals("Home",wifi.helper());
        add("Cafe","");run(60);
        assertEquals("Home",wifi.now().name);assertEquals("Home",wifi.helper());
    }
    @Test public void theHelperAfterACrash() {
        add("Home 2","second-pasS");run(2);
        assertEquals("Home 2",wifi.helper());
        join=new WifiJoin(wifi,paper);join.recover(clock);run(60);
        assertEquals("Home",wifi.now().name);assertEquals("Home",wifi.helper());
        add("Home 2","second-pass");run(4);clock+=20000;
        join=new WifiJoin(wifi,paper);join.recover(clock);run(10);
        assertEquals("Home 2",wifi.now().name);assertEquals("Home 2",wifi.helper());
    }
    @Test public void aWrongPasswordGoesBackAndIsNotKept() {
        add("Home 2","second-pasS");
        double s=run(60);
        assertFalse(join.good);
        assertEquals("“Home 2” did not accept the password. Back on “Home”.",join.news);
        assertTrue("took "+s,s<=10);
        assertEquals("Home",wifi.now().name);
        assertNull(wifi.known("Home 2"));
        allAllowed();
        assertEquals("",mark);
    }
    /** "Another network" with the name of the one in use: a wrong password would have replaced the right one, and then both were gone. */
    @Test public void theNetworkInUseKeepsItsPassword() {
        add("Home 2","second-pass");run(60);
        int before=wifi.calls.size(),wrote=marks;
        add("Home 2","second-pasS");
        assertEquals(WifiJoin.Step.IDLE,join.step);
        assertEquals("The trainer is on “Home 2” already.",join.news);
        assertEquals("nothing was touched",before,wifi.calls.size());
        assertEquals("",mark);assertEquals(wrote+1,marks);
        assertEquals("second-pass",wifi.known("Home 2").password);
        assertEquals("Home 2",wifi.now().name);
    }
    @Test public void aWrongNewPasswordForASavedNetworkDoesNotForgetIt() {
        add("Home 2","second-pass");run(60);
        join.start("Home",WifiPort.WPA,null,false,wifi.known("Home").id,clock);run(60);
        assertEquals("Home",wifi.now().name);
        add("Home 2","second-pasS");run(60);
        assertEquals("“Home 2” did not accept the password. Back on “Home”.",join.news);
        assertNotNull("still in the list",wifi.known("Home 2"));
        assertFalse("but Android must not try it by itself",wifi.known("Home 2").on);
        assertTrue(wifi.known("Home").on);
        join.start("Home 2",WifiPort.WPA,"second-pass",false,wifi.known("Home 2").id,clock);run(60);
        assertTrue(join.good);assertEquals("Home 2",wifi.now().name);allAllowed();
    }
    @Test public void tooFarAwayGivesUpAfterHalfAMinute() {
        wifi.air("Home 2").near=false;
        add("Home 2","second-pass");
        while(join.step==WifiJoin.Step.JOINING){clock+=500;join.tick(false,clock);}
        assertEquals(1030000,clock);
        assertEquals(WifiJoin.Step.RETURNING,join.step);
        run(60);
        assertEquals("“Home 2” did not answer. It may be too far away. Back on “Home”.",join.news);
        assertEquals("Home",wifi.now().name);
    }
    @Test public void noAddressIsSaidSo() {
        wifi.air("Home 2").address=false;
        add("Home 2","second-pass");
        run(90);
        assertEquals("“Home 2” gave the trainer no address. Back on “Home”.",join.news);
        assertEquals("Home",wifi.now().name);
    }
    @Test public void withoutInternetAndServerItAsksAndGoesBackByItself() {
        add("Cafe","");
        run(4.5);assertEquals(WifiJoin.Step.CHECKING,join.step);
        run(8);assertEquals(WifiJoin.Step.ASKING,join.step);
        assertTrue(join.left(clock)>=15);
        double s=run(60);
        assertFalse(join.good);
        assertEquals("“Cafe” has no internet, and your home server does not answer there. Back on “Home”.",join.news);
        assertTrue("back after "+(12.5+s),12.5+s<=36);
        assertEquals("Home",wifi.now().name);
    }
    @Test public void somebodyMayStayWithoutInternet() {
        add("Cafe","");
        run(13);
        join.stay();
        assertTrue(join.good);
        assertEquals("Cafe",wifi.now().name);
        allAllowed();
        assertEquals("",mark);
    }
    @Test public void connectedLateStillLeavesTimeToAnswer() {
        add("Cafe","");
        wifi.air("Cafe").near=false;
        run(20);
        wifi.air("Cafe").near=true;wifi.only(wifi.known("Cafe").id);
        run(5);
        assertEquals(WifiJoin.Step.CHECKING,join.step);
        assertTrue(join.left(clock)>=22);
    }
    @Test public void theBackButton() {
        add("Home 2","second-pass");
        run(1);
        join.back(clock);
        assertEquals(WifiJoin.Step.RETURNING,join.step);
        join.back(clock);join.stay();                          // too late for either
        run(60);
        assertEquals("Stopped. Back on “Home”.",join.news);
        assertEquals("Home",wifi.now().name);
        assertNull(wifi.known("Home 2"));
    }
    @Test public void aSavedNetworkOfAnotherAppWithAnOldPassword() {
        join.start("Old",WifiPort.WPA,null,false,wifi.known("Old").id,clock);
        run(60);
        assertEquals("The password saved for “Old” does not work any more. Back on “Home”.",join.news);
        assertNotNull(wifi.known("Old"));                      // not ours: neither forgotten nor asked for
        assertFalse(wifi.calls.contains("forget 2"));
        int before=wifi.calls.size(),wrote=marks;
        join.start("Old",WifiPort.WPA,"changed-pass",false,wifi.known("Old").id,clock);
        assertEquals("“Old” was saved by another app, and only that app can change its password.",join.news);
        assertEquals(WifiJoin.Step.IDLE,join.step);
        assertEquals(Collections.singletonList("add Old"),wifi.calls.subList(before,wifi.calls.size()));      // and the network in use stays
        assertEquals(wrote+1,marks);assertEquals("",mark);
        assertEquals("Home",wifi.now().name);
    }
    @Test public void withoutAnOldNetworkThereIsNothingToGoBackTo() {
        wifi.air("Home").near=false;clock+=1;
        assertFalse(wifi.now().joined());
        add("Home 2","wrong-pass");
        assertEquals("",mark);
        run(60);
        assertEquals("“Home 2” did not accept the password.",join.news);
        allAllowed();
        assertTrue(wifi.calls.contains("again"));
        add("Cafe","");
        run(60);
        assertTrue(join.good);                                 // better than nothing, no question
    }
    @Test public void theOldNetworkIsGoneToo() {
        add("Home 2","wrong-pass");
        wifi.air("Home").near=false;
        run(90);
        assertEquals("“Home 2” did not accept the password. “Home” does not answer now either. The trainer keeps trying.",join.news);
        allAllowed();
        assertEquals("",mark);
        assertTrue(Collections.frequency(wifi.calls,"only 1")>=2);
        wifi.air("Home").near=true;
        for(int i=0;i<60;i++){clock+=500;wifi.now();}
        assertEquals("Home",wifi.now().name);                  // Android finds it again without us
    }
    @Test public void aCrashInTheMiddleIsUndoneAtTheNextStart() {
        add("Home 2","second-pasS");
        run(2);
        assertEquals("1 Home",mark);
        join=new WifiJoin(wifi,paper);                         // a new process
        join.recover(clock);
        assertEquals(WifiJoin.Step.RETURNING,join.step);
        run(60);
        assertEquals("The app stopped while it changed the Wi-Fi. Back on “Home”.",join.news);
        assertEquals("Home",wifi.now().name);
        assertEquals("",mark);
        allAllowed();
    }
    @Test public void aCrashAfterItWorkedLeavesItAsItIs() {
        add("Home 2","second-pass");
        run(4);clock+=20000;
        join=new WifiJoin(wifi,paper);
        join.recover(clock);
        assertEquals("1 Home",mark);                           // not before it is seen to work
        run(10);
        assertEquals(WifiJoin.Step.IDLE,join.step);assertTrue(join.good);
        assertEquals("Home 2",wifi.now().name);
        assertEquals("",mark);allAllowed();
    }
    /** The new network linked, the app died, and nobody had seen yet whether the home server answers there. */
    @Test public void aCrashOnANetworkThatLeadsNowhere() {
        add("Cafe","");
        run(6);clock+=20000;
        assertEquals("Cafe",wifi.now().name);
        join=new WifiJoin(wifi,paper);
        join.recover(clock);
        run(9);assertEquals(WifiJoin.Step.ASKING,join.step);assertEquals("Cafe",join.target);
        run(60);
        assertFalse(join.good);
        assertEquals("“Cafe” has no internet, and your home server does not answer there. Back on “Home”.",join.news);
        assertEquals("Home",wifi.now().name);assertEquals("",mark);
        assertFalse("Android must not go there again by itself",wifi.known("Cafe").on);
    }
    @Test public void nothingToRecover() {
        join.recover(clock);
        assertTrue(wifi.calls.isEmpty());
        mark="7 A network that is gone";
        join.recover(clock);
        assertEquals("",mark);allAllowed();
        assertEquals("Home",wifi.now().name);
    }
    @Test public void wifiTurnedOffInTheMiddle() {
        add("Home 2","second-pass");
        run(1);
        wifi.turn(false);
        run(2);
        assertEquals("Wi-Fi was turned off.",join.news);
        assertEquals("",mark);
        join.start("Home 2",WifiPort.WPA,"second-pass",false,-1,clock);
        assertEquals("Wi-Fi is off.",join.news);
    }
    @Test public void androidGoesBackByItself() {
        wifi.air("Home 2").near=false;
        add("Home 2","second-pass");
        run(5);
        wifi.known("Home").on=true;wifi.settle("Home");        // Android 6 allows all networks again after some failures
        run(60);
        assertEquals("“Home 2” did not answer. Back on “Home”.",join.news);
        allAllowed();
    }
    @Test public void oneAtATime() {
        add("Home 2","second-pass");
        int n=wifi.calls.size();
        add("Cafe","");
        assertEquals("Home 2",join.target);
        assertEquals(n,wifi.calls.size());
    }

    // ---- the list and its words

    @Test public void everyNameOnceKnownFirst() {
        WifiPort.Now now=wifi.now();
        assertEquals("[Old/1/3/2, Attic/1/4/-1, Home 2/1/3/-1, Zoo/0/3/-1, Works/2/1/-1]",WifiList.rows(now,Arrays.asList(
                new WifiPort.Seen("Home",1,-50,5200),new WifiPort.Seen("Zoo",0,-61,2412),new WifiPort.Seen("Home 2",1,-80,2412),new WifiPort.Seen("Home 2",1,-60,5200),
                new WifiPort.Seen("",1,-40,2412),new WifiPort.Seen("Works",2,-85,2412),new WifiPort.Seen("Old",1,-62,2412),new WifiPort.Seen("Attic",1,-41,2412)),
                wifi.saved(),false).toString());
        assertEquals("[Old/1/-1/2]",WifiList.rows(now,Collections.<WifiPort.Seen>emptyList(),wifi.saved(),true).toString());
        assertEquals("[]",WifiList.rows(now,Collections.<WifiPort.Seen>emptyList(),wifi.saved(),false).toString());
    }
    @Test public void locks() {
        assertEquals(WifiPort.WPA,WifiList.lock("[WPA2-PSK-CCMP][ESS]"));
        assertEquals(WifiPort.WPA,WifiList.lock("[WPA-PSK-CCMP+TKIP][WPA2-PSK-CCMP+TKIP][WPS][ESS]"));
        assertEquals(WifiPort.WPA,WifiList.lock("[RSN-PSK+SAE-CCMP][ESS]"));
        assertEquals(WifiPort.OTHER,WifiList.lock("[WPA2-EAP-CCMP][ESS]"));
        assertEquals(WifiPort.OTHER,WifiList.lock("[RSN-SAE-CCMP][ESS]"));
        assertEquals(WifiPort.OTHER,WifiList.lock("[WEP][ESS]"));
        assertEquals(WifiPort.OPEN,WifiList.lock("[ESS]"));
        assertEquals(WifiPort.OPEN,WifiList.lock(null));
    }
    @Test public void passwords() {
        assertEquals("At least 8 characters",WifiList.wrong("1234567"));
        assertEquals("",WifiList.wrong("12345678"));
        String hex="0123456789abcdef0123456789ABCDEF0123456789abcdef0123456789abcdef";
        assertEquals("",WifiList.wrong(hex));
        assertEquals("",WifiList.wrong(hex.substring(1)));
        assertEquals("At most 63 characters",WifiList.wrong("g"+hex.substring(1)));
    }
    @Test public void signs() {
        assertEquals(4,WifiList.bars(-50));assertEquals(0,WifiList.bars(-100));assertEquals(2,WifiList.bars(-75));
        assertEquals("Strong signal  ·  5 GHz  ·  192.0.2.21",WifiList.details(wifi.now()));
        assertEquals("Connected, your home server answers",WifiList.state(false,true));
        assertEquals("Connected, but no internet and no home server",WifiList.state(false,false));
    }
    /** Whatever a password can have is on our keyboard, once in each look of it. */
    @Test public void theKeyboardHasEverySign() {
        StringBuilder all=new StringBuilder(" ");
        for(String s:KeyPad.LETTERS)all.append(s).append(s.toUpperCase(java.util.Locale.US));
        for(String s:KeyPad.SIGNS)all.append(s);
        for(char c=32;c<127;c++)assertTrue("missing "+c,all.indexOf(String.valueOf(c))>=0);
        assertEquals(4,KeyPad.LETTERS.length-1);
        for(String[] page:new String[][]{KeyPad.LETTERS,KeyPad.SIGNS})for(String row:page)assertTrue(row.length()<=10);
    }
}
