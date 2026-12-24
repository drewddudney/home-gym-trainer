package app.homegym;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.*;
import android.widget.*;

/** The design surface is the original trainer's 1080 × 1920 portrait viewport. */
abstract class GymScreen extends Activity {
    static final int BLACK=0xff000000, PAGE=0xff0d0f12, CARD=0xff171a20, DOCK=0xff1d2127,
            EDGE=0xff2c323c, SOFT=0xff8b93a0, WHITE=0xffffffff, GOLD=0xffffc83d;
    Typeface regular, medium, semi, bold, tall;
    FrameLayout stage;
    Runnable back;
    abstract int accent();

    // Before Android splits a gesture between the dial and other controls. Each button
    // alone can see a single finger even when two are down on the same screen.
    boolean multiTouch;
    @Override public boolean dispatchTouchEvent(MotionEvent e) {
        if(e.getActionMasked()==MotionEvent.ACTION_DOWN)multiTouch=false;
        if(e.getPointerCount()>1)multiTouch=true;
        return super.dispatchTouchEvent(e);
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        regular=font("HankenGrotesk-Regular.ttf");
        medium=font("HankenGrotesk-Medium.ttf");
        semi=font("HankenGrotesk-SemiBold.ttf");
        bold=font("HankenGrotesk-Bold.ttf");
        tall=font("LeagueGothic-Regular.otf");
        stage=new FrameLayout(this);
        FrameLayout window=new FrameLayout(this) {
            @Override protected void onMeasure(int w,int h) {
                int width=MeasureSpec.getSize(w), height=MeasureSpec.getSize(h);
                setMeasuredDimension(width,height);
                stage.measure(MeasureSpec.makeMeasureSpec(1080,MeasureSpec.EXACTLY),
                              MeasureSpec.makeMeasureSpec(1920,MeasureSpec.EXACTLY));
                float scale=Math.min(width/1080f,height/1920f);
                stage.setPivotX(0); stage.setPivotY(0);
                stage.setScaleX(scale); stage.setScaleY(scale);
                stage.setTranslationX((width-1080*scale)/2f);
                stage.setTranslationY((height-1920*scale)/2f);
            }
        };
        window.setBackgroundColor(BLACK);
        window.addView(stage,1080,1920);
        setContentView(window);
        immersive();
        if (android.os.Build.VERSION.SDK_INT>=33) getOnBackInvokedDispatcher()
            .registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,this::goBack);
    }

    private Typeface font(String name) { return Typeface.createFromAsset(getAssets(),name); }
    private void immersive() {
        getWindow().getDecorView().setSystemUiVisibility(5894);
    }
    @Override public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if(focus) immersive();
    }
    @Override public void onBackPressed() { goBack(); }
    private void goBack() { if(back==null) finish(); else back.run(); }

    static <T extends View> T place(FrameLayout p,T v,int x,int y,int w,int h) {
        FrameLayout.LayoutParams lp=new FrameLayout.LayoutParams(w,h);
        lp.leftMargin=x; lp.topMargin=y; p.addView(v,lp); return v;
    }
    static GradientDrawable shape(int fill,int radius,int edge) {
        GradientDrawable g=new GradientDrawable(); g.setColor(fill); g.setCornerRadius(radius);
        if(edge!=0)g.setStroke(2,edge);
        return g;
    }
    FrameLayout tile(FrameLayout p,int x,int y,int w,int h,int fill,int radius) {
        FrameLayout v=place(p,new FrameLayout(this),x,y,w,h);
        v.setBackground(shape(fill,radius,0)); return v;
    }
    TextView text(FrameLayout p,String s,int x,int y,int w,int h,int px,Typeface face,int ink) {
        TextView v=place(p,new TextView(this),x,y,w,h);
        v.setTypeface(face); v.setIncludeFontPadding(false); v.setGravity(Gravity.CENTER_VERTICAL);
        v.setTextColor(ink); v.setTextSize(TypedValue.COMPLEX_UNIT_PX,px);
        v.setSingleLine(); v.setEllipsize(android.text.TextUtils.TruncateAt.END); v.setText(s);
        return v;
    }
    TextView center(FrameLayout p,String s,int x,int y,int w,int h,int px,Typeface face,int ink) {
        TextView v=text(p,s,x,y,w,h,px,face,ink); v.setGravity(Gravity.CENTER); return v;
    }
    void tap(View view,String label,Runnable action) {
        view.setContentDescription(label);
        view.setFocusable(true);
        view.setForeground(new RippleDrawable(ColorStateList.valueOf(0x33ffffff), null,
                shape(WHITE,24,0)));
        view.setOnClickListener(v->{ if(v.isAttachedToWindow())action.run(); });
    }
    /** The ink that can be read on this colour: a profile may be lime. */
    static int ink(int fill) {
        return .299*Color.red(fill)+.587*Color.green(fill)+.114*Color.blue(fill)>175 && Color.alpha(fill)>200?PAGE:WHITE;
    }
    TextView pill(FrameLayout p,String name,int x,int y,int w,int h,int fill,Runnable click) {
        TextView v=center(p,name,x,y,w,h,17,bold,ink(fill));
        v.setBackground(shape(fill,h/2,fill==accent()?0:0xff777777));
        tap(v,name,click); return v;
    }
    void clock(){clock(stage);}
    /** What is pulled down for the settings of the trainer. */
    void grip(FrameLayout parent){tile(parent,497,10,86,4,0xff747c88,3);}
    void clock(FrameLayout parent) {
        grip(parent);
        TextClock t=place(parent,new TextClock(this),405,20,270,28);
        t.setFormat12Hour("h:mm a"); t.setFormat24Hour("HH:mm"); t.setTextColor(SOFT);
        t.setGravity(Gravity.CENTER); t.setTextSize(TypedValue.COMPLEX_UNIT_PX,16); t.setTypeface(medium);
    }

    /** Home, Browse and Custom: a bar of glass that floats over the end of the page. */
    void dock(int selected,Runnable home,Runnable browse,Runnable custom) {
        FrameLayout bar=place(stage,new FrameLayout(this),240,1800,600,100);
        bar.setBackground(Look.glass(50));
        String[] names={"Home","Browse","Custom"};
        Look.Mark[] marks={Look.Mark.HOME,Look.Mark.BROWSE,Look.Mark.CUSTOM};
        Runnable[] clicks={home,browse,custom};
        for(int i=0;i<3;i++) {
            int ink=selected==i?accent():0xffc7c7cc;
            FrameLayout item=place(bar,new FrameLayout(this),6+196*i,6,196,88);
            if(selected==i)item.setBackground(shape(0x2effffff,44,0));
            Look.tap(this,item,names[i],44,clicks[i]);
            place(item,new Look.Art(this,marks[i],ink),73,12,50,38);
            Look.middle(item,names[i],0,52,196,26,18,Look.semi(this),ink);
        }
    }
}
