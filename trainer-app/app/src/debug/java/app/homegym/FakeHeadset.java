package app.homegym;

import java.util.ArrayList;
import java.util.List;

/** Bluetooth with a few headphones around it, for the tests and for the test tablet, which has none. It behaves like Android 6:
 *  a device is found some time after the search began, pairing and calling take seconds, a new one answers only in pairing
 *  mode, and headphones that are switched on call the trainer by themselves when they are paired. */
final class FakeHeadset implements HeadsetPort {
    interface Clock {long now();}
    static final class Set {
        final String address,name;final HeadsetList.Kind kind;
        boolean on=true,mode=true,deaf,found;              // mode: pairing mode. deaf: does not take a call
        Bond bond=Bond.NEW;Link link=Link.AWAY;
        long at,foundAfter=1500;                           // at: when the pairing or the call began
        Set(String address,String name,HeadsetList.Kind kind){this.address=address;this.name=name;this.kind=kind;}
    }
    static final int PAIR_MS=2500,CALL_MS=1800,LEAVE_MS=600,PAGE_MS=5100,INQUIRY_MS=12000;
    final List<Set> air=new ArrayList<>();
    final List<String> calls=new ArrayList<>();
    boolean music;
    @Override public boolean musicActive(){return music;}
    Radio radio=Radio.ON;
    boolean ready=true,refuse,missing;
    int early;                                             // so many calls fail before one works
    private final Clock clock;
    private long searchAt=-1;
    private boolean stay;                                  // the sound stays on the trainer although headphones are connected

    FakeHeadset(Clock clock){this.clock=clock;}
    Set set(String name){for(Set s:air)if(s.name.equals(name))return s;return null;}
    private Set at(String address){for(Set s:air)if(s.address.equals(address))return s;throw new AssertionError("no such device");}
    private void call(String what){calls.add(what);}
    /** Lets the time pass. */
    private synchronized void pass() {
        long now=clock.now();
        if(searchAt>=0 && now-searchAt>=INQUIRY_MS)searchAt=-1;
        for(Set s:air) {
            if(searchAt>=0 && s.on && s.mode && now-searchAt>=s.foundAfter)s.found=true;
            if(s.bond==Bond.PAIRING && now-s.at>=(s.on && s.mode?PAIR_MS:PAGE_MS))s.bond=s.on && s.mode?Bond.PAIRED:Bond.NEW;
            if(s.link==Link.CALLING) {
                boolean answers=s.on && !s.deaf && early==0;
                if(now-s.at>=(answers?CALL_MS:PAGE_MS)) {
                    s.link=answers?Link.LINKED:Link.AWAY;
                    if(early>0)early--;
                }
            }
            if(s.link==Link.LEAVING && now-s.at>=LEAVE_MS)s.link=Link.AWAY;
            if(s.link==Link.LINKED && !s.on)s.link=Link.AWAY;
        }
    }
    /** Somebody switches it on or off. Paired ones call by themselves. */
    synchronized void power(String name,boolean on) {
        Set s=set(name);
        s.on=on;s.mode=false;
        if(on && s.bond==Bond.PAIRED && radio==Radio.ON)s.link=Link.LINKED;
    }
    synchronized void pairedBefore(String name){Set s=set(name);s.bond=Bond.PAIRED;s.mode=false;}
    void keepSoundHere(boolean yes){stay=yes;}
    @Override public Radio radio(){return radio;}
    @Override public void turnOn(){call("on");radio=Radio.ON;}
    @Override public boolean ready(){return ready;}
    @Override public synchronized List<Device> devices() {
        pass();
        List<Device> all=new ArrayList<>();
        if(radio==Radio.ON)for(Set s:air)if(s.found || s.bond!=Bond.NEW)all.add(new Device(s.address,s.name,s.kind,s.bond,s.link));
        return all;
    }
    @Override public synchronized boolean search() {
        call("search");
        if(refuse)return false;
        for(Set s:air)s.found=false;
        searchAt=clock.now();
        return true;
    }
    @Override public synchronized boolean searching(){pass();return searchAt>=0;}
    @Override public synchronized void still(){if(searchAt>=0)call("still");searchAt=-1;}
    private void alone(){if(searchAt>=0)throw new AssertionError("a search goes on");}
    @Override public synchronized boolean pair(String a){call("pair");alone();if(refuse)return false;Set s=at(a);s.bond=Bond.PAIRING;s.at=clock.now();return true;}
    @Override public synchronized void unpair(String a){call("unpair");at(a).bond=Bond.NEW;}
    @Override public synchronized Answer connect(String a) {
        call("connect");alone();
        if(missing)return Answer.MISSING;
        if(refuse)return Answer.REFUSED;
        for(Set s:air)if(s.link==Link.LINKED)s.link=Link.AWAY;         // one at a time
        Set s=at(a);s.link=Link.CALLING;s.at=clock.now();
        return Answer.OK;
    }
    @Override public synchronized Answer disconnect(String a) {
        call("disconnect");
        if(missing)return Answer.MISSING;
        if(refuse)return Answer.REFUSED;
        Set s=at(a);s.link=Link.LEAVING;s.at=clock.now();
        return Answer.OK;
    }
    @Override public synchronized Answer forget(String a) {
        call("forget");
        if(missing)return Answer.MISSING;
        if(refuse)return Answer.REFUSED;
        Set s=at(a);s.bond=Bond.NEW;s.link=Link.AWAY;s.found=false;
        return Answer.OK;
    }
    @Override public synchronized boolean heard(){pass();for(Set s:air)if(s.link==Link.LINKED)return !stay;return false;}
}
