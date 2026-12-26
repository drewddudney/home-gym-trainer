package app.homegym;

import android.content.Context;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;

/** The short sounds of a workout: files of the app, or tones computed here where there is none.
 *  They follow the trainer's media volume, so volume 0 is silence. Not for the alarm: weight may still be on. It is always computed, goes the way
 *  of an alarm clock, which has a volume of its own, and is as loud as the media, but never quieter than LEAST. */
final class Sounds {
    private static final String TAG="HomeGymSound";
    static final int RATE=44100;
    /** Everything that is played later than this is noise, not a cue. */
    private static final long LATE_MS=400;
    static final double LEAST=.6;
    private final HandlerThread thread=new HandlerThread("cues",Process.THREAD_PRIORITY_AUDIO);
    private final Handler work;
    private final Context context;
    private final Map<Cue,AudioTrack> ready=new EnumMap<>(Cue.class);     // only on "cues"
    private final Map<Cue,Integer> length=new EnumMap<>(Cue.class);       // ms, only on "cues"
    private volatile float level=1;
    /** Told how long a sound plays, on "cues": the music makes room for it. */
    interface Room {void make(int ms);}
    private volatile Room room=ms->{};

    Sounds(Context c) {
        context=c.getApplicationContext();
        thread.start();
        work=new Handler(thread.getLooper());
        for(Cue cue:Cue.values())work.post(()->load(cue));                // the first beep must not wait for its tone
    }
    /** Any thread, returns at once. */
    void play(Cue cue) {
        long asked=SystemClock.elapsedRealtime();
        work.post(()->sound(cue,asked));
    }
    /** 0 to 1, for this person. The alarm ignores it. */
    void level(float value){level=Math.max(0,Math.min(1,value));}
    void room(Room r){room=r;}
    void close() {
        work.removeCallbacksAndMessages(null);
        work.post(()->{for(AudioTrack t:ready.values())t.release();ready.clear();});
        thread.quitSafely();
    }

