package local.locallift.pc.mcb.simulator;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Random;
import org.json.JSONException;
import org.json.JSONObject;

/** The simulated motor board: loaded setting, weight on or off, cables, buttons, link and every fault a test can ask for.
 *  Nothing here ever racks because an app went away: a real one does not either.
 *  Pure Java; the caller moves the clock (elapsedRealtime ms). One lock: this. */
final class Board {
    interface Out {
        long now();
        void event(String json);
        void status(int link);
        void log(JSONObject line);
        void save();
        void later(long ms,Runnable r);
    }
    /** What the messages 19 and 20 must carry. One missing field: no effect, but messageSend still says true. */
    static final String[] PROFILE={"base_weight_lbs","control_mode","dropset_reduction_percent","dropset_speed_threshold","ecc_weight_lbs",
            "flywheel_drag","flywheel_in_pulse_width","flywheel_in_speed_factor","flywheel_mass","flywheel_out_inertia_factor","flywheel_type",
            "frequency_hz","inward_speed_ips","location","max_weight_lbs","number_reps","outward_speed_ips","pilates_max_weight",
            "pilates_spring_constant","rom_weight_lbs","rom_weight_mode","spotter_mode"};
    static final String[] REPS={"ext_max_speed_for_bottom_ips","ext_min_dist_bet_opposite_ext_in","ext_min_speed_for_top_ips",
            "ext_speed_smoothing_span_ips","ext_std_multiplier_bottom_ips","ext_std_multiplier_top_ips","location","mov_alternating",
            "mov_concentric_min_rom_in","mov_dual_sided","mov_eccentric_min_rom_in","mov_eccentric_over_rep","mov_eccentric_over_rom_in",
            "mov_idle_max_speed_th_ips","mov_idle_min_speed_th_ips","mov_is_single_or_dual","mov_max_rom_ratio_diff_in",
            "mov_max_time_bet_oppos_ext_ms","mov_predicted_pos_high_in","mov_predicted_pos_low_in","mov_predicted_rom_high_in",
            "mov_predicted_rom_low_in","mov_start_at_min_or_max"};

    private final Out out;
    private final Random random=new Random(7);

    // the board
    private double base=5,ecc,rom;
    private int mode=10,romMode,spotter;
    private boolean racked=true;
    private double level=5;                  // total weight reached so far while it comes up
    private boolean ramping;
    private double cut;                      // pounds taken off by spotter, burnout or drop set, <= 0
    private double left,right,speed,restLeft,restRight;
    private boolean docked=true,startsHigh;
    private final Map<Integer,int[]> features=new HashMap<>();
    private int link=1;
    private boolean unsaid;                  // the link changed while the service hung: said when it answers again
    private final Hub hub;
    private long offset;                     // board clock = elapsedRealtime + offset
    private long silentFrom=-1;              // nobody talks to the board since

    // strokes, for the parts of the weight that depend on them
    private int ups,direction;
    private double high,low,lowSeen,highSeen,upSpeed;
    private int upCount;

    // hands
    private Motion motion;
    private long motionFrom;                 // elapsed time of motion ms 0
    private int row,cutRow;
    private JSONObject waiting;              // starts when weight comes on
    private String part="handle";
    private boolean exact;                   // a given motion keeps its own times
    private int moves;                       // makes an older timer useless

    // test switches
    private double ramp=17.5;
    private long rackDelay,echoDelay=5,letGo=3000;
    private boolean lets,old,jitter=true,screenDrops=true,goHome=true;
    private int period=Motion.DT,echoDrop,dropLeft,dropType,refuseLeft,screenTurn,linkTurn;
    private long quietUntil,repeatUntil,frozenUntil,refuseUntil;
    /** The real board sends 4131 every 60 s of its own time, asked or not. Shorter for tests, 0 = never. Stays over a reset. */
    private long tells=60000,told=-1;
    private JSONObject holds;
    private String lastSample;

    private long next=-1,thermalAt;
    private int samples;

    Board(Out out) {
        this.out=out;offset=7300000-now();
        hub=new Hub(new Hub.Out() {
            @Override public long now(){return Board.this.now();}
            @Override public void soon(long ms,int type,JSONObject body){Board.this.soon(ms,type,body);}
            @Override public void later(long ms,Runnable r){Board.this.out.later(ms,()->locked(r));}
            @Override public void note(String did,String part){Board.this.out.log(put(line("hub"),"did",did,"part",part));Board.this.out.save();}
        });
        dockNow();
    }
    private long now(){return out.now();}

    // ------------------------------------------------------------------ clock and readings

