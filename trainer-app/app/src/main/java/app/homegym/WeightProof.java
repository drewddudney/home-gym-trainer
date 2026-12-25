package app.homegym;

import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.*;
import android.util.Log;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.*;
import java.util.Locale;

/** Tells whoever changes apps on the trainer (tools/commission.py or tools/device/helper.sh, as root) whether the weight is off: looks at the
 *  readings for a second, writes one line to files/weight-proof, ends. It never sends anything, and it runs in its own
 *  process, so it also answers when the app hangs. Not exported: only root and this app can start it. */
public final class WeightProof extends Service implements MotorBinder.Events {
    static final String FILE="weight-proof",ASK="ask";
    private static final int LOOK_MS=1200,PATIENCE_MS=6000,TICK_MS=50;

    /** What the readings of one look say. Pure. */
    static final class Look {
        static final int ENOUGH=25,LONG_MS=900,GAP_MS=300;
        private final LoadTurn.Clock clock=new LoadTurn.Clock();
        int link=-1,all,racked;
        long first,last,gap;
        boolean docked;
        double base;
        void sample(MotorSample s) {
            if(!clock.fresh(s))return;                     // a repeated reading proves nothing
            if(all++==0)first=s.receivedMs;else gap=Math.max(gap,s.receivedMs-last);
            last=s.receivedMs;
            if(s.racked)racked++;
            docked=s.docked;base=s.base;
        }
        /** ON: at least one reading showed weight. OFF: a second of steady readings without any. UNKNOWN: everything else. */
        String verdict(long now) {
            if(racked<all)return "ON";
            return link==1 && all>=ENOUGH && last-first>=LONG_MS && gap<=GAP_MS && now-last<=GAP_MS?"OFF":"UNKNOWN";
        }
    }
    /** ok: both important threads of the app moved between the two looks. quiet: it does not hold the motor. */
    static String app(long[] then,long[] now,long at) {
        if(then==null || now==null || now[GuardWire.EPOCH]==0)return "quiet";
        boolean moved=now[GuardWire.UI_MS]>then[GuardWire.UI_MS] && now[GuardWire.WORK_MS]>then[GuardWire.WORK_MS];
        return moved && young(now[GuardWire.UI_MS],at,GuardPolicy.UI_MS) && young(now[GuardWire.WORK_MS],at,GuardPolicy.WORK_MS)?"ok":"quiet";
    }
    static String guard(long[] app,long[] guard,long at) {
        boolean armed=app!=null && guard!=null && app[GuardWire.EPOCH]!=0 && guard[GuardWire.ARMED]==app[GuardWire.EPOCH]
                && guard[GuardWire.TRIPPED]!=app[GuardWire.EPOCH] && young(guard[GuardWire.STAMP_MS],at,1000);
        return armed?"armed":"no";
    }
    /** After a restart of the tablet old stamps lie in the future. */
    private static boolean young(long stamp,long now,long most){return stamp<=now && now-stamp<=most;}

    private final Handler main=new Handler(Looper.getMainLooper());
    private MotorBinder motor;
    private Look look;
    private String asked="";
    private long began;
    private long[] appThen;

    @Override public IBinder onBind(Intent i){return null;}
    @Override public int onStartCommand(Intent i,int flags,int id) {
        String who=i==null?null:i.getStringExtra(ASK);
        if(who==null || !who.matches("[A-Za-z0-9-]{1,64}")){if(look==null)stopSelf();return START_NOT_STICKY;}
        asked=who;began=now();look=new Look();appThen=wire(GuardWire.MAIN);
        main.removeCallbacks(tick);
        if(motor!=null)motor.close();
        motor=new MotorBinder(this,MotorEndpoint.here(this),getPackageName()+":proof",this);
        motor.open();
        main.post(tick);
        return START_NOT_STICKY;
    }
    @Override public void onDestroy() {
        main.removeCallbacksAndMessages(null);
        if(motor!=null)motor.close();
        super.onDestroy();
    }
    private static long now(){return SystemClock.elapsedRealtime();}

    @Override public void up(){}
    @Override public void down(){status(0,0);}
    @Override public void status(int s,long ms){main.post(()->{if(look!=null)look.link=s;});}
    @Override public void message(String json,long ms) {
        if(!json.contains("4132"))return;
        main.post(()->{
            if(look==null)return;
            try {
                JSONObject e=new JSONObject(json);
                if(e.getInt("msgtype")==4132)look.sample(MotorSample.parse(e,ms));
            } catch(JSONException damaged){Log.w("HomeGymProof","unreadable message");}
        });
    }
    private final Runnable tick=new Runnable() {
        @Override public void run() {
            long now=now();
            boolean on=look.racked<look.all,seen=look.all>0 && now-look.first>=LOOK_MS;
            if(on || seen || now-began>=PATIENCE_MS)done(now);else main.postDelayed(this,TICK_MS);
        }
    };
    private void done(long now) {
        MotorEndpoint here=MotorEndpoint.here(this);
        long[] app=wire(GuardWire.MAIN),guard=wire(GuardWire.GUARD);
        String line=String.format(Locale.US,"ask=%s up=%d level=%s cap=%d link=%d readings=%d racked=%d ms=%d gap=%d docked=%d base=%.1f app=%s guard=%s %s permit=%s verdict=%s",
                asked,now,here.level(),here.cap(this),look.link,look.all,look.racked,look.last-look.first,look.gap,look.docked?1:0,look.base,
                app(appThen,app,now),guard(app,guard,now),installed(this),Permit.here().word,look.verdict(now));
        look=null;
        Log.i("HomeGymProof",line);
        File to=new File(getFilesDir(),FILE),fresh=new File(getFilesDir(),FILE+".new");
        try(FileOutputStream out=new FileOutputStream(fresh)){out.write((line+"\n").getBytes("US-ASCII"));}
        catch(IOException full){Log.e("HomeGymProof","not written",full);fresh.delete();stopSelf();return;}
        if(!fresh.renameTo(to))Log.e("HomeGymProof","not renamed");
        stopSelf();
    }
    /** What Android has here: the version, and the SHA-256 of the certificate it is signed with, "none" when it cannot be named. The tools
     *  compare both with what they know. */
    @SuppressWarnings("deprecation") @android.annotation.SuppressLint("PackageManagerGetSignatures")   // the newer way is not in Android 6
    private static String installed(Context c) {
        try {
            android.content.pm.PackageInfo me=c.getPackageManager().getPackageInfo(c.getPackageName(),android.content.pm.PackageManager.GET_SIGNATURES);
            android.content.pm.Signature[] all=me.signatures;
            return "code="+me.versionCode+" key="+(all==null || all.length!=1?"none":MotorEndpoint.hex(MotorEndpoint.sha().digest(all[0].toByteArray())));
        } catch(Exception unknown){return "code=0 key=none";}
    }
    /** What one side wrote last. Reads only, and makes no file of its own. */
    private long[] wire(int side) {
        File f=GuardClient.file(this);
        if(f.length()==0)return null;
        try{return new GuardWire(f,side==GuardWire.MAIN?GuardWire.GUARD:GuardWire.MAIN).read();}
        catch(IOException gone){return null;}
    }
}
