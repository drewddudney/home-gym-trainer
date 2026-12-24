package app.homegym;

import android.annotation.SuppressLint;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;

/** What the controls, their pages and the account have in common: the head of a page, a quiet group of rows, and a level to drag. */
final class Rows {
    static final int BAD=0xffff6961,INSET=32;
    private Rows(){}

    /** The round button and the title beside it, which ends at x = until. */
    static void head(GymScreen a,FrameLayout p,String title,String back,int until,Runnable close) {
        Look.round(a,p,Look.Mark.BACK,Look.SIDE,74,64,back,close);
        Look.fit(Look.words(p,title,124,66,until-124,80,52,Look.heavy(a),Look.LABEL),until-124,52,.6f);
    }
    /** Lists of settings stand together on one ground. */
    static FrameLayout group(FrameLayout p,int y,int h){return Look.box(p,Look.SIDE,y,Look.WIDE,h,Look.FILL,36);}
    /** One line: the name, and what it is now on the right in grey. With click it leads somewhere and has a small arrow.
     *  x: where the name begins, right of a picture that the caller draws. */
    static FrameLayout row(GymScreen a,FrameLayout group,int index,int high,int x,String name,String value,String label,Runnable click) {
        FrameLayout r=GymScreen.place(group,new FrameLayout(a),0,high*index,Look.WIDE,high);
        if(index>0)Look.line(r,x,0,Look.WIDE-x);
        int end=Look.WIDE-(click==null?INSET:64);
        TextView v=Look.right(r,value,0,0,end,high,25,Look.regular(a),Look.SECOND);
        int w=Math.min(Look.wide(v)+4,(end-x)*2/3);
        FrameLayout.LayoutParams at=(FrameLayout.LayoutParams)v.getLayoutParams();
        at.leftMargin=end-w;at.width=w;
        Look.words(r,name,x,0,end-w-x-20,high,27,Look.medium(a),Look.LABEL);
        if(click==null)return r;
        GymScreen.place(r,new Look.Art(a,Look.Mark.NEXT,Look.THIRD),Look.WIDE-58,0,40,high);
        Look.tap(a,r,label,36,click);
        return r;
    }
    /** Small words under a group. Returns where they end. */
    static int foot(GymScreen a,FrameLayout p,String text,int y,int most) {
        return y+Look.tall(Look.lines(p,text,Look.SIDE+INSET,y,Look.WIDE-2*INSET,most,22,Look.regular(a),Look.SECOND));
    }

    /** A level in percent, thick enough for any finger: white up to where it stands, its picture at one end, the number at the other. */
    abstract static class Level extends View {
        private final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        private final String name;
        private final DrawerIcon icon;                     // null = none
        private DrawerIcon.Kind kind;
        private int value=-1;
        private String number="";
        private boolean held;
        Level(GymScreen a,String name,DrawerIcon.Kind kind) {
            super(a);
            this.name=name;this.kind=kind;
            icon=kind==null?null:new DrawerIcon(a,kind,38,Look.LABEL);
            p.setTypeface(Look.semi(a));p.setTextSize(24);p.setTextAlign(Paint.Align.RIGHT);
        }
        /** The finger is here. last: it lifts or is taken away. */
        abstract void moved(int percent,boolean changed,boolean last);
        void set(int percent) {
            setContentDescription(name+", "+percent+" percent");
            if(!held)show(percent);
        }
        void picture(DrawerIcon.Kind now){if(kind!=now){kind=now;invalidate();}}
        private void show(int percent) {
            if(value==percent)return;
            value=percent;number=percent+"%";
            invalidate();
        }
        @Override protected void onSizeChanged(int w,int h,int oldW,int oldH) {
            MusicCard.round(this,h/2);
            if(icon!=null)icon.layout(0,0,h+8,h);
        }
        /** Icon and number, once light on the empty part and once dark on the white one. */
        private void write(Canvas c,int ink) {
            if(icon!=null){icon.show(kind,ink);icon.draw(c);}
            p.setColor(ink);
            c.drawText(number,getWidth()-30,getHeight()/2f+8.5f,p);
        }
        @Override protected void onDraw(Canvas c) {
            float x=getWidth()*value/100f;
            c.drawColor(Look.RAISED);
            write(c,Look.LABEL);
            if(value<=0)return;
            c.save();
            c.clipRect(0,0,x,getHeight());
            c.drawColor(Look.LABEL);
            write(c,Look.GROUND);
            c.restore();
        }
        @SuppressLint("ClickableViewAccessibility")
        @Override public boolean onTouchEvent(MotionEvent e) {
            boolean gone=e.getActionMasked()==MotionEvent.ACTION_CANCEL,last=gone || e.getActionMasked()==MotionEvent.ACTION_UP;
            held=!last;
            getParent().requestDisallowInterceptTouchEvent(held);
            int before=value;
            if(!gone) {
                int v=Math.round(e.getX()*100/getWidth());
                show(v<3?0:v>97?100:v);                     // the ends must be easy to hit
                setContentDescription(name+", "+value+" percent");
            }
            moved(value,value!=before,last);
            return true;
        }
    }
}