    /** Sends every reading that is due. After a longer hole (process stopped) the board just goes on from now. */
    synchronized void step() {
        long now=now();
        if(next<0 || now-next>2000){hole(next<0?0:now-next);next=now;}
        if(now-next>100)note("lag","ms",now-next);
        if(unsaid && now>=frozenUntil)announce();
        while(next<=now){one(next);next+=period;}
        thermal(now);
    }
    private void hole(long ms) {
        if(ms>0)note("hole","ms",ms);
        if(ms>=letGo && lets)rack(true,"board let go",0,null);
    }
    private void one(long now) {
        boolean silent=link!=1 || now<frozenUntil;
        if(!silent)silentFrom=-1;
        else if(silentFrom<0)silentFrom=now;
        else if(lets && !racked && now-silentFrom>=letGo)rack(true,"board let go",0,null);
        boolean send=hands(now);
        weights();
        long turn=tells>0?(now+offset)/tells:-1;
        if(turn!=told) {
            if(told>=0 && turn>=0 && !silent){out.log(put(line("tells"),"base",base,"on",!racked));send(4131,holds());}
            told=turn;
        }
        if(!send || silent || now<quietUntil)return;
        if(now>=repeatUntil || lastSample==null)lastSample=sample(now);
        out.event(lastSample);
        samples++;
    }
    /** Moves the cables. false: a given motion has no reading at this moment. */
    private boolean hands(long now) {
        if(motion==null)return true;
        long at=now-motionFrom;
        if(at<motion.rows.get(0).t){speed=0;return true;}
        while(row+1<motion.rows.size() && motion.rows.get(row+1).t<=at)row++;
        Motion.Row r=motion.rows.get(row);
        boolean over=at>r.t && row==motion.rows.size()-1;
        left=r.left;right=r.right;speed=over?0:r.speed;docked=r.docked;
        while(cutRow<motion.spotAt.length && (motion.stream?at>=motion.spotAt[cutRow]:ups>=motion.spotAt[cutRow] && direction>0)) {
            cut=motion.spotLb[cutRow++];note("cut","lb",cut);
        }
        if(motion.offAt>=0 && at>=motion.offAt){motion.offAt=-1;press("off",part,"motion");return true;}
        if(over && motion.offAt<0){boolean parked=r.docked;motion=null;note("hands","still",motorIn());if(parked)dockNow();}
        else if(motion.stream && at!=r.t)return false;
        strokes();
        return true;
    }
    private double motorIn(){return left+right;}
    private void dockNow() {
        docked=true;exact=false;speed=0;
        restLeft=old?0:Motion.round((random.nextInt(5)-2)*.01);restRight=old?0:Motion.round((random.nextInt(25)-2)*.01);
        left=restLeft;right=restRight;
    }
    private void strokes() {
        double p=motorIn();
        if(direction>=0 && p>high)high=p;
        if(direction<=0 && p<low)low=p;
        if(direction!=1 && p>low+3){direction=1;ups++;lowSeen=low;high=p;upSpeed=0;upCount=0;}
        else if(direction==1 && p<high-3){direction=-1;highSeen=high;low=p;}
        if(direction==1 && speed>0){upSpeed+=speed;upCount++;}
    }
    private void endReps(){ups=direction=0;high=low=motorIn();upSpeed=upCount=0;cut=0;}
    private int rep(){return startsHigh && direction==1?ups-1:ups;}

    private static final int SPRING=26;
    /** Pounds per inch in mode 26, as the board keeps it: thousandths. Its highest weight lies where the eccentric one lies otherwise. */
    private double spring;
    private boolean springs(){return mode==SPRING;}
    /** What 200 inches of cable can pull with this setting. */
    private double peak(){return springs()?Math.min(ecc,base+200*spring):base+ecc+rom;}

    private double eccNow,romNow,total;
    private void weights() {
        if(racked){eccNow=romNow=0;total=5;return;}
        boolean flat=motion!=null && motion.stream;
        eccNow=!flat && !springs() && direction==-1 && rep()>=2?ecc:0;
        romNow=0;
        if(!flat && !springs() && rom>0 && rep()>=3 && highSeen>lowSeen+1) {
            double x=Math.max(0,Math.min(1,(motorIn()-lowSeen)/(highSeen-lowSeen)));
            // 0 and 3 grow with the pull, 2 shrinks, 1 is a bell with its top in the middle, 4 is only there on the way back
            romNow=round1(rom*(romMode==2?1-x:romMode==1?(1-Math.cos(2*Math.PI*x))/2:romMode==4?direction==-1?1:0:x));
        }
        // A spring pulls with 5 lb where the cable is at rest and with more for every inch it is out.
        double sum=springs()?Math.min(ecc,base+spring*Math.max(0,motorIn())):base+eccNow+romNow+cut;
        if(flat || ramp<=0)ramping=false;
        if(ramping){level+=ramp*period/1000;if(level>=sum)ramping=false;}
        if(!ramping)level=sum;
        total=round1(level);
    }
    private static double round1(double v){return Math.rint(v*10)/10+0.0;}

