package app.homegym;

import android.annotation.SuppressLint;
import android.view.Gravity;
import android.widget.FrameLayout;

/** Restart and power off, in the drawer, in the place of the tiles. Both ask first. */
final class PowerPage {
    interface Pick {void power(boolean off);}
    static final String RESTART="Let go of the handles and stand clear: the trainer may pull the cables in hard. The weight stays off, and an open workout is paused and kept. "
            +"It takes a few minutes, then Home Gym opens again by itself.",
            OFF="The weight stays off. An open workout is paused and kept. The trainer stays off until somebody switches it on again at the trainer itself.";
    private PowerPage(){}
    /** p: the page of the drawer. */
    static void fill(GymScreen a,FrameLayout p,Pick pick) {
        for(int i=0;i<2;i++) {
            boolean off=i==1;
            String name=off?"Power off":"Restart";
            Look.button(a,p,name,510*i,96,490,108,Look.FILL,()->pick.power(off)).setTextColor(off?Rows.BAD:Look.LABEL);
        }
        Look.lines(p,"An open workout is paused and kept. For a restart, stand clear of the handles: the cables may pull in hard. It takes a few minutes, then Home Gym opens again. "
                +"After Power off, somebody must switch the trainer on by hand.",
                4,232,980,4,24,Look.regular(a),Look.SECOND);
    }
    /** Over everything until the trainer goes dark. It covers the workout, and the drawer does not close, so nothing can be started any more. */
    @SuppressLint({"ViewConstructor","SetTextI18n"})
    static final class Wait extends FrameLayout {
        Wait(GymScreen a,boolean off) {
            super(a);
            setBackgroundColor(Look.GROUND);
            setKeepScreenOn(true);
            LiftSheet.shield(this);
            Look.middle(this,off?"Powering off…":"Restarting…",0,790,1080,80,60,Look.heavy(a),Look.LABEL);
            Look.lines(this,off?"The screen goes dark in a moment.":"Stand clear of the handles: the cables may pull in hard. In a few minutes Home Gym is here again. Leave the trainer plugged in.",
                    170,892,740,4,28,Look.medium(a),Look.SECOND).setGravity(Gravity.CENTER_HORIZONTAL);
        }
    }
}
