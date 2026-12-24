package app.homegym;

import org.json.JSONObject;
import java.util.HashMap;
import java.util.Map;

/** Arms, buttons and batteries, from the board's news. MotorLink feeds it on the motor thread; any thread may read.
 *  The board speaks only when something changes. An arm that never spoke counts as locked:
 *  otherwise the dial would stay shut after every start until both arms had been moved once. */
final class ArmState {
    /** component_type of 8199, the argument of battery() and linked(). */
    static final int LEFT_ARM=3,RIGHT_ARM=4,HANDLES=5,BAR=6;
    private static final int HANDLE_PART=300,BAR_PART=1100;
    private static final int HEIGHT=0,ANGLE=1,ROTATION=2,UNREADABLE=255;

    /** A copy. Positions are the trainer's detents: height 1 to 9 (top), angle 1 to 6, rotation 1 to 6; 0 = not heard yet. */
    static final class Side {
        boolean known,locked,readable;
        double height,angle;
        int rotation;
    }
    static final class Battery {int percent=-1;boolean low;}

    private final int[][] at=new int[2][3];
    private final boolean[][] free=new boolean[2][3];
    private final boolean[] heard=new boolean[2];
    private boolean moving;
    private long handle,bar;
    private final Map<Integer,Boolean> links=new HashMap<>();
    // One entry per accessory: there can be two handles. The key never leaves this object.
    private final Map<Long,Battery> batteries=new HashMap<>();

    synchronized void message(JSONObject event,long now) {
        JSONObject b=event.optJSONObject("body");
        if(b==null)return;
        switch(event.optInt("msgtype")) {
            case 4113: {                                   // the arm itself; the newer arms send only this
                int s=side(b,"location");
                if(s<0)return;
                boolean open=!b.optBoolean("is_rotation_and_telescope_locked",true);
                axis(s,ANGLE,b.optInt("rotation_position"),open);
                break;
            }
            case 4128:                                     // height; 0 = between two detents
                for(int s=0;s<2;s++) {
                    int p=b.optInt(s==0?"left_cart_position":"right_cart_position",-1);
                    if(p>=0)axis(s,HEIGHT,p,p==0);
                }
                break;
            case 4129:
                for(int s=0;s<2;s++) {
                    int p=b.optInt(s==0?"left_position":"right_position",-1);
                    if(p>=0)axis(s,ROTATION,p,p==0 || b.optBoolean(s==0?"left_unlocked":"right_unlocked"));
                }
                break;
            case 4133: {
                int s=side(b,"side");
                if(s>=0)axis(s,ANGLE,b.optInt("position"),b.optBoolean("is_unlocked"));
                break;
            }
            case 8195: {                                   // 1 pressed, 2 held, 3 released. The board has already acted
                int act=b.optInt("button_event"),part=b.optInt("part_num");
                if(act!=1 && act!=2)return;
                if(part==HANDLE_PART)handle=now;
                else if(part==BAR_PART)bar=now;
                break;
            }
            case 8192: {
                int act=b.optInt("event"),part=b.optInt("part_num");
                if(act>=1 && act<=5)links.put(part,act<=2);
                break;
            }
            case 8199: {
                Battery level=new Battery();
                int percent=b.optInt("battery_level_pct",-1),state=b.optInt("battery_state");
                // Real logs carry the state and millivolts; a percentage of 0 there means "not measured".
                if(percent>0 && percent<=100)level.percent=percent;
                level.low=(state==2 || state==3) && !b.optBoolean("is_plugged_in");
                int type=b.optInt("component_type"),part=b.optInt("part_num");
                if(type<LEFT_ARM || type>BAR)type=part==HANDLE_PART?HANDLES:part==BAR_PART?BAR:type;
                batteries.put(((long)type<<32)|(b.optInt("serial_number")&0xffffffffL),level);
                break;
            }
            default:
        }
    }
    private static int side(JSONObject b,String key) {
        int s=b.optInt(key,-1);
        return s==0 || s==1?s:-1;
    }
    private void axis(int side,int axis,int position,boolean open) {
        heard[side]=true;
        if(position>0)at[side][axis]=position;             // 0 while it moves: keep the last detent
        free[side][axis]=open;
    }

    /** is_cart_unlocked of every 4132 reading. */
    synchronized void cart(boolean unlocked){moving=unlocked;}

    /** Why weight must not be turned on from the screen, or "". */
    synchronized String blocked() {
        boolean left=open(0),right=open(1);
        if(left && right)return "Lock both arms";
        if(left)return "Lock the left arm";
        if(right)return "Lock the right arm";
        if(moving)return "Lock the arms";
        if(!readable(0))return "Left arm position cannot be read";
        if(!readable(1))return "Right arm position cannot be read";
        return "";
    }
    private boolean open(int s){return free[s][HEIGHT] || free[s][ANGLE] || free[s][ROTATION];}
    private boolean readable(int s) {
        return at[s][HEIGHT]!=UNREADABLE && at[s][ANGLE]!=UNREADABLE && at[s][ROTATION]!=UNREADABLE;
    }

    Side left(){return copy(0);}
    Side right(){return copy(1);}
    private synchronized Side copy(int s) {
        Side v=new Side();
        v.known=heard[s];v.locked=!open(s);v.readable=readable(s);
        v.height=shown(s,HEIGHT);v.angle=shown(s,ANGLE);v.rotation=shown(s,ROTATION);
        return v;
    }
    private int shown(int s,int axis){return at[s][axis]==UNREADABLE?0:at[s][axis];}

    /** Time of the last press given to message(), 0 = none. Tells who moved the weight. */
    synchronized long lastButtonMs(boolean bar){return bar?this.bar:handle;}

    /** component: LEFT_ARM, RIGHT_ARM, HANDLES (the weaker one) or BAR. */
    synchronized Battery battery(int component) {
        Battery worst=new Battery();
        for(Map.Entry<Long,Battery> e:batteries.entrySet()) {
            if(e.getKey()>>32!=component)continue;
            Battery b=e.getValue();
            worst.low|=b.low;
            if(b.percent>=0 && (worst.percent<0 || b.percent<worst.percent))worst.percent=b.percent;
        }
        return worst;
    }
    /** false only after the board said the handle or bar left. */
    synchronized boolean linked(boolean bar) {
        Boolean v=links.get(bar?BAR_PART:HANDLE_PART);
        return v==null || v;
    }
    /** One line for the lifter, or "". */
    synchronized String notice() {
        String[] names={"Left arm","Right arm","Handle","Bar"};
        for(int i=3;i>=0;i--)if(battery(LEFT_ARM+i).low)return names[i]+" battery low";
        return "";
    }

    /** Last detents, so the arm guide can show something after a restart. The board does not repeat them. */
    synchronized String positions() {
        StringBuilder out=new StringBuilder();
        for(int[] side:at)for(int v:side)out.append(v==UNREADABLE?0:v).append(',');
        return out.toString();
    }
    /** Shown as not known until the board speaks: somebody may have moved the arms meanwhile. */
    synchronized void remember(String saved) {
        String[] parts=saved==null?new String[0]:saved.split(",");
        if(parts.length!=6)return;
        try {
            for(int i=0;i<6;i++) {
                int v=Integer.parseInt(parts[i]);
                if(!heard[i/3] && v>=0 && v<=9)at[i/3][i%3]=v;
            }
        } catch(NumberFormatException damaged){/* the guide starts empty */}
    }
}
