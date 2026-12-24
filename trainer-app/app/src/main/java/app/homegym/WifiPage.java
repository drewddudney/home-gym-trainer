package app.homegym;

import android.Manifest;
import android.annotation.SuppressLint;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.List;

/** Our own Wi-Fi page, over the whole stage: the network in use, the networks nearby, and joining one with a password.
 *  Nothing leaves the network in use without a tap that says so, see WifiJoin for the way back. */
@SuppressLint({"ViewConstructor","SetTextI18n"})
final class WifiPage extends FrameLayout {
    private static final int LATE_MS=12000,ROW=96;
    private final GymScreen a;
    private final WifiDesk desk;
    private final WifiDesk.Listener listener=this::show;
    private final FrameLayout front,networks;
    private final ScrollView scroll;
    private final OnOff power;
    private Ask ask;                                       // the network somebody has tapped
    private FrameLayout question;                          // "Turn Wi-Fi off?"
    private String drawn="",listed="";
    private WifiDesk.Look look;
    private TextView count;                                // the line that counts down, changed without touching the buttons
    private long opened;
    private final Runnable late=new Runnable(){@Override public void run() {
        if(SystemClock.elapsedRealtime()-(look==null?opened:look.at)>LATE_MS)
            front("late",f->say(f,"Android’s Wi-Fi does not answer","Wait a moment. If it stays like this, switch the trainer off and on at the wall.",Look.WARN));
        postDelayed(this,2000);
    }};

