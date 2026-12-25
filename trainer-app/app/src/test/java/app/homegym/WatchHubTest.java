package app.homegym;

import static org.junit.Assert.*;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Random;
import java.util.TreeMap;

/** Two watches and a trainer without Bluetooth: a made-up air in which links drop, storm and heal, and a clock moved by hand.
 *  What the air here does with an advertisement is what was seen on a trainer; a real one may do more. */
public class WatchHubTest {
    /** Clock, thread and people of the link. */
    static class World implements WatchHub.World {
        private static final class Job {final Runnable r;final long at;final int n;Job(Runnable r,long at,int n){this.r=r;this.at=at;this.n=n;}}
        private final PriorityQueue<Job> jobs=new PriorityQueue<>((a,b)->a.at!=b.at?Long.compare(a.at,b.at):a.n-b.n);
        private int serial;
        long now=1000000;
        final List<String> log=new ArrayList<>(),beats=new ArrayList<>(),wishes=new ArrayList<>();
        WatchCount count=WatchCount.NONE;
        String sessionId;
        int generation,status=0,busy=20;                         // how long the main thread takes
        @Override public long now(){return now;}
        @Override public void later(Runnable r,long ms){jobs.add(new Job(r,now+ms,serial++));}
        @Override public void cancel(Runnable r){jobs.removeIf(j->j.r==r);}
        @Override public void command(WatchPackets.Command c,WatchHub.Answer a){later(()->{if(!a.begin(generation,sessionId))return;wishes.add(c.what+"/"+c.wearer+"/"+c.value);a.send(status);},busy);}
        @Override public void heart(int wearer,int bpm){beats.add(wearer+":"+bpm);}
        @Override public void journal(String line){log.add(now+" "+line);}
        @Override public void count(WatchCount c){count=c;}
        void run(long ms) {
            for(long end=now+ms;;) {
                Job j=jobs.peek();
                if(j==null || j.at>end){now=end;return;}
                jobs.poll();now=Math.max(now,j.at);j.r.run();
            }
        }
        int lines(String part){int n=0;for(String l:log)if(l.contains(part))n++;return n;}
    }
    /** The air. Checks the promises of the link itself, whatever the test is about. */
    static final class Air implements WatchRadio {
        final World w;
        WatchHub hub;
        final Map<String,Long> up=new TreeMap<>();     // links, since when
        final Map<String,Integer> holds=new HashMap<>();
        final Map<String,Boolean> spoke=new HashMap<>();
        final List<String> told=new ArrayList<>();
        final Map<Integer,String> answers=new HashMap<>();
        final List<WatchModel> watches=new ArrayList<>();
        final Map<String,Runnable> ended=new HashMap<>();      // the other end of a link
        int address,adverts,starts,request;                    // every advertisement has a new address
        long onAirSince=-1;
        boolean stopCuts=true,sentComes=true,refuse,busy,mute;
        boolean quiet;                                         // Android's client stays: stopping should cut nobody
        boolean dead;                                          // a fourth link came through this advertisement
        int quick,room=3;
        final List<String> away=new ArrayList<>();             // phones that were sent away
        @Override public boolean quiet(){return quiet;}
        @Override public void hangUp(String a){assertTrue(up.containsKey(a));away.add(a);w.later(()->drop(a,22),30);}
        String patience="";                                    // what asking for a longer silence gives
        final List<String> asked=new ArrayList<>();
        boolean weightOn;
        Object connection=new Object();
        @Override public Current current(String address){Object token=connection;return ()->connection==token;}
        long lastStart=-1000000,shortestGap=Long.MAX_VALUE;      // between two advertisements that were started beside a link
        Air(World w){this.w=w;}
        private void calm(String what) {
            for(Map.Entry<String,Long> l:up.entrySet())assertTrue(what+" beside a link of "+(w.now-l.getValue())+" ms",w.now-l.getValue()>=5000);
            if(!up.isEmpty())assertFalse(what+" while weight is on",weightOn);
        }
        @Override public void open(Ear e){}
        @Override public void close(){}
        @Override public void advertise(boolean fast) {
            if(!quiet)calm("advertisement started");
            if(fast)quick++;
            dead=false;
            assertEquals("a second advertisement",0,adverts);
            adverts++;starts++;address++;
            if(!up.isEmpty()){shortestGap=Math.min(shortestGap,w.now-lastStart);}
            lastStart=w.now;
            if(refuse){adverts--;w.later(()->hub.advertising(4),30);return;}
            onAirSince=w.now+50;
            w.later(()->{for(WatchModel m:watches)m.look();},51);
            if(!mute)w.later(()->hub.advertising(0),50);
        }
        @Override public void silence() {
            if(!quiet)calm("advertisement stopped");
            assertEquals(1,adverts);
            adverts--;onAirSince=-1;
            if(stopCuts)for(String a:new ArrayList<>(up.keySet()))w.later(()->drop(a,8),15);
        }
        @Override public boolean hold(String a) {
            assertTrue("held before its first request",Boolean.TRUE.equals(spoke.get(a)));
            holds.merge(a,1,Integer::sum);
            return up.containsKey(a);
        }
        Request pending;
        @Override public void patience(String a,Request request) {
            assertTrue("asked before it was held",holds.containsKey(a));
            assertTrue("asked a link that is over",up.containsKey(a));
            assertTrue("asked while the watch still settles the link",w.now-up.get(a)>=5000);
            asked.add(a);
            if(patience==null)pending=request;else request.done(patience);
        }
        @Override public boolean tell(String a,int digit,byte[] v) {
            assertFalse("two at once",busy);
            if(!up.containsKey(a))return false;
            told.add(a+" "+digit+" "+WatchPacketsTest.hex(v));
            busy=true;
            if(sentComes)w.later(()->{busy=false;hub.sent();},12);
            return true;
        }
        @Override public void answer(String a,int r,int status,int offset,byte[] v){assertNull("answered twice",answers.put(r,status+" "+WatchPacketsTest.hex(v)));}

