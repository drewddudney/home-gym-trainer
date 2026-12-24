package app.homegym;

import android.content.*;
import android.content.pm.*;
import android.os.*;
import java.io.FileInputStream;
import java.security.MessageDigest;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONObject;

/** One explicit foreground connection. Never looks up an alternate endpoint.
 * Physical adapter can query state and device info, and manage its own listener.
 * The optional command channel is scoped to the signed emulator fixture. */
final class BoardLink implements ServiceConnection {
    private static final String API="com.riptlabs.common.mcb.IRiptMcbService", CALLBACK=API+"Listener";
    private static final String LAB_PKG="local.locallift.pc.mcb.simulator";
    private static final ComponentName TEST=new ComponentName(LAB_PKG,LAB_PKG+".SimulatedMcbService");
    private static final ComponentName DEVICE=new ComponentName("com.riptlabs.mcb.service","com.riptlabs.common.mcb.RiptMcbService");
    private static final String DEVICE_HASH=BuildConfig.MOTOR_PIN;
    static boolean lab(){return "ranchu".equals(Build.HARDWARE)||"goldfish".equals(Build.HARDWARE);}
    private final ComponentName target=lab()?TEST:DEVICE;
    private static String hex(byte[] data){
        StringBuilder result=new StringBuilder(data.length*2);
        for(byte b:data)result.append(Integer.toHexString(256+(b&255)).substring(1));
        return result.toString();
    }
    private int verify(Context app)throws Exception {
        MessageDigest hash=MessageDigest.getInstance("SHA-256");
        if(target==DEVICE && (!"mt8163".equals(Build.HARDWARE)||Build.VERSION.SDK_INT!=23||
                !BuildConfig.UNIT_PIN.equals(
                        hex(hash.digest(Build.SERIAL.getBytes("UTF-8"))))))throw new SecurityException();
        PackageManager pm=app.getPackageManager();
        ServiceInfo info=pm.getServiceInfo(target,0);
        ApplicationInfo pkg=info.applicationInfo;
        if(info.processName==null || info.processName.isEmpty())throw new SecurityException();
        if(serviceProcess!=null && !serviceProcess.equals(info.processName))throw new SecurityException();
        serviceProcess=info.processName;
        if(!info.exported || !info.enabled || !pkg.enabled || !target.getPackageName().equals(pkg.packageName)
                || !target.getClassName().equals(info.name) || (pkg.splitSourceDirs!=null && pkg.splitSourceDirs.length!=0))
            throw new SecurityException();
        try(FileInputStream file=new FileInputStream(pkg.sourceDir)){
            byte[] buffer=new byte[32768];
            for(int n;(n=file.read(buffer))!=-1;)hash.update(buffer,0,n);
        }
        if(target==TEST?pm.checkSignatures(app.getPackageName(),pkg.packageName)!=PackageManager.SIGNATURE_MATCH
                :!DEVICE_HASH.equals(hex(hash.digest())))throw new SecurityException();
        return pkg.uid;
    }

    private final Context app;
    private final HandlerThread thread=new HandlerThread("Equipment");
    private final Handler worker;
    private final Handler ui=new Handler(Looper.getMainLooper());
    private final LiveSensors data=new LiveSensors();
    private final AtomicInteger queued=new AtomicInteger();
    private String serviceProcess;
    private volatile int uid=-1;
    private final PhysicalFeedback physical=new PhysicalFeedback();
    private final ControllerClients clients;
    private final PendingUnload marker;
    private final PendingUnload.Proof proof=new PendingUnload.Proof();
    private volatile SimulatedControl simulator;
    private volatile boolean controlling,checking,simulatedOn;
    private final java.util.concurrent.atomic.AtomicReference<String> stopReason=
            new java.util.concurrent.atomic.AtomicReference<>();
    private volatile long lastUi,lastWorker;
    private long proofStart=-1;
    private boolean rackPending;
    void focus(boolean focused){
        clients.focus(focused);
        if(!focused && !closed && controlling)trip("Focus lost");
    }
    boolean recovering(){return checking;}
    boolean pendingUnload(){return marker!=null && marker.pending();}
    boolean canEmergencyStop(){
        return target==TEST && !closed && controlling && !checking && stopReason.get()==null
                && (pendingStart || simulatedOn || phase==BoardTurn.Phase.STARTING || phase==BoardTurn.Phase.ACTIVE
                    || phase==BoardTurn.Phase.STOPPING);
    }
    void emergencyStop(){
        if(target==TEST && controlling && !closed)trip("Emergency stop");
    }

