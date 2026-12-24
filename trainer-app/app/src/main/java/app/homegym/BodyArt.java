package app.homegym;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

/** Our own drawing of a body from the front and from the back, one colour per muscle group (Muscles.GROUPS).
 *  Each list is the right half as corner points of a soft curve, 700 high, mirrored for the left half. */
final class BodyArt extends View {
    static final int BASE=0xff2a2b2d;
    private static final int[][] OUTLINE={{-14,-1,15,-1,30,4,33,28,32,42,27,62,14,80,-14,80},
             {-14,50,20,50,19,82,24,96,40,106,20,130,-14,130},
             {-14,98,22,98,52,107,78,116,98,132,104,158,108,196,106,230,110,250,110,292,104,330,108,350,110,380,100,404,92,396,90,360,88,330,82,292,80,250,76,228,72,262,68,292,72,330,78,372,78,430,68,490,66,520,70,556,62,610,56,640,58,668,64,690,40,702,28,696,30,664,28,620,24,570,26,520,20,470,10,410,3,372,-14,366}};
    private static final int[][][] FRONT={
            /* Back */ {{16,86,24,102,52,112,44,122,12,120}},
            /* Forearms */ {{84,246,96,250,108,244,110,276,106,306,100,334,90,334,84,300,82,270}},
            /* Shoulders */ {{50,112,78,115,99,132,104,158,100,184,86,168,80,146,66,128,46,122}},
            /* Triceps */ {},
            /* Chest */ {{3,128,18,124,52,126,72,140,77,160,70,182,48,192,20,190,3,186}},
            /* Biceps */ {{82,176,100,184,108,208,106,238,94,250,82,238,77,212,76,188}},
            /* Abs */ {{4,196,22,194,40,200,42,216,26,222,4,222},
             {4,228,26,228,42,224,43,242,28,248,4,248},
             {4,254,28,254,43,250,43,268,28,274,4,274},
             {4,280,28,280,42,276,42,300,32,338,16,360,4,362}},
            /* Obliques */ {{72,196,74,212,70,246,66,282,60,316,50,302,48,262,50,226,58,204}},
            /* Quads */ {{64,332,74,366,77,410,74,454,64,494,48,506,34,488,24,440,20,404,30,384,48,356}},
            /* Glutes */ {},
            /* Hamstrings */ {},
            /* Calves */ {{62,540,68,560,66,596,58,632,50,628,48,590,52,556},
             {30,540,38,560,42,600,38,632,32,620,26,582,26,556}}};
    private static final int[][][] REAR={
            /* Back */ {{3,90,16,92,26,104,56,114,62,128,54,146,46,168,66,178,74,196,70,232,62,262,48,280,30,262,14,250,3,248}},
            /* Forearms */ {{84,248,96,252,108,244,110,276,106,306,100,334,90,334,84,300,82,270}},
            /* Shoulders */ {{62,116,80,118,98,134,102,158,96,178,82,172,62,170,54,166,60,146,68,128}},
            /* Triceps */ {{80,180,98,184,106,206,104,232,92,246,82,232,78,206}},
            /* Chest */ {},
            /* Biceps */ {},
            /* Abs */ {},
            /* Obliques */ {},
            /* Quads */ {},
            /* Glutes */ {{4,318,20,302,44,292,62,302,74,330,76,358,66,378,42,384,18,380,4,366}},
            /* Hamstrings */ {{76,376,78,410,74,452,64,494,52,512,40,492,28,452,22,410,20,388,42,392,66,386}},
            /* Calves */ {{54,536,66,546,70,570,66,604,56,624,48,600,46,560},
             {42,540,44,566,44,604,38,622,30,596,26,562,32,544}}};
    private static final java.util.Map<int[],Path> BLOBS=new java.util.IdentityHashMap<>(),STILLS=new java.util.IdentityHashMap<>();
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
    private int[] colors;

    BodyArt(Context c,int[] colors){super(c);show(colors);}
    void show(int[] colors){this.colors=colors;invalidate();}

    @Override protected void onDraw(Canvas c){both(c,getWidth(),getHeight()/710f,0,colors,BLOBS,paint);}

    /** The muscles of a movement as a picture: what has no clip, no cover and no drawing of its own still shows what it is for.
     *  points: per muscle group, see Muscles. Any thread. */
    static synchronized Bitmap still(double[] points,int w,int h) {
        double most=0;
        for(double v:points)most=Math.max(most,v);
        int[] colors=new int[points.length];
        for(int g=0;g<colors.length;g++)colors[g]=points[g]<=0?0xff3a3b3e:points[g]<most?0xff8f949c:0xffe4e6ea;
        Bitmap out=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
        float tall=Math.min(h*.9f,w*1.05f);                       // both bodies are about as wide as they are tall
        both(new Canvas(out),w,tall/710,(h-tall)/2,colors,STILLS,new Paint(Paint.ANTI_ALIAS_FLAG));
        return out;
    }
    private static void both(Canvas c,float w,float scale,float top,int[] colors,java.util.Map<int[],Path> blobs,Paint paint) {
        float apart=Math.min(w*.25f,190*scale);
        c.save();
        c.translate(0,top);
        figure(c,FRONT,w/2-apart,scale,colors,blobs,paint);
        figure(c,REAR,w/2+apart,scale,colors,blobs,paint);
        c.restore();
    }
    private static void figure(Canvas c,int[][][] parts,float x,float scale,int[] colors,java.util.Map<int[],Path> blobs,Paint paint) {
        for(int side=1;side>=-1;side-=2) {
            c.save();
            c.translate(x,0);
            c.scale(scale*side,scale);
            for(int[] line:OUTLINE)blob(c,line,BASE,blobs,paint);
            c.restore();
        }
        for(int side=1;side>=-1;side-=2) {
            c.save();
            c.translate(x,0);
            c.scale(scale*side,scale);
            for(int g=0;g<parts.length;g++)for(int[] line:parts[g])blob(c,line,colors[g],blobs,paint);
            c.restore();
        }
    }
    /** Through the middle of every edge, bent at every corner. */
    private static void blob(Canvas c,int[] p,int color,java.util.Map<int[],Path> blobs,Paint paint) {
        Path path=blobs.get(p);
        if(path==null) {                               // once for all bodies, see Shapes
            path=new Path();
            int n=p.length;
            path.moveTo((p[n-2]+p[0])/2f,(p[n-1]+p[1])/2f);
            for(int i=0;i<n;i+=2)path.quadTo(p[i],p[i+1],(p[i]+p[(i+2)%n])/2f,(p[i+1]+p[(i+3)%n])/2f);
            path.close();
            blobs.put(p,path);
        }
        paint.setColor(color);
        c.drawPath(path,paint);
    }
}
