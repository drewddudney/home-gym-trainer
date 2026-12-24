package app.homegym;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import java.nio.FloatBuffer;
import java.util.HashMap;
import java.util.Map;

/** Android 6 keeps the picture it makes of a path for good, one for every path that is new or was changed: a workout
 *  cost 2 MB. So a shape is built once and shared, and a line through changing numbers is drawn without a path. */
final class Shapes {
    private Shapes(){}
    private static final Map<FloatBuffer,Path> OPEN=new HashMap<>(),CLOSED=new HashMap<>();
    static final Path FLAME=new Path();
    static {
        FLAME.moveTo(1,-11);FLAME.quadTo(8,-3,6,4);FLAME.quadTo(4,10,-1,10);FLAME.quadTo(-7,9,-6,2);
        FLAME.quadTo(-5,-1,-2,-3);FLAME.quadTo(1,-6,1,-11);FLAME.close();
    }

    /** Through these corners, always the same object for the same corners. For fixed shapes only, and never to be changed. */
    static Path open(float... xy){return of(OPEN,xy);}
    static Path closed(float... xy){return of(CLOSED,xy);}
    private static Path of(Map<FloatBuffer,Path> all,float[] xy) {
        FloatBuffer key=FloatBuffer.wrap(xy);
        Path p=all.get(key);
        if(p==null) {
            p=new Path();
            p.moveTo(xy[0],xy[1]);
            for(int i=2;i<xy.length;i+=2)p.lineTo(xy[i],xy[i+1]);
            if(all==CLOSED)p.close();
            all.put(key,p);
        }
        return p;
    }

    /** The first n numbers as corners of one line with round bends, in the paint's colour and width. For solid colours: the pieces overlap. */
    static void line(Canvas c,Paint p,float[] xy,int n) {
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        for(int i=2;i+1<n;i+=2)c.drawLine(xy[i-2],xy[i-1],xy[i],xy[i+1],p);
        p.setStrokeCap(Paint.Cap.BUTT);
        p.setStyle(Paint.Style.FILL);
    }
}
