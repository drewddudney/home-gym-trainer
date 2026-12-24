package app.homegym;

import org.json.JSONObject;
import org.junit.Test;
import java.util.ArrayList;
import java.util.List;
import static org.junit.Assert.*;
import app.homegym.Accessories.Item;
import app.homegym.Accessories.Kind;
import app.homegym.Accessories.Step;
import app.homegym.Accessories.View;

/** Linking and unlinking, one tick every 75 ms like MotorLink's. */
public class AccessoriesTest {
    private static final String END="{\"discover_bars\":false,\"discover_canoe_left\":false,\"discover_canoe_right\":false,\"discover_handles\":false,\"link_on_discovery\":false}",
            BOTH=END.replace("bars\":false","bars\":true").replace("handles\":false","handles\":true").replace("discovery\":false","discovery\":true"),
            LEFT=END.replace("left\":false","left\":true").replace("discovery\":false","discovery\":true");
    private final Accessories kit=new Accessories();
    private long now=100000;
    private String why="";
    private boolean up=true,off=true;
    private final List<String> out=new ArrayList<>();
    private MotorMessages.Message last;

    private static JSONObject json(String text){try{return new JSONObject(text);}catch(org.json.JSONException bad){throw new AssertionError(text);}}
    private void run(long ms) {
        for(long end=now+ms;now<end;now+=75) {
            MotorMessages.Message m=kit.due(why,up,off,now);
            if(m==null)continue;
            last=m;
            JSONObject j=json(m.json);
            assertEquals(m.type,j.optInt("msgtype"));
            String body=m.json.substring(8,m.json.indexOf(",\"msgtype\""));
            out.add(m.type==4134?"?"+j.optJSONObject("body").optInt("component_type"):m.type+(body.equals(BOTH)?" both":body.equals(LEFT)?" left":body.equals(END)?" end":" "+body));
        }
    }
    private String sent(){String s=out.toString();out.clear();return s;}
    private void say(int type,String body){kit.message(json("{\"msgtype\":"+type+",\"body\":"+body+"}"),now);}
    private void listed(int kind,int serial) {
        int part=kind==5?300:kind==6?1100:200;
        say(4130,"{\"identifier\":"+kind+",\"serial_number\":\""+(serial==0?"0":String.format("%08d",serial))+"\",\"part_number\":\"500-"+String.format("%04d",part)
                +"\",\"hardware_revision\":\""+(kind==6?"002":"003")+"\",\"firmware_version\":\"3.7.2.0\",\"bootloader_version\":\"1.2.3.1\"}");
    }
    private void event(int part,int serial,int event){say(8192,"{\"accessory_id\":"+serial+",\"event\":"+event+",\"hw_rev\":"+(part==1100?2:3)+",\"part_num\":"+part+"}");}
    private void button(int part,int serial,int act){say(8195,"{\"accessory_id\":"+serial+",\"button_event\":"+act+",\"part_num\":"+part+",\"hw_rev\":3}");}
    private void battery(int kind,int part,int serial,int state,int percent) {
        say(8199,"{\"battery_level_mv\":2900,\"battery_level_pct\":"+percent+",\"battery_state\":"+state+",\"component_type\":"+kind+",\"hw_rev\":3,\"is_plugged_in\":false,\"part_num\":"+part+",\"serial_number\":"+serial+"}");
    }
    private View view(){return kit.view(now);}
    private Item item(String name){for(Item i:view().items)if(i.name().equals(name))return i;return null;}
    private void house() {
        kit.refresh();run(400);assertEquals("[?3, ?4, ?5, ?6]",sent());
        listed(3,551101);listed(4,551102);listed(6,771200);listed(5,664711);listed(5,664702);
        run(700);sent();
    }

