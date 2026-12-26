package app.homegym;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.SystemClock;
import android.view.View;
import java.util.ArrayList;
import java.util.List;

/** The words of the song: one line, always in the same place and the same size, in letters nothing else on the page has.
 *  It never moves; one line fades into the next. A view of its own, so that a fade paints this strip and nothing else. */
@SuppressLint("ViewConstructor")
final class Verse extends View {
    /** Under the big line, over the buttons. Between the arm guides, and narrower beside the small video. */
    static final int X=170,Y=1150,WIDE=740,TALL=92;
    private static final int ROOM=720,ROOM_BESIDE=540,SIZE=50,BASE=62,IVORY=0xfffff0dc;
    static final int LEAD=260;                         // so early, as a line needs to be there when it is sung
    private static final int OUT=240,GAP=150,IN=480;

    private final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.SUBPIXEL_TEXT_FLAG);
    private final boolean motion;
    private MusicCues.Line line;                       // whose parts these are
    private int room;
    private List<String> parts=new ArrayList<>();
    private String shown="",before="";
    private long since,last;
    private float left;                                // how much of the line before was still to be seen

    Verse(Context c,boolean motion) {
        super(c);
        this.motion=motion;
        p.setTypeface(Look.verse(c));p.setTextSize(SIZE);p.setTextAlign(Paint.Align.CENTER);
        p.setColor(IVORY);p.setShadowLayer(14,0,2,0xff000000);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        setVisibility(INVISIBLE);
    }

    /** Nearly white, with a breath of the cover. */
    void tint(int rgb,boolean cover) {
        int to=cover?pale(rgb):IVORY;
        if(p.getColor()==to)return;
        p.setColor(to);invalidate();
    }
    static int pale(int rgb) {
        int color=0xff;
        for(int s=16;s>=0;s-=8)color=color<<8|255-(255-(rgb>>s&255))*3/10;
        return color;
    }

    /** now: what is sung, or null. beside: the small video stands at the left. */
    void sing(MusicCues.Line now,boolean beside) {
        if(now==null){say("");return;}
        int wide=beside?ROOM_BESIDE:ROOM;
        // The phone tells its place anew every few seconds, and not always the same one: never back to words already gone.
        boolean on=now.sameSong(line);
        if(on && now.at<last && last-now.at<1500)return;
        last=now.at;
        if(!on || now.index!=line.index || wide!=room) {
            room=wide;
            parts=split(now.text,p::measureText,wide);
        }
        line=now;
        say(parts.isEmpty()?"":parts.get(part(parts,now.gone(),now.length)));
    }
    private void say(String words) {
        if(words.equals(shown))return;
        long now=SystemClock.uptimeMillis();
        float came=shown.isEmpty()?0:in(now-since);
        if(came>0){before=shown;left=came;}
        else left=going(now-since);                    // that line never came up: the one before it is still on its way out
        shown=words;since=now;
        if(getVisibility()!=VISIBLE)setVisibility(VISIBLE);
        invalidate();
    }
    /** At once: the page has gone. */
    void clear() {
        line=null;last=0;shown=before="";left=0;parts=new ArrayList<>();
        if(getVisibility()!=INVISIBLE)setVisibility(INVISIBLE);
    }
    private float going(long ms){return motion?left*(1-soft(ms/(float)(shown.isEmpty()?2*OUT:OUT))):0;}
    private float in(long ms){return motion?soft((ms-GAP)/(float)IN):1;}
    private static float soft(float f){f=Math.max(0,Math.min(1,f));return f*f*(3-2*f);}

    @Override protected void onDraw(Canvas c) {
        long ms=SystemClock.uptimeMillis()-since;
        float go=going(ms),come=in(ms);
        if(go>0)draw(c,before,go);
        if(!shown.isEmpty() && come>0)draw(c,shown,come);
        if(motion && ms<GAP+IN)postInvalidateOnAnimation();
    }
    private void draw(Canvas c,String words,float share) {
        int color=p.getColor();
        p.setAlpha(Math.round(255*share));
        c.drawText(words,getWidth()*.5f,BASE,p);
        p.setColor(color);
    }

    // ---------------------------------------------------------------- a long line in parts

    interface Ruler {float wide(String words);}

    /** Which part of a line is sung. The words come at an even pace; a line held long is over long before the next begins. */
    static int part(List<String> parts,long gone,long length) {
        int all=0;
        for(String s:parts)all+=s.length()+1;
        long sung=Math.min(length,Math.max(1800,90L*all));
        int i=0,n=0;
        while(i<parts.size()-1 && gone>=sung*(n+=parts.get(i).length()+1)/all)i++;
        return i;
    }

    /** Never smaller and never in two rows: parts of about the same width, best after a comma. */
    static List<String> split(String words,Ruler r,float room) {
        List<String> out=new ArrayList<>();
        words=words.trim().replaceAll("\\s+"," ");
        if(words.isEmpty())return out;
        float all=r.wide(words);
        if(all<=room){out.add(words);return out;}
        List<String> bits=new ArrayList<>();           // each with the space after it
        for(String word:words.split("(?<= )"))chop(word,r,room,bits);
        int n=bits.size();
        for(int count=(int)Math.ceil(all/room);count<=n;count++) {
            float even=all/count;
            float[][] cost=new float[count+1][n+1];
            int[][] from=new int[count+1][n+1];
            for(float[] row:cost)java.util.Arrays.fill(row,Float.MAX_VALUE);
            cost[0][0]=0;
            for(int k=1;k<=count;k++)for(int end=k;end<=n;end++) {
                StringBuilder s=new StringBuilder();
                for(int start=end-1;start>=k-1;start--) {
                    s.insert(0,bits.get(start));
                    String part=s.toString().trim();
                    float w=r.wide(part);
                    if(w>room)break;
                    if(cost[k-1][start]==Float.MAX_VALUE)continue;
                    float off=(w-even)/room,price=cost[k-1][start]+off*off-(end<n && rests(part)?.06f:0);
                    if(price<cost[k][end]){cost[k][end]=price;from[k][end]=start;}
                }
            }
            if(cost[count][n]==Float.MAX_VALUE)continue;
            for(int k=count,end=n;k>0;k--) {
                StringBuilder s=new StringBuilder();
                for(int i=from[k][end];i<end;i++)s.append(bits.get(i));
                out.add(0,s.toString().trim());
                end=from[k][end];
            }
            return out;
        }
        out.addAll(bits);
        return out;
    }
    private static boolean rests(String part){return ",;:.!?…–—-)".indexOf(part.charAt(part.length()-1))>=0;}
    /** Writing without spaces has to break somewhere. */
    private static void chop(String word,Ruler r,float room,List<String> bits) {
        while(r.wide(word.trim())>room) {
            int n=word.length()-1;
            while(n>1 && r.wide(word.substring(0,n))>room)n--;
            if(n>1 && Character.isHighSurrogate(word.charAt(n-1)))n--;
            if(n<1)break;
            bits.add(word.substring(0,n));
            word=word.substring(n);
        }
        bits.add(word);
    }
}
