package app.homegym;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.TextUtils;
import java.io.File;
import java.util.Scanner;

/** Test tablet only: it has no Wi-Fi, so FakeWifi plays one with a few networks around it. Everything in front of WifiPort is the real
 *  app. Used only while files/wifi-bench exists; the name of a saved network in it is the one
 *  in use at the start. A provider, because those are made before anything else in the app.
 *  adb shell content call --uri content://app.homegym.wifibench --method far|near|blind|off|on|calls [--arg NAME] */
public final class WifiBench extends ContentProvider {
    private static FakeWifi air;
    @Override public boolean onCreate() {
        if(MotorEndpoint.here(getContext())!=MotorEndpoint.SIMULATOR || !new File(getContext().getFilesDir(),"wifi-bench").exists())return true;
        air=new FakeWifi(SystemClock::elapsedRealtime);
        air.air.add(new FakeWifi.Net("Home",WifiPort.WPA,"home-pass",-48,5200,false,true));
        air.air.add(new FakeWifi.Net("Home upstairs",WifiPort.WPA,"Right.Pass 1",-63,2437,true,true));
        air.air.add(new FakeWifi.Net("Corner Cafe",WifiPort.OPEN,"",-71,2412,false,false));
        air.air.add(new FakeWifi.Net("Garage",WifiPort.WPA,"new-pass",-74,2412,true,true));
        air.air.add(new FakeWifi.Net("Neighbours at number 12 with a long name",WifiPort.WPA,"none-of-ours",-82,2462,true,false));
        air.air.add(new FakeWifi.Net("Office",WifiPort.OTHER,"",-88,5500,true,false));
        air.old("Home");air.old("Garage");
        air.known("Garage").password="before-the-change";
        air.settle("Home");
        try(Scanner s=new Scanner(new File(getContext().getFilesDir(),"wifi-bench"),"UTF-8")) {
            if(s.hasNextLine())air.only(air.known(s.nextLine()).id);              // as an app that died half way leaves it
        } catch(java.io.IOException none){return true;}
        WifiDesk.standIn=air;
        return true;
    }
    @Override public Bundle call(String method,String arg,Bundle more) {
        FakeWifi.Net n=arg==null?null:air.air(arg);
        switch(method) {
            case "far":n.near=false;break;
            case "near":n.near=true;break;
            case "blind":air.blind=arg==null?"":arg;break;
            case "off":air.turn(false);break;
            case "on":air.turn(true);break;
            default:
        }
        WifiPort.Now now=air.now();
        Bundle b=new Bundle();
        b.putString("now",now.on+"/"+now.name+"/"+now.address);
        StringBuilder known=new StringBuilder();
        for(FakeWifi.Known k:air.known)known.append(k.name).append(k.on?"+ ":"- ");
        b.putString("known",known.toString().trim());
        if(method.equals("calls")){b.putString("calls",TextUtils.join(",",air.calls));air.calls.clear();}
        return b;
    }
    @Override public Cursor query(Uri u,String[] p,String s,String[] a,String o){return null;}
    @Override public String getType(Uri u){return null;}
    @Override public Uri insert(Uri u,ContentValues v){return null;}
    @Override public int delete(Uri u,String s,String[] a){return 0;}
    @Override public int update(Uri u,ContentValues v,String s,String[] a){return 0;}
}
