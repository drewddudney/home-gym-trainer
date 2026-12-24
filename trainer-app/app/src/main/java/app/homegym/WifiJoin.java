package app.homegym;

import java.util.ArrayList;
import java.util.List;

/** Changes the network, and never leaves the trainer without one: what does not work within half a minute is given up, and
 *  the trainer goes back to the network it came from. The trainer cannot be reached or repaired without Wi-Fi.
 *  Knows no Android, so the rules are tested alone. One thread. */
final class WifiJoin {
    enum Step {IDLE,JOINING,CHECKING,ASKING,RETURNING}
    /** Where to go back to, kept over a crash: "id name", "" = nothing is being tried. */
    interface Mark {String read();void write(String text);}
    static final int TRY_MS=30000,CHECK_MS=8000,ANSWER_MS=15000,BACK_MS=30000;
    private static final int AGAIN_MS=15000,STUCK_MS=10000;
    static final String STOPPED="Stopped.";
    private final WifiPort port;
    private final Mark mark;
    Step step=Step.IDLE;
    String target="",old="";
    /** How the last try ended, one or two sentences. good: it worked. */
    String news="";
    boolean good;
    private List<Integer> others=new ArrayList<>();        // what Android was allowed to join before
    private String reason="";
    private int id=-1,oldId=-1,refused;
    private boolean made,typed,shook;                      // made: a new entry. typed: its password was just typed
    private long began,until,joinedAt,againAt;

    WifiJoin(WifiPort port,Mark mark){this.port=port;this.mark=mark;}

    /** saved: the id of a network Android knows, with its own password; -1 or a password given: a new one. */
    void start(String name,int lock,String password,boolean hidden,int saved,long now) {
        if(step!=Step.IDLE)return;
        WifiPort.Now n=port.now();
        if(!n.on){end("Wi-Fi is off.",false);return;}
        oldId=n.joined()?n.id:-1;
        old=n.joined()?n.name:"";
        typed=password!=null;
        // Another password would take the place of the one that works, and a wrong one would leave nothing to go back to.
        if(typed && n.joined() && name.equals(old)){end("The trainer is on “"+name+"” already.",true);return;}
        others.clear();
        List<Integer> before=new ArrayList<>();
        for(WifiPort.Saved s:port.saved()){before.add(s.id);if(s.on)others.add(s.id);}
        id=typed?port.add(name,lock,password,hidden):saved;
        made=typed && id>=0 && !before.contains(id);
        if(id<0) {
            end(saved>=0?"“"+name+"” was saved by another app, and only that app can change its password.":"Android did not take this network.",false);
            return;
        }
        if(oldId>=0)mark.write(oldId+" "+old);             // before the first change
        target=name;news="";
        refused=port.refusals();shook=false;joinedAt=-1;
        began=now;until=now+TRY_MS;
        step=Step.JOINING;
        port.prefer(id);
        if(!port.only(id))giveUp("Android did not take this network.",now);
    }
    /** Only one that this app has added, and only while the trainer is on another one: it must never be left without. */
    void forget(int which,String name) {
        if(step!=Step.IDLE)return;
        WifiPort.Now n=port.now();
        boolean ours=false;
        for(WifiPort.Saved s:port.saved())if(s.id==which)ours=s.ours && s.name.equals(name);     // the numbers may have changed
        good=false;
        if(!n.joined() || n.id==which || n.name.equals(name))news="“"+name+"” stays until the trainer is on another network.";
        else if(!ours || !port.forget(which))news="Android did not forget “"+name+"”.";
        else {port.save();news="“"+name+"” is forgotten.";good=true;}
    }
    /** Twice a second while something is being tried. works: internet or the home server is there. */
    void tick(boolean works,long now) {
        if(step==Step.IDLE)return;
        WifiPort.Now n=port.now();
        if(!n.on){end("Wi-Fi was turned off.",false);return;}     // Android allows all networks again when it comes back
        if(step==Step.RETURNING){returning(n,now);return;}
        if(n.joined() && n.id==id) {
            if(joinedAt<0)joinedAt=now;
            if(works && now-joinedAt>=1000 || oldId<0){stay();return;}      // at first it may still be the old network's answer
            step=now-joinedAt<CHECK_MS?Step.CHECKING:Step.ASKING;
            if(left(now)==0)giveUp("“"+target+"” has no internet, and your home server does not answer there.",now);
            return;
        }
        joinedAt=-1;
        step=Step.JOINING;
        shook|=n.shaking;
        if(port.refusals()>refused)giveUp(password(),now);
        else if(now>=until)giveUp(n.id==id?"“"+target+"” gave the trainer no address.":shook?password()
                :"“"+target+"” did not answer. It may be too far away.",now);
        // Android may have gone back by itself. Right after the change it still shows the old network.
        else if(oldId>=0 && n.joined() && n.name.equals(old) && now-began>STUCK_MS)giveUp("“"+target+"” did not answer.",now);
    }
    private String password() {
        return typed?"“"+target+"” did not accept the password.":"The password saved for “"+target+"” does not work any more.";
    }
    /** Seconds until it goes back by itself. */
    int left(long now) {
        long end=joinedAt<0?until:Math.max(until,joinedAt+CHECK_MS+ANSWER_MS);      // somebody must have time to answer
        return (int)Math.max(0,(end-now+999)/1000);
    }
    /** It works, or somebody said it is fine without internet. */
    void stay() {
        if(step==Step.IDLE || step==Step.RETURNING || joinedAt<0)return;
        for(int o:others)port.allow(o);
        port.save();
        end("Connected to “"+target+"”.",true);
    }
    /** Somebody pressed "go back". */
    void back(long now){if(step!=Step.IDLE && step!=Step.RETURNING)giveUp(STOPPED,now);}

