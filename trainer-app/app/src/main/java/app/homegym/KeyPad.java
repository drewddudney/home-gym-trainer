package app.homegym;

import android.annotation.SuppressLint;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;

/** Our own keyboard, 1000 × 688 on the stage, with every sign a Wi-Fi password can have. Android's would take the window focus
 *  (and with it the weight), bring the system's bars back and look like another app. */
@SuppressLint("ViewConstructor")
final class KeyPad extends FrameLayout {
    interface Press {void key(char c);void erase();void clear();}
    static final int W=1000,H=688;
    static final String[] LETTERS={"1234567890","qwertyuiop","asdfghjkl","zxcvbnm","-._"},
            SIGNS={"1234567890","!@#$%^&*()","-_=+[]{}\\|",";:'\",./?","<>`~"};
    private static final int STEP=100,KEY=90,TALL=124,ROW=141,KEYS=0xff3c3c3f,SIDE=Look.RAISED;
    private final GymScreen a;
    private final Press press;
    private boolean signs,shift,lock;

    KeyPad(GymScreen a,Press press){super(a);this.a=a;this.press=press;build();}
    /** The next letter is a capital one. */
    KeyPad capital(){if(!signs && !shift && !lock){shift=true;build();}return this;}
    private void build() {
        removeAllViews();
        String[] rows=signs?SIGNS:LETTERS;
        for(int r=0;r<4;r++) {
            int x=r==2?(W-rows[2].length()*STEP)/2:r==3?signs?0:150:0;
            for(char c:rows[r].toCharArray()){put(c,x,r);x+=STEP;}
        }
        if(!signs) {
            wide(lock?"Caps":"Shift",0,3,142,shift||lock?Look.LABEL:SIDE,()->{
                if(lock)lock=false;else if(shift){shift=false;lock=true;}else shift=true;
                build();
            });
        }
        TextView erase=wide("Delete",signs?800:850,3,signs?192:142,SIDE,press::erase);
        erase.setOnLongClickListener(v->{press.clear();return true;});
        wide(signs?"abc":"#+=",0,4,142,SIDE,()->{signs=!signs;shift=lock=false;build();});
        int x=150;
        for(int i=0;i<rows[4].length()-2;i++,x+=STEP)put(rows[4].charAt(i),x,4);
        for(int i=0;i<2;i++)put(rows[4].charAt(rows[4].length()-2+i),800+i*STEP,4);
        wide("space",x,4,792-x,KEYS,()->press.key(' '));
    }
    private void put(char c,int x,int row) {
        char now=shift||lock?Character.toUpperCase(c):c;
        TextView k=key(String.valueOf(now),x,row,KEY,KEYS,()->{
            press.key(now);
            if(shift){shift=false;build();}
        });
        k.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,42);
    }
    private TextView wide(String name,int x,int row,int w,int fill,Runnable r){return key(name,x,row,w,fill,r);}
    private TextView key(String name,int x,int row,int w,int fill,Runnable r) {
        TextView v=Look.middle(this,name,x,row*ROW,w,TALL,27,Look.medium(a),GymScreen.ink(fill));
        v.setBackground(Look.shape(fill,24));
        Look.tap(a,v,name,24,r);
        return v;
    }
}