        boolean onAir(){return adverts==1 && !dead && onAirSince>=0 && w.now>=onAirSince;}
        /** The trainer bears three. A fourth dies at once and takes the advertisement with it. */
        void link(String a) {
            assertFalse(up.containsKey(a));up.put(a,w.now);spoke.put(a,false);hub.connected(a,0);
            if(up.size()>room){dead=true;w.later(()->drop(a,8),780);}
        }
        void drop(String a,int status){if(up.remove(a)==null)return;hub.disconnected(a,status);Runnable e=ended.remove(a);if(e!=null)e.run();}
        /** Bluetooth is switched off: everything ends and nobody says so. */
        void off(){adverts=0;onAirSince=-1;for(String a:new ArrayList<>(up.keySet())){up.remove(a);Runnable e=ended.remove(a);if(e!=null)e.run();}}
        String write(String a,int digit,int... v){byte[] b=new byte[v.length];for(int i=0;i<b.length;i++)b[i]=(byte)v[i];return write(a,digit,b);}
        String write(String a,int digit,byte[] b){spoke.put(a,true);hub.write(a,++request,digit,b,true);w.run(digit==WatchPackets.COMMAND_IN?25:0);return answers.get(request);}
        String read(String a,int digit,int offset){spoke.put(a,true);hub.read(a,++request,digit,offset);return answers.get(request);}
        String listen(String a,int digit,byte[] v){spoke.put(a,true);hub.subscribed(a,++request,digit,v,true);return answers.get(request);}
        /** All a Home Gym watch does after it has linked. */
        void greet(String a,int wearer) {
            for(int d:new int[]{WatchPackets.STATE_OUT,WatchPackets.LIVE_OUT,WatchPackets.CUE_OUT})assertEquals("0 ",listen(a,d,new byte[]{1,0}));
            assertEquals("0 ",write(a,WatchPackets.HELLO_IN,7,wearer,0,'W','0'+wearer));
        }
    }
    static WatchPackets.Live open(int people){WatchPackets.Live l=new WatchPackets.Live();l.open=true;l.people=people;l.known=true;l.weight=40;l.low=5;l.high=100;l.mode=1;l.move="Bench Press";return l;}

    private final World w=new World();
    private final Air air=new Air(w);
    private final WatchHub hub=air.hub=new WatchHub(w,air);

    // ---- packets through the link

    @Test public void oldOnIsIndistinguishableFromANewPress() {
        hub.ready();air.link("A");air.greet("A",0);hub.show(open(1));
        w.run(1000);air.write("A",WatchPackets.HEART_IN,1,0,120);
        w.run(3000);air.write("A",WatchPackets.HEART_IN,1,0,121);
        w.run(900);air.write("A",WatchPackets.HEART_IN,1,0,122);
        w.run(200);
        assertEquals("129 ",air.write("A",WatchPackets.COMMAND_IN,4,WatchPackets.WEIGHT,0,1));
        for(int delay:new int[]{0,1,100,1500,2100,6000}) {
            w.run(delay);
            air.write("A",WatchPackets.HEART_IN,1,0,123);
            assertEquals("129 ",air.write("A",WatchPackets.COMMAND_IN,4,WatchPackets.WEIGHT,0,1,0));
        }
        air.drop("A",8);air.link("A");air.greet("A",0);w.run(3000);
        assertEquals("129 ",air.write("A",WatchPackets.COMMAND_IN,4,WatchPackets.WEIGHT,0,1));
        hub.write("A",999,WatchPackets.COMMAND_IN,new byte[]{4,2,0,1},false);
        w.now+=5000;w.run(0);
        assertTrue(w.wishes.isEmpty());
        assertEquals("0 ",air.write("A",WatchPackets.COMMAND_IN,4,WatchPackets.WEIGHT,0,0));
        assertEquals("0 ",air.write("A",WatchPackets.COMMAND_IN,4,WatchPackets.PAUSE,0));
        assertEquals("[2/0/0, 3/0/0]",w.wishes.toString());
    }

    /** A link that is held and five seconds old is asked once to live through a longer silence; the journal has it, and what came of it. */
    @Test public void aHeldLinkIsAskedOnceToBearALongerSilence() {
        air.patience=WatchRadio.ASKED;
        hub.ready();air.link("A");
        w.run(500);assertTrue("nothing before its first request",air.asked.isEmpty());
        air.greet("A",0);hub.show(open(1));
        w.run(4000);assertTrue("nor in its first seconds",air.asked.isEmpty());
        for(int i=0;i<20;i++){w.run(1000);air.write("A",WatchPackets.HEART_IN,1,0,120);}
        assertEquals("[A]",air.asked.toString());
        assertTrue(w.log.toString(),w.log.toString().contains("HR_BRIDGE_PATIENCE asked ms=5"));
        w.run(4000);air.write("A",WatchPackets.HEART_IN,1,0,120);
        w.run(6100);air.drop("A",8);w.run(50);
        String line=null;
        for(String s:w.log)if(s.contains(" ms=") && s.contains("A"))line=s;
        assertNotNull(w.log.toString(),line);
        assertTrue(line,line.contains(" gap=4000 patient"));
        assertTrue(line,line.matches(".* silent=61\\d\\d .*"));
        air.link("C");w.run(9000);
        air.link("B");air.greet("B",0);w.run(1000);air.drop("B",19);w.run(9000);
        assertEquals("neither one that never spoke nor one that is over","[A]",air.asked.toString());
        air.link("B");air.greet("B",0);w.run(7000);
        assertEquals("a new link is asked again","[A, B]",air.asked.toString());
    }
    @Test public void withoutTheSwitchNothingChangesInTheJournal() {
        hub.ready();air.link("A");air.greet("A",0);w.run(9000);
        assertTrue(w.log.toString(),w.log.toString().contains("HR_BRIDGE_HOLD A ok=true links=1"));
        assertFalse(w.log.toString(),w.log.toString().contains("PATIENCE"));
    }
    /** A tap for a silent watch would wait with the rest and come at the wrong moment. */
    @Test public void aSilentPatientWatchGetsNoTaps() {
        for(String patience:new String[]{"",WatchRadio.ASKED}) {
            World w=new World();Air air=new Air(w);
            WatchHub hub=air.hub=new WatchHub(w,air);
            air.patience=patience;
            hub.ready();air.link("A");air.greet("A",0);hub.show(open(1));
            for(int i=0;i<7;i++){w.run(1000);air.write("A",WatchPackets.HEART_IN,1,0,120);}
            hub.cue(false,2,1);w.run(400);
            assertTrue(air.told.toString(),air.told.toString().contains("A 7 "));
            w.run(2100);air.told.clear();
            hub.cue(false,1,1);w.run(400);
            assertEquals(patience.isEmpty(),air.told.toString().contains("A 7 "));
            air.write("A",WatchPackets.HEART_IN,1,0,120);air.told.clear();
            hub.cue(false,0,1);w.run(400);
            assertTrue("back again",air.told.toString().contains("A 7 "));
        }
    }
    @Test public void noRequestResultCanAuthorizeWeightOn() {
        for(String patience:new String[]{"",WatchRadio.ASKED,"failed:NoSuchFieldException"}) {
            World w=new World();Air air=new Air(w);
            WatchHub hub=air.hub=new WatchHub(w,air);
            air.patience=patience;
            hub.ready();air.link("A");air.greet("A",0);hub.show(open(1));
            for(int i=0;i<7;i++){w.run(1000);air.write("A",WatchPackets.HEART_IN,1,0,120);}
            w.run(2500);air.write("A",WatchPackets.HEART_IN,1,0,121);w.run(100);
            assertEquals(patience, "129 ",air.write("A",WatchPackets.COMMAND_IN,4,WatchPackets.WEIGHT,0,1));
            assertEquals("weight off never waits","0 ",air.write("A",WatchPackets.COMMAND_IN,4,WatchPackets.WEIGHT,0,0));
        }
    }

