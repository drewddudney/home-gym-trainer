package app.homegym;

import android.content.Context;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.UUID;

/** A permit given to an earlier installation must never arm on a fresh install.
 * This nonce is created only on a read-only launch. All processes read the same file.
 * No update or normal shutdown rewrites it. */
final class Commissioning {
    private static final String FILE="watch-enrollment";
    private static final String GO_ON=" Go on at your computer with TRAINER.md.";
    private Commissioning() {}

    static void begin(Context c) {
        if(BuildConfig.DEBUG || !"watch".equals(Permit.here().word)
                || MotorEndpoint.here(c)!=MotorEndpoint.TRAINER)return;
        File f=new File(c.getFilesDir(),FILE);
        if(f.exists())return;
        File tmp=new File(c.getFilesDir(),FILE+".new");
        try(FileOutputStream out=new FileOutputStream(tmp)) {
            out.write(UUID.randomUUID().toString().replace("-","").getBytes("US-ASCII"));
            out.getFD().sync();
        } catch(Exception failed){return;}
        tmp.renameTo(f);
    }

    /** "" when there is none, or it is not one. */
    static String enrollment(Context c) {
        try(FileInputStream in=new FileInputStream(new File(c.getFilesDir(),FILE))) {
            byte[] b=new byte[33];
            if(in.read(b)==32 && in.read()==-1) {
                String nonce=new String(b,0,32,"US-ASCII");
                if(nonce.matches("[a-f0-9]{32}"))return nonce;
            }
        } catch(Exception missing){ /* Missing, unreadable and truncated files all lock. */ }
        return "";
    }
    /** The debug build has tools that make faults: it never goes past reading. */
    static String effective(Permit p,String enrollment,boolean debug) {
        return debug?"watch":checked(p.stage(),p.enrollment,enrollment);
    }

    static String checked(String request,String expected,String actual) {
        if(!actual.matches("[a-f0-9]{32}") || !actual.equals(expected))return "watch";
        return "neutral".equals(request) || "trial".equals(request) || "full".equals(request)?request:"watch";
    }

    /** Why this trainer gives no weight yet, and where that is changed: for the first page, and wherever somebody wants to lift. "" when it does,
     *  and on every other device. */
    static String locked(Context c) {
        if(!MotorEndpoint.trainer())return "";
        MotorEndpoint here=MotorEndpoint.here(c);
        return locked(Permit.here(),here==MotorEndpoint.TRAINER,MotorEndpoint.changed(),MotorEndpoint.stage(),BuildConfig.DEBUG);
    }
    /** For the first page. */
    static String notice(Context c) {
        String locked=locked(c);
        return locked.isEmpty() && MotorEndpoint.trainer() && "trial".equals(MotorEndpoint.stage())?"So far the app gives 5 lb at most."+GO_ON:locked;
    }
    static String locked(Permit p,boolean mine,boolean changed,String stage,boolean debug) {
        if(Permit.NONE.equals(p.word))return "This trainer is not set up yet, so the app leaves the motor alone."+GO_ON;
        if(!p.valid())return "What this app may do here cannot be read, so it leaves the motor alone."+GO_ON;
        if(!mine)return "The app was set up for another trainer, so it leaves the motor alone."+GO_ON;
        if(changed)return "The trainer\u2019s motor service is not the one this app was set up with, so it leaves the motor alone."+GO_ON;
        if(debug)return "This is a debug build. It only reads the trainer.";
        if(!p.word.equals(stage))return "The app was installed again since it was set up, so weight stays locked."+GO_ON;
        if("watch".equals(stage))return "So far the app only reads the trainer."+GO_ON;
        return "neutral".equals(stage)?"So far the app never turns weight on."+GO_ON:"";
    }
}
