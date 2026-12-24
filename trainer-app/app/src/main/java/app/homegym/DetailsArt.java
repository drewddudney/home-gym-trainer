package app.homegym;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;

/** Small vector marks drawn in the same 1080-wide space as the details page. */
final class DetailsArt extends View {
    enum Symbol { BACK, DELETE, SAVED, UNSAVED, EQUIPMENT, MUSCLES, CHEVRON, PLAY, PARTNERS, PEOPLE,
        MUSIC, RADIO, PLUS, TICK, INFO, NEXT, BUILT, HANDLES, BAR, ROPE, MAT, BENCH, ROLLER }
    private final Symbol symbol;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final boolean lower;
    private boolean core, full;

    DetailsArt(Context c, Symbol symbol, boolean lower) {
        super(c);
        this.symbol = symbol;
        this.lower = lower;
    }

    void focus(String area) {
        core="Core".equals(area);
        full="Full".equals(area);
        invalidate();
    }

    private void trace(Canvas c, int color, float width, float... xy) {
        p.setColor(color);
        p.setStyle(width == 0 ? Paint.Style.FILL : Paint.Style.STROKE);
        p.setStrokeWidth(width);
        c.drawPath(width == 0 ? Shapes.closed(xy) : Shapes.open(xy), p);
    }

    private void oval(Canvas c, int ink, float x,float y,float rx,float ry) {
        p.setColor(ink);
        p.setStyle(Paint.Style.FILL);
        c.drawOval(x-rx,y-ry,x+rx,y+ry,p);
    }

    private void circle(Canvas c,float x,float y,float radius,int ink,float w) {
        p.setStyle(Paint.Style.STROKE);
        p.setColor(ink);
        p.setStrokeWidth(w);
        c.drawCircle(x,y,radius,p);
    }

    @Override protected void onDraw(Canvas c) {
        final int white = 0xffffffff;
        c.translate(getWidth() * .5f, getHeight() * .5f);
        switch (symbol) {
            case BACK:
                trace(c,white,3,-12,0,12,0);
                trace(c,white,3,-1,-10,-12,0,-1,10);
                break;
            case DELETE:
                trace(c,white,0,-8,-6,8,-6,8,13,-8,13);
                trace(c,white,3,-11,-10,11,-10);
                trace(c,white,3,-4,-12,4,-12);
                break;
            case UNSAVED: case SAVED:
                trace(c,white, symbol == Symbol.SAVED ? 0 : 2.5f,-8,-11,8,-11,8,11,0,5,-8,11,-8,-12);
                break;
            case HANDLES:
                trace(c,white,3,-13,9,0,-11,13,9);
                trace(c,white,5,-13,4,-13,12);
                trace(c,white,5,13,4,13,12);
                trace(c,white,5,-7,8,7,8);
                break;
            case ROPE:
                trace(c,white,4,-9,2,-6,-5,-1,-8,3,-8,7,-4,9,2);
                trace(c,white,3,0,-8,0,-12);
                oval(c,white,-10,8,4,4);
                oval(c,white,10,8,4,4);
                break;
            case MAT:
                trace(c,white,0,-10,-10,10,-10,12,-4,-12,-4);
                trace(c,white,4,-9,-1,-13,10);
                trace(c,white,4,9,-1,13,10);
                break;
            case BENCH:
                trace(c,white,7,-13,-6,13,-6);
                trace(c,white,4,-9,0,-12,10);
                trace(c,white,4,9,0,12,10);
                break;
            case BAR:
                trace(c,white,4,-13,0,13,0);
                trace(c,white,4,-10,-5,-10,5);
                trace(c,white,4,10,-5,10,5);
                break;
            case ROLLER:
                trace(c,white,0,-13,-7,7,-7,7,7,-13,7);
                oval(c,white,-13,0,3,7);
                oval(c,white,11,0,4,7);
                break;
            case EQUIPMENT:
                trace(c,white,3,-65,9,-52,-11,-39,9);
                trace(c,white,5,-65,4,-65,12);
                trace(c,white,5,-39,4,-39,12);
                trace(c,white,5,-59,8,-45,8);
                trace(c,white,5,-11,12,11,-11);
                trace(c,white,4,-9,0,-1,-8);
                trace(c,white,7,39,-6,65,-6);
                trace(c,white,4,43,0,40,10);
                trace(c,white,4,61,0,64,10);
                break;
            case MUSCLES:
                c.translate(-52,-109);
                figure(c,true);
                c.translate(104,0);
                figure(c,false);
                break;
            case CHEVRON:
                trace(c,0xff6e6e6e,3, -3,-6,3,0,-3,6);
                break;
            case NEXT:
                trace(c,white,3,-4,-8,4,0,-4,8);
                break;
            case BUILT:
                p.setColor(white);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(2.5f);
                c.drawArc(-10,-9,6,7,7,270,false,p);
                trace(c,white,0,-2,-5,1,-1,-2,3,-5,-1);
                trace(c,white,0,6,-12,7,-8,11,-7,7,-6,6,-2,5,-6,1,-7,5,-8);
                break;
            case PLAY:
                trace(c,white,0,-8,-10,9,0,-8,10);
                break;
            case PEOPLE: case PARTNERS:
                if(symbol==Symbol.PEOPLE) {
                    c.scale(1.17f,1.17f);
                    c.translate(13,0);
                }
                oval(c,white,-18,-6,3.5f,3.5f);
                oval(c,white,-9,-6,3.5f,3.5f);
                trace(c,white,0,-27,9,-24,2,-21,-1,-15,-1,-10,3,-9,9);
                trace(c,white,0,-11,0,-6,0,-3,4,-1,9,-7,9);
                if(symbol==Symbol.PARTNERS)trace(c,white,3,6,-4,14,4,22,-4);
                break;
            case RADIO: case MUSIC:
                circle(c,0,0,20,0xff707070,2);
                if (symbol==Symbol.RADIO) {
                    trace(c,white,2.5f,0,-10,7,-5);
                    trace(c,white,2.5f,-6,6,0,2,0,8,6,3);
                    trace(c,white,2.5f,-8,-6,9,6);
                } else {
                    trace(c,white,2,-4,6,-4,-5,6,-8,6,3);
                    oval(c,white,-6,6,3,3);
                    oval(c,white,4,3,3,3);
                }
                break;
            case PLUS:
                circle(c,0,0,20,0xffd8dce0,2);
                trace(c,white,2.5f,-8,0,8,0);
                trace(c,white,2.5f,0,-8,0,8);
                break;
            case TICK:
                trace(c,white,3,-7,0,-2,5,7,-5);
                break;
            case INFO:
                circle(c,0,0,8,0xff999999,2.5f);
                trace(c,0xff999999,2,0,-1,0,5);
                oval(c,0xff999999,0,-4,1.5f,1.5f);
                break;
        }
    }

