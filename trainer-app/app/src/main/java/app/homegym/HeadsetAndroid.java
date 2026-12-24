package app.homegym;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothA2dp;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothClass;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Handler;
import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Android 6's own Bluetooth. Connecting headphones is a call that Android hides from ordinary apps but does not refuse them
 *  (BluetoothA2dp.connect); where it is missing, the page says so. */
@SuppressLint("MissingPermission")                         // in the manifest; later Androids want more, and there is no trainer on them
final class HeadsetAndroid implements HeadsetPort {
    private final Context app;
    private final Handler own;
    private final AudioManager audio;
    private final BluetoothAdapter adapter;
    private final Map<String,Device> found=new LinkedHashMap<>();
    private BluetoothA2dp sound;
    private boolean asked,looking;
    private String pairing="";

    /** app: the application. news: something has changed, on our own thread. */
    HeadsetAndroid(Context app,Handler own,Runnable news) {
        this.app=app;this.own=own;
        audio=(AudioManager)app.getSystemService(Context.AUDIO_SERVICE);
        adapter=BluetoothAdapter.getDefaultAdapter();
        audio.registerAudioDeviceCallback(new AudioDeviceCallback() {
            @Override public void onAudioDevicesAdded(AudioDeviceInfo[] a){news.run();}
            @Override public void onAudioDevicesRemoved(AudioDeviceInfo[] a){news.run();}
        },own);
        if(adapter==null)return;
        IntentFilter f=new IntentFilter(BluetoothDevice.ACTION_FOUND);
        f.addAction(BluetoothDevice.ACTION_NAME_CHANGED);
        f.addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED);
        f.addAction(BluetoothDevice.ACTION_PAIRING_REQUEST);
        f.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
        f.addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED);
        f.setPriority(IntentFilter.SYSTEM_HIGH_PRIORITY-1);
        app.registerReceiver(new BroadcastReceiver() {
            @Override public void onReceive(Context c,Intent i) {
                BluetoothDevice d=i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                String what=String.valueOf(i.getAction());
                if(d!=null && (what.equals(BluetoothDevice.ACTION_FOUND) || what.equals(BluetoothDevice.ACTION_NAME_CHANGED)))found(d,i);
                if(d!=null && what.equals(BluetoothDevice.ACTION_PAIRING_REQUEST) && d.getAddress().equals(pairing)
                        && i.getIntExtra(BluetoothDevice.EXTRA_PAIRING_VARIANT,-1)==BluetoothDevice.PAIRING_VARIANT_PIN) {
                    // Old headphones want a number, and it is always this one. Nobody can type it into them.
                    if(d.setPin(new byte[]{'0','0','0','0'}) && isOrderedBroadcast())abortBroadcast();
                }
                news.run();
            }
        },f,null,own);
    }
    private void found(BluetoothDevice d,Intent i) {
        String name=i.getStringExtra(BluetoothDevice.EXTRA_NAME);
        Device x=device(d,name==null?"":name);
        boolean known=found.containsKey(d.getAddress());
        if(x!=null && (known || i.getAction().equals(BluetoothDevice.ACTION_FOUND)))found.put(x.address,x);
    }
    /** null: nothing to listen with. */
    private Device device(BluetoothDevice d,String news) {
        BluetoothClass c=d.getBluetoothClass();
        if(c==null || d.getType()==BluetoothDevice.DEVICE_TYPE_LE)return null;
        HeadsetList.Kind k=HeadsetList.kind(c.getDeviceClass(),c.hasService(BluetoothClass.Service.RENDER));
        if(k==null)return null;
        String name=d.getName();
        int bond=d.getBondState(),link=sound==null?BluetoothProfile.STATE_DISCONNECTED:sound.getConnectionState(d);
        return new Device(d.getAddress(),name!=null && !name.trim().isEmpty()?name.trim():news.trim(),k,
                bond==BluetoothDevice.BOND_BONDED?Bond.PAIRED:bond==BluetoothDevice.BOND_BONDING?Bond.PAIRING:Bond.NEW,
                link==BluetoothProfile.STATE_CONNECTED?Link.LINKED:link==BluetoothProfile.STATE_CONNECTING?Link.CALLING
                        :link==BluetoothProfile.STATE_DISCONNECTING?Link.LEAVING:Link.AWAY);
    }
    @Override public Radio radio() {
        if(adapter==null)return Radio.NONE;
        int s=adapter.getState();
        return s==BluetoothAdapter.STATE_ON?Radio.ON:s==BluetoothAdapter.STATE_OFF?Radio.OFF:Radio.CHANGING;
    }
    @Override public void turnOn(){if(adapter!=null)adapter.enable();}
    @Override public boolean ready() {
        if(sound==null && !asked && radio()==Radio.ON)asked=adapter.getProfileProxy(app,new BluetoothProfile.ServiceListener() {
            @Override public void onServiceConnected(int profile,BluetoothProfile p){own.post(()->sound=(BluetoothA2dp)p);}
            @Override public void onServiceDisconnected(int profile){own.post(()->{sound=null;asked=false;});}
        },BluetoothProfile.A2DP);
        return sound!=null;
    }
    @Override public List<Device> devices() {
        List<Device> all=new ArrayList<>();
        if(radio()!=Radio.ON)return all;
        Map<String,Device> rest=new LinkedHashMap<>(found);
        for(BluetoothDevice d:adapter.getBondedDevices()) {
            Device x=device(d,"");
            rest.remove(d.getAddress());
            if(x!=null)all.add(x);
        }
        for(Device x:rest.values()){Device now=device(adapter.getRemoteDevice(x.address),x.name);all.add(now==null?x:now);}
        return all;
    }
    @Override public boolean musicActive(){return audio.isMusicActive();}
    @Override public boolean search(){found.clear();return looking=adapter.startDiscovery();}
    @Override public boolean searching(){return adapter.isDiscovering();}
    @Override public void still(){if(looking && adapter!=null)adapter.cancelDiscovery();looking=false;}
    @Override public boolean pair(String address){still();pairing=address;return adapter.getRemoteDevice(address).createBond();}
    @Override public void unpair(String address) {
        pairing="";
        hidden(BluetoothDevice.class,adapter.getRemoteDevice(address),"cancelBondProcess");
    }
    @Override public Answer connect(String address) {
        still();
        if(sound==null)return Answer.REFUSED;
        BluetoothDevice d=adapter.getRemoteDevice(address);
        // Somebody may have switched its sound off in Android's page. 100 = on; a refusal shows in the call that matters.
        try{BluetoothA2dp.class.getMethod("setPriority",BluetoothDevice.class,int.class).invoke(sound,d,100);}
        catch(ReflectiveOperationException | RuntimeException none){/* the next call decides */}
        return hidden(BluetoothA2dp.class,sound,"connect",d);
    }
    @Override public Answer disconnect(String address) {
        return sound==null?Answer.REFUSED:hidden(BluetoothA2dp.class,sound,"disconnect",adapter.getRemoteDevice(address));
    }
    @Override public Answer forget(String address) {
        found.remove(address);
        return hidden(BluetoothDevice.class,adapter.getRemoteDevice(address),"removeBond");
    }
    /** A call Android 6 has but does not show. Nothing it can do ends the app. */
    static Answer hidden(Class<?> c,Object on,String name,BluetoothDevice... d) {
        try {
            Object said=(d.length==0?c.getMethod(name):c.getMethod(name,BluetoothDevice.class)).invoke(on,(Object[])d);
            return Boolean.FALSE.equals(said)?Answer.REFUSED:Answer.OK;
        } catch(NoSuchMethodException | IllegalAccessException none){return Answer.MISSING;}
        catch(InvocationTargetException | RuntimeException refused){return Answer.REFUSED;}
    }
    @Override public boolean heard() {
        for(AudioDeviceInfo i:audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS))if(i.getType()==AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)return true;
        return false;
    }
}