    @Test public void onlyAnExplicitWatchOnThisLinkIsAsked() {
        air.room=9;
        hub.ready();
        for(String a:new String[]{"reader","phone","beat","malformed","watch"})air.link(a);
        air.read("reader",WatchPackets.STATE_OUT,0);
        air.write("phone",WatchPackets.HELLO_IN,7,0,1);
        air.write("beat",WatchPackets.HEART_IN,1,1,95);
        air.write("malformed",WatchPackets.HELLO_IN,7,1,0,255);
        air.greet("watch",0);
        w.run(7000);
        assertEquals("[watch]",air.asked.toString());
        air.drop("watch",8);air.link("watch");air.read("watch",WatchPackets.LIVE_OUT,0);
        air.write("watch",WatchPackets.HEART_IN,1,0,100);
        w.run(7000);
        assertEquals("[watch]",air.asked.toString());
        air.greet("watch",0);w.run(1100);
        assertEquals("[watch, watch]",air.asked.toString());
    }

    @Test public void noFirstBeatOrInvalidBeatCannotRefreshCues() {
        air.patience=WatchRadio.ASKED;
        hub.ready();air.link("A");air.greet("A",0);w.run(6000);
        hub.cue(false,1,1);w.run(400);
        assertFalse(air.told.toString().contains("A 7 "));
        air.write("A",WatchPackets.HEART_IN,1,0,95);w.run(2100);
        for(int[] bad:new int[][]{{1,0},{1,0,0},{1,0,255},{1,0,95,1},{1,1,95},{1,8,95},{2,0,95}})
            air.write("A",WatchPackets.HEART_IN,bad);
        air.write("A",99,1,0,95);
        hub.write("A",999,WatchPackets.HEART_IN,new byte[]{1,0,96},true,w.now-3000);
        assertEquals("[0:95]",w.beats.toString());
        hub.cue(false,1,1);w.run(400);
        assertFalse(air.told.toString().contains("A 7 "));
    }

    @Test public void aBlockedUpdateCannotBlockStopsOrMarkANewConnection() {
        air.patience=null;
        hub.ready();air.link("A");air.greet("A",0);w.run(6000);
        WatchRadio.Request old=air.pending;
        assertTrue(old.current());
        assertEquals("0 ",air.write("A",WatchPackets.COMMAND_IN,4,WatchPackets.WEIGHT,0,0));
        assertEquals("0 ",air.write("A",WatchPackets.COMMAND_IN,4,WatchPackets.PAUSE,0));
        air.drop("A",8);air.link("A");air.greet("A",0);
        assertFalse(old.current());
        old.done(WatchRadio.ASKED);
        assertEquals(0,w.lines("PATIENCE"));
    }

    @Test public void lateStopAfterDisconnectDoesNotDisableTheNextLink() {
        hub.ready();hub.show(open(1));air.link("A");air.greet("A",0);w.run(500);
        air.drop("A",8);
        air.write("A",WatchPackets.COMMAND_IN,4,WatchPackets.WEIGHT,0,0);
        assertEquals("[2/0/0]",w.wishes.toString());
        air.link("A");air.greet("A",0);
        assertEquals("0 ",air.write("A",WatchPackets.COMMAND_IN,4,WatchPackets.END,0));
        assertEquals("[2/0/0, 12/0/0]",w.wishes.toString());
    }

    @Test public void anIntroducedWristCannotEndOrEditForTheOtherOne() {
        hub.ready();hub.show(open(3));air.link("A");air.greet("A",0);air.link("B");air.greet("B",1);w.run(500);
        for(int what:new int[]{WatchPackets.END,WatchPackets.NEXT,WatchPackets.BACK,WatchPackets.SET_WEIGHT})
            assertNotEquals("0 ",air.write("B",WatchPackets.COMMAND_IN,4,what,0,80));
        assertTrue(w.wishes.isEmpty());
        assertEquals("0 ",air.write("B",WatchPackets.COMMAND_IN,4,WatchPackets.WEIGHT,0,0));
    }

    @Test public void endDuringASlowScreen() {
        WatchPackets.Live live=open(1);
        live.sessionId=w.sessionId="original";
        hub.ready();hub.show(live);air.link("A");air.greet("A",0);w.run(500);
        w.busy=2001+new Random(6).nextInt(1000);
        hub.write("A",900,WatchPackets.COMMAND_IN,new byte[]{4,WatchPackets.END,0},true);
        air.drop("A",8);w.run(3500);
        assertEquals("[12/0/0]",w.wishes.toString());
    }

