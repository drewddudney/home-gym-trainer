package app.homegym;

import android.annotation.SuppressLint;
import android.view.MotionEvent;
import android.widget.FrameLayout;
import android.widget.TextView;

/** Brightness, sleep and screen cleaning, in the drawer, in the place of the tiles. */
final class DisplayPage {
    private final ScreenSettings screen;
    private final GymScreen a;
    private final Bar bar;
    private final TextView[] minutes=new TextView[ScreenSettings.MINUTES.length];
    private final TextView words;
    private String shown="";

    /** p: the page of the drawer. */
    DisplayPage(GymScreen a,FrameLayout p,ScreenSettings screen,Runnable clean) {
        this.a=a;this.screen=screen;
        Look.button(a,p,"Clean the screen",730,0,270,64,Look.FILL,clean);
        bar=GymScreen.place(p,new Bar(),0,88,Look.WIDE,100);
        Look.words(p,"Sleep after",4,212,240,68,25,Look.medium(a),Look.LABEL);
        FrameLayout row=Look.box(p,260,212,740,68,Look.FILL,34);
        for(int i=0;i<minutes.length;i++) {
            int m=ScreenSettings.MINUTES[i];
            minutes[i]=Look.middle(row,m==60?"1 h":m+" min",5+146*i,5,146,58,24,Look.medium(a),Look.SECOND);
            Look.tap(a,minutes[i],m==60?"Sleep after 1 hour":"Sleep after "+m+" minutes",29,()->{screen.minutes(m);show();});
        }
        words=Look.lines(p,"",4,300,880,3,22,Look.regular(a),Look.SECOND);
        show();
    }
    /** Twice a second: another app or Android may have changed it. */
    void show() {
        bar.set(screen.brightness());
        int now=screen.minutes();
        boolean may=screen.allowed();
        String key=now+" "+may;
        if(key.equals(shown))return;
        shown=key;
        for(int i=0;i<minutes.length;i++) {
            boolean on=ScreenSettings.MINUTES[i]==now;
            minutes[i].setBackground(on?Look.shape(Look.THUMB,29):null);
            minutes[i].setTypeface(on?Look.semi(a):Look.medium(a));
            minutes[i].setTextColor(on?Look.LABEL:Look.SECOND);
            minutes[i].setAlpha(may || on?1:.4f);
            minutes[i].setSelected(on);
            minutes[i].setEnabled(may);
        }
        words.setText(ScreenSettings.words(now,may));
    }
    /** Follows the finger, and so does the screen. */
    private final class Bar extends Rows.Level {
        Bar(){super(a,"Brightness",DrawerIcon.Kind.DISPLAY);}
        @Override void moved(int percent,boolean changed,boolean last){if(changed)screen.brightness(percent);}
    }

    /** Black, and deaf to every touch but a long one on the button, so that the screen can be wiped. */
    @SuppressLint({"ViewConstructor","SetTextI18n"})
    static final class Cleaning extends FrameLayout {
        static final int HOLD_MS=2000;
        private final Runnable done;
        private final TextView button;
        private final Runnable enough=new Runnable(){@Override public void run(){done.run();}};
        Cleaning(GymScreen a,Runnable done) {
            super(a);
            this.done=done;
            setBackgroundColor(GymScreen.BLACK);
            LiftSheet.shield(this);
            Look.middle(this,"Screen cleaning",0,740,1080,80,60,Look.heavy(a),Look.LABEL);
            Look.middle(this,"Wipe the screen now. Touches do nothing.",0,836,1080,50,28,Look.medium(a),Look.SECOND);
            button=Look.middle(this,"Press and hold to finish",290,980,500,120,28,Look.semi(a),Look.LABEL);
            button.setBackground(Look.shape(Look.FILL,60));
            button.setContentDescription("Press and hold to finish");
            hold();
        }
        @SuppressLint("ClickableViewAccessibility")           // a tap must do nothing here
        private void hold() {
            button.setOnTouchListener((v,e)->{
                int what=e.getActionMasked();
                if(what==MotionEvent.ACTION_DOWN){button.setText("Keep holding…");postDelayed(enough,HOLD_MS);}
                boolean off=e.getX()<0 || e.getY()<0 || e.getX()>v.getWidth() || e.getY()>v.getHeight();
                if(what==MotionEvent.ACTION_UP || what==MotionEvent.ACTION_CANCEL || off){button.setText("Press and hold to finish");removeCallbacks(enough);}
                return true;
            });
        }
        @Override protected void onDetachedFromWindow(){removeCallbacks(enough);super.onDetachedFromWindow();}
    }
}
