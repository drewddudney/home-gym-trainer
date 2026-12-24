package app.homegym;

import android.content.*;
import android.os.*;
import android.util.Log;

/** One connection to the motor service. The app and the guard each have their own, with their own listener name.
 *  Reconnects by itself until close(). Knows nothing about weight; it only refuses what Arming refuses. */
final class MotorBinder implements ServiceConnection {
    interface Events {
        /** Messages can be sent now. Always comes before the first message() and status() of a connection. */
        void up();
        void down();
        void message(String json,long receivedMs);
        void status(int linkStatus,long receivedMs);
    }
    private static final String API="com.riptlabs.common.mcb.IRiptMcbService",CALLBACK=API+"Listener";
    private static final int GET_STATE=2,SEND=3,REMOVE=5,ADD=7;
    private static final long REBIND_MS=5000;
    private static final int TOO_LONG=262148;

    private final Context app;
    private final MotorEndpoint endpoint;
    private final String name;
    private final Events events;
    private Handler work;                       // one thread for connecting only. send() runs on the caller's thread
    private volatile boolean open;
    private volatile String problem="";
    private volatile IBinder remote;            // set while up
    private volatile Listener listener;
    private boolean bound;                      // work thread

    MotorBinder(Context c,MotorEndpoint e,String listenerName,Events events) {
        app=c.getApplicationContext()==null?c:c.getApplicationContext();
        endpoint=e;name=listenerName;this.events=events;
    }
    /** Returns at once. Any thread; repeated calls do nothing. */
    synchronized void open() {
        if(open || endpoint==MotorEndpoint.NONE)return;
        open=true;
        if(work==null) {
            HandlerThread thread=new HandlerThread("motor-bind");thread.start();
            work=new Handler(thread.getLooper());
        }
        work.post(bind);
    }
    /** Returns at once; unregisters and unbinds in the background. The object can be opened again. */
    synchronized void close() {
        if(!open)return;
        open=false;
        work.removeCallbacksAndMessages(null);
        work.post(()->{drop();unbind();});
    }
    boolean up(){return remote!=null;}
    /** Why there is no connection and none will come, or "". */
    String problem(){return problem;}
    /** Registers again and asks for the link status. For a service that says "connected" but went silent. */
    synchronized void refresh(){if(open)work.post(()->{if(remote!=null)register(remote);});}

    /** Blocks while the service is busy, for good when it hangs. false: refused, not connected or not taken. true proves nothing. */
    boolean send(MotorMessages.Message m) {
        int cap=m.spec==null && !m.engage()?0:endpoint.cap(app);
        IBinder to=remote;
        if(to==null || !Arming.permits(endpoint.level(),cap,m) || !ModeLock.allows(m.spec,endpoint==MotorEndpoint.SIMULATOR))return false;
        try{return call(to,SEND,null,m.json)==1;}
        catch(Exception gone){return false;}
    }

    private final Runnable bind=new Runnable() {
        @Override public void run() {
            if(!open || remote!=null)return;
            unbind();
            try {
                endpoint.verify(app);
                problem="";
                Intent to=new Intent(endpoint.action()).setComponent(endpoint.service());
                bound=app.bindService(to,MotorBinder.this,Context.BIND_AUTO_CREATE);
                if(!bound)throw new IllegalStateException("not bound");
            } catch(Exception refused) {
                problem="Motor service not available";
                Log.w("HomeGymMotor","bind "+refused.getClass().getSimpleName());
            }
            // Android reconnects a restarted service by itself. This is for the times it does not.
            work.removeCallbacks(this);
            work.postDelayed(this,REBIND_MS);
        }
    };
    private void unbind() {
        if(bound)try{app.unbindService(this);}catch(RuntimeException gone){}
        bound=false;
    }
    /** work thread */
    private void connected(IBinder service) {
        if(!open || service==remote)return;
        try {
            if(!API.equals(service.getInterfaceDescriptor()))throw new SecurityException("interface");
            remote=service;
            events.up();
            register(service);
        } catch(Exception refused) {
            Log.w("HomeGymMotor","connect "+refused.getClass().getSimpleName());
            lost();
        }
    }
    private void register(IBinder service) {
        try {
            Listener old=listener,now=new Listener(endpoint.verify(app));
            if(old!=null)call(service,REMOVE,old,null);
            listener=now;
            call(service,ADD,now,name);
            int status=call(service,GET_STATE,null,null);
            if(open && service==remote)events.status(status,SystemClock.elapsedRealtime());
        } catch(Exception gone){lost();}
    }
    /** work thread. Tell once, then try again. */
    private void lost() {
        boolean was=remote!=null;
        remote=null;listener=null;
        if(was && open)events.down();
        if(open){work.removeCallbacks(bind);work.postDelayed(bind,REBIND_MS);}
    }
    private void drop() {
        IBinder service=remote;Listener mine=listener;
        remote=null;listener=null;
        if(service!=null && mine!=null)try{call(service,REMOVE,mine,null);}catch(Exception gone){}
    }
    @Override public void onServiceConnected(ComponentName n,IBinder service){post(()->connected(service));}
    @Override public void onServiceDisconnected(ComponentName n) {
        IBinder was=remote;
        post(()->{if(remote==was)lost();});
    }
    private synchronized void post(Runnable r){if(open)work.post(r);}

    private static int call(IBinder to,int code,IBinder listener,String text) throws RemoteException {
        Parcel in=Parcel.obtain(),out=Parcel.obtain();
        try {
            in.writeInterfaceToken(API);
            if(listener!=null)in.writeStrongBinder(listener);
            if(text!=null)in.writeString(text);
            if(!to.transact(code,in,out,0))throw new RemoteException();
            out.readException();
            return code==GET_STATE || code==SEND?out.readInt():0;
        } finally{in.recycle();out.recycle();}
    }
    private final class Listener extends Binder implements IInterface {
        private final int uid;
        Listener(int uid){this.uid=uid;attachInterface(this,CALLBACK);}
        @Override public IBinder asBinder(){return this;}
        @Override protected boolean onTransact(int code,Parcel in,Parcel out,int flags) throws RemoteException {
            if(code==INTERFACE_TRANSACTION){if(out!=null)out.writeString(CALLBACK);return true;}
            if((code!=1 && code!=2) || Binder.getCallingUid()!=uid)return super.onTransact(code,in,out,flags);
            long now=SystemClock.elapsedRealtime();
            in.enforceInterface(CALLBACK);
            if(!open || listener!=this || in.dataAvail()>TOO_LONG)return true;
            if(code==1)events.status(in.readInt(),now);
            else {String json=in.readString();if(json!=null)events.message(json,now);}
            return true;
        }
    }
}
