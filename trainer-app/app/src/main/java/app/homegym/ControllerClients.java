package app.homegym;

import android.app.ActivityManager;
import android.app.ActivityManager.RunningAppProcessInfo;
import android.app.ActivityManager.RunningServiceInfo;
import android.content.ComponentName;
import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.SystemClock;
import java.util.List;

/** Android 6 observations are a veto, never a reservation. One instance per bind.
 * Keep these system calls off the UI, the sensor thread and the stop path. */
final class ControllerClients {
    private static final String STOCK=HouseholdOut.MAKER;
    private static final String[] OTHERS=Permit.here().others;
    private static final int LIMIT=512;
    private final StockGuard guard=new StockGuard();
    private final ActivityManager manager;
    private final ComponentName target;
    private final Runnable changed;
    private final HandlerThread thread=new HandlerThread("Controller clients");
    private final Handler handler;
    private final boolean lab;
    private volatile boolean focused,closed;
    private volatile int clients=-1;
    private volatile boolean canClean;
    private volatile boolean asked;
    private int servicePid;
    private volatile boolean filtered,stockVisible,householdVisible;
    private volatile String processName;
    private StockGuard.State lastState;
    private IBinder binder;
    private int uid;
    private static long lastRequest=-5000;

    ControllerClients(Context context,ComponentName target,boolean lab,Runnable changed){
        this.target=target;this.changed=changed;this.lab=lab;
        manager=(ActivityManager)context.getSystemService(Context.ACTIVITY_SERVICE);
        thread.start();handler=new Handler(thread.getLooper());
    }
    void focus(boolean hasFocus){
        synchronized(guard){
            focused=hasFocus;
            guard.focus(hasFocus,SystemClock.elapsedRealtime());
        }
    }
    void bound(IBinder remote,int expectedUid,String expectedProcess){
        handler.post(()->{
            binder=remote;uid=expectedUid;processName=expectedProcess;
            poll();
        });
    }
    StockGuard.State state(){
        synchronized(guard){return guard.state(SystemClock.elapsedRealtime());}
    }
    boolean clear(){return !closed && focused && state()==StockGuard.State.CLEAR;}
    void close(){
        closed=true;focus(false);thread.quitSafely();
    }

