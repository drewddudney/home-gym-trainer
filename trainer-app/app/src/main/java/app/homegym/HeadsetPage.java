package app.homegym;

import android.annotation.SuppressLint;
import android.widget.FrameLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Our own page for headphones and speakers, over the whole stage like WifiPage: where the sound comes from now, the paired
 *  ones, and what is in reach. Everything it starts ends when it closes, see HeadsetJoin. */
@SuppressLint({"ViewConstructor","SetTextI18n"})
final class HeadsetPage extends FrameLayout {
    private static final int ROW=96;
    private final GymScreen a;
    private final HeadsetDesk desk;
    private final HeadsetDesk.Listener listener=this::show;
    private final FrameLayout front,list;
    private FrameLayout question;
    private String drawn="",listed="";
    private final Runnable late=()->{if(drawn.isEmpty())say("Bluetooth does not answer","Wait a moment. If it stays like this, restart the trainer.",Look.WARN);};

    HeadsetPage(GymScreen a,Runnable close) {
        super(a);
        this.a=a;
        desk=HeadsetDesk.get(a);
        setBackgroundColor(Look.GROUND);
        LiftSheet.shield(this);
        Rows.head(a,this,"Headphones","Back",1040,close);
        front=GymScreen.place(this,new FrameLayout(a),0,184,1080,300);
        ScrollView scroll=GymScreen.place(this,new ScrollView(a),0,496,1080,1424);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(OVER_SCROLL_NEVER);
        list=new FrameLayout(a);
        scroll.addView(list,1080,-2);
    }
    @Override protected void onAttachedToWindow(){super.onAttachedToWindow();desk.watch(listener);postDelayed(late,6000);}
    @Override protected void onDetachedFromWindow(){removeCallbacks(late);desk.leave(listener);super.onDetachedFromWindow();}