    private void trip(String reason){
        if(target!=TEST || !controlling || !stopReason.compareAndSet(null,reason))return;
        action=null;
        SimulatedControl control=simulator;
        if(control!=null)control.stop();
        worker.postAtFrontOfQueue(()->abort(reason));
        signal();
    }

    // A stopped client never takes another turn. A new connection can collect
    // independent idle evidence while holding the exclusive virtual reservation.
    void verifyStopped(){
        if(target!=TEST || controlling || closed || error!=null)return;
        checking=controlling=true;
        worker.post(()->{
            if(closed || error()!=null)return;
            writer=WorkoutOwnership.acquire();
            if(writer==null){abort("Previous connection is closing");return;}
            if(!pendingUnload()){abort("No stop to verify");return;}
            opened=SystemClock.elapsedRealtime();
            data.reset();
            signal();
        });
    }
    String guardLabel(){return clients.label();}
    int clientCount(){return clients.count();}
    boolean canClean(){return target==DEVICE && clients.offerCleanup() && dockConsistent();}
    void cleanStock(){
        if(canClean())clients.requestCleanup(this::dockConsistent);
    }
    private boolean checkWriter(){
        if(closed || error()!=null || writer==null || target!=TEST)return false;
        long now=SystemClock.elapsedRealtime();
        if(!clients.clear()){
            if(clients.state()==StockGuard.State.WAITING && now-opened<2000)return false;
            abort("StockGuard: "+clients.label());
            return false;
        }
        if(simulator==null || lease==null || !simulator.authorized()){
            abort("Controller unavailable");return false;
        }
        if(now-lastUi>=1000){
            abort("Screen unresponsive");return false;
        }
        if(lease.state()==ControlLease.State.NEW){
            if(!lease.acquire()){abort("Exclusive access denied");return false;}
            access="SIMULATOR RESERVED";
            if(checking)proof.reset(SystemClock.elapsedRealtime());
        }
        if(!lease.maintain()){abort("Exclusive access lost");return false;}
        return !closed && error()==null && clients.clear();
    }
    private ControlLease lease;
    private volatile String access="CHECKING SERVICE";
    private boolean stable;
    private final OrdinaryChannel.Check probe=new OrdinaryChannel.Check();
    private WorkoutOwnership writer;
    private WorkoutOwnership.Turn token;
    private LoadReadback readback;
    private volatile String readbackLabel="WAITING";

    String sampleLabel(){return readbackLabel;}
    String checkLabel(){
        if(closed || error!=null)return "LINK UNAVAILABLE";
        switch(probe.state(SystemClock.elapsedRealtime())){
            case PENDING:return "QUERY SENT";
            case REPLIED:return "FRESH BOARD INFO";
            case DENIED:return "REQUEST REFUSED";
            case EXPIRED:return "NO FRESH REPLY";
            case CHANGED:return "FIRMWARE CHANGED";
            default:return clients.clear()?"CHECK LINK":"QUERY BLOCKED";
        }
    }
    void checkLink(){
        if(target!=DEVICE || closed)return;
        worker.post(()->{
            if(closed || error!=null || !registered || !clients.clear() || !dockConsistent())return;
            try {
                long now=SystemClock.elapsedRealtime();
                LiveSensors.Snapshot s=data.read(now);
                if(!s.fresh || !s.racked || !s.grounded || !probe.start(s.timestampMs,now))return;
                if(call(3,OrdinaryChannel.INFO)!=1)probe.refused();
                worker.postDelayed(this::signal,2010);
            }catch(Exception refused){probe.refused();}
            signal();
        });
    }

