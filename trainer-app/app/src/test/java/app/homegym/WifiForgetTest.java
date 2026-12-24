package app.homegym;

import org.junit.Before;
import org.junit.Test;
import java.util.List;
import static org.junit.Assert.*;

/** "Forget" never leaves the trainer without a network. */
public class WifiForgetTest {
    private long clock=1000000;
    private String mark="";
    private final FakeWifi wifi=new FakeWifi(()->clock);
    private final WifiJoin join=new WifiJoin(wifi,new WifiJoin.Mark(){public String read(){return mark;}public void write(String s){mark=s;}});
    @Before public void around() {
        wifi.air.add(new FakeWifi.Net("Home",WifiPort.WPA,"home-pass",-50,5200,false,true));
        wifi.air.add(new FakeWifi.Net("Home 2",WifiPort.WPA,"second-pass",-60,2437,true,true));
        wifi.old("Home");wifi.settle("Home");
    }
    private void run(){for(int i=0;i<120 && join.step!=WifiJoin.Step.IDLE;i++){clock+=500;join.tick(wifi.internet() || wifi.server(),clock);}}
    private void both() {
        join.start("Home 2",WifiPort.WPA,"second-pass",false,-1,clock);run();
        assertEquals("Home 2",wifi.now().name);
    }
    private void home(){join.start("Home",WifiPort.WPA,null,false,wifi.known("Home").id,clock);run();assertEquals("Home",wifi.now().name);}
    private List<WifiList.Row> rows(){return WifiList.rows(wifi.now(),wifi.seen(),wifi.saved(),!wifi.blind().isEmpty());}

    @Test public void oneOfOursIsForgotten() {
        both();home();wifi.calls.clear();
        join.forget(wifi.known("Home 2").id,"Home 2");
        assertTrue(join.good);assertEquals("“Home 2” is forgotten.",join.news);
        assertNull(wifi.known("Home 2"));assertEquals("Home",wifi.now().name);
        assertEquals("[forget 2, save]",wifi.calls.toString());
    }
    @Test public void neverTheOneInUse() {
        both();wifi.calls.clear();
        join.forget(wifi.known("Home 2").id,"Home 2");
        assertFalse(join.good);assertEquals("“Home 2” stays until the trainer is on another network.",join.news);
        assertNotNull(wifi.known("Home 2"));assertTrue(wifi.calls.isEmpty());
    }
    @Test public void neverWhileThereIsNoOther() {
        both();
        wifi.air("Home").near=false;wifi.air("Home 2").near=false;clock+=10000;
        assertFalse(wifi.now().joined());wifi.calls.clear();
        join.forget(wifi.known("Home 2").id,"Home 2");
        assertFalse(join.good);assertTrue(wifi.calls.isEmpty());
    }
    @Test public void neverOneOfAnotherApp() {
        both();wifi.calls.clear();
        join.forget(wifi.known("Home").id,"Home");
        assertFalse(join.good);assertEquals("Android did not forget “Home”.",join.news);
        assertTrue(wifi.calls.isEmpty());
        home();
        join.forget(wifi.known("Home 2").id,"Another name");          // the numbers have changed since the page was drawn
        assertNotNull(wifi.known("Home 2"));
    }
    @Test public void notWhileANetworkIsBeingTried() {
        both();home();
        join.start("Home 2",WifiPort.WPA,null,false,wifi.known("Home 2").id,clock);wifi.calls.clear();
        join.forget(wifi.known("Home 2").id,"Home 2");
        assertTrue(wifi.calls.isEmpty());run();assertTrue(join.good);
    }
    @Test public void oursAreListedWhenTheyAreAwayAndOthersAreNot() {
        both();home();
        wifi.air.add(new FakeWifi.Net("Gone",WifiPort.WPA,"x",-60,2412,true,true));wifi.old("Gone");
        wifi.air("Gone").near=false;
        assertEquals("[Home 2/1/3/2/ours]",rows().toString());
        assertEquals("Saved",rows().get(0).words());
        wifi.air("Home 2").near=false;
        assertEquals("[Home 2/1/-1/2/ours]",rows().toString());
        assertTrue(rows().get(0).away);assertEquals("Saved, not in reach",rows().get(0).words());
        wifi.blind="location";                                         // nobody can say what is in reach
        assertEquals("[Home 2/1/-1/2/ours, Gone/1/-1/3]",rows().toString());
        assertFalse(rows().get(0).away);
    }
}
