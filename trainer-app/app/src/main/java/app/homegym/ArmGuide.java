package app.homegym;

import android.graphics.Canvas;
import android.view.View;
import android.widget.FrameLayout;
import org.json.JSONArray;
import org.json.JSONObject;

/** Where both arms belong for the next set, and where they stand now as far as the trainer has told us.
 *  Column rotation and arm angle have the detents 2 to 6, the height 1 (bottom) to 9. */
final class ArmGuide extends FrameLayout {
    private static final int OK=0xff7be0a0;
    // Dots of the left arm in design coordinates; the right arm is the mirror image.
    private static final int[] TURN_X={41,42,62,96,136},TURN_Y={421,460,494,515,517},
            ANGLE_X={68,98,107,98,68},ANGLE_Y={796,768,727,685,658};
    private static final float HEIGHT_X=88,HEIGHT_Y=1271,HEIGHT_STEP=42.5f;

    /** What the catalogue asks for. 0 = nothing asked, or not known. Rotation may be a range. */
    static final class Target {
        int turnFrom,turnTo,angle,height;
        boolean any(){return turnFrom>0 || angle>0 || height>0;}
        /** inches 0 = the lifter's height is not known; the few movements that depend on it then stay unmarked. */
        static Target of(JSONObject movement,double inches) {
            Target t=new Target();
            JSONObject m=movement==null?null:movement.optJSONObject("onMachineInfo");
            if(m==null)return t;
            t.angle=place(m,"armAnglePosition","armAngleFormulaSlope","armAngleFormulaOffset",inches,2,6);
            t.height=place(m,"cartHeightPosition","cartHeightFormulaSlope","cartHeightFormulaOffset",inches,1,9);
            JSONArray turn=m.optJSONArray("armRotationPositions");
            if(turn!=null && turn.length()>0) {
                int from=turn.optInt(0),to=turn.optInt(turn.length()-1);
                if(from>=2 && to<=6 && from<=to){t.turnFrom=from;t.turnTo=to;}
            }
            return t;
        }
        private static int place(JSONObject m,String key,String slope,String offset,double inches,int low,int high) {
            int v=m.optInt(key);
            if(v>0)return v<low || v>high?0:v;
            if(v!=-1 || inches<=0)return 0;
            return (int)Math.max(low,Math.min(high,Math.round(m.optDouble(slope,0)*inches+m.optDouble(offset,0))));
        }
    }

    private final Panel panel;
    private Target target=new Target();
    private JSONObject source;
    private double inches;
    private ArmState.Side left,right;
    private int accent;

    ArmGuide(GymScreen a,FrameLayout parent) {
        super(a);
        GymScreen.place(parent,this,0,304,1080,1006);
        panel=new Panel(a,this);
        setVisibility(INVISIBLE);
    }

    /** movement null hides the guide. */
    void show(JSONObject movement,LiftView v,int accent,double inches) {
        if(movement!=source || this.inches!=inches){source=movement;this.inches=inches;target=Target.of(movement,inches);}
        boolean on=movement!=null && target.any();
        int want=on?VISIBLE:INVISIBLE;
        if(getVisibility()!=want)setVisibility(want);
        if(!on)return;
        this.accent=accent;
        panel.key(key(key(LiftHud.mix(LiftHud.mix(target.turnFrom*1000+target.turnTo*100+target.angle*10+target.height,accent),1),left),right));
    }
    /** Copies from ArmState; null as long as nobody listens to the trainer. */
    void arms(ArmState.Side left,ArmState.Side right){this.left=left;this.right=right;}

    private static long key(long k,ArmState.Side s) {
        return s==null?LiftHud.mix(k,0):LiftHud.mix(LiftHud.mix(k,(s.known?1:0)|(s.locked?2:0)|(s.readable?4:0)),
                Math.round(s.height*10)*10000+Math.round(s.angle*10)*100+s.rotation);
    }

    private final class Panel extends LiftHud.Part {
        Panel(GymScreen a,FrameLayout parent){super(a,parent,0,0,1080,1006);}
        @Override void paint(Canvas c) {
            c.translate(0,-304);
            for(int i=0;i<2;i++) {
                boolean mirror=i==1;
                fill(0xa6141416);
                c.drawRoundRect(mirror?920:16,304,mirror?1064:160,1310,40,40,p);
                String[] words={"Rotation","Angle","Height"};
                int[] y={353,606,879};
                for(int k=0;k<3;k++)
                    cap(c,words[k],mirror?992:88,y[k],21,LiftHud.SOFT,130);
                ArmState.Side s=mirror?right:left;
                boolean live=s!=null && s.known && s.readable;
                for(int d=0;d<5;d++)dot(c,x(TURN_X[d],mirror),TURN_Y[d],d+2>=target.turnFrom && d+2<=target.turnTo,live && s.rotation==d+2);
                for(int d=0;d<5;d++)dot(c,x(ANGLE_X[d],mirror),ANGLE_Y[d],d+2==target.angle,live && Math.round(s.angle)==d+2);
                for(int d=0;d<9;d++)dot(c,x(HEIGHT_X,mirror),HEIGHT_Y-HEIGHT_STEP*d,d+1==target.height,live && Math.round(s.height)==d+1);
                if(s!=null && s.known && !s.locked)cap(c,"Unlocked",mirror?992:88,1294,20,LiftHud.WARN,130);
            }
        }
        private float x(float left,boolean mirror){return mirror?1080-left:left;}
        /** Asked: the lifter's colour, green once the arm is there. Where the arm stands otherwise: a white ring. */
        private void dot(Canvas c,float x,float y,boolean asked,boolean here) {
            fill(asked?here?OK:accent:0x66ffffff);
            c.drawCircle(x,y,asked?8:6,p);
            if(here){stroke(asked?OK:LiftHud.WHITE,2.5f);c.drawCircle(x,y,14,p);}
        }
    }
}
