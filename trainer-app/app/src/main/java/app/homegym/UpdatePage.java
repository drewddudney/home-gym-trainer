package app.homegym;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** A new version of this app, over the whole stage: what is known, what is new in it, and the one button that installs it. The words
 *  are in UpdateNews, what happens is in UpdateDesk. */
@SuppressLint({"ViewConstructor","SetTextI18n"})
final class UpdatePage extends FrameLayout {
    private static final int ROW=88;
    private final GymScreen a;
    private final UpdateDesk desk;
    private final LiftControl motor;
    private final UpdateDesk.Page listener=this::show;
    private final ScrollView scroll;
    private final FrameLayout front;
    private String drawn="";
    private TextView text;
    private Bar bar;

    /** motor null = no trainer on this screen. */
    UpdatePage(GymScreen a,LiftControl motor,Runnable close) {
        super(a);
        this.a=a;this.motor=motor;
        desk=UpdateDesk.get(a);
        setBackgroundColor(Look.GROUND);
        LiftSheet.shield(this);
        Rows.head(a,this,"Update","Back",1040,close);
        scroll=GymScreen.place(this,new ScrollView(a),0,184,1080,1736);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(OVER_SCROLL_NEVER);
        front=new FrameLayout(a);
        scroll.addView(front,1080,-2);
    }
    @Override protected void onAttachedToWindow(){super.onAttachedToWindow();desk.open(listener);}
    @Override protected void onDetachedFromWindow(){desk.close();super.onDetachedFromWindow();}
    /** The trainer's helper is at work: the page covers everything until the new version opens. */
    boolean stays(){return desk.handedOver();}

    private void show(UpdateNews n) {
        setKeepScreenOn(n.busy());
        String key=n.step+(n.offer==null?"":n.offer.version)+n.why+n.checkedAt;
        if(!key.equals(drawn)) {                           // or a finger would lose the button under it
            drawn=key;
            front.removeAllViews();
            scroll.scrollTo(0,0);
            build(n);
        }
        Drawer.put(text,n.text(BuildConfig.VERSION_NAME));
        if(bar!=null)bar.set(n.percent);
    }
    private void build(UpdateNews n) {
        Look.words(front,n.title(),Look.SIDE,10,Look.WIDE,56,38,Look.title(a),Look.LABEL);
        text=Look.lines(front,n.text(BuildConfig.VERSION_NAME),Look.SIDE,78,Look.WIDE,6,26,Look.regular(a),Look.SECOND);
        int y=78+Look.tall(text)+28;
        bar=null;
        if(n.step==UpdateNews.Step.FETCHING){bar=GymScreen.place(front,new Bar(a),Look.SIDE,y,Look.WIDE,8);y+=44;}
        String type=n.command();
        if(!type.isEmpty()) {
            FrameLayout box=Rows.group(front,y,0);
            int high=Look.tall(Look.lines(box,type,Rows.INSET,28,Look.WIDE-2*Rows.INSET,4,25,Typeface.MONOSPACE,Look.LABEL))+56;
            box.getLayoutParams().height=high;
            y+=high+32;
        }
        if(n.limitFalls() && (n.step==UpdateNews.Step.READY || n.busy())) {
            TextView warn=Look.lines(front,UpdateNews.LIMIT,Look.SIDE,y,Look.WIDE,3,26,Look.medium(a),Look.WARN);
            y+=Look.tall(warn)+28;
        }
        String name=n.button();
        if(!name.isEmpty()) {
            boolean main=n.step==UpdateNews.Step.READY;
            TextView v=Look.button(a,front,name,Look.SIDE,y,330,76,main?a.accent():Look.FILL,main?()->desk.install(motor):n.busy()?desk::cancel:desk::look);
            v.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,26);
            y+=76+48;
        } else y+=20;
        boolean offer=n.offer!=null,looked=n.checkedAt>0 || n.step==UpdateNews.Step.NONE;
        FrameLayout group=Rows.group(front,y,ROW*(1+(offer?1:0)+(looked?1:0)));
        int i=0;
        Rows.row(a,group,i++,ROW,Rows.INSET,"On this trainer",BuildConfig.VERSION_NAME,"",null);
        if(offer)Rows.row(a,group,i++,ROW,Rows.INSET,"New",n.offer.version,"",null);
        if(looked)Rows.row(a,group,i++,ROW,Rows.INSET,"Last look at GitHub",n.looked(System.currentTimeMillis()),"",null);
        y+=ROW*i+48;
        if(offer && !n.offer.notes.isEmpty()) {
            Look.heading(a,front,"What is new",y,null);
            y+=72;
            for(String note:n.offer.notes) {
                Look.words(front,"•",Look.SIDE+4,y,24,31,26,Look.medium(a),Look.SECOND);
                y+=Look.tall(Look.lines(front,note,Look.SIDE+36,y,Look.WIDE-36,5,26,Look.regular(a),Look.LABEL))+18;
            }
        }
        Look.space(front,y,60);
    }
    /** How much of the file is here. */
    private static final class Bar extends View {
        private final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        private int percent;
        Bar(Context c){super(c);}
        void set(int now){if(now!=percent){percent=now;invalidate();}}
        @Override protected void onDraw(Canvas c) {
            float h=getHeight(),w=getWidth();
            p.setColor(Look.RAISED);c.drawRoundRect(0,0,w,h,h/2,h/2,p);
            if(percent>0){p.setColor(Look.LABEL);c.drawRoundRect(0,0,Math.max(h,w*percent/100),h,h/2,h/2,p);}
        }
    }
}
