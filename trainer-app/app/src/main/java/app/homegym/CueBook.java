package app.homegym;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** The coaching cues of the home server with their voices, and how loud each person wants them. Read with the household, kept on the
 *  trainer: a set never waits for the network, and without it the cues of the last visit go on. Everything slow has its own thread. */
final class CueBook {
    private static final String TAG="HomeGymCues",FILE="cues";
    private static final long FRESH_MS=6*3600000L,LATE_MS=1500;
    private static final int ASK=100,CLIP_BYTES=512*1024;

    /** What the server knows this person set. Speaker and earphones have their own volume. Not known = silent. */
    private static final class Taste {
        final float speaker,bluetooth;
        final boolean male;
        Taste(JSONObject o) {
            speaker=volume(o,"coachingCuesVolume");bluetooth=volume(o,"bluetoothCoachingCuesVolume");male=o.optInt("coachingCuesVoiceType")==0;
        }
        private static float volume(JSONObject o,String key) {
            double v=o.optDouble(key,0);
            return Double.isNaN(v)?0:(float)Math.max(0,Math.min(1,v));
        }
    }

    private static final ExecutorService files=Executors.newSingleThreadExecutor(job->new Thread(()->{
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
        job.run();
    },"cue-files"));
    private static final Map<String,Taste> tastes=new ConcurrentHashMap<>();
    private static volatile List<CueRules.Rule> rules=Collections.emptyList();
    private static volatile File clips;
    private static volatile SharedPreferences wishes;
    private static long asked;                                 // under the lock; 0 = not in this run of the app
    private CueBook(){}

    /** What is stored, before somebody trains. Returns at once. */
    static void open(Context c) {
        Recipes.open(c);
        wishes=c.getSharedPreferences(FILE,Context.MODE_PRIVATE);
        clips=new File(c.getNoBackupFilesDir(),"cue-voices");
        files.execute(()->{if(rules.isEmpty())keep(read(Recipes.read(FILE)));});
    }
    static List<CueRules.Rule> all(){return rules;}

    // Cue files have their own refresh interval even on an unchanged server.
    static boolean due(long last,long now){return last==0 || now-last>=FRESH_MS;}
    static synchronized boolean due(){return due(asked,SystemClock.elapsedRealtime());}

    /** With every full household read, on its network thread. A failure here leaves the old state. */
    static void learn(PiClient client,Collection<String> movements) {
        try {
            JSONObject all=(JSONObject)client.get("/v6/api/users/"+client.uid+"/user-settings"),own=new JSONObject();
            for(String key:new String[]{"coachingCuesVolume","bluetoothCoachingCuesVolume","coachingCuesVoiceType"})if(!all.isNull(key))own.put(key,all.get(key));
            tastes.put(client.uid,new Taste(own));
            SharedPreferences store=wishes;
            if(store!=null)store.edit().putString(client.uid,own.toString()).apply();
        } catch(IOException | JSONException | ClassCastException offline){Log.w(TAG,"volume "+offline.getClass().getSimpleName());}
        try {
            long now=SystemClock.elapsedRealtime();
            synchronized(CueBook.class) {
                if(!due(asked,now))return;
                asked=now;
            }
            JSONArray found=new JSONArray();
            Set<String> had=new HashSet<>();
            List<String> ids=new ArrayList<>(movements);
            for(int from=0;from<ids.size();from+=ASK) {
                StringBuilder path=new StringBuilder("/v6/api/movements/form-feedback");
                for(int i=from;i<Math.min(ids.size(),from+ASK);i++)path.append(i==from?'?':'&').append("id=").append(PiClient.identifier(ids.get(i)));
                JSONArray some=(JSONArray)client.get(path.toString());
                for(int i=0;i<some.length();i++)if(had.add(some.getJSONObject(i).getString("id")))found.put(some.get(i));
            }
            List<CueRules.Rule> fresh=CueRules.read(found);
            if(fresh.isEmpty())return;                         // a server without its cue file says nothing: the old ones stay
            Recipes.write(FILE,found.toString());
            keep(fresh);
        } catch(IOException | JSONException | ClassCastException offline) {
            synchronized(CueBook.class){asked=0;}
            Log.w(TAG,"cues "+offline.getClass().getSimpleName());
        }
        files.execute(CueBook::voices);
    }
    private static List<CueRules.Rule> read(String text) {
        try {return text==null?Collections.<CueRules.Rule>emptyList():CueRules.read(new JSONArray(text));}
        catch(JSONException damaged){return Collections.emptyList();}
    }
    private static void keep(List<CueRules.Rule> now) {
        if(now.isEmpty())return;
        rules=Collections.unmodifiableList(now);
        Log.i(TAG,"CUES "+now.size());
    }

