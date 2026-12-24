package local.locallift.pc.mcb.simulator;

import java.util.ArrayList;
import java.util.List;
import java.util.PriorityQueue;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

/** The simulated board, with the same made-up data as the tests of the app (trainer-app/tools/make_test_data.py). */
public class BoardTest {
    static final class Fake implements Board.Out {
        long now=500000,order;
        final List<JSONObject> events=new ArrayList<>(),log=new ArrayList<>();
        final List<Integer> status=new ArrayList<>();
        final PriorityQueue<Object[]> timers=new PriorityQueue<>((a,b)->((Long)a[0]).equals(b[0])?((Long)a[1]).compareTo((Long)b[1]):((Long)a[0]).compareTo((Long)b[0]));
        final Board board=new Board(this);
        public long now(){return now;}
        public void event(String json){try{events.add(new JSONObject(json));}catch(JSONException broken){throw new AssertionError(json,broken);}}
        public void status(int s){status.add(s);}
        public void log(JSONObject line){log.add(line);}
        public void save(){}
        public void later(long ms,Runnable r){timers.add(new Object[]{now+ms,order++,r});}
        void run(long ms) {
            for(long end=now+ms;now<end;) {
                now++;
                while(!timers.isEmpty() && (Long)timers.peek()[0]<=now)((Runnable)timers.poll()[2]).run();
                if(now%20==0)board.step();
            }
        }
        JSONObject test(String s) throws JSONException {JSONObject r=board.test(s);assertTrue(s+" "+r,r.getBoolean("ok"));return r;}
        boolean send(String s){return board.command(s,77,"app");}
        List<JSONObject> samples() throws JSONException {return of(4132);}
        List<JSONObject> of(int type) throws JSONException {List<JSONObject> l=new ArrayList<>();for(JSONObject e:events)if(e.getInt("msgtype")==type)l.add(e);return l;}
        JSONObject last() throws JSONException {List<JSONObject> l=samples();return l.get(l.size()-1).getJSONObject("body");}
        JSONObject logged(String ev){for(int i=log.size()-1;i>=0;i--)if(ev.equals(log.get(i).optString("ev")))return log.get(i);return null;}
    }
    static final String RACK="{\"body\":{\"location\":2,\"rack_en\":true},\"msgtype\":4136,\"timestampMcbMs\":0,\"timestampServiceMs\":0}",ON=RACK.replace("true","false");
    static JSONObject data(String name) throws Exception {
        try(java.io.InputStream in=BoardTest.class.getResourceAsStream("/"+name+".json")) {
            return new JSONObject(new java.util.Scanner(in,"UTF-8").useDelimiter("\\A").next());
        }
    }
    static java.util.Set<String> fields(JSONObject o) {
        java.util.Set<String> all=new java.util.TreeSet<>();
        for(java.util.Iterator<?> i=o.keys();i.hasNext();)all.add((String)i.next());
        return all;
    }
    static String profile(double base,double ecc,double rom,int romMode,int spotter) throws Exception {
        JSONObject m=new JSONObject(data("messages").getJSONArray("messages").getJSONObject(0).getString("json"));
        m.getJSONObject("body").put("base_weight_lbs",base).put("ecc_weight_lbs",ecc).put("rom_weight_lbs",rom).put("rom_weight_mode",romMode).put("spotter_mode",spotter);
        return m.toString();
    }

