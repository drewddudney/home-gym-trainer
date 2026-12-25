package app.homegym;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import app.homegym.WatchPackets.Command;
import app.homegym.WatchPackets.Live;

/** The watches and phones on this trainer: who is linked, what they are told, and the one advertisement they find us by.
 *  One thread, no Android, so storms can be tried on a table.
 *
 *  Rules, from watching real links on this kind of tablet: starting or stopping an advertisement cuts links that are up or
 *  coming up, and several at once make it worse. The more links an advertisement has had, the fewer of the next ones last.
 *  A started one has a new address, and a watch opens an address it has not lost at once; at one it has lost it first
 *  looks around for a second and a half. So: one advertisement, never a second. When the last link ends it is renewed
 *  at once, before the watch looks. After two links in a row that did not last it is off the air for eight seconds first,
 *  and less and less often. Beside a link it is left alone, but for a watch that tries in vain, never while anybody has
 *  just linked or lifts.
 *
 *  The trainer bears three links, seen on a real one. A fourth dies within a second, and the advertisement it came through is
 *  dead from then on: nobody gets in until there is a fresh one. Two phones that keep their links would leave room for one
 *  watch. And the more links, the more of them drop. So where stopping costs nobody a link (WatchRadio.quiet) the
 *  advertisement is on air only as long as somebody who lifts is missing, and phones, which need the link only to hear that a
 *  workout began or ended, are sent away once everybody is here or when they take a watch's place. */
final class WatchHub implements WatchRadio.Ear {
    interface World {
        long now();                                // elapsedRealtime
        void later(Runnable r,long ms);            // on this thread
        void cancel(Runnable r);
        void command(Command c,Answer a);          // done by the main thread; the answer comes back on this one
        void heart(int wearer,int bpm);
        void journal(String line);
        void count(WatchCount now);
    }
    interface Answer {
        /** On the main thread, before anything is done; false = it came too late and the watch has been told so. */
        boolean begin(int generation,String sessionId);
        void send(int status);
    }

    /** When the advertisement is renewed. */
    static final class Rules {
        int quiet=100;                             // nobody linked for so long: a used one is renewed
        int alone=2,shared=8;                      // so many links of one watch in a row ended at once: with nobody linked, beside a link
        int both=2;                                // with a partner only after so many fresh ones, it would keep both waiting
        int pause=8000;                            // off air for so long before the fresh one, if only one person lifts
        int[] waits={0,0,0,20000,40000,60000};     // between those, while no link lasts
        int shortMs=10000,window=60000;
    }
    static final int YOUNG_MS=5000,                // a link younger than this is left in peace
            TRIES_FROM_MS=1500,TRIES_TO_MS=5000,   // after its link ended a watch links again in this time
            OURS_MS=500,                           // what ends so soon after a stopped advertisement ended by it
            AWAY_MS=45000,AWAY_AGAIN_MS=300000,    // a watch of this workout that does not even try
            BACK_MS=6000,                          // away for less than this it still counts as here
            ROOM=3,GUEST_MS=3000,                  // so many links; by then a watch has asked for more than a phone does
            OPENING_MS=20000,                      // a phone wakes its watch in the first seconds of a workout: not sent away before
            SETTLED_MS=4000,HANG_MS=800,           // after the last watch linked it goes off the air, and then the phones go
            NEVER_MS=180000,GONE_MS=300000,        // a watch that never came, one that left: not waited for any longer than this
            SHOWN_MS=15000,EVERY_MS=120000,        // but it may still come: on air for so long, so often
            GAP_MS=500,STOPPED_MS=900,             // between a quiet stop and the next start; what ends so soon after one ended by it
            LIVE_MS=250,SENT_MS=300,LATE_MS=2000,CUE_MS=1000,TICK_MS=1000,ANSWER_MS=10000,RECOVERED_MS=60000;
    private static final int[] SHARED={0,60000,120000,300000},IDLE={60000,120000,300000},
            FAILED={5000,15000,30000,60000,120000,300000};
    private static final int NAMES=16;

