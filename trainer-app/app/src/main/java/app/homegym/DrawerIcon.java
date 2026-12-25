package app.homegym;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

/** Icons of the drawer and the music card, drawn on one 24-unit grid. From the household's own ControlIcon. */
final class DrawerIcon extends View {
    enum Kind {PREVIOUS,PLAY,PAUSE,NEXT,VOLUME,MUTED,DISPLAY,MIX,WIFI,BLUETOOTH,TRAINER,SLEEP,NOTE,BACK,HEADPHONES,POWER,UPDATE}
    private final Paint ink=new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Path MOON=new Path();
    static {
        MOON.moveTo(10,2.5f);
        MOON.cubicTo(5,13,15,18,21.3f,15);MOON.cubicTo(16.6f,26.3f,1,21.5f,2.7f,10.7f);MOON.quadTo(3.7f,4.4f,10,2.5f);
    }
    private final float size;
    private Kind kind;
    private int tint,badge;
    DrawerIcon(Context c,Kind kind,float size,int tint) {
        super(c);
        this.kind=kind;this.size=size;this.tint=tint;
        ink.setStrokeCap(Paint.Cap.ROUND);
        ink.setStrokeJoin(Paint.Join.ROUND);
        ink.setStrokeWidth(1.85f);
    }
    void show(Kind value,int color) {
        if(kind==value && tint==color)return;
        kind=value;tint=color;
        invalidate();
    }
    /** A small green number on the icon, 0 = none. */
    void count(int n){if(badge!=n){badge=n;invalidate();}}
    private void draw(Canvas c,float... xy){c.drawPath(Shapes.open(xy),ink);}
    @Override protected void onDraw(Canvas c) {
        int save=c.save();
        c.translate((getWidth()-size)/2,(getHeight()-size)/2);
        c.scale(size/24,size/24);
        ink.setColor(tint);
        ink.setStyle(Paint.Style.STROKE);
        switch(kind) {
            case PLAY: ink.setStyle(Paint.Style.FILL_AND_STROKE);draw(c,6,4,19,12,6,20,6,4);break;
            case PAUSE:
                ink.setStyle(Paint.Style.FILL);
                c.drawRoundRect(5,3,10,21,1,1,ink);c.drawRoundRect(14,3,19,21,1,1,ink);break;
            case PREVIOUS: case NEXT:
                if(kind==Kind.PREVIOUS)c.scale(-1,1,12,12);
                ink.setStyle(Paint.Style.FILL_AND_STROKE);
                draw(c,4,4,17,12,4,20,4,4);c.drawRoundRect(18,4,19,20,.5f,.5f,ink);break;
            case VOLUME: case MUTED:
                draw(c,2,9,6,9,11,5,11,19,6,15,2,15,2,9);
                if(kind==Kind.VOLUME){c.drawArc(4,6,16,18,-38,76,false,ink);c.drawArc(-1,1,21,23,-39,78,false,ink);}
                else {c.drawLine(16,9,22,15,ink);c.drawLine(22,9,16,15,ink);}
                break;
            case DISPLAY:
                c.drawCircle(12,12,5,ink);
                for(int i=0;i<8;i++){c.drawLine(12,1.5f,12,4,ink);c.rotate(45,12,12);}
                break;
            case MIX:
                for(int i=0;i<3;i++) {
                    float x=5+7*i,y=i==1?8:15;
                    c.drawLine(x,3,x,y-2,ink);c.drawLine(x,y+2,x,21,ink);c.drawCircle(x,y,2,ink);
                }
                break;
            case WIFI:
                for(int r=14;r>=6;r-=4)c.drawArc(12-r,19-r,12+r,19+r,223,94,false,ink);
                ink.setStyle(Paint.Style.FILL);c.drawCircle(12,19,1.6f,ink);break;
            case BLUETOOTH: draw(c,5,6,18,17,12,22,12,2,18,7,5,18);break;
            case TRAINER:
                c.drawRoundRect(5,2,19,22,3,3,ink);c.drawLine(9,18,15,18,ink);c.drawLine(10,7,14,7,ink);break;
            case SLEEP: c.drawPath(MOON,ink);break;
            case NOTE:
                draw(c,6,17,6,6,19,3,19,15);c.drawLine(6,9,19,6,ink);
                ink.setStyle(Paint.Style.FILL);
                c.drawOval(.8f,15.5f,6.9f,21,ink);c.drawOval(13.8f,13,19.9f,18.5f,ink);break;
            case BACK: draw(c,15,4,7,12,15,20);break;
            case HEADPHONES:
                c.drawArc(4,4,20,20,180,180,false,ink);c.drawLine(4,12,4,17,ink);c.drawLine(20,12,20,17,ink);
                ink.setStyle(Paint.Style.FILL_AND_STROKE);
                c.drawRoundRect(4,14,7,20,1,1,ink);c.drawRoundRect(17,14,20,20,1,1,ink);break;
            case UPDATE: c.drawLine(12,3,12,14.5f,ink);draw(c,7,10,12,15,17,10);c.drawLine(4.5f,20.5f,19.5f,20.5f,ink);break;
            case POWER: c.drawArc(4,5,20,21,-58,296,false,ink);c.drawLine(12,2.5f,12,11,ink);break;
        }
        if(badge>0) {
            ink.setStyle(Paint.Style.FILL);
            ink.setColor(0xff7be08a);c.drawCircle(20,4,5.4f,ink);
            ink.setColor(0xff0e2213);ink.setTextSize(8.4f);ink.setTextAlign(Paint.Align.CENTER);ink.setFakeBoldText(true);
            c.drawText(String.valueOf(badge),20,7,ink);
        }
        c.restoreToCount(save);
    }
}
