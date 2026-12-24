package app.homegym;

import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Private protocol of the interlocked emulator fixture. A named listener is also
 * the remote death token. This class has no path to the trainer's controller.
 * The first reservation and all renewals are different operations. A lost
 * response must never result in a second acquisition.
 */
final class SimulatedControl implements ControlLease.Port {
    private static final int TAKE=7001, RENEW=7002, RELEASE=7003, SEND=7004, STOP=7005;
    private final IBinder service,listener;
    private final String api;
    private final AtomicBoolean stopped=new AtomicBoolean();
    private final CountDownLatch stopFinished=new CountDownLatch(1);
    private volatile boolean attempted;

    SimulatedControl(IBinder service, IBinder listener, String api) {
        if(!BoardLink.lab() || service==null || listener==null)throw new SecurityException();
        this.service=service;
        this.listener=listener;
        this.api=api;
    }

    @Override public boolean authorized() {
        return BoardLink.lab() && !stopped.get() && service.isBinderAlive();
    }
    @Override public boolean reserve(long duration) throws Exception {
        if(!authorized() || duration!=ControlLease.DURATION_MS)return false;
        int method=attempted?RENEW:TAKE;
        attempted=true;
        return transact(method,null) && !stopped.get();
    }
    @Override public boolean release() throws Exception {
        // Both STOP and RELEASE retire the listener on the server. Do not
        // compete with a pending STOP or use RELEASE as evidence of unloading.
        if(!attempted || !stopped.compareAndSet(false,true))return false;
        return transact(RELEASE,null);
    }
    boolean send(OrdinaryChannel.Packet packet) throws Exception {
        return attempted && authorized() && packet!=null && transact(SEND,packet) && !stopped.get();
    }
    void stop() {
        // Do not queue this behind the possibly blocked transaction or sensor loop.
        if(!stopped.compareAndSet(false,true))return;
        if(!attempted){stopFinished.countDown();return;}
        new Thread(()->{
            try {transact(STOP,null);}
            catch(Exception ignored) { /* The marker remains unresolved regardless of the reply. */ }
            finally {stopFinished.countDown();}
        },"Simulator stop").start();
    }
    // Worker cleanup only. Preserve the STOP token briefly before unregistering.
    // Unregister and the independent watchdog each force a rack on their own.
    void beforeUnregister() {
        if(!stopped.get())return;
        try {stopFinished.await(100,TimeUnit.MILLISECONDS);}
        catch(InterruptedException interrupted){Thread.currentThread().interrupt();}
    }
    private boolean transact(int code,OrdinaryChannel.Packet packet) throws RemoteException {
        if(!BoardLink.lab())throw new SecurityException();
        Parcel in=Parcel.obtain(),out=Parcel.obtain();
        try {
            in.writeInterfaceToken(api);
            in.writeStrongBinder(listener);
            if(code==TAKE || code==RENEW)in.writeLong(ControlLease.DURATION_MS);
            else if(code==SEND)in.writeString(packet.wire(true));
            if(code!=STOP && code!=RELEASE && stopped.get())return false;
            if(!service.transact(code,in,out,0))return false;
            out.readException();
            return out.dataAvail()==4 && out.readInt()==1;
        } finally {in.recycle();out.recycle();}
    }
}
