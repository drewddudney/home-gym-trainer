package app.homegym;

import android.annotation.SuppressLint;
import android.app.AlarmManager;
import android.app.Notification;
import android.app.PendingIntent;
import android.app.Service;
import android.content.*;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.os.*;
import android.os.Process;
import android.util.Log;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.TextView;
import org.json.JSONObject;
import java.io.*;
import java.util.UUID;

/** Second process with its own line to the motor. GuardPolicy decides, this class does it: weight off when the app is
 *  dead, hangs, or lets weight on that nobody asked for. The "watch" thread never waits for Android or for the motor
 *  service: that is done on the main thread and on "sender". */
public final class GuardService extends Service implements MotorBinder.Events {
    // from the app; the session is in arg1 (high) and arg2
    static final int OPEN=1,CLOSE=2,ASK=3,ACK=4;
    // to the app
    static final int ARMED=11,CLOSED=12,TRIPPED=13,REFUSED=14;
    static final String WHY="why",NOTICE="guardNotice";
    private static final String TAG="HomeGymGuard",MARKER="weight-session";
    private static final int TICK_MS=50,HOUSE_MS=1000,REOPEN_MS=20000,SENDER_MS=500;

    private final Handler ui=new Handler(Looper.getMainLooper());
    private HandlerThread thread;
    private Handler watch;
    private Messenger inbox;
    private MotorBinder motor;
    private File marker;
    private String boot="";
    private PendingIntent self;
    private PowerManager power;
    private PowerManager.WakeLock bright,flash;

    // "watch" thread
    private final GuardPolicy policy=new GuardPolicy();
    private GuardWire wire;
    private Messenger app;                                  // who opened the session
    private int appPid;
    private boolean writing,lit,alarmed,refused,wasRacking;
    private long toldTrip,openedMs=-REOPEN_MS,killed;
    private volatile Sender sender;
    private int stuck;

    // main thread of this process
    private TextView notice;
    private Sounds sounds;

    // ------------------------------------------------------------------ life

