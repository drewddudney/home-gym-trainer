package app.homegym;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.net.wifi.WifiConfiguration;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** The trainer drops off Wi-Fi now and then and does not always come back alone. A banner says so and offers one button.
 *  Nothing is changed unless somebody presses it. Drops are written to files/wifi-notice.log, because the trainer's
 *  own log forgets within a minute. */
final class WifiNotice {
    enum Button {NONE,TURN_ON,RECONNECT,RESTART}
    /** What to show. Null = nothing. */
    static final class Notice {
        final String title,detail;final int ink;final Button button;
        Notice(String title,String detail,int ink,Button button){this.title=title;this.detail=detail;this.ink=ink;this.button=button;}
    }
    /** When the banner shows, and which button. Knows no Android, so the rules are tested alone. */
    static final class Rule {
        static final int GREEN=0xff7be08a,RED=0xffff5a4f;
        private static final long SHOW_AFTER=8000,BACK_SHOWN=4000,TRY=25000,RESTARTING=30000;
        private long lostAt=-1,backAt=-1,pressedAt;
        private boolean closed,shown;
        private Button pressed=Button.NONE;
        String news="";                                      // one journal line, or ""
        Notice look(boolean online,boolean wifiOn,long now) {
            news="";
            if(online) {
                if(lostAt>=0) {
                    news="BACK after "+(now-lostAt)/1000+" s, pressed "+pressed;
                    backAt=shown?now:-1;
                    lostAt=-1;closed=shown=false;pressed=Button.NONE;
                }
                if(backAt>=0 && now-backAt<BACK_SHOWN)return new Notice("Back online","Wi-Fi is connected again.",GREEN,Button.NONE);
                backAt=-1;
                return null;
            }
            backAt=-1;
            if(lostAt<0){lostAt=now;news="LOST wifi "+(wifiOn?"on":"off");}
            if(closed || now-lostAt<SHOW_AFTER)return null;   // a blip does not flash a banner
            shown=true;
            String detail="Offline for "+ago(now-lostAt)+". Workouts are saved here.";
            boolean trying=pressed!=Button.NONE && now-pressedAt<(pressed==Button.RESTART?RESTARTING:TRY);
            if(trying)return new Notice(pressed==Button.RESTART?"Restarting Wi-Fi…":wifiOn?"Reconnecting…":"Turning Wi-Fi on…",
                    detail,GymScreen.GOLD,Button.NONE);
            if(!wifiOn)return new Notice("Wi-Fi is off",detail,RED,Button.TURN_ON);
            return new Notice("No Wi-Fi",detail,RED,pressed==Button.NONE?Button.RECONNECT:Button.RESTART);
        }
        void press(Button b,long now){pressed=b;pressedAt=now;}
        void close(){closed=true;shown=false;}
        static String ago(long ms) {
            long s=ms/1000,m=s/60;
            return s<60?s+" s":m<60?m+" min":m/60+" h "+m%60+" min";
        }
    }
    private static final String[] NAMES={"","Turn on","Reconnect","Restart Wi-Fi"};
    private static final int AWAKE_MS=2000,ASLEEP_MS=15000;
    private final Context app;
    private final Rule rule=new Rule();
    private final Handler main=new Handler(Looper.getMainLooper());
    private final FrameLayout banner;
    private final View dot;
    private final TextView title,detail,button;
    private Button offered=Button.NONE;
    private final Runnable look=this::look;