    @Test public void disconnectAfterEndDoesNotCancelItBeforeMain() {
        WatchPackets.Live live=open(1);
        live.sessionId=w.sessionId="original";
        hub.ready();hub.show(live);air.link("A");air.greet("A",0);w.run(500);
        hub.write("A",900,WatchPackets.COMMAND_IN,new byte[]{4,WatchPackets.END,0},true);
        air.drop("A",8);w.run(100);
        assertEquals("[12/0/0]",w.wishes.toString());
        assertFalse(air.answers.containsKey(900));
        air.link("A");air.greet("A",0);
        hub.write("A",901,WatchPackets.COMMAND_IN,new byte[]{4,WatchPackets.END,0},true);
        w.sessionId="another";w.run(100);
        assertEquals("129 ",air.answers.get(901));
        assertEquals("[12/0/0]",w.wishes.toString());
    }

    @Test public void mainBeatsDelayedTimeoutAndOldRequestsCannotCrossReconnect() {
        hub.ready();air.link("A");air.greet("A",0);w.run(3000);
        hub.write("A",900,WatchPackets.COMMAND_IN,new byte[]{4,1,0,80},true);
        w.now+=3000;w.run(0); // main was due first, but both threads stalled
        assertEquals("129 ",air.answers.get(900));
        hub.write("A",901,WatchPackets.COMMAND_IN,new byte[]{4,1,0,80},true);
        hub.write("A",902,WatchPackets.COMMAND_IN,new byte[]{4,2,0,0},true);
        hub.write("A",903,WatchPackets.COMMAND_IN,new byte[]{4,3,0},true);
        air.drop("A",8);air.link("A");air.greet("A",0);
        w.now+=3000;w.run(0);
        assertEquals("[2/0/0, 3/0/0]",w.wishes.toString());
        for(int i=901;i<=903;i++)assertFalse(air.answers.containsKey(i));
    }

    /** Every request a watch can make, right and wrong ones. */
    @Test public void everyRequestIsAnswered() throws Exception {
        JSONObject g=TestData.read("watch.json");
        JSONArray steps=g.getJSONArray("steps"),asks=g.getJSONArray("asks");
        w.now=steps.getJSONObject(0).getLong("t")-5000;
        hub.ready();
        air.link("A");air.greet("A",0);
        // The same workouts in the same order, so that the counters stand where they stood there.
        WatchPackets.Live v=null;
        for(int i=0;i<steps.length();i++) {
            JSONObject s=steps.getJSONObject(i);
            if(s.has("cue"))continue;
            JSONObject in=s.getJSONObject("in");
            if((in.getInt("watches")&2)!=0!=air.up.containsKey("B")){if(air.up.containsKey("B"))air.drop("B",8);else {air.link("B");air.greet("B",1);}w.run(0);}
            w.run(s.getLong("t")-w.now);
            hub.show(v=WatchPacketsTest.live(in));
        }
        w.run(300);
        w.status=WatchPackets.UNKNOWN;                 // WatchDesk's answer to a number it does not know, checked in WatchDeskTest
        assertEquals(65,asks.length());
        for(int i=0;i<asks.length();i++) {
            JSONObject a=asks.getJSONObject(i);
            String want=a.getJSONArray("answer").getInt(0)+" "+a.getJSONArray("answer").getString(1),at=a.toString();
            if(a.has("read")) {
                if(a.getInt("read")==WatchPackets.LIVE_OUT && v.rest!=0 && !v.frozen)w.run(Math.max(0,a.getLong("t")-w.now));
                String got=air.read("A",a.getInt("read"),a.getInt("offset"));
                // Byte 14, who is here, is kept for six seconds after a drop: our own choice.
                if(a.getInt("read")!=WatchPackets.LIVE_OUT)assertEquals(at,want,got);else assertEquals(at,want.length(),got.length());
            }
            else if(a.has("write"))assertEquals(at,want,air.write("A",a.getInt("write"),WatchPacketsTest.bytes(a.getString("value"))));
            else {
                assertEquals(at,want,air.listen("A",a.getInt("cccd"),WatchPacketsTest.bytes(a.getString("value"))));
                hub.subscription("A",++air.request,a.getInt("cccd"));
                assertEquals(at,a.getJSONArray("after").getInt(0)+" "+a.getJSONArray("after").getString(1),air.answers.get(air.request));
            }
        }
    }
    @Test public void twoWatchesAndAPhoneAtOnce() {
        hub.ready();
        hub.show(open(3));
        WatchModel a=new WatchModel(air,"A",0),b=new WatchModel(air,"B",1);
        w.run(3000);
        air.link("P");                                 // the iPhone listens to the state only and never says whose it is
        air.listen("P",WatchPackets.STATE_OUT,new byte[]{1,0});
        w.run(3000);
        assertEquals(2,w.count.watches());assertEquals(1,w.count.others);assertTrue(w.count.onAir);
        assertEquals("W0",w.count.by[0].name);assertEquals(100,w.count.by[0].bpm(w.now));assertEquals(101,w.count.by[1].bpm(w.now));
        assertEquals(3,WatchPacketsTest.bytes(air.read("A",WatchPackets.LIVE_OUT,0).substring(2))[14]);
        air.told.clear();
        WatchPackets.Live v=open(3);v.weight=42.5;v.turn=2;
        hub.show(v);w.run(400);
        assertEquals("only who listens","[A 4, B 4]",heads(air.told));
        air.told.clear();
        hub.cue(false,2,1);w.run(400);
        assertEquals("[A 7 0500020101, B 7 0500020101]",air.told.toString());
        // Each asks something at the same moment: each gets its own answer.
        w.status=0;
        hub.write("A",901,WatchPackets.COMMAND_IN,new byte[]{4,1,0,90,0},true);
        w.status=0x84;
        hub.write("B",902,WatchPackets.COMMAND_IN,new byte[]{4,2,1,0,0},true);
        w.run(100);
        assertEquals("[1/0/90, 2/1/0]",w.wishes.toString());
        assertTrue(air.answers.containsKey(901) && air.answers.containsKey(902));
        air.told.clear();
        hub.show(new WatchPackets.Live());w.run(400);
        assertTrue("the phone hears of the end too: "+air.told,air.told.contains("P 3 020000"));
        assertEquals("one advertisement for all three",1,air.starts);
        assertEquals(1,(int)air.holds.get("A"));assertEquals(1,(int)air.holds.get("P"));
    }
    private static String heads(List<String> told){List<String> h=new ArrayList<>();for(String s:told)h.add(s.substring(0,3));return h.toString();}

    // ---- what goes out