    private void show(HeadsetDesk.Look l) {
        HeadsetList.Row on=!l.rows.isEmpty() && l.rows.get(0).linked()?l.rows.get(0):null;
        String key=l.radio+" "+l.step+" "+l.target+" "+l.news+" "+l.heard+" "+(on==null?"":on.toString());
        if(!key.equals(drawn)) {                           // only when it changes, or a finger would lose the button under it
            drawn=key;
            front.removeAllViews();
            front(l,on);
        }
        list(l);
    }
    private void front(HeadsetDesk.Look l,HeadsetList.Row on) {
        String who="“"+l.target+"”…";
        if(l.radio==HeadsetPort.Radio.NONE){say("No Bluetooth","This tablet has none, or it does not answer. A restart of the trainer may help.",Look.LABEL);return;}
        if(l.radio==HeadsetPort.Radio.CHANGING){say("Turning Bluetooth on…","This can take a few seconds.",Look.LABEL);return;}
        if(l.radio==HeadsetPort.Radio.OFF) {
            say("Bluetooth is off",l.news.isEmpty()?"Headphones cannot connect, and the watches cannot link.":l.news,Look.LABEL);
            button("Turn on",true,desk::turnOn);
            return;
        }
        switch(l.step) {
            case SEARCHING:say("Looking for headphones…","Put them in pairing mode and hold them near the trainer. This takes 8 seconds.",Look.LABEL);break;
            case PAIRING:say("Pairing with "+who,"Stay on this page. If Android asks whether to pair, tap Pair.",Look.LABEL);break;
            case CONNECTING:say("Connecting to "+who,"Stay on this page. It can take 20 seconds.",Look.LABEL);break;
            case LEAVING:say("Disconnecting "+who,"",Look.LABEL);return;
            default:now(l,on);return;
        }
        button("Stop",false,desk::stop);
    }
    private void say(String title,String text,int ink) {
        Look.fit(Look.words(front,title,Look.SIDE,10,Look.WIDE,56,38,Look.title(a),ink),Look.WIDE,38,.7f);
        Look.lines(front,text,Look.SIDE,78,Look.WIDE,3,26,Look.regular(a),Look.SECOND);
    }
    private void button(String name,boolean main,Runnable r) {
        Look.button(a,front,name,Look.SIDE,172,240,76,main?a.accent():Look.FILL,r).setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,26);
    }
    private void now(HeadsetDesk.Look l,HeadsetList.Row on) {
        FrameLayout disc=Look.box(front,Look.SIDE,8,96,96,on!=null && l.heard?Look.LABEL:Look.FILL,48);
        GymScreen.place(disc,new DrawerIcon(a,on==null?DrawerIcon.Kind.VOLUME:icon(on),46,on!=null && l.heard?Look.GROUND:Look.LABEL),0,0,96,96);
        int w=on==null?880:660;
        Look.fit(Look.words(front,on==null?"Trainer’s speaker":on.name(),160,12,w,50,38,Look.title(a),Look.LABEL),w,38,.7f);
        Look.words(front,on==null?"No headphones are connected":l.heard?"Connected, the sound comes from here":"Connected, but the sound still comes from the trainer",
                160,64,w,36,25,Look.medium(a),on!=null && !l.heard?Look.WARN:Look.SECOND);
        if(on!=null)Look.button(a,front,"Disconnect",850,24,190,64,Look.FILL,()->desk.disconnect(on.device.address));
        if(!l.news.isEmpty())Look.lines(front,l.news,Look.SIDE,142,Look.WIDE,4,25,Look.medium(a),l.good?Look.LABEL:Look.WARN);
    }
    private static DrawerIcon.Kind icon(HeadsetList.Row r) {
        return r.device.kind==HeadsetList.Kind.HEADPHONES?DrawerIcon.Kind.HEADPHONES:DrawerIcon.Kind.VOLUME;
    }

    private void list(HeadsetDesk.Look l) {
        boolean still=l.step==HeadsetJoin.Step.IDLE,idle=still || l.step==HeadsetJoin.Step.SEARCHING,on=l.radio==HeadsetPort.Radio.ON;
        String key=on+" "+still+" "+idle+" "+l.workout+l.rows;
        if(key.equals(listed))return;
        listed=key;
        list.removeAllViews();
        if(!on)return;
        Look.heading(a,list,"Paired and in reach",2,null);
        if(!l.workout) {
            TextView find=Look.button(a,list,"Search",880,0,160,56,Look.FILL,still?desk::find:()->{});
            find.setAlpha(still?1:.35f);
            find.setClickable(still);
        }
        int y=80;
        if(l.rows.isEmpty()) {
            Look.words(list,"Nothing here yet",Look.SIDE,y,Look.WIDE,72,25,Look.regular(a),Look.SECOND);
            y+=88;
        } else {
            FrameLayout group=Rows.group(list,y,ROW*l.rows.size());
            int i=0;
            for(HeadsetList.Row r:l.rows) {
                FrameLayout t=Rows.row(a,group,i++,ROW,112,r.name(),r.words().replace("  ·  "," · "),r.name(),idle?()->pick(r):null);
                t.setAlpha(idle?1:.35f);
                GymScreen.place(t,new DrawerIcon(a,icon(r),42,Look.LABEL),32,0,56,ROW);
            }
            y+=ROW*l.rows.size()+20;
        }
        y=Rows.foot(a,list,l.workout?"New headphones can be added when no workout is open. Paired ones connect any time."
                :"For new headphones: put them in pairing mode, then tap Search. Phones and watches are not shown; a Home Gym watch links by itself.",y,4);
        Look.space(list,y,60);
    }
    private void pick(HeadsetList.Row r) {
        String who=r.device.address;
        if(!r.paired()){desk.connect(who);return;}
        answered();
        question=Look.ask(a,this,r.name(),"",new String[]{r.linked()?"Disconnect":"Connect","Forget"},i->{
            if(i==1)desk.forget(who);
            else if(r.linked())desk.disconnect(who);
            else desk.connect(who);
        },this::answered);
    }
    private void answered(){if(question!=null)removeView(question);question=null;}
}