    private final class Link {
        boolean opted;
        int serial;
        volatile int revision;
        final ArrayDeque<Proof> offered=new ArrayDeque<>();
        final Runnable renew=()->refresh(this);
        void invalidate(){revision++;offered.clear();w.cancel(renew);}
        final String address;
        final long since;
        boolean held,stands,greeted,asked,patient,connected;
        boolean sent;                              // sent away by us
        volatile boolean closed,conflict;           // only read off-thread, never inferred from a remembered name
        long gap;
        int wearer=-1,kind=-1,bpm,told;            // told: 1<<digit of what it listens to
        String name="";
        long beatAt;
        Link(String address,long since){this.address=address;this.since=since;}
        /** It stands, and it said so or writes a heart rate. */
        boolean watch(){return held && wearer>=0 && (kind==0 || beatAt>0);}
    }
    private static final class Note {
        final String address;
        final int digit;
        final byte[] cue;                          // null = whatever is true when it goes out
        final long at;
        Note(String address,int digit,byte[] cue,long at){this.address=address;this.digit=digit;this.cue=cue;this.at=at;}
    }

    private final World w;
    private final WatchRadio radio;
    private final Rules rules;
    private final WatchPackets packets=new WatchPackets();
    private final Map<String,Link> links=new LinkedHashMap<>();
    /** Whose address it was, so that a watch is known again before its hello. */
    private final Map<String,Link> known=new LinkedHashMap<String,Link>(){@Override protected boolean removeEldestEntry(Map.Entry<String,Link> e){return size()>NAMES;}};
    private final ArrayDeque<Note> outbox=new ArrayDeque<>();
    private boolean ready,sending;
    private String why="";

    private final java.security.SecureRandom random=new java.security.SecureRandom();
    private Live live=new Live();
    private int published,stopping;
    private boolean starting;
    private long putAt=-LIVE_MS;
    private boolean putting;

    private int advert,adverts;                    // 0 none, 1 asked for, 2 on air; how many so far
    private long advertAt,startAt,quietAt,sharedAt=-1,silentAt=-OURS_MS;
    private boolean used;                          // somebody linked through this one
    private int failures,step,sharedStep,idle;
    private final Map<String,long[]> rows=new LinkedHashMap<>();   // links that ended at once: how many in a row, when the last
    private final Map<String,Long> ended=new LinkedHashMap<>();    // who may be on its way back, since when
    private final int people=WatchAssignments.SIZE;
    private final Link[] last=new Link[people];    // the newest link of each wearer, also when it is over
    private final long[] leftAt=new long[people];  // 0 = here or never seen
    private final int[] drops=new int[people],asked=new int[people],beats=new int[people];
    private long openAt=-1;                        // since when the workout is open
    private final long[] joined=new long[people];  // since when somebody lifts in it
    private boolean hidden,crowded;                // off the air on purpose; a fourth link has killed the advertisement
    private long stoppedAt=-STOPPED_MS;            // the last quiet stop beside links
    private int stops,cuts;                        // those, and the links that ended with one
    private final Map<String,Boolean> guests=new LinkedHashMap<String,Boolean>(){@Override protected boolean removeEldestEntry(Map.Entry<String,Boolean> e){return size()>NAMES;}};

    WatchHub(World w,WatchRadio radio){this(w,radio,new Rules());}
    WatchHub(World w,WatchRadio radio,Rules rules){this.w=w;this.radio=radio;this.rules=rules;}

    // ---- the workout, as the watches see it

    /** At most four pictures a second; the last one always arrives. */
    void show(Live v) {
        if(v.generation!=live.generation)for(Link l:links.values())l.invalidate();
        int before=openAt>=0?live.people:0;
        live=v;
        if(v.open!=(openAt>=0)){openAt=v.open?w.now():-1;Arrays.fill(asked,0);}
        for(int i=0;i<people;i++)if((v.people>>i&1)!=0 && (before>>i&1)==0)joined[i]=w.now();
        long wait=putAt+LIVE_MS-w.now();
        if(wait<=0)put();
        else if(!putting){putting=true;w.later(put,wait);}
    }
    private final Runnable put=this::put;
    private void put() {
        putting=false;
        long now=putAt=w.now();
        boolean changed=published!=live.generation;
        published=live.generation;
        byte[] before=packets.read(WatchPackets.STATE_OUT,now);
        int told=packets.put(live,here(now),now);
        byte[] after=packets.read(WatchPackets.STATE_OUT,now);
        if(!Arrays.equals(before,after))w.journal("HR_BRIDGE_STATE open="+(after[1]==1)+" people="+after[2]);
        for(int d:new int[]{WatchPackets.STATE_OUT,WatchPackets.LIVE_OUT})if((told>>d&1)!=0)tell(d,null);
        if(changed && (told>>WatchPackets.LIVE_OUT&1)==0)for(Link l:links.values())refresh(l);
    }
    void cue(boolean seconds,int left,int who){tell(WatchPackets.CUE_OUT,packets.cue(seconds,left,who));}

