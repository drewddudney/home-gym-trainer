package app.homegym;

import java.util.List;

/** Searches, pairs, connects and lets go, one thing at a time, and each only for seconds. The radio is shared with the two
 *  watches, and they come first: no search while a workout is open, a search ends when a watch drops out, and nothing is
 *  tried without a tap but one call to the last headphones when the screen wakes and no watch is linked.
 *  Knows no Android, so the rules are tested alone. One thread. */
final class HeadsetJoin {
    enum Step {IDLE,SEARCHING,PAIRING,CONNECTING,LEAVING}
    /** The headphones to go back to, "" = none, or somebody has let them go by hand. Kept over a restart. */
    interface Mark {String read();void write(String address);}
    /** What else is going on. watches: linked, or away for a moment and expected back. linked: right now. workout: open, also a paused one. */
    static final class Around {
        static final Around NOTHING=new Around(0,0,false);
        final int watches,linked;final boolean workout;
        Around(int watches,int linked,boolean workout){this.watches=watches;this.linked=linked;this.workout=workout;}
    }
    static final int SEARCH_MS=8000,PAIR_MS=30000,CONNECT_MS=20000,LEAVE_MS=8000,READY_MS=4000,WOKE_MS=60000;
    private static final int AGAIN_MS=1500,SILENT_MS=7000;
    private final HeadsetPort port;
    private final Mark mark;
    Step step=Step.IDLE;
    String target="",address="";
    /** How the last thing ended, one or two sentences. good: it worked. */
    String news="";
    boolean good;
    private boolean byItself,called,seen,on;               // seen: Android has begun with what it was asked. on: so was the radio
    private int tries,linked;
    private long began,until,calledAt,wokeAt=-WOKE_MS;

    HeadsetJoin(HeadsetPort port,Mark mark){this.port=port;this.mark=mark;}

    /** Opening the page must not start an inquiry on top of live audio or a phone/watch link.
     *  The explicit search button keeps its own workout and radio checks. */
    void opened(Around now,int phones,long at) {
        if(step!=Step.IDLE)return;
        news="";
        if(now.watches==0 && phones==0 && !now.workout && port.radio()==HeadsetPort.Radio.ON
                && !port.musicActive() && HeadsetList.linked(port.devices())==null)search(now,at);
    }

    void search(Around now,long at) {
        if(step!=Step.IDLE)return;
        news="";
        if(port.radio()!=HeadsetPort.Radio.ON){end("Bluetooth is off.",false);return;}
        if(now.workout){end("New headphones can be added when no workout is open.",false);return;}
        if(!port.search()){end("Android did not start the search. Try again in a moment.",false);return;}
        begin(Step.SEARCHING,"","",now,at,SEARCH_MS);
    }
    /** Pairs first when it is new. */
    void connect(String who,Around now,long at){connect(who,false,now,at);}
    private void connect(String who,boolean alone,Around now,long at) {
        if(step==Step.SEARCHING)quiet();
        if(step!=Step.IDLE)return;
        HeadsetPort.Device d=HeadsetList.find(port.devices(),who);
        news="";
        if(d==null || port.radio()!=HeadsetPort.Radio.ON)return;
        byItself=alone;tries=0;
        if(d.bond==HeadsetPort.Bond.PAIRED){call(d,now,at);return;}
        if(now.workout){end("New headphones can be added when no workout is open.",false);return;}
        begin(Step.PAIRING,who,HeadsetList.name(d),now,at,PAIR_MS);
        if(!port.pair(who))end("Android did not start pairing with “"+target+"”. Try again in a moment.",false);
    }
    private void call(HeadsetPort.Device d,Around now,long at) {
        called=false;
        begin(Step.CONNECTING,d.address,HeadsetList.name(d),now,at,byItself?SILENT_MS+READY_MS:CONNECT_MS);
        connecting(d,now,at);
    }
    private void begin(Step s,String who,String name,Around now,long at,int most) {
        step=s;address=who;target=name;seen=false;linked=now.linked;
        began=at;until=at+most;
    }

    /** Let go by hand: it is not called again by itself. */
    void disconnect(String who,long at) {
        if(step==Step.SEARCHING)quiet();
        HeadsetPort.Device d=HeadsetList.find(port.devices(),who);
        if(step!=Step.IDLE || d==null)return;
        mark.write("");
        news="";
        switch(port.disconnect(who)) {
            case MISSING:end("This Android cannot let go of headphones from here. Switch “"+HeadsetList.name(d)+"” off.",false);return;
            case REFUSED:end("Android did not let go of “"+HeadsetList.name(d)+"”. Switch it off, or try again.",false);return;
            default:begin(Step.LEAVING,who,HeadsetList.name(d),Around.NOTHING,at,LEAVE_MS);
        }
    }
    void forget(String who) {
        if(step==Step.SEARCHING)quiet();
        HeadsetPort.Device d=HeadsetList.find(port.devices(),who);
        if(step!=Step.IDLE || d==null)return;
        if(mark.read().equals(who))mark.write("");
        if(d.link!=HeadsetPort.Link.AWAY)port.disconnect(who);
        HeadsetPort.Answer a=port.forget(who);
        end(a==HeadsetPort.Answer.OK?"“"+HeadsetList.name(d)+"” is forgotten. To use it again, pair it again."
                :"Android did not forget “"+HeadsetList.name(d)+"”.",a==HeadsetPort.Answer.OK);
    }
    /** The screen has come on. Most headphones call by themselves when they are switched on; this is for those that were on already. */
    void woke(Around now,long at) {
        String last=mark.read();
        if(step!=Step.IDLE || last.isEmpty() || now.watches>0 || now.workout || at-wokeAt<WOKE_MS || port.radio()!=HeadsetPort.Radio.ON)return;
        List<HeadsetPort.Device> all=port.devices();
        HeadsetPort.Device d=HeadsetList.find(all,last);
        if(d==null || d.bond!=HeadsetPort.Bond.PAIRED || d.link!=HeadsetPort.Link.AWAY || HeadsetList.linked(all)!=null)return;
        wokeAt=at;
        connect(last,true,now,at);
    }
    /** The page has closed, or somebody pressed "Stop". What is under way ends here; what is connected stays. */
    void stop() {
        switch(step) {
            case SEARCHING:quiet();break;
            case PAIRING:port.unpair(address);end("Stopped.",false);break;
            case CONNECTING:if(called)port.disconnect(address);end("Stopped.",false);break;
            default:
        }
    }
    /** The page has closed: a call that nobody asked for may go on, it ends by itself in seconds. */
    void closed(){if(!byItself || step!=Step.CONNECTING)stop();news="";}
    private void quiet(){port.still();end("",false);}

