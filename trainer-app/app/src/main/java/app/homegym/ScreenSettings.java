package app.homegym;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.provider.Settings;
import android.view.WindowManager;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Brightness, and the time without a touch until the screen goes dark: Android's own two values, which other apps may change as well.
 *  Changing them needs the special permission "modify system settings", given once at install. Without it the brightness still
 *  works, for this app only; the time cannot be changed. Main thread. */
final class ScreenSettings {
    static final int[] MINUTES={5,10,15,30,60};
    /** As dark as Android lets a screen be while it is on: the way back must stay readable. */
    static final int LOW=10,HIGH=255;
    interface Device {
        boolean allowed();
        int brightness();
        void brightness(int level);
        int timeout();
        void timeout(int ms);
        /** Of this app's window only; -1 = as Android has it. */
        void window(float part);
    }
    private final Device device;
    private final SharedPreferences prefs;
    private boolean ours;                                  // the window has a brightness of its own from here

    ScreenSettings(Activity a){this(device(a),a.getSharedPreferences("screen",Context.MODE_PRIVATE));}
    ScreenSettings(Device device,SharedPreferences prefs){this.device=device;this.prefs=prefs;}
    private static Device device(Activity a) {
        ExecutorService work=Executors.newSingleThreadExecutor(r->{Thread t=new Thread(r,"screen");t.setDaemon(true);return t;});
        return new Device() {
            private volatile int wanted;
            public boolean allowed(){return Settings.System.canWrite(a);}
            private int read(String key,int none){return Settings.System.getInt(a.getContentResolver(),key,none);}
            private void write(String key,int value){Settings.System.putInt(a.getContentResolver(),key,value);}
            public int brightness(){return read(Settings.System.SCREEN_BRIGHTNESS,HIGH);}
            /** A finger sends more than Android can store: only the newest counts. */
            public void brightness(int level) {
                wanted=level;
                work.execute(()->{
                    if(wanted!=level)return;
                    write(Settings.System.SCREEN_BRIGHTNESS_MODE,Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL);
                    write(Settings.System.SCREEN_BRIGHTNESS,level);
                });
            }
            public int timeout(){return read(Settings.System.SCREEN_OFF_TIMEOUT,0);}
            public void timeout(int ms){write(Settings.System.SCREEN_OFF_TIMEOUT,ms);}
            public void window(float part) {
                WindowManager.LayoutParams p=a.getWindow().getAttributes();
                p.screenBrightness=part;
                a.getWindow().setAttributes(p);
            }
        };
    }
    static int level(int percent){return LOW+Math.round((HIGH-LOW)*Math.max(0,Math.min(100,percent))/100f);}
    static int percent(int level){return Math.max(0,Math.min(100,Math.round((level-LOW)*100f/(HIGH-LOW))));}

    boolean allowed(){return device.allowed();}
    /** On every return to the screen: the brightness somebody chose while the permission was missing. */
    void resume() {
        int own=prefs.getInt("own",-1);
        if(own>=0 && device.allowed()){prefs.edit().remove("own").apply();own=-1;}
        if(own>=0)window(own);else if(ours){ours=false;device.window(-1);}
    }
    private void window(int percent){ours=true;device.window(level(percent)/(float)HIGH);}
    int brightness(){int own=prefs.getInt("own",-1);return own>=0?own:percent(device.brightness());}
    /** Seen at once, while the finger moves. */
    void brightness(int percent) {
        if(device.allowed()){device.brightness(level(percent));return;}
        prefs.edit().putInt("own",percent).apply();
        window(percent);
    }
    /** Minutes, 0 = less than one. */
    int minutes(){return device.timeout()/60000;}
    void minutes(int m){if(device.allowed())device.timeout(m*60000);}
    static String words(int m,boolean allowed) {
        String now="The screen goes dark after "+(m<1?"less than a minute":m==1?"1 minute":m==60?"1 hour":m+" minutes")+" without a touch";
        return allowed?now+", never during a workout or with weight on.":now+". To change this, the app needs a permission that is given once at install.";
    }
}