    private String sample(long now) {
        long t=now+offset+(jitter && !old && !exact?random.nextInt(3)-1:0);
        double p=Motion.round(motorIn()),l=Motion.round(left),r=Motion.round(right),v=speed,tension;
        boolean still=motion==null;
        if(old)tension=racked || docked?0:total;
        else if(racked || docked)tension=3.8+random.nextInt(13)*.1;
        else tension=Math.max(3.8,total+speed*.03+(random.nextInt(9)-4)*.1);
        if(!old && racked && still && random.nextInt(3000)==0)v=4.51;
        double share=p==0?.5:l/p;
        StringBuilder s=new StringBuilder(1000);
        s.append("{\"body\":{\"base_weight_applied_lbs\":").append(d(base)).append(",\"control_mode\":").append(mode)
                .append(",\"ecc_weight_applied_lbs\":").append(d(eccNow)).append(",\"extremum\":0,\"is_cart_unlocked\":false,\"is_grounded\":").append(docked)
                .append(",\"is_racked\":").append(racked).append(",\"motor_linked\":true,\"motor_tension_lbs\":").append(d(tension))
                .append(",\"position_cable_left_in\":").append(d(l)).append(",\"position_cable_right_in\":").append(d(r))
                .append(",\"position_motor_in\":").append(d(p))
                .append(",\"rack_weight_applied_lbs\":").append(d(racked?5-base:0))
                .append(",\"ramp_weight_applied_lbs\":").append(d(racked?0:Math.min(0,total-base-eccNow-romNow-cut)))
                .append(",\"rep_alg_phase\":0,\"rep_count\":").append(Math.max(0,rep()-(direction==1?1:0)))
                .append(",\"rep_mean_concentric_speed_ips\":").append(d(upCount==0 || direction==1?0:upSpeed/upCount))
                .append(",\"rep_phase\":").append(racked || direction==0?3:v==0 && direction==1?4:v==0?3:direction==1?1:2)
                .append(",\"rep_range_of_motion_length_in\":").append(d(ups<2?0:highSeen-lowSeen)).append(",\"rep_range_of_motion_pct\":0.0")
                .append(",\"rom_weight_applied_lbs\":").append(d(romNow)).append(",\"rom_weight_mode\":").append(romMode)
                .append(",\"speed_cable_left_ips\":").append(d(v*share)).append(",\"speed_cable_right_ips\":").append(d(v*(1-share)))
                .append(",\"speed_motor_ips\":").append(d(v)).append(",\"spotted_weight_applied_lbs\":").append(d(racked?0:cut))
                .append(",\"spotter_mode\":").append(spotter).append(",\"total_weight_applied_lbs\":").append(d(total)).append("},\"msgtype\":4132,");
        return stamp(s,t);
    }
    private String stamp(StringBuilder s,long board) {
        return s.append(old?"\"timestampMcbMs\":":"\"timestamp-mcb\":").append(board)
                .append(old?",\"timestampServiceMs\":":",\"timestamp-service\":").append(System.currentTimeMillis()).append('}').toString();
    }
    /** Two decimals at most, always with a point, like the board's numbers. */
    private static String d(double v) {
        long n=Math.round(v*100);
        String s=(n<0?"-":"")+Math.abs(n)/100+"."+Math.abs(n)/10%10;
        return n%10==0?s:s+Math.abs(n)%10;
    }
    private void thermal(long now) {
        if(now<thermalAt)return;
        thermalAt=now+1000;
        if(link==1 && now>=frozenUntil && now>=quietUntil)out.event(stamp(new StringBuilder("{\"body\":{\"fan_per\":0,\"fan_speed_rpm\":0,\"location\":0,"
                +"\"temp_drv_c\":31.3,\"temp_inverter_c\":31.3,\"temp_mcu_c\":37.7,\"temp_motor_c\":26.6,\"temp_shunt_c\":22.8},\"msgtype\":4120,"),now+offset));
    }

    // ------------------------------------------------------------------ messages from the apps

    /** messageSend. true only means: the text could be read. */
    synchronized boolean command(String raw,int pid,String who) {
        long now=now();
        JSONObject line=line("in");
        try {
            put(line,"pid",pid,"who",who);
            if(now<refuseUntil || refuseLeft>0){if(refuseLeft>0)refuseLeft--;put(line,"did","refused","raw",brief(raw));return false;}
            JSONObject m;
            try{m=new JSONObject(raw);m.getInt("msgtype");}
            catch(Exception unreadable){put(line,"did","unreadable","raw",brief(raw));return false;}
            int type=m.optInt("msgtype");
            JSONObject b=m.optJSONObject("body");
            put(line,"type",type,"body",b);
            if(link!=1)put(line,"did","dropped: link "+link);
            else if(dropLeft>0 && (dropType==0 || dropType==type)){dropLeft--;put(line,"did","dropped: test");}
            else put(line,"did",b==null?"no effect: no body":apply(type,b,pid,who));
            return true;
        } finally{out.log(line);}
    }
    private static String brief(String raw){return raw==null?"null":raw.length()>300?raw.substring(0,300):raw;}

