package app.homegym;

import org.json.JSONArray;
import org.json.JSONObject;
import java.util.concurrent.atomic.AtomicLongArray;

/** Optional extension to the local now-playing response. Parsing stays on the
 *  cover worker. Only matching positions in the outgoing audio can fire notes. */
final class MusicCues {
    static final int KEYS=1,PLUCK=2,BOW=3,DRUM=4,WIND=5;
    static final MusicCues EMPTY=new MusicCues();
    private final Entry[] table=new Entry[512];
    private int size;
    private int families;
    boolean has(int family){return (families&(1<<family))!=0;}
    boolean hasNotes(){return size>0;}
    private long[] times;
    private String[] lines;
    private String title="",artist="";
    private int delay;
    private static final class Entry {
        final long marker;
        final int note;
        final Entry next;
        Entry(long key,int note,Entry next){marker=key;this.note=note;this.next=next;}
    }
    private static int bucket(long key){return (int)(key^(key>>>32))&511;}
    private static int family(String name) {
        switch(name) {
            case "piano":case "organ":case "synth":case "bells":return KEYS;
            case "guitar":case "harp":case "bass":return PLUCK;
            case "strings":return BOW;
            case "drums":return DRUM;
            case "brass":case "sax":case "flute":return WIND;
            default:return 0;
        }
    }

    static MusicCues read(JSONObject more) {
        JSONObject sheet=more==null?null:more.optJSONObject("workoutLights");
        if(sheet==null)return EMPTY;
        MusicCues cues=new MusicCues();
        JSONArray notes=sheet.optJSONArray("notes");
        if(notes!=null)for(int i=0;i<Math.min(128,notes.length());i++) {
            JSONArray n=notes.optJSONArray(i);
            if(n==null)continue;
            long mark;
            try{mark=Long.parseLong(n.optString(0));}catch(NumberFormatException bad){continue;}
            int kind=family(n.optString(1)),pitch=n.optInt(2,-1),force=n.optInt(3,-1);
            if(mark==0 || kind==0 || pitch<0 || pitch>127 || force<1 || force>255)continue;
            int index=bucket(mark);
            cues.table[index]=new Entry(mark,kind<<16|pitch<<8|force,cues.table[index]);
            cues.size++;
            cues.families|=1<<kind;
        }
        JSONArray words=sheet.optJSONArray("lyrics"),names=sheet.optJSONArray("song");
        if(words==null || names==null || names.length()<2 || words.length()>512)return cues;
        cues.title=names.optString(0);cues.artist=names.optString(1);
        cues.delay=Math.min(6000,Math.max(0,more.optInt("queueMs")))+MusicOutput.CUSHION_MS;
        String[] lines=new String[words.length()];
        long[] times=new long[words.length()];
        for(int i=0;i<lines.length;i++) {
            JSONArray line=words.optJSONArray(i);
            if(line==null || !(line.opt(1) instanceof String))return cues;
            double seconds=line.optDouble(0,-1);
            if(!(seconds>=0 && seconds<43200))return cues;
            times[i]=Math.round(seconds*1000);
            if(i>0 && times[i]<=times[i-1])return cues;
            lines[i]=line.optString(1).trim();
            if(lines[i].length()>512)return cues;
        }
        cues.times=times;cues.lines=lines;
        return cues;
    }
    /** The phone names a song twice, and not always alike: "Song (Remastered)" and "Song". Another song is another start. */
    static boolean same(String a,String b) {
        a=plain(a);b=plain(b);
        return !a.isEmpty() && !b.isEmpty() && (a.startsWith(b) || b.startsWith(a));
    }
    /** A lone note sign stands for music without words. */
    private static boolean sung(String line) {
        for(int i=0;i<line.length();i++)if(Character.isLetterOrDigit(line.charAt(i)))return true;
        return false;
    }
    private static String plain(String s){return s.toLowerCase(java.util.Locale.US).replaceAll("[^\\p{L}\\p{N}]+"," ").trim();}
    /** What is sung at a moment: how far the song is, and for how long the line stands. */
    static final class Line {
        final MusicCues song;
        final int index;
        final String text;
        final long at,length;
        private final long start;
        private Line(MusicCues song,int index,long at) {
            this.song=song;this.index=index;this.at=at;text=song.lines[index];start=song.times[index];
            length=index+1<song.times.length?Math.min(LONGEST,song.times[index+1]-start):LONGEST;
        }
        long gone(){return at-start;}
        /** The sheet is read anew with every answer of the player. */
        boolean sameSong(Line b){return b!=null && song.title.equals(b.song.title) && song.artist.equals(b.song.artist);}
    }
    private static final int LONGEST=8500;
    String lyric(MusicNow song,long now){Line line=line(song,now,0);return line==null?"":line.text;}
    /** lead: so much earlier. Null between the lines, before the first and after the last. */
    Line line(MusicNow song,long now,int lead) {
        if(times==null || !song.playing || song.lengthMs<=0 || title.isEmpty()
                || !same(title,song.title)
                || !artist.isEmpty() && !song.artist.isEmpty() && !same(artist,song.artist))return null;
        long ms=song.positionMs(now)-delay+lead;
        int i=java.util.Arrays.binarySearch(times,ms);
        if(i<0)i=-i-2;
        return i<0 || ms-times[i]>=LONGEST || !sung(lines[i])?null:new Line(this,i,ms);
    }

    /** Audio writer and UI reader never wait on one another. One slot contains
     *  a signed monotonic millisecond time and the instrument, pitch and force. */
    static final class Strikes {
        private final AtomicLongArray queue=new AtomicLongArray(128);
        private final long[] previous=new long[6*128];
        private volatile long written;
        private long read;
        private final int[] trail=new int[16];
        private int cursor;
        private long mark;
        private static final long FACTOR=power();
        private static long power(){long n=1;for(int i=0;i<16;i++)n*=31;return n;}
        void scan(MusicCues score,byte[] data,int bytes,int queued,int hz,long now) {
            if(score.size==0){cursor=0;mark=0;return;}
            int frames=bytes/4;
            for(int i=0;i<frames;i++) {
                int j=i*4,word=data[j]&255|(data[j+1]&255)<<8|(data[j+2]&255)<<16|data[j+3]<<24;
                int slot=cursor&15;
                mark=mark*31+word;
                if(cursor>=16)mark-=trail[slot]*FACTOR;
                trail[slot]=word;
                cursor++;
                if(cursor==Integer.MAX_VALUE)cursor=31;
                if(cursor<16)continue;
                for(Entry e=score.table[bucket(mark)];e!=null;e=e.next) {
                    if(e.marker!=mark)continue;
                    long at=now+Math.round((queued-frames+i+1)*1000.0/hz)-10;
                    // Repeated samples in a drum loop can match multiple entries
                    // in the rolling sheet. Count this hit once, not once per copy.
                    int voice=(e.note>>>16)*128+(e.note>>>8&127);
                    if(previous[voice]!=0 && at-previous[voice]<76)continue;
                    previous[voice]=at;
                    long n=written;
                    queue.set((int)n&127,(at<<32)|e.note);
                    written=n+1;
                }
            }
        }
        int poll(long now) {
            long end=written;
            read=Math.max(read,end-128);
            while(read<end) {
                long item=queue.get((int)read&127);
                int age=(int)now-(int)(item>>>32);
                if(age<0)break;
                read++;
                if(age<130)return (int)item;
            }
            return 0;
        }
    }
}