    // One verified binder and one token per connection. Monitor mode only
    // checks eligibility. It must not reserve, even on a compatible image.
    private final class Reservation implements ControlLease.Port {
        private final IBinder service,token=new Binder();
        Reservation(IBinder service){this.service=service;}
        public boolean authorized() throws Exception {
            if(target!=DEVICE || closed || error!=null || !registered || service!=remote
                    || uid<=0 || !service.isBinderAlive() || !API.equals(service.getInterfaceDescriptor()))
                throw new IllegalStateException();
            int result=app.getPackageManager().checkSignatures(android.os.Process.myUid(),uid);
            if(result==PackageManager.SIGNATURE_NO_MATCH)return false;
            if(result!=PackageManager.SIGNATURE_MATCH)throw new SecurityException();
            return true;
        }
        public boolean reserve(long duration)throws Exception {
            if(!authorized() || duration!=ControlLease.DURATION_MS ||
                    !physical.docked(SystemClock.elapsedRealtime()))return false;
            return transaction(true,duration);
        }
        public boolean release()throws Exception {
            return target==DEVICE && service==remote && transaction(false,0);
        }
        private boolean transaction(boolean reserve,long ms)throws Exception {
            Parcel in=Parcel.obtain(),out=Parcel.obtain();
            try {
                in.writeInterfaceToken(API);
                in.writeStrongBinder(token);
                if(reserve)in.writeLong(ms);
                if(!service.transact(reserve?9:10,in,out,0))return false;
                out.readException();
                return out.readInt()==1;
            } finally {in.recycle();out.recycle();}
        }
    }

    String accessLabel(){return error!=null || closed?"DISCONNECTED":access;}
    boolean dockConsistent(){
        return target==DEVICE && !closed && error==null && physical.docked(SystemClock.elapsedRealtime());
    }
    private volatile boolean closed;
    private volatile String error;
    private boolean bound,registered;
    private LiveSensors.Snapshot shown;
    private long drawnAt;
    // Preserve chart samples when several packets share one UI update. One
    // second at 10 Hz fits with room for a delayed frame. Never block on draw.
    private final LiveSensors.Snapshot[] pending=new LiveSensors.Snapshot[32];
    private int head,count;
    private synchronized void enqueue(LiveSensors.Snapshot s){
        pending[head]=s;
        head=(head+1)%pending.length;
        if(count<pending.length)count++;
    }
    synchronized int drain(LiveSensors.Snapshot[] out){
        if(initialized!=generation)return 0;
        int n=Math.min(count,out.length);
        for(int i=0;i<n;i++)out[i]=pending[(head+pending.length-n+i)%pending.length];
        count=0;
        return n;
    }
    private IBinder remote;
    private BoardTurn turn;
    private volatile BoardTurn.Phase phase;
    static final class Action {
        final WorkoutOwnership.Turn turn;
        final BoardTurn.Phase displayed;
        final String label;
        Action(WorkoutOwnership.Turn turn,BoardTurn.Phase phase){
            this.turn=turn;displayed=phase;
            label=phase==BoardTurn.Phase.READY?"WEIGHT ON":"WEIGHT OFF";
        }
    }
    private volatile Action action;
    private volatile boolean pendingStart;
    Action action(){
        Action a=action;
        if(a==null || closed || error()!=null || generation!=initialized)return null;
        if(a.displayed==BoardTurn.Phase.READY && !clients.clear())return null;
        return a.displayed!=BoardTurn.Phase.READY || read().fresh?a:null;
    }
    private volatile int generation, initialized;
    private final LiveSensors.Snapshot empty=new LiveSensors().read(0);
    private long opened,lastReport;
    long dockSeconds(){
        return closed || error!=null || target!=DEVICE?0:physical.continuousMs(SystemClock.elapsedRealtime())/1000;
    }

