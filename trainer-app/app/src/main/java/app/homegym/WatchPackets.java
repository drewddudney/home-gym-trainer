package app.homegym;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

/** The bytes of the watch link, as the Home Gym watch and iPhone apps know them, and what the watches were told last.
 *  Keep the legacy layout until an introduced watch opts in. Pure Java, used by one thread. */
final class WatchPackets {
    /** Characteristics by their last digit. IN = the watch writes, OUT = it reads or is told. */
    static final int SERVICE=1,HEART_IN=2,STATE_OUT=3,LIVE_OUT=4,COMMAND_IN=5,TEXT_OUT=6,CUE_OUT=7,HELLO_IN=8;
    static final int SET_WEIGHT=1,WEIGHT=2,PAUSE=3,RESUME=4,BACK=5,NEXT=6,MUSIC_PLAY=7,MUSIC_PAUSE=8,MUSIC_BACK=9,MUSIC_NEXT=10,ENERGY=11,
            END=12;                                // from Home Gym 0.4.0 (76) on; older watches end only their own workout
    /** Answers to a command; the watch has a sentence for each. */
    static final int OK=0,NO_WORKOUT=0x80,NOT_NOW=0x81,FAILED=0x82,UNKNOWN=0x83,PARTNERS_SET=0x84;
    private static final int REST=1,FROZEN=2,MOVED_MS=500,WORDS=60;

    static UUID id(int digit){return UUID.fromString("c0de100"+digit+"-7269-6465-746f-676574686572");}
    /** The digit of one of our ids, 0 for every other. */
    static int digit(UUID id) {
        for(int d=SERVICE;d<=HELLO_IN;d++)if(id(d).equals(id))return d;
        return 0;
    }

    /** What the watches show, one picture for all of them. Weights as on our screen, a bar already doubled. */
    static final class Live {
        boolean open,paused,lifting,on,mayChange,known,bar,loaded,playing,phone;
        String sessionId;                         // local only, never transmitted
        int generation,eligible;                 // main-thread load revision and the wearer bit allowed to start it
        int people,turn,mode;                      // bits by wearer; mode 1 weight, 0 none
        double weight,low,high;                    // pounds
        String move="",title="",artist="";
        int rest;                                  // which rest is running, 0 = none
        boolean frozen;
        long restEnds,restLeft;                    // clock of now() while it counts, ms left while frozen
        /** Nothing a watch would see differs. */
        boolean same(Live o) {
            return o!=null && generation==o.generation && eligible==o.eligible && open==o.open && paused==o.paused && lifting==o.lifting && on==o.on && mayChange==o.mayChange && known==o.known
                    && bar==o.bar && loaded==o.loaded && playing==o.playing && phone==o.phone && people==o.people && turn==o.turn && mode==o.mode
                    && weight==o.weight && low==o.low && high==o.high && move.equals(o.move) && title.equals(o.title) && artist.equals(o.artist)
                    && rest==o.rest && frozen==o.frozen && (frozen || restEnds==o.restEnds);
        }
    }

    private byte[] state={2,0,0},live={3,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0},text={6,0,0};
    private String move="",title="",artist="";
    private int moves,songs,cues;                  // go up when the words change: the watch then reads them again
    private int rest,restFlags,rests;
    private long ends,left;

    /** Takes the new picture. Answers which of STATE_OUT and LIVE_OUT must be told, as 1<<digit. watches: bits of who is linked. */
    int put(Live v,int watches,long now) {
        int told=0;
        byte[] s={2,(byte)(v.open?1:0),(byte)v.people};
        if(!same(s,state)){state=s;told|=1<<STATE_OUT;}
        String m=words(v.open?v.move:""),t=words(v.title),a=words(v.artist);
        boolean moved=!m.equals(move),sung=!t.equals(title) || !a.equals(artist);
        if(moved){move=m;moves=(moves+1)&255;}
        if(sung){title=t;artist=a;songs=(songs+1)&255;}
        if(moved || sung) {
            byte[] w=(move+"\n"+title+"\n"+artist).getBytes(StandardCharsets.UTF_8);
            text=new byte[3+w.length];
            text[0]=6;text[1]=(byte)moves;text[2]=(byte)songs;
            System.arraycopy(w,0,text,3,w.length);
        }
        rest(v,now);
        int flags=(v.open?1:0)|(v.open && v.paused?2:0)|(v.lifting?4:0)|(v.on?8:0)|(v.mayChange?16:0)|(v.known?32:0)|(v.known && v.bar?64:0);
        int music=(v.loaded || v.playing?1:0)|(v.playing?2:0)|(v.phone?4:0);
        int w=v.known?halves(v.weight):0,low=v.known?halves(v.low):0,high=v.known?halves(v.high):0;
        byte[] l=fresh(new byte[]{3,(byte)flags,(byte)music,(byte)v.people,(byte)w,(byte)(w>>8),(byte)low,(byte)(low>>8),(byte)high,(byte)(high>>8),
                (byte)moves,(byte)songs,(byte)v.mode,(byte)(v.open?v.turn:0),(byte)watches,0,0,0,0},now);
        if(!sameButTime(l,live)){live=l;told|=1<<LIVE_OUT;}
        return told;
    }
    /** The watch counts the seconds itself. It hears of a rest that begins, ends, stops, goes on or was made longer. */
    private void rest(Live v,long now) {
        if(!v.open || v.rest==0){restFlags=0;rest=0;return;}
        if(v.rest!=rest || restFlags==0) {
            rest=v.rest;ends=v.frozen?now+v.restLeft:v.restEnds;left=Math.max(0,ends-now);rests=(rests+1)&255;
        } else if(!v.frozen && (restFlags&FROZEN)==0 && Math.abs(v.restEnds-ends)>MOVED_MS){ends=v.restEnds;rests=(rests+1)&255;}
        if(v.frozen && (restFlags&FROZEN)==0){left=Math.max(0,v.restLeft);rests=(rests+1)&255;}
        else if(!v.frozen && (restFlags&FROZEN)!=0){ends=v.restEnds;rests=(rests+1)&255;}
        restFlags=REST|(v.frozen?FROZEN:0);
    }
    /** The time left as it goes out, not as it was put in the queue. */
    private byte[] fresh(byte[] packet,long now) {
        long ms=restFlags==0?0:(restFlags&FROZEN)!=0?left:Math.max(0,ends-now);
        int tenths=(int)Math.min(65535,(ms+50)/100);
        packet[15]=(byte)restFlags;packet[16]=(byte)tenths;packet[17]=(byte)(tenths>>8);packet[18]=(byte)rests;
        return packet;
    }
    /** What a read of this characteristic answers and what is told, as of now. null = nothing to read there. */
    byte[] read(int digit,long now) {
        switch(digit) {
            case STATE_OUT:return state.clone();
            case LIVE_OUT:return fresh(live.clone(),now);
            case TEXT_OUT:return text.clone();
            case CUE_OUT:return new byte[]{5,0,0,0,0};
            default:return null;
        }
    }
    /** One tap on the wrist: left = 2, 1, 0 reps, or seconds, of these people. */
    byte[] cue(boolean seconds,int left,int people){return new byte[]{5,(byte)(seconds?1:0),(byte)left,(byte)people,(byte)++cues};}