    WifiPage(GymScreen a,Runnable close) {
        super(a);
        this.a=a;
        desk=WifiDesk.get(a);
        setBackgroundColor(Look.GROUND);
        LiftSheet.shield(this);
        Rows.head(a,this,"Wi-Fi","Back",880,close);
        power=GymScreen.place(this,new OnOff(),924,72,116,68);
        Look.tap(a,power,"Wi-Fi",34,()->{
            if(look==null || desk.busy())return;
            if(!look.now.on){desk.turn(true);return;}
            question=Look.ask(a,this,"Turn Wi-Fi off?","Nothing new arrives on the trainer and nothing is sent until somebody turns Wi-Fi on here. "
                    +"Music from the phone stops. Workouts go on and are saved on the trainer.",new String[]{"Turn off"},i->desk.turn(false),this::answered);
        });
        front=GymScreen.place(this,new FrameLayout(a),0,184,1080,300);
        scroll=GymScreen.place(this,new ScrollView(a),0,496,1080,1424);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(OVER_SCROLL_NEVER);
        networks=new FrameLayout(a);
        scroll.addView(networks,1080,-2);
    }
    private void answered(){if(question!=null)removeView(question);question=null;}
    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        desk.watch(listener);
        opened=SystemClock.elapsedRealtime();
        late.run();
    }
    @Override protected void onDetachedFromWindow() {
        removeCallbacks(late);
        desk.leave(listener);
        if(ask!=null)ask.wipe();
        super.onDetachedFromWindow();
    }

    // ---------------------------------------------------------------- the network in use

    private interface Fill {void in(FrameLayout f);}
    /** Only when it changes, or a finger would lose the button under it. */
    private void front(String key,Fill fill) {
        if(key.equals(drawn))return;
        drawn=key;
        front.removeAllViews();
        fill.in(front);
    }
    private void say(FrameLayout f,String title,String text,int ink) {
        Look.fit(Look.words(f,title,Look.SIDE,10,Look.WIDE,56,38,Look.title(a),ink),Look.WIDE,38,.7f);
        count=Look.lines(f,text,Look.SIDE,78,Look.WIDE,3,26,Look.regular(a),Look.SECOND);
    }
    private void button(FrameLayout f,String name,int x,int y,int w,boolean main,Runnable r) {
        TextView v=Look.button(a,f,name,x,y,w,76,main?a.accent():Look.FILL,r);
        v.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,26);
    }
    private void show(WifiDesk.Look l) {
        look=l;
        power.set(l.now.on);
        WifiPort.Now n=l.now;
        String back=l.old.isEmpty()?"":"“"+l.old+"”";
        switch(l.step) {
            case JOINING: case CHECKING:
                front("try"+l.step+l.target,f->{
                    say(f,l.step==WifiJoin.Step.JOINING?"Connecting to “"+l.target+"”…":"Connected. Looking for your home server…","",Look.LABEL);
                    button(f,back.isEmpty()?"Stop":"Go back now",Look.SIDE,172,330,false,desk::back);
                });
                count.setText(back.isEmpty()?"This can take half a minute.":"If it does not work, the trainer goes back to "+back+" by itself in "+l.left+" s.");
                break;
            case ASKING:
                front("ask"+l.target,f->{
                    say(f,"“"+l.target+"” does not reach your home","",Look.LABEL);
                    button(f,"Go back now",Look.SIDE,172,330,true,desk::back);
                    button(f,"Stay here",390,172,330,false,desk::stay);
                });
                count.setText("It has no internet, and your home server does not answer there. Going back to "+back+" in "+l.left+" s.");
                break;
            case RETURNING:
                front("return"+l.old,f->say(f,"Going back to "+back+"…","This can take half a minute.",Look.LABEL));
                break;
            default:
                if(l.turning)front("turning",f->say(f,"Turning Wi-Fi on…","This can take a few seconds.",Look.LABEL));
                else if(!n.on)front("off"+l.news,f->{
                    say(f,"Wi-Fi is off",l.news.isEmpty()?"Nothing new arrives and nothing is sent. Workouts are saved on the trainer.":l.news,Look.LABEL);
                    button(f,"Turn on",Look.SIDE,172,330,true,()->desk.turn(true));
                });
                else front("now"+n.name+n.address+WifiList.bars(n.level)+l.internet+l.server+l.news,f->now(f,l));
        }
        boolean idle=l.step==WifiJoin.Step.IDLE;
        networks.setAlpha(idle?1:.35f);
        list(l,idle);
        if(ask!=null)ask.follow(idle,l);
    }
    private void now(FrameLayout f,WifiDesk.Look l) {
        WifiPort.Now n=l.now;
        if(!n.joined())say(f,"Not connected","The trainer looks for a network it knows. Or choose one below.",Look.LABEL);
        else {
            GymScreen.place(Look.box(f,Look.SIDE,8,96,96,Look.LABEL,48),new Signal(WifiList.bars(n.level),false,Look.LABEL),20,16,56,56);
            Look.fit(Look.words(f,n.name,160,8,880,46,38,Look.title(a),Look.LABEL),880,38,.7f);
            boolean fine=Boolean.TRUE.equals(l.server);
            Look.words(f,WifiList.state(l.internet,l.server),160,56,880,34,25,Look.medium(a),l.server==null?Look.SECOND:fine?Look.LABEL:Look.WARN);
            Look.words(f,Look.dots(WifiList.details(n).replace("  ·  "," · "),l.server==null?"":l.internet?"Internet works":"No internet"+(fine?", not needed for workouts":"")),
                    160,92,880,32,23,Look.regular(a),Look.SECOND);
        }
        if(!l.news.isEmpty())Look.lines(f,l.news,Look.SIDE,156,Look.WIDE,3,25,Look.medium(a),l.good?Look.LABEL:Look.WARN);
    }

    // ---------------------------------------------------------------- the networks nearby

    private void list(WifiDesk.Look l,boolean idle) {
        String key=l.now.on+l.blind+idle+l.rows;
        if(key.equals(listed))return;
        listed=key;
        networks.removeAllViews();
        if(!l.now.on)return;
        Look.heading(a,networks,"Networks nearby",2,null);
        TextView again=Look.button(a,networks,"Refresh",880,0,160,56,Look.FILL,()->{});
        again.setOnClickListener(v->{again.setText("Looking…");desk.scan();again.postDelayed(()->again.setText("Refresh"),3000);});
        int y=80;
        if(!l.blind.isEmpty()) {
            boolean permission=l.blind.equals("permission");
            y+=Look.tall(Look.lines(networks,permission?"Android shows the networks nearby only to apps that may know the location. This app uses it for nothing else."
                    :"Location is switched off on this trainer, and without it Android shows no networks nearby. A network can still be joined by its name.",Look.SIDE,y,Look.WIDE,4,25,Look.regular(a),Look.SECOND))+24;
            if(permission){button(networks,"Allow",Look.SIDE,y,240,true,()->a.requestPermissions(new String[]{Manifest.permission.ACCESS_COARSE_LOCATION},1));y+=108;}
        } else if(l.rows.isEmpty()) {
            Look.words(networks,"Looking for networks…",Look.SIDE,y,Look.WIDE,72,25,Look.regular(a),Look.SECOND);
            y+=88;
        }
        FrameLayout group=Rows.group(networks,y,ROW*(l.rows.size()+1));
        int i=0;
        for(WifiList.Row r:l.rows) {
            boolean can=idle && r.lock!=WifiPort.OTHER;
            FrameLayout t=Rows.row(a,group,i++,ROW,112,r.name,r.words(),r.name,can?()->open(new Ask(r)):null);
            if(r.bars>=0)GymScreen.place(t,new Signal(r.bars,r.lock!=WifiPort.OPEN,Look.FILL),32,20,56,56);
            if(r.lock==WifiPort.OTHER)t.setAlpha(.5f);
        }
        FrameLayout t=Rows.row(a,group,i,ROW,112,"Another network","Type its name, for one that is hidden","Another network",idle?()->open(new Ask(null)):null);
        GymScreen.place(t,new Look.Art(a,Look.Mark.ADD,Look.LABEL,1.2f),32,0,56,ROW);
        Look.space(networks,y+ROW*(l.rows.size()+1),60);
    }
    private void open(Ask next){ask=next;addView(next,1080,1920);}
    private void shut(){if(ask==null)return;ask.wipe();removeView(ask);ask=null;}

    // ---------------------------------------------------------------- joining one

    /** What happens, the password, and our own keyboard. row null: the name is typed too. */
    private final class Ask extends FrameLayout {
        private final WifiList.Row row;
        private final StringBuilder name=new StringBuilder(),password=new StringBuilder();
        private final boolean other;
        private boolean typing,naming,plain,sent;
        private String problem="";                         // how the last try went
        private TextView nameField,field,hint,show,join;
        Ask(WifiList.Row row) {
            super(a);
            this.row=row;
            other=row==null;
            typing=other || row.saved<0 && row.lock==WifiPort.WPA;
            naming=other;
            if(!other)name.append(row.name);
            setBackgroundColor(Look.GROUND);
            LiftSheet.shield(this);
            build();
        }
        private void build() {
            removeAllViews();
            Rows.head(a,this,other?"Another network":row.name,"Back",1040,WifiPage.this::shut);
            String old=look!=null && look.now.joined()?look.now.name:"";
            Look.lines(this,!problem.isEmpty()?problem:!other && row.away?"This network was added here and is not in reach now."+(old.isEmpty()?" It can be forgotten once the trainer is on another network.":""):old.isEmpty()?"":"The trainer leaves “"+old+"” for it. If the new network does not work within half a minute, "
                    +"the trainer goes back to “"+old+"” by itself.",Look.SIDE,186,Look.WIDE,4,26,Look.regular(a),problem.isEmpty()?Look.SECOND:Look.WARN);
            int y=typing?other?320:400:340;
            if(!typing) {
                if(!row.away)button(this,"Connect",Look.SIDE,y,330,true,this::send);
                if(!row.away && row.saved>=0 && row.lock==WifiPort.WPA)button(this,"New password",390,y,330,false,()->{typing=true;build();});
                if(row.ours && !old.isEmpty())button(this,"Forget",row.away?Look.SIDE:row.lock==WifiPort.WPA?740:390,y,300,false,()->{desk.forget(row.saved,row.name);WifiPage.this.shut();});
                return;
            }
            if(other){nameField=entry("Name",y,true);y+=128;}
            field=entry("Password",y,false);
            show=Look.middle(this,"",880,y+20,140,68,24,Look.semi(a),Look.LABEL);
            Look.tap(a,show,"Show password",34,()->{plain=!plain;fresh();});
            hint=Look.words(this,"",Look.SIDE+Rows.INSET,y+128,600,76,25,Look.regular(a),Look.SECOND);
            join=Look.button(a,this,"Connect",780,y+132,260,76,Look.RAISED,this::send);
            join.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,26);
            KeyPad keys=new KeyPad(a,new KeyPad.Press() {
                @Override public void key(char c){StringBuilder b=naming?name:password;if(b.length()<(naming?32:64))b.append(c);fresh();}
                @Override public void erase(){StringBuilder b=naming?name:password;if(b.length()>0)b.setLength(b.length()-1);fresh();}
                @Override public void clear(){(naming?name:password).setLength(0);fresh();}
            });
            GymScreen.place(this,keys,44,960,KeyPad.W,KeyPad.H);
            fresh();
        }
        private TextView entry(String what,int y,boolean forName) {
            FrameLayout f=Look.box(this,Look.SIDE,y,Look.WIDE,108,Look.FILL,32);
            f.setTag(what);
            TextView v=Look.words(f,"",Rows.INSET,0,forName?936:790,108,32,Look.medium(a),Look.LABEL);
            v.setEllipsize(TextUtils.TruncateAt.START);         // the end is what is being typed
            if(other)Look.tap(a,f,what,32,()->{naming=forName;fresh();});
            return v;
        }
        private void fresh() {
            fill(nameField,"Name of the network",name.toString(),naming);
            StringBuilder dots=new StringBuilder();
            for(int i=0;i<password.length();i++)dots.append(plain?password.charAt(i):'•');
            fill(field,"Password",dots.toString(),!naming);
            show.setText(plain?"Hide":"Show");
            show.setContentDescription(plain?"Hide password":"Show password");
            String no=no();
            hint.setText(no);
            int fill=no.isEmpty()?a.accent():Look.RAISED;
            join.setBackground(Look.shape(fill,38));
            join.setTextColor(no.isEmpty()?GymScreen.ink(fill):Look.THIRD);
        }
        private void fill(TextView v,String empty,String text,boolean active) {
            if(v==null)return;
            v.setText(text.isEmpty()?empty:text);
            v.setTextColor(text.isEmpty()?Look.SECOND:Look.LABEL);
            ((FrameLayout)v.getParent()).setBackground(GymScreen.shape(Look.FILL,32,active?Look.SECOND:0));
        }
        /** Why Connect does nothing yet. */
        private String no() {
            if(name.length()==0)return "Type the name first";
            if(other && password.length()==0)return "";              // a hidden network without a password
            return WifiList.wrong(password.toString());
        }
        private void send() {
            if(typing && !no().isEmpty() || desk.busy())return;
            boolean open=other?password.length()==0:row.lock==WifiPort.OPEN;
            String secret=typing?password.toString():row.saved<0?"":null;
            sent=true;
            desk.join(name.toString(),open?WifiPort.OPEN:WifiPort.WPA,secret,other,other?-1:row.saved);
            setVisibility(GONE);                               // stays, with what was typed, until it is known how it went
        }
        /** Back with the typed password when it did not work, for the one wrong letter; gone when it did. */
        void follow(boolean idle,WifiDesk.Look l) {
            if(!sent || !idle || desk.busy())return;
            sent=false;
            if(l.good || !typing || l.news.startsWith(WifiJoin.STOPPED)){shut();return;}
            problem=l.news;
            build();
            setVisibility(VISIBLE);
        }
        void wipe(){password.setLength(0);if(field!=null)field.setText("");}
    }

    // ---------------------------------------------------------------- small drawings

    /** Four steps of a signal, with a small lock. */
    private final class Signal extends View {
        private final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF box=new RectF();
        private final int bars,ground;private final boolean lock;
        Signal(int bars,boolean lock,int ground) {
            super(a);
            this.bars=bars;this.lock=lock;this.ground=ground;
            p.setStrokeCap(Paint.Cap.ROUND);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }
        @Override protected void onDraw(Canvas c) {
            float u=getWidth()/24f;
            p.setStrokeWidth(2.4f*u);
            for(int i=0;i<4;i++) {
                p.setColor(ground==Look.LABEL?i<bars?Look.GROUND:0xffc4c4c9:i<bars?Look.LABEL:0xff4a4a4e);
                p.setStyle(i==0?Paint.Style.FILL:Paint.Style.STROKE);
                float r=i*5.2f*u;
                if(i==0)c.drawCircle(12*u,19*u,2*u,p);
                else {box.set(12*u-r,19*u-r,12*u+r,19*u+r);c.drawArc(box,225,90,false,p);}
            }
            if(!lock)return;
            p.setStyle(Paint.Style.FILL);p.setColor(ground);c.drawCircle(20*u,19*u,6.4f*u,p);
            p.setColor(Look.SECOND);c.drawRoundRect(16*u,17.6f*u,24*u,23.6f*u,1.2f*u,1.2f*u,p);
            p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(1.4f*u);
            box.set(17.6f*u,13.6f*u,22.4f*u,20*u);c.drawArc(box,180,180,false,p);
        }
    }
    /** White is on, as everywhere. */
    private final class OnOff extends View {
        private final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        private boolean on;
        OnOff(){super(a);}
        void set(boolean now){setContentDescription(now?"Wi-Fi is on":"Wi-Fi is off");if(on!=now){on=now;invalidate();}}
        @Override protected void onDraw(Canvas c) {
            float h=getHeight(),r=h/2;
            p.setColor(on?Look.LABEL:Look.THUMB);c.drawRoundRect(0,0,getWidth(),h,r,r,p);
            p.setColor(on?Look.GROUND:Look.LABEL);c.drawCircle(on?getWidth()-r:r,r,r-7,p);
        }
    }
}
