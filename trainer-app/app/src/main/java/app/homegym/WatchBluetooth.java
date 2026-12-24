package app.homegym;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattServer;
import android.bluetooth.BluetoothGattServerCallback;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.le.AdvertiseCallback;
import android.bluetooth.le.AdvertiseData;
import android.bluetooth.le.AdvertiseSettings;
import android.bluetooth.le.BluetoothLeAdvertiser;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Handler;
import android.os.ParcelUuid;
import android.os.SystemClock;
import android.system.ErrnoException;
import android.system.Os;
import android.system.StructStat;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Android's side of the watch link: one GATT server, one advertisement. Every callback is handed to the link's thread, every
 *  ordinary call is made there. The optional link update has its own worker. Written for Android 6, the trainer's version. Newer ones want
 *  permissions we do not ask for; a refusal ends in the journal. */
@SuppressLint("MissingPermission")
final class WatchBluetooth implements WatchRadio {
    interface Journal {void line(String text);}
    private static final UUID CCCD=UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");
    /** Four a second. LOW_LATENCY (ten a second) would bring a lost watch back a little sooner, but takes air from the headphones. */
    private static final int MODE=AdvertiseSettings.ADVERTISE_MODE_BALANCED,POWER=AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM;
    private final Context app;
    private final Handler own;
    private final Journal journal;
    private Ear ear;
    private BluetoothManager manager;
    private BluetoothGattServer server;
    private volatile Callback callback;
    private final ThreadPoolExecutor updates=new ThreadPoolExecutor(0,1,15,TimeUnit.SECONDS,new ArrayBlockingQueue<>(2));
    private BluetoothLeAdvertiser advertiser;
    private AdvertiseCallback advert;
    private final Map<Integer,BluetoothGattCharacteristic> ports=new HashMap<>();
    private final Map<String,BluetoothDevice> devices=new HashMap<>();
    private BroadcastReceiver listener;

    WatchBluetooth(Context app,Handler own,Journal journal){this.app=app;this.own=own;this.journal=journal;}

