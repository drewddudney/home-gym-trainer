package app.homegym;

import android.annotation.SuppressLint;
import android.bluetooth.le.AdvertiseCallback;
import android.bluetooth.le.AdvertiseData;
import android.bluetooth.le.AdvertiseSettings;
import android.bluetooth.le.BluetoothLeAdvertiser;
import android.os.ParcelUuid;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.Map;

/** The one advertisement, switched on and off without costing anybody their link.
 *
 *  Android 6 signs a new Bluetooth client in for every advertisement and signs it out when the advertisement stops. The
 *  trainer's Bluetooth looks through its links whenever any client signs out, and ends every one that nobody holds. Nobody
 *  can hold a watch's link there: it does not know what kind of device a watch is, and refuses. So each stop cut every link.
 *  Here the first client stays signed in, and further advertisements are started and stopped with it. Where Android looks
 *  different from the one of the trainer nothing of this is done, and quiet() says so.
 *
 *  All calls on the link's thread. Permissions: see WatchBluetooth. */
@SuppressLint("MissingPermission")
final class WatchAdvert {
    interface Answer {void on(int error);}
    interface Post {void later(Runnable r);}       // on the link's thread
    private final BluetoothLeAdvertiser le;
    private final Post own;
    private final WatchBluetooth.Journal journal;
    private final Answer answer;
    private AdvertiseCallback now,kept;            // now: what was asked for last, null = off the air. kept: the callback of the client that stays
    private Object gatt;                           // Android's way to the Bluetooth service
    private int client;                            // 0 = none stays
    private boolean never;

    WatchAdvert(BluetoothLeAdvertiser le,Post own,WatchBluetooth.Journal journal,Answer answer) {
        this.le=le;this.own=own;this.journal=journal;this.answer=answer;
    }
    /** The next stop() leaves all links alone, as far as Android is concerned. */
    boolean quiet(){return client>0;}

    void start(boolean quick) {
        if(client>0) {
            now=kept;
            if(!tell("startMultiAdvertising",new Class<?>[]{int.class,AdvertiseData.class,AdvertiseData.class,AdvertiseSettings.class},client,data(),null,settings(quick)))heard(kept,-1);
            return;
        }
        AdvertiseCallback mine=new AdvertiseCallback() {
            @Override public void onStartSuccess(AdvertiseSettings s){heard(this,0);}
            @Override public void onStartFailure(int code){heard(this,code==0?-1:code);}
        };
        now=mine;
        try{le.startAdvertising(settings(quick),data(),mine);}
        catch(RuntimeException refused){journal.line("HR_BRIDGE_ADVERTISE_REFUSED "+refused);heard(mine,-1);}
    }
    private void heard(AdvertiseCallback me,int code) {
        own.later(()->{
            if(now!=me)return;
            if(code==0)keep(me);
            else {now=null;release();}             // a client that cannot advertise is of no use; the next one is new
            answer.on(code);
        });
    }
    void stop() {
        AdvertiseCallback mine=now;
        now=null;
        if(mine==null)return;
        if(client>0 && tell("stopMultiAdvertising",new Class<?>[]{int.class},client))return;
        try{le.stopAdvertising(mine);}catch(RuntimeException off){journal.line("HR_BRIDGE_ADVERTISE_STOP_FAILED "+off);}
    }
    void close(){stop();release();}
    private void release() {
        if(client==0)return;
        tell("stopMultiAdvertising",new Class<?>[]{int.class},client);
        tell("unregisterClient",new Class<?>[]{int.class},client);
        client=0;gatt=null;kept=null;
    }
    private static AdvertiseSettings settings(boolean quick) {
        // Four a second; ten while somebody without a link is lifting: a second and a half sooner back.
        return new AdvertiseSettings.Builder().setAdvertiseMode(quick?AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY:AdvertiseSettings.ADVERTISE_MODE_BALANCED)
                .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM).setConnectable(true).setTimeout(0).build();
    }
    private static AdvertiseData data() {
        return new AdvertiseData.Builder().setIncludeDeviceName(false).setIncludeTxPowerLevel(false)
                .addServiceUuid(new ParcelUuid(WatchPackets.id(WatchPackets.SERVICE))).build();
    }

    private static Class<?> service() throws ClassNotFoundException {return Class.forName("android.bluetooth.IBluetoothGatt");}
    private boolean tell(String what,Class<?>[] types,Object... values) {
        try{service().getMethod(what,types).invoke(gatt,values);return true;}
        catch(ReflectiveOperationException | RuntimeException refused) {
            journal.line("HR_BRIDGE_CLIENT_FAILED "+what+" "+(refused.getCause()==null?refused:refused.getCause()));
            return false;
        }
    }
    /** From here on Android's own record of this advertisement cannot sign its client out. */
    @SuppressLint({"PrivateApi","DiscouragedPrivateApi","SoonBlockedPrivateApi"})
    private void keep(AdvertiseCallback mine) {
        if(client>0 || never)return;
        try {
            Field all=BluetoothLeAdvertiser.class.getDeclaredField("mLeAdvertisers");
            all.setAccessible(true);
            Object record=((Map<?,?>)all.get(le)).get(mine);
            Field id=record.getClass().getDeclaredField("mClientIf"),way=record.getClass().getDeclaredField("mBluetoothGatt");
            id.setAccessible(true);way.setAccessible(true);
            Class<?> service=service();
            service.getMethod("startMultiAdvertising",int.class,AdvertiseData.class,AdvertiseData.class,AdvertiseSettings.class);
            service.getMethod("stopMultiAdvertising",int.class);service.getMethod("unregisterClient",int.class);
            synchronized(record) {                 // Android's lock on it
                int n=id.getInt(record);
                Object real=way.get(record);
                if(n<=0 || real==null)throw new IllegalStateException("client "+n);
                way.set(record,Proxy.newProxyInstance(WatchAdvert.class.getClassLoader(),new Class<?>[]{service},(proxy,method,values)->{
                    if(method.getName().equals("unregisterClient"))return null;
                    try{return method.invoke(real,values);}catch(InvocationTargetException e){throw e.getCause();}
                }));
                gatt=real;client=n;kept=mine;
            }
            journal.line("HR_BRIDGE_CLIENT_KEPT "+client);
        } catch(ReflectiveOperationException | RuntimeException other) {
            never=true;
            journal.line("HR_BRIDGE_CLIENT_NOT_KEPT "+other);
        }
    }
}
