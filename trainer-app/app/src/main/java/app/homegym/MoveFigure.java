package app.homegym;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import android.view.View;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import org.json.JSONException;
import org.json.JSONObject;

/** The moving drawing of one movement. Figures has the poses and FigureBody the picture: one mesh of coloured points,
 *  so that a new picture needs no memory and changes nothing the graphics chip keeps. */
final class MoveFigure {
    private static final String TAG="MoveFigure";
    private static volatile Map<String,String> names;      // of the figures, by movement id
    private static FigureBody drawer;                      // for all the still pictures, one at a time
    private final Figures.Move move;

    private MoveFigure(Figures.Move move){this.move=move;}

    /** Null when there is no drawing for this movement. */
    static MoveFigure of(Context c,String movementId) {
        if(movementId==null)return null;
        Map<String,String> all=names;
        if(all==null)names=all=load(c);
        Figures.Move m=Figures.get(all.get(movementId),movementId);
        return m==null?null:new MoveFigure(m);
    }
    private static Map<String,String> load(Context c) {
        try(InputStream in=c.getAssets().open("figures.json")) {
            ByteArrayOutputStream all=new ByteArrayOutputStream();
            byte[] part=new byte[4096];
            for(int n;(n=in.read(part))>0;)all.write(part,0,n);
            return read(all.toString("UTF-8"));
        } catch(java.io.IOException|JSONException e) {     // the app works without drawings
            Log.w(TAG,"no figures.json",e);
            return new HashMap<>();
        }
    }
    static Map<String,String> read(String json) throws JSONException {
        JSONObject figures=new JSONObject(json).getJSONObject("figures");
        Map<String,String> all=new HashMap<>();
        for(Iterator<String> i=figures.keys();i.hasNext();){String id=i.next();all.put(id,figures.getString(id));}
        return all;
    }

    /** Plays the drawing in a loop. It fills the view on any background; it is made for black. */
    View view(Context c){return new Player(c,move);}

    /** One picture for a list, without a background. On any thread; the caller keeps it. */
    Bitmap still(int w,int h) {
        Bitmap b=Bitmap.createBitmap(Math.max(1,w),Math.max(1,h),Bitmap.Config.ARGB_8888);
        synchronized(MoveFigure.class) {
            if(drawer==null)drawer=new FigureBody();
            drawer.draw(move,move.stillAt(),b.getWidth(),b.getHeight());
            new Mesh().draw(new Canvas(b),drawer);
        }
        return b;
    }

    private static final class Mesh {
        private final Paint paint=new Paint(Paint.FILTER_BITMAP_FLAG);
        private final Bitmap plain=Bitmap.createBitmap(new int[]{-1,-1,-1,-1},2,2,Bitmap.Config.ARGB_8888);
        void draw(Canvas c,FigureBody body) {
            if(body.rows>1)c.drawBitmapMesh(plain,FigureBody.ACROSS-1,body.rows-1,body.xy,0,body.ink,0,paint);
        }
    }

    private static final class Player extends View {
        /** Just over one refresh of the screen, so that every second one gets a new picture: 30 a second. */
        private static final long NEXT=20,HIDDEN=400;
        private final FigureBody body=new FigureBody();
        private final Mesh mesh=new Mesh();
        private final Figures.Move move;
        private final Rect seen=new Rect();
        private float seconds;
        private long last;
        private boolean moves;
        private final Runnable next=new Runnable() {
            @Override public void run() {
                // scrolled out of the screen: only look now and then whether it is back
                if(getGlobalVisibleRect(seen))invalidate();else postDelayed(this,HIDDEN);
            }
        };
        Player(Context c,Figures.Move move) {
            super(c);
            this.move=move;
            seconds=move.stillAt();                        // starts where the still picture is
        }
        @Override protected void onDraw(Canvas c) {
            int w=getWidth()-getPaddingLeft()-getPaddingRight(),h=getHeight()-getPaddingTop()-getPaddingBottom();
            if(w<=0 || h<=0)return;
            long now=SystemClock.uptimeMillis();
            if(moves) {
                // after a break or a slow moment it goes on where it was
                if(last!=0)seconds=(seconds+Math.min(100,now-last)/1000f)%move.length();
                last=now;
                removeCallbacks(next);                     // somebody else may have asked for this picture
                postDelayed(next,NEXT);
            }
            body.draw(move,seconds,w,h);
            c.save();
            c.translate(getPaddingLeft(),getPaddingTop());
            c.clipRect(0,0,w,h);
            mesh.draw(c,body);
            c.restore();
        }
        private void check() {
            boolean on=isAttachedToWindow() && getWindowVisibility()==VISIBLE && isShown();
            boolean still=Settings.Global.getFloat(getContext().getContentResolver(),Settings.Global.ANIMATOR_DURATION_SCALE,1)==0;
            if(still)seconds=move.stillAt();
            moves=on && !still;
            last=0;
            removeCallbacks(next);
            if(on)invalidate();
        }
        @Override protected void onAttachedToWindow(){super.onAttachedToWindow();check();}
        @Override protected void onDetachedFromWindow(){super.onDetachedFromWindow();moves=false;removeCallbacks(next);}
        @Override protected void onWindowVisibilityChanged(int v){super.onWindowVisibilityChanged(v);check();}
        @Override protected void onVisibilityChanged(View changed,int v){super.onVisibilityChanged(changed,v);if(move!=null)check();}
    }
}
