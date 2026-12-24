package app.homegym;

import static org.junit.Assert.*;
import static app.homegym.WatchPackets.*;
import static app.homegym.WatchPacketsTest.bytes;
import static app.homegym.WatchPacketsTest.hex;
import java.util.Arrays;
import org.json.JSONObject;
import org.junit.Test;

public class WatchOnTest {
    @Test public void theTapThatTurnsWeightOn() throws Exception {
        JSONObject g=TestData.read("watch.json").getJSONObject("on");
        assertTrue(optIn(bytes(g.getString("optIn")),1));
        byte[] live=bytes(g.getString("live"));
        hub.ready();
        Live v=new Live();
        v.open=v.mayChange=v.known=v.bar=v.loaded=v.playing=v.phone=true;
        v.people=3;v.turn=2;v.weight=82.5;v.low=10;v.high=200;v.mode=1;
        hub.show(v);air.link("A");air.greet("A",1);air.link("B");air.greet("B",0);w.run(500);
        byte[] read=bytes(air.read("A",LIVE_OUT,0).substring(2));
        read[10]=0x23;read[11]=0x45; // independent words and music counters
        assertArrayEquals(live,read);
        live[1]&=127;
        assertEquals(g.getString("challenge"),hex(challenge(live,1,0xab,254,0xefcdab8967452301L)));
        Command tap=command(bytes(g.getString("on")));
        assertTrue(tap.on());assertEquals(1,tap.wearer);assertEquals(0xab,tap.generation);
        assertEquals(254,tap.serial);assertEquals(0xefcdab8967452301L,tap.nonce);
        for(String key:new String[]{"off","pause"})assertTrue(command(bytes(g.getString(key))).urgent());
        assertEquals(-1,command(bytes(g.getString("oldOn"))).generation);
    }

    private final WatchHubTest.World w=new WatchHubTest.World();
    private final WatchHubTest.Air air=new WatchHubTest.Air(w);
    private final WatchHub hub=air.hub=new WatchHub(w,air);
    private void join(String a){
        air.link(a);air.greet(a,0);
        assertEquals("0 ",air.write(a,HELLO_IN,8,1,0));
    }
    private void start(){
        Live l=WatchHubTest.open(3);l.turn=l.eligible=1;
        hub.ready();hub.show(l);join("A");w.run(300);
    }
    private byte[] tap(){
        byte[] b=bytes(air.read("A",LIVE_OUT,0).substring(2));
        assertEquals(9,b[0]);
        return response(b);
    }
    private static byte[] response(byte[] b) {
        byte[] c={10,1,(byte)((b[2]&255)>>7),0,0,0,0,0,0,0,0,0,0};
        System.arraycopy(b,10,c,3,10);
        return c;
    }
    private String send(byte[] b){return air.write("A",COMMAND_IN,b);}
    private void queue(byte[] b){hub.write("A",++air.request,COMMAND_IN,b,true);}

