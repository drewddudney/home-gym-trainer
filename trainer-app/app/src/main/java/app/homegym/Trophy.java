package app.homegym;

import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.view.View;
import android.view.animation.PathInterpolator;

import java.text.NumberFormat;
import java.util.Locale;
import java.util.HashMap;
import java.util.List;
import app.homegym.Model.Entry;
import app.homegym.Model.Move;
import app.homegym.Model.Record;

/** Canvas port of our 420-unit record_art.py, through the frame-100 Out marker.
 * The activity commits the result before this purely visual interlude. */
final class Trophy extends View {
    private static final int GOLD = Look.WARN, HONEY = 0xffeb8417, PALE = 0xffffe898;
    private static final int WHITE = 0xfffffcf1, FACE = 0xff12151a;
    private static final int[] BURST = {GOLD, PALE, WHITE};
    private static final int[][] GLINT = {
        {18,105,123,80}, {21,318,136,113}, {28,279,248,61}, {41,145,193,58},
        {51,267,127,82}, {65,116,295,90}, {78,304,193,64}
    };

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final PathInterpolator ease = new PathInterpolator(.19f, .01f, .24f, 1f);
    private final Shader dim = new LinearGradient(0, 0, 0, 1920,
            new int[]{0x63000000,0x85000000,0xd9000000,0xef000000},
            new float[]{0f,.45f,.72f,1f}, Shader.TileMode.CLAMP);
    private final Path lip = Shapes.closed(-53,-79,53,-79,53,-70,-53,-70);
    private final Path sheen = Shapes.closed(-45,-67,-28,-67,-25,-25,-34,-33);
    private final Path shade = Shapes.closed(27,-69,46,-69,41,-35,32,-17,15,-5,3,-4,22,-26);
    private final Path bowl = Shapes.closed(-47,-70,47,-70,42,-35,33,-17,16,-5,7,-3,7,10,23,15,23,20,
            -23,20,-23,15,-7,10,-7,-3,-16,-5,-33,-17,-42,-35);
    private final Path[] handles = new Path[2];
    private final Path star;
    private final Path stem = Shapes.closed(0,0,23,0,31,8,31,25,23,33,11,33,11,51,0,51);
    private final Path eye = Shapes.closed(10,10,18,10,20,12,20,21,18,23,10,23);
    private final Path leg = Shapes.closed(11,29,24,29,33,51,20,51);
    private final Path filing = Shapes.closed(-3,-2,3,-2,2,15,-2,15);
    private final Path spark = Shapes.closed(0,-19,4,-4,15,0,4,4,0,19,-4,4,-15,0,-4,-4);
    // Session-local index, rebuilt on resume. A newly completed workout may
    // already be in SQLite. Skip that copy and use only the pre-set snapshot.
    static final class Bests {
        final String sessionId;
        private final HashMap<String,Integer> byLifter=new HashMap<>();
        Bests(Record before,List<Record> practice) {
            sessionId=before.id;
            for(Record row:practice) {
                if(row.totalVolume>=0 || row.id.equals(sessionId))continue;
                for(Entry e:row.entries)update(row,e);
            }
            for(Entry e:before.entries)update(before,e);
        }
        boolean update(Record row,Entry e) {
            Move m=row.plan.moves[e.move];
            if(m.target==0 || e.volume<=0)return false;
            String name=row.roster==null?row.owners[e.owner]:row.ownerUids[e.owner];
            String key=name.length()+":"+name+":"+m.movementId+":"+m.name;
            Integer best=byLifter.get(key);
            if(best!=null && best>=e.volume)return false;
            byLifter.put(key,e.volume);
            return best!=null;
        }
    }

    private final String owner, heading;
    private final String[][] cards;                    // caption, number, unit; up to three
    private final Typeface heavy, semi, medium;
    private final Runnable timeout = this::finish;
    private Runnable continuation;
    private long start;

    static View create(MainActivity a, int volume, String owner, Runnable done) {
        return new Trophy(a, new String[][]{{"Set volume",NumberFormat.getIntegerInstance(Locale.getDefault()).format(volume),"lb"}}, owner,
                a.household()?(a.session.snapshot().recording?"New logged best":"New practice best"):"New best", done);
    }
    /** Records of a measured set. who "" = one lifter. */
    static View create(GymScreen a, String[][] cards, String who, Runnable done) {
        return new Trophy(a, cards, who, cards.length==1?"New best":"New bests", done);
    }

