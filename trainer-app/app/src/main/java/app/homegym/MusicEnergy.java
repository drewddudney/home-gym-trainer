package app.homegym;

import java.util.concurrent.atomic.AtomicLongArray;

/**
 * Meter for AirPlay only. The audio writer publishes one packed reading every 10 ms.
 * Its clock is the head of the speaker queue, never the phone's position or the network
 * arrival time. No callbacks to the UI, locks, allocations or retained sample buffers.
 */
final class MusicEnergy {
    volatile MusicCues score=MusicCues.EMPTY;
    final MusicCues.Strikes strikes=new MusicCues.Strikes();
    private static final int MASK=127, WINDOW=MusicOutput.RATE/100;
    private final AtomicLongArray readings=new AtomicLongArray(MASK+1);
    private volatile long count;
    private int samples;
    private float lowL,lowR,midL,midR,lo,mid,hi;
    private float peak=.04f,slow,previous,kick;

    /** Only bytes accepted by AudioTrack. queued includes the just-written frames. */
    void written(byte[] data,int bytes,int queued,int hz,long now) {
        strikes.scan(score,data,bytes,queued,hz,now);
        int frames=bytes/MusicOutput.FRAME;
        for(int i=0;i<frames;i++) {
            int j=i*4;
            float l=((data[j]&255)|(data[j+1]<<8))*(1f/32768);
            float r=((data[j+2]&255)|(data[j+3]<<8))*(1f/32768);
            // Approximate crossovers at 160 Hz and 2200 Hz. Sum channel powers
            // after filtering so opposite phases never cancel a wide recording.
            lowL+=.0225f*(l-lowL);lowR+=.0225f*(r-lowR);
            midL+=.269f*(l-midL);midR+=.269f*(r-midR);
            lo+=lowL*lowL+lowR*lowR;
            float a=midL-lowL,b=midR-lowR;
            mid+=a*a+b*b;
            a=l-midL;b=r-midR;
            hi+=a*a+b*b;
            if(++samples==WINDOW) {
                long at=now+Math.round((queued-frames+i+1)*1000.0/hz);
                publish(at);
                lo=mid=hi=0;samples=0;
            }
        }
    }

    private void publish(long at) {
        float bass=rms(lo),body=rms(mid),air=rms(hi);
        float level=Math.max(bass,Math.max(body,air));
        peak=Math.max(.018f,Math.max(peak*.996f,level));
        // A transient needs a rising edge as well as energy above the recent bed.
        float attack=(bass+.60f*body+.38f*air)/peak;
        float rise=Math.max(0,Math.min(attack-1.15f*slow,2*(attack-previous)));
        slow+=.06f*(attack-slow);
        previous=attack;
        kick=Math.max(kick*.905f,Math.min(1,rise*1.5f));
        int packed=band(bass/peak) | band(body/peak)<<8 | band(air*1.6f/peak)<<16 | band(kick)<<24;
        long n=count;
        readings.set((int)n&MASK,(at<<32)|(packed&0xffffffffL));
        count=n+1;
    }
    private static int band(float x){return (int)(255*Math.min(1,x)+.5f);}
    private static float rms(float power){return (float)Math.sqrt(power/(2*WINDOW));}

    /** Last reading due at this instant. Signed time differences also work across
     *  int wrap. A starved speaker goes dark even if metadata still says playing. */
    int heard(long now) {
        long end=count;
        for(long i=end-1,first=Math.max(0,end-MASK-1);i>=first;i--) {
            long reading=readings.get((int)i&MASK);
            int age=(int)now-(int)(reading>>>32);
            if(age>=0)return age<100?(int)reading:0;
        }
        return 0;
    }
}