    static int halves(double pounds){return Double.isNaN(pounds) || pounds<=0?0:(int)Math.min(65535,Math.round(pounds*2));}
    private static String words(String s) {
        String flat=s==null?"":s.replace('\n',' ').trim();
        return flat.length()>WORDS?flat.substring(0,WORDS):flat;
    }
    private static boolean same(byte[] a,byte[] b){return java.util.Arrays.equals(a,b);}
    private static boolean sameButTime(byte[] a,byte[] b) {
        for(int i=0;i<a.length;i++)if(a[i]!=b[i] && i!=16 && i!=17)return false;
        return true;
    }

    // Bit 7 of live flags offers v1. An introduced watch opts in on HELLO_IN: 08 01 wearer.
    static boolean optIn(byte[] b,int wearer){return b!=null && b.length==3 && b[0]==8 && b[1]==1 && b[2]==wearer;}

    // One ATT notification even at MTU 23. Only for a ready turn (no rest). Low is always
    // 5 lb per arm when known. Pack the four two-person masks/fields into spare bits.
    static byte[] challenge(byte[] live,int wearer,int generation,int serial,long nonce) {
        return java.nio.ByteBuffer.allocate(20).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                .put((byte)9).put(live[1]).put((byte)(live[2]|live[3]<<3|live[13]<<5|wearer<<7))
                .put((byte)(live[12]|live[14]<<2)).put(live,4,2).put(live,8,4)
                .put((byte)generation).put((byte)serial).putLong(nonce).array();
    }

    // ---- what a watch writes. null = not one of ours, or cut short

    static final class Command {
        final int what,wearer,value;
        final int generation,serial;
        final long nonce;
        boolean urgent(){return what==PAUSE || (what==WEIGHT && value==0);}
        boolean cancelsOn(){return urgent() || what==END;}
        boolean on(){return what==WEIGHT && value!=0;}
        Command(int what,int wearer,int value){this(what,wearer,value,-1,-1,0);}
        Command(int what,int wearer,int value,int generation,int serial,long nonce) {
            this.what=what;this.wearer=wearer;this.value=value;
            this.generation=generation;this.serial=serial;this.nonce=nonce;
        }
    }
    static Command command(byte[] b) {
        if(b==null || b.length<3)return null;
        if(b[0]==10 && b[1]==1 && b.length==13)
            return new Command(WEIGHT,b[2]&255,1,b[3]&255,b[4]&255,
                    java.nio.ByteBuffer.wrap(b).order(java.nio.ByteOrder.LITTLE_ENDIAN).getLong(5));
        if(b[0]!=4)return null;
        return new Command(b[1]&255,b[2]&255,b.length>=5?(b[3]&255)|(b[4]&255)<<8:b.length==4?b[3]&255:0);
    }
    /** {wearer, beats a minute} */
    static int[] heart(byte[] b){return b==null || b.length<3 || b[0]!=1?null:new int[]{b[1]&255,b[2]&255};}
    static final class Hello {
        final int wearer,kind;                     // kind 0 = a watch
        final String name;
        Hello(int wearer,int kind,String name){this.wearer=wearer;this.kind=kind;this.name=name;}
    }
    static Hello hello(byte[] b) {
        if(b==null || b.length<3 || b[0]!=7 || (b[1]&255)>=WatchAssignments.SIZE)return null;
        if(b.length>63 || (b[2]&255)>1)return null;
        String name=new String(b,3,b.length-3,StandardCharsets.UTF_8);
        for(int i=0;i<name.length();i++)if(Character.isISOControl(name.charAt(i)) || name.charAt(i)==0xfffd)return null;
        return new Hello(b[1]&255,b[2]&255,name.trim());
    }
}