    @Test public void onlyReadyWatchGetsOnePerSecondAndOrdinaryLiveRenewsIt() {
        start();air.link("B");air.greet("B",1);
        air.write("B",HELLO_IN,8,1,1);
        air.link("C");air.greet("C",0);
        w.run(500);air.told.clear();w.run(10000);
        assertEquals(10,air.told.size());
        for(String note:air.told)assertTrue(note,note.startsWith("A 4 09") && note.length()==44);
        Live l=WatchHubTest.open(3);l.turn=l.eligible=1;l.playing=true;
        air.told.clear();hub.show(l);w.run(900);
        assertEquals(3,air.told.size());
        assertTrue(air.told.get(0).startsWith("A 4 09"));
        assertTrue(air.told.get(1).startsWith("B 4 03"));
        assertTrue(air.told.get(2).startsWith("C 4 03"));
        assertEquals("129 ",air.write("C",COMMAND_IN,4,2,0,1));
    }
    @Test public void overlapIsUsableOnceAndReorderingCannotStartTwice(){
        start();
        byte[] a=tap();w.run(1100);
        byte[] b=tap();
        assertFalse(Arrays.equals(a,b));
        assertEquals("0 ",send(a));assertEquals("129 ",send(a));assertEquals("129 ",send(b));
        byte[] c=tap();queue(c);queue(c);w.run(30);
        assertEquals("[2/0/1, 2/0/1]",w.wishes.toString());
    }
    @Test public void exactFormatWearerAndConnection(){
        start();join("B");
        byte[] c=tap();
        assertEquals("129 ",air.write("B",COMMAND_IN,c));
        for(int i=0;i<c.length;i++){
            byte[] bad=c.clone();bad[i]^=1;
            assertFalse("byte "+i,"0 ".equals(send(bad)));
            assertFalse("length "+i,"0 ".equals(send(Arrays.copyOf(c,i))));
        }
        assertFalse("0 ".equals(send(Arrays.copyOf(c,14))));
        air.drop("A",8);join("A");assertEquals("129 ",send(c));
        queue(tap());air.drop("A",8);join("A");w.run(100);
        queue(tap());air.write("A",HELLO_IN,7,1,0);w.run(100);
        assertTrue(w.wishes.isEmpty());
    }
    @Test public void binderAlreadySawAStopOrReconnectBeforeTheLinkThread(){
        start();
        queue(tap());air.connection=new Object();w.run(50);
        assertEquals("129 ",air.answers.get(air.request));
        byte[] old=tap();air.connection=new Object();
        assertEquals("129 ",send(old));assertTrue(w.wishes.isEmpty());
    }
    @Test public void workoutChangeAndReturnEvenWithIdenticalTurnAndWeight() throws Exception {
        WatchDeskTest.Table one=WatchDeskTest.solo(),two=WatchDeskTest.solo();
        int generation=one.live().generation;
        one.desk.show(one.r.v,one.r.now);
        assertEquals(generation,one.live().generation);
        one.desk.show(two.r.v,one.r.now);one.desk.show(one.r.v,one.r.now);
        assertNotEquals(generation,one.live().generation);
        generation=one.live().generation;
        one.desk.stop();assertNotEquals(generation,one.live().generation);
    }
    @Test public void issueTimeWinsEvenWhenBothThreadsStall(){
        start();byte[] c=tap();w.run(1979);
        assertEquals("0 ",send(c)); // 1999 ms on main
        c=tap();w.run(1980);assertEquals("129 ",send(c));
        c=tap();w.run(900);queue(c);w.now+=1101;w.run(0);
        assertEquals("129 ",air.answers.get(air.request));
        c=tap();w.now--;assertEquals("129 ",send(c));
        c=tap();w.now+=3000;assertEquals("129 ",send(c));
        assertEquals(1,w.wishes.size());
    }
    @Test public void endRetiresAnOnAlreadyWaitingForMain() {
        start();queue(tap());
        assertEquals("0 ",air.write("A",COMMAND_IN,4,END,0));
        assertEquals("[12/0/0]",w.wishes.toString());
    }
    @Test public void partnerStopCancelsAcrossThreadsEvenWhenAlreadyOff(){
        start();air.link("B");air.greet("B",1);
        for(byte[] stop:new byte[][]{{4,2,1,0},{4,3,1}}) {
            byte[] old=tap();queue(tap());
            assertEquals("0 ",air.write("B",COMMAND_IN,stop));
            assertEquals("129 ",send(old));
        }
        assertEquals("[2/1/0, 3/1/0]",w.wishes.toString());
    }
    @Test public void mainSeesChangesEvenBeforeBluetoothHasItsPicture() throws Exception {
        WatchDeskTest.Table t=WatchDeskTest.solo();
        WatchHubTest.World world=new WatchHubTest.World(){
            @Override public void command(Command c,WatchHub.Answer a){
                later(()->{
                    if(a.begin(t.desk.generation(),t.desk.sessionId()))a.send(t.desk.run(c,t,k->false,t.r.now));
                },busy);
            }
        };
        WatchHubTest.Air radio=new WatchHubTest.Air(world);
        WatchHub h=radio.hub=new WatchHub(world,radio);
        h.ready();h.show(t.live());radio.link("A");radio.greet("A",0);
        radio.write("A",HELLO_IN,8,1,0);world.run(500);
        for(LiftIntent.Kind change:new LiftIntent.Kind[]{LiftIntent.Kind.PAUSE,LiftIntent.Kind.STEP_WEIGHT,LiftIntent.Kind.NEXT,null}){
            h.show(t.live());world.run(500);
            byte[] b=bytes(radio.read("A",LIVE_OUT,0).substring(2));
            assertEquals(9,b[0]);
            h.write("A",++radio.request,COMMAND_IN,response(b),true);
            if(change==LiftIntent.Kind.STEP_WEIGHT)t.r.act(change,1);
            else if(change!=null)t.r.act(change);
            if(change==LiftIntent.Kind.PAUSE)t.r.act(LiftIntent.Kind.RESUME);
            world.run(25);t.r.run(3000);
            assertEquals(String.valueOf(change),change==null?"0 ":"129 ",radio.answers.get(radio.request));
            assertEquals(change==null,t.r.m.on);
        }
    }
}
