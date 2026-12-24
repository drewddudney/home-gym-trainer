package local.locallift.pc.mcb.simulator;

import android.app.Notification;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.Credentials;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Parcel;
import android.os.Process;
import android.os.RemoteException;
import android.os.SystemClock;
import android.util.Log;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.concurrent.CopyOnWriteArrayList;
import org.json.JSONException;
import org.json.JSONObject;

/** Simulated motor service, test tablet only. Speaks the motor service's Binder contract (tx 2, 3, 5, 7) and never
 *  racks because a client left. The log in files/board.jsonl is the judge of every weight test: one line per message
 *  with the sender's pid, per change of weight on or off, per change of the loaded weight.
 *  Tests talk to it over the local socket "homegym-sim", with the test token (trainer-app/tools/try_it.py). */
public final class SimulatedMcbService extends Service implements Board.Out {
    private static final String PACKAGE="local.locallift.pc.mcb.simulator",TAG="TrainerSimulator",PROPERTY="debug.locallift.pc.test_reps";
    private static final String API="com.riptlabs.common.mcb.IRiptMcbService",CALLBACK=API+"Listener";

    private static final class Client {
        final IBinder binder;final String name;final int pid;IBinder.DeathRecipient death;
        Client(IBinder b,String name,int pid){binder=b;this.name=name;this.pid=pid;}
    }
    private final CopyOnWriteArrayList<Client> clients=new CopyOnWriteArrayList<>();
    private Handler board;                         // readings and timers
    private Board state;
    private File saved,log;
    private FileOutputStream writer;
    private long lines;
    private LocalServerSocket door;                // under "this", with gone
    private volatile boolean gone;                     // this object is dead: it answers nobody and writes nothing any more
    private final CopyOnWriteArrayList<LocalSocket> visitors=new CopyOnWriteArrayList<>();
    private static volatile long lateDoor;         // test "rebirth": the door of the next object opens so late, as on a busy start
    private final BroadcastReceiver screen=new BroadcastReceiver() {
        @Override public void onReceive(Context c,Intent i){state.screen(Intent.ACTION_SCREEN_ON.equals(i.getAction()));}
    };

    @Override public void onCreate() {
        super.onCreate();
        if(!EmulatorGate.allow(getPackageName(),Build.SERIAL,Build.HARDWARE,Build.SUPPORTED_64_BIT_ABIS)){stopSelf();return;}
        saved=new File(getFilesDir(),"board.json");log=new File(getFilesDir(),"board.jsonl");
        try{lines=count(log);writer=new FileOutputStream(log,true);}catch(Exception e){throw new IllegalStateException(e);}
        HandlerThread t=new HandlerThread("board",Process.THREAD_PRIORITY_URGENT_DISPLAY);t.start();
        board=new Handler(t.getLooper());
        state=new Board(this);
        log(Board.put(new JSONObject(),"ev","service","up",now(),"pid",Process.myPid()));
        try{if(saved.exists())state.restore(new JSONObject(text(saved)),System.currentTimeMillis());}catch(Exception damaged){Log.w(TAG,"board state",damaged);}
        IntentFilter f=new IntentFilter(Intent.ACTION_SCREEN_OFF);f.addAction(Intent.ACTION_SCREEN_ON);
        registerReceiver(screen,f);
        startService(new Intent(this,SimulatedMcbService.class));     // like the real one it stays when nobody is bound
        startForeground(1,new Notification.Builder(this).setSmallIcon(android.R.drawable.stat_notify_sync).setContentTitle("Simulated motor service").build());
        board.post(tick);
        new Thread(this::listen,"door").start();
        sendBroadcast(new Intent("com.riptlabs.common.mcb.SERVICE_STARTED"));
    }
    @Override public void onDestroy() {
        if(state!=null) {
            unregisterReceiver(screen);board.getLooper().quit();
            synchronized(this){gone=true;shut(door);try{writer.close();}catch(Exception closed){}}
            for(LocalSocket s:visitors)try{s.close();}catch(Exception closed){}
        }
        super.onDestroy();
    }
    /** close() alone leaves a waiting accept() in the kernel, and with it the name. */
    private static void shut(LocalServerSocket s) {
        if(s==null)return;
        try{android.system.Os.shutdown(s.getFileDescriptor(),android.system.OsConstants.SHUT_RDWR);}catch(Exception closed){}
        try{s.close();}catch(Exception closed){}
    }
    @Override public IBinder onBind(Intent intent){return state==null?null:binder;}
    @Override public int onStartCommand(Intent intent,int flags,int id) {
        return state==null?START_NOT_STICKY:START_STICKY;
    }

