package app.homegym;

import app.homegym.LiftView.Stage;
import app.homegym.WatchPackets.Command;
import app.homegym.WatchPackets.Live;

/** The main-thread half of the watch link: the workout as a picture for the wrist, and wishes from the wrist as LiftIntents.
 *  A watch may take weight off at any time. It turns weight on as a tap on the dial does: only the watch of the one whose set it
 *  is, only while the dial could, and not right after anything has changed that the wrist may not show yet. */
final class WatchDesk {
    interface Music {boolean press(int what);}     // WatchPackets.MUSIC_*; false = no phone plays
    static final int SETTLE_MS=2000,MOST=4000;     // tenths lb per arm

    private LiftView view;
    private WatchAssignments roster=WatchAssignments.EMPTY, sessionRoster=WatchAssignments.EMPTY;
    /** Keep the same assignment through pauses and partner joins. Adopt changes on the next session. */
    void assignments(WatchAssignments current) {
        roster=current;
        if(sessionRoster==WatchAssignments.EMPTY)sessionRoster=current;    // a workout that was reopened after a crash is here before the people are
    }
    String wearerName(int slot) {return (open(view)?sessionRoster:roster).name(slot);}
    private int generation,cap;
    private LoadSpec proven;
    private boolean covered;
    /** Both edges retire offers, including a page opened and closed between live packets. */
    boolean cover(boolean hidden) {
        if(hidden==covered)return false;
        covered=hidden;generation++;
        return true;
    }
    int generation(){return generation;}
    String sessionId(){return open(view)?view.workout.sessionId:null;}
    void stop(){generation++;}
    private String aimed="";                       // what the number on the wrist belongs to
    private String load="";                        // what would come on now: whose turn, how heavy, which modes
    private boolean own;                           // the wrist changes it itself
    private long aimedAt=-SETTLE_MS,loadAt=-SETTLE_MS,offAt=-SETTLE_MS;    // offAt: weight went off. A press that was to do the same must not turn it on

    /** null = no workout. */
    void show(LiftView v,long now) {
        if(open(v) && (!open(view) || !v.workout.sessionId.equals(view.workout.sessionId)))sessionRoster=roster;
        if(view!=null && view.weightOn && (v==null || !v.weightOn))offAt=now;
        LiftView previous=view;
        view=v;
        LiftTurn t=v==null?null:dial(v);
        String a=t==null?"":t.lifter+"/"+t.movementId+"/"+t.side+"/"+t.rules.bar;
        String l=t==null || t.spec==null?"":t.id+"/"+v.weight+"/"+t.spec.ecc+"/"+t.spec.rom+"/"+t.spec.romMode+"/"+t.spec.spotter+"/"+t.spec.level+"/"+t.spec.base+"/"+t.spec.spring;
        // Snapshot even invisible changes (including away and back between two Bluetooth pictures).
        LoadSpec held=v==null || v.lift==null?null:v.lift.spec;
        if(previous==null || v==null || previous.workout!=v.workout || previous.token!=v.token
                || previous.stage!=v.stage || previous.weightOn!=v.weightOn || previous.mayTurnOn!=v.mayTurnOn
                || !java.util.Arrays.equals(previous.gone,v.gone) || !a.equals(aimed) || !l.equals(load)
                || held!=proven)generation++;
        proven=held;
        if(!a.equals(aimed)){if(!aimed.isEmpty())aimedAt=now;aimed=a;}
        if(!l.equals(load)){if(!load.isEmpty() && !own)loadAt=now;load=l;}
    }
    private static boolean open(LiftView v){return v!=null && v.stage!=Stage.FINISHED;}
    /** Whose number the dial shows: during a rest already the next one's. A floor exercise has none. */
    private static LiftTurn dial(LiftView v) {
        LiftTurn t=v.turn.kind==LiftTurn.Kind.REST?v.next:v.turn;
        return t!=null && t.onMachine()?t:null;
    }
    private static boolean here(LiftView v,int lifter){return v.gone==null || !v.gone[lifter];}
    private int bit(LiftView v,int lifter) {
        int w=lifter<0 || !here(v,lifter)?-1:sessionRoster.slot(v.workout,lifter);
        return w<0?0:1<<w;
    }
    private int people(LiftView v) {
        int bits=0;
        for(int i=0;i<v.workout.names.length;i++)bits|=bit(v,i);
        return bits;
    }
    private static boolean guest(LiftView v,LiftTurn t){return t.lifter>=0 && Guest.is(v.workout.uids[t.lifter]) && here(v,t.lifter);}
    private static boolean alone(LiftView v){int n=0;for(int i=0;i<v.workout.names.length;i++)if(here(v,i))n++;return n<2;}

