package app.homegym;

import android.content.*;
import android.os.*;
import android.os.Process;
import android.util.Log;
import java.io.File;
import java.io.IOException;
import java.security.SecureRandom;

/** The app's end of the guard, a second process that takes the weight off when this one cannot. One object per process.
 *  Starts the guard, keeps it, and starts it again when it dies; the session goes on then. */
final class GuardClient {
    /** Any thread. */
    interface Listener {
        /** Now, and again after the guard was restarted. */
        void armed();
        /** The guard died (it is started again by itself) or refuses for the reason given. Ask ready(). */
        void lost(String why);
        /** The weight is being taken off by the guard and this session is over. open() begins a new one. */
        void tripped(String reason);
    }
    private static final String TAG="HomeGymGuard";
    private static final int FRESH_MS=1000,AGAIN_MS=2500;
    private static volatile GuardClient latest;

    private final Context app;
    private final Listener listener;
    private final GuardWire wire;
    private final Handler work;                             // connecting and the guard's answers
    private final Messenger answers;
    private final SecureRandom random=new SecureRandom();
    private volatile long session;                          // 0 = none wanted
    private volatile boolean closing;
    private volatile Messenger guard;
    private boolean bound,died;                             // work thread
    private int tries;
    private volatile long dead;                             // session the guard has ended, not yet acknowledged
    private volatile boolean uiSaw,workSaw;
    private long told=-1,changes,toldSpec;

    GuardClient(Context c,Listener l) {
        app=c.getApplicationContext()==null?c:c.getApplicationContext();listener=l;
        GuardWire w=null;
        try{w=new GuardWire(file(app),GuardWire.MAIN);}
        catch(IOException full){Log.e(TAG,"no wire",full);}
        wire=w;                                             // null: never ready, so never any weight
        HandlerThread t=new HandlerThread("guard-link",Process.THREAD_PRIORITY_DISPLAY);t.start();
        work=new Handler(t.getLooper(),this::answer);
        answers=new Messenger(work);
    }
    static File file(Context c){return new File(c.getNoBackupFilesDir(),"guard-wire");}
    private static long now(){return SystemClock.elapsedRealtime();}

    /** A new session. armed() follows as soon as the guard sees weight-off itself. */
    synchronized void open() {
        if(wire==null)return;
        long s;
        do s=random.nextLong()>>>1;while(s==0);
        closing=false;session=s;latest=this;told=-1;
        // No stamps here: only the threads themselves may say that they run.
        wire.put(GuardWire.EPOCH,s,GuardWire.TOKEN,0,GuardWire.ALLOW,0,GuardWire.BASE,LoadSpec.MIN,GuardWire.SPEC,LoadSpec.NEUTRAL.packed(),
                GuardWire.PID,Process.myPid(),GuardWire.CHANGES,++changes);
        work.post(()->{if(guard==null)start();else{keep();present();}});
    }
    /** The guard lets go only after it has seen weight-off itself. */
    synchronized void close() {
        if(session==0 || closing)return;
        closing=true;dead=0;
        allow(0,LoadSpec.NEUTRAL,false);
        work.post(()->{if(guard!=null)present();});
    }
    /** Armed for this session and alive: weight may be turned on. */
    boolean ready() {
        long s=session;
        if(s==0 || closing || guard==null || wire==null)return false;
        long[] v=wire.read();
        return v!=null && v[GuardWire.ARMED]==s && v[GuardWire.TRIPPED]!=s && now()-v[GuardWire.STAMP_MS]<FRESH_MS;
    }
    /** Screen thread, every 100 ms. */
    void beatUi() {
        if(wire==null || session==0)return;
        wire.put(GuardWire.UI_MS,now());
        if(dead!=0){uiSaw=true;acknowledge();}
    }
    /** The thread that moves the weight, every 75 ms. */
    void beatWork(long lastSampleMs) {
        if(wire==null || session==0)return;
        wire.put(GuardWire.WORK_MS,now(),GuardWire.SAMPLE_MS,lastSampleMs);
        if(dead!=0){workSaw=true;acknowledge();}
    }
    /** What may be on the cables. ok=false goes out before every new setting, true when the new one is proven. */
    synchronized void allow(int token,LoadSpec s,boolean ok) {
        if(wire==null)return;
        long all=(long)token<<1|(ok?1:0);
        if(all==told && s.packed()==toldSpec)return;
        told=all;toldSpec=s.packed();
        wire.put(GuardWire.TOKEN,token,GuardWire.BASE,s.isSpring()?s.peak():s.base,GuardWire.SPEC,toldSpec,GuardWire.ALLOW,ok?1:0,GuardWire.CHANGES,++changes);
    }
    /** Weight off now, by the guard. Never waits. */
    void trip(String reason) {
        Log.w(TAG,"trip asked: "+reason);
        tell(GuardService.ASK,session);
    }
    /** For the crash handler. */
    static void crashed() {
        GuardClient g=latest;
        if(g!=null && g.session!=0)g.trip("crash");
    }

