package app.homegym;

import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import org.json.JSONException;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;

/** The phone's sound: raw 16-bit 44.1 kHz stereo from the service into an AudioTrack, about 0.5 s behind it.
 *  MediaPlayer would hold back 6 s of a live stream. One thread per song; it reads and never waits for the speaker,
 *  so the delay stays bounded. A broken connection is opened again until close(). */
final class MusicOutput {
    static final int RATE=44100,FRAME=4;
    private static final String TYPE="audio/x-tonal-pcm";
    static final int TRACK_MS=400;                               // our own thread may be held up this long
    static final int CUSHION_MS=500;
    static final float DIP=.3f;                                  // what is left of the music under a workout sound
    static final int RISE_MS=350;
    private static final int MOST_MS=700,SILENCE_MS=75000;   // a paused phone is silent for up to 60 s

    /** The speaker. Only the sound thread and play/pause/level/close use it, always under the lock. */
    interface Sink {
        int write(byte[] data,int count);          // whole frames; returns what fitted, never waits
        int waiting();                             // frames written and not heard yet
        void rate(int hz);
        void play();
        void pause();                              // also forgets what was written
        void level(float value);
        void close();
    }
    interface Maker {Sink make();}
    interface Trace {void line(String text);}
    /** Judge of "no gaps": counted here, logged when the song ends. */
    volatile int gaps;
    volatile long droppedMs,playedMs;

    private final MusicCast cast;
    private final String path;
    private final Maker maker;
    private final Trace trace;
    private final Object lock=new Object();
    private Sink sink;
    private volatile float level;
    private float share=1;                                   // under the lock
    private long dipUntil=Long.MIN_VALUE;
    private volatile MusicEnergy meter;
    private volatile boolean meterFailed;
    private volatile boolean live;
    private long playedFrames,droppedFrames;
    private volatile boolean closed;
    private volatile HttpURLConnection connection;

    MusicOutput(MusicCast cast,String path,Maker maker,float level,boolean live,Trace trace) {
        this.cast=cast;this.path=path;this.maker=maker;this.level=level;this.live=live;this.trace=trace;
        Thread t=new Thread(this::run,"music-sound");
        t.setDaemon(true);
        t.start();
    }
    static int bytes(int ms){return (int)((long)RATE*ms/1000)*FRAME;}

    void play(){synchronized(lock){live=true;if(sink!=null)sink.play();}}
    boolean audible(){return live && !closed && level>0;}
    void pause(){synchronized(lock){live=false;meter=null;if(sink!=null)sink.pause();}}
    // Only the visible workout asks for levels. A flush discards the queue's clock.
    MusicEnergy meter(boolean want) {
        if(!want || !audible() || meterFailed)return meter=null;
        MusicEnergy current=meter;
        if(current==null)meter=current=new MusicEnergy();
        return current;
    }
    void level(float value){synchronized(lock){level=value;if(sink!=null)sink.level(value*share);}}
    /** A workout sound plays this long: the music makes room for it and comes back by itself. */
    void dip(int ms) {
        long now=System.nanoTime()/1000000;
        synchronized(lock){dipUntil=Math.max(dipUntil,now+ms);rise(now);}
    }
    /** Under the lock, with every piece of sound (about 46 ms). */
    private void rise(long now) {
        float next=share(now,dipUntil);
        if(next==share)return;
        share=next;
        if(sink!=null)sink.level(level*share);
    }
    static float share(long now,long until) {
        return until==Long.MIN_VALUE || now>=until+RISE_MS?1:now<until?DIP:DIP+(1-DIP)*(now-until)/RISE_MS;
    }
    /** Silent at once. The network part ends by itself. */
    void close() {
        closed=true;
        synchronized(lock){live=false;meter=null;if(sink!=null)sink.pause();lock.notifyAll();}
        HttpURLConnection c=connection;
        if(c!=null) {
            Thread t=new Thread(c::disconnect,"music-close");  // may wait for the socket
            t.setDaemon(true);
            t.start();
        }
    }

    private void run() {
        for(int failures=0;!closed;) {
            long began=System.nanoTime();
            String why="ended";
            HttpURLConnection c=null;
            Sink made=null;
            try {
                c=cast.sound(path,SILENCE_MS);
                connection=c;
                if(closed)break;
                int code=c.getResponseCode();
                String type=c.getContentType();
                if(code!=200 || type==null || !type.startsWith(TYPE))throw new IOException("HTTP "+code);
                made=maker.make();
                synchronized(lock) {
                    if(closed)break;
                    sink=made;
                    share=share(System.nanoTime()/1000000,dipUntil);
                    made.level(level*share);
                    if(live)made.play();
                }
                pump(c.getInputStream(),made);
            } catch(Exception broken) {
                why=broken.getClass().getSimpleName()+" "+broken.getMessage();
            } finally {
                synchronized(lock){sink=null;meter=null;if(made!=null){made.pause();made.close();}}
                if(c!=null)c.disconnect();
            }
            trace.line("SOUND_END playedMs="+playedMs+" gaps="+gaps+" droppedMs="+droppedMs+(closed?"":" again: "+why));
            failures=System.nanoTime()-began>10000000000L?0:failures+1;
            synchronized(lock) {
                try {if(!closed)lock.wait(Math.min(8000,250L<<Math.min(failures,5)));}
                catch(InterruptedException stop){return;}
            }
        }
    }