    private AudioTrack load(Cue cue) {
        AudioTrack t=ready.get(cue);
        if(t!=null)return t;
        short[] pcm=cue==Cue.ALARM?null:file(cue);
        Log.i(TAG,"LOADED "+cue+(pcm==null?" tone":" file"));
        if(pcm==null)pcm=tone(cue);
        t=new AudioTrack(cue==Cue.ALARM?AudioManager.STREAM_ALARM:AudioManager.STREAM_MUSIC,RATE,AudioFormat.CHANNEL_OUT_MONO,AudioFormat.ENCODING_PCM_16BIT,
                pcm.length*2,AudioTrack.MODE_STATIC);
        if(t.write(pcm,0,pcm.length)!=pcm.length || t.getState()!=AudioTrack.STATE_INITIALIZED) {
            t.release();
            Log.w(TAG,"NO_TONE "+cue);
            return null;
        }
        ready.put(cue,t);length.put(cue,(int)(pcm.length*1000L/RATE));
        return t;
    }
    static String name(Cue cue){return cue.name().toLowerCase(Locale.US)+".wav";}
    private short[] file(Cue cue) {
        try(InputStream in=context.getAssets().open("cues/"+name(cue))) {
            ByteArrayOutputStream all=new ByteArrayOutputStream();
            byte[] part=new byte[16384];
            for(int n;(n=in.read(part))>0;)all.write(part,0,n);
            return pcm(all.toByteArray());
        } catch(IOException | RuntimeException none){return null;}
    }
    /** The samples of a WAV file, null unless it is 16 bit, one channel, at RATE. */
    static short[] pcm(byte[] wav) {
        ByteBuffer b=ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN);
        if(wav.length<44 || b.getInt(0)!=0x46464952 || b.getInt(8)!=0x45564157)return null;       // RIFF, WAVE
        boolean fits=false;
        for(int at=12;at+8<=wav.length;) {
            int id=b.getInt(at),size=b.getInt(at+4);
            at+=8;
            if(size<0 || size>wav.length-at)return null;
            if(id==0x20746d66)fits=size>=16 && b.getShort(at)==1 && b.getShort(at+2)==1 && b.getInt(at+4)==RATE && b.getShort(at+14)==16;     // "fmt "
            if(id==0x61746164) {                                                            // data
                if(!fits || size<2)return null;
                short[] pcm=new short[size/2];
                b.position(at);
                b.asShortBuffer().get(pcm);
                return pcm;
            }
            at+=size+(size&1);
        }
        return null;
    }
    private void sound(Cue cue,long asked) {
        long late=SystemClock.elapsedRealtime()-asked;
        float gain=cue==Cue.ALARM?1:level;
        if(gain==0 || (late>LATE_MS && cue!=Cue.ALARM)){Log.i(TAG,"SKIP "+cue+" lateMs="+late);return;}
        try {
            AudioTrack t=load(cue);
            if(t==null)return;
            if(t.getPlayState()==AudioTrack.PLAYSTATE_PLAYING)t.stop();
            t.reloadStaticData();
            t.setVolume(gain);
            if(cue==Cue.ALARM)raise();
            t.play();
            if(cue!=Cue.WEIGHT_SET)room.make(length.get(cue));          // the dial: a row of clicks would make the music pump
            Log.i(TAG,"CUE "+cue+" lateMs="+late);
        } catch(RuntimeException broken) {
            AudioTrack t=ready.remove(cue);
            if(t!=null)t.release();
            Log.w(TAG,"CUE_FAILED "+cue+" "+broken.getClass().getSimpleName());
        }
    }

    private void raise() {
        try {
            AudioManager m=(AudioManager)context.getSystemService(Context.AUDIO_SERVICE);
            int now=m.getStreamVolume(AudioManager.STREAM_ALARM),want=loud(now,m.getStreamMaxVolume(AudioManager.STREAM_ALARM),
                    m.getStreamVolume(AudioManager.STREAM_MUSIC),m.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
            if(want>now)m.setStreamVolume(AudioManager.STREAM_ALARM,want,0);
            Log.i(TAG,"ALARM_VOLUME was="+now+" is="+m.getStreamVolume(AudioManager.STREAM_ALARM));
        } catch(RuntimeException refused){Log.w(TAG,"ALARM_VOLUME",refused);}       // then it sounds as it is
    }
    /** The step of the alarm's own volume: only ever up. */
    static int loud(int now,int steps,int media,int mediaSteps) {
        double share=mediaSteps<=0?0:(double)media/mediaSteps;
        return Math.max(now,(int)Math.ceil(steps*Math.max(LEAST,share)-1e-9));
    }

    /** Hz, start ms, length ms, loudness 0..1 for each note. */
    private static double[][] score(Cue cue) {
        switch(cue) {
            case TWO_LEFT:   return new double[][]{{659,0,110,.42}};
            case ONE_LEFT:   return new double[][]{{880,0,110,.46}};
            case GOAL:       return new double[][]{{1047,0,130,.45},{1319,110,300,.5}};
            case SET_START:  return new double[][]{{523,0,120,.4},{784,100,220,.42}};
            case SET_END:    return new double[][]{{784,0,120,.4},{523,100,260,.42}};
            case WEIGHT_ON:  return new double[][]{{294,0,150,.5},{440,110,260,.5}};
            case WEIGHT_FULL:return new double[][]{{392,0,110,.42},{784,0,260,.36}};
            case WEIGHT_OFF: return new double[][]{{440,0,150,.5},{294,110,260,.5}};
            case WEIGHT_SET: return new double[][]{{1175,0,60,.3}};
            case TICK:       return new double[][]{{740,0,90,.42}};
            case GO:         return new double[][]{{1109,0,380,.5}};
            case RECORD:     return new double[][]{{784,0,120,.38},{988,95,120,.4},{1175,190,120,.42},{1568,285,520,.46}};
            case TURN:       return new double[][]{{587,0,100,.42},{587,150,100,.42},{880,300,260,.46}};
            case TIP:        return new double[][]{{988,0,90,.26},{1319,80,170,.28}};
            case ALARM: {
                double[][] siren=new double[12][];
                for(int i=0;i<12;i++)siren[i]=new double[]{i%2==0?988:659,i*170,175,.8};
                return siren;
            }
            default: throw new IllegalArgumentException(String.valueOf(cue));
        }
    }
    static short[] tone(Cue cue) {
        double[][] notes=score(cue);
        double end=0;
        for(double[] n:notes)end=Math.max(end,n[1]+n[2]);
        double[] sum=new double[(int)(end*RATE/1000)+1];
        for(double[] n:notes) {
            int from=(int)(n[1]*RATE/1000),length=(int)(n[2]*RATE/1000);
            boolean steady=cue==Cue.ALARM;
            for(int i=0;i<length && from+i<sum.length;i++) {
                double t=i/(double)RATE,part=i/(double)length,phase=2*Math.PI*n[0]*t;
                double wave=(Math.sin(phase)+.28*Math.sin(2*phase)+.12*Math.sin(3*phase))/1.25;
                // 4 ms up and a closed end: a cut wave clicks.
                double shape=Math.min(1,t/.004)*Math.min(1,(1-part)*length/(RATE*.008));
                sum[from+i]+=n[3]*wave*shape*(steady?1:Math.exp(-3.2*part));
            }
        }
        short[] pcm=new short[sum.length];
        for(int i=0;i<sum.length;i++)pcm[i]=(short)Math.round(Math.max(-1,Math.min(1,sum[i]))*32767);
        return pcm;
    }
}