    /** One at a time, each after the one before is out: Android drops what comes faster. */
    private void tell(int digit,byte[] cue) {
        for(Link l:links.values()) {
            if((l.told>>digit&1)==0)continue;
            boolean waits=false;
            if(cue==null)for(Note n:outbox)waits|=n.digit==digit && n.address.equals(l.address);
            if(!waits)outbox.add(new Note(l.address,digit,cue,w.now()));
        }
        next();
    }
    // Never attach a new turn's proof to a picture still waiting for the 250 ms throttle.
    private boolean eligible(Link l) {
        return l.opted && !l.closed && l.connected && l.greeted && l.kind==0 && live.open && !live.on && !live.paused
                && live.eligible==(1<<l.wearer) && (live.people&live.eligible)!=0 && (live.turn==0 || live.turn==live.eligible)
                && published==live.generation && stopping==0 && !starting
                && (l.told>>WatchPackets.LIVE_OUT&1)!=0;
    }
    private void refresh(Link l) {
        if(!eligible(l))return;
        for(Note n:outbox)if(n.address.equals(l.address) && n.digit==WatchPackets.LIVE_OUT)return;
        outbox.add(new Note(l.address,WatchPackets.LIVE_OUT,null,w.now()));
        next();
    }
    private final class Proof {
        final Link link;
        final int generation=published,revision,serial;
        final long nonce=random.nextLong(),issued=w.now();
        final WatchRadio.Current current;
        Proof(Link l){link=l;revision=l.revision;serial=l.serial;current=radio.current(l.address);}
        boolean valid(long received,long now) {
            return issued<=received && received<=now && now-issued<LATE_MS
                    && !link.closed && revision==link.revision && current.valid();
        }
    }
    private Proof consume(Link l,Command c,long received) {
        if(!eligible(l) || l.wearer!=c.wearer)return null;
        for(Proof p:l.offered)if(p.nonce==c.nonce && c.generation==(p.generation&255) && c.serial==p.serial) {
            l.offered.clear();                       // burn overlapping offers together, even on refusal
            return p.valid(received,w.now())?p:null;
        }
        return null;
    }
    private byte[] picture(Link l,int digit,long now) {
        byte[] b=packets.read(digit,now);
        if(digit!=WatchPackets.LIVE_OUT)return b;
        if(l.opted) {
            l.serial=(l.serial+1)&255;
            if(eligible(l)) {
                Proof p=new Proof(l);
                // Bound reads as well as the normal four pictures per second.
                while(!l.offered.isEmpty() && (l.offered.size()>=10 || p.issued-l.offered.peek().issued>=LATE_MS))
                    l.offered.remove();
                l.offered.add(p);
                w.cancel(l.renew);w.later(l.renew,1000);
                return WatchPackets.challenge(b,l.wearer,p.generation,p.serial,p.nonce);
            }
            b=Arrays.copyOf(b,20);
            b[19]=(byte)l.serial;
        }
        b[1]|=0x80;                                  // offer v1, legacy watches mask flags
        return b;
    }
    private void next() {
        while(!sending && !outbox.isEmpty()) {
            Note n=outbox.poll();
            Link l=links.get(n.address);
            long now=w.now();
            if(l==null || (l.told>>n.digit&1)==0 || (n.cue!=null && (now-n.at>CUE_MS || l.patient && (l.beatAt==0 || now-l.beatAt>=LATE_MS))))continue;      // a late tap would lie
            if(radio.tell(n.address,n.digit,n.cue!=null?n.cue:picture(l,n.digit,now))){sending=true;w.later(late,SENT_MS);}
        }
    }
    private final Runnable late=this::sent;
    @Override public void sent(){w.cancel(late);sending=false;next();}

    // ---- links

