package app.homegym;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.TextView;

import java.util.List;

import static app.homegym.GymScreen.place;

/** The quiet look of the pages to browse: black ground, one family of letters, pictures without writing on them, and the
 *  colour of the person only on what comes next. Everything in the 1080 x 1920 viewport. */
final class Look {
    static final int GROUND=0xff000000,FILL=0xff1c1c1e,RAISED=0xff2c2c2e,THUMB=0xff55555a,GLASS=0xd9242426,
            LABEL=0xffffffff,SECOND=0xff98989f,THIRD=0xff5f5f65,LINE=0xff29292c,WARN=0xffffc83d;
    static final int SIDE=40,WIDE=1000;                    // margins of every page, and what is between them
    private Look(){}

    // ---------------------------------------------------------------- letters

    private static Typeface regular,medium,semi,title,heavy,verse;
    static Typeface regular(Context c){return regular!=null?regular:(regular=face(c,"Inter-Regular"));}
    static Typeface medium(Context c){return medium!=null?medium:(medium=face(c,"Inter-Medium"));}
    static Typeface semi(Context c){return semi!=null?semi:(semi=face(c,"Inter-SemiBold"));}
    static Typeface title(Context c){return title!=null?title:(title=face(c,"InterDisplay-SemiBold"));}
    static Typeface heavy(Context c){return heavy!=null?heavy:(heavy=face(c,"InterDisplay-Bold"));}
    /** Only for the words of a song. */
    static Typeface verse(Context c){return verse!=null?verse:(verse=face(c,"InstrumentSerif-Italic"));}
    private static Typeface face(Context c,String name){return Typeface.createFromAsset(c.getAssets(),name+".ttf");}

    static TextView words(FrameLayout p,String s,int x,int y,int w,int h,int px,Typeface face,int ink) {
        TextView t=place(p,new TextView(p.getContext()),x,y,w,h);
        t.setTypeface(face);
        t.setIncludeFontPadding(false);
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setTextColor(ink);
        t.setTextSize(TypedValue.COMPLEX_UNIT_PX,px);
        t.setLetterSpacing(px>=30?-.018f:-.011f);
        t.setMaxLines(1);
        t.setSingleLine();
        t.setEllipsize(TextUtils.TruncateAt.END);
        t.setText(s);
        return t;
    }
    static TextView middle(FrameLayout p,String s,int x,int y,int w,int h,int px,Typeface face,int ink) {
        TextView t=words(p,s,x,y,w,h,px,face,ink);
        t.setGravity(Gravity.CENTER);
        return t;
    }
    static TextView right(FrameLayout p,String s,int x,int y,int w,int h,int px,Typeface face,int ink) {
        TextView t=words(p,s,x,y,w,h,px,face,ink);
        t.setGravity(Gravity.CENTER_VERTICAL|Gravity.RIGHT);
        return t;
    }
    /** From the top, as many lines as it needs up to most. Its height is tall(...). */
    static TextView lines(FrameLayout p,String s,int x,int y,int w,int most,int px,Typeface face,int ink) {
        TextView t=words(p,s,x,y,w,FrameLayout.LayoutParams.WRAP_CONTENT,px,face,ink);
        t.setGravity(Gravity.TOP);
        t.setSingleLine(false);
        t.setMaxLines(most);
        t.setLineSpacing(px*.18f,1);
        return t;
    }
    static int tall(TextView t) {
        int w=t.getLayoutParams().width;
        t.measure(View.MeasureSpec.makeMeasureSpec(w,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED));
        return t.getMeasuredHeight();
    }
    static int wide(TextView t){return (int)Math.ceil(t.getPaint().measureText(t.getText().toString()));}
    /** Long names get smaller before they are cut. */
    static TextView fit(TextView t,int width,int px,float least) {
        int w=wide(t);
        if(w>width)t.setTextSize(TypedValue.COMPLEX_UNIT_PX,Math.max(px*least,(float)px*width/w));
        return t;
    }
    static String dots(String s){return s.replace(" ▪ "," · ").replace("  •  "," · ").replace("   •   "," · ");}
    static String dots(String a,String b){return a.isEmpty()?b:b.isEmpty()?a:a+" · "+b;}

    // ---------------------------------------------------------------- shapes