    @Override public void open(Ear ear) {
        this.ear=ear;
        manager=(BluetoothManager)app.getSystemService(Context.BLUETOOTH_SERVICE);
        BluetoothAdapter adapter=manager==null?null:manager.getAdapter();
        if(adapter==null){ear.gone("This device has no Bluetooth");return;}
        listener=new BroadcastReceiver(){@Override public void onReceive(Context c,Intent i) {
            int to=i.getIntExtra(BluetoothAdapter.EXTRA_STATE,BluetoothAdapter.ERROR);
            if(to==BluetoothAdapter.STATE_ON)safely(WatchBluetooth.this::serve);
            else if(to==BluetoothAdapter.STATE_TURNING_OFF || to==BluetoothAdapter.STATE_OFF)safely(()->off("Bluetooth is off"));
        }};
        app.registerReceiver(listener,new IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),null,own);
        if(adapter.isEnabled())serve();
        else ear.gone("Bluetooth is off");
    }
    @Override public void close() {
        if(listener!=null)app.unregisterReceiver(listener);
        listener=null;
        down();
        ear=null;
    }
    private void off(String why){down();if(ear!=null)ear.gone(why);}
    private void down() {
        callback=null;
        silence();
        if(server!=null)try{server.close();}catch(RuntimeException e){journal.line("HR_BRIDGE_CLOSE_FAILED "+e);}
        server=null;advertiser=null;
        ports.clear();devices.clear();
    }
    private void serve() {
        if(server!=null || ear==null)return;
        BluetoothAdapter adapter=manager.getAdapter();
        advertiser=adapter==null?null:adapter.getBluetoothLeAdvertiser();
        if(advertiser==null){ear.gone("This Bluetooth cannot be found by a watch");return;}
        BluetoothGattServer s;
        callback=new Callback();
        try{s=manager.openGattServer(app,callback);}
        catch(RuntimeException refused){s=null;journal.line("HR_BRIDGE_SERVER_FAILED "+refused);}
        if(s==null){off("Bluetooth does not answer");return;}
        server=s;
        BluetoothGattService service=new BluetoothGattService(WatchPackets.id(WatchPackets.SERVICE),BluetoothGattService.SERVICE_TYPE_PRIMARY);
        for(Port p:Port.values()) {
            BluetoothGattCharacteristic c=new BluetoothGattCharacteristic(WatchPackets.id(p.digit),p.properties,p.permissions);
            if(p.tells())c.addDescriptor(new BluetoothGattDescriptor(CCCD,BluetoothGattDescriptor.PERMISSION_READ|BluetoothGattDescriptor.PERMISSION_WRITE));
            service.addCharacteristic(c);
            ports.put(p.digit,c);
        }
        if(!s.addService(service))off("Bluetooth does not answer");
    }

    @Override public void advertise() {
        AdvertiseCallback mine=new AdvertiseCallback() {
            @Override public void onStartSuccess(AdvertiseSettings now){answer(this,0);}
            @Override public void onStartFailure(int code){answer(this,code==0?-1:code);}
            private void answer(AdvertiseCallback me,int code){hear(()->{if(advert==me){if(code!=0)advert=null;ear.advertising(code);}});}
        };
        advert=mine;
        try {
            advertiser.startAdvertising(new AdvertiseSettings.Builder().setAdvertiseMode(MODE).setTxPowerLevel(POWER).setConnectable(true).setTimeout(0).build(),
                    new AdvertiseData.Builder().setIncludeDeviceName(false).setIncludeTxPowerLevel(false)
                            .addServiceUuid(new ParcelUuid(WatchPackets.id(WatchPackets.SERVICE))).build(),mine);
        } catch(RuntimeException refused) {
            journal.line("HR_BRIDGE_ADVERTISE_REFUSED "+refused);
            mine.onStartFailure(-1);
        }
    }
    @Override public void silence() {
        AdvertiseCallback mine=advert;
        advert=null;
        if(mine==null || advertiser==null)return;
        try{advertiser.stopAdvertising(mine);}catch(RuntimeException off){journal.line("HR_BRIDGE_ADVERTISE_STOP_FAILED "+off);}
    }
    @Override public boolean hold(String address) {
        BluetoothDevice d=devices.get(address);
        // For a link that is gone already connect() would start calling the watch, and nothing else gets through meanwhile.
        try{return server!=null && d!=null && manager.getConnectionState(d,BluetoothProfile.GATT_SERVER)==BluetoothProfile.STATE_CONNECTED && server.connect(d,false);}
        catch(RuntimeException refused){journal.line("HR_BRIDGE_HOLD_FAILED "+refused);return false;}
    }
    // Root verifies the actual mappings at enable. Revoke on a new boot, process or image, even with the file left behind.
    static final String PATIENCE="watch-patience";
    static boolean matches(String line,String boot,String process,String image) {
        if(line==null || boot.length()!=36 || process==null || !image.matches("[0-9]+:[0-9]+"))return false;
        String[] fields=process.split(" ");
        return fields.length>=22 && fields[0].matches("[1-9][0-9]*") && fields[21].matches("[0-9]+")
                && line.equals(boot+" "+fields[0]+" "+fields[21]+" "+image);
    }
    private boolean wanted() throws IOException,ErrnoException {
        File file=new File(app.getFilesDir(),PATIENCE);
        if(!file.isFile())return false;
        try(BufferedReader in=new BufferedReader(new FileReader(file))) {
            String line=in.readLine();
            if(line==null || in.readLine()!=null)return false;
            String[] fields=line.split(" ");
            if(fields.length!=4 || !fields[1].matches("[1-9][0-9]*"))return false;
            StructStat lib=Os.stat("/system/lib/hw/bluetooth.default.so");
            try(BufferedReader stat=new BufferedReader(new FileReader("/proc/"+fields[1]+"/stat"))) {
                return matches(line,WorkoutClock.boot(),stat.readLine(),lib.st_dev+":"+lib.st_ino);
            }
        }
    }
    @Override public void patience(String address,Request request) {
        Callback origin=callback;
        BluetoothGattServer opened=server;
        BluetoothManager service=manager;
        BluetoothDevice device=devices.get(address);
        Object token=origin==null?null:origin.processed.get(address);
        if(opened==null || device==null || token==null){request.done("gone");return;}
        try {
            updates.execute(()->{
                String result=ask(request,origin,token,opened,service,device);
                own.post(()->safely(()->{if(origin==callback && token==origin.links.get(address))request.done(result);}));
            });
        } catch(RejectedExecutionException busy){request.done("busy");}
    }
    /** Reuse the server's service. Never dial. Android may store preferences if a peer vanishes during the call. */
    @SuppressLint({"PrivateApi","DiscouragedPrivateApi"})
    private String ask(Request request,Callback origin,Object token,BluetoothGattServer opened,BluetoothManager manager,BluetoothDevice device) {
        try {
            if(!request.current() || !wanted())return "";
            Class<?> service=Class.forName("android.bluetooth.IBluetoothGatt");
            for(Field line:BluetoothGattServer.class.getDeclaredFields())if(line.getType()==service) {
                line.setAccessible(true);
                Object remote=line.get(opened);
                java.lang.reflect.Method update=service.getMethod("connectionParameterUpdate",int.class,String.class,int.class);
                String address=device.getAddress();
                if(manager.getConnectionState(device,BluetoothProfile.GATT_SERVER)!=BluetoothProfile.STATE_CONNECTED ||
                        !wanted() || origin!=callback || token!=origin.links.get(address) || !request.current())return "gone";
                update.invoke(remote,0,address,BluetoothGatt.CONNECTION_PRIORITY_BALANCED);
                return ASKED;
            }
            return "failed:no service";
        } catch(ReflectiveOperationException | RuntimeException | IOException | ErrnoException refused) {
            return "failed:"+(refused.getCause()==null?refused:refused.getCause()).getClass().getSimpleName();
        }
    }
    @Override public Current current(String address) {
        Callback c=callback;
        Object token=c==null?null:c.processed.get(address);
        Object stop=c==null?null:c.stop;
        return ()->token!=null && callback==c && c.links.get(address)==token && c.stop==stop;
    }
    @Override public boolean tell(String address,int digit,byte[] value) {
        BluetoothDevice d=devices.get(address);
        BluetoothGattCharacteristic c=ports.get(digit);
        if(server==null || d==null || c==null)return false;
        try{return c.setValue(value) && server.notifyCharacteristicChanged(d,c,false);}
        catch(RuntimeException refused){journal.line("HR_BRIDGE_NOTIFY_FAILED "+refused);return false;}
    }
    @Override public void answer(String address,int request,int status,int offset,byte[] value) {
        BluetoothDevice d=devices.get(address);
        if(server==null || d==null)return;
        try{server.sendResponse(d,request,status,offset,value);}
        catch(RuntimeException refused){journal.line("HR_BRIDGE_RESPOND_FAILED "+refused);}
    }

    /** News of Android for the ear, in the order they came. A fault here must not end the app. */
    private void hear(Runnable r){own.post(()->safely(()->{if(ear!=null && server!=null)r.run();}));}
    private void safely(Runnable r) {
        try{r.run();}
        catch(RuntimeException e){journal.line("HR_BRIDGE_FAULT "+e);}
    }
    private String known(BluetoothDevice d){devices.put(d.getAddress(),d);return d.getAddress();}
    private final class Callback extends BluetoothGattServerCallback {
        // Binder can already know of a reconnect while own is still processing the old link.
        final ConcurrentHashMap<String,Object> links=new ConcurrentHashMap<>();
        volatile Object stop=new Object();
        final Map<String,Object> processed=new HashMap<>();
        private void hear(Runnable r){WatchBluetooth.this.hear(()->{if(callback==this)r.run();});}
        @Override public void onServiceAdded(int status,BluetoothGattService s) {
            hear(()->{
                if(status==0)ear.ready();
                else {journal.line("HR_BRIDGE_SERVICE_FAILED status="+status);off("Bluetooth does not answer");}
            });
        }
        @Override public synchronized void onConnectionStateChange(BluetoothDevice d,int status,int state) {
            if(state==BluetoothProfile.STATE_CONNECTED && status==0)links.putIfAbsent(d.getAddress(),new Object());
            else links.remove(d.getAddress());
            Object token=links.get(d.getAddress());
            hear(()->{
                String a=known(d);
                if(token!=null){processed.put(a,token);ear.connected(a,status);}
                else {processed.remove(a);ear.disconnected(a,status);devices.remove(a);}
            });
        }
        @Override public void onCharacteristicReadRequest(BluetoothDevice d,int request,int offset,BluetoothGattCharacteristic c) {
            hear(()->ear.read(known(d),request,WatchPackets.digit(c.getUuid()),offset));
        }
        @Override public void onCharacteristicWriteRequest(BluetoothDevice d,int request,BluetoothGattCharacteristic c,boolean prepared,boolean answer,int offset,byte[] value) {
            long received=SystemClock.elapsedRealtime();
            String address=d.getAddress();
            Object token=links.get(address);
            int digit=WatchPackets.digit(c.getUuid());
            WatchPackets.Command command=digit==WatchPackets.COMMAND_IN?WatchPackets.command(value):null;
            if(command!=null && command.cancelsOn())stop=new Object();
            hear(()->{
                if(command==null || !command.urgent()) {
                    // A received End still belongs to the processed connection if a disconnect is queued behind it.
                    if(token==null || token!=processed.get(address))return;
                    if(token!=links.get(address) && (command==null || command.what!=WatchPackets.END))return;
                    if(prepared || offset!=0){if(answer)answer(known(d),request,REFUSED,offset,null);return;}
                }
                ear.write(known(d),request,digit,value,answer,received);
            });
        }
        @Override public void onDescriptorWriteRequest(BluetoothDevice d,int request,BluetoothGattDescriptor c,boolean prepared,boolean answer,int offset,byte[] value) {
            hear(()->ear.subscribed(known(d),request,port(c),value,answer));
        }
        @Override public void onDescriptorReadRequest(BluetoothDevice d,int request,int offset,BluetoothGattDescriptor c) {
            hear(()->ear.subscription(known(d),request,port(c)));
        }
        @Override public void onNotificationSent(BluetoothDevice d,int status){hear(()->ear.sent());}
        private int port(BluetoothGattDescriptor c) {
            return !CCCD.equals(c.getUuid()) || c.getCharacteristic()==null?0:WatchPackets.digit(c.getCharacteristic().getUuid());
        }
    }
}