    private Trophy(GymScreen a, String[][] cards, String owner, String heading, Runnable done) {
        super(a);
        this.owner = owner;
        this.heading = heading;
        this.cards = new String[cards.length][];
        for (int i=0;i<cards.length;i++)
            this.cards[i] = new String[]{caption(cards[i][0]),cards[i][1],LiftSummary.lb(" "+cards[i][2])};
        heavy = Look.heavy(a);
        semi = Look.semi(a);
        medium = Look.medium(a);
        continuation = done;
        StringBuilder all = new StringBuilder(owner.isEmpty()?"":owner+", ").append(heading);
        for (String[] card: cards) all.append(", ").append(card[0].toLowerCase(Locale.US)).append(", ").append(card[1]).append(" ").append(card[2]);
        setContentDescription(all.append(". Tap to continue."));
        setFocusable(true);
        setOnClickListener(v -> finish());
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        for (int i = 0; i < 2; i++) {
            int sign = 2*i-1;
            handles[i] = Shapes.open(sign*43,-59,sign*68,-59,sign*64,-38,sign*50,-24,sign*36,-20);
        }
        float[] points = new float[20];
        for (int i = 0; i < 10; i++) {
            double a0 = Math.toRadians(-90+36*i);
            int rad = i%2 == 0 ? 22 : 10;
            points[2*i] = (float)Math.cos(a0)*rad;
            points[2*i+1] = (float)Math.sin(a0)*rad-42;
        }
        star = Shapes.closed(points);
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        start = SystemClock.uptimeMillis();
        if (continuation != null) postDelayed(timeout, 3300);
    }

    @Override protected void onDetachedFromWindow() {
        removeCallbacks(timeout);
        setOnClickListener(null);
        continuation = null;
        super.onDetachedFromWindow();
    }

    private void finish() {
        if (!isAttachedToWindow() || continuation == null) return;
        Runnable next = continuation;
        continuation = null;
        removeCallbacks(timeout);
        setOnClickListener(null);
        next.run();
    }

    private float progress(float f, int begin, int end) {
        return f <= begin ? 0f : f >= end ? 1f : ease.getInterpolation((f-begin)/(end-begin));
    }

    private void ink(int color, float alpha, float stroke) {
        paint.setColor(color);
        paint.setAlpha(Math.round(255f*alpha));
        paint.setStyle(stroke == 0 ? Paint.Style.FILL : Paint.Style.STROKE);
        paint.setStrokeWidth(stroke);
    }

    private void fill(Canvas c, Path path, int color, float alpha) {
        ink(color, alpha, 0);
        c.drawPath(path, paint);
    }

    @Override protected void onDraw(Canvas c) {
        float frame = (SystemClock.uptimeMillis()-start)*.03f;
        int checkpoint = c.save();
        c.scale(getWidth()/1080f,getHeight()/1920f);
        ink(WHITE,1,0);
        paint.setShader(dim);
        c.drawRect(0,0,1080,1920,paint);
        paint.setShader(null);
        card(c);
        c.translate(540,1553.5f);
        c.scale(1.174f,1.174f);
        meter(c, frame);
        if (frame >= 5) cup(c, frame);
        letter(c, frame, 12, -36);
        letter(c, frame, 14, 3);
        sparks(c, frame);
        c.restoreToCount(checkpoint);
        // Original animation is 30 Hz, and the last glint settles at frame 90.
        if (frame < 90 && continuation != null) postInvalidateDelayed(32);
    }

    private void card(Canvas c) {
        paint.setTextAlign(Paint.Align.CENTER);
        ink(WHITE,1,0);
        paint.setTypeface(heavy);
        paint.setTextSize(48);
        c.drawText(heading,540,1124,paint);
        paint.setTypeface(semi);
        paint.setTextSize(25);
        paint.setColor(0xffc7c7cc);
        if (!owner.isEmpty()) c.drawText(owner,540,1064,paint);
        for (int i=0;i<cards.length;i++) card(c,cards[i],540+(i-(cards.length-1)*.5f)*330);
    }