    private String apply(int type,JSONObject b,int pid,String who) {
        String missing=type==19?missing(b,PROFILE):type==20?missing(b,REPS):type==4136?missing(b,"location","rack_en"):type==18?missing(b,"location")
                :type==4138?missing(b,"feature_en","feature_type","feature_value","location"):type==4139?missing(b,"feature_type","location")
                :type==4134?missing(b,"component_type"):type==8194?missing(b,Hub.SEARCH):type==8197?missing(b,Hub.LINK):null;
        if(missing!=null)return "no effect: "+missing;
        if(type==19)return profile(b,pid,who);
        if(type==4136) {
            boolean to=b.optBoolean("rack_en");
            if(rackDelay<=0)return rack(to,"message",pid,who)?to?"rack":"engage":to?"already racked":"already on";
            out.later(rackDelay,()->locked(()->rack(to,"message",pid,who)));
            return (to?"rack":"engage")+" in "+rackDelay+" ms";
        }
        if(type==18){endReps();return "end set";}
        if(type==20){endReps();startsHigh=b.optInt("mov_start_at_min_or_max")==1;return "rep settings";}
        if(type==4134){devices(b.optInt("component_type"));return "device info";}
        if(type==8194)return hub.search(b);
        if(type==8197)return hub.action(b);
        if(type==4138 || type==4139) {
            int f=b.optInt("feature_type");
            if(type==4138)features.put(f,new int[]{b.optInt("feature_en")!=0?1:0,b.optInt("feature_value")});
            feature(f,15);
            return type==4138?"feature":"feature state";
        }
        return "unknown type";
    }
    private static String missing(JSONObject b,String... keys) {
        for(String k:keys) {
            Object v=b.opt(k);
            boolean flag="rack_en".equals(k) || "mov_alternating".equals(k) || "mov_dual_sided".equals(k) || k.startsWith("discover_");
            if("link_on_discovery".equals(k) && v instanceof Boolean)continue;      // a real one takes both
            if(flag?!(v instanceof Boolean):!(v instanceof Number))return k;
        }
        return null;
    }
    private String profile(JSONObject b,int pid,String who) {
        double was=base,to=b.optDouble("base_weight_lbs");
        int m=b.optInt("control_mode");
        if(to<(m==10?5:0) || to>100 || b.optDouble("ecc_weight_lbs")<0 || b.optDouble("rom_weight_lbs")<0
                || m==SPRING && (b.optDouble("pilates_spring_constant")<0 || b.optDouble("pilates_max_weight")<0))return "no effect: range";
        base=to;mode=m;ecc=Math.floor(b.optDouble(m==SPRING?"pilates_max_weight":"ecc_weight_lbs"));spring=m==SPRING?(int)((float)b.optDouble("pilates_spring_constant")*1000f)/1000f:0;rom=b.optDouble("rom_weight_lbs");       // the real library cuts the constant and answers in float
        romMode=b.optInt("rom_weight_mode");spotter=b.optInt("spotter_mode");
        cut=0;
        if(!racked && level<base)ramping=true;       // heavier: comes up like at the start. lighter: at once
        if(was!=base || !racked)out.log(put(line("base"),"from",was,"to",base,"peak",peak(),"on",!racked,"pid",pid,"who",who));
        out.save();
        JSONObject e=new JSONObject();
        put(e,"base_weight_lbs",base,"control_mode",mode,"ecc_weight_lbs",ecc,"frequency_hz",b.optDouble("frequency_hz"),
                "inward_speed_ips",b.optDouble("inward_speed_ips"),"location",b.optInt("location"),"max_weight_lbs",b.optDouble("max_weight_lbs"),
                "number_reps",b.optInt("number_reps"),"outward_speed_ips",b.optDouble("outward_speed_ips"),"rom_weight_lbs",rom,
                "rom_weight_mode",romMode,"spotter_mode",spotter);
        if(spotter==4)put(e,"dropset_reduction_percent",b.optDouble("dropset_reduction_percent"),"dropset_speed_threshold",b.optDouble("dropset_speed_threshold"));
        if(mode==24)put(e,"flywheel_drag",b.optInt("flywheel_drag"),"flywheel_mass",b.optInt("flywheel_mass"),"flywheel_type",b.optInt("flywheel_type"));
        if(springs())put(e,"pilates_max_weight",ecc,"pilates_spring_constant",spring);
        holds=e;
        if(echoDrop>0){echoDrop--;return "profile, echo lost";}
        soon(echoDelay,4131,e);
        return racked?"profile":"profile with weight on";
    }
    private JSONObject holds() {
        if(holds!=null && holds.optDouble("base_weight_lbs")==base && holds.optInt("control_mode")==mode && holds.optInt("spotter_mode")==spotter
                && holds.optDouble("ecc_weight_lbs")==ecc && holds.optDouble("rom_weight_lbs")==rom && holds.optInt("rom_weight_mode")==romMode
                && (!springs() || holds.optDouble("pilates_spring_constant")==spring))return holds;
        JSONObject e=springs()?put(new JSONObject(),"pilates_max_weight",ecc,"pilates_spring_constant",spring):new JSONObject();
        return put(e,"base_weight_lbs",base,"control_mode",mode,"ecc_weight_lbs",ecc,"frequency_hz",2,"inward_speed_ips",0,"location",2,
                "max_weight_lbs",0,"number_reps",0,"outward_speed_ips",0,"rom_weight_lbs",rom,"rom_weight_mode",romMode,"spotter_mode",spotter);
    }
    /** true: something changed. */
    private boolean rack(boolean to,String why,int pid,String who) {
        if(racked==to)return false;
        racked=to;
        out.log(put(line("racked"),"racked",to,"why",why,"pid",pid,"who",who,"base",base,"spring",spring,"peak",peak(),"in",Motion.round(motorIn())));
        moves++;
        if(to) {
            motion=null;speed=0;cut=0;
            if(!docked && goHome)hold(500,()->go(Motion.move(motorIn(),0,1,left<.3?1:right<.3?0:2),next));
        } else {
            level=5;ramping=true;
            if(waiting!=null)hold(waiting.optLong("delay",300),this::startWaiting);
        }
        weights();
        out.save();
        return true;
    }
    /** For timers: under the lock, and gone when the hands were told something else. */
    private void hold(long ms,Runnable r){int mine=moves;out.later(ms,()->locked(()->{if(mine==moves)r.run();}));}
    private synchronized void locked(Runnable r){r.run();}
    private void soon(long ms,int type,JSONObject body){out.later(ms,()->locked(()->send(type,body)));}