    // Bounded to a user-opened read-only hardware monitor. No profile, cable
    // values, identity, payloads or keys. Monotonic time makes old logs identifiable.
    private void report(MonitorEvent event,long now,LiveSensors.Snapshot snapshot) {
        if(target!=DEVICE)return;
        if(event==MonitorEvent.SAMPLE){
            if(now-lastReport<1000)return;
            lastReport=now;
        }
        android.util.Log.i("HomeGymBoard","event="+event.name()+" opened="+opened+" at="+now+
            clients.observation()+
            (snapshot==null?"":" samples="+snapshot.samples+" rack="+snapshot.racked+" ground="+snapshot.grounded+
            " dockMs="+physical.continuousMs(now)+" callbackAgeMs="+(now-snapshot.receivedMs)+
            " readback="+readbackLabel+" thermal="+snapshot.thermalFresh+" info="+probe.state(now)+
            (snapshot.thermalFresh?" fanPct="+snapshot.fanPct+" rpm="+snapshot.fanRpm+" motorC="+snapshot.motorC:"")));
    }
    private enum MonitorEvent { SAMPLE, UNBIND_RETURNED, CLEANUP_UNCONFIRMED }
    private final Runnable redraw;
    private final Runnable tick=new Runnable(){
        public void run(){
            if(closed)return;
            long now=SystemClock.elapsedRealtime();
            lastWorker=now;
            LiveSensors.Snapshot s=data.read(now);
            if(error==null && (s.fault || s.gap || (!s.fresh && now-opened>4000))) {
                abort("Sensor signal lost");
            } else if(error()==null && controlling && checkWriter()) {
                if(checking && now-opened>=5000)abort("Stop not verified");
                if(turn!=null){
                    if(proofStart>=0 && now-proofStart>=2000)abort("Stop not verified");
                    else {request(turn.timeout(now));publish();}
                }
            }
            if(error==null)worker.postDelayed(this,75);
        }
    };
    private final Runnable heartbeat=new Runnable(){
        public void run(){
            if(closed || error()!=null)return;
            long now=SystemClock.elapsedRealtime();
            // Never leave the player claiming control while the equipment
            // worker is blocked inside a synchronous service transaction.
            if(controlling && (now-lastWorker>=1000 || now-lastUi>=1000)){
                trip(now-lastWorker>=1000?"Controller unresponsive":"Screen unresponsive");
                return;
            }
            lastUi=now;
            ui.postDelayed(this,150);
        }
    };
    BoardLink(android.app.Activity context,Runnable redraw) {
        app=context.getApplicationContext();this.redraw=redraw;
        marker=target==TEST?new PendingUnload(app):null;
        if(target==TEST){
            lastWorker=SystemClock.elapsedRealtime();
            heartbeat.run();
        }
        thread.start();worker=new Handler(thread.getLooper());
        clients=new ControllerClients(app,target,target==TEST,this::guardChanged);
        clients.focus(context.hasWindowFocus());
        opened=SystemClock.elapsedRealtime();
        worker.post(()->{
            try {
                uid=verify(app);
                if(closed)return;
                Intent intent=new Intent().setComponent(target);
                if(target==TEST){
                    // Android 6 caches the bound service by intent. Never reuse
                    // an earlier session's cached binding after a terminal stop.
                    intent.setAction("local.locallift.pc.ACTION_BIND_MCB");
                    intent.setData(android.net.Uri.fromParts("homegym-sim",java.util.UUID.randomUUID().toString(),null));
                }
                bound=app.bindService(intent,this,target==TEST?Context.BIND_AUTO_CREATE:0);
                if(!bound)throw new IllegalStateException();
                worker.post(tick);
            } catch(Exception refused){abort("Controller unavailable");}
        });
    }
    private void guardChanged(){
        if(closed)return;
        if(controlling && !clients.clear() && clients.state()!=StockGuard.State.WAITING)
            trip("StockGuard: "+clients.label());
        else worker.post(()->{checkWriter();signal();});
    }
    private final class Listener extends Binder implements IInterface {
        Listener(){attachInterface(this,CALLBACK);}
        public IBinder asBinder(){return this;}
        @Override protected boolean onTransact(int code,Parcel input,Parcel out,int flags)throws RemoteException {
            if(code==INTERFACE_TRANSACTION){if(out!=null)out.writeString(CALLBACK);return true;}
            if(closed || error!=null || Binder.getCallingUid()!=uid || (code!=1&&code!=2))return false;
            input.enforceInterface(CALLBACK);
            if(code==1){
                if(input.readInt()!=1)worker.post(()->abort("Controller inactive"));
                return true;
            }
            long received=SystemClock.elapsedRealtime();
            int epoch=generation;
            if(input.dataAvail()>262148 || queued.incrementAndGet()>32){
                worker.postAtFrontOfQueue(()->abort("Sensor backlog"));return true;
            }
            String raw=input.readString();
            worker.post(()->{
                queued.decrementAndGet();
                if(!closed&&error==null && epoch==generation && epoch==initialized)event(raw,received);
            });
            return true;
        }
    }
    private final Listener listener=new Listener();
    @Override public void onServiceConnected(ComponentName name,IBinder binder){
        worker.post(()->{
            if(closed||error!=null)return;
            try{
                if(remote!=null||!target.equals(name)||!API.equals(binder.getInterfaceDescriptor())||verify(app)!=uid)
                    throw new SecurityException();
                remote=binder;
                if(call(2,null)!=1)throw new IllegalStateException();
                registered=true;
                call(7,null);
                if(target==TEST){
                    simulator=new SimulatedControl(binder,listener,API);
                    lease=new ControlLease(SystemClock::elapsedRealtime,simulator);
                }
                clients.bound(binder,uid,serviceProcess);
                if(target==DEVICE){
                    lease=new ControlLease(SystemClock::elapsedRealtime,new Reservation(binder));
                    boolean eligible=lease.eligible();
                    access=eligible?"NOT REQUESTED":lease.state()==ControlLease.State.DENIED
                            ?"SIGNATURE MISMATCH":"UNAVAILABLE";
                    signal();
                }
            }catch(Exception refused){abort("Controller not ready");}
        });
    }
    @Override public void onServiceDisconnected(ComponentName name){
        if(controlling)trip("Controller disconnected");
        else worker.post(()->abort("Controller disconnected"));
    }
    @Override public void onBindingDied(ComponentName name){onServiceDisconnected(name);}
    @Override public void onNullBinding(ComponentName name){onServiceDisconnected(name);}