    // ------------------------------------------------------------------ readings

    private final Runnable tick=new Runnable() {
        @Override public void run() {
            state.step();
            board.postDelayed(this,20-SystemClock.uptimeMillis()%20);
        }
    };
    @Override public long now(){return SystemClock.elapsedRealtime();}
    @Override public void later(long ms,Runnable r){board.postDelayed(r,ms);}
    @Override public void event(String json){for(Client c:clients)tell(c,2,json,0);}
    @Override public void status(int link){for(Client c:clients)tell(c,1,null,link);}
    /** One way. A client that is frozen or full just misses it, as with the real service. */
    private static void tell(Client c,int code,String json,int link) {
        Parcel in=Parcel.obtain();
        try {
            in.writeInterfaceToken(CALLBACK);
            if(code==1)in.writeInt(link);else in.writeString(json);
            c.binder.transact(code,in,null,IBinder.FLAG_ONEWAY);
        } catch(RemoteException | RuntimeException missed){}
        finally{in.recycle();}
    }

    // ------------------------------------------------------------------ the service

    private final IBinder binder=new Binder() {
        {attachInterface(null,API);}
        @Override protected boolean onTransact(int code,Parcel in,Parcel out,int flags) throws RemoteException {
            if(code==INTERFACE_TRANSACTION){if(out!=null)out.writeString(API);return true;}
            if(code<1 || code>8)return super.onTransact(code,in,out,flags);
            in.enforceInterface(API);
            while(state.frozen())SystemClock.sleep(10);
            int pid=getCallingPid();
            switch(code) {
                case 1:in.readInt();out.writeNoException();return true;
                case 2:out.writeNoException();out.writeInt(state.link());return true;
                case 3: {
                    boolean ok=state.command(in.readString(),pid,name(pid));
                    out.writeNoException();out.writeInt(ok?1:0);return true;
                }
                case 4:case 7: {
                    IBinder l=in.readStrongBinder();
                    String n=code==7?in.readString():"UNKNOWN";
                    if(l==null)throw new IllegalArgumentException("The serviceListener must not be null");
                    add(new Client(l,n,pid));
                    out.writeNoException();return true;
                }
                case 5:remove(in.readStrongBinder(),"left");out.writeNoException();return true;
                case 6:out.writeNoException();return true;
                default:in.readString();out.writeNoException();out.writeInt(1);return true;
            }
        }
    };
    private void add(Client c) {
        for(Client old:clients)if(old.binder==c.binder)return;
        c.death=()->{remove(c.binder,"died");sendBroadcast(new Intent("com.riptlabs.common.mcb.CLIENT_REMOVED"));};
        try{c.binder.linkToDeath(c.death,0);}catch(RemoteException dead){return;}
        clients.add(c);
        log(Board.put(new JSONObject(),"ev","client","up",now(),"did","joined","pid",c.pid,"who",c.name,"clients",clients.size()));
        state.registered();
    }
    private void remove(IBinder b,String how) {
        for(Client c:clients)if(c.binder==b && clients.remove(c)) {
            try{c.binder.unlinkToDeath(c.death,0);}catch(RuntimeException gone){}
            log(Board.put(new JSONObject(),"ev","client","up",now(),"did",how,"pid",c.pid,"who",c.name,"clients",clients.size()));
        }
    }
    /** Listener name of the sender, else its process name. */
    private String name(int pid) {
        for(Client c:clients)if(c.pid==pid)return c.name;
        try{return text(new File("/proc/"+pid+"/cmdline")).trim();}catch(Exception hidden){return null;}
    }

    // ------------------------------------------------------------------ log and state

    @Override public void log(JSONObject line) {
        synchronized(this) {
            if(gone)return;
            try {
                Board.put(line,"n",++lines,"wall",System.currentTimeMillis());
                writer.write((line+"\n").getBytes("UTF-8"));
            } catch(Exception full){Log.w(TAG,"log",full);}
        }
    }
    @Override public void save() {
        String s=state==null || gone?null:state.save(System.currentTimeMillis()).toString();
        if(s==null)return;
        File next=new File(saved.getPath()+".new");
        try(FileOutputStream f=new FileOutputStream(next)){f.write(s.getBytes("UTF-8"));}catch(Exception e){Log.w(TAG,"save",e);return;}
        if(!next.renameTo(saved))Log.w(TAG,"save");
    }
    private static String text(File f) throws Exception {
        StringBuilder s=new StringBuilder();
        try(InputStreamReader r=new InputStreamReader(new FileInputStream(f),"UTF-8")) {
            char[] b=new char[8192];for(int n;(n=r.read(b))>0;)s.append(b,0,n);
        }
        return s.toString().replace('\0',' ');
    }
    private static long count(File f) throws Exception {
        if(!f.exists())return 0;
        long n=0;
        try(BufferedReader r=new BufferedReader(new InputStreamReader(new FileInputStream(f),"UTF-8"))){while(r.readLine()!=null)n++;}
        return n;
    }

