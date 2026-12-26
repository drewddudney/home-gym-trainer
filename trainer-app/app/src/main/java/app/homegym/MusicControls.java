package app.homegym;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import org.json.JSONObject;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** AirPlay music: follows the phone and carries our buttons back to it. One per app process; it goes on while the
 *  workout screen changes. Public methods: main thread, they return at once. */
final class MusicControls {
    interface Listener {void music(MusicNow now);}
    /** Why this app must stay silent, or "": two apps would play the same sound twice. Poll thread. */
    interface Gate {String blocker();}
    private static MusicControls shared;
    static synchronized MusicControls get(Context c) {
        if(shared==null) {
            Context app=c.getApplicationContext();
            shared=new MusicControls(new MusicCast(MusicCast.BASE),MusicOutput.Speaker::new,new Handler(Looper.getMainLooper())::post,
                    ()->HouseholdOut.blocker(app),line->Log.i("HomeGymMusic",line));
        }
        return shared;
    }

    private static final long HELD_MS=1500,EXTRAS_MS=1000;
    private final MusicCast cast;
    private final MusicOutput.Maker maker;
    private final Executor main;
    private final Gate gate;
    private final MusicOutput.Trace trace;
    private final ExecutorService net=Executors.newSingleThreadExecutor(r->{
        Thread t=new Thread(r,"music-buttons");t.setDaemon(true);return t;});
    // HTTP for artwork can block for seconds. Keep button order independent of it.
    // Only one look can be in flight, and this worker expires when the card closes.
    private final Executor covers=Executors.newCachedThreadPool(r->{
        Thread t=new Thread(r,"music-cover");t.setDaemon(true);return t;});
    private final List<Listener> listeners=new CopyOnWriteArrayList<>();
    private JSONObject state,extras;
    private long version=-1,heldAt,extrasAt,askedAt,coverVersion;
    private boolean held,asking,playing;
    private MusicOutput output;
    private float level=1,remoteLevel=1;
    private long track;
    private String silent="";
    private Bitmap cover;
    private MusicNow now=MusicNow.NOTHING;
    private MusicCues cues=MusicCues.EMPTY;
    private int missed;                                    // answers in a row that did not come
    final LightShuffle shuffle=new LightShuffle();
    MusicCues cues(){return cues;}

    MusicControls(MusicCast cast,MusicOutput.Maker maker,Executor main,Gate gate,MusicOutput.Trace trace) {
        this.cast=cast;this.maker=maker;this.main=main;this.gate=gate;this.trace=trace;
    }
    private static long time(){return System.nanoTime()/1000000;}

    /** On every return to the screen. */
    void start() {
        cast.listen(next->{
            String blocker=next==null?"":gate.blocker();
            main.execute(()->apply(next,blocker));
        });
        cast.nudge();
        net.execute(()->{                                  // the other app may have been switched off or on meanwhile
            String now=gate.blocker();
            main.execute(()->{if(state!=null && !now.equals(silent))apply(state,now);});
        });
    }
    MusicNow now(){return now;}
    MusicOutput output(){return output;}
    void listen(Listener l){listeners.add(l);}
    void unlisten(Listener l){listeners.remove(l);}

    void previous(){send("previous");}
    void next(){send("next");}
    void toggle(){if(now.playing)pause();else play();}
    void play() {
        held=false;
        if(output!=null)output.play();
        send("play");
        publish();
    }
    void pause() {
        held=true;heldAt=time();                           // silent now, the phone follows
        if(output!=null)output.pause();
        send("pause");
        publish();
    }
    private void send(String action) {
        if(state==null || version<0)return;
        long wanted=version;
        net.execute(()->trace.line("BUTTON "+action+" "+(cast.control(action,wanted)?"ok":"refused")));
    }
    /** Music share of the mix, 0 to 1. */
    void level(float value) {
        level=Math.max(0,Math.min(1,value));
        if(output!=null)output.level(loudness());
    }
    /** Any thread: a workout sound plays this long. */
    void dip(int ms){main.execute(()->{if(output!=null)output.dip(ms);});}
    private float loudness() {
        return level*remoteLevel;
    }

