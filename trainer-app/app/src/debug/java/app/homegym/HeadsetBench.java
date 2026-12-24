package app.homegym;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.TextUtils;
import java.io.File;

/** Test tablet only: it has no Bluetooth, so FakeHeadset plays one with a few headphones around it. Everything in front of
 *  HeadsetPort is the real app. Used only while files/headset-bench exists. A provider, because those are made before
 *  anything else in the app.
 *  adb shell content call --uri content://app.homegym.headsetbench --method on|off|near|deaf|hears|radio|missing|there|calls [--arg NAME] */
public final class HeadsetBench extends ContentProvider {
    private static FakeHeadset air;
    @Override public boolean onCreate() {
        if(MotorEndpoint.here(getContext())!=MotorEndpoint.SIMULATOR || !new File(getContext().getFilesDir(),"headset-bench").exists())return true;
        air=new FakeHeadset(SystemClock::elapsedRealtime);
        air.air.add(new FakeHeadset.Set("00:00:00:00:00:01","Studio headphones",HeadsetList.Kind.HEADPHONES));
        air.air.add(new FakeHeadset.Set("00:00:00:00:00:02","Earbuds",HeadsetList.Kind.HEADPHONES));
        air.air.add(new FakeHeadset.Set("00:00:00:00:00:03","Kitchen speaker with a rather long name",HeadsetList.Kind.SPEAKER));
        air.air.add(new FakeHeadset.Set("00:00:00:00:00:04","",HeadsetList.Kind.SPEAKER));
        air.air.get(3).foundAfter=4000;
        air.pairedBefore("Studio headphones");
        air.set("Studio headphones").on=false;
        HeadsetDesk.standIn=air;
        return true;
    }
    @Override public Bundle call(String method,String arg,Bundle more) {
        switch(method) {
            case "on":air.power(arg,true);break;
            case "off":air.power(arg,false);break;
            case "near":air.power(arg,true);air.set(arg).link=HeadsetPort.Link.AWAY;break;      // on, but does not call by itself
            case "deaf":air.set(arg).deaf=true;break;
            case "hears":air.set(arg).deaf=false;break;
            case "radio":air.radio=HeadsetPort.Radio.valueOf(arg);break;
            case "missing":air.missing=true;break;
            case "there":air.missing=false;break;
            default:
        }
        HeadsetDesk.get(getContext()).look();                      // as Android's broadcast would
        Bundle b=new Bundle();
        StringBuilder all=new StringBuilder();
        for(FakeHeadset.Set s:air.air)all.append(s.address.substring(15)).append(s.bond).append('/').append(s.link).append(' ');
        b.putString("air",all.toString().trim());
        if(method.equals("calls")){b.putString("calls",TextUtils.join(",",air.calls));air.calls.clear();}
        return b;
    }
    @Override public Cursor query(Uri u,String[] p,String s,String[] a,String o){return null;}
    @Override public String getType(Uri u){return null;}
    @Override public Uri insert(Uri u,ContentValues v){return null;}
    @Override public int delete(Uri u,String s,String[] a){return 0;}
    @Override public int update(Uri u,ContentValues v,String s,String[] a){return 0;}
}