    @Test public void theListAsTheBoardGivesIt() {
        assertEquals("arms are always there",2,view().items.size());
        house();
        StringBuilder names=new StringBuilder();
        for(Item i:view().items)names.append(i.name()).append(' ').append(i.tail).append(i.linked?" linked, ":", ");
        assertEquals("Handle 1 4702 linked, Handle 2 4711 linked, Bar 1200 linked, Left arm 1101 linked, Right arm 1102 linked, ",names.toString());
        assertEquals("Linked, not heard yet",Accessories.life(item("Bar"),now));
        assertEquals("Battery not known yet",Accessories.battery(item("Bar")));
        assertEquals("No. …1200  ·  software 3.7.2.0",Accessories.about(item("Bar")));
        battery(6,1100,771200,1,0);battery(5,300,664711,2,0);battery(5,300,664702,3,7);
        assertEquals("Battery good",Accessories.battery(item("Bar")));
        assertEquals("Battery low",Accessories.battery(item("Handle 2")));
        assertEquals("Replace the batteries now, 7 %",Accessories.battery(item("Handle 1")));
        now+=130000;assertEquals("Linked, heard 2 min ago",Accessories.life(item("Bar"),now));
        event(300,664711,4);assertTrue(item("Handle 2").asleep);assertFalse(item("Handle 1").asleep);
        event(300,664711,1);assertEquals("Linked, heard just now",Accessories.life(item("Handle 2"),now));
        // The page tells two handles apart by the button
        button(300,664711,1);assertTrue(item("Handle 2").pressed);assertFalse(item("Handle 1").pressed);
        button(300,664711,3);now+=1000;assertTrue(item("Handle 2").pressed);now+=1000;assertFalse(item("Handle 2").pressed);
        listed(5,0);assertNotNull("0 says nothing about a handle",item("Handle 2"));
        listed(3,0);assertFalse(item("Left arm").linked);assertEquals("Not linked",Accessories.life(item("Left arm"),now));
        say(4130,"{\"identifier\":5,\"serial_number\":\"SIMULATED6\",\"part_number\":\"500-0300\",\"hardware_revision\":\"003\"}");
        say(4130,"{\"identifier\":5,\"serial_number\":\"00000077\",\"part_number\":\"500-0000\",\"hardware_revision\":\"003\"}");
        event(0,78,2);event(300,0,2);
        assertEquals(5,view().items.size());
        run(500);assertEquals("nothing leaves by itself","[]",sent());
    }
    @Test public void connectANewHandle() {
        house();kit.connect(Kind.HANDLE,now);run(300);
        assertEquals("[8194 both]",sent());assertEquals(Step.SEARCH,view().step);
        run(3000);listed(5,664702);assertEquals("one that is linked already is no news",Step.SEARCH,view().step);
        event(300,664702,1);assertEquals(Step.SEARCH,view().step);
        event(300,669999,2);run(300);assertEquals("[?5]",sent());
        listed(5,669999);View v=view();
        assertEquals(Step.DONE,v.step);assertEquals("9999",v.item.tail);assertEquals(3,v.item.number);assertFalse(v.leaving);
        run(300);assertEquals("the board stops looking","[8194 end]",sent());
        kit.cancel();run(5000);assertEquals("[]",sent());assertEquals(Step.NONE,view().step);assertEquals(6,view().items.size());
    }
    @Test public void onlyTheEventOrOnlyTheListIsEnough() {
        house();kit.connect(Kind.BAR,now);run(200);event(300,669999,2);run(1200);assertEquals(Step.SEARCH,view().step);run(500);assertEquals(Step.DONE,view().step);
        kit.connect(Kind.BAR,now);run(200);listed(5,668888);assertEquals(Step.DONE,view().step);assertEquals("8888",view().item.tail);
    }
    @Test public void nothingFoundThenAgain() {
        house();kit.connect(Kind.HANDLE,now);run(20000);assertEquals("looks twice, as long as the original each time","[8194 both, 8194 both]",sent());
        assertTrue(view().progress>.95f);run(300);
        assertEquals(Step.FAILED,view().step);assertEquals(Accessories.NOT_FOUND,view().problem);assertEquals("[8194 end]",sent());
        kit.retry(now);run(200);assertEquals("[8194 both]",sent());assertEquals(Step.SEARCH,view().step);
        kit.cancel();run(100);assertEquals("[8194 end]",sent());run(20000);assertEquals("[]",sent());
    }
    @Test public void disconnect() {
        house();long bar=item("Bar").key;
        kit.disconnect(bar,now);run(300);
        assertEquals("[8197 {\"accessory_id\":771200,\"action\":2,\"hw_rev\":2,\"part_num\":1100}]",sent());assertEquals(Step.UNLINK,view().step);assertTrue(view().leaving);
        event(1100,771200,5);assertEquals(Step.DONE,view().step);assertFalse(view().item.linked);assertNull(item("Bar"));
        run(1000);assertEquals("no search, so nothing to end","[]",sent());kit.cancel();
        battery(6,1100,771200,1,0);assertNull("a late word does not bring it back",item("Bar"));
        kit.connect(Kind.BAR,now);run(200);sent();event(1100,771200,2);listed(6,771200);assertEquals(Step.DONE,view().step);assertNotNull(item("Bar"));
    }
    @Test public void disconnectWithoutAnswer() {
        house();kit.disconnect(item("Handle 1").key,now);run(5300);
        assertEquals("told once, not again and again",1,out.size());assertEquals(Step.FAILED,view().step);assertEquals(Accessories.NO_ANSWER,view().problem);
        assertTrue("still linked as far as anybody knows",item("Handle 1").linked);
        sent();kit.retry(now);run(200);assertTrue(sent().startsWith("[8197"));event(300,664702,5);assertEquals(Step.DONE,view().step);assertTrue(view().leaving);
    }
    /** New batteries. */
    @Test public void reconnect() {
        house();long key=item("Handle 1").key;
        event(300,664702,4);kit.check(key,now);run(3000);
        assertEquals("asking needs no message","[]",sent());assertEquals(Step.CHECK,view().step);
        event(300,664711,1);button(300,664711,1);assertEquals("the other handle does not count",Step.CHECK,view().step);
        event(300,664702,1);assertEquals(Step.DONE,view().step);assertEquals("4702",view().item.tail);assertTrue(view().item.linked);
        // Awake already: any press will do
        kit.check(key,now);run(75);button(300,664702,1);assertEquals(Step.DONE,view().step);
        // It does not come back: unlink, a second, search
        kit.check(key,now);run(15200);assertEquals(Accessories.SILENT,view().problem);assertEquals("[]",sent());
        kit.retry(now);assertEquals(Step.CHECK,view().step);run(15200);
        kit.relink(key,now);run(300);assertEquals("[8197 {\"accessory_id\":664702,\"action\":2,\"hw_rev\":3,\"part_num\":300}]",sent());
        event(300,664702,5);run(900);assertEquals("[]",sent());assertEquals(Step.SEARCH,view().step);assertEquals(0,view().progress,0);
        run(300);assertEquals("[8194 both]",sent());
        event(300,664702,2);listed(5,664702);assertEquals(Step.DONE,view().step);assertFalse(view().leaving);assertEquals("4702",view().item.tail);
        run(100);assertEquals("[8194 end]",sent());
    }
    /** The board drops it while we wait for a press: nothing left to forget, so it looks for it at once. */
    @Test public void linkLostWithTheBatteries() {
        house();kit.check(item("Bar").key,now);run(500);event(1100,771200,4);event(1100,771200,5);
        assertEquals(Step.SEARCH,view().step);assertEquals("Bar",view().kind.title);run(1200);assertEquals("[8194 both]",sent());
        run(20200);assertEquals(Accessories.NOT_FOUND,view().problem);sent();
        kit.retry(now);run(1200);assertEquals("[8194 both]",sent());event(1100,771200,2);listed(6,771200);assertEquals(Step.DONE,view().step);
    }
    /** As the original's "Relink": forget, ask, look for this arm alone, ask once a second. */
    @Test public void relinkAnArm() {
        house();kit.relink(item("Left arm").key,now);run(1200);
        assertEquals("[8197 {\"accessory_id\":551101,\"action\":2,\"hw_rev\":3,\"part_num\":200}, ?3]",sent());
        listed(3,0);assertEquals("the empty place in the list is enough",Step.SEARCH,view().step);run(1200);assertEquals("[8194 left]",sent());
        run(3100);assertEquals("[?3, ?3, ?3]",sent());listed(3,0);assertEquals(Step.SEARCH,view().step);
        listed(3,551101);assertEquals(Step.DONE,view().step);assertTrue(item("Left arm").linked);run(100);assertEquals("[8194 end]",sent());
        // A new ring on the same arm takes the place of the old one
        kit.relink(item("Left arm").key,now);run(100);event(200,551101,5);run(1200);event(200,558888,2);listed(3,558888);
        assertEquals("8888",item("Left arm").tail);assertEquals(5,view().items.size());assertEquals(Step.DONE,view().step);
    }
    @Test public void neverWithWeightOnAndItSaysWhy() {
        house();
        why="Turn the weight off first";off=false;run(800);
        for(int i=0;i<4;i++) {
            if(i==0)kit.connect(Kind.HANDLE,now);else if(i==1)kit.disconnect(item("Bar").key,now);else if(i==2)kit.relink(item("Left arm").key,now);else kit.check(item("Bar").key,now);
            assertEquals(Step.FAILED,view().step);assertEquals(why,view().problem);run(2000);kit.retry(now);assertEquals(Step.FAILED,view().step);
        }
        assertEquals("[]",sent());assertEquals(why,view().blocked);
        why="";off=true;run(75);kit.connect(Kind.HANDLE,now);run(300);assertEquals("[8194 both]",sent());
        // Weight comes on in the middle: the flow ends, the end of the search waits until it is off
        why="Turn the weight off first";off=false;run(5000);assertEquals("[]",sent());assertEquals(Step.FAILED,view().step);
        why="A set is loaded";off=true;run(300);assertEquals("[8194 end]",sent());
    }
    /** A press on a linked handle turns 5 lb on for a blink before the app takes it off again. */
    @Test public void aBlinkOfWeightEndsNothing() {
        house();kit.connect(Kind.HANDLE,now);run(300);sent();
        why="Turn the weight off first";off=false;run(400);assertEquals(Step.SEARCH,view().step);assertEquals("",view().blocked);
        why="";off=true;run(300);assertEquals(Step.SEARCH,view().step);assertEquals("[]",sent());
        why="Turn the weight off first";off=false;kit.cancel();kit.check(item("Bar").key,now);run(300);assertEquals(Step.CHECK,view().step);assertEquals("[]",sent());
        why="";off=true;run(75);assertEquals("[8194 end]",sent());
    }
    @Test public void messagesThatDoNotLeave() {
        house();kit.connect(Kind.HANDLE,now);run(75);kit.unsent(last);assertEquals(Accessories.NOT_SENT,view().problem);
        run(200);assertEquals("one end too many does no harm","[8194 both, 8194 end]",sent());
        kit.unsent(last);run(100);assertEquals("[8194 end]",sent());run(1000);assertEquals("[]",sent());
        up=off=false;why="No connection to the trainer";kit.refresh();run(1000);assertEquals("questions wait for the link","[]",sent());
        up=off=true;why="";run(400);assertEquals("[?3, ?4, ?5, ?6]",sent());
        Accessories fresh=new Accessories();fresh.connect(Kind.HANDLE,now);assertEquals("No connection to the trainer",fresh.view(now).problem);
    }
    /** The page asks for the list and somebody taps at once: those that are linked already must not look like the new one. */
    @Test public void tapBeforeTheListIsThere() {
        kit.due("",true,true,now);kit.refresh();kit.connect(Kind.HANDLE,now);run(500);assertEquals("[?3, ?4, ?5, ?6]",sent());
        listed(5,664711);listed(5,664702);listed(6,771200);run(600);assertEquals("[8194 both]",sent());assertEquals(Step.SEARCH,view().step);
    }
    @Test public void noSerialNumberInWords() {
        house();StringBuilder all=new StringBuilder();
        for(Item i:view().items)all.append(i.name()).append(Accessories.about(i)).append(Accessories.life(i,now)).append(Accessories.battery(i));
        for(int serial:new int[]{551101,551102,771200,664711,664702})assertFalse(all.toString().contains(String.valueOf(serial)));
        for(Kind k:Kind.values())assertTrue(Accessories.press(k).startsWith("Press "));
        assertEquals("Press the button of the left arm",Accessories.press(Kind.LEFT_ARM));
    }
    @Test public void armWords() {
        ArmState s=new ArmState();
        assertEquals("Linked. Move it to see its position",Accessories.position(s.left()));
        s.message(json("{msgtype:4113,body:{is_rotation_and_telescope_locked:true,location:0,rotation_position:3}}"),1);
        s.message(json("{msgtype:4128,body:{left_cart_position:5,right_cart_position:0}}"),1);
        assertEquals("Locked, height 5, angle 3",Accessories.position(s.left()));assertEquals("Not locked",Accessories.position(s.right()));
    }
}
