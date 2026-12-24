package app.homegym;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteOrder;
import java.nio.LongBuffer;
import java.nio.channels.FileChannel;

/** 256 bytes shared by the app and its guard. Each side writes only its own 16 longs, as a whole, with a checksum.
 *  All times are elapsedRealtime ms, which both processes share. Survives either process, means nothing after a reboot. */
final class GuardWire {
    static final int MAIN=0,GUARD=16;
    // MAIN
    static final int EPOCH=1,TOKEN=2,ALLOW=3,BASE=4,UI_MS=5,WORK_MS=6,SAMPLE_MS=7,PID=8,CHANGES=9,SPEC=10;     // CHANGES counts new settings, SPEC is LoadSpec.packed()
    // GUARD (PID at 8 too)
    static final int ARMED=1,STAMP_MS=2,TRIPPED=3,REASON=4,RACKED_MS=5;
    private static final int LONGS=16,SUM=15;
    private static final long SALT=0x484f4d4547594dL;
    private final LongBuffer map;
    private final int mine;
    private final long[] own=new long[LONGS];

    GuardWire(File file,int mine) throws IOException {
        this.mine=mine;
        try(RandomAccessFile f=new RandomAccessFile(file,"rw")) {
            if(f.length()!=LONGS*2*8)f.setLength(LONGS*2*8);
            map=f.getChannel().map(FileChannel.MapMode.READ_WRITE,0,LONGS*2*8).order(ByteOrder.nativeOrder()).asLongBuffer();
        }
    }
    /** Pairs of field, value. Any thread of the owning side. */
    synchronized void put(long... pairs) {
        for(int i=0;i<pairs.length;i+=2)own[(int)pairs[i]]=pairs[i+1];
        own[0]++;
        own[SUM]=sum(own);
        for(int i=0;i<LONGS;i++)map.put(mine+i,own[i]);
    }
    /** The other side's newest complete values, or null: being written, never written or damaged. Try again next tick. */
    long[] read() {
        int from=mine==MAIN?GUARD:MAIN;
        for(int t=0;t<8;t++) {
            long[] v=new long[LONGS];
            for(int i=0;i<LONGS;i++)v[i]=map.get(from+i);
            if(v[0]>0 && v[SUM]==sum(v))return v;
            Thread.yield();
        }
        return null;
    }
    private static long sum(long[] v) {
        long s=SALT;
        for(int i=0;i<SUM;i++)s=Long.rotateLeft(s,7)*31+v[i];
        return s;
    }
}