    // ------------------------------------------------------------------ events to the apps

    private void send(int type,JSONObject body) {
        long now=now();
        if((link!=1 && type!=4135) || now<frozenUntil)return;
        StringBuilder s=new StringBuilder("{\"body\":").append(body).append(",\"msgtype\":").append(type);
        out.event(type==4135?s.append('}').toString():stamp(s.append(','),now+offset));
        out.log(put(line("out"),"type",type,"body",body));
    }
    private void feature(int type,long ms) {
        int[] f=features.containsKey(type)?features.get(type):new int[]{0,type==6?65535:0};
        soon(ms,4140,put(new JSONObject(),"feature_status",f[0],"feature_type",type,"feature_value",f[1],"location",2));
    }
    /** Part numbers and versions as a trainer names them; the serial numbers are made up. */
    private void devices(int component) {
        int n=0;
        if(component==9 || component==1)soon(10+2*n++,4130,Hub.info(1,"500-0102","5.2.18.0","001","00000001"));
        if(component==9 || component==2)soon(10+2*n++,4130,Hub.info(2,"500-1200","2.18.0.0","001","00000002"));
        hub.devices(component,n);
    }
    /** A new client: the service asks for device info by itself. */
    synchronized void registered(){if(link==1)devices(9);}

    private void link(int to,String why) {
        if(link==to)return;
        link=to;
        out.log(put(line("link"),"status",to,"why",why));
        if(now()<frozenUntil)unsaid=true;else announce();
    }
    private void announce() {
        unsaid=false;
        out.status(link);
        send(4135,put(new JSONObject(),"connection_status",link,"error_message","","error_name","","error_number",0,"is_fatal",link==4,
                "is_restart_recoverable",false,"is_rma_needed",false));
    }
    synchronized int link(){return link;}
    synchronized boolean frozen(){return now()<frozenUntil;}
    /** The trainer's link goes down half a second after the screen and comes back after it. */
    synchronized void screen(boolean on) {
        out.log(put(line("screen"),"on",on));
        if(!screenDrops)return;
        int mine=++screenTurn;
        out.later(on?700:500,()->locked(()->{if(mine==screenTurn)link(on?1:0,"screen");}));
    }

    // ------------------------------------------------------------------ hands and buttons