    @Test public void manyChangesBecomeAFewMessagesAndTheLastOneArrives() {
        hub.ready();air.link("A");air.greet("A",0);w.run(1000);air.told.clear();
        for(int i=0;i<200;i++){WatchPackets.Live v=open(1);v.weight=5+i*.5;hub.show(v);w.run(20);}       // 4 s, fifty a second
        w.run(500);
        assertTrue(air.told.size()+" messages",air.told.size()<=19);
        assertEquals(air.read("A",WatchPackets.LIVE_OUT,0).substring(2),air.told.get(air.told.size()-1).substring(4));
    }
    @Test public void aLostConfirmationHoldsNothingUp() {
        hub.ready();air.link("A");air.greet("A",0);w.run(1000);air.told.clear();
        air.sentComes=false;
        hub.cue(false,2,1);hub.cue(false,1,1);
        w.run(299);assertEquals(1,air.told.size());
        air.busy=false;w.run(2);assertEquals("goes on by itself",2,air.told.size());
        // Radio stuck for two seconds: a tap that comes late would tell a wrong number.
        air.busy=false;w.run(301);
        hub.cue(false,0,1);
        for(int i=0;i<5;i++)hub.cue(true,2,1);
        air.told.clear();
        for(int i=0;i<10;i++){air.busy=false;w.run(300);}
        assertTrue("late taps are dropped: "+air.told,air.told.size()<=3);
    }
    @Test public void aRestIsToldWithTheTimeLeftWhenItGoesOut() {
        hub.ready();hub.show(open(1));air.link("A");air.greet("A",0);w.run(1000);air.told.clear();
        WatchPackets.Live v=open(1);v.rest=7;v.restEnds=w.now+60000;
        hub.show(v);w.run(1);
        byte[] b=WatchPacketsTest.bytes(air.told.get(0).substring(4));
        assertEquals(1,b[15]);assertEquals(600,(b[16]&255)|(b[17]&255)<<8);
        w.run(10000);
        b=WatchPacketsTest.bytes(air.read("A",WatchPackets.LIVE_OUT,0).substring(2));
        assertEquals("ten seconds later",500,(b[16]&255)|(b[17]&255)<<8);
        assertEquals("told once, the watch counts by itself",1,air.told.size());
    }

    // ---- drops

    @Test public void bothDropWithinTenMillisecondsAndNothingIsForgotten() {
        hub.ready();hub.show(open(3));
        WatchModel a=new WatchModel(air,"A",0),b=new WatchModel(air,"B",1);
        w.run(20000);
        for(int i=0;i<30;i++) {
            air.told.clear();
            air.drop("A",8);w.run(10);air.drop("B",8);
            w.run(1500);
            assertEquals("a hiccup does not take them off the list",2,w.count.watches());
            w.run(20000);
            assertEquals(2,air.up.size());assertTrue(w.count.by[0].linked && w.count.by[1].linked);
            assertEquals("the same workout as before","0 020103",air.read("B",WatchPackets.STATE_OUT,0));
        }
        assertTrue("away "+a.longest+" and "+b.longest+" ms",a.longest<2500 && b.longest<2500);
        assertEquals(30,w.count.by[0].drops);
        assertEquals("one fresh advertisement for both",31,air.starts);
        assertEquals("",problems());
    }
    @Test public void aKnownWatchCountsAtItsFirstRequestAndAnUnknownAddressOnlyAfterItsHello() {
        hub.ready();hub.show(open(1));
        air.link("A");w.run(1000);
        assertEquals(0,w.count.watches());assertEquals(1,w.count.others);
        air.greet("A",0);w.run(50);
        assertEquals(1,w.count.watches());
        w.run(9000);air.drop("A",8);w.run(7000);
        assertEquals("gone for longer than a hiccup",0,w.count.watches());
        air.link("A");w.run(500);
        assertEquals("the link may still die, it does not count",0,w.count.watches());
        air.read("A",WatchPackets.LIVE_OUT,0);w.run(50);
        assertEquals("known again before its hello",1,w.count.watches());
        air.drop("A",8);w.run(500);
        air.link("X");air.write("X",WatchPackets.HEART_IN,1,0,99);w.run(50);
        assertEquals("a watch without a hello is known by its heart rate",99,w.count.by[0].bpm(w.now));
    }

    /** The model of the watch keeps the times of the watch app: 4 s for an address it has not lost,
     *  1.5 s of looking around and 10 s for one it has; after 20, 45 and 105 s it starts over. */
    @Test public void theModelWaitsAsLongAsTheWatchDoes() {
        air.adverts=1;air.address=1;air.onAirSince=w.now;      // no hub: the advertisement stays
        WatchModel a=new WatchModel(air,"A",0);
        a.deaf=()->true;
        long from=w.now;
        long[][] tries={{199,0,0},{200,1,0},{4199,1,0},{4200,1,1},{5959,1,1},{5960,2,1},{15959,2,1},{15960,2,2},{17720,3,2}};
        for(long[] x:tries) {
            w.run(from+x[0]-w.now);
            assertEquals("after "+x[0]+" ms","["+x[1]+", "+x[2]+"]","["+a.tries+", "+a.timeouts+"]");
        }
        long[][] rescues={{19999,0},{20000,1},{44999,1},{45000,2},{104999,2},{105000,3},{224999,3},{225000,4},{464999,4},{465000,5},{764999,5},{765000,6},{1065000,7}};
        for(long[] x:rescues){w.run(from+x[0]-w.now);assertEquals("after "+x[0]+" ms",x[1],a.rescues);}
    }
    @Test public void oneDropBesideAPartnerLeavesThePartnerAlone() {
        hub.ready();hub.show(open(3));
        WatchModel a=new WatchModel(air,"A",0),b=new WatchModel(air,"B",1);
        w.run(20000);
        for(int i=0;i<30;i++){air.drop("A",8);w.run(30000);}
        assertTrue("away "+a.longest+" ms",a.longest<4000);
        assertEquals(0,b.cuts);assertEquals(1,air.starts);
    }
    /** B goes two seconds after A. A links right now by the address it knows; if that went away it would wait ten seconds for nothing. */
    @Test public void theAdvertisementStaysWhileAWatchIsLinking() {
        hub.ready();hub.show(open(3));
        WatchModel a=new WatchModel(air,"A",0),b=new WatchModel(air,"B",1);
        w.run(20000);
        for(int ms=1000;ms<5000;ms+=100) {
            air.drop("A",8);w.run(ms);air.drop("B",8);w.run(40000);
            assertTrue(ms+": away "+a.longest+" and "+b.longest+" ms",a.longest<4500 && b.longest<4500);
        }
        assertEquals(0,a.timeouts+b.timeouts);
    }
    /** The watch sends nothing else before it has its answer. */
    @Test public void aWishIsAnsweredInTwoSecondsHoweverBusyTheAppIs() {
        hub.ready();hub.show(open(1));air.link("A");air.greet("A",0);w.run(1000);
        w.busy=3500;
        air.write("A",WatchPackets.COMMAND_IN,4,WatchPackets.SET_WEIGHT,0,90,0);
        int n=air.request;
        w.run(2000);
        assertEquals("not now","129 ",air.answers.get(n));
        w.run(3000);
        assertEquals("and it is not done later","[]",w.wishes.toString());
        for(int[] c:new int[][]{{WatchPackets.WEIGHT,0},{WatchPackets.PAUSE,0}}) {
            air.write("A",WatchPackets.COMMAND_IN,4,c[0],0,c[1],0);n=air.request;
            w.run(3000);assertNull(air.answers.get(n));
            w.run(1000);assertEquals("weight off and pause are done however late","0 ",air.answers.get(n));
        }
        assertEquals("[2/0/0, 3/0/0]",w.wishes.toString());
    }

