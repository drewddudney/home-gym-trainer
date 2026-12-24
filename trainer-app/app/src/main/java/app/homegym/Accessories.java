package app.homegym;

import org.json.JSONObject;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** The handles, the bar and the arms as the board's Bluetooth hub knows them, and the steps that link one.
 *  TrainerPage shows it; MotorLink brings the news and carries the messages.
 *  Decides nothing about weight: MotorLink says why nothing may be changed now (blocked) and whether the weight is proven off.
 *  Pure: no Android, no clock. Any thread. A serial number leaves this object only inside a message to the board; the page gets
 *  the last four digits, to tell two handles apart. */
final class Accessories {
    enum Kind {
        LEFT_ARM(3,"Left arm"),RIGHT_ARM(4,"Right arm"),HANDLE(5,"Handle"),BAR(6,"Bar");
        final int type;                        // component_type of 4134 and 8199, identifier of 4130
        final String title;
        Kind(int type,String title){this.type=type;this.title=title;}
        boolean arm(){return this==LEFT_ARM || this==RIGHT_ARM;}
        static Kind of(int type){return type<3 || type>6?null:values()[type-3];}
    }
    enum Step {
        NONE,
        CHECK,                                 // waits for a sign of life from an accessory that is linked. Sends nothing
        UNLINK,                                // the board was told to forget it
        SEARCH,                                // the board looks for a new one; somebody has to press its button
        DONE,FAILED
    }
    private enum Goal {CONNECT,CHECK,RELINK,DISCONNECT}
    /** SEARCH_MS: as long as the original looks before it offers to try again. Here it looks twice by itself. */
    static final int SEARCH_MS=10000,SEARCHES=2,CHECK_MS=15000,UNLINK_MS=5000,ASK_MS=1000,LIST_MS=600,SETTLE_MS=1500,PRESSED_MS=1500,BLINK_MS=700,UNKNOWN_BATTERY=0,LOW=2,CRITICAL=3;
    private static final int BACK=1,NEW=2,GONE=4,UNLINKED=5;
    static final String SILENT="It did not answer",NOT_FOUND="Nothing found",NO_ANSWER="The trainer did not answer",NOT_SENT="The trainer did not take the message";

    /** A copy for the page. */
    static final class Item {
        long key;                              // for the calls below, not for people
        Kind kind;
        int number;                            // 1, 2: the handles in a fixed order
        String tail="",firmware="";
        boolean linked,asleep,pressed;
        long heardMs;                          // 0 = not since this app started
        int battery,percent;                   // 0 unknown, 1 good, 2 low, 3 critical; percent 0 = not measured
        String name(){return kind==Kind.HANDLE?"Handle "+number:kind.title;}
    }
    /** What the page shows, twice or more a second. */
    static final class View {
        final List<Item> items=new ArrayList<>();      // handles, bar, left arm, right arm. Arms are always there
        String blocked="";                             // why nothing may be changed now, or ""
        Step step=Step.NONE;
        Kind kind;                                     // of the accessory it is about
        Item item;                                     // the one it is about; for DONE the one that was linked. May be null
        boolean leaving;                               // it ends with the unlinking
        float progress;                                // of SEARCH and CHECK, 0 to 1
        String problem="";
    }

    private static final class Part {
        Kind kind;int serial,number,hw;String firmware="";
        boolean linked=true;
        String tail(){String s=String.valueOf(serial&0xffffffffL);return s.length()>4?s.substring(s.length()-4):s;}
    }
    /** What an accessory said about itself. Kept apart: it may come before the board has listed it. */
    private static final class Life {boolean asleep;long heardMs,pressMs=-PRESSED_MS;boolean down;int battery,percent;}

    private final Map<Long,Part> parts=new HashMap<>();
    private final Map<Long,Life> lives=new HashMap<>();
    private final ArrayDeque<Integer> asks=new ArrayDeque<>();
    private String blocked="No connection to the trainer";
    private long whyMs=-1;
    private boolean searching;                         // the board has been told to look and not yet to stop

    // the flow that runs: one at a time
    private Step step=Step.NONE;
    private Goal goal;
    private Kind kind;
    private long about,found;                          // keys, 0 = none
    private boolean sent;
    private long since,sentMs,askedMs,foundMs,listMs=-LIST_MS;
    private int tries;
    private String problem="";

    private static long key(int part,int serial){return (long)part<<32|(serial&0xffffffffL);}

    // ------------------------------------------------------------------ wishes, main thread