    private String press(String to,String which,String by){return press(to,which,1,by);}
    private String press(String to,String which,int n,String by) {
        boolean on="toggle".equals(to)?racked:"on".equals(to);
        if(!on && !"off".equals(to) && !"toggle".equals(to))throw new IllegalArgumentException("button on|off|toggle");
        if(on!=racked)return on?"already on":"already off";
        Hub.Part p=hub.part(which,n);
        String did=hub.press(p);
        out.log(put(line("button"),"part",which,"to",on?"on":"off","by",by,"n",n>1?n:null,"but","pressed".equals(did)?null:did));
        if(!"pressed".equals(did))return did;           // the board does not hear it as a button
        if(p.component>4)rack(!on,"button",0,null);      // the board acts first, the news follows
        for(int e=1;e<=3;e+=2) {
            JSONObject b=put(new JSONObject(),"accessory_id",p.serial,"button_event",e,"button_id",0,"button_state",e==1?1:0,
                    "evt_detected_time_ms",0,"evt_published_time_ms",0,"handedness",p.component==6?0:1,"hw_rev",p.hw,"part_num",p.number);
            soon(e==1?8:128,8195,b);
        }
        return p.component<5?"pressed":on?"on":"off";
    }
    private void go(Motion m,long from) {
        motion=m;motionFrom=from;row=cutRow=0;exact=m.stream;
    }
    private void startWaiting() {
        JSONObject o=waiting;waiting=null;
        try{go(o.has("rows")?Motion.stream(o):Motion.reps(o,docked?0:motorIn()),next);}
        catch(Exception bad){note("hands","refused",String.valueOf(bad.getMessage()));}
    }

    // ------------------------------------------------------------------ test commands: "name key=value ..."

    synchronized JSONObject test(String text) {
        JSONObject r=new JSONObject();
        String name=text.trim().split("\\s+")[0];
        try {
            JSONObject o=new JSONObject();
            String[] words=text.trim().split("\\s+");
            for(int i=1;i<words.length;i++){int at=words[i].indexOf('=');if(at<0)o.put("do",words[i]);else o.put(words[i].substring(0,at),words[i].substring(at+1));}
            Object did=test(name,o);
            if(did instanceof JSONObject)r=(JSONObject)did;
            put(r,"ok",true);
            if(did instanceof String)put(r,"did",did);
        } catch(Exception bad){put(r,"ok",false,"error",String.valueOf(bad.getMessage()));}
        if(!"state".equals(name))out.log(put(line("test"),"cmd",text.trim(),"ok",r.opt("ok"),"did",r.opt("did"),"error",r.opt("error")));
        return r;
    }
    /** A given motion, already parsed. */
    synchronized JSONObject stream(JSONObject o) {
        JSONObject r=new JSONObject();
        try{Motion.stream(o);r.put("did",begin(o));r.put("ok",true);}
        catch(Exception bad){put(r,"ok",false,"error",String.valueOf(bad.getMessage()));}
        out.log(put(line("test"),"cmd","stream "+o.optString("name"),"ok",r.opt("ok"),"error",r.opt("error")));
        return r;
    }
    /** With weight on: at once. Else when it comes on. "loose": move without weight. */
    private String begin(JSONObject o) {
        if(motion!=null && !racked)throw new IllegalArgumentException("hands are busy");
        moves++;waiting=o;part=o.optString("part","handle");
        if("button".equals(o.optString("on"))){press("on",part,"test");return "button, then moving";}
        if(!racked || o.optInt("loose")==1){hold(o.optLong("delay",300),this::startWaiting);return "moving";}
        return "waiting for weight";
    }
    private static long ms(JSONObject o,long d){return (long)Motion.num(o,"ms",d,0,3600000);}
    private static int count(JSONObject o){return (int)Motion.num(o,"n",1,0,100000);}