    @Override public void ready() {
        ready=true;why="";advert=0;used=false;startAt=0;failures=step=sharedStep=idle=0;sharedAt=-1;
        rows.clear();ended.clear();
        hidden=crowded=false;stops=cuts=0;
        w.cancel(tick);
        tick.run();
    }
    @Override public void gone(String reason) {
        why=reason;
        if(ready || !links.isEmpty())w.journal("HR_BRIDGE_OFF "+reason+" links="+links.size());
        ready=sending=hidden=false;advert=0;
        w.cancel(tick);w.cancel(late);w.cancel(look);
        for(Link l:links.values()){l.closed=true;l.invalidate();if(l.watch())leftAt[l.wearer]=w.now();}
        links.clear();outbox.clear();
        count();
    }
    private final Runnable tick=new Runnable(){@Override public void run() {
        if(!ready)return;
        w.later(this,TICK_MS);
        for(Link l:links.values())if(l.connected && l.stands && l.greeted && l.kind==0 && !l.conflict
                && !l.asked && w.now()-l.since>=YOUNG_MS){bear(l);break;} // stagger the requests
        look();
        count();
        if(here(w.now())!=(packets.read(WatchPackets.LIVE_OUT,0)[14]&255))show(live);
    }};

    @Override public void connected(String address,int status) {
        if(links.containsKey(address))return;          // holding a link is answered like this too
        link(address).connected=status==0;
        used=true;idle=0;
        if(links.size()>ROOM)crowded=true;
        w.journal("HR_BRIDGE_WATCH connected status="+status+" "+address+" links="+links.size()+" adverts="+(advert>0?1:0));
        count();
    }
    private Link link(String address) {
        Link l=links.get(address);
        if(l!=null)return l;
        l=new Link(address,w.now());
        ended.remove(address);
        Link old=known.get(address);
        if(old!=null){l.wearer=old.wearer;l.kind=old.kind;l.name=old.name;}
        links.put(address,l);
        return l;
    }
    private void arrived(Link l){last[l.wearer]=l;leftAt[l.wearer]=0;asked[l.wearer]=0;}

    @Override public void disconnected(String address,int status) {
        long now=w.now();
        Link l=links.remove(address);
        if(l!=null) {
            l.closed=true;l.invalidate();
            if(l.held && !l.sent && now-stoppedAt<STOPPED_MS && l.since<stoppedAt) {
                cuts++;
                if(!quiet())w.journal("HR_BRIDGE_NOT_QUIET cuts="+cuts+" stops="+stops);
            }
            if(now-l.since>=rules.shortMs)rows.remove(address);
            else if(!l.sent && now-silentAt>OURS_MS)rows.put(address,new long[]{row(address)+1,now});
            if(!l.sent)ended.put(address,now);
            for(Iterator<Note> i=outbox.iterator();i.hasNext();)if(i.next().address.equals(address))i.remove();
            if(l.watch() && of(l.wearer)==null) {
                leftAt[l.wearer]=now;drops[l.wearer]++;
                w.journal("HR_BRIDGE_WATCH_GONE slot "+l.wearer+" \""+l.name+"\"");
            }
            if(links.isEmpty() || l.watch() && quiet()){quietAt=now;w.cancel(look);w.later(look,rules.quiet);}
        }
        w.journal("HR_BRIDGE_WATCH disconnected status="+status+" "+address+" links="+links.size()+" adverts="+(advert>0?1:0)
                +(l==null?"":" ms="+(now-l.since)+(l.held?"":" no request")+(l.beatAt==0?"":" silent="+(now-l.beatAt)+" gap="+l.gap+(l.patient?" patient":""))));
        look();
        news();
    }
    private void news(){count();show(live);}

    /** Once: it may refuse, and asking again would not help. Not in the first seconds, when the watch settles the link itself:
     *  two such talks at once end both. */
    private void bear(Link l) {
        l.asked=l.patient=true;                    // suppress stale cues even during a slow Binder call
        radio.patience(l.address,new WatchRadio.Request(){
            @Override public boolean current(){return !l.closed && !l.conflict;}
            @Override public void done(String result){
                if(!current())return;
                l.patient=WatchRadio.ASKED.equals(result);
                if(!result.isEmpty())w.journal("HR_BRIDGE_PATIENCE "+result+" ms="+(w.now()-l.since));
            }
        });
    }