    private void figure(Canvas c, boolean front) {
        int base = 0xff303133;
        int medium = 0xff48494b;
        int lit = 0xff88898b;
        int bright = 0xffffffff;
        boolean upper=!core&&!lower;
        boolean legs=lower||full;
        oval(c, base, 0,12,9,12);
        trace(c,base,0,-5,18,5,18,6,33,-6,33);
        for (int half=0; half<2; half++) {
            c.save();
            if (half==1) c.scale(-1,1);
            trace(c,base,0,0,37,5,25,26,34,19,71,16,95,21,112,18,137,17,154,
                    18,164,14,192,15,210,19,216,18,218,6,218,5,205,6,191,4,172,7,150,1,114,0,111);
            oval(c,core?lit:medium,21,45,10,12);
            trace(c,front&&upper ? lit:medium,0,21,54,30,48,32,71,22,77);
            trace(c,!front&&upper ? bright:medium,0,21,55,26,51,31,55,32,71,28,74,23,71);
            trace(c,medium,0,23,74,32,71,34,82,33,105,30,107,26,91);
            trace(c,base,0,27,104,34,104,33,120,28,126,28,114,25,116);
            trace(c,legs ? bright:medium,0,7,96,15,99,21,119,18,142,14,151,10,149,5,133);
            trace(c,legs ? lit:medium,0,10,157,16,158,18,169,14,184,12,195,9,174);
            if (front) {
                trace(c,upper ? bright:medium,0,1,39,7,37,17,38,20,41,19,53,16,57,8,58,1,54);
                if(core)trace(c,bright,0,11,61,17,61,14,88,10,90);
                trace(c,lower ? medium:bright,0,0,58,9,62,9,79,5,100,0,103);
                for (int y=66; y<86; y+=7) trace(c,base,1,0,y,10,y+1);
            } else {
                trace(c,lower ? medium:lit,0,1,33,5,28,21,34,15,37,10,52,19,53,15,78,14,86,7,80,1,77);
                trace(c,legs ? bright:core?lit:medium,0,1,95,10,92,16,89,18,110,11,116,1,115);
            }
            c.restore();
        }
    }
}
