package app.homegym;

import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import java.io.FileDescriptor;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Pattern;

/** What this app may do on this trainer: files/permit, one word=value per line. Only root writes it, and that is tools/commission.py, one
 *  checked stage at a time. The app reads it and nothing else: PermitTest looks for code that would do more. The folder belongs to the app, so
 *  what counts is who owns the file. Anything odd about it means no motor at all, never a guess. */
final class Permit {
    static final String NONE="none",DAMAGED="damaged";
    /** The user this app runs as cannot change it, so getFilesDir() is not asked: some of what depends on it is there before any Context. */
    static final String PATH="/data/data/"+BuildConfig.APPLICATION_ID+"/files/permit";
    static final int LONGEST=4096,SERVER=8744,MUSIC=8758;
    private static final Pattern HASH=Pattern.compile("[a-f0-9]{64}"),NONCE=Pattern.compile("[a-f0-9]{32}"),PORT=Pattern.compile("[1-9][0-9]{0,4}"),
            STAGE=Pattern.compile("watch|neutral|trial|full"),PACKAGES=Pattern.compile("(P(,P)*)?".replace("P","[A-Za-z]\\w*(\\.[A-Za-z]\\w*)+"));
    private static final String[] WORDS={"permit","unit","motor","enrollment","stage","server","music","others"};

    /** The stage, or NONE or DAMAGED: then nothing else in here means anything, and the ports are the usual ones. */
    final String word;
    /** unit: SHA-256 of the serial number. motor: of the motor service's file. enrollment: of which installation, "" for the first stage. */
    final String unit,motor,enrollment;
    final int server,music;
    /** Other training apps: while one of them is switched on, this one leaves the motor alone. */
    final String[] others;

    private Permit(String word){this(word,"","","",SERVER,MUSIC,"");}
    private Permit(String word,String unit,String motor,String enrollment,int server,int music,String others) {
        this.word=word;this.unit=unit;this.motor=motor;this.enrollment=enrollment;this.server=server;this.music=music;
        this.others=others.isEmpty()?new String[0]:others.split(",");
    }
    boolean valid(){return !NONE.equals(word) && !DAMAGED.equals(word);}
    /** What it asks for. Commissioning says what this installation gets. */
    String stage(){return valid()?word:"watch";}

    /** Read once by each process, at its start (GymApp). A new one counts after all of them were stopped: commission.py stops them before it puts
     *  the new one in its place, and once more after. */
    static Permit here(){return Here.READ;}
    private static final class Here {static final Permit READ=read(PATH);}

    static Permit read(String path) {
        FileDescriptor in=null;
        try {
            // No link is followed, and a pipe cannot make it wait. Everything after this is asked of the open file, so nobody can exchange it in between.
            in=Os.open(path,OsConstants.O_RDONLY|OsConstants.O_NOFOLLOW|OsConstants.O_NONBLOCK,0);
            StructStat s=Os.fstat(in);
            if(!trusted(s.st_mode,s.st_uid,s.st_size))return new Permit(DAMAGED);
            byte[] b=new byte[LONGEST+1];
            int n=0;
            for(int more;n<b.length && (more=Os.read(in,b,n,b.length-n))>0;)n+=more;
            return parse(b,n);
        } catch(ErrnoException e) {
            return new Permit(in==null && e.errno==OsConstants.ENOENT?NONE:DAMAGED);
        } catch(Exception unreadable) {
            return new Permit(DAMAGED);
        } finally {
            if(in!=null)try{Os.close(in);}catch(ErrnoException closed){}
        }
    }
    /** An ordinary file of root that nobody else can write. */
    static boolean trusted(int mode,int owner,long size) {
        return (mode&0170000)==0100000 && owner==0 && (mode&022)==0 && size>0 && size<=LONGEST;
    }
    /** All words once, no other, each with a value that makes sense, and a line end behind the last one: half a file never counts. */
    static Permit parse(byte[] raw,int length) {
        Permit damaged=new Permit(DAMAGED);
        if(length<=0 || length>LONGEST || raw[length-1]!='\n')return damaged;
        for(int i=0;i<length;i++)if(raw[i]!='\n' && (raw[i]<' ' || raw[i]>'~'))return damaged;
        Map<String,String> all=new HashMap<>();
        for(String line:new String(raw,0,length-1,StandardCharsets.US_ASCII).split("\n",-1)) {
            int at=line.indexOf('=');
            if(at<1 || all.put(line.substring(0,at),line.substring(at+1))!=null)return damaged;
        }
        if(all.size()!=WORDS.length)return damaged;
        for(String word:WORDS)if(!all.containsKey(word))return damaged;
        String stage=all.get("stage"),enrollment=all.get("enrollment"),others=all.get("others");
        int server=port(all.get("server")),music=port(all.get("music"));
        if(!"1".equals(all.get("permit")) || !HASH.matcher(all.get("unit")).matches() || !HASH.matcher(all.get("motor")).matches()
                || !STAGE.matcher(stage).matches() || !(NONCE.matcher(enrollment).matches() || enrollment.isEmpty() && "watch".equals(stage))
                || server==0 || music==0 || server==music || !PACKAGES.matcher(others).matches())return damaged;
        return new Permit(stage,all.get("unit"),all.get("motor"),enrollment,server,music,others);
    }
    private static int port(String s) {
        int n=PORT.matcher(s).matches()?Integer.parseInt(s):0;
        return n<=65535?n:0;
    }
}