    /** Every recording that is not here yet, one after the other: about 3 MB once. */
    private static void voices() {
        File folder=clips;
        if(folder==null || !folder.isDirectory() && !folder.mkdirs())return;
        int got=0;
        for(CueRules.Rule r:rules)for(String id:new String[]{r.male,r.female}) {
            File to=new File(folder,id+".mp3"),part=new File(folder,id+".part");
            if(id.isEmpty() || to.exists())continue;
            try {
                PiClient.download("/local/coaching-cue-audio/"+id+".mp3",part,CLIP_BYTES);
                if(part.renameTo(to))got++;
            } catch(PiClient.HttpError missing) {
                part.delete();                                 // this one is only text; the others may be there
            } catch(IOException offline) {
                part.delete();
                Log.w(TAG,"voices "+offline.getClass().getSimpleName());
                return;
            }
        }
        if(got>0)Log.i(TAG,"VOICES +"+got);
    }

    // ---------------------------------------------------------------- saying it

    private static Handler speaker;
    private static MediaPlayer player;                         // only on "cue-voice"

    /** How loud this person wants the voice: the slider here, or what the server knows as long as it was never moved. 0 = no voice. Main thread. */
    static int percent(Context c,String uid) {
        int here=c.getSharedPreferences(VolumeSync.FILE,Context.MODE_PRIVATE).getInt(uid+VolumeSync.CUES_KEY,-1);
        if(here>=0)return here;
        Taste t=taste(uid);
        AudioManager audio=(AudioManager)c.getSystemService(Context.AUDIO_SERVICE);
        return Math.round(100*(audio!=null && audio.isBluetoothA2dpOn()?t.bluetooth:t.speaker));
    }
    private static Taste taste(String uid) {
        Taste t=tastes.get(uid);
        if(t!=null)return t;
        JSONObject o=new JSONObject();
        SharedPreferences store=wishes;
        try {if(store!=null)o=new JSONObject(store.getString(uid,"{}"));}
        catch(JSONException damaged){/* silent, until the next answer */}
        tastes.put(uid,t=new Taste(o));
        return t;
    }
    /** Over the music, which goes on quieter. Returns at once. Without a recording nothing is said. */
    static void say(Context c,CueRules.Rule rule,String uid) {
        float volume=percent(c,uid)/100f;
        String id=taste(uid).male?rule.male:rule.female;
        File folder=clips;
        if(volume<=0 || id.isEmpty() || folder==null)return;
        long now=SystemClock.elapsedRealtime();
        if(speaker==null) {
            HandlerThread thread=new HandlerThread("cue-voice",Process.THREAD_PRIORITY_AUDIO);
            thread.start();
            speaker=new Handler(thread.getLooper());
        }
        MusicControls music=MusicControls.get(c);
        speaker.post(()->play(new File(folder,id+".mp3"),volume,now,music));
    }
    private static void play(File clip,float volume,long asked,MusicControls music) {
        quiet();
        long late=SystemClock.elapsedRealtime()-asked;
        if(late>LATE_MS || !clip.exists()){Log.i(TAG,"NO_VOICE lateMs="+late);return;}
        MediaPlayer p=player=new MediaPlayer();
        try {
            p.setAudioAttributes(new AudioAttributes.Builder().setLegacyStreamType(AudioManager.STREAM_MUSIC).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build());
            p.setDataSource(clip.getPath());
            p.setVolume(volume,volume);
            p.setOnCompletionListener(x->{if(x==player)quiet();});
            p.setOnErrorListener((x,what,extra)->{
                Log.w(TAG,"VOICE_FAILED "+what);
                if(x==player)quiet();
                return true;
            });
            p.prepare();
            p.start();
            music.dip(p.getDuration());
            Log.i(TAG,"VOICE ms="+p.getDuration()+" lateMs="+(SystemClock.elapsedRealtime()-asked));
        } catch(IOException | RuntimeException broken) {
            Log.w(TAG,"VOICE_FAILED "+broken.getClass().getSimpleName());
            quiet();
        }
    }
    private static void quiet() {
        MediaPlayer p=player;
        player=null;
        if(p!=null)p.release();
    }
}