    @Test public void idleLooksReal() throws Exception {
        Fake f=new Fake();f.run(60000);
        List<JSONObject> s=f.samples();
        assertEquals(3000,s.size(),2);
        long before=0;
        for(JSONObject e:s) {
            JSONObject b=e.getJSONObject("body");
            long t=e.getLong("timestamp-mcb");
            assertFalse(e.has("timestampMcbMs"));
            if(before>0)assertTrue(t-before>=18 && t-before<=22);
            before=t;
            assertTrue(b.getBoolean("is_racked") && b.getBoolean("is_grounded"));
            assertTrue(b.getDouble("motor_tension_lbs")>=3.8 && b.getDouble("motor_tension_lbs")<=5);
            assertTrue(Math.abs(b.getDouble("position_motor_in")-b.getDouble("position_cable_left_in")-b.getDouble("position_cable_right_in"))<.011);
            assertTrue(b.getDouble("position_motor_in")>=-.05 && b.getDouble("position_motor_in")<=.25);
            assertEquals(5,b.getDouble("total_weight_applied_lbs"),0);
        }
        assertEquals(60,f.of(4120).size(),1);
    }
    @Test public void saysEveryMinuteWhatItHolds() throws Exception {
        Fake f=new Fake();f.run(190000);
        assertEquals(3,f.of(4131).size());
        JSONObject b=f.of(4131).get(0).getJSONObject("body");
        assertEquals(5,b.getDouble("base_weight_lbs"),0);assertEquals(10,b.getInt("control_mode"));
        f.test("set tells=5000");f.send(profile(30,12.5,0,0,2));f.run(50);f.send(ON);f.events.clear();f.run(20100);
        assertEquals(4,f.of(4131).size(),1);
        for(JSONObject e:f.of(4131)) {
            b=e.getJSONObject("body");
            assertEquals(30,b.getDouble("base_weight_lbs"),0);assertEquals(12,b.getDouble("ecc_weight_lbs"),0);assertEquals(2,b.getInt("spotter_mode"));
        }
        assertFalse(f.last().getBoolean("is_racked"));
        f.test("reset");f.events.clear();f.run(10100);assertEquals("a reset keeps it",2,f.of(4131).size(),1);
        f.test("set tells=0");f.events.clear();f.run(130000);assertEquals(0,f.of(4131).size());
    }
    @Test public void everyFieldOfAReading() throws Exception {
        Fake f=new Fake();f.run(100);
        JSONObject real=data("readings").getJSONObject("event");
        assertEquals(fields(real.getJSONObject("body")),fields(f.last()));
        assertEquals(fields(real),fields(f.samples().get(0)));
    }
    @Test public void everyMessageOfTheAppIsTaken() throws Exception {
        Fake f=new Fake();f.run(100);
        JSONArray all=data("messages").getJSONArray("messages");
        for(int i=0;i<all.length();i++) {
            JSONObject x=all.getJSONObject(i);
            if(!f.send(x.getString("json")))fail(x.getString("id"));
            String did=f.logged("in").getString("did");
            assertFalse(x.getString("id")+" "+did,did.startsWith("no effect") && !did.equals("no effect: range"));
        }
    }
    @Test public void echoAndMissingFields() throws Exception {
        Fake f=new Fake();f.run(100);
        assertTrue(f.send(profile(54,13.5,0,0,2)));f.run(20);
        JSONObject e=f.of(4131).get(0).getJSONObject("body");
        assertEquals(13,e.getDouble("ecc_weight_lbs"),0);assertEquals(54,e.getDouble("base_weight_lbs"),0);assertEquals(2,e.getInt("spotter_mode"));
        assertEquals(54,f.last().getDouble("base_weight_applied_lbs"),0);
        for(String k:Board.PROFILE) {
            JSONObject m=new JSONObject(profile(20,0,0,0,0));m.getJSONObject("body").remove(k);
            assertTrue(f.send(m.toString()));
            assertEquals("no effect: "+k,f.logged("in").getString("did"));
        }
        f.run(100);assertEquals(1,f.of(4131).size());
        assertTrue(f.send("{\"msgtype\":4136,\"body\":{\"rack_en\":false}}"));f.run(100);assertTrue(f.last().getBoolean("is_racked"));
        assertFalse(f.send("not json"));
    }
    @Test public void weightComesUpSlowly() throws Exception {
        JSONArray real=data("readings").getJSONArray("ramp");
        for(int i=0;i<real.length();i++) {
            JSONArray v=real.getJSONArray(i);
            Fake f=new Fake();f.run(100);
            f.send(profile(v.getDouble(0),0,0,0,0));f.run(40);f.send(ON);f.run(v.getLong(2));
            assertEquals(v.toString(),v.getDouble(1),f.last().getDouble("total_weight_applied_lbs"),3.1);
            f.run(6000);assertEquals(v.getDouble(0),f.last().getDouble("total_weight_applied_lbs"),0);
        }
    }
    @Test public void nobodyRacksByItself() throws Exception {
        Fake f=new Fake();f.run(100);
        f.send(ON);f.run(600000);assertFalse(f.last().getBoolean("is_racked"));
        f.send(RACK);f.run(40);assertTrue(f.last().getBoolean("is_racked"));
        JSONObject r=f.logged("racked");
        assertEquals("message",r.getString("why"));assertEquals(77,r.getInt("pid"));
    }
    /** Every row of a given motion comes back exactly, at its own time. */
    @Test public void playsGivenMotions() throws Exception {
        JSONArray all=data("motions").getJSONArray("motions");
        for(int i=0;i<all.length();i++) {
            JSONObject x=all.getJSONObject(i);
            if(x.getDouble("spring")>0)continue;
            double base=x.getDouble("base"),share=x.getInt("arms")==1?1:.5;
            JSONArray rows=x.getJSONArray("rows"),spot=x.optJSONArray("spot");
            Fake f=new Fake();f.run(100);
            f.send(profile(base,0,0,0,0));f.run(40);
            JSONObject m=new JSONObject().put("rows",rows).put("left",share).put("on","button").put("rackAt",x.getLong("rack_at"));
            if(spot!=null)m.put("spot",new JSONArray().put(spot));
            assertTrue(f.board.stream(m).getBoolean("ok"));
            f.run(rows.getJSONArray(rows.length()-1).getLong(0)+800);
            List<JSONObject> s=f.samples();
            int at=0;
            for(;at<s.size();at++){JSONObject b=s.get(at).getJSONObject("body");if(!b.getBoolean("is_racked") && !b.getBoolean("is_grounded"))break;}
            int skip=0;while(rows.getJSONArray(skip).getDouble(1)==0)skip++;     // still docked
            at-=skip;
            long zero=s.get(at+skip).getLong("timestamp-mcb")-rows.getJSONArray(skip).getLong(0);
            for(int k=0;k<rows.length();k++) {
                JSONArray r=rows.getJSONArray(k);
                JSONObject e=s.get(at+k),b=e.getJSONObject("body");
                String where=x.getString("name")+" row "+k;
                assertEquals(where,r.getLong(0),e.getLong("timestamp-mcb")-zero);
                assertEquals(where,r.getDouble(1),b.getDouble("position_motor_in"),.0051);
                assertEquals(where,r.getDouble(2),b.getDouble("speed_motor_ips"),.0051);
                assertEquals(where,r.getDouble(1)*share,b.getDouble("position_cable_left_in"),.0051);
                assertFalse(where,b.getBoolean("is_racked"));
                assertEquals(where,spot!=null && r.getLong(0)>=spot.getLong(0)?base+spot.getDouble(1):base,b.getDouble("total_weight_applied_lbs"),1e-9);
            }
            JSONObject e=s.get(at+rows.length());
            assertTrue(e.getJSONObject("body").getBoolean("is_racked"));
            assertEquals(x.getLong("rack_at"),e.getLong("timestamp-mcb")-zero);
            assertEquals(rows.getJSONArray(rows.length()-1).getDouble(1),e.getJSONObject("body").getDouble("position_motor_in"),.0051);
        }
    }
    @Test public void itsOwnRepsAreTheSameMotion() throws Exception {
        JSONArray rows=data("motions").getJSONArray("motions").getJSONObject(0).getJSONArray("rows");
        Motion m=Motion.reps(new JSONObject().put("n",5),0);
        assertEquals(rows.length(),m.rows.size());
        for(int i=0;i<rows.length();i++) {
            Motion.Row r=m.rows.get(i);
            assertEquals(rows.getJSONArray(i).getLong(0),r.t);
            assertEquals(rows.getJSONArray(i).getDouble(1),r.left+r.right,.011);assertEquals(rows.getJSONArray(i).getDouble(2),r.speed,.011);
        }
    }
    @Test public void buttonsAndMotion() throws Exception {
        Fake f=new Fake();f.run(100);
        f.send(profile(30,7.5,8,0,2));f.run(40);
        f.test("reps n=5 on=button then=button part=bar cut=4:-6");f.run(60);
        assertEquals(1100,f.of(8195).get(0).getJSONObject("body").getInt("part_num"));
        assertFalse(f.last().getBoolean("is_racked"));
        f.run(20000);
        assertTrue(f.last().getBoolean("is_racked") && f.last().getBoolean("is_grounded"));
        assertEquals(4,f.of(8195).size());assertEquals("button",f.logged("racked").getString("why"));
        double ecc=0,rom=0,cut=0,top=0;
        for(JSONObject e:f.samples()) {
            JSONObject b=e.getJSONObject("body");
            ecc=Math.max(ecc,b.getDouble("ecc_weight_applied_lbs"));rom=Math.max(rom,b.getDouble("rom_weight_applied_lbs"));
            cut=Math.min(cut,b.getDouble("spotted_weight_applied_lbs"));top=Math.max(top,b.getDouble("position_motor_in"));
            double sum=b.getDouble("base_weight_applied_lbs")+b.getDouble("ecc_weight_applied_lbs")+b.getDouble("rom_weight_applied_lbs")
                    +b.getDouble("spotted_weight_applied_lbs")+b.getDouble("ramp_weight_applied_lbs")+b.getDouble("rack_weight_applied_lbs");
            assertEquals(b.toString(),sum,b.getDouble("total_weight_applied_lbs"),.11);
        }
        assertEquals(7,ecc,0);assertEquals(8,rom,.01);assertEquals(-6,cut,0);assertEquals(56,top,0);
        f.test("button off");assertEquals("already off",f.test("button off").getString("did"));
    }
    @Test public void sidesAndPartials() throws Exception {
        for(String side:new String[]{"left","right","alt"}) {
            Motion m=Motion.reps(new JSONObject().put("n",4).put("side",side).put("range",22).put("low",8).put("partial","2:0.5"),0);
            double l=0,r=0;
            for(Motion.Row x:m.rows){l=Math.max(l,x.left);r=Math.max(r,x.right);assertTrue(x.left>=-.01 && x.right>=-.01);}
            assertEquals("left".equals(side)?30:"alt".equals(side)?26:0,l,.02);
            assertEquals("right".equals(side)?30:"alt".equals(side)?26:0,r,.02);
        }
    }
    @Test public void faults() throws Exception {
        Fake f=new Fake();f.run(100);
        f.send(ON);f.run(100);
        f.test("drop n=2 type=4136");
        assertTrue(f.send(RACK));assertTrue(f.send(RACK));f.run(40);assertFalse(f.last().getBoolean("is_racked"));
        f.send(RACK);f.run(40);assertTrue(f.last().getBoolean("is_racked"));
        f.send(ON);f.test("set rackdelay=400");f.send(RACK);f.run(300);assertFalse(f.last().getBoolean("is_racked"));f.run(140);assertTrue(f.last().getBoolean("is_racked"));
        f.test("set rackdelay=0");f.send(ON);f.run(40);
        f.test("link ms=2000");int n=f.samples().size();assertTrue(f.send(RACK));f.run(1900);
        assertEquals(n,f.samples().size());assertEquals("dropped: link 0",f.logged("in").getString("did"));
        f.run(200);assertEquals(2,f.status.size());assertFalse(f.last().getBoolean("is_racked"));
        f.test("gap ms=1000");n=f.samples().size();f.run(900);assertEquals(n,f.samples().size());f.run(200);assertTrue(f.samples().size()>n);
        f.test("repeat ms=1000");f.run(100);long t=f.samples().get(f.samples().size()-1).getLong("timestamp-mcb");f.run(500);
        assertEquals(t,f.samples().get(f.samples().size()-1).getLong("timestamp-mcb"));f.run(1000);
        f.test("refuse n=1");assertFalse(f.send(RACK));assertFalse(f.last().getBoolean("is_racked"));
        f.test("foreign base=60");f.run(40);assertEquals(60,f.last().getDouble("base_weight_applied_lbs"),0);assertEquals("other app",f.logged("base").getString("who"));
        f.test("error n=19");f.run(20);assertEquals(19,f.of(4137).get(0).getJSONObject("body").getInt("error_number"));
        f.test("set contact=letgo");f.test("freeze ms=5000");f.run(2900);assertFalse(f.board.test("state").getBoolean("racked"));f.run(200);assertTrue(f.board.test("state").getBoolean("racked"));
        assertFalse(f.board.test("nonsense").getBoolean("ok"));
    }
    @Test public void tiltNeedsItsFeature() throws Exception {
        Fake f=new Fake();f.run(100);f.send(ON);
        assertEquals("tilt protection is off",f.test("tilt").getString("did"));
        f.send("{\"body\":{\"feature_en\":1,\"feature_type\":1,\"feature_value\":0,\"location\":2},\"msgtype\":4138}");f.run(40);
        assertEquals(1,f.of(4140).get(0).getJSONObject("body").getInt("feature_status"));
        f.test("tilt");f.run(40);assertTrue(f.last().getBoolean("is_racked"));assertEquals(2,f.of(4140).get(1).getJSONObject("body").getInt("feature_status"));
    }
    @Test public void screenTakesTheLinkDown() throws Exception {
        Fake f=new Fake();f.run(100);f.send(ON);f.board.screen(false);
        f.run(480);assertEquals(1,f.board.link());f.run(60);assertEquals(0,f.board.link());
        f.board.screen(true);f.run(720);assertEquals(1,f.board.link());f.run(40);assertFalse(f.last().getBoolean("is_racked"));
    }
    @Test public void weightSurvivesTheService() throws Exception {
        for(boolean reboot:new boolean[]{false,true})for(boolean lets:new boolean[]{false,true}) {
            Fake f=new Fake();f.run(100);f.send(profile(40,0,0,0,2));f.run(40);f.send(ON);f.run(1000);if(lets)f.test("set contact=letgo");
            long wall=1700000000000L;
            JSONObject s=f.board.save(wall);
            Fake g=new Fake();g.now=reboot?20000:f.now+4000;
            g.board.restore(new JSONObject(s.toString()),wall+(reboot?60000:4000));g.run(100);
            assertEquals(lets,g.last().getBoolean("is_racked"));assertEquals(40,g.last().getDouble("base_weight_applied_lbs"),0);
            assertTrue(g.samples().get(0).getLong("timestamp-mcb")>f.samples().get(f.samples().size()-1).getLong("timestamp-mcb"));
        }
    }
    @Test public void oldBehaviour() throws Exception {
        Fake f=new Fake();f.test("set old=1");f.run(1000);
        JSONObject e=f.samples().get(3);
        assertTrue(e.has("timestampMcbMs"));assertEquals(0,e.getJSONObject("body").getDouble("motor_tension_lbs"),0);
        assertEquals(10,f.samples().size(),1);
    }

