package app.homegym;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.le.AdvertiseSettings;
import android.bluetooth.le.BluetoothLeAdvertiser;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Test tablet only: it has no Bluetooth. Android's own advertising code runs here with a made-up Bluetooth service behind it, to
 *  see that WatchAdvert keeps its client:  adb shell content call --uri content://AUTHORITY --method advert */
final class AdvertBench {
    private final List<String> seen=Collections.synchronizedList(new ArrayList<>());
    private int clients=6,fail;
    private Object back;
    private static Object fake(String type,InvocationHandler h) throws Exception {
        return Proxy.newProxyInstance(AdvertBench.class.getClassLoader(),new Class<?>[]{Class.forName(type)},h);
    }
    /** The answers of the service come on its own thread, as over Binder. */
    private void answer(String name,Object... values) {
        Object to=back;
        new Thread(()->{
            try{for(Method m:Class.forName("android.bluetooth.IBluetoothGattCallback").getMethods())if(m.getName().equals(name))m.invoke(to,values);}
            catch(Exception e){seen.add("callback "+e.getCause());}
        }).start();
    }
    private Object gatt(Object proxy,Method m,Object[] v) {
        switch(m.getName()) {
            case "registerClient":back=v[1];seen.add("register "+(++clients));answer("onClientRegistered",0,clients);break;
            case "startMultiAdvertising":
                seen.add("start "+v[0]+" mode "+((AdvertiseSettings)v[3]).getMode());
                answer("onMultiAdvertiseCallback",fail,true,fail==0?v[3]:null);
                break;
            case "stopMultiAdvertising":seen.add("stop "+v[0]);answer("onMultiAdvertiseCallback",0,false,null);break;
            case "unregisterClient":seen.add("UNREGISTER "+v[0]);break;
            case "asBinder":return null;
            default:seen.add(m.getName());
        }
        return null;
    }
    private String since(){SystemClock.sleep(400);String s=seen.toString();seen.clear();return s;}
    static String run() {
        try{return new AdvertBench().go();}
        catch(Exception e){return "FAIL "+android.util.Log.getStackTraceString(e);}
    }
    @android.annotation.SuppressLint({"PrivateApi","SoonBlockedPrivateApi"})
    private String go() throws Exception {
        Object bluetooth=fake("android.bluetooth.IBluetooth",(p,m,v)->m.getReturnType()==boolean.class?(Object)true:m.getReturnType()==int.class?(Object)BluetoothAdapter.STATE_ON:null);
        Object gatt=fake("android.bluetooth.IBluetoothGatt",this::gatt);
        Object manager=fake("android.bluetooth.IBluetoothManager",(p,m,v)->m.getName().equals("registerAdapter")?bluetooth:m.getName().equals("getBluetoothGatt")?gatt:m.getReturnType()==boolean.class?(Object)true:null);
        Class<?> type=Class.forName("android.bluetooth.IBluetoothManager");
        Constructor<BluetoothAdapter> a=BluetoothAdapter.class.getDeclaredConstructor(type);
        Constructor<BluetoothLeAdvertiser> l=BluetoothLeAdvertiser.class.getDeclaredConstructor(type);
        a.setAccessible(true);l.setAccessible(true);
        BluetoothLeAdvertiser le=l.newInstance(manager);
        Field f=BluetoothLeAdvertiser.class.getDeclaredField("mBluetoothAdapter");
        f.setAccessible(true);f.set(le,a.newInstance(manager));

        HandlerThread t=new HandlerThread("advert-bench");
        t.start();
        Handler own=new Handler(t.getLooper());
        WatchAdvert x=new WatchAdvert(le,own::post,line->seen.add(line),error->seen.add("answer "+error));
        StringBuilder out=new StringBuilder();
        String[][] steps={
                {"first","[register 7, start 7 mode 1, HR_BRIDGE_CLIENT_KEPT 7, answer 0]"},
                {"stop","[stop 7]"},
                {"quick","[start 7 mode 2, answer 0]"},
                {"stop","[stop 7]"},
                {"refused","[start 7 mode 1, stop 7, UNREGISTER 7, answer 4]"},
                {"first","[register 8, start 8 mode 1, HR_BRIDGE_CLIENT_KEPT 8, answer 0]"},
                {"close","[stop 8, stop 8, UNREGISTER 8]"},
                {"first","[register 9, start 9 mode 1, HR_BRIDGE_CLIENT_KEPT 9, answer 0]"},
                {"close","[stop 9, stop 9, UNREGISTER 9]"}};
        for(String[] s:steps) {
            fail=s[0].equals("refused")?4:0;
            own.post(()->{switch(s[0]){case "stop":x.stop();break;case "quick":x.start(true);break;case "close":x.close();break;default:x.start(false);}});
            String was=since();
            out.append(was.equals(s[1])?"ok   ":"FAIL ").append(s[0]).append(" ").append(was).append(" quiet=").append(x.quiet()).append('\n');
        }
        t.quit();
        return out.toString();
    }
}
