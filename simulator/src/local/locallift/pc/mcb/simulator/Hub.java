package local.locallift.pc.mcb.simulator;

import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** The board's Bluetooth hub with the arms, the handles and the bar: who is linked, who is awake, the search for new ones.
 *  Messages 8194 and 8197 in, 8192, 8194, 8199 and 4130 out. How long a real hub searches, how fast it answers and what a battery change does to a link is NOT known: guessed.
 *  Pure Java, called under the board's lock only. */
final class Hub {
    interface Out {
        long now();
        void soon(long ms,int type,JSONObject body);
        void later(long ms,Runnable r);
        void note(String did,String part);
    }
    static final String[] SEARCH={"discover_bars","discover_canoe_left","discover_canoe_right","discover_handles","link_on_discovery"},
            LINK={"accessory_id","action","hw_rev","part_num"};
    private static final int BACK=1,NEW=2,FREE=3,GONE=4,UNLINKED=5;      // events of 8192
    private static final long ADVERTISE=10000;                           // a pressed button is heard so long

    static final class Part {
        final int component,number,hw,serial;                            // 3 left arm, 4 right arm, 5 handle, 6 bar
        boolean linked=true,near=true,awake=true;
        boolean forgot;                                                  // lost its own half of the link: does not come back by itself
        int state=1,percent,mv=2950;
        boolean plugged;
        long heardUntil;                                                 // not linked: a search finds it until then
        Part(int component,int serial) {
            this.component=component;this.serial=serial;
            number=component==5?300:component==6?1100:200;hw=component==6?2:3;
        }
        String name(){return new String[]{"left","right","handle","bar"}[component-3]+" "+serial;}
    }
    private final Out out;
    private final List<Part> parts=new ArrayList<>();
    private boolean[] seek=new boolean[7];                               // by component
    private boolean link;
    private int turn,made;
    long lasts=30000;
    int most=8;

    Hub(Out out){this.out=out;reset();}
    void reset() {
        parts.clear();
        parts.add(new Part(3,9101));parts.add(new Part(4,9102));parts.add(new Part(6,9002));parts.add(new Part(5,9001));parts.add(new Part(5,9003));
        seek=new boolean[7];turn++;made=0;lasts=30000;most=8;
    }

    // ------------------------------------------------------------------ what the apps ask

    /** Answers of 4134. An arm that is not linked is listed with the number 0. */
    void devices(int component,int n) {
        for(Part p:parts)if(component==9 || component==p.component) {
            if(p.linked)out.soon(10+2*n++,4130,info(p,true));
            else if(p.component<5)out.soon(10+2*n++,4130,info(p,false));
        }
    }
    static JSONObject info(int component,String part,String firmware,String hw,String serial) {
        return Board.put(new JSONObject(),"bootloader_version","1.1.1.1","firmware_version",firmware,"hardware_revision",hw,"identifier",component,
                "manufacture_date","20200101","manufacture_line","SIM","part_number",part,"serial_number",serial);
    }
    private static JSONObject info(Part p,boolean linked) {
        return info(p.component,"500-"+String.format("%04d",p.number),"3.7.2.0","00"+p.hw,linked?String.format("%08d",p.serial):"0");
    }
    String search(JSONObject b) {
        boolean[] was=seek;
        seek=new boolean[]{false,false,false,b.optBoolean(SEARCH[1]),b.optBoolean(SEARCH[2]),b.optBoolean(SEARCH[3]),b.optBoolean(SEARCH[0])};
        Object l=b.opt(SEARCH[4]);
        link=l instanceof Boolean?(Boolean)l:b.optInt(SEARCH[4])!=0;
        int mine=++turn;
        if(!seeking()) {
            boolean had=false;for(boolean s:was)had|=s;
            if(had)out.soon(15,8194,echo());
            return had?"search ends":"no search to end";
        }
        out.later(lasts,()->{if(mine==turn && seeking()){seek=new boolean[7];out.note("search timed out",null);out.soon(0,8194,echo());}});
        out.soon(15,8194,echo());
        for(Part p:new ArrayList<>(parts))found(p,250);
        return "search"+(seek[5]?" handles":"")+(seek[6]?" bars":"")+(seek[3]?" left arm":"")+(seek[4]?" right arm":"")+(link?", links":", tells only");
    }
    private JSONObject echo() {
        return Board.put(new JSONObject(),SEARCH[0],seek[6],SEARCH[1],seek[3],SEARCH[2],seek[4],SEARCH[3],seek[5],SEARCH[4],link && seeking()?1:0);
    }
    private boolean seeking(){for(boolean s:seek)if(s)return true;return false;}
    String action(JSONObject b) {
        for(Part p:parts)if(p.serial==b.optInt(LINK[0]) && p.number==b.optInt(LINK[3]) && p.hw==b.optInt(LINK[2])) {
            if(b.optInt(LINK[1])!=2)return "no effect: action "+b.optInt(LINK[1])+" is not known here";
            if(!p.linked)return "no effect: not linked";
            out.later(60,()->drop(p));
            return "unlink "+p.name();
        }
        return "no effect: no such accessory";
    }

    // ------------------------------------------------------------------ what the accessories do