    @Override public void onCreate() {
        super.onCreate();
        front();
        power=(PowerManager)getSystemService(POWER_SERVICE);
        bright=power.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK,"homegym:weight");
        flash=power.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK|PowerManager.ACQUIRE_CAUSES_WAKEUP,"homegym:weight-off");
        bright.setReferenceCounted(false);flash.setReferenceCounted(false);
        self=PendingIntent.getService(this,0,new Intent(this,GuardService.class),PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
        marker=new File(getNoBackupFilesDir(),MARKER);
        boot=line(new File("/proc/sys/kernel/random/boot_id"));
        try{wire=new GuardWire(GuardClient.file(this),GuardWire.GUARD);}
        catch(IOException full){Log.e(TAG,"no wire",full);}           // never armed then, but it still takes weight off
        thread=new HandlerThread("watch",Process.THREAD_PRIORITY_URGENT_DISPLAY);thread.start();
        watch=new Handler(thread.getLooper());
        inbox=new Messenger(new Handler(thread.getLooper(),this::heard));
        MotorEndpoint endpoint=MotorEndpoint.here(this);
        motor=new MotorBinder(this,endpoint,getPackageName()+":guard",this);

        long[] left=wire==null?null:wire.read();
        int pid=left==null?0:(int)left[GuardWire.PID];
        boolean open=marker.exists(),sameBoot=line(marker).startsWith(boot+" ");
        policy.start(open,sameBoot,open && isApp(pid),HouseholdOut.blocker(this).isEmpty(),now());
        Log.i(TAG,"guard up, session left open: "+open);

        IntentFilter f=new IntentFilter(Intent.ACTION_SCREEN_OFF);
        f.addAction(Intent.ACTION_SCREEN_ON);f.addAction(Intent.ACTION_SHUTDOWN);f.addAction(Intent.ACTION_REBOOT);
        f.setPriority(IntentFilter.SYSTEM_HIGH_PRIORITY-1);
        registerReceiver(system,f);
        f=new IntentFilter(Intent.ACTION_PACKAGE_CHANGED);
        f.addAction(Intent.ACTION_PACKAGE_ADDED);f.addAction(Intent.ACTION_PACKAGE_REMOVED);f.addDataScheme("package");
        registerReceiver(system,f);
        if(endpoint.level()==Arming.Level.WATCH){stop();return;}  // an app that may only read has nothing to take off
        watch.post(tick);
        motor.open();
    }
    /** Android restarts it after a kill, with nobody asking: it may be the only one who knows that weight is on. */
    @Override public int onStartCommand(Intent i,int flags,int id){front();ui.removeCallbacks(house);ui.post(house);return START_STICKY;}
    @Override public IBinder onBind(Intent i){return inbox.getBinder();}
    @Override public void onDestroy() {
        unregisterReceiver(system);
        ui.removeCallbacksAndMessages(null);
        noAlarm();
        motor.close();
        thread.quit();
        hideNotice();
        bright.release();
        if(sounds!=null)sounds.close();
        Log.i(TAG,"guard ends");
        super.onDestroy();
    }
    /** The motor service exists on Android 6 only, which knows no kinds of foreground services. */
    @SuppressLint("ForegroundServiceType") private void front() {
        startForeground(1,new Notification.Builder(this).setSmallIcon(R.drawable.mark)
                .setContentTitle("Weight guard").setContentText("Takes the weight off if the app stops").build());
    }
    private static long now(){return SystemClock.elapsedRealtime();}

    // ------------------------------------------------------------------ main thread: Android's news

    private final BroadcastReceiver system=new BroadcastReceiver() {
        @Override public void onReceive(Context c,Intent i) {
            String a=String.valueOf(i.getAction());
            if(a.equals(Intent.ACTION_SCREEN_OFF))dark(true);
            else if(a.equals(Intent.ACTION_SCREEN_ON))dark(false);
            else if(a.equals(Intent.ACTION_SHUTDOWN) || a.equals(Intent.ACTION_REBOOT))watch.postAtFrontOfQueue(()->{policy.ending();step();});
            else {ui.removeCallbacks(house);house.run();}
        }
    };
    private void dark(boolean off){watch.postAtFrontOfQueue(()->{policy.dark(off);step();});}
    private final Runnable house=new Runnable() {
        @SuppressLint("ScheduleExactAlarm") @Override public void run() {
            // When app and guard are killed together Android 6 forgets to start the guard again, if it buries the app first.
            // So an alarm is always pending; Android allows none nearer than 5 s. While we live it never comes.
            ((AlarmManager)getSystemService(ALARM_SERVICE)).setExact(AlarmManager.ELAPSED_REALTIME_WAKEUP,now()+HOUSE_MS*4,self);
            boolean ok=HouseholdOut.blocker(GuardService.this).isEmpty();
            watch.post(()->policy.zero(ok));
            ui.postDelayed(this,HOUSE_MS);
        }
    };

    // ------------------------------------------------------------------ "watch" thread

    @Override public void up(){watch.post(()->policy.connected());}
    @Override public void down(){watch.post(()->{policy.link(0);step();});}
    @Override public void status(int s,long ms){watch.post(()->{policy.link(s);step();});}
    @Override public void message(String json,long ms) {
        watch.post(()->{
            try {
                JSONObject e=new JSONObject(json),b=e.optJSONObject("body");
                // The app announces a new setting before it sends it. Look there first, or its echo looks foreign.
                policy.app(wire==null?null:wire.read(),now());
                switch(e.optInt("msgtype")) {
                    case 4132:policy.sample(MotorSample.parse(e,ms));break;
                    case 4131:policy.echo(b==null?-1:LoadSpec.packed(b),now());break;
                    case 4137:if(b!=null && b.optInt("location",2)==2)policy.error();break;
                    case 4135:if(b!=null && b.optInt("connection_status")>=3)policy.error();break;
                    default:return;
                }
                step();
            } catch(org.json.JSONException damaged){Log.w(TAG,"unreadable message");}
        });
    }
    private final Runnable tick=new Runnable() {
        @Override public void run() {
            watch.postDelayed(this,TICK_MS);
            policy.app(wire==null?null:wire.read(),now());
            step();
        }
    };
    /** One look at everything. */
    private void step() {
        long now=now();
        if(policy.tick(now))send();
        if(policy.racking()!=wasRacking) {
            wasRacking=policy.racking();
            Log.i(TAG,(wasRacking?"weight off: ":"weight is off, after ")+(wasRacking?policy.cause()+" on="+policy.on():policy.sends()+" sent"));
            if(wasRacking && policy.on())light();
            if(!wasRacking && policy.session()==0)clear();
        }
        if(policy.tripped()!=toldTrip) {
            toldTrip=policy.tripped();
            Log.w(TAG,"TRIP "+policy.why());
            answer(TRIPPED,toldTrip);
        }
        if(policy.mayArm(now) && !writing)arm(policy.session());
        if(!policy.armed() && policy.session()!=0 && !policy.zero() && !refused){refused=true;answer(REFUSED,policy.session());}
        if(wire!=null)wire.put(GuardWire.ARMED,policy.seeing(now)?policy.session():0,GuardWire.STAMP_MS,now,GuardWire.TRIPPED,policy.tripped(),
                GuardWire.REASON,policy.why().ordinal(),GuardWire.RACKED_MS,policy.provenMs(),GuardWire.PID,Process.myPid());
        if(policy.mustKill(now) && killed!=policy.tripped()) {
            killed=policy.tripped();
            Log.w(TAG,"the app hangs");
            if(isApp(appPid))Process.killProcess(appPid);
        }
        if(now-openedMs>=REOPEN_MS && policy.reopen(now)){        // asked only then: it says yes once, and a second end soon after the first must not be forgotten
            openedMs=now;reopen(policy.wasOn());
        }
        if(policy.awake()!=lit){lit=!lit;ui.post(lit?bright::acquire:bright::release);}
        if(policy.alarm(now)!=alarmed){alarmed=!alarmed;ui.post(alarmed?this::showNotice:this::hideNotice);}
        if(policy.closed(now))close();
        else if(policy.idle() && app==null)stop();
    }
    /** On disk before the first weight, so that it is still known after a crash or a reboot. */
    private void arm(long session) {
        writing=true;
        ui.post(()->{
            boolean ok=true;
            try(FileOutputStream out=new FileOutputStream(marker)) {
                out.write((boot+" "+session+"\n").getBytes("UTF-8"));out.getFD().sync();
            } catch(IOException full){ok=false;Log.e(TAG,"marker",full);}
            boolean done=ok;
            watch.post(()->{writing=false;if(done)armed(session);});
        });
    }
    private void armed(long session) {
        policy.arm(session,now());
        if(!policy.armed())return;
        refused=false;
        Log.i(TAG,"armed");
        step();
        answer(ARMED,session);
    }
    private void close() {
        long session=policy.session();
        if(policy.proven())clear();
        policy.done();
        Log.i(TAG,"closed, weight is off: "+policy.proven());
        answer(CLOSED,session);
        app=null;
        stop();
    }
    private void clear(){ui.post(()->{if(marker.exists() && !marker.delete())Log.e(TAG,"marker stays");});}
    /** It stays while the app holds it. */
    private void stop(){ui.post(()->{ui.removeCallbacks(house);noAlarm();stopForeground(true);stopSelf();});}
    private void noAlarm(){((AlarmManager)getSystemService(ALARM_SERVICE)).cancel(self);}

    /** From the app. */
    private boolean heard(Message m) {
        if(m.sendingUid!=Process.myUid())return true;
        long session=(long)m.arg1<<32|(m.arg2&0xffffffffL);
        long[] v=wire==null?null:wire.read();
        switch(m.what) {
            case OPEN:
                if(session==policy.tripped()){answer(m.replyTo,TRIPPED,session);break;}
                if(session!=policy.session() || app==null) {
                    app=m.replyTo;refused=false;
                    ui.post(()->startService(new Intent(this,GuardService.class)));    // must outlive the app, also right after a goodbye
                    appPid=v==null?0:(int)v[GuardWire.PID];
                    try{app.getBinder().linkToDeath(()->watch.postAtFrontOfQueue(()->gone(session)),0);}
                    catch(RemoteException dead){app=null;break;}
                }
                policy.open(session,line(marker).equals(boot+" "+session),now());
                if(policy.armed())answer(ARMED,session);
                break;
            case CLOSE:app=m.replyTo;policy.close(session,now());break;
            case ASK:Log.w(TAG,"the app asks for weight-off");policy.ask(session);break;
            case ACK:policy.acknowledge(session);break;
            default:return true;
        }
        policy.app(v,now());
        step();
        return true;
    }
    private void gone(long session) {
        if(session==policy.session() || session==policy.tripped())Log.w(TAG,"the app is gone");
        policy.appGone(session,now());
        if(session==policy.session() || policy.session()==0)app=null;
        step();
    }
    private void answer(int what,long session){answer(app,what,session);}
    private void answer(Messenger to,int what,long session) {
        if(to==null)return;
        Message m=Message.obtain(null,what,(int)(session>>>32),(int)session);
        if(what==TRIPPED){Bundle b=new Bundle();b.putInt(WHY,policy.why().ordinal());m.setData(b);}
        try{to.send(m);}catch(RemoteException dead){}
    }
    private boolean isApp(int pid){return pid>0 && pid!=Process.myPid() && line(new File("/proc/"+pid+"/cmdline")).equals(getPackageName());}
    /** First line, cut at the first zero byte. "" when there is none. */
    private static String line(File f) {
        try(FileInputStream in=new FileInputStream(f)) {
            byte[] b=new byte[200];
            int n=in.read(b),end=0;
            while(end<n && b[end]!=0 && b[end]!='\n')end++;
            return new String(b,0,end,"UTF-8");
        } catch(IOException none){return "";}
    }

    // ------------------------------------------------------------------ weight off

    /** Only this waits for the motor service. When the service hangs a fresh one takes over, three at most. */
    private final class Sender extends Thread {
        private boolean wanted;
        volatile long since;                                // 0 = free
        Sender(){super("sender");}
        synchronized void go(){wanted=true;notify();}
        @Override public void run() {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY);
            for(;;) {
                synchronized(this) {
                    while(!wanted && sender==this)try{wait(1000);}catch(InterruptedException again){}
                    if(!wanted)return;
                    wanted=false;since=now();
                }
                if(!motor.send(MotorMessages.RACK))Log.w(TAG,"weight-off not taken");
                since=0;
                if(sender!=this){watch.post(()->stuck--);return;}
            }
        }
    }
    private void send() {
        Sender s=sender;
        if(s==null || (s.since>0 && now()-s.since>SENDER_MS && stuck<2)) {
            if(s!=null)stuck++;
            sender=s=new Sender();
            s.start();
        }
        s.go();
    }

    // ------------------------------------------------------------------ main thread: what people see

    private void light(){ui.post(()->flash.acquire(3000));}
    private void reopen(boolean wasOn) {
        Log.w(TAG,"opens the app again");
        ui.post(()->startActivity(new Intent(this,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(NOTICE,wasOn?"Weight was turned off because the app stopped. Your sets are saved.":"The app stopped. Your sets are saved.")));
    }
    /** On top of everything, also when the app hangs. Android 6 needs no permission for this kind of window. */
    @SuppressWarnings("deprecation") private void showNotice() {
        if(notice!=null)return;
        Log.e(TAG,"weight may still be on");
        TextView t=new TextView(this);
        t.setText(LiftState.STILL_ON);t.setTextSize(44);t.setTextColor(Color.WHITE);t.setGravity(Gravity.CENTER);
        t.setBackgroundColor(0xffb00020);t.setPadding(80,80,80,80);
        WindowManager.LayoutParams p=new WindowManager.LayoutParams(-1,-1,WindowManager.LayoutParams.TYPE_TOAST,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE|WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                |WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN|WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                |WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON|WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED,PixelFormat.OPAQUE);
        p.setTitle("Weight may still be on");
        try{((WindowManager)getSystemService(WINDOW_SERVICE)).addView(t,p);notice=t;}
        catch(RuntimeException refused){Log.e(TAG,"notice",refused);}
        siren.run();
    }
    private final Runnable siren=new Runnable() {
        @Override public void run() {
            if(sounds==null)sounds=new Sounds(GuardService.this);
            sounds.play(Cue.ALARM);
            ui.postDelayed(this,3000);
        }
    };
    private void hideNotice() {
        ui.removeCallbacks(siren);
        if(notice!=null)((WindowManager)getSystemService(WINDOW_SERVICE)).removeView(notice);
        notice=null;
    }
}