    // ---- storms

    /** A worn-out advertisement: links through it die before the first request until a fresh one starts. */
    @Test public void aWornAdvertisementIsGoneBeforeTheWatchLooks() {
        hub.ready();hub.show(open(1));
        WatchModel a=new WatchModel(air,"A",0);
        w.run(30000);
        int worn=air.starts;
        a.dies=now->air.starts==worn?900:-1;
        air.drop("A",8);
        w.run(120000);
        assertTrue("away for "+a.longest+" ms",a.longest<2500);
        assertEquals(worn+1,air.starts);
    }
    /** Fresh ones do not help, only a moment without any. */
    @Test public void aRowThatOnlyRestEndsGetsItsRest() {
        hub.ready();hub.show(open(1));
        long[] last={0};
        WatchModel a=new WatchModel(air,"A",0);
        w.run(30000);
        a.dies=now->{boolean rested=now-last[0]>=8000;last[0]=now+900;return rested?-1:900;};
        last[0]=w.now;
        air.drop("A",8);
        w.run(120000);
        assertTrue("away for "+a.longest+" ms",a.longest<15000);
        assertEquals(1,w.lines("ADVERT_RENEW storm links=0 row=2 step=1"));
        assertEquals(1,w.lines("pause=8 s"));
    }
    @Test public void aStormAloneThatNothingEndsStaysCalm() {
        hub.ready();hub.show(open(1));
        WatchModel a=new WatchModel(air,"A",0);
        w.run(30000);
        a.dies=now->900;
        air.drop("A",8);
        int most=0;
        List<Integer> n=new ArrayList<>();
        for(int i=0;i<75;i++){w.run(60000);n.add(air.starts);if(i>=5)most=Math.max(most,n.get(i)-n.get(i-5));}
        System.out.println("75 min of storm alone: "+air.starts+" advertisements, most in 5 min "+most+", "+a.links+" tries");
        assertTrue(most+" in 5 min",most<=9);assertTrue(air.starts+" in all",air.starts<=95);
        a.dies=now->-1;
        w.run(90000);
        assertTrue("back as soon as the air is clear",a.ready());
    }
    @Test public void aStormBesideAPartnerEndsAndCostsThePartnerOneShortGap() {
        hub.ready();hub.show(open(3));
        WatchModel a=new WatchModel(air,"A",0),b=new WatchModel(air,"B",1);
        w.run(30000);
        int worn=air.starts;
        a.dies=now->air.starts==worn?900:-1;
        air.drop("A",8);
        w.run(180000);
        System.out.println("storm beside a partner: away "+a.longest+" ms, partner "+b.longest+" ms");
        assertTrue("away for "+a.longest+" ms",a.longest<32000);
        assertTrue("the partner away for "+b.longest+" ms",b.longest<4000);
        assertEquals("one gap for the partner",1,b.cuts);
        assertEquals(1,w.lines("ADVERT_RENEW storm"));
    }
    /** Nothing helps for 75 minutes, as long as the worst workout. The partner must be left in peace almost all of the time. */
    @Test public void aStormThatNothingEndsStaysCalm() {
        hub.ready();hub.show(open(3));
        WatchModel a=new WatchModel(air,"A",0),b=new WatchModel(air,"B",1);
        w.run(30000);
        a.dies=now->900;
        air.drop("A",8);
        int before=air.starts;
        air.lastStart=-1000000;                        // from the first renewal on
        w.run(75*60000);
        System.out.println("75 min of storm: "+(air.starts-before)+" new advertisements, partner away "+b.away+" ms in "+b.cuts+" gaps, "+a.links+" tries");
        assertTrue(air.starts-before+" new advertisements",air.starts-before<=18);
        assertTrue("never two within a minute: "+air.shortestGap,air.shortestGap>=60000);
        assertTrue("the partner was away "+b.away+" ms",b.away<45000);
        assertTrue("the partner's heart rate "+w.beats.size(),w.beats.size()>75*60-60);
    }
    @Test public void nothingIsChangedWhileSomebodyLifts() {
        hub.ready();hub.show(open(3));
        WatchModel a=new WatchModel(air,"A",0);new WatchModel(air,"B",1);
        w.run(30000);
        WatchPackets.Live v=open(3);v.on=true;hub.show(v);
        air.weightOn=true;                             // the air fails the test if anything happens now
        int worn=air.starts;
        a.dies=now->air.starts==worn?900:-1;
        air.drop("A",8);
        w.run(90000);
        assertEquals(worn,air.starts);
        hub.show(open(3));w.run(300);air.weightOn=false;
        w.run(20000);
        assertTrue("then at once",air.up.containsKey("A") && air.starts==worn+1);
    }
    /** A watch that does not even try: the advertisement may be the reason, or it was taken off. Two attempts, then peace. */
    @Test public void aSilentWatchIsAskedForTwice() {
        hub.ready();hub.show(open(3));
        WatchModel a=new WatchModel(air,"A",0),b=new WatchModel(air,"B",1);
        w.run(30000);
        a.at=false;air.drop("A",8);
        w.run(44000);assertEquals(1,air.starts);
        w.run(3000);assertEquals(2,air.starts);
        w.run(40*60000);
        assertEquals("at 45 s and at 5 min",3,air.starts);
        assertEquals(2,b.cuts);
        a.at=true;w.run(5000);
        assertTrue(air.up.containsKey("A"));
    }
    @Test public void aUsedAdvertisementIsRenewedWhenEverybodyLeft() {
        hub.ready();
        air.link("P");air.read("P",WatchPackets.STATE_OUT,0);w.run(60000);
        air.drop("P",19);
        w.run(50);assertEquals(1,air.starts);
        w.run(100);assertEquals("at once, before anybody looks",2,air.starts);
        w.run(3600000);
        assertEquals("once is enough",2,air.starts);
        hub.show(open(1));w.run(3600000);
        assertTrue("a workout nobody finds: a few more, "+air.starts,air.starts>=5 && air.starts<=17);
    }