    /** The board repeats who is linked. */
    synchronized void refresh(){asks.clear();for(int c=3;c<=6;c++)asks.add(c);}
    /** Look for a new accessory: a handle or the bar, or for an arm that is not linked. */
    synchronized void connect(Kind k,long now){begin(Goal.CONNECT,k,0,now);}
    /** After a battery change: is it still linked? It is enough to press its button. Nothing is sent for this. */
    synchronized void check(long key,long now){known(Goal.CHECK,key,now);}
    /** Forget it and look for it again. It cannot be used in between: ask first. */
    synchronized void relink(long key,long now){known(Goal.RELINK,key,now);}
    /** Forget it. Ask first. */
    synchronized void disconnect(long key,long now){known(Goal.DISCONNECT,key,now);}
    /** The same once more, from where it failed. */
    synchronized void retry(long now) {
        if(step!=Step.FAILED || goal==null)return;
        if(goal==Goal.CONNECT)begin(goal,kind,0,now);else known(goal,about,now);
    }
    /** Closes the flow at any point. A search that runs is ended as soon as the weight is proven off. */
    synchronized void cancel(){step=Step.NONE;goal=null;kind=null;about=found=0;problem="";}
    private void known(Goal g,long key,long now) {
        Part p=parts.get(key);
        if(p!=null)begin(g,p.kind,key,now);
        else if(g==Goal.RELINK && kind!=null)begin(Goal.CONNECT,kind,0,now);      // the board has dropped it meanwhile
        else cancel();
    }
    private void begin(Goal g,Kind k,long key,long now) {
        cancel();
        goal=g;kind=k;about=key;
        Part p=parts.get(key);
        if(!blocked.isEmpty())fail(blocked);
        else if(g==Goal.DISCONNECT && !p.linked)step=Step.DONE;
        else go(g==Goal.CHECK && p.linked?Step.CHECK:g==Goal.CONNECT || !p.linked?Step.SEARCH:Step.UNLINK,now);
    }
    private void go(Step s,long now){step=s;since=now;sent=false;tries=0;found=0;askedMs=now;}
    private void fail(String why){step=Step.FAILED;problem=why;}

    // ------------------------------------------------------------------ what the board says, motor thread

    synchronized void message(JSONObject e,long now) {
        int type=e.optInt("msgtype");
        if(type!=4130 && type!=8192 && type!=8195 && type!=8199)return;
        JSONObject b=e.optJSONObject("body");
        if(b==null)return;
        if(type==4130)listed(b,now);
        else if(type==8192)link(b,now);
        else {
            long key=key(b.optInt("part_num"),(int)b.optLong(type==8195?"accessory_id":"serial_number"));
            Life l=heard(key,now);
            if(type==8195) {
                int act=b.optInt("button_event");
                if(act==1 || act==2){l.down=true;l.pressMs=now;}else l.down=false;
            } else {
                int state=b.optInt("battery_state"),percent=b.optInt("battery_level_pct");
                l.battery=state<0 || state>CRITICAL?UNKNOWN_BATTERY:b.optBoolean("is_plugged_in") && state>1?1:state;
                l.percent=percent>0 && percent<=100?percent:0;          // the real board says 0: not measured
            }
            alive(key,now);
        }
    }
    private Life life(long key){Life l=lives.get(key);if(l==null)lives.put(key,l=new Life());return l;}
    private Life heard(long key,long now){Life l=life(key);l.heardMs=now;l.asleep=false;return l;}
    /** Answer to 4134, or an accessory that has just come: serial number 0 = nothing linked. That it is listed says nothing about its battery. */
    private void listed(JSONObject b,long now) {
        Kind k=Kind.of(b.optInt("identifier"));
        if(k==null)return;
        int serial,number,hw;
        try {
            serial=(int)Long.parseLong(b.optString("serial_number").trim());
            String part=b.optString("part_number");
            number=Integer.parseInt(part.substring(part.lastIndexOf('-')+1).trim());
            hw=Integer.parseInt(b.optString("hardware_revision").trim());
        } catch(NumberFormatException foreign){return;}
        if(!sound(serial,number,hw))return;
        if(serial==0) {
            if(!k.arm())return;
            for(Part p:parts.values())if(p.kind==k)forgotten(p,now);
            return;
        }
        long key=key(number,serial);
        Part p=parts.get(key);
        boolean fresh=p==null || !p.linked;
        if(k.arm())for(Part x:new ArrayList<>(parts.values()))if(x.kind==k && x!=p)parts.remove(key(x.number,x.serial));
        if(p==null)parts.put(key,p=new Part());
        p.kind=k;p.serial=serial;p.number=number;p.hw=hw;p.firmware=b.optString("firmware_version");p.linked=true;
        if(step==Step.SEARCH && sent && mine(k) && (fresh || key==found)){found=key;done();}
    }
    /** They must fit into a message to the board. */
    private static boolean sound(int serial,int part,int hw){return serial==0 || part>0 && part<=0xffff && hw>=0 && hw<=0xffff;}
    private boolean mine(Kind k){return kind==k || !kind.arm() && !k.arm();}
    private void link(JSONObject b,long now) {
        int number=b.optInt("part_num"),serial=(int)b.optLong("accessory_id"),event=b.optInt("event");
        if(serial==0 || !sound(serial,number,b.optInt("hw_rev")))return;
        long key=key(number,serial);
        Part p=parts.get(key);
        if(event==UNLINKED) {
            lives.remove(key);
            if(p!=null)forgotten(p,now);
        } else if(event==GONE)life(key).asleep=true;
        else if(event==BACK || event==NEW) {
            heard(key,now);
            boolean fresh=p==null || !p.linked;
            Kind k=p!=null?p.kind:number/100==3?Kind.HANDLE:number/100==11?Kind.BAR:kind!=null && kind.arm()?kind:null;
            if(k==null){refresh();return;}                 // an arm, but which? The board's list says it
            if(p==null){p=new Part();p.kind=k;p.serial=serial;p.number=number;parts.put(key,p);}
            p.hw=b.optInt("hw_rev");p.linked=true;
            if(p.firmware.isEmpty() && !asks.contains(k.type))asks.add(k.type);
            if(event==NEW && step==Step.SEARCH && sent && mine(k) && (fresh || found==0)){found=key;foundMs=now;}
            alive(key,now);
        }
    }
    /** The board no longer knows it. Arms stay on the page, handles and the bar leave it. */
    private void forgotten(Part p,long now) {
        long key=key(p.number,p.serial);
        p.linked=false;
        if(!p.kind.arm() && key!=about)parts.remove(key);
        if(key!=about)return;
        if(step==Step.UNLINK) {
            if(goal==Goal.RELINK)go(Step.SEARCH,now);else step=Step.DONE;
        } else if(step==Step.CHECK){goal=Goal.RELINK;go(Step.SEARCH,now);}      // the battery change cost it its link: nothing left to ask
    }
    private void alive(long key,long now){if(step==Step.CHECK && key==about){found=key;done();}}
    private void done(){step=Step.DONE;foundMs=0;}

