package app.homegym;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.*;
import android.os.Build;
import java.io.File;
import java.io.FileInputStream;
import java.security.MessageDigest;

/** The one motor service this device may talk to, and how much the permit lets this installation do there. Never looks for another. */
enum MotorEndpoint {
    SIMULATOR("local.locallift.pc.mcb.simulator","local.locallift.pc.mcb.simulator.SimulatedMcbService","local.locallift.pc.ACTION_BIND_MCB"),
    TRAINER("com.riptlabs.mcb.service","com.riptlabs.common.mcb.RiptMcbService",null),
    NONE(null,null,null);

    // The simulator must be signed with the key of this app: both come out of the same build. The real service is pinned by its exact file.
    /** SharedPreferences "setup", int, tenths of a pound per arm. Raised by the owner in Local Settings. */
    static final String CAP="weightCap";

    private static volatile MotorEndpoint chosen;
    private static volatile String stage="watch";
    private static volatile boolean changed;
    private static volatile String checked;
    private final String pkg,cls,action;
    MotorEndpoint(String pkg,String cls,String action){this.pkg=pkg;this.cls=cls;this.action=action;}

    static MotorEndpoint here(Context c) {
        MotorEndpoint e=chosen;
        if(e==null) {
            e=pick(Build.HARDWARE,Build.VERSION.SDK_INT,Build.SERIAL,Permit.here().unit);
            if(e==TRAINER)stage=Commissioning.effective(Permit.here(),Commissioning.enrollment(c),BuildConfig.DEBUG);
            chosen=e;
        }
        return e;
    }
    /** unit: from the permit, "" without one. Then no trainer is ours. */
    static MotorEndpoint pick(String hardware,int sdk,String serial,String unit) {
        if("ranchu".equals(hardware) || "goldfish".equals(hardware))return SIMULATOR;
        try {
            if(trainer(hardware,sdk) && serial!=null && unit.equals(hex(sha().digest(serial.getBytes("UTF-8")))))
                return TRAINER;
        } catch(Exception impossible){}
        return NONE;
    }
    /** The kind of trainer this app knows, set up or not. */
    static boolean trainer(){return trainer(Build.HARDWARE,Build.VERSION.SDK_INT);}
    private static boolean trainer(String hardware,int sdk){return "mt8163".equals(hardware) && sdk==23;}
    /** What this installation may do on the trainer: watch, neutral, trial or full. */
    static String stage(){return changed?"watch":stage;}
    /** Its motor service turned out to be another file than the one the permit names. Until every process starts anew nothing is sent any more. */
    static boolean changed(){return changed;}
    ComponentName service(){return this==NONE?null:new ComponentName(pkg,cls);}
    /** Bind action. null: the real service is bound by component alone. */
    String action(){return action;}
    Arming.Level level(){return level(stage());}
    Arming.Level level(String stage) {
        if(this==SIMULATOR)return Arming.Level.FULL;
        if(this==TRAINER && ("full".equals(stage) || "trial".equals(stage)))return Arming.Level.FULL;
        if(this==TRAINER && "neutral".equals(stage))return Arming.Level.NEUTRAL;
        return Arming.Level.WATCH;
    }
    /** Highest LoadSpec.peak() the owner allows. */
    int cap(Context c) {
        if(this==NONE || (this==TRAINER && !"full".equals(stage())))return LoadSpec.MIN;
        return clamp(WeightLimit.reset(c)?LoadSpec.MIN:c.getSharedPreferences("setup",Context.MODE_PRIVATE).getInt(CAP,first()));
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
            if(!Permit.here().motor.equals(hex(sha.digest()))){changed=true;throw new SecurityException("Motor service");}
        }
        checked=now;
        return app.uid;
    }
    static MessageDigest sha() throws Exception {return MessageDigest.getInstance("SHA-256");}
    static String hex(byte[] data) {
        StringBuilder s=new StringBuilder(data.length*2);
        for(byte b:data)s.append(Integer.toHexString(256+(b&255)).substring(1));
        return s.toString();
    }
}