    /** Both threads run again and know about the trip. Until then the guard thinks this process hangs. */
    private void acknowledge() {
        long d=dead;
        if(d==0 || !uiSaw || !workSaw)return;
        dead=0;
        tell(GuardService.ACK,d);
    }
    private boolean tell(int what,long session) {
        Messenger g=guard;
        if(g==null)return false;
        Message m=Message.obtain(null,what,(int)(session>>>32),(int)session);
        m.replyTo=answers;
        try{g.send(m);return true;}catch(RemoteException gone){return false;}
    }

    // ------------------------------------------------------------------ "guard-link" thread

    private void present() {
        long s=session;
        if(s!=0)tell(closing?GuardService.CLOSE:GuardService.OPEN,s);
    }
    private Intent service(){return new Intent(app,GuardService.class);}
    /** Started as well as bound: so it outlives this process. */
    private void keep(){try{app.startService(service());}catch(RuntimeException refused){Log.e(TAG,"guard does not start",refused);}}
    private void start() {
        work.removeCallbacks(again);
        if(session==0 || guard!=null)return;
        // Android waits before it restarts a service that died. One that was stopped starts at once.
        if(died || tries>=4) {
            if(bound)app.unbindService(connection);
            bound=died=false;tries=0;
            app.stopService(service());
        }
        tries++;
        keep();
        if(!bound)bound=app.bindService(service(),connection,Context.BIND_AUTO_CREATE|Context.BIND_IMPORTANT|Context.BIND_ABOVE_CLIENT);
        work.postDelayed(again,AGAIN_MS);
    }
    private final Runnable again=this::start;
    private final ServiceConnection connection=new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName n,IBinder b) {
            work.post(()->{
                if(session==0)return;
                try{b.linkToDeath(()->gone(b),0);}catch(RemoteException dead){return;}
                guard=new Messenger(b);tries=0;
                work.removeCallbacks(again);
                present();
            });
        }
        @Override public void onServiceDisconnected(ComponentName n){}      // the death link is faster
    };
    private void gone(IBinder b) {
        Messenger g=guard;
        if(g==null || g.getBinder()!=b)return;
        guard=null;
        Log.w(TAG,"guard gone");
        work.post(()->{died=true;start();});
        if(session!=0)listener.lost("The safety helper stopped");
    }
    private boolean answer(Message m) {
        long about=(long)m.arg1<<32|(m.arg2&0xffffffffL);
        if(about!=session)return true;
        switch(m.what) {
            case GuardService.ARMED:if(!closing)listener.armed();break;
            case GuardService.REFUSED:listener.lost(HouseholdOut.ON);break;
            case GuardService.TRIPPED:
                if(closing || dead==about)break;
                uiSaw=workSaw=false;dead=about;
                listener.tripped(GuardPolicy.Why.values()[m.getData().getInt(GuardService.WHY)].text);
                break;
            case GuardService.CLOSED:
                synchronized(this){if(about!=session || !closing)break;session=0;closing=false;}
                guard=null;
                work.removeCallbacks(again);
                if(bound)app.unbindService(connection);
                bound=false;
                break;
            default:
        }
        return true;
    }
}