    // ---- springs, and flex on the way out or back
    static String spring(double k) throws Exception {
        JSONObject m=new JSONObject(profile(5,0,0,0,0));
        m.getJSONObject("body").put("control_mode",26).put("pilates_max_weight",75).put("pilates_spring_constant",k);
        return m.toString();
    }
    @Test public void aSpringPullsMoreWithEveryInch() throws Exception {
        for(double k:new double[]{.02,.0325,.1375,.285,.57,.2,1.25}) {
            Fake f=new Fake();f.run(100);
            f.send(spring(k));f.run(40);
            JSONObject e=f.of(4131).get(0).getJSONObject("body");
            assertEquals(75,e.getDouble("ecc_weight_lbs"),0);assertEquals(75,e.getDouble("pilates_max_weight"),0);assertEquals(26,e.getInt("control_mode"));
            assertEquals("thousandths, cut",k-(k==.0325||k==.1375?.0005:0),e.getDouble("pilates_spring_constant"),1e-6);assertEquals(5,e.getDouble("base_weight_lbs"),0);
            double held=e.getDouble("pilates_spring_constant");
            f.test("reps n=4 low=10 range=70 on=button then=button");
            f.run(12000);int seen=0;
            for(JSONObject s:f.samples()) {
                JSONObject b=s.getJSONObject("body");
                double at=b.getDouble("position_motor_in"),want=Math.min(75,5+held*Math.max(0,at));
                if(b.getBoolean("is_racked")){assertEquals(5,b.getDouble("total_weight_applied_lbs"),0);continue;}
                assertEquals(0,b.getDouble("ecc_weight_applied_lbs"),0);assertEquals(5,b.getDouble("base_weight_applied_lbs"),0);assertEquals(26,b.getInt("control_mode"));
                assertTrue(b.getDouble("total_weight_applied_lbs")<=want+.051);
                if(k<.5){assertEquals(want,b.getDouble("total_weight_applied_lbs"),.36);seen++;}
            }
            assertTrue(k>.5 || seen>100);
        }
    }
    @Test public void aSpringStaysWhatItIs() throws Exception {
        Fake f=new Fake();f.run(100);f.send(spring(.2));f.run(40);int said=f.of(4131).size();
        f.test("set tells=1000");f.run(3000);
        List<JSONObject> all=f.of(4131);assertTrue(all.size()>said);
        assertEquals(all.get(0).getJSONObject("body").toString(),all.get(all.size()-1).getJSONObject("body").toString());
        assertEquals(.2,f.test("state").getDouble("spring"),1e-6);
        f.send(profile(30,7.5,0,0,0));f.run(40);all=f.of(4131);JSONObject b=all.get(all.size()-1).getJSONObject("body");
        assertEquals(10,b.getInt("control_mode"));assertEquals(7,b.getDouble("ecc_weight_lbs"),0);assertFalse(b.has("pilates_max_weight"));assertEquals(0,f.test("state").getDouble("spring"),0);
        f.send(spring(-1));assertEquals("no effect: range",f.logged("in").getString("did"));
    }
    @Test public void anotherAppLoadsASpringOrACurve() throws Exception {
        Fake f=new Fake();f.run(100);f.test("foreign spring=0.4");f.run(40);
        assertEquals(.4,f.test("state").getDouble("spring"),1e-6);assertEquals(26,f.test("state").getInt("mode"));
        f.test("foreign base=30 rom=8 curve=4");f.run(40);List<JSONObject> all=f.of(4131);JSONObject b=all.get(all.size()-1).getJSONObject("body");
        assertEquals(10,b.getInt("control_mode"));assertEquals(4,b.getInt("rom_weight_mode"));assertEquals(8,b.getDouble("rom_weight_lbs"),0);
        assertEquals(0,f.test("state").getDouble("spring"),0);
        f.test("foreign spring=0.4 echo=only");f.run(40);all=f.of(4131);b=all.get(all.size()-1).getJSONObject("body");
        assertEquals(26,b.getInt("control_mode"));assertEquals(75,b.getDouble("ecc_weight_lbs"),0);assertEquals("only said",10,f.test("state").getInt("mode"));
    }
    @Test public void theCurvesOneAndFour() throws Exception {
        for(int curve:new int[]{1,4}) {
            Fake f=new Fake();f.run(100);f.send(profile(30,0,8,curve,0));f.run(40);
            f.test("reps n=6 low=6 range=30 on=button then=button");f.run(25000);
            double up=0,down=0,sum=0;int n=0;
            for(JSONObject s:f.samples()) {
                JSONObject b=s.getJSONObject("body");double add=b.getDouble("rom_weight_applied_lbs"),v=b.getDouble("speed_motor_ips");
                if(b.getInt("rep_count")<2)assertEquals("from the third rep on",0,add,b.getInt("rep_count")==2?8:0);
                double at=b.getDouble("position_motor_in");
                if(b.getBoolean("is_racked") || Math.abs(v)<3 || v>0 && at<10)continue;      // a turn shows itself three inches later
                if(v>0)up=Math.max(up,add);else down=Math.max(down,add);
                if(v<0 && b.getInt("rep_count")>=3){sum+=add;n++;}
            }
            assertEquals(curve+" on the way back",8,down,.3);
            if(curve==4)assertTrue(""+up,up<=0);else {assertEquals(8,up,.3);assertTrue(""+sum/n,sum/n>3 && sum/n<6.5);}
        }
    }