    // ---- the advertisement itself

    @Test public void aRefusedAdvertisementIsAskedForLessAndLess() {
        air.refuse=true;hub.ready();
        w.run(60000);
        assertTrue(air.starts+" in the first minute",air.starts>=3 && air.starts<=5);
        int n=air.starts;
        w.run(3600000);
        assertTrue(air.starts-n+" in the next hour",air.starts-n<=15);
        air.refuse=false;w.run(301000);
        assertTrue(air.onAir());assertTrue(w.count.onAir);
    }
    @Test public void anAnswerThatNeverComesIsNoReasonForASecondOne() {
        air.mute=true;hub.ready();
        w.run(9000);assertFalse(w.count.onAir);
        w.run(60000);
        assertTrue(w.count.onAir);assertEquals(1,air.starts);
    }
    @Test public void bluetoothOffAndOn() {
        hub.ready();hub.show(open(1));
        WatchModel a=new WatchModel(air,"A",0);
        w.run(10000);
        air.off();
        hub.gone("Bluetooth is off");
        assertEquals(0,w.count.watches());assertFalse(w.count.onAir);assertEquals("Bluetooth is off",w.count.why);
        w.run(20000);
        hub.ready();
        w.run(6000);
        assertTrue(w.count.onAir && w.count.watches()==1 && w.count.why.isEmpty());
        assertEquals("the workout went on meanwhile","0 020101",air.read("A",WatchPackets.STATE_OUT,0));
    }

    /** Forty rounds of an hour with everything at once. The air checks: one advertisement, never beside a young link, never
     *  while weight is on, held once and only after a first request, one message at a time. */
    @Test public void nothingBreaksThePromises() {
        long worst=0;int all=0;
        for(int seed=0;seed<40;seed++) {
            World w=new World();Air air=new Air(w);air.hub=new WatchHub(w,air);
            Random r=new Random(seed);
            air.quiet=seed%4==3;air.stopCuts=!air.quiet && r.nextInt(4)>0;
            air.patience=seed%2==0?WatchRadio.ASKED:"";
            air.hub.ready();
            WatchModel[] two={new WatchModel(air,"A",0),new WatchModel(air,"B",1)};
            int[] bad={r.nextInt(100),r.nextInt(100)};      // percent of links that die at once
            for(int i=0;i<2;i++){int k=i;two[i].dies=now->r.nextInt(100)<bad[k]?200+r.nextInt(1500):r.nextInt(3)==0?3000+r.nextInt(120000):-1;}
            WatchPackets.Live v=open(3);
            for(int t=0;t<3600;t++) {
                if(r.nextInt(3)==0) {
                    v=open(r.nextInt(20)==0?0:3);v.on=r.nextInt(3)==0;v.weight=5+r.nextInt(100);
                    if(r.nextInt(50)==0)v=new WatchPackets.Live();
                    if(v.on)air.hub.show(v);           // the hub knows of the weight before the air insists on it
                    else {air.weightOn=false;air.hub.show(v);}
                    air.weightOn=v.on;
                }
                if(r.nextInt(400)==0)for(String a:new ArrayList<>(air.up.keySet()))air.drop(a,8);
                if(r.nextInt(60)==0){int k=r.nextInt(2);bad[k]=r.nextInt(100);two[k].at=r.nextInt(8)>0;}
                if(r.nextInt(5)==0)air.hub.cue(r.nextBoolean(),r.nextInt(3),1+r.nextInt(3));
                w.run(1000);
            }
            assertTrue("seed "+seed+": "+air.starts,air.starts<700);
            all+=air.starts;
            for(int i=0;i<2;i++){two[i].at=true;two[i].dies=now->-1;}
            air.weightOn=false;air.hub.show(open(3));
            w.run(400000);
            assertEquals("seed "+seed+": both back once the air is clear",2,air.up.size());
            for(int n:air.holds.values())worst=Math.max(worst,n);
        }
        assertTrue(all>0 && worst>0);
    }
    // ---- three links, and phones that keep theirs