    /** The first request proves that the link stands. Before that nothing is done to it. */
    private Link asked(String address) {
        Link l=links.get(address);
        // A late OFF or pause still reaches main. Only connected() can start a new link.
        if(l==null){l=new Link(address,w.now());l.closed=true;return l;}
        if(!l.held) {
            l.held=true;
            l.stands=radio.hold(address);
            w.journal("HR_BRIDGE_HOLD "+address+" ok="+l.stands+" links="+links.size());
            if(l.watch()){arrived(l);news();}
        }
        return l;
    }
    @Override public void read(String address,int request,int digit,int offset) {
        Link l=asked(address);
        byte[] v=picture(l,digit,w.now());
        if(v==null || offset<0 || offset>v.length)radio.answer(address,request,WatchRadio.REFUSED,offset,null);
        else radio.answer(address,request,WatchRadio.OK,offset,Arrays.copyOfRange(v,offset,v.length));
    }
    void write(String address,int request,int digit,byte[] value,boolean answer){write(address,request,digit,value,answer,w.now());}
    @Override public void write(String address,int request,int digit,byte[] value,boolean answer,long received) {
        Link l=links.get(address);
        boolean ok=false;
        if(digit==WatchPackets.COMMAND_IN) {
            Command c=WatchPackets.command(value);
            if(c==null){if(answer)radio.answer(address,request,WatchPackets.UNKNOWN,0,null);return;}
            if(!c.urgent() && (l==null || !l.connected || c.what<1 || c.what>WatchPackets.END || value.length>5 && c.generation<0)){
                if(answer)radio.answer(address,request,WatchPackets.UNKNOWN,0,null);
                return;
            }
            if(!c.urgent() && l!=null && l.greeted && l.kind==0 && l.wearer!=c.wearer
                    && (c.what<WatchPackets.MUSIC_PLAY || c.what>WatchPackets.MUSIC_NEXT)){
                if(answer)radio.answer(address,request,WatchPackets.NOT_NOW,0,null);
                return;
            }
            l=asked(address);
            if(c.cancelsOn()){
                stopping++;
                for(Link other:links.values())other.invalidate();
            }
            Proof proof=c.on() && answer?consume(l,c,received):null;
            if(c.on() && proof==null) {
                if(answer)radio.answer(address,request,WatchPackets.NOT_NOW,0,null);
                return;
            }
            if(proof!=null)starting=true;
            Wish wish=new Wish(c,l,request,answer,received,proof);
            w.command(c,wish);
            return;
        }
        if(digit==WatchPackets.HELLO_IN && l!=null && l.connected && l.greeted && l.kind==0
                && WatchPackets.optIn(value,l.wearer) && received<=w.now() && w.now()-received<LATE_MS) {
            l.opted=true;
            if(answer)radio.answer(address,request,WatchRadio.OK,0,null);
            refresh(l);
            return;
        }
        if(digit==WatchPackets.HELLO_IN) {
            WatchPackets.Hello h=WatchPackets.hello(value);
            ok=h!=null;
            if(ok && l!=null && l.connected && received<=w.now() && w.now()-received<LATE_MS)hello(asked(address),h);
        } else if(digit==WatchPackets.HEART_IN) {
            int[] h=WatchPackets.heart(value);
            ok=h!=null;
            // Keep legacy ATT acknowledgements. Only a complete, plausible sample counts as life.
            if(ok && l!=null && value.length==3 && h[0]<people && h[1]>=30 && h[1]<=230 && l.connected
                    && (l.wearer<0 || l.wearer==h[0]) && (!l.greeted || l.kind==0)
                    && received>=l.beatAt && received<=w.now() && w.now()-received<LATE_MS)heart(asked(address),h[0],h[1],received);
        }
        if(answer)radio.answer(address,request,ok?WatchRadio.OK:WatchRadio.REFUSED,0,null);
    }
    /** Everything else of this watch, its heart rate too, waits for this answer. A main thread that is busy for two seconds
     *  loses the wish; weight off and pause are done however late. */
    private final class Wish implements Answer {
        private final Command c;
        private final Proof proof;
        private final Link link;
        private final long received;
        private final boolean urgent;
        private final String workout=live.sessionId;
        private final int picture=live.generation;
        private final int request;
        private final boolean answer;
        private final AtomicBoolean taken=new AtomicBoolean();
        private final Runnable late=()->{if(taken.compareAndSet(false,true))send(WatchPackets.NOT_NOW);};
        Wish(Command c,Link link,int request,boolean answer,long received,Proof proof) {
            this.proof=proof;
            this.c=c;this.link=link;this.request=request;this.answer=answer;this.received=received;
            urgent=c.urgent();
            if(!c.cancelsOn())w.later(late,Math.max(0,LATE_MS-(w.now()-(proof==null?received:proof.issued))));
        }
        @Override public boolean begin(int generation,String sessionId){
            long now=w.now();
            // End survives a slow screen or a lost link, but belongs only to this workout.
            boolean wrong=c.what==WatchPackets.END?!java.util.Objects.equals(workout,sessionId):link.closed;
            // Next, Back, Resume or a weight that hung behind a slow screen is not for what came up meanwhile. Quick ones in a row all count.
            if(c.what==WatchPackets.NEXT || c.what==WatchPackets.BACK || c.what==WatchPackets.RESUME || c.what==WatchPackets.SET_WEIGHT)
                wrong|=generation!=picture && now-received>LIVE_MS;
            if(!urgent && (wrong || received>now || c.what!=WatchPackets.END && now-received>=LATE_MS
                    || proof!=null && (generation!=proof.generation || !proof.valid(received,now)))){
                w.later(late,0);                   // timeout on own may itself be stalled
                return false;
            }
            return taken.compareAndSet(false,true);
        }
        @Override public void send(int status) {
            w.cancel(late);
            if(c.cancelsOn())stopping--;
            if(proof!=null)starting=false;
            if(c.what!=WatchPackets.ENERGY || status!=WatchPackets.OK)
                w.journal("WATCH_COMMAND cmd="+c.what+" wearer="+c.wearer+" value="+c.value+" status="+status);
            if(answer && !link.closed)radio.answer(link.address,request,status,0,null);
            if(c.cancelsOn() || proof!=null)for(Link l:links.values())refresh(l);
        }
    }
    private void hello(Link l,WatchPackets.Hello h) {
        boolean same=l.wearer==h.wearer && l.kind==h.kind && l.name.equals(h.name);
        if(same && l.greeted)return;
        if(l.greeted && (l.wearer!=h.wearer || l.kind!=h.kind)){
            l.conflict=true;l.opted=false;l.invalidate();
        }
        if(l.wearer!=h.wearer || l.kind!=h.kind){l.beatAt=l.gap=0;l.bpm=0;}
        l.greeted=true;l.wearer=h.wearer;l.kind=h.kind;l.name=h.name;
        known.remove(l.address);known.put(l.address,l);
        guests.remove(l.address);
        if(l.watch())arrived(l);
        w.journal("HR_BRIDGE_HELLO slot "+h.wearer+" \""+h.name+"\" "+l.address+" links="+links.size());
        news();
    }
    private void heart(Link l,int wearer,int bpm,long received) {
        boolean first=!l.watch();
        if(l.wearer<0)l.wearer=wearer;                 // a watch that says no hello
        if(l.beatAt>0)l.gap=Math.max(l.gap,received-l.beatAt);
        l.bpm=bpm;l.beatAt=received;
        if(first){arrived(l);news();}
        if(beats[wearer]++%60==0)w.journal("HR_BRIDGE_HEART slot "+wearer+" bpm="+bpm);
        w.heart(wearer,bpm);
    }
    @Override public void subscribed(String address,int request,int digit,byte[] value,boolean answer) {
        Link l=asked(address);
        WatchRadio.Port p=WatchRadio.Port.of(digit);
        boolean ours=p!=null && p.tells();
        if(ours)l.told=value!=null && value.length>0 && (value[0]&1)!=0?l.told|1<<digit:l.told&~(1<<digit);
        if(answer)radio.answer(address,request,ours?WatchRadio.OK:WatchRadio.REFUSED,0,null);
        if(digit==WatchPackets.LIVE_OUT){l.invalidate();refresh(l);}
    }
    @Override public void subscription(String address,int request,int digit) {
        radio.answer(address,request,WatchRadio.OK,0,new byte[]{(byte)(asked(address).told>>digit&1),0});
    }