    // ------------------------------------------------------------------ messages out, motor thread

    /** The next message to send, or null. why: nothing may be changed now, "" = it may. up: the board hears us. off: weight is
     *  proven off in fresh readings, needed for all but the questions. */
    synchronized MotorMessages.Message due(String why,boolean up,boolean off,long now) {
        if(why.isEmpty()){blocked="";whyMs=-1;}
        else {
            // A press on a linked handle turns 5 lb on for a blink before the app takes it off again. That is no reason to give up.
            if(whyMs<0)whyMs=now;
            if(!blocked.isEmpty() || now-whyMs>=BLINK_MS)blocked=why;
        }
        if(!blocked.isEmpty() && step!=Step.NONE && step!=Step.DONE && step!=Step.FAILED)fail(blocked);
        if(up && !asks.isEmpty()) {
            int c=asks.poll();
            if(c>=Kind.HANDLE.type)listMs=now;
            return MotorMessages.info(c);
        }
        if(searching && step!=Step.SEARCH) {
            if(!off)return null;
            searching=false;
            return MotorMessages.SEARCH_END;
        }
        if(!why.isEmpty() || !off)return null;
        switch(step) {
            case CHECK:if(now-since>CHECK_MS)fail(SILENT);break;
            case UNLINK: {
                Part p=parts.get(about);
                if(p==null){fail(NO_ANSWER);break;}
                if(!sent){sent=true;sentMs=askedMs=now;return MotorMessages.unlink(p.serial&0xffffffffL,p.number,p.hw);}
                if(now-sentMs>UNLINK_MS)fail(NO_ANSWER);
                else if(p.kind.arm() && now-askedMs>=ASK_MS){askedMs=now;return MotorMessages.info(p.kind.type);}     // as the original does
                break;
            }
            case SEARCH:
                if(found!=0 && now-foundMs>SETTLE_MS){done();break;}
                if(!sent && (now-since<ASK_MS && goal==Goal.RELINK || now-listMs<LIST_MS)) {
                    // A second between forgetting and looking, as the original. And those that are linked already must not look like new ones
                    break;
                }
                if(!sent || now-sentMs>=SEARCH_MS) {
                    if(tries>=SEARCHES){fail(NOT_FOUND);break;}
                    tries++;sent=searching=true;sentMs=askedMs=now;
                    if(tries==1)since=now;
                    return kind.arm()?MotorMessages.search(false,false,kind==Kind.LEFT_ARM,kind==Kind.RIGHT_ARM):MotorMessages.search(true,true,false,false);
                }
                if(kind.arm() && now-askedMs>=ASK_MS){askedMs=now;return MotorMessages.info(kind.type);}
                break;
            default:
        }
        return null;
    }
    /** The message of due() did not leave: weight came on in between, or the service did not take it. */
    synchronized void unsent(MotorMessages.Message m) {
        if(m==MotorMessages.SEARCH_END)searching=true;       // again at the next chance
        else if(!m.info() && (step==Step.SEARCH || step==Step.UNLINK))fail(NOT_SENT);
    }