    /** Twice a second while something is going on, and whenever Android has news. */
    void tick(Around now,long at) {
        if(port.radio()!=HeadsetPort.Radio.ON) {               // the page says so itself, and older news would only confuse
            if(step!=Step.IDLE || on)end("",false);
            on=false;
            return;
        }
        on=true;
        List<HeadsetPort.Device> all=port.devices();
        if(step==Step.IDLE) {
            HeadsetPort.Device on=HeadsetList.linked(all);
            if(on!=null && !on.address.equals(mark.read()))mark.write(on.address);      // it came by itself
            return;
        }
        HeadsetPort.Device d=HeadsetList.find(all,address);
        if(step!=Step.SEARCHING && d==null){end("“"+target+"” is gone.",false);return;}
        if(step==Step.SEARCHING)searching(all,now,at);
        else if(step!=Step.LEAVING && now.linked<linked) {
            stop();
            news="A watch dropped out, so “"+target+"” was not called any longer. The watch links again by itself.";
        } else if(step==Step.PAIRING)pairing(d,now,at);
        else if(step==Step.CONNECTING) {
            if(byItself && (now.watches>0 || now.workout)){stop();news="";return;}
            connecting(d,now,at);
        } else if(d.link==HeadsetPort.Link.AWAY)end("“"+target+"” is disconnected. The sound comes from the trainer again.",true);
        else if(at>=until)end("“"+target+"” does not let go. Switch it off.",false);
        linked=now.linked;
    }
    private void searching(List<HeadsetPort.Device> all,Around now,long at) {
        if(now.linked<linked) {
            port.still();
            end("A watch dropped out, so the search was stopped. The watch links again by itself.",false);
        } else if(now.workout)quiet();
        else if(at>=until || !port.searching() && at-began>1000) {
            port.still();
            boolean fresh=false;
            for(HeadsetPort.Device d:all)fresh|=d.bond==HeadsetPort.Bond.NEW;
            end(fresh?"":"Nothing new was found. Put the headphones in pairing mode, hold them near the trainer, and search again.",false);
        }
    }
    private void pairing(HeadsetPort.Device d,Around now,long at) {
        if(d.bond==HeadsetPort.Bond.PAIRED){call(d,now,at);return;}
        seen|=d.bond==HeadsetPort.Bond.PAIRING;
        if(seen && d.bond==HeadsetPort.Bond.NEW)end("“"+target+"” did not pair. Put it in pairing mode again and hold it near the trainer.",false);
        else if(at>=until){port.unpair(address);end("“"+target+"” did not answer. Is it in pairing mode?",false);}
    }
    private void connecting(HeadsetPort.Device d,Around now,long at) {
        if(d.link==HeadsetPort.Link.LINKED) {
            mark.write(address);
            end("",true);                                  // the page shows it, big and green
            return;
        }
        if(!called) {
            if(at<calledAt+AGAIN_MS && tries>0)return;
            // They call the trainer themselves, or Android does right after pairing: another call would be refused.
            if(d.link==HeadsetPort.Link.CALLING && tries==0){called=seen=true;calledAt=at;tries++;return;}
            if(port.ready()) {
                HeadsetPort.Answer a=port.connect(address);
                if(a==HeadsetPort.Answer.OK){called=true;calledAt=at;tries++;seen=false;return;}
                if(a==HeadsetPort.Answer.MISSING){end("This Android cannot connect headphones from here. Switch “"+target+"” off and on: it may come by itself.",false);return;}
            }
            if(at-began>=READY_MS && tries==0)end("Android did not connect “"+target+"”. Switch it off and on, and try again.",false);
            else if(at>=until)away();
            return;
        }
        seen|=d.link==HeadsetPort.Link.CALLING;
        boolean silent=d.link==HeadsetPort.Link.AWAY && (seen || at-calledAt>=SILENT_MS);
        // The first call right after pairing often comes too early for the headphones. In a workout the watches have the radio.
        if(silent && tries<2 && !byItself && !now.workout && at<until){called=false;calledAt=at;}
        else if(silent || at>=until){if(!silent)port.disconnect(address);away();}
    }
    private void away(){end("“"+target+"” did not answer. Is it switched on, near the trainer, and not connected to a phone?",false);}
    private void end(String text,boolean well) {
        news=byItself?"":text;good=well;
        byItself=false;
        step=Step.IDLE;
    }
}