    /** cap: the most this trainer gives now, tenths per arm. */
    Live picture(int cap,MusicNow music,long now) {
        Live l=new Live();
        if(this.cap!=cap){generation++;this.cap=cap;}
        l.generation=generation;l.sessionId=sessionId();
        l.phone=l.loaded=music.phone;l.playing=music.playing;l.title=music.title;l.artist=music.artist;
        LiftView v=view;
        if(!open(v))return l;
        LiftTurn t=dial(v);
        boolean stopped=v.stage==Stage.PAUSED;
        l.open=true;
        l.paused=stopped || v.stage==Stage.TROUBLE;
        l.lifting=v.stage==Stage.LIFTING;
        l.on=v.weightOn;
        l.people=people(v);
        if(!covered && t!=null && t==v.turn && v.mayTurnOn && !l.on && !l.paused && !guest(v,t) && !t.spring())
            l.eligible=bit(v,t.lifter);
        l.move=t!=null?t.name:v.turn.kind==LiftTurn.Kind.REST?"":v.turn.name;
        // A guest has no watch, and nobody else's may show that weight as its own. The watches know pounds only: of a spring they say on and off.
        if(t!=null && v.weight>0 && !guest(v,t) && !t.spring()) {
            int k=t.rules.bar?2:1;
            l.known=true;l.bar=k==2;l.mode=1;
            l.weight=v.weight/10.0;l.low=LoadSpec.MIN*k/10.0;l.high=cap*k/10.0;
            l.mayChange=v.mayChangeWeight;
        }
        if(t!=null && !alone(v))l.turn=bit(v,t.lifter);
        if(v.turn.kind==LiftTurn.Kind.REST && v.clockEndsMs>0 && (v.stage==Stage.REST || stopped)) {
            l.rest=v.token;l.frozen=stopped;l.restEnds=v.clockEndsMs;l.restLeft=Math.max(0,v.clockEndsMs-now);
        }
        return l;
    }

    /** {seconds 0/1, left 2..0, people} for a tap on the wrist, null = none. The seconds are felt with 3, 2 and 1 to go. */
    int[] cue(Cue c,LiftTurn t,long now) {
        LiftView v=view;
        if(!open(v) || t==null)return null;
        int who=t.lifter==LiftTurn.EVERYONE?people(v):bit(v,t.lifter);
        switch(c) {
            case TWO_LEFT:return new int[]{0,2,who};
            case ONE_LEFT:return new int[]{0,1,who};
            case GOAL:return t.rules==null || t.rules.goal==0?null:new int[]{0,0,who};      // a hold: its last second was felt already
            case TICK:
                long left=Math.round((v.clockEndsMs-now)/1000.0);
                return v.clockEndsMs==0 || left<1 || left>3?null:new int[]{1,(int)left-1,who};
            default:return null;
        }
    }

    private int lifter(LiftView v,int wearer) {
        if(wearer<0 || wearer>=WatchAssignments.SIZE)return -1;
        for(int i=0;i<v.workout.names.length;i++)if(here(v,i) && sessionRoster.slot(v.workout,i)==wearer)return i;
        return -1;
    }
    void heart(int wearer,int bpm,long wall,WatchLink.Owner o) {
        int lifter=open(view)?lifter(view,wearer):-1;
        if(lifter>=0 && o!=null)o.heart(lifter,wall,bpm);
    }