    /** stage: a 1080 wide layer above everything. page: opens our own Wi-Fi page. */
    WifiNotice(GymScreen a,FrameLayout stage,Runnable page) {
        app=a.getApplicationContext();
        banner=Look.box(stage,130,56,820,112,0,0);
        GradientDrawable ground=Look.glass(56);
        ground.setColor(Look.FILL);                       // it lies on any page, so nothing may shine through its words
        banner.setBackground(ground);
        dot=Look.box(banner,40,48,16,16,Rule.RED,8);
        title=Look.words(banner,"",76,20,400,38,27,Look.semi(a),Look.LABEL);
        detail=Look.words(banner,"",76,60,470,30,20,Look.medium(a),Look.SECOND);
        button=Look.button(a,banner,"",554,26,176,60,Look.LABEL,this::press);
        button.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,22);
        Look.tap(a,Look.middle(banner,"×",738,26,60,60,34,Look.regular(a),Look.SECOND),"Hide",30,()->{rule.close();look();});
        Look.tap(a,banner,"Wi-Fi",56,page);
        banner.setVisibility(View.GONE);
    }
    void start(){journal("START");look();}
    void stop(){main.removeCallbacks(look);}

    private void look() {
        main.removeCallbacks(look);
        PowerManager power=(PowerManager)app.getSystemService(Context.POWER_SERVICE);
        boolean awake=power==null || power.isInteractive();
        Notice n=rule.look(online(),wifiOn(),SystemClock.elapsedRealtime());
        if(!rule.news.isEmpty())journal(rule.news+(awake?"":", asleep"));
        // While our Wi-Fi page changes the network, being offline is no news, and "Reconnect" would choose the old one.
        banner.setVisibility(n==null || WifiDesk.get(app).busy()?View.GONE:View.VISIBLE);
        if(n!=null) {
            title.setText(n.title);
            detail.setText(n.detail);
            dot.setBackground(Look.shape(n.ink,8));
            offered=n.button;
            button.setVisibility(offered==Button.NONE?View.GONE:View.VISIBLE);
            button.setText(NAMES[offered.ordinal()]);
            button.setContentDescription(NAMES[offered.ordinal()]);
        }
        main.postDelayed(look,awake?AWAKE_MS:ASLEEP_MS);
    }
    @SuppressLint("MissingPermission")                        // without the permission: no banner, never a crash
    static boolean online(Context c) {
        try {
            NetworkInfo i=((ConnectivityManager)c.getSystemService(Context.CONNECTIVITY_SERVICE)).getActiveNetworkInfo();
            return i!=null && i.isConnected();
        } catch(SecurityException none){return true;}
    }
    private boolean online(){return online(app);}
    private WifiManager wifi(){return (WifiManager)app.getSystemService(Context.WIFI_SERVICE);}
    @SuppressLint("MissingPermission")
    private boolean wifiOn() {
        try {int s=wifi().getWifiState();return s==WifiManager.WIFI_STATE_ENABLED || s==WifiManager.WIFI_STATE_ENABLING;}
        catch(SecurityException none){return true;}
    }
    @SuppressLint("MissingPermission")
    @SuppressWarnings("deprecation")                          // the only way on Android 6, the trainer's version
    private void press() {
        Button b=offered;
        boolean ok=false;
        try {
            if(b==Button.TURN_ON)ok=wifi().setWifiEnabled(true);
            else if(b==Button.RECONNECT) {
                WifiConfiguration best=null;
                List<WifiConfiguration> known=wifi().getConfiguredNetworks();
                if(known!=null)for(WifiConfiguration c:known)if(best==null || c.priority>best.priority)best=c;
                // Never with id -1: that call hangs on this Android.
                ok=best!=null && best.networkId>=0 && wifi().enableNetwork(best.networkId,false);
                ok&=wifi().reconnect();
            } else if(b==Button.RESTART) {
                ok=wifi().setWifiEnabled(false);
                main.postDelayed(()->journal("RESTART on="+wifi().setWifiEnabled(true)),3000);
            }
        } catch(SecurityException none){journal("NOT_ALLOWED");}
        journal("PRESS "+b+" ok="+ok);
        rule.press(b,SystemClock.elapsedRealtime());
        look();
    }
    private void journal(String line) {
        Log.i("HomeGymWifi",line);
        File f=new File(app.getFilesDir(),"wifi-notice.log");
        if(f.length()>65536 && !f.renameTo(new File(app.getFilesDir(),"wifi-notice.log.1")))Log.w("HomeGymWifi","LOG_FULL");
        try(FileOutputStream out=new FileOutputStream(f,true)) {
            out.write((new SimpleDateFormat("yyyy-MM-dd HH:mm:ss ",Locale.US).format(new Date())+line+"\n").getBytes("UTF-8"));
        } catch(IOException full){Log.w("HomeGymWifi","LOG_FAILED");}
    }
}
