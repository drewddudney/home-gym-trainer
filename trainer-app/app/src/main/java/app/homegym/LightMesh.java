package app.homegym;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;

/** What every light is made of: coloured points with soft rims, many shapes in one mesh. No gradient, no line, no
 *  picture and no memory per frame, so that the trainer's small graphics chip can do it beside the video. */
class LightMesh {
    static final float WIDE=1080;
    final LightColors colors;
    final Paint over=new Paint(Paint.FILTER_BITMAP_FLAG),add=new Paint(Paint.FILTER_BITMAP_FLAG);
    final Bitmap plain=Bitmap.createBitmap(new int[]{-1,-1,-1,-1},2,2,Bitmap.Config.ARGB_8888);
    float high=1920,share=1;                               // the picker shows them in a flat little box

    LightMesh(LightColors colors) {
        this.colors=colors;
        add.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.ADD));   // light on light gets brighter
    }
    /** Between two sets the numbers of the last one stand above this: only a glimmer behind them. */
    float quiet;
    void size(float height){high=height;share=height<1000?.42f:1;}

    /** A line of light, from rim to rim: where the points stand, and how bright they are. */
    static final float[] LINE={-1,-.2f,0,.2f,1},LINE_LIT={0,.24f,1,.24f,0};
    static final float[] THIN={-1,0,1},THIN_LIT={0,1,0};
    static final float[] SOFT={-1,-.5f,0,.5f,1},SOFT_LIT={0,.46f,1,.46f,0};

    private static final float[] BALL={-1,-.68f,-.34f,0,.34f,.68f,1};

    /** Many separate strips of light in one mesh. The way from one to the next has no width. */
    final class Strips {
        private final int across,most;
        final float[] xy;
        final int[] ink;
        int rows;
        private boolean fresh=true;
        private float x0,y0;
        Strips(int rows,int across){most=rows;this.across=across;xy=new float[rows*across*2];ink=new int[rows*across];}
        void clear(){rows=0;fresh=true;}
        void next() {
            if(!fresh && rows<most)point(x0,y0);
            fresh=true;
        }
        private void point(float x,float y) {
            for(int k=0,v=rows*across;k<across;k++,v++){xy[2*v]=x;xy[2*v+1]=y;ink[v]=0;}
            rows++;
        }
        /** One cross-section: its middle, which way it lies, half its width, and its light. */
        void row(float x,float y,float nx,float ny,float w,float[] off,float[] lit,int rgb,float alpha,float white) {
            if(rows+3>most)return;
            if(fresh && rows>0)point(x,y);
            fresh=false;x0=x;y0=y;
            if(y<quiet)alpha*=Math.max(.22f,1-(quiet-y)/150);
            for(int k=0,v=rows*across;k<across;k++,v++) {
                xy[2*v]=x+nx*w*off[k];xy[2*v+1]=y+ny*w*off[k];
                ink[v]=tone(rgb,white*lit[k]*lit[k],alpha*lit[k]);
            }
            rows++;
        }
        /** A soft ball, or an egg. */
        void blob(float x,float y,float w,float h,int rgb,float alpha,float white) {
            next();
            for(int j=0;j<BALL.length;j++) {
                float v=BALL[j],lit=1-v*v;
                row(x,y+h*v,1,0,w*(float)Math.sqrt(lit),SOFT,SOFT_LIT,rgb,alpha*lit*lit,white);
            }
            next();
        }
        void draw(Canvas c,Bitmap plain,Paint paint) {
            if(rows>1)c.drawBitmapMesh(plain,across-1,rows-1,xy,0,ink,0,paint);
        }
    }

    // ---- a field of slow colours over the whole screen

    static final int GX=15,GY=27;
    final float[] field=new float[(GX+1)*(GY+1)*2];
    final int[] fieldInk=new int[(GX+1)*(GY+1)];
    private float laid;
    void lay() {
        if(laid==high)return;
        laid=high;
        for(int j=0,v=0;j<=GY;j++)for(int i=0;i<=GX;i++,v++) {
            field[2*v]=WIDE*i/GX;field[2*v+1]=high*j/GY;
        }
    }
    /** A cloud of light round one place. */
    void mist(Canvas c,float cx,float cy,float rx,float ry,float turn,float t,float alpha) {
        if(alpha<.01f)return;
        lay();
        for(int v=0;v<fieldInk.length;v++) {
            float x=(field[2*v]-cx)/rx,y=(field[2*v+1]-cy)/ry,d=x*x+y*y;
            float curl=sin(x*.27f+t+.20f*sin(y*.3f-t))*sin(y*.23f-t*.7f+.1f);
            float lit=alpha/(1+1.2f*d*d+.7f*d)*(1+.6f*curl);
            fieldInk[v]=lit<.012f?0:tone(colors.deep(turn+.10f*curl+.10f*Math.min(d,4)),0,Math.min(.56f,lit));
        }
        c.drawBitmapMesh(plain,GX,GY,field,0,fieldInk,0,over);
    }

    /** The colour with so much white in it, and this strong. */
    static int tone(int rgb,float white,float alpha) {
        if(alpha<=0)return rgb&0xffffff;
        int w=(int)(256*Math.min(1,Math.max(0,white)));
        int r=rgb>>16&255,g=rgb>>8&255,b=rgb&255;
        return (int)(255*Math.min(1,alpha))<<24|r+((255-r)*w>>8)<<16|g+((255-g)*w>>8)<<8|b+((255-b)*w>>8);
    }
    /** 1 in the middle, 0 from 1 on. */
    static float hill(float x){float d=1-x*x;return d<=0?0:d*d;}

    private static final float[] WAVE=new float[1024];
    static {for(int i=0;i<1024;i++)WAVE[i]=(float)Math.sin(2*Math.PI*i/1024);}
    /** Of whole turns. */
    static float sin(float turns){return WAVE[(int)(turns*1024+1048576)&1023];}
}