    private Object test(String name,JSONObject o) throws JSONException {
        long now=now();
        switch(name) {
            case "state":return state();
            case "mark":return o.optString("do",o.optString("text"));
            case "reset":return reset(o);
            case "button":return press(o.optString("do","toggle"),o.optString("part","handle"),o.optInt("n",1),"test");
            case "reps":Motion.reps(o,docked?0:motorIn());return begin(o);
            case "move":moves++;waiting=null;go(Motion.move(docked?0:motorIn(),Motion.num(o,"to",30,0,250),Motion.num(o,"s",1,.02,60),
                    "left".equals(o.optString("side"))?0:"right".equals(o.optString("side"))?1:2),next);return "moving";
            case "stop":moves++;waiting=null;motion=null;speed=0;return "still";
            case "dock":moves++;waiting=null;if(docked)return "docked";
                go(Motion.move(motorIn(),0,Motion.num(o,"s",1,.02,60),left<.3?1:right<.3?0:2),next);return "docking";
            case "cut":cut=-Motion.num(o,"lb",0,0,100);return "cut";
            case "drop":dropLeft=count(o);dropType=o.optInt("type");return "drop";
            case "echodrop":echoDrop=count(o);return "echo drop";
            case "refuse":refuseUntil=now+ms(o,0);refuseLeft=o.has("n")?count(o):0;return "refuse";
            case "link":{int mine=++linkTurn;int to=o.optInt("status",0);long t=ms(o,0);link(to,"test");
                if(t>0)out.later(t,()->locked(()->{if(mine==linkTurn)link(1,"test");}));return "link "+to;}
            case "gap":quietUntil=now+ms(o,3600000);return "readings stop";
            case "repeat":repeatUntil=now+ms(o,3600000);return "readings repeat";
            case "freeze":frozenUntil=now+ms(o,5000);return "frozen";
            case "clear":quietUntil=repeatUntil=frozenUntil=refuseUntil=0;refuseLeft=dropLeft=echoDrop=0;rackDelay=0;echoDelay=5;linkTurn++;link(1,"test");return "no faults";
            case "foreign":return foreign(o);
            case "error":soon(0,4137,put(new JSONObject(),"component",1,"error_number",o.optInt("n",9),"is_fatal",o.optInt("fatal")==1,"location",o.optInt("location",2)));
                if(o.optInt("rack")==1)rack(true,"board error",0,null);
                if(o.optInt("fatal")==1)link(4,"fatal");return "error";
            case "tilt":if(!features.containsKey(1) || features.get(1)[0]!=1)return "tilt protection is off";
                rack(true,"tilt",0,null);soon(0,4140,put(new JSONObject(),"feature_status",2,"feature_type",1,"feature_value",0,"location",2));return "tilt";
            case "arms":return arms(o);
            case "battery":hub.level(hub.part(o.optString("part","handle"),o.optInt("n",1)),o);out.save();return "battery";
            case "accessory":hub.say(hub.part(o.optString("part","handle"),o.optInt("n",1)),o.optInt("event",1));out.save();return "accessory";
            case "set":return set(o);
            default:
                String did=hub.test(name,o);
                if(did==null)throw new IllegalArgumentException("unknown command "+name);
                out.save();
                return did;
        }
    }
    /** Another app loads a setting (or, with echo=only, just its echo is seen). spring=.4: a spring; rom=15 curve=1: Smart Flex. */
    private String foreign(JSONObject o) throws JSONException {
        JSONObject b=new JSONObject();
        for(String k:PROFILE)b.put(k,0);
        put(b,"control_mode",10,"location",2,"base_weight_lbs",Motion.num(o,"base",5,5,100),"spotter_mode",o.optInt("spotter"),"frequency_hz",2.0,
                "rom_weight_lbs",Motion.num(o,"rom",0,0,100),"rom_weight_mode",o.optInt("curve"));
        if(o.has("spring"))put(b,"control_mode",SPRING,"base_weight_lbs",5,"pilates_max_weight",75,"pilates_spring_constant",Motion.num(o,"spring",0,0,2));
        if("only".equals(o.optString("echo"))) {
            for(String k:new String[]{"dropset_reduction_percent","dropset_speed_threshold"})b.remove(k);
            if(o.has("spring"))put(b,"ecc_weight_lbs",75);else {b.remove("pilates_max_weight");b.remove("pilates_spring_constant");}
            soon(0,4131,b);return "echo";
        }
        return profile(b,-1,"other app");
    }
    /** lock=0|1, side=left|right|both, turn=0..5|255 (rotation), out=0|1|2|255 (telescope), height=0..n and column=0..n for 4128 and 4129. */
    private String arms(JSONObject o) {
        String side=o.optString("side","both");
        boolean unlocked=o.optInt("lock",1)==0;
        for(int s=0;s<2;s++)if("both".equals(side) || (s==0)=="left".equals(side)) {
            soon(0,4133,put(new JSONObject(),"is_unlocked",unlocked,"position",o.optInt("turn",1),"side",s));
            soon(0,4113,put(new JSONObject(),"is_rotation_and_telescope_locked",!unlocked,"is_rotation_locked",!unlocked,"location",s,
                    "rotation_position",o.optInt("turn",1),"telescope_position",o.optInt("out",1)));
        }
        if(o.has("height"))soon(0,4128,put(new JSONObject(),"left_cart_position",o.optInt("height"),"right_cart_position",o.optInt("height")));
        if(o.has("column"))soon(0,4129,put(new JSONObject(),"left_position",o.optInt("column"),"left_unlocked",unlocked,
                "right_position",o.optInt("column"),"right_unlocked",unlocked));
        return "arms "+(unlocked?"unlocked":"locked");
    }
    private String set(JSONObject o) {
        Iterator<String> keys=o.keys();
        while(keys.hasNext()) {
            String k=keys.next(),v=o.optString(k);
            switch(k) {
                case "rackdelay":rackDelay=Long.parseLong(v);break;
                case "echo":echoDelay=Long.parseLong(v);break;
                case "tells":tells=Math.max(0,Long.parseLong(v));told=-1;break;
                case "ramp":ramp=Double.parseDouble(v);break;
                case "contact":if(!"keep".equals(v) && !"letgo".equals(v))throw new IllegalArgumentException(k);lets="letgo".equals(v);break;
                case "letgo":letGo=Long.parseLong(v);break;
                case "jitter":jitter="1".equals(v);break;
                case "screen":screenDrops="1".equals(v);break;
                case "home":goHome="1".equals(v);break;
                case "search":hub.lasts=Long.parseLong(v);break;
                case "most":hub.most=Integer.parseInt(v);break;
                case "old":old="1".equals(v);period=old?100:Motion.DT;if(docked)dockNow();break;
                default:throw new IllegalArgumentException(k);
            }
        }
        out.save();
        return "set";
    }
    /** Fresh board: weight off, base lb loaded, handles docked, no faults, standard behaviour. */
    private String reset(JSONObject o) {
        rack(true,"reset",0,null);
        moves++;linkTurn++;screenTurn++;motion=null;waiting=null;dockNow();endReps();features.clear();
        base=Motion.num(o,"base",5,5,100);ecc=rom=spring=0;mode=10;romMode=spotter=0;startsHigh=false;
        quietUntil=repeatUntil=frozenUntil=refuseUntil=rackDelay=0;refuseLeft=dropLeft=echoDrop=0;echoDelay=5;letGo=3000;ramp=17.5;
        lets=old=false;jitter=screenDrops=goHome=true;period=Motion.DT;
        hub.reset();
        link(1,"reset");weights();out.save();
        return "reset";
    }
    private JSONObject state() {
        long now=now();
        return put(new JSONObject(),"racked",racked,"base",base,"ecc",ecc,"rom",rom,"romMode",romMode,"spotter",spotter,"mode",mode,"spring",spring,"total",total,
                "motor",Motion.round(motorIn()),"left",Motion.round(left),"right",Motion.round(right),"docked",docked,"moving",motion!=null,
                "leftMs",motion==null?0:Math.max(0,motion.length()-(now-motionFrom)),"waiting",waiting!=null,"strokes",ups,"link",link,
                "tilt",features.containsKey(1)?features.get(1)[0]:0,"samples",samples,"up",now,"board",now+offset,"parts",hub.state());
    }