    static final class Snapshot {
        boolean stock,household,own,cached,stockService,filtered;
        int count=-1;
    }
    @SuppressWarnings("deprecation")
    private Snapshot scan(){
        Snapshot out=new Snapshot();
        if(Build.VERSION.SDK_INT!=23 || manager==null)return out;
        List<RunningServiceInfo> services=manager.getRunningServices(LIMIT);
        if(services==null || services.size()>=LIMIT)return out;
        RunningServiceInfo match=null;
        for(RunningServiceInfo s:services){
            if(s==null || s.service==null)return out;
            String pkg=s.service.getPackageName();
            if(STOCK.equals(pkg)){out.stock=true;out.stockService=true;}
            for(String other:OTHERS)if(other.equals(pkg))out.household=true;
            if(target.equals(s.service)){
                if(match!=null)return out;
                match=s;
            }
        }
        if(match==null || match.pid<=0 || match.uid!=uid || match.restarting!=0
                || match.process==null || !match.process.equals(processName)
                || binder==null || !binder.isBinderAlive())return out;
        if(servicePid==0)servicePid=match.pid;
        if(match.pid!=servicePid)return out;
        out.own=true;out.count=match.clientCount;
        List<RunningAppProcessInfo> running=manager.getRunningAppProcesses();
        if(running==null || running.isEmpty()){out.count=-1;return out;}
        boolean ownProcess=false,serviceProcess=false,incomplete=false;
        int stockCount=0;
        for(RunningAppProcessInfo p:running){
            if(p==null || p.pid<=0 || p.processName==null){incomplete=true;continue;}
            if(p.pid==match.pid){
                if(p.uid!=match.uid || !p.processName.equals(match.process))incomplete=true;
                else serviceProcess=true;
            }
            if(p.pid==android.os.Process.myPid())ownProcess=true;
            if(p.pkgList!=null)for(String packageName:p.pkgList){
                for(String other:OTHERS)if(other.equals(packageName))out.household=true;
                if(STOCK.equals(packageName) && !isPackage(p.processName,STOCK)){
                    out.stock=true;
                    out.stockService=true; // shared or unexpected process, never request cleanup
                }
            }
            for(String other:OTHERS)if(isPackage(p.processName,other))out.household=true;
            if(isPackage(p.processName,STOCK)){
                out.stock=true;stockCount++;
                out.cached=STOCK.equals(p.processName) && p.pkgList!=null && p.pkgList.length==1
                        && STOCK.equals(p.pkgList[0]) && p.uid==1000
                        && p.importance==RunningAppProcessInfo.IMPORTANCE_BACKGROUND;
            }
        }
        if(stockCount!=1)out.cached=false;
        // API 23 can hide the service process from another UID's app list.
        // The verified running-service identity, live binding and client count
        // are still required. A filtered app list blocks hardware checks.
        out.filtered=!serviceProcess;
        if(!ownProcess || incomplete || (out.filtered && !lab))out.own=false;
        return out;
    }
    private static boolean isPackage(String name,String pkg){
        return name!=null && (name.equals(pkg)||name.startsWith(pkg+":"));
    }
    private void poll(){
        if(closed)return;
        if(focused){
            long start=SystemClock.elapsedRealtime();
            Snapshot row;
            try {row=scan();} catch(RuntimeException unavailable){row=new Snapshot();}
            if(closed)return;
            int previous=clients;
            synchronized(guard){
                clients=row.count;filtered=row.filtered;
                stockVisible=row.stock;householdVisible=row.household;
                guard.observe(row.count,row.own,row.stock,row.household,start,SystemClock.elapsedRealtime());
            }
            boolean offer=cleanable(row);
            StockGuard.State next=state();
            boolean update=lastState!=next || previous!=clients || canClean!=offer;
            canClean=offer;lastState=next;
            if(update)changed.run();
        }
        if(!closed)handler.postDelayed(this::poll,StockGuard.POLL_MS);
    }
    private boolean cleanable(Snapshot row){
        return !asked && !closed && focused && guard.allowCachedExit(lab,row.stock,row.cached,
                row.stockService,row.household,row.own,row.count);
    }
    boolean offerCleanup(){return canClean && !asked && focused && !closed;}
    // Explicit monitor-only action for the cached stock app. Never target
    // the controller service or the household client. Recheck after the tap.
    interface IdleCheck {boolean idle();}
    void requestCleanup(IdleCheck check){
        if(!offerCleanup())return;
        handler.post(()->{
            if(!offerCleanup() || !check.idle())return;
            try{
                long start=SystemClock.elapsedRealtime();
                Snapshot row=scan();
                synchronized(ControllerClients.class){
                    long now=SystemClock.elapsedRealtime();
                    if(!cleanable(row) || now-start>=StockGuard.POLL_MS || now-lastRequest<5000
                            || !check.idle())return;
                    lastRequest=now; asked=true;
                    manager.killBackgroundProcesses(STOCK);
                }
            }catch(RuntimeException unavailable){canClean=false;}
            // A returned call is not proof of exit. The guard stays latched.
            changed.run();
        });
    }
    String label(){
        if(closed)return "DISCONNECTED";
        if(asked)return "REOPEN TO RECHECK";
        switch(state()){
            case HOUSEHOLD:return householdVisible?"ANOTHER APP IS ON":"ANOTHER APP WAS CONNECTED";
            case STOCK:return stockVisible?"ORIGINAL APP IS ON":"ORIGINAL APP WAS CONNECTED";
            case CLEAR:return "ONE BINDING OBSERVED";
            case OTHER_CLIENT:return clients>1?"OTHER CLIENT DETECTED":"EARLIER CLIENT CONFLICT";
            case NO_FOCUS:return "FOCUS LOST";
            case STALE:return "STALE CHECK";
            case WAITING:return "CHECKING";
            default:return filtered?"APP VISIBILITY LIMITED":"UNVERIFIED";
        }
    }
    int count(){return clients;}
    String observation(){
        synchronized(guard){
            return " count="+clients+" guard="+guard.state(SystemClock.elapsedRealtime())+" filtered="+filtered;
        }
    }
}
