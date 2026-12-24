package app.homegym;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.*;
import android.os.Build;
import java.io.File;
import java.io.FileInputStream;
import java.security.MessageDigest;

/** The one motor service this device may talk to, and how much this build may do there. Never looks for another. */
enum MotorEndpoint {
    SIMULATOR("local.locallift.pc.mcb.simulator","local.locallift.pc.mcb.simulator.SimulatedMcbService","local.locallift.pc.ACTION_BIND_MCB"),
    TRAINER("com.riptlabs.mcb.service","com.riptlabs.common.mcb.RiptMcbService",null),
    NONE(null,null,null);

    // The simulator must be signed with the key of this app: both come out of the same build. The real service is pinned by its exact file.
    private static final String TRAINER_FILE=BuildConfig.MOTOR_PIN;
    private static final String TRAINER_UNIT=BuildConfig.UNIT_PIN;
    /** SharedPreferences "setup", int, tenths of a pound per arm. Raised by the owner in Local Settings. */
    static final String CAP="weightCap";

    private static volatile MotorEndpoint chosen;
    private static String installedLevel="watch";
    private static volatile String checked;
    private final String pkg,cls,action;
    MotorEndpoint(String pkg,String cls,String action){this.pkg=pkg;this.cls=cls;this.action=action;}

    static MotorEndpoint here(Context c) {
        MotorEndpoint e=chosen;
        if(e==null) {
            e=pick(Build.HARDWARE,Build.VERSION.SDK_INT,Build.SERIAL);
            if(e==TRAINER)installedLevel=Commissioning.effective(c,BuildConfig.MOTOR_LEVEL);
            chosen=e;
        }
        return e;
    }
    static MotorEndpoint pick(String hardware,int sdk,String serial) {
        if("ranchu".equals(hardware) || "goldfish".equals(hardware))return SIMULATOR;
        try {
            if("mt8163".equals(hardware) && sdk==23 && serial!=null && TRAINER_UNIT.equals(hex(sha().digest(serial.getBytes("UTF-8")))))
                return TRAINER;
        } catch(Exception impossible){}
        return NONE;
    }
    ComponentName service(){return this==NONE?null:new ComponentName(pkg,cls);}
    /** Bind action. null: the real service is bound by component alone. */
    String action(){return action;}
    Arming.Level level(){return level(installedLevel);}
    Arming.Level level(String build) {
        if(this==SIMULATOR)return Arming.Level.FULL;
        if(this==TRAINER && ("full".equals(build) || "trial".equals(build)))return Arming.Level.FULL;
        if(this==TRAINER && "neutral".equals(build))return Arming.Level.NEUTRAL;
        return Arming.Level.WATCH;
    }
    /** Highest LoadSpec.peak() the owner allows. */
    int cap(Context c) {
        if(this==NONE || (this==TRAINER && !"full".equals(installedLevel)))return LoadSpec.MIN;
        return clamp(c.getSharedPreferences("setup",Context.MODE_PRIVATE).getInt(CAP,first()));
    }
    /** Until the owner has chosen one. */
    int first(){return this==SIMULATOR?LoadSpec.MAX:LoadSpec.MIN;}
    static int clamp(int tenths){return Math.max(LoadSpec.MIN,Math.min(LoadSpec.MAX,tenths))/5*5;}

    /** Uid of the genuine service, or an exception. Reads the whole file once per process: never on the screen thread. */
    int verify(Context c) throws Exception {
        if(this==NONE)throw new SecurityException("No motor service here");
        PackageManager pm=c.getPackageManager();
        ServiceInfo info=pm.getServiceInfo(service(),0);
        ApplicationInfo app=info.applicationInfo;
        if(!info.exported || !info.enabled || !app.enabled || !pkg.equals(app.packageName) || !cls.equals(info.name)
                || (app.splitSourceDirs!=null && app.splitSourceDirs.length!=0))throw new SecurityException("Motor service");
        File file=new File(app.sourceDir);
        String now=app.uid+" "+file+" "+file.length()+" "+file.lastModified();
        if(now.equals(checked))return app.uid;
        MessageDigest sha=sha();
        if(this==SIMULATOR) {
            if(pm.checkSignatures(c.getPackageName(),pkg)!=PackageManager.SIGNATURE_MATCH)throw new SecurityException("Motor service");
        } else {
            try(FileInputStream in=new FileInputStream(file)) {
                byte[] buffer=new byte[65536];
                for(int n;(n=in.read(buffer))!=-1;)sha.update(buffer,0,n);
            }
            if(!TRAINER_FILE.equals(hex(sha.digest())))throw new SecurityException("Motor service");
        }
        checked=now;
        return app.uid;
    }
    private static MessageDigest sha() throws Exception {return MessageDigest.getInstance("SHA-256");}
    private static String hex(byte[] data) {
        StringBuilder s=new StringBuilder(data.length*2);
        for(byte b:data)s.append(Integer.toHexString(256+(b&255)).substring(1));
        return s.toString();
    }
}