    private void apply(JSONObject next,String blocker) {
        // The PCM stream can survive a failed state poll. Keep the last mute and gain.
        if(next!=null)remoteLevel=next.optBoolean("mute")?0:Math.max(0,Math.min(100,next.optInt("volume",100)))/100f;
        boolean newTitle=next!=null && state!=null && (!next.optString("title").equals(state.optString("title"))
                || !next.optString("artist").equals(state.optString("artist")));
        state=next;silent=blocker;
        String transport=next==null?"":next.optString("transportState");
        boolean media=next!=null && next.optBoolean("live") && next.optBoolean("hasMedia") && blocker.isEmpty();
        // An unavailable poll has no new media identity. Leave a healthy stream alone.
        long wanted=next==null?version:next.optLong("mediaVersion",-1);
        if(media && transport.equals("PLAYING")) {
            // A new version means the phone started again. Right after our own pause it is only the tail of the old song.
            if(held && wanted!=version && time()-heldAt>HELD_MS)held=false;
            if(output==null || wanted!=version) {
                if(output!=null)output.close();
                output=new MusicOutput(cast,next.optString("livePcmPath"),maker,loudness(),!held,trace);
            } else if(!held)output.play();
        } else if(media && transport.equals("PAUSED_PLAYBACK")) {
            held=false;
            if(output!=null && wanted!=version) {
                // A new sender can arrive paused. Never resume the previous sender's path.
                output.close();
                output=null;
            } else if(output!=null)output.pause();
        } else if(next!=null) {                            // the phone left. While the service is away the sound heals itself
            held=false;
            if(output!=null)output.close();
            output=null;
        }
        if(!media || wanted!=version || newTitle) {
            track++;
            extras=null;cover=null;coverVersion=0;
            cues=MusicCues.EMPTY;
        }
        version=wanted;
        playing=media && transport.equals("PLAYING");
        if(output!=null)output.level(loudness());
        trace.line("STATE "+(next==null?"service away":transport+" media="+wanted)+(blocker.isEmpty()?"":" silent: "+blocker));
        publish();
    }
    private void publish() {
        MusicNow v=MusicNow.of(state,playing && !held,extras,extrasAt,cover);
        now=v;
        for(Listener l:listeners)l.music(v);
    }

    /** While a card is on screen, about twice a second: position, length and cover, asked at most once a second. */
    void look() {
        if(asking || !now.phone || time()-askedAt<EXTRAS_MS)return;
        asking=true;
        askedAt=time();
        long had=coverVersion,requestTrack=track;
        covers.execute(()->{
            JSONObject more=cast.now();
            MusicCues sheet=MusicCues.read(more);
            long at=time(),art=more==null?0:more.optLong("artVersion");
            byte[] data=art>0 && art!=had?cast.art(art):null;
            Bitmap fresh=picture(data);
            main.execute(()->{
                asking=false;
                if(requestTrack!=track || !now.phone)return;
                if(more==null){if(++missed>2)cues=MusicCues.EMPTY;return;}       // one lost answer does not end the lyrics
                missed=0;
                cues=sheet;
                extras=more;extrasAt=at;
                // Retry transport failures. Avoid repeatedly decoding corrupt data.
                if(art!=had){coverVersion=data==null?0:art;cover=fresh;}
                publish();
            });
        });
    }
    private static Bitmap picture(byte[] data) {
        if(data==null)return null;
        try {
            BitmapFactory.Options size=new BitmapFactory.Options();
            size.inJustDecodeBounds=true;
            BitmapFactory.decodeByteArray(data,0,data.length,size);
            int side=Math.max(size.outWidth,size.outHeight);
            if(Math.min(size.outWidth,size.outHeight)<=0 || side>8192)return null;
            BitmapFactory.Options small=new BitmapFactory.Options();
            for(small.inSampleSize=1;side/small.inSampleSize>720;)small.inSampleSize*=2;
            return BitmapFactory.decodeByteArray(data,0,data.length,small);
        } catch(RuntimeException | OutOfMemoryError damaged){return null;}
    }
}