    static GradientDrawable shape(int fill,int radius){return GymScreen.shape(fill,radius,0);}
    /** A sheet that floats over the page. */
    static GradientDrawable glass(int radius) {
        GradientDrawable g=shape(GLASS,radius);
        g.setStroke(1,0x24ffffff);
        return g;
    }
    static FrameLayout box(FrameLayout p,int x,int y,int w,int h,int fill,int radius) {
        FrameLayout v=place(p,new FrameLayout(p.getContext()),x,y,w,h);
        if(fill!=0)v.setBackground(shape(fill,radius));
        return v;
    }
    static View line(FrameLayout p,int x,int y,int w) {
        View v=place(p,new View(p.getContext()),x,y,w,1);
        v.setBackgroundColor(LINE);
        return v;
    }
    static void space(FrameLayout p,int y,int h){place(p,new View(p.getContext()),0,y,1,h);}
    /** The page fades out under what floats over it. */
    static View fade(FrameLayout p,int y,int h,boolean down,int ground) {
        View v=place(p,new View(p.getContext()),0,y,1080,h);
        int clear=ground&0x00ffffff,half=clear|0xb8000000;
        v.setBackground(new GradientDrawable(down?GradientDrawable.Orientation.TOP_BOTTOM:GradientDrawable.Orientation.BOTTOM_TOP,new int[]{ground,half,clear}));
        return v;
    }

    // ---------------------------------------------------------------- controls