    // ------------------------------------------------------------------ tests

    private static String token() {
        try{return (String)Class.forName("android.os.SystemProperties").getMethod("get",String.class,String.class).invoke(null,PROPERTY,"");}
        catch(Exception none){return "";}
    }
    /** One request a line: "<token> <command>". Answers one line. "log <byte>" answers with the log from there and closes. */
    private void listen() {
        SystemClock.sleep(lateDoor);
        LocalServerSocket mine=null;
        for(int tries=0;mine==null;tries++) {
            synchronized(this) {
                if(gone)return;                    // destroyed before the door was open
                try{mine=door=new LocalServerSocket("homegym-sim");}
                catch(Exception taken){if(tries==0 || tries==100)Log.w(TAG,"door",taken);}
            }
            if(mine==null)SystemClock.sleep(100);  // the one before us is still closing it
        }
        while(true) {
            LocalSocket s;
            try{s=mine.accept();}catch(Exception closed){if(!gone)Log.w(TAG,"door",closed);return;}
            new Thread(()->serve(s),"test").start();
        }
    }
    private void serve(LocalSocket s) {
        visitors.add(s);
        try {
            if(gone)return;
            Credentials who=s.getPeerCredentials();
            if(who.getUid()!=0 && who.getUid()!=2000)return;
            BufferedReader in=new BufferedReader(new InputStreamReader(s.getInputStream(),"UTF-8"),65536);
            OutputStream out=s.getOutputStream();
            for(String line;(line=in.readLine())!=null;) {
                int at=line.indexOf(' ');
                if(at<0 || token().isEmpty() || !line.substring(0,at).equals(token())){out.write("{\"ok\":false,\"error\":\"token\"}\n".getBytes("UTF-8"));continue;}
                String text=line.substring(at+1);
                if(text.startsWith("log ")){send(out,Long.parseLong(text.substring(4).trim()));return;}
                out.write((run(text)+"\n").getBytes("UTF-8"));
            }
        } catch(Exception gone){}
        finally{visitors.remove(s);try{s.close();}catch(Exception gone){}}
    }
    private void send(OutputStream out,long from) throws Exception {
        try(FileInputStream f=new FileInputStream(log)) {
            long skip=from;while(skip>0){long n=f.skip(skip);if(n<=0)break;skip-=n;}
            byte[] b=new byte[65536];for(int n;(n=f.read(b))>0;)out.write(b,0,n);
        }
    }
    private JSONObject run(String text) throws JSONException {
        if(text.startsWith("crash"))Process.killProcess(Process.myPid());
        if(text.startsWith("rebirth"))return rebirth(new JSONObject());
        if(text.startsWith("stream "))return state.stream(new JSONObject(text.substring(7)));
        JSONObject r=state.test(text);
        if(text.startsWith("state")) {
            ArrayList<String> names=new ArrayList<>();
            for(Client c:clients)names.add(c.name+" "+c.pid);
            r.put("clients",new org.json.JSONArray(names)).put("pid",Process.myPid()).put("log",log.length()).put("life",System.identityHashCode(this));
        }
        return r;
    }
    /** The start of a busy tablet: an object that is destroyed before its door is open, and a second one. Only while no app is bound. */
    private JSONObject rebirth(JSONObject r) throws JSONException {
        if(!clients.isEmpty())return r.put("ok",false).put("error","an app is bound");
        lateDoor=700;
        Handler main=new Handler(getMainLooper());
        Intent me=new Intent(this,SimulatedMcbService.class);
        Context app=getApplicationContext();
        main.postDelayed(()->app.stopService(me),100);
        main.postDelayed(()->app.startService(me),300);      // this one dies with its door still shut
        main.postDelayed(()->app.stopService(me),600);
        main.postDelayed(()->app.startService(me),700);
        main.postDelayed(()->lateDoor=0,900);
        return r.put("ok",true).put("did","born twice");
    }
}
