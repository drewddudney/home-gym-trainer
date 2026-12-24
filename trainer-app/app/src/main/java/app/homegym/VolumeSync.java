package app.homegym;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.media.AudioManager;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** Four levels in percent: overall (the tablet's own media volume, always the real one, whoever changed it), music,
 *  sounds and the voice of the coaching cues. Kept per person, but only once that person moved a slider here: a tablet somebody muted is never made loud
 *  by a sign-in alone. Android has a level of its own for headphones, and so has each person: what suits the room is too loud
 *  on the ears. Main thread. */
final class VolumeSync {
    static final int OVERALL=0,MUSIC=1,SOUNDS=2,CUES=3;
    static final String FILE="levels",CUES_KEY=".cues";
    private static final String CHANGED="android.media.VOLUME_CHANGED_ACTION",STREAM="android.media.EXTRA_VOLUME_STREAM_TYPE";
    private static final String[] KEYS={"overall","music","sounds","cues"};
    static final int EARS_MOST=40;                         // for somebody who never moved the slider with headphones on
    /** The tablet's volume and what we keep about it. */
    interface Device {
        int steps();
        int step();
        void step(int value);
        /** The cues of somebody who never moved that slider here: as the server knows it. */
        default int cues(String person){return 0;}
        /** The sound goes to headphones. */
        default boolean ears(){return false;}
    }
    private final Device device;
    private final SharedPreferences prefs;
    private final int[] level={0,100,100,0};
    private final List<Runnable> listeners=new CopyOnWriteArrayList<>();
    private String person="";
    private boolean ears,changed;                          // changed: somebody signed in with headphones on
    private BroadcastReceiver receiver;

    VolumeSync(Context c) {
        this(device(c.getApplicationContext()),c.getSharedPreferences(FILE,Context.MODE_PRIVATE));
    }
    VolumeSync(Device device,SharedPreferences prefs){this.device=device;this.prefs=prefs;read();}
    private static Device device(Context c) {
        AudioManager audio=(AudioManager)c.getSystemService(Context.AUDIO_SERVICE);
        return new Device() {
            public int steps(){return audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);}
            public int step(){return audio.getStreamVolume(AudioManager.STREAM_MUSIC);}
            public void step(int value){audio.setStreamVolume(AudioManager.STREAM_MUSIC,value,0);}
            @Override public int cues(String person){return CueBook.percent(c,person);}
            @Override public boolean ears(){return HeadsetDesk.get(c).heard();}
        };
    }
    void follow(Context c) {
        if(receiver!=null)return;
        receiver=new BroadcastReceiver() {
            @Override public void onReceive(Context context,Intent i) {
                if(i.getIntExtra(STREAM,AudioManager.STREAM_MUSIC)==AudioManager.STREAM_MUSIC)refresh();
            }
        };
        c.registerReceiver(receiver,new IntentFilter(CHANGED));   // a protected system broadcast
        HeadsetDesk.get(c).moved(this::moved);
        refresh();
    }
    void unfollow(Context c) {
        if(receiver!=null){c.unregisterReceiver(receiver);HeadsetDesk.get(c).moved(null);}
        receiver=null;
    }
    void listen(Runnable r){listeners.add(r);}
    private void read(){level[OVERALL]=Math.round(100f*device.step()/Math.max(1,device.steps()));}
    /** The real level may have been changed by anybody: volume keys, another app. */
    void refresh() {
        int had=level[OVERALL];
        read();
        if(had!=level[OVERALL])tell();
    }
    /** Headphones came or went, and with them another level of Android's. Back on the speaker it is the one from before. */
    void moved() {
        boolean now=device.ears();
        boolean came=now && !ears,left=ears && !now && changed;
        if(!now)changed=false;
        ears=now;
        read();
        if(came || left)overall();                        // left: somebody else signed in while the room was silent
        tell();
    }
    /** As this person left it, on what they hear it with now. */
    private void overall() {
        if(prefs.contains(key(OVERALL)))put(OVERALL,prefs.getInt(key(OVERALL),0));
        else if(ears && level[OVERALL]>EARS_MOST)put(OVERALL,EARS_MOST);
    }
    private void tell(){for(Runnable r:listeners)r.run();}

    /** The household's answer about the cues may come after the sign-in, so they are asked for each time. */
    int percent(int which) {
        return which==CUES && !person.isEmpty() && !prefs.contains(key(CUES))?device.cues(person):level[which];
    }
    float part(int which){return level[which]/100f;}
    /** Who the levels belong to. "" = nobody yet. */
    void person(String id) {
        person=id==null?"":id;
        if(person.isEmpty())return;
        changed|=ears;
        overall();
        level[MUSIC]=prefs.getInt(key(MUSIC),100);
        level[SOUNDS]=prefs.getInt(key(SOUNDS),100);
        level[CUES]=prefs.getInt(key(CUES),0);
        tell();
    }
    private String key(int which){return person+"."+KEYS[which]+(which==OVERALL && ears?".ears":"");}
    /** A finger on a slider. keep on the last one, when it lifts. */
    void move(int which,int percent,boolean keep) {
        put(which,Math.max(0,Math.min(100,percent)));
        if(keep && !person.isEmpty())prefs.edit().putInt(key(which),level[which]).apply();
        tell();
    }
    private void put(int which,int percent) {
        if(which!=OVERALL){level[which]=percent;return;}
        // The smallest move off zero is heard: 1 to 6 % would otherwise round back to silence.
        int step=percent==0?0:Math.max(1,Math.round(device.steps()*percent/100f));
        if(step!=device.step())device.step(step);
        read();
    }
}