    private void giveUp(String why,long now) {
        reason=why;
        if(typed)others.remove((Integer)id);               // Android must not choose it by itself
        if(made)port.forget(id);                           // a wrong password is not kept
        port.prefer(oldId);
        if(oldId<0) {
            for(int o:others)port.allow(o);
            port.again();port.save();
            end(why,false);
            return;
        }
        step=Step.RETURNING;
        until=now+BACK_MS;
        select(now);
        port.save();
    }
    private void select(long now) {
        port.only(oldId);
        for(int o:others)if(o!=oldId)port.allow(o);
        againAt=now+AGAIN_MS;
    }
    private void returning(WifiPort.Now n,long now) {
        if(n.joined() && n.name.equals(old))end(reason+" Back on “"+old+"”.",false);
        else if(now>=until)end(reason+" “"+old+"” does not answer now either. The trainer keeps trying.",false);
        else if(now>=againAt)select(now);
    }
    private void end(String text,boolean well) {
        news=text;good=well;
        step=Step.IDLE;
        mark.write("");
    }
    /** At the start of the app: a try that was cut short by a crash is undone. On the new network already, it is looked at as
     *  before: nobody has seen yet whether the home server answers there. */
    void recover(long now) {
        String[] m=mark.read().split(" ",2);
        if(step!=Step.IDLE || m.length<2)return;
        WifiPort.Now n=port.now();
        others.clear();
        oldId=-1;
        for(WifiPort.Saved s:port.saved()){others.add(s.id);if(s.name.equals(m[1]))oldId=s.id;}   // the numbers may have changed
        old=m[1];
        reason="The app stopped while it changed the Wi-Fi.";
        made=typed=false;
        if(n.on && n.joined() && oldId>=0 && !n.name.equals(old)) {
            id=n.id;target=n.name;news="";
            others.remove((Integer)id);
            refused=port.refusals();shook=false;joinedAt=-1;
            began=now;until=now+TRY_MS;
            step=Step.JOINING;
        } else if(!n.on || n.joined() || oldId<0) {
            for(int o:others)port.allow(o);
            port.prefer(n.on && n.joined()?n.id:oldId);
            port.save();
            end("",false);
        } else giveUp(reason,now);
    }
}