    /** The newest link of this wearer, null = none. */
    private Link of(int wearer) {
        Link found=null;
        for(Link l:links.values())if(l.watch() && l.wearer==wearer)found=l;
        return found;
    }
    /** Here, or gone so short that it is only a hiccup of the air. */
    private boolean near(int wearer,long now){return of(wearer)!=null || (leftAt[wearer]>0 && now-leftAt[wearer]<BACK_MS);}
    private int here(long now){int bits=0;for(int i=0;i<people;i++)if(near(i,now))bits|=1<<i;return bits;}
    private void count() {
        WatchCount.Watch[] by=new WatchCount.Watch[people];
        long now=w.now();
        int others=0;
        for(Link l:links.values())if(!l.watch())others++;
        for(int i=0;i<people;i++)if(ready && near(i,now)) {
            Link l=of(i),shown=l==null?last[i]:l;
            by[i]=new WatchCount.Watch(shown.name,shown.since,shown.bpm,shown.beatAt,drops[i],l!=null);
        }
        w.count(new WatchCount(ready && (advert==2 || hidden),why,by,others));
    }

    // ---- the one advertisement

    /** Every second and after every link that ended. */
    private void look() {
        long now=w.now();
        if(!ready)return;
        for(Link l:links.values())if(now-l.since>=rules.shortMs)rows.remove(l.address);
        for(Iterator<long[]> i=rows.values().iterator();i.hasNext();)if(now-i.next()[1]>rules.window)i.remove();
        for(Iterator<Long> i=ended.values().iterator();i.hasNext();)if(now-i.next()>=TRIES_TO_MS)i.remove();
        if(openAt>=0 && now-openAt>=OPENING_MS && links.size()>=ROOM && awaited(now)>=0)sendAway("room");
        if(hidden) {
            if(hide(now)){if(now-stoppedAt>=HANG_MS)sendAway("all here");return;}
            hidden=false;
            start("show");
            return;
        }
        if(advert==0){if(now>=startAt && (quiet() || calm(now)))start("start");return;}
        if(advert==1 && now-advertAt>ANSWER_MS){advert=2;w.journal("HR_BRIDGE_ADVERTISING #"+adverts+" no answer, taken as on air");}
        if(advert!=2)return;
        if(hide(now)) {
            w.journal("HR_BRIDGE_ADVERT_HIDDEN links="+links.size()+" after="+(now-advertAt)/1000+" s");
            silence(now);
            hidden=true;
            count();
            return;
        }
        if(rows.isEmpty())step=0;
        if(sharedStep>0 && rows.isEmpty() && missing(now,0)<0 && now-sharedAt>RECOVERED_MS)sharedStep=0;
        String reason=stale(now);
        if(reason==null)return;
        int pause=reason.equals("storm") && links.isEmpty() && (Integer.bitCount(live.people)<2 || step>rules.both)?rules.pause:0;
        w.journal("HR_BRIDGE_ADVERT_RENEW "+reason+" links="+links.size()+" row="+row()+" step="+(links.isEmpty()?step:sharedStep)+" after="+(now-advertAt)/1000+" s"+(pause>0?" pause="+pause/1000+" s":""));
        if(pause==0 && quiet())pause=GAP_MS;
        silence(now);
        if(!links.isEmpty())sharedAt=now;
        if(pause==0)start("renew");
        else {startAt=now+pause;w.later(look,pause);}
    }
    private final Runnable look=this::look;
    private void silence(long now) {
        if(quiet() && !links.isEmpty()){stoppedAt=now;stops++;}
        radio.silence();
        silentAt=now;
        advert=0;
    }
    /** Stopping costs nobody a link. If links end with it all the same, we do not know this trainer: the old rules hold. */
    private boolean quiet(){return radio.quiet() && (cuts<2 || cuts*3<stops);}
    /** Everybody who lifts is linked, or not waited for any more. */
    private boolean hide(long now) {
        if(!quiet() || openAt<0 || now-openAt<OPENING_MS)return false;
        boolean here=false,absent=false;
        for(int i=0;i<people;i++)if((live.people>>i&1)!=0) {
            Link l=of(i);
            if(l==null){if(waited(i,now))return false;absent=true;}
            else {if(now-l.since<SETTLED_MS)return false;here=true;}
        }
        return here && (!absent || (now-openAt)%EVERY_MS>=SHOWN_MS);
    }
    /** Somebody lifts without the watch, which may still come. */
    private boolean waited(int i,long now) {
        return openAt>=0 && (live.people>>i&1)!=0 && of(i)==null
                && (leftAt[i]>joined[i]?now-leftAt[i]<GONE_MS:now-joined[i]<NEVER_MS);
    }
    private int awaited(long now){for(int i=0;i<people;i++)if(waited(i,now))return i;return -1;}
    /** A phone: it listens to the state and says nothing. */
    private boolean guest(Link l,long now) {
        if(l.greeted || l.beatAt>0 || (l.told&~(1<<WatchPackets.STATE_OUT))!=0)return false;
        return guests.containsKey(l.address) || l.held && l.told!=0 && now-l.since>=GUEST_MS;
    }
    private void sendAway(String why) {
        long now=w.now();
        for(Link l:new ArrayList<>(links.values()))if(!l.sent && guest(l,now)) {
            l.sent=true;
            guests.put(l.address,true);
            w.journal("HR_BRIDGE_SENT_AWAY "+l.address+" "+why+" links="+links.size());
            radio.hangUp(l.address);
        }
    }
    /** Why the advertisement needs to be a fresh one, null = leave it. */
    private String stale(long now) {
        // Nobody can be on the way in through a dead one.
        if(crowded && links.size()<ROOM && (quiet() || calm(now) && !live.on && (sharedAt<0 || now-sharedAt>=30000)))return "full";
        if(coming(now))return null;
        int row=row();
        if(links.isEmpty() || quiet() && awaited(now)>=0) {
            for(Link l:links.values())if(now-l.since<YOUNG_MS && !guest(l,now))return null;     // perhaps the one we wait for
            if(row>=rules.alone) {
                if(now-silentAt>=rules.waits[Math.min(step,rules.waits.length-1)]){step++;return "storm";}
                return used && now-quietAt>=TRIES_TO_MS && now-silentAt>=TRIES_TO_MS*2?"quiet":null;
            }
            if(used && quietAt>advertAt)return now-quietAt>=rules.quiet?"quiet":null;
            if(!live.open || now-advertAt<IDLE[Math.min(idle,IDLE.length-1)])return null;
            idle++;
            return "nobody";
        }
        // Beside a link that stands this costs its owner two or three seconds.
        if(!calm(now) || live.on || (sharedAt>=0 && now-sharedAt<SHARED[Math.min(sharedStep,SHARED.length-1)]))return null;
        if(row>=rules.shared){sharedStep++;return "storm";}
        int away=rows.isEmpty()?missing(now,AWAY_MS):-1;
        if(away<0)return null;
        asked[away]++;sharedStep++;
        return "away slot "+away;
    }
    private int row(String address){long[] r=rows.get(address);return r==null?0:(int)r[0];}
    /** The longest row that went on through the present advertisement. */
    private int row(){long n=0;for(long[] r:rows.values())if(r[1]>silentAt)n=Math.max(n,r[0]);return (int)n;}
    /** A watch looks around for a second and a half and links then. If its advertisement went away under it, it would wait
     *  ten seconds for nothing. */
    private boolean coming(long now){for(long at:ended.values())if(now-at>=TRIES_FROM_MS && now-at<TRIES_TO_MS)return true;return false;}
    private boolean calm(long now){for(Link l:links.values())if(now-l.since<YOUNG_MS)return false;return true;}
    /** A wearer in the open workout whose watch was here before and is not for this long. Asked for twice, then it is off or at home. */
    private int missing(long now,int ms) {
        if(openAt<0)return -1;
        for(int i=0;i<people;i++) {
            if((live.people>>i&1)==0 || leftAt[i]==0 || of(i)!=null)continue;
            long away=now-Math.max(leftAt[i],openAt);
            if(ms==0 || (asked[i]==0 && away>=ms) || (asked[i]==1 && away>=AWAY_AGAIN_MS))return i;
        }
        return -1;
    }
    private void start(String reason) {
        advert=1;advertAt=w.now();used=crowded=false;adverts++;
        w.journal("HR_BRIDGE_ADVERTISE_START #"+adverts+" "+reason+" adverts=1 links="+links.size());
        boolean watch=false;
        for(Link l:links.values())watch|=l.watch();
        radio.advertise(openAt>=0 && !watch);          // quick, but not beside a watch that lifts
    }
    @Override public void advertising(int error) {
        if(advert==0)return;
        if(error==0) {
            advert=2;failures=0;
            w.journal("HR_BRIDGE_ADVERTISING #"+adverts+" running=1 adverts=1 links="+links.size());
        } else {
            int wait=FAILED[Math.min(failures++,FAILED.length-1)];
            if(!links.isEmpty())wait=Math.max(wait,30000);
            advert=0;startAt=w.now()+wait;
            w.journal("HR_BRIDGE_ADVERTISE_FAILED #"+adverts+" code="+error+" adverts=0 links="+links.size()+"; again in "+wait/1000+" s");
        }
        count();
    }
}