    /** A number with its unit, and below what it counts. */
    private void card(Canvas c, String[] card, float x) {
        paint.setTypeface(medium);
        paint.setTextSize(28);
        float units = paint.measureText(card[2]);
        paint.setTypeface(heavy);
        paint.setTextSize(66);
        float from = x-(paint.measureText(card[1])+units)/2;
        paint.setTextAlign(Paint.Align.LEFT);
        ink(0xffffffff,1,0);
        c.drawText(card[1],from,1220,paint);
        float right = from+paint.measureText(card[1]);
        paint.setTypeface(medium);
        paint.setTextSize(28);
        paint.setColor(0xffc7c7cc);
        c.drawText(card[2],right,1220,paint);
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTextSize(24);
        c.drawText(card[0],x,1262,paint);
    }
    /** "BLOCK VOLUME" as the page of the workout calls it, in small letters. */
    private static String caption(String name) {
        return name.contains("1RM")?"One-rep max":name.substring(0,1)+name.substring(1).toLowerCase(Locale.US);
    }

    private void meter(Canvas c, float f) {
        c.save();
        float scale = .1f + .95f*progress(f,0,9) - .05f*progress(f,9,16);
        float alpha = progress(f,0,5);
        c.scale(scale, scale);
        ink(FACE,alpha,0);
        c.drawCircle(0,0,135,paint);
        ink(0xff39414b,alpha,3);
        c.drawCircle(0,0,128,paint);
        ink(GOLD,alpha,6);
        c.drawArc(-128,-128,128,128,-90,360f*progress(f,3,24),false,paint);
        c.restore();
        if (f < 5) return;
        c.save();
        scale = .72f + .28f*progress(f,5,17);
        c.scale(scale,scale);
        c.rotate(-66 + 66*progress(f,5,26));
        ink(GOLD,progress(f,5,12),3);
        for (int i=0;i<40;i++) {
            c.drawLine(143,0,i%5 == 0 ? 155 : 148,0,paint);
            c.rotate(9);
        }
        c.restore();
    }

    private void cup(Canvas c, float f) {
        float scale = .2f + .91f*progress(f,5,14) - .11f*progress(f,14,21);
        float alpha = progress(f,5,10);
        c.save();
        c.translate(0,49-54*progress(f,5,14)+5*progress(f,14,21));
        c.scale(scale,scale);
        ink(GOLD,alpha,8);
        for (Path handle : handles) c.drawPath(handle,paint);
        fill(c,bowl,GOLD,alpha);
        fill(c,shade,HONEY,alpha);
        fill(c,sheen,PALE,alpha);
        fill(c,lip,PALE,alpha);
        fill(c,star,FACE,alpha);
        c.restore();
    }

    private void letter(Canvas c, float f, int delay, int dx) {
        if (f < delay) return;
        c.save();
        c.translate(dx,55-20*progress(f,delay,delay+8));
        float alpha = progress(f,delay,delay+6);
        if (dx > 0) fill(c,leg,WHITE,alpha);
        fill(c,stem,WHITE,alpha);
        fill(c,eye,FACE,alpha);
        c.restore();
    }

    private void sparks(Canvas c, float f) {
        for (int i=0;i<20;i++) {
            int t=11+(i%3)*2;
            if (f<t || f>=t+15) continue;
            c.save();
            c.rotate(i*18+6);
            c.translate(126+(61-i%4*6)*progress(f,t,t+15),0);
            c.rotate(-90);
            fill(c,filing,BURST[i%3],progress(f,t,t+3)-progress(f,t+9,t+15));
            c.restore();
        }
        for (int[] glint: GLINT) {
            int t=glint[0];
            if (f<t || f>=t+12) continue;
            c.save();
            c.translate(glint[1]-210,glint[2]-210);
            c.rotate(-42+67*progress(f,t,t+12));
            float scale=glint[3]*.01f*(progress(f,t,t+5)-progress(f,t+5,t+12));
            c.scale(scale,scale);
            fill(c,spark,WHITE,1);
            c.restore();
        }
    }
}