    // ------------------------------------------------------------------ for the page

    synchronized View view(long now) {
        View v=new View();
        List<Part> all=new ArrayList<>(parts.values());
        Collections.sort(all,(a,b)->{
            int x=order(a.kind)-order(b.kind);
            return x!=0?x:Long.compare(a.serial&0xffffffffL,b.serial&0xffffffffL);
        });
        int n=0;
        Item[] arms=new Item[2];
        for(Part p:all) {
            Item i=item(p,now);
            if(p.kind==Kind.HANDLE)i.number=++n;
            if(key(p.number,p.serial)==(found!=0?found:about))v.item=i;
            if(p.kind.arm())arms[p.kind==Kind.LEFT_ARM?0:1]=i;
            else if(p.linked)v.items.add(i);
        }
        for(int i=0;i<2;i++) {
            if(arms[i]==null){arms[i]=new Item();arms[i].kind=i==0?Kind.LEFT_ARM:Kind.RIGHT_ARM;}
            v.items.add(arms[i]);
        }
        v.blocked=blocked;v.step=step;v.kind=kind;v.problem=problem;v.leaving=goal==Goal.DISCONNECT;
        if(step==Step.SEARCH)v.progress=sent?Math.min(1,(now-since)/(float)(SEARCH_MS*SEARCHES)):0;
        else if(step==Step.CHECK)v.progress=Math.min(1,(now-since)/(float)CHECK_MS);
        return v;
    }
    private static int order(Kind k){return k==Kind.HANDLE?0:k==Kind.BAR?1:k==Kind.LEFT_ARM?2:3;}
    private Item item(Part p,long now) {
        Item i=new Item();
        Life l=lives.get(key(p.number,p.serial));
        i.key=key(p.number,p.serial);i.kind=p.kind;i.tail=p.tail();i.firmware=p.firmware;i.linked=p.linked;
        if(l!=null) {
            i.asleep=l.asleep;i.heardMs=l.heardMs;i.battery=l.battery;i.percent=l.percent;
            i.pressed=l.down && now-l.pressMs<10000 || now-l.pressMs<PRESSED_MS;
        }
        return i;
    }

    // ------------------------------------------------------------------ words

    static String battery(Item i) {
        String percent=i.percent>0?", "+i.percent+" %":"";
        if(i.battery==CRITICAL)return "Replace the batteries now"+percent;
        if(i.battery==LOW)return "Battery low"+percent;
        if(i.battery==1)return "Battery good"+percent;
        return "Battery not known yet";
    }
    static String life(Item i,long now) {
        if(!i.linked)return "Not linked";
        if(i.pressed)return "Button pressed";
        if(i.asleep)return "Asleep. Its button wakes it";
        if(i.heardMs==0)return "Linked, not heard yet";
        long min=(now-i.heardMs)/60000;
        return "Linked, heard "+(min<1?"just now":min<60?min+" min ago":min<1440?min/60+" h ago":min/1440+(min<2880?" day ago":" days ago"));
    }
    static String about(Item i){return (i.tail.isEmpty()?"":"No. …"+i.tail)+(i.firmware.isEmpty()?"":(i.tail.isEmpty()?"":"  ·  ")+"software "+i.firmware);}
    /** The board tells about an arm only when it moves. */
    static String position(ArmState.Side s) {
        if(!s.known)return "Linked. Move it to see its position";
        if(!s.readable)return "Position cannot be read";
        return (s.locked?"Locked":"Not locked")+(s.height>0?", height "+number(s.height):"")+(s.angle>0?", angle "+number(s.angle):"")+(s.rotation>0?", turn "+s.rotation:"");
    }
    private static String number(double v){return v==Math.rint(v)?String.valueOf((long)v):String.valueOf(v);}
    /** What to press to wake it. */
    static String press(Kind k) {
        return k==Kind.HANDLE?"Press a side button of the handle":k==Kind.BAR?"Press the bar’s button":"Press the button of the "+k.title.toLowerCase(java.util.Locale.US);
    }
}