    private void pump(InputStream in,Sink out) throws IOException {
        byte[] held=new byte[bytes(MOST_MS)+16384],read=new byte[8192];
        int count=0,hz=RATE;
        boolean filling=true,heard=false;
        double fill=bytes(CUSHION_MS)/FRAME;
        while(!closed) {
            int n=in.read(read);
            if(n<0)return;
            if(count+n>held.length)count=drop(held,count,count+n-held.length);
            System.arraycopy(read,0,held,count,n);
            count+=n;
            int wrote,queued;
            long at;
            MusicEnergy current;
            synchronized(lock) {
                if(closed)return;
                rise(System.nanoTime()/1000000);
                if(!live) {                                // paused: keep only the newest, so it resumes live
                    count=drop(held,count,count-bytes(CUSHION_MS));
                    filling=true;heard=false;
                    continue;
                }
                if(heard && !filling && out.waiting()<=0) {
                    gaps++;filling=true;                   // one pause to refill beats a row of clicks
                    trace.line("SOUND_GAP "+gaps+" atMs="+playedMs);
                }
                if(filling && count<bytes(CUSHION_MS))continue;
                filling=false;
                count=drop(held,count,count-bytes(MOST_MS));
                int whole=count-count%FRAME;
                wrote=whole==0?0:out.write(held,whole);
                if(wrote<0)throw new IOException("Speaker "+wrote);
                queued=out.waiting();
                current=meter;
                at=current==null?0:System.nanoTime()/1000000;
                if(wrote>0) {
                    heard=true;
                    playedFrames+=wrote/FRAME;
                    playedMs=playedFrames*1000/RATE;
                    count-=wrote;
                }
                // The phone's clock and the speaker's differ a little. Up to 0.4 % faster or slower keeps the store level.
                fill+=(count/FRAME+queued-fill)*.004;
                double off=fill-bytes(CUSHION_MS)/FRAME;
                int want=RATE+(int)Math.max(-176,Math.min(176,off*.02));
                if(Math.abs(want-hz)>=8)out.rate(hz=want);
            }
            // Only this thread owns held. Never delay a volume change or a pause
            // by holding the speaker lock during analysis.
            if(wrote>0) {
                if(current!=null) {
                    try {current.written(held,wrote,queued,hz,at);}
                    catch(RuntimeException optional) {
                        meterFailed=true;meter=null;
                        trace.line("Meter disabled for current stream: "+optional.getClass().getSimpleName());
                    }
                }
                System.arraycopy(held,wrote,held,0,count);
            }
        }
    }
    /** Throws away the oldest whole frames. */
    private int drop(byte[] held,int count,int excess) {
        int amount=Math.min(count-count%FRAME,(excess+FRAME-1)/FRAME*FRAME);
        if(amount<=0)return count;
        System.arraycopy(held,amount,held,0,count-amount);
        if(live){droppedFrames+=amount/FRAME;droppedMs=droppedFrames*1000/RATE;}
        return count-amount;
    }

    static final class Speaker implements Sink {
        private final AudioTrack track;
        private int written;
        Speaker() {
            int size=Math.max(bytes(TRACK_MS),AudioTrack.getMinBufferSize(RATE,AudioFormat.CHANNEL_OUT_STEREO,AudioFormat.ENCODING_PCM_16BIT));
            track=new AudioTrack(AudioManager.STREAM_MUSIC,RATE,AudioFormat.CHANNEL_OUT_STEREO,AudioFormat.ENCODING_PCM_16BIT,size,AudioTrack.MODE_STREAM);
            if(track.getState()!=AudioTrack.STATE_INITIALIZED){track.release();throw new IllegalStateException("No speaker");}
        }
        public int write(byte[] data,int count) {
            int n=track.write(data,0,count,AudioTrack.WRITE_NON_BLOCKING);
            if(n>0)written+=n/FRAME;
            return n;
        }
        public int waiting(){return written-track.getPlaybackHeadPosition();}
        public void rate(int hz){track.setPlaybackRate(hz);}
        public void play(){track.play();}
        public void pause(){track.pause();track.flush();written=0;}
        public void level(float value){track.setVolume(value);}
        public void close(){track.release();}
    }
}