    // ------------------------------------------------------------------ v6: linking

    static String search(boolean bars,boolean left,boolean right,boolean handles,boolean link) {
        return "{\"body\":{\"discover_bars\":"+bars+",\"discover_canoe_left\":"+left+",\"discover_canoe_right\":"+right+",\"discover_handles\":"+handles
                +",\"link_on_discovery\":"+link+"},\"msgtype\":8194,\"timestampMcbMs\":0,\"timestampServiceMs\":0}";
    }
    static String unlink(int id,int part,int hw) {
        return "{\"body\":{\"accessory_id\":"+id+",\"action\":2,\"hw_rev\":"+hw+",\"part_num\":"+part+"},\"msgtype\":8197,\"timestampMcbMs\":0,\"timestampServiceMs\":0}";
    }
    static final String BOTH=search(true,false,false,true,true),STOP=search(false,false,false,false,false);
    static String did(Fake f,String message) throws JSONException {assertTrue(f.send(message));return f.logged("in").getString("did");}
    static List<String> links(Fake f) throws JSONException {
        List<String> l=new ArrayList<>();
        for(JSONObject e:f.of(8192)){JSONObject b=e.getJSONObject("body");assertEquals(4,b.length());l.add(b.getInt("accessory_id")+":"+b.getInt("event"));}
        f.events.clear();
        return l;
    }
    static int listed(Fake f,int component) throws JSONException {
        f.events.clear();f.send("{\"body\":{\"component_type\":"+component+"},\"msgtype\":4134}");f.run(60);
        int n=0;for(JSONObject e:f.of(4130)){JSONObject b=e.getJSONObject("body");assertEquals(component,b.getInt("identifier"));if(Integer.parseInt(b.getString("serial_number"))!=0)n++;}
        f.events.clear();
        return n;
    }
    @Test public void linkingNeedsEveryField() throws Exception {
        Fake f=new Fake();f.run(100);
        for(String k:Hub.SEARCH){JSONObject m=new JSONObject(BOTH);m.getJSONObject("body").remove(k);assertEquals("no effect: "+k,did(f,m.toString()));}
        for(String k:Hub.LINK){JSONObject m=new JSONObject(unlink(9001,300,3));m.getJSONObject("body").remove(k);assertEquals("no effect: "+k,did(f,m.toString()));}
        assertEquals("no effect: discover_bars",did(f,BOTH.replace("\"discover_bars\":true","\"discover_bars\":1")));
        f.run(500);assertTrue(links(f).isEmpty());
        assertEquals("no effect: no such accessory",did(f,unlink(9001,300,2)));
        assertEquals("no effect: no such accessory",did(f,unlink(9001,1100,3)));
        assertEquals("search handles bars, links",did(f,BOTH));assertEquals("search ends",did(f,STOP));assertEquals("no search to end",did(f,STOP));
    }
    @Test public void unlinkAndLinkAgain() throws Exception {
        Fake f=new Fake();f.run(100);
        assertEquals(2,listed(f,5));assertEquals(1,listed(f,6));assertEquals(1,listed(f,3));
        assertEquals("unlink handle 9001",did(f,unlink(9001,300,3)));f.run(200);
        assertEquals("[9001:5]",links(f).toString());assertEquals(1,listed(f,5));
        assertEquals("looks for a trainer",f.test("button on").getString("did"));f.run(1000);
        assertTrue("an unlinked handle moves nothing",f.last().getBoolean("is_racked"));assertTrue(f.of(8195).isEmpty());
        f.run(10000);f.events.clear();
        assertEquals("search handles bars, links",did(f,BOTH));f.run(3000);assertTrue("nobody pressed",links(f).isEmpty());
        f.test("button on");f.run(1000);
        JSONObject level=f.of(8199).get(0).getJSONObject("body"),info=f.of(4130).get(0).getJSONObject("body");
        assertEquals(5,level.getInt("component_type"));assertEquals(9001,level.getInt("serial_number"));assertEquals("00009001",info.getString("serial_number"));
        assertEquals("500-0300",info.getString("part_number"));assertEquals("003",info.getString("hardware_revision"));
        assertEquals("[9001:2]",links(f).toString());assertEquals(2,listed(f,5));
        assertEquals("on",f.test("button on").getString("did"));f.run(40);assertFalse(f.last().getBoolean("is_racked"));
    }
    @Test public void searchEndsByItself() throws Exception {
        Fake f=new Fake();f.run(100);f.send(unlink(9002,1100,2));f.test("set search=5000");did(f,BOTH);f.run(5100);
        assertEquals("search timed out",f.logged("hub").getString("did"));
        f.test("button on part=bar");f.run(1000);assertEquals("[9002:5]",links(f).toString());
        did(f,search(false,false,false,true,true));f.run(1000);assertTrue("a bar is no handle",links(f).isEmpty());
        did(f,search(true,false,false,false,false));f.run(1000);assertEquals("told, not linked","[9002:3]",links(f).toString());assertEquals(0,listed(f,6));
        did(f,BOTH);f.run(1000);assertEquals("[9002:2]",links(f).toString());
    }
    @Test public void newBatteries() throws Exception {
        Fake f=new Fake();f.run(100);
        f.test("batteries part=handle n=2 keep=1");f.run(1000);assertEquals("nothing: no battery or too far away",f.test("button on n=2").getString("did"));
        f.run(1500);assertEquals("[9003:4]",links(f).toString());
        assertEquals("woke up",f.test("button on n=2").getString("did"));f.run(600);assertEquals("[9003:1]",links(f).toString());
        f.run(40);assertTrue(f.last().getBoolean("is_racked"));
        f.test("batteries part=bar");f.run(2500);assertEquals("[9002:4, 9002:5]",links(f).toString());assertEquals(0,listed(f,6));
        did(f,BOTH);f.test("button on part=bar");f.run(1000);assertEquals("[9002:2]",links(f).toString());assertEquals(1,listed(f,6));
        // The hub still knows it, the handle does not: it never comes back until somebody unlinks it
        f.test("batteries part=handle keep=hub");f.run(2500);did(f,BOTH);f.test("button on");f.run(1000);
        assertEquals("[9001:4]",links(f).toString());assertEquals(2,listed(f,5));
        did(f,unlink(9001,300,3));f.run(100);did(f,BOTH);f.run(1000);assertEquals("[9001:5, 9001:2]",links(f).toString());
    }
    @Test public void oneMoreHandle() throws Exception {
        Fake f=new Fake();f.run(100);
        assertEquals("nearby handle 9201 n=3",f.test("nearby part=handle").getString("did"));f.run(1000);assertEquals(2,listed(f,5));
        did(f,BOTH);f.run(1000);assertEquals("[9201:2]",links(f).toString());assertEquals(3,listed(f,5));
        did(f,STOP);f.test("set most=6");f.test("nearby part=bar");did(f,BOTH);f.run(1000);assertTrue(links(f).isEmpty());
        assertEquals("no room",f.logged("hub").getString("did"));
    }
    @Test public void anArmLikeTheHouseholdApp() throws Exception {
        Fake f=new Fake();f.run(100);
        did(f,unlink(9101,200,3));f.run(100);assertEquals("[9101:5]",links(f).toString());
        f.send("{\"body\":{\"component_type\":3},\"msgtype\":4134}");f.run(60);assertEquals("0",f.of(4130).get(0).getJSONObject("body").getString("serial_number"));
        did(f,search(false,false,true,false,true));f.test("button on part=left");f.run(1000);assertTrue(links(f).isEmpty());
        did(f,search(false,true,false,false,true));f.run(1000);assertEquals("[9101:2]",links(f).toString());assertEquals(1,listed(f,3));
        assertEquals("pressed",f.test("button on part=left").getString("did"));f.run(200);assertTrue("the ring moves no weight",f.last().getBoolean("is_racked"));
    }
    @Test public void partsOutliveTheService() throws Exception {
        Fake f=new Fake();f.run(100);f.send(unlink(9002,1100,2));f.test("nearby part=handle");did(f,BOTH);f.run(1000);
        long wall=1700000000000L;Fake g=new Fake();g.now=f.now+4000;
        g.board.restore(new JSONObject(f.board.save(wall).toString()),wall+4000);g.run(100);
        assertEquals(3,listed(g,5));assertEquals(0,listed(g,6));
        assertEquals("nearby bar 9202 n=2",g.test("nearby part=bar").getString("did"));
        g.test("reset");assertEquals(2,listed(g,5));assertEquals(1,listed(g,6));
    }
    /** v5 swallowed it: an app that was told "0" waited for ever. */
    @Test public void linkChangeWhileFrozenIsSaidAfterwards() throws Exception {
        Fake f=new Fake();f.run(100);f.test("link status=0 ms=1000");f.run(100);assertEquals("[0]",f.status.toString());
        f.test("freeze ms=3000");f.run(2900);assertEquals("[0]",f.status.toString());assertEquals(1,f.board.link());
        f.run(200);assertEquals("[0, 1]",f.status.toString());
        assertEquals(1,f.of(4135).get(f.of(4135).size()-1).getJSONObject("body").getInt("connection_status"));
        f.status.clear();f.test("freeze ms=5000");f.test("link status=0");f.run(100);f.test("clear");f.run(100);assertEquals("[1]",f.status.toString());
        f.status.clear();f.test("freeze ms=1000");f.run(1500);assertTrue("nothing changed, nothing said",f.status.isEmpty());
    }
}