    private int call(int code,OrdinaryChannel.Packet packet)throws Exception {
        Parcel in=Parcel.obtain(),out=Parcel.obtain();
        try {
            in.writeInterfaceToken(API);
            switch(code){
                case 2:break;
                case 7:in.writeStrongBinder(listener);in.writeString(app.getPackageName());break;
                case 5:in.writeStrongBinder(listener);break;
                case 3:
                    if(packet==null || !registered)throw new SecurityException();
                    if(target!=DEVICE || closed || error!=null || turn!=null || packet!=OrdinaryChannel.INFO
                            || !clients.clear() || !dockConsistent())throw new SecurityException();
                    in.writeString(packet.wire(false));break;
                default:throw new SecurityException();
            }
            if(!remote.transact(code,in,out,0))throw new RemoteException();
            out.readException();
            return code==2||code==3?out.readInt():0;
        }finally{in.recycle();out.recycle();}
    }
    private void event(String raw,long received) {
        try {
            if(raw==null||raw.length()>131072||SystemClock.elapsedRealtime()-received>=LiveSensors.GAP_MS)
                throw new IllegalStateException();
            JSONObject e=new JSONObject(raw);
            int type=e.getInt("msgtype");
            if(type==4137){abort("Controller fault");return;}
            if(type==4130 && target==DEVICE){
                probe.receive(e,received,SystemClock.elapsedRealtime());signal();return;
            }
            if(type==4131 && target==DEVICE){resetFeedback();signal();return;}
            if(type==4131 && turn!=null){
                JSONObject b=e.getJSONObject("body");
                turn.echo(b.getDouble("base_weight_lbs"),b.getInt("control_mode"),b.getInt("location"),e.getLong("timestampMcbMs"));
                publish();
                return;
            }
            if(type!=4132&&type!=4120)return;
            // Finite startup fixtures cannot enable the simulated dial.
            if(target==TEST && type==4132 && !Boolean.TRUE.equals(e.opt("pc_test")))return;
            if(target==DEVICE && e.has("pc_test"))throw new SecurityException();
            if(!data.accept(e,received)){
                if(target==DEVICE && type==4132)resetFeedback();
                if(type==4132 && data.read(received).gap)abort("Sensor continuity lost");
                return;
            }
            long now=SystemClock.elapsedRealtime();
            LiveSensors.Snapshot snapshot=data.read(now);
            if(target==DEVICE && type==4132){
                physical.sample(e,snapshot,now);
                boolean current=physical.docked(now);
                if(readback==null && current && snapshot.baseLb>=5 && snapshot.baseLb<=100){
                    // Passive comparison with the observed base, never a target command.
                    readback=new LoadReadback(Math.round(10*snapshot.baseLb),snapshot.timestampMs,received);
                }else if(readback!=null){
                    LoadReadback.State result=readback.sample(e,snapshot,now);
                    readbackLabel=result.name();
                    if(result==LoadReadback.State.UNKNOWN)readback=null;
                }
                if(stable!=current){stable=current;signal();}
                report(MonitorEvent.SAMPLE,now,snapshot);
            }
            if(type==4132 && controlling && checkWriter()){
                now=SystemClock.elapsedRealtime();
                if(checking){
                    if(proof.accept(snapshot,now) && clearVerified()){
                        // Keep this fresh, idle lease through the foreground pause.
                        // There is no turn, token, profile or start action. Only
                        // explicit Resume can begin a new turn with fresh evidence.
                        checking=false;
                        signal();
                    }
                    return;
                }
                if(turn==null){
                    if(!BoardTurn.idle(snapshot))abort("Idle evidence changed");
                    return;
                }
                request(turn.sample(snapshot,now));
                if(simulatedOn && (turn.phase==BoardTurn.Phase.READY || turn.phase==BoardTurn.Phase.ENDED)){
                    if(!rackPending){abort("External stop");return;}
                    // The first idle frame can be a transient or a late receipt.
                    // Do not expose READY, end the set or let the next owner in yet.
                    if(proofStart<0){
                        proof.reset(proofStart=now);
                        phase=BoardTurn.Phase.STOPPING;action=null;signal();
                    } else if(proof.accept(snapshot,now) && clearVerified()){
                        simulatedOn=rackPending=false;proofStart=-1;
                    }
                }
                publish();
            }
            if(type==4132 && snapshot.fresh && error==null)enqueue(snapshot);
            // Keep every input in the motion detector. While the readout is
            // stationary, advance the chart at 1 Hz without redrawing every packet.
            if(type==4120 || shown==null || now-drawnAt>=1000 || snapshot.active!=shown.active
                    || snapshot.speedIps!=shown.speedIps || snapshot.motorIn!=shown.motorIn
                    || snapshot.totalLb!=shown.totalLb || snapshot.mode!=shown.mode
                    || snapshot.racked!=shown.racked || snapshot.grounded!=shown.grounded
                    || snapshot.leftIn!=shown.leftIn || snapshot.rightIn!=shown.rightIn
                    || snapshot.baseLb!=shown.baseLb || snapshot.tensionLb!=shown.tensionLb
                    || snapshot.reps!=shown.reps || snapshot.thermalFresh!=shown.thermalFresh) {
                shown=snapshot;drawnAt=now;signal();
            }
        } catch(Exception invalid){abort("Invalid controller event");}
    }
    private boolean clearVerified(){
        if(closed || error()!=null || !clients.clear() || writer==null || !lease.confirmOwner()
                || closed || error()!=null || !clients.clear() || !BoardTurn.idle(read())
                || !marker.clearAfterRecovery()){
            abort("Stop not verified");
            return false;
        }
        return true;
    }
    private boolean send(OrdinaryChannel.Packet packet)throws Exception{
        if(target!=TEST || !lab() || closed || error()!=null || !registered || checking
                || simulator==null || writer==null || !writer.current(token) || !clients.clear()
                || generation!=initialized || lease==null || !lease.held())return false;
        return simulator.send(packet);
    }
    private void request(BoardTurn.Request command) {
        if(command==BoardTurn.Request.NONE||target!=TEST||turn==null)return;
        try {
            if(closed || error()!=null || initialized!=generation)return;
            if(command==BoardTurn.Request.PROFILE && !writer.confirmIdle(token))
                throw new IllegalStateException();
            if(command==BoardTurn.Request.ENGAGE){
                if(!checkWriter() || !writer.engaging(token))throw new IllegalStateException();
                simulatedOn=true;
                publish();
                if(!marker.mark() || !read().fresh || !checkWriter())throw new IllegalStateException();
            }
            // A duplicate stop must not become a start or suppress cleanup.
            if(command==BoardTurn.Request.RACK){
                if(rackPending)return;
                rackPending=true;
                writer.stopping(token);
            }
            if(!send(OrdinaryChannel.simulation(command,turn.pounds)))
                throw new IllegalStateException();
        } catch(Exception failure){
            abort(command==BoardTurn.Request.RACK?"Weight off unconfirmed":"Simulator rejected request");
        }
    }
    private void publish(){
        if(turn==null || closed || error()!=null)return;
        if(turn.phase==BoardTurn.Phase.FAILED) {
            LiveSensors.Snapshot last=data.read(SystemClock.elapsedRealtime());
            abort(last.racked && !last.grounded?"Cables did not dock":"Controller mismatch");
            return;
        }
        if(turn.phase==BoardTurn.Phase.ACTIVE && !writer.confirmActive(token)){
            abort("Invalid turn");return;
        }
        if(turn.phase==BoardTurn.Phase.ENDED||turn.phase==BoardTurn.Phase.READY){
            if(simulatedOn)return;
            if(!writer.confirmIdle(token)){abort("Idle not confirmed");return;}
        }
        if(phase!=turn.phase){
            phase=turn.phase;
            if(phase==BoardTurn.Phase.READY || phase==BoardTurn.Phase.STARTING)
                action=new Action(token,phase);
            else if(phase!=BoardTurn.Phase.ACTIVE)action=null;
            signal();
        }
    }
    private final java.util.concurrent.atomic.AtomicBoolean posted=new java.util.concurrent.atomic.AtomicBoolean();
    private void signal(){
        if(!closed && posted.compareAndSet(false,true))ui.post(()->{posted.set(false);if(!closed)redraw.run();});
    }
    private void abort(String reason){
        if(error!=null)return;
        if(simulator!=null && controlling)simulator.stop();
        if(stopReason.get()!=null)reason=stopReason.get();
        error=simulatedOn && !reason.equals("Weight off unconfirmed")
                ?reason+" • Off unconfirmed":reason;
        // Unregister can block if the remote process is suspended. Publish
        // the failure first so the player immediately removes its controls.
        signal();
        cleanup();
    }
    private void resetFeedback(){
        physical.invalidate();
        if(readback!=null)readback.invalidate();
        readback=null;readbackLabel="WAITING";stable=false;
    }
    private void cleanup(){
        worker.removeCallbacks(tick);
        ui.removeCallbacks(heartbeat);
        clients.close();
        action=null;
        if(turn!=null)turn.fail();
        if(simulatedOn && simulator!=null)simulator.stop();
        if(simulator!=null)simulator.beforeUnregister();
        if(lease!=null){lease.release();lease=null;}
        if(writer!=null){
            if(error!=null || !writer.release())writer.lost();
            writer=null;token=null;
        }
        resetFeedback();
        boolean clean=true;
        if(registered && remote!=null)try{call(5,null);}catch(Exception ignored){clean=false;}
        registered=false;remote=null;
        if(bound) {
            try{app.unbindService(this);}catch(RuntimeException ignored){clean=false;}
            // Binder and Android do not acknowledge when the underlying
            // listener is gone. Never claim detachment from a local return.
            report(clean?MonitorEvent.UNBIND_RETURNED:MonitorEvent.CLEANUP_UNCONFIRMED,
                    SystemClock.elapsedRealtime(),null);
        }
        bound=false;data.reset();
    }
    void close(){
        closed=true;
        if(simulator!=null && (simulatedOn || stopReason.get()!=null))simulator.stop();
        clients.close();
        worker.post(()->{cleanup();thread.quitSafely();});
    }
    // Keep the emulator listener alive during an in-app pause. Resuming
    // never engages it. A fresh profile is required even for the same load.
    void hold(){
        worker.post(()->{
            if(closed||error!=null||target!=TEST||turn==null)return;
            if(turn.phase==BoardTurn.Phase.ACTIVE||turn.phase==BoardTurn.Phase.STARTING){
                long now=SystemClock.elapsedRealtime();
                request(turn.press(turn.phase,data.read(now),now));
                publish();
            }
        });
    }
    void begin(String lifter,String setId,int pounds,boolean hasSavedReps) {
        if(target!=TEST || closed || checking || error()!=null)return;
        controlling=true;
        int epoch=++generation;
        worker.post(()->{
            if(closed||error()!=null||epoch!=generation||target!=TEST)return;
            if(turn!=null && turn.phase!=BoardTurn.Phase.ENDED && turn.phase!=BoardTurn.Phase.READY
                    && turn.phase!=BoardTurn.Phase.WAITING && turn.phase!=BoardTurn.Phase.PROFILE){
                abort("Unfinished turn");return;
            }
            if(writer==null)writer=WorkoutOwnership.acquire();
            if(writer==null){abort("Another workout is active");return;}
            if(simulatedOn || pendingUnload()){abort("Check stop before resuming");return;}
            WorkoutOwnership.Turn next=writer.begin(lifter,setId);
            if(next==null){abort("Previous turn unconfirmed");return;}
            token=next;
            data.reset();shown=null;phase=null;action=null;
            synchronized(this){head=count=0;}
            opened=SystemClock.elapsedRealtime();
            turn=new BoardTurn(pounds,hasSavedReps);
            initialized=epoch;
            publish();
        });
    }
    void finishTurn(Runnable done) {
        int epoch=generation;
        worker.post(()->{
            if(closed || error()!=null || target!=TEST || epoch!=generation || epoch!=initialized || turn==null)return;
            if(!checkWriter() || simulatedOn || pendingUnload() || !writer.current(token) || writer.load()!=WorkoutOwnership.Load.IDLE || !turn.canFinish(read())){abort("No confirmed set end");return;}
            try{
                if(!send(OrdinaryChannel.finishSimulation()))
                    throw new IllegalStateException();
                ui.post(()->{if(!closed && error()==null && epoch==generation)done.run();});
            }catch(Exception rejected){abort("Set end rejected");}
        });
    }
    void press(Action intent){
        if(intent==null || intent!=action())return;
        boolean starting=intent.displayed==BoardTurn.Phase.READY;
        if(starting){
            if(pendingStart)return;
            pendingStart=true;
            signal();
        }
        worker.post(()->{
            try {
                if(intent!=action() || writer==null || !writer.current(intent.turn) || turn==null)return;
                long now=SystemClock.elapsedRealtime();
                request(turn.press(intent.displayed,data.read(now),now));publish();
            } finally {
                if(starting){pendingStart=false;signal();}
            }
        });
    }
    String error(){return error!=null?error:stopReason.get();}
    BoardTurn.Phase phase(){return initialized==generation?phase:null;}
    LiveSensors.Snapshot read(){return initialized!=generation?empty:data.read(SystemClock.elapsedRealtime());}
}
