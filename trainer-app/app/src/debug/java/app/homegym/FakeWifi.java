package app.homegym;

import java.util.ArrayList;
import java.util.List;

/** A Wi-Fi with a few networks around it, for the tests and for the test tablet, which has none. It behaves like the service of
 *  Android 6: choosing one network holds all others back, another app's network can be chosen but not
 *  changed or forgotten, and a call about a number that does not exist never returns. */
final class FakeWifi implements WifiPort {
    interface Clock {long now();}
    static final class Net {
        final String name,password;final int lock,mhz;
        int level;boolean internet,server,address=true,near=true;
        Net(String name,int lock,String password,int level,int mhz,boolean internet,boolean server) {
            this.name=name;this.lock=lock;this.password=password;this.level=level;this.mhz=mhz;this.internet=internet;this.server=server;
        }
    }
    static final class Known {
        final int id,lock;final String name;final boolean ours;String password;boolean on=true;int priority;
        Known(int id,String name,int lock,String password,boolean ours){this.id=id;this.name=name;this.lock=lock;this.password=password;this.ours=ours;}
    }
    static final int LINK_MS=3000,ADDRESS_MS=4000,REFUSED_MS=4000,INTERNET_MS=6000;
    final List<Net> air=new ArrayList<>();
    final List<Known> known=new ArrayList<>();
    final List<String> calls=new ArrayList<>();
    String blind="";
    boolean on=true;
    private final Clock clock;
    private int chosen=-1,next=1,refusals;
    private long since,refusedAt;

    FakeWifi(Clock clock){this.clock=clock;}
    Net air(String name){for(Net n:air)if(n.name.equals(name))return n;return null;}
    Known known(String name){for(Known k:known)if(k.name.equals(name))return k;return null;}
    private Known known(int id){for(Known k:known)if(k.id==id)return k;return null;}
    /** Saved by another app long ago. */
    int old(String name){Net n=air(name);known.add(new Known(next,name,n.lock,n.password,false));known(next).priority=42;return next++;}
    /** As if it had been linked for a long time. */
    void settle(String name){chosen=known(name).id;since=clock.now()-60000;}
    private boolean right(Net n,Known k){return n.lock==OPEN || n.password.equals(k.password);}
    @Override public synchronized Now now() {
        if(!on)return Now.OFF;
        Known k=known(chosen);
        Net n=k==null?null:air(k.name);
        long ms=clock.now()-since;
        if(n==null || !n.near){if(ms>5000)another(k);return new Now(true,-1,"","",0,0,false);}
        if(!right(n,k)) {
            if(ms>=REFUSED_MS && clock.now()-refusedAt>=REFUSED_MS){refusedAt=clock.now();refusals++;}
            if(ms>3*REFUSED_MS){k.on=false;another(k);}
            return new Now(true,-1,"","",0,0,ms>1000);
        }
        if(ms<LINK_MS)return new Now(true,-1,"","",0,0,false);
        return new Now(true,k.id,k.name,ms>=ADDRESS_MS && n.address?"192.0.2."+(20+k.id):"",n.level,n.mhz,false);
    }
    /** Android looks by itself for one it may use. */
    private void another(Known not) {
        for(Known o:known)if(o.on && o!=not && air(o.name)!=null && air(o.name).near){chosen=o.id;since=clock.now();return;}
    }
    @Override public synchronized boolean turn(boolean yes) {
        calls.add("turn "+yes);
        if(yes && !on){for(Known k:known)k.on=true;since=clock.now();}
        on=yes;
        return true;
    }
    @Override public void scan(){calls.add("scan");}
    @Override public String blind(){return blind;}
    @Override public synchronized List<Seen> seen() {
        List<Seen> all=new ArrayList<>();
        if(on && blind.isEmpty())for(Net n:air)if(n.near)all.add(new Seen(n.name,n.lock,n.level,n.mhz));
        return all;
    }
    @Override public synchronized List<Saved> saved() {
        List<Saved> all=new ArrayList<>();
        if(on)for(Known k:known)all.add(new Saved(k.id,k.name,k.lock,k.on,k.ours));
        return all;
    }
    @Override public synchronized int add(String name,int lock,String password,boolean hidden) {
        calls.add("add "+name);
        Known k=known(name);
        if(!on || k!=null && !k.ours)return -1;
        if(k!=null){k.password=password;return k.id;}
        known.add(new Known(next,name,lock,password,true));
        known.get(known.size()-1).on=false;
        known.get(known.size()-1).priority=most()+1;
        return next++;
    }
    private int most(){int m=0;for(Known k:known)m=Math.max(m,k.priority);return m;}
    /** What the trainer's rejoin helper would choose when the Wi-Fi has gone. */
    String helper(){Known b=null;for(Known k:known)if(b==null || k.priority>b.priority)b=k;return b==null?"":b.name;}
    @Override public synchronized void prefer(int id) {
        int theirs=0;
        for(Known k:known)if(!k.ours && k.id!=id)theirs=Math.max(theirs,k.priority);
        for(Known k:known)if(k.ours)k.priority=k.id==id?Math.max(k.priority,theirs+1):0;
    }
    private void there(int id){if(known(id)==null)throw new AssertionError("Android 6 would hang: no network "+id);}
    @Override public synchronized boolean only(int id) {
        calls.add("only "+id);
        there(id);
        for(Known k:known)k.on=k.id==id;
        chosen=id;since=clock.now();refusedAt=0;
        return true;
    }
    @Override public synchronized void allow(int id){there(id);known(id).on=true;}
    @Override public synchronized boolean forget(int id) {
        calls.add("forget "+id);
        there(id);
        if(!known(id).ours)return false;
        known.remove(known(id));
        if(chosen==id){chosen=-1;since=clock.now();}
        return true;
    }
    @Override public synchronized void again(){calls.add("again");}
    @Override public synchronized void save(){calls.add("save");}
    @Override public synchronized int refusals(){return refusals;}
    private synchronized Net here(){Now n=now();return n.joined()?air(n.name):null;}
    @Override public synchronized boolean internet(){Net n=here();return n!=null && n.internet && clock.now()-since>=INTERNET_MS;}
    @Override public boolean server(){Net n=here();return n!=null && n.server;}
}