    /** Home Gym on an iPhone: it listens to the state, says nothing, stays for good and comes back when it is sent away. */
    private final class Phone {
        final String name;
        boolean app=true;
        int links;
        long since,again=-1;
        Phone(String name){this.name=name;look();}
        private void look() {
            w.later(this::look,200);
            if(air.up.containsKey(name))return;
            if(since>0){again=w.now+(w.now-since>=10000?0:3000);since=0;}
            if(!app || !air.onAir() || w.now<again)return;
            links++;since=w.now;
            air.link(name);
            w.later(()->{if(air.up.containsKey(name))air.listen(name,WatchPackets.STATE_OUT,new byte[]{1,0});},400);
        }
    }
    @Test public void onceEverybodyIsHereThePhonesGoAndNobodyIsCut() {
        air.quiet=true;air.stopCuts=false;
        hub.ready();
        Phone p=new Phone("P"),q=new Phone("Q");
        w.run(60000);
        assertEquals("before the workout they may stay","[P, Q]",air.up.keySet().toString());
        hub.show(open(1));
        WatchModel a=new WatchModel(air,"A",0);
        w.run(19000);
        assertEquals("a phone may still have to wake its watch","[]",air.away.toString());
        w.run(6000);
        assertEquals("[P, Q]",air.away.toString());assertEquals("[A]",air.up.keySet().toString());
        assertFalse(air.onAir());assertTrue("no warning about it",w.count.onAir);
        w.run(600000);
        assertEquals("nobody comes back in",2,air.away.size());assertEquals(0,a.cuts);
        for(int i=0;i<20;i++){air.drop("A",8);w.run(30000);}
        assertTrue("back after "+a.longest+" ms\n"+String.join("\n",w.log),a.longest<4000);
        assertTrue("a phone may slip in, and goes: "+p.links+" "+q.links,!air.up.containsKey("P") && !air.up.containsKey("Q"));
        assertTrue("quick while nobody is there",air.quick>=20);
        hub.show(new WatchPackets.Live());
        w.run(5000);
        assertEquals("the end is told to the phones","[A, P, Q]",air.up.keySet().toString());
        assertEquals("",w.log.stream().filter(l->l.contains("FAULT") || l.contains("NOT_QUIET")).reduce("",String::concat));
    }
    /** Seen on a real trainer: both phones and one watch were linked, and the other watch found no place. */
    @Test public void theSecondWatchGetsInAlthoughBothPhonesWereFirst() {
        for(int quiet=0;quiet<2;quiet++) {
            World w=new World();Air air=new Air(w);WatchHub hub=air.hub=new WatchHub(w,air);
            air.quiet=quiet==1;air.stopCuts=!air.quiet;
            hub.ready();
            for(String p:new String[]{"P","Q"}){air.link(p);air.listen(p,WatchPackets.STATE_OUT,new byte[]{1,0});}
            w.run(60000);
            hub.show(open(3));
            WatchModel a=new WatchModel(air,"A",0),b=new WatchModel(air,"B",1);
            w.run(90000);
            assertTrue("quiet="+quiet+" "+air.up.keySet()+"\n"+String.join("\n",w.log),a.ready() && b.ready());
            assertTrue(Math.max(a.longest,b.longest)+" ms",Math.max(a.longest,b.longest)<45000);
            if(air.quiet){assertEquals("[A, B]",air.up.keySet().toString());assertEquals(0,a.cuts+b.cuts);}
        }
    }
    @Test public void aFourthLinkNeedsAFreshAdvertisementAsSoonAsThereIsRoom() {
        air.quiet=true;air.stopCuts=false;
        hub.ready();
        for(String p:new String[]{"P","Q","R","S"})air.link(p);
        w.run(2000);
        assertEquals("[P, Q, R]",air.up.keySet().toString());assertEquals("no room yet",1,air.starts);
        air.drop("Q",8);
        w.run(1500);
        assertEquals(2,air.starts);assertTrue(air.onAir());assertEquals(1,w.lines("ADVERT_RENEW full"));
    }
    @Test public void aPartnerWithoutAWatchIsNotWaitedForForever() {
        air.quiet=true;air.stopCuts=false;
        hub.ready();hub.show(open(3));
        WatchModel a=new WatchModel(air,"A",0);
        w.run(170000);assertTrue("it may still come",air.onAir());
        w.run(30000);assertFalse(air.onAir());
        int seconds=0;
        for(int i=0;i<600;i++){w.run(1000);if(air.onAir())seconds++;}
        assertTrue("on air "+seconds+" s of ten minutes",seconds>=60 && seconds<=100);
        WatchModel b=new WatchModel(air,"B",1);
        w.run(125000);
        assertTrue("put on late",b.ready());assertEquals(0,a.cuts);assertFalse(air.onAir());
    }
    /** Should this trainer cut the links after all, the app finds out by itself and goes back to the old ways. */
    @Test public void whenAQuietStopCutsTheOldRulesComeBack() {
        air.quiet=true;
        hub.ready();hub.show(open(3));
        WatchModel a=new WatchModel(air,"A",0),b=new WatchModel(air,"B",1);
        w.run(40000);
        assertEquals(1,w.lines("NOT_QUIET"));
        int starts=air.starts;
        w.run(300000);
        assertTrue(a.ready() && b.ready());assertEquals("one cut each",2,a.cuts+b.cuts);
        assertTrue("on air again and left alone",air.onAir() && air.starts-starts<=1);
    }
    private String problems(){StringBuilder b=new StringBuilder();for(String l:w.log)if(l.contains("FAULT") || (l.contains("RENEW") && !l.contains("RENEW quiet links=0 row=0")))b.append(l).append('\n');return b.toString();}

    @Test public void delayedControlsCannotMoveTheNextTurnOrUndoANewerPause() {
        hub.ready();hub.show(open(1));air.link("A");air.greet("A",0);w.run(500);
        w.busy=400;
        for(int cmd:new int[]{WatchPackets.NEXT,WatchPackets.BACK,WatchPackets.SET_WEIGHT,WatchPackets.RESUME}) {
            hub.write("A",++air.request,WatchPackets.COMMAND_IN,new byte[]{4,(byte)cmd,0,80},true);
            WatchPackets.Live next=open(1);
            next.generation=++w.generation;
            hub.show(next);
            w.run(600);
            assertEquals("129 ",air.answers.get(air.request));
            assertTrue(w.wishes.isEmpty());
        }
        w.busy=20;
        assertEquals("0 ",air.write("A",WatchPackets.COMMAND_IN,4,WatchPackets.NEXT,0));
    }
    /** Turning the crown: each weight changes the picture, and the next one follows before the watches were shown it. */
    @Test public void quickWeightsInARowAllCount() {
        hub.ready();hub.show(open(1));air.link("A");air.greet("A",0);w.run(500);
        for(int i=1;i<=8;i++) {
            hub.write("A",++air.request,WatchPackets.COMMAND_IN,new byte[]{4,WatchPackets.SET_WEIGHT,0,(byte)(80+i)},true);
            WatchPackets.Live next=open(1);
            next.generation=++w.generation;
            hub.show(next);
            w.run(60);
            assertEquals("0 ",air.answers.get(air.request));
        }
        assertEquals(8,w.wishes.size());
    }
}