    /** Does it and says how it went, in the watch's own numbers. */
    int run(Command c,WatchLink.Owner o,Music music,long now) {
        if(c.what>=WatchPackets.MUSIC_PLAY && c.what<=WatchPackets.MUSIC_NEXT)return music.press(c.what)?WatchPackets.OK:WatchPackets.FAILED;
        if(c.what<WatchPackets.SET_WEIGHT || c.what>WatchPackets.END)return WatchPackets.UNKNOWN;
        LiftView v=view;
        int lifter=open(v) && o!=null?lifter(v,c.wearer):-1;
        if(lifter<0)return WatchPackets.NO_WORKOUT;
        if(c.what==WatchPackets.ENERGY) {
            if(c.value>0 && c.value<=5000)o.energy(lifter,c.value);
            return WatchPackets.OK;
        }
        if(c.what==WatchPackets.WEIGHT && c.value==0)return wish(o,LiftIntent.Kind.OFF,lifter,0,0);        // anybody, any time
        if(c.what==WatchPackets.END)return wish(o,LiftIntent.Kind.LEAVE,lifter,0,0);                       // the last one here ends the workout; every set is kept
        if(covered && (c.what==WatchPackets.SET_WEIGHT || c.on()))return WatchPackets.NOT_NOW;
        LiftTurn t=dial(v);
        if((c.what==WatchPackets.SET_WEIGHT || c.what==WatchPackets.WEIGHT) && t!=null && t.lifter>=0 && t.lifter!=lifter && here(v,t.lifter))
            return WatchPackets.PARTNERS_SET;
        if(c.what==WatchPackets.WEIGHT) {
            if(v.weightOn)return WatchPackets.OK;
            if(!v.mayTurnOn || now-aimedAt<SETTLE_MS || now-loadAt<SETTLE_MS || now-offAt<SETTLE_MS) {
                if(!v.mayTurnOn && !v.blocked.isEmpty())o.say(v.blocked);
                return WatchPackets.NOT_NOW;
            }
            return wish(o,LiftIntent.Kind.ON,lifter,v.token,0);
        }
        if(c.what==WatchPackets.SET_WEIGHT) {
            int tenths=t==null || t.spring()?0:(int)Math.round(c.value*5.0/(t.rules.bar?2:1));
            // The number was meant for what the wrist showed; right after a change it may be the one before.
            if(!v.mayChangeWeight || tenths<=0 || tenths>MOST || now-aimedAt<SETTLE_MS)return WatchPackets.NOT_NOW;
            own=true;
            try {return wish(o,LiftIntent.Kind.SET_WEIGHT,lifter,v.token,tenths);}
            finally {own=false;}
        }
        boolean partner=v.lifter>=0 && v.lifter!=lifter;
        if(c.what==WatchPackets.NEXT && partner)return WatchPackets.PARTNERS_SET;
        boolean trouble=v.stage==Stage.TROUBLE,stopped=v.stage==Stage.PAUSED;
        switch(c.what) {
            case WatchPackets.PAUSE:return wish(o,LiftIntent.Kind.PAUSE,lifter,0,0);
            case WatchPackets.RESUME:                                                 // after trouble somebody has to read the screen first
                if(trouble || !stopped)return trouble?WatchPackets.FAILED:WatchPackets.OK;
                int went=wish(o,LiftIntent.Kind.RESUME,lifter,0,0);
                return v.unread?WatchPackets.FAILED:went;                              // a pause does not get round that; the trainer says what to do
            case WatchPackets.NEXT:return trouble?WatchPackets.FAILED:wish(o,LiftIntent.Kind.NEXT,lifter,v.token,0);
            default:
                if(trouble)return WatchPackets.FAILED;
                boolean begun=v.weightOn || v.reps>0 || !v.turn.parts.isEmpty() || v.stage==Stage.LIFTING || v.stage==Stage.CLOCK;
                // During handover the last lifter can still go back to the set just left.
                if(partner && (begun || v.stage!=Stage.HANDOVER || guest(v,v.turn)))return WatchPackets.PARTNERS_SET;
                int answer=wish(o,LiftIntent.Kind.BACK,lifter,v.token,0);
                // Nothing of this turn has happened yet: back to its start would look like nothing. Go to the set before.
                return begun || answer!=WatchPackets.OK?answer:wish(o,LiftIntent.Kind.BACK,lifter,v.token,0);
        }
    }
    private static int wish(WatchLink.Owner o,LiftIntent.Kind k,int lifter,int token,int value) {
        return o.wish(new LiftIntent(k,LiftState.Who.WATCH,lifter,token,value,null))?WatchPackets.OK:WatchPackets.NOT_NOW;
    }
}
