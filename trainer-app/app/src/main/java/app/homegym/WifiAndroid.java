package app.homegym;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.ScanResult;
import android.net.wifi.SupplicantState;
import android.net.wifi.WifiConfiguration;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.provider.Settings;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** The tablet's own Wi-Fi, with the calls of Android 6, the trainer's version: later ones ignore them. An ordinary app may add
 *  networks, choose one and forget its own; it may not change or forget what another app saved. */
@SuppressWarnings("deprecation")
@SuppressLint("MissingPermission")                         // in the manifest and given at install; blind() looks for the one that is not
final class WifiAndroid implements WifiPort {
    private final Context app;
    private final WifiManager wifi;
    private final ConnectivityManager net;
    private int refusals;

    /** app: the application. Lives as long as the process. */
    WifiAndroid(Context app,Handler own) {
        this.app=app;
        wifi=(WifiManager)app.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        net=(ConnectivityManager)app.getSystemService(Context.CONNECTIVITY_SERVICE);
        app.registerReceiver(new BroadcastReceiver() {
            @Override public void onReceive(Context c,Intent i) {
                if(!isInitialStickyBroadcast()             // else news from before this start
                        && i.getIntExtra(WifiManager.EXTRA_SUPPLICANT_ERROR,0)==WifiManager.ERROR_AUTHENTICATING)refusals++;
            }
        },new IntentFilter(WifiManager.SUPPLICANT_STATE_CHANGED_ACTION),null,own);
    }
    @Override public Now now() {
        if(wifi.getWifiState()!=WifiManager.WIFI_STATE_ENABLED)return Now.OFF;
        WifiInfo i=wifi.getConnectionInfo();
        SupplicantState s=i==null?null:i.getSupplicantState();
        if(s!=SupplicantState.COMPLETED)return new Now(true,-1,"","",0,0,s==SupplicantState.FOUR_WAY_HANDSHAKE);
        int ip=i.getIpAddress();
        String address=ip==0?"":(ip&255)+"."+(ip>>8&255)+"."+(ip>>16&255)+"."+(ip>>>24);
        return new Now(true,i.getNetworkId(),plain(i.getSSID()),address,i.getRssi(),i.getFrequency(),false);
    }
    /** Android puts names that are text in quotes. */
    private static String plain(String name) {
        if(name==null || name.equals(WifiManager.UNKNOWN_SSID))return "";
        int n=name.length();
        return n>1 && name.charAt(0)=='"' && name.charAt(n-1)=='"'?name.substring(1,n-1):name;
    }
    @Override public boolean turn(boolean on){return wifi.setWifiEnabled(on);}
    @Override public void scan(){wifi.startScan();}
    @Override public String blind() {
        if(app.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)!=PackageManager.PERMISSION_GRANTED)return "permission";
        return Settings.Secure.getInt(app.getContentResolver(),Settings.Secure.LOCATION_MODE,0)==0?"location":"";
    }
    @Override public List<Seen> seen() {
        if(!blind().isEmpty())return Collections.emptyList();
        List<Seen> all=new ArrayList<>();
        List<ScanResult> found=wifi.getScanResults();
        if(found!=null)for(ScanResult r:found)all.add(new Seen(r.SSID==null?"":r.SSID,WifiList.lock(r.capabilities),r.level,r.frequency));
        return all;
    }
    private List<WifiConfiguration> known() {
        List<WifiConfiguration> k=wifi.getConfiguredNetworks();
        return k==null?Collections.<WifiConfiguration>emptyList():k;
    }
    @Override public List<Saved> saved() {
        List<Saved> all=new ArrayList<>();
        for(WifiConfiguration c:known()) {
            boolean wep=c.wepKeys!=null && c.wepKeys[0]!=null;
            int lock=c.allowedKeyManagement.get(WifiConfiguration.KeyMgmt.WPA_PSK)?WPA
                    :!wep && c.allowedKeyManagement.get(WifiConfiguration.KeyMgmt.NONE)?OPEN:OTHER;
            all.add(new Saved(c.networkId,plain(c.SSID),lock,c.status!=WifiConfiguration.Status.DISABLED,ours(c)));
        }
        return all;
    }
    /** Android 6 keeps who has added a network, but does not show the field to apps. Not to be read: then it is not ours. */
    private static boolean ours(WifiConfiguration c) {
        try{return WifiConfiguration.class.getField("creatorUid").getInt(c)==android.os.Process.myUid();}
        catch(ReflectiveOperationException | RuntimeException hidden){return false;}
    }
    @Override public int add(String name,int lock,String password,boolean hidden) {
        WifiConfiguration c=new WifiConfiguration();
        c.SSID='"'+name+'"';
        c.hiddenSSID=hidden;
        c.priority=1;                                      // above all others, or the trainer's rejoin helper would choose the old one
        for(WifiConfiguration k:known())c.priority=Math.max(c.priority,k.priority+1);
        if(lock==OPEN)c.allowedKeyManagement.set(WifiConfiguration.KeyMgmt.NONE);
        else {
            c.allowedKeyManagement.set(WifiConfiguration.KeyMgmt.WPA_PSK);
            c.preSharedKey=password.length()==64?password:'"'+password+'"';
        }
        return wifi.addNetwork(c);
    }
    @Override public void prefer(int id) {
        List<WifiConfiguration> all=known();
        int most=0,now=0;
        for(WifiConfiguration k:all)if(k.networkId==id)now=k.priority;else if(!ours(k))most=Math.max(most,k.priority);
        for(WifiConfiguration k:all) {
            if(!ours(k))continue;
            int want=k.networkId==id?Math.max(now,most+1):0;
            if(want==k.priority)continue;
            WifiConfiguration c=new WifiConfiguration();       // only what is set here is changed
            c.networkId=k.networkId;c.priority=want;
            wifi.updateNetwork(c);
        }
    }
    /** Android 6 never answers a call about a network it does not have: such a call would hang this thread for good. */
    private boolean has(int id) {
        for(WifiConfiguration k:known())if(k.networkId==id)return true;
        return false;
    }
    @Override public boolean only(int id) {
        if(id<0 || !has(id))return false;
        wifi.disconnect();
        boolean ok=wifi.enableNetwork(id,true);
        wifi.reconnect();
        return ok;
    }
    @Override public void allow(int id){if(id>=0 && has(id))wifi.enableNetwork(id,false);}
    @Override public boolean forget(int id){return id>=0 && has(id) && wifi.removeNetwork(id);}
    @Override public void again(){wifi.reconnect();}
    @Override public void save(){wifi.saveConfiguration();}
    @Override public int refusals(){return refusals;}
    @Override public boolean internet() {
        for(Network n:net.getAllNetworks()) {
            NetworkCapabilities c=net.getNetworkCapabilities(n);
            if(c!=null && c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED))return true;
        }
        return false;
    }
    @Override public boolean server() {
        try{PiClient.directory();return true;}
        catch(java.io.IOException | RuntimeException none){return false;}
    }
}