    private void event(Part p,int event,long ms) {
        out.soon(ms,8192,Board.put(new JSONObject(),"accessory_id",p.serial,"event",event,"hw_rev",p.hw,"part_num",p.number));
    }
    void battery(Part p,long ms) {
        out.soon(ms,8199,Board.put(new JSONObject(),"battery_level_mv",p.mv,"battery_level_pct",p.percent,"battery_state",p.state,"component_type",p.component,
                "hw_rev",p.hw,"is_plugged_in",p.plugged,"part_num",p.number,"serial_number",p.serial));
    }
    private void drop(Part p) {
        if(!p.linked)return;
        p.linked=false;p.forgot=true;p.awake=false;
        out.note("unlinked",p.name());
        event(p,UNLINKED,0);
    }
    /** An accessory that is not linked is found while the hub searches for its kind and its button was pressed a moment ago. */
    private void found(Part p,long ms) {
        if(p.linked || !p.near || out.now()>p.heardUntil || !seek[p.component])return;
        int mine=turn;
        out.later(ms,()->{
            if(mine!=turn || p.linked || !p.near)return;
            if(!link){event(p,FREE,0);return;}
            int n=0;for(Part x:parts)if(x.linked)n++;
            if(n>=most){out.note("no room",p.name());return;}
            p.linked=p.awake=true;p.forgot=false;
            out.note("linked",p.name());
            event(p,NEW,0);out.soon(140,4130,info(p,true));battery(p,360);
        });
    }
    /** Somebody presses the button. "pressed": linked and awake, so the press counts. */
    String press(Part p) {
        if(!p.near)return "nothing: no battery or too far away";
        if(p.linked && !p.forgot) {
            if(p.awake)return "pressed";
            p.awake=true;
            out.note("awake",p.name());
            event(p,BACK,120);out.soon(260,4130,info(p,true));battery(p,420);
            return "woke up";
        }
        p.heardUntil=out.now()+ADVERTISE;
        found(p,250);
        return "looks for a trainer";
    }
    Part part(String name,int n) {
        int c="left".equals(name)?3:"right".equals(name)?4:"bar".equals(name)?6:"handle".equals(name)?5:0;
        for(Part p:parts)if(p.component==c && --n==0)return p;
        throw new IllegalArgumentException("no such part");
    }

    // ------------------------------------------------------------------ test commands

    /** null: not one of ours. part=handle|bar|left|right, n=1.. for the first, second, ... of that kind. */
    String test(String name,JSONObject o) {
        if("nearby".equals(name)) {
            int c="bar".equals(o.optString("part","handle"))?6:5;
            Part p=new Part(c,9200+ ++made);
            p.linked=p.awake=false;p.forgot=true;
            p.heardUntil=out.now()+(long)(1000*Motion.num(o,"s",60,0,3600));
            parts.add(p);
            found(p,250);
            int n=0;for(Part x:parts)if(x.component==c)n++;
            return "nearby "+p.name()+" n="+n;
        }
        if(!"batteries".equals(name) && !"sleep".equals(name) && !"away".equals(name) && !"here".equals(name))return null;
        Part p=part(o.optString("part","handle"),o.optInt("n",1));
        if("here".equals(name)){p.near=true;return "here";}
        boolean told=p.linked && p.awake;
        p.awake=false;
        if(told)event(p,GONE,0);
        if("sleep".equals(name))return "asleep";
        p.near=false;
        if("away".equals(name))return "away";
        // The batteries come out and new ones go in. keep: the link outlives it (1), only the hub still knows it (hub), or it is gone (0)
        String keep=o.optString("keep","0");
        out.later((long)Motion.num(o,"ms",2000,0,3600000),()->{
            p.near=true;p.state=1;p.percent=0;p.mv=3180;p.plugged=false;
            out.note("new batteries",p.name());
            if("hub".equals(keep))p.forgot=true;
            else if(!"1".equals(keep))drop(p);
        });
        return "batteries out";
    }
    void level(Part p,JSONObject o) {
        p.mv=o.optInt("mv",3900);p.percent=o.optInt("pct",80);p.state=o.optInt("state",1);p.plugged=o.optInt("plugged")==1;
        battery(p,0);
    }
    /** An event as it is, for tests that want exactly this one. */
    void say(Part p,int event) {
        if(event==BACK || event==NEW){p.linked=p.awake=true;p.forgot=false;}
        else if(event==UNLINKED){p.linked=p.awake=false;p.forgot=true;}
        else if(event==GONE)p.awake=false;
        event(p,event,0);
    }
    JSONArray state() {
        JSONArray all=new JSONArray();
        for(Part p:parts)all.put(p.name()+(p.linked?" linked":" free")+(p.near?p.awake?" awake":" asleep":" away")+(p.forgot && p.linked?" forgot":""));
        for(int c=3;c<7;c++)if(seek[c])all.put("searching "+c);
        return all;
    }

    // ------------------------------------------------------------------ outlives the service process

    JSONArray save() {
        JSONArray all=new JSONArray();
        for(Part p:parts)all.put(new JSONArray().put(p.component).put(p.serial).put(p.linked).put(p.near).put(p.awake).put(p.forgot).put(p.state).put(p.percent).put(p.mv));
        return all;
    }
    void restore(JSONArray all) {
        if(all==null)return;                                             // saved by an older simulator
        try {
            List<Part> back=new ArrayList<>();
            for(int i=0;i<all.length();i++) {
                JSONArray a=all.getJSONArray(i);
                Part p=new Part(a.getInt(0),a.getInt(1));
                p.linked=a.getBoolean(2);p.near=a.getBoolean(3);p.awake=a.getBoolean(4);p.forgot=a.getBoolean(5);
                p.state=a.getInt(6);p.percent=a.getInt(7);p.mv=a.getInt(8);
                if(p.serial>9200 && p.serial<10000)made=Math.max(made,p.serial-9200);
                back.add(p);
            }
            parts.clear();parts.addAll(back);
        } catch(JSONException damaged){/* the parts of a fresh board */}
    }
}
