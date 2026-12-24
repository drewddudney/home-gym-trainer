package app.homegym;

import android.content.Context;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.UUID;

/** A release approved for an earlier installation must never arm on a fresh install.
 * This nonce is created only on a read-only launch. All processes read the same file.
 * No update or normal shutdown rewrites it. */
final class Commissioning {
    private static final String FILE="watch-enrollment";
    private Commissioning() {}

    static void begin(Context c) {
        if(BuildConfig.DEBUG || !"watch".equals(BuildConfig.MOTOR_LEVEL)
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

    static String effective(Context c,String requested) {
        if(BuildConfig.DEBUG || "watch".equals(requested))return "watch";
        try(FileInputStream in=new FileInputStream(new File(c.getFilesDir(),FILE))) {
            byte[] b=new byte[33];
            if(in.read(b)==32 && in.read()==-1)
                return checked(requested,BuildConfig.ENROLLMENT,new String(b,0,32,"US-ASCII"));
        } catch(Exception missing){ /* Missing, unreadable and truncated files all lock. */ }
        return "watch";
    }

    static String checked(String request,String expected,String actual) {
        if(!actual.matches("[a-f0-9]{32}") || !actual.equals(expected))return "watch";
        return "neutral".equals(request) || "trial".equals(request) || "full".equals(request)?request:"watch";
    }
}