    /** A round button of glass with one mark. */
    static FrameLayout round(GymScreen a,FrameLayout p,Mark mark,int x,int y,int size,String label,Runnable click) {
        FrameLayout v=box(p,x,y,size,size,0,0);
        v.setBackground(glass(size/2));
        place(v,new Art(a,mark,LABEL,size>80?1.4f:1),0,0,size,size);
        tap(a,v,label,size/2,click);
        return v;
    }
    /** The one thing to do next is filled with the colour of the person, everything else is grey. */
    static TextView button(GymScreen a,FrameLayout p,String name,int x,int y,int w,int h,int fill,Runnable click) {
        TextView t=middle(p,name,x,y,w,h,h>=80?28:23,semi(a),GymScreen.ink(fill));
        t.setBackground(shape(fill,h/2));
        tap(a,t,name,h/2,click);
        return t;
    }
    static void tap(GymScreen a,View v,String label,int radius,Runnable click) {
        a.tap(v,label,click);
        v.setForeground(new android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x33ffffff),null,shape(0xffffffff,radius)));
    }
    interface Pick {void at(int index);}
    /** One of a few, side by side. */
    static FrameLayout segments(GymScreen a,FrameLayout p,String[] names,int on,int x,int y,int w,int h,Pick pick) {
        FrameLayout bar=box(p,x,y,w,h,FILL,h/2);
        int each=(w-8)/names.length;
        for(int i=0;i<names.length;i++) {
            int at=i;
            TextView t=middle(bar,names[i],4+each*i,4,each,h-8,h>=60?24:21,on==i?semi(a):medium(a),on==i?LABEL:SECOND);
            if(on==i)t.setBackground(shape(THUMB,(h-8)/2));
            t.setSelected(on==i);
            tap(a,t,names[i],(h-8)/2,()->pick.at(at));
        }
        return bar;
    }
    /** A row to swipe, one marked. Returns the row so that its place can be kept. */
    static HorizontalScrollView chips(GymScreen a,FrameLayout p,List<String> names,int on,int y,Pick pick) {
        HorizontalScrollView row=place(p,new HorizontalScrollView(a),0,y,1080,60);
        row.setOverScrollMode(View.OVER_SCROLL_NEVER);
        row.setHorizontalScrollBarEnabled(false);
        FrameLayout in=new FrameLayout(a);
        int x=SIDE;
        for(int i=0;i<names.size();i++) {
            int at=i;
            TextView t=middle(in,names.get(i),x,0,100,60,23,medium(a),on==i?GROUND:LABEL);
            int w=wide(t)+52;
            t.getLayoutParams().width=w;
            t.setBackground(shape(on==i?LABEL:FILL,30));
            t.setSelected(on==i);
            tap(a,t,names.get(i),30,()->pick.at(at));
            x+=w+12;
        }
        int whole=Math.max(1080,x-12+SIDE);
        in.setMinimumWidth(whole);
        row.addView(in,new HorizontalScrollView.LayoutParams(whole,60));
        return row;
    }
    /** The name of a shelf. With somewhere to go it is a button with a small arrow. */
    static void heading(GymScreen a,FrameLayout p,String name,int y,Runnable all) {
        TextView t=words(p,name,SIDE,y,900,52,36,title(a),LABEL);
        if(all==null)return;
        int w=Math.min(900,wide(t));
        place(p,new Art(a,Mark.NEXT,SECOND),SIDE+w+4,y+4,40,48);
        View hit=place(p,new View(a),SIDE-14,y-6,w+72,64);
        tap(a,hit,"All in "+name,32,all);
    }
    /** How far, as a thin line. */
    static final class Bar extends View {
        private final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float part;
        private final int ink;
        Bar(Context c,int done,int all,int ink){super(c);part=all<=0?0:Math.min(1f,done/(float)all);this.ink=ink;}
        @Override protected void onDraw(Canvas c) {
            float r=getHeight()/2f;
            p.setColor(RAISED);c.drawRoundRect(0,0,getWidth(),getHeight(),r,r,p);
            if(part>0){p.setColor(ink);c.drawRoundRect(0,0,Math.max(getHeight(),getWidth()*part),getHeight(),r,r,p);}
        }
    }

    /** A question with a few answers. One answer has the colour of the person; of several none stands out. */
    static FrameLayout ask(GymScreen a,FrameLayout stage,String title,String text,String[] options,LiftSheet.Choice choice,Runnable close) {
        FrameLayout dim=box(stage,0,0,1080,1920,0xb8000000,0);
        dim.setTag("actions");
        dim.setOnClickListener(v->close.run());
        dim.setContentDescription("Close");
        FrameLayout panel=place(dim,new FrameLayout(a),150,0,780,0);
        LiftSheet.shield(panel);
        panel.setBackground(shape(FILL,48));
        TextView name=lines(panel,title,60,56,660,2,38,heavy(a),LABEL);
        name.setGravity(Gravity.CENTER_HORIZONTAL);
        int y=56+tall(name)+20;
        if(!text.isEmpty()) {
            TextView words=lines(panel,text,60,y,660,24,25,regular(a),0xffd1d1d6);
            words.setGravity(Gravity.CENTER_HORIZONTAL);
            y+=tall(words)+20;
        }
        y+=16;
        for(int i=0;i<options.length;i++) {
            int index=i;
            boolean ends=options[i].startsWith("Discard") || options[i].startsWith("Delete") || options[i].startsWith("Leave");
            TextView b=button(a,panel,options[i],110,y,560,76,options.length==1 && !ends?a.accent():RAISED,()->{close.run();choice.pick(index);});
            b.setTextSize(TypedValue.COMPLEX_UNIT_PX,25);
            if(ends)b.setTextColor(0xffff6961);
            y+=88;
        }
        String no=options.length==0?"Close":"Cancel";
        TextView b=middle(panel,no,110,y,560,76,25,semi(a),options.length==0?LABEL:SECOND);
        if(options.length==0)b.setBackground(shape(RAISED,38));
        tap(a,b,no,38,close);
        FrameLayout.LayoutParams at=(FrameLayout.LayoutParams)panel.getLayoutParams();
        at.height=y+76+36;
        at.topMargin=(1920-at.height)/2;
        return dim;
    }

    // ---------------------------------------------------------------- marks

    enum Mark {BACK,NEXT,MORE,ADD,FILTER,TICK,PLAY,PAIR,SAVE,SAVED,MUSIC,LINK,HOME,BROWSE,CUSTOM,CALENDAR,PERSON,MOON}
    private static final android.graphics.Path CRESCENT=new android.graphics.Path();
    static {
        android.graphics.Path bite=new android.graphics.Path();
        CRESCENT.addCircle(-1,1,13,android.graphics.Path.Direction.CW);
        bite.addCircle(6,-6,11.5f,android.graphics.Path.Direction.CW);
        CRESCENT.op(bite,android.graphics.Path.Op.DIFFERENCE);
    }
    /** Thin round lines in one weight, in the middle of the view. */
    static final class Art extends View {
        private final Mark mark;
        private final int ink;
        private final float scale;
        private final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        Art(Context c,Mark mark,int ink){this(c,mark,ink,1);}
        Art(Context c,Mark mark,int ink,float scale) {
            super(c);
            this.mark=mark;this.ink=ink;this.scale=scale;
            p.setColor(ink);p.setStrokeJoin(Paint.Join.ROUND);
        }
        private void line(Canvas c,float... xy){p.setStrokeWidth(3);Shapes.line(c,p,xy,xy.length);}
        private void ring(Canvas c,float x,float y,float r){p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(3);c.drawCircle(x,y,r,p);p.setStyle(Paint.Style.FILL);}
        private void dot(Canvas c,float x,float y,float r){p.setStyle(Paint.Style.FILL);c.drawCircle(x,y,r,p);}
        private void frame(Canvas c,float l,float t,float r,float b,float round) {
            p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(3);c.drawRoundRect(l,t,r,b,round,round,p);p.setStyle(Paint.Style.FILL);
        }
        @Override protected void onDraw(Canvas c) {
            c.translate(getWidth()*.5f,getHeight()*.5f);
            c.scale(scale,scale);
            switch(mark) {
                case BACK:line(c,4,-10,-6,0,4,10);break;
                case NEXT:line(c,-4,-8,4,0,-4,8);break;
                case MORE:for(int i=-1;i<2;i++)dot(c,i*10,0,2.8f);break;
                case ADD:line(c,-11,0,11,0);line(c,0,-11,0,11);break;
                case FILTER:line(c,-12,-7,12,-7);line(c,-7,0,7,0);line(c,-3,7,3,7);break;
                case TICK:line(c,-7,1,-2,6,8,-6);break;
                case PLAY:p.setStyle(Paint.Style.FILL_AND_STROKE);p.setStrokeWidth(3);c.drawPath(Shapes.closed(-6,-9,9,0,-6,9),p);p.setStyle(Paint.Style.FILL);break;
                case PAIR:
                    dot(c,-7,-8,5.5f);dot(c,9,-7,4.6f);
                    c.drawArc(-18,0,4,24,180,180,true,p);
                    c.drawArc(6,1,19,23,180,180,true,p);
                    break;
                case SAVED:p.setStyle(Paint.Style.FILL_AND_STROKE);p.setStrokeWidth(3);c.drawPath(Shapes.closed(-8,-11,8,-11,8,11,0,4,-8,11),p);p.setStyle(Paint.Style.FILL);break;
                case SAVE:p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(3);c.drawPath(Shapes.closed(-8,-11,8,-11,8,11,0,4,-8,11),p);p.setStyle(Paint.Style.FILL);break;
                case MUSIC:line(c,-5,8,-5,-9,9,-12,9,5);dot(c,-9,9,4.4f);dot(c,5,6,4.4f);break;
                case LINK:line(c,-12,0,12,0);line(c,-9,-6,-9,6);line(c,9,-6,9,6);line(c,-13,-3,-13,3);line(c,13,-3,13,3);break;
                case HOME:line(c,-13,0,0,-12,13,0);line(c,-9,-2,-9,12,9,12,9,-2);break;
                case BROWSE:
                    for(int i=0;i<4;i++)frame(c,i%2==0?-12:2,i<2?-12:2,i%2==0?-2:12,i<2?-2:12,3);
                    break;
                case CALENDAR:frame(c,-12,-10,12,12,5);line(c,-12,-3,12,-3);line(c,-6,-14,-6,-10);line(c,6,-14,6,-10);break;
                case PERSON:ring(c,0,-7,6);p.setStyle(Paint.Style.STROKE);p.setStrokeCap(Paint.Cap.ROUND);c.drawArc(-13,4,13,30,198,144,false,p);p.setStrokeCap(Paint.Cap.BUTT);p.setStyle(Paint.Style.FILL);break;
                case MOON:p.setStyle(Paint.Style.FILL);c.drawPath(CRESCENT,p);break;
                case CUSTOM:line(c,-12,-8,12,-8);line(c,-12,0,3,0);line(c,-12,8,3,8);line(c,11,-1,11,11);line(c,5,5,17,5);break;
            }
        }
    }
}