    // ------------------------------------------------------------------ outlives the service process

    synchronized JSONObject save(long wall) {
        long now=now();
        return put(new JSONObject(),"racked",racked,"base",base,"ecc",ecc,"rom",rom,"romMode",romMode,"spotter",spotter,"mode",mode,"spring",spring,"offset",offset,"up",now,"wall",wall,
                "tilt",features.containsKey(1)?features.get(1)[0]:0,"startsHigh",startsHigh,"lets",lets,"letGo",letGo,"old",old,"jitter",jitter,
                "screen",screenDrops,"home",goHome,"ramp",ramp,"rackDelay",rackDelay,"echoDelay",echoDelay,"tells",tells,"parts",hub.save());
    }
    /** The board keeps its setting and its weight while the service or the tablet restarts. The hands let the handles go back. */
    synchronized void restore(JSONObject s,long wall) {
        long now=now();
        base=s.optDouble("base",5);ecc=s.optDouble("ecc");rom=s.optDouble("rom");romMode=s.optInt("romMode");spotter=s.optInt("spotter");mode=s.optInt("mode",10);spring=s.optDouble("spring",0);
        startsHigh=s.optBoolean("startsHigh");features.put(1,new int[]{s.optInt("tilt"),0});
        lets=s.optBoolean("lets");letGo=s.optLong("letGo",3000);old=s.optBoolean("old");jitter=s.optBoolean("jitter",true);screenDrops=s.optBoolean("screen",true);
        goHome=s.optBoolean("home",true);ramp=s.optDouble("ramp",17.5);rackDelay=s.optLong("rackDelay");echoDelay=s.optLong("echoDelay",5);tells=s.optLong("tells",60000);
        period=old?100:Motion.DT;
        hub.restore(s.optJSONArray("parts"));
        long away=wall-s.optLong("wall"),bootThen=s.optLong("wall")-s.optLong("up"),bootNow=wall-now;
        boolean rebooted=Math.abs(bootNow-bootThen)>5000;
        // the board's clock never goes back
        offset=rebooted?s.optLong("offset")+s.optLong("up")+Math.max(1000,Math.min(away,3600000))-now:s.optLong("offset");
        racked=s.optBoolean("racked",true);ramping=false;level=base;
        dockNow();weights();
        out.log(put(line("restored"),"racked",racked,"base",base,"rebooted",rebooted,"awayMs",away));
        if(!racked && lets && away>=letGo)rack(true,"board let go",0,null);
    }

    // ------------------------------------------------------------------ log

    private JSONObject line(String what){long now=now();return put(new JSONObject(),"ev",what,"up",now,"board",now+offset);}
    private void note(String what,String k,Object v){out.log(put(line(what),k,v));}
    static JSONObject put(JSONObject o,Object... pairs) {
        try{for(int i=0;i<pairs.length;i+=2)if(pairs[i+1]!=null)o.put((String)pairs[i],pairs[i+1]);}
        catch(JSONException bad){throw new IllegalArgumentException(bad);}
        return o;
    }
}
