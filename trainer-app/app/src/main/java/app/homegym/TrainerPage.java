package app.homegym;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.List;

import static app.homegym.GymScreen.place;

/** The trainer's handles, bar and arms: linked or not, last heard, battery, and the way to link one again after a battery change.
 *  A whole page above everything, opened from the drawer. All steps and messages belong to Accessories and MotorLink; this
 *  class shows them. It leaves by itself when weight comes on, so that the dial and its off button are in view. */
final class TrainerPage {
    interface Weight {boolean on();}
    /** Main thread. A press on a handle is meant for this page. */
    static boolean inFront;
    private static final int LOOK_MS=250,ROW=172,ARM=144,TEXT=172;

    private final GymScreen a;
    private final FrameLayout stage;
    private final ArmState arms;
    private final Weight weight;
    private final Runnable gone,mine=this::back;
    private final Runnable prior;
    private final Accessories kit;
    private final String never;                         // why this build changes nothing at all, or ""
    private final FrameLayout page;
    private final FrameLayout list;
    private final TextView banner;
    private Row[] rows=new Row[0];
    private TextView more;                              // the way to a third handle or a second bar
    private String shape="";
    private int heavy;
    private boolean open=true;

    // the sheet in front: a question or a step of the flow
    private FrameLayout sheet;
    private String shown="";
    private boolean any;                                // looks for a handle or the bar, whichever comes
    private Runnable asked;                             // the question that is open; null = the flow decides
    private TextView words;
    private Bar bar;
    private int end;                                    // of what stands in it

    TrainerPage(GymScreen a,FrameLayout stage,ArmState arms,Weight weight,Runnable gone) {
        this.a=a;this.stage=stage;this.arms=arms;this.weight=weight;this.gone=gone;
        kit=MotorLink.accessories(a);
        never=LiftFlow.blocker(a);
        prior=a.back;
        a.back=mine;
        inFront=true;
        kit.cancel();
        kit.refresh();
        page=place(stage,new FrameLayout(a),0,0,1080,1920);
        page.setBackgroundColor(Look.GROUND);
        page.setClickable(true);                        // nothing falls through to the page below
        Rows.head(a,page,"Trainer","Close trainer page",1040,this::close);
        banner=Look.words(page,"",Look.SIDE,150,Look.WIDE,40,25,Look.medium(a),Look.WARN);
        ScrollView scroll=place(page,new ScrollView(a),0,212,1080,1708);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        list=new FrameLayout(a);
        scroll.addView(list,new ScrollView.LayoutParams(1080,-2));
        look.run();
    }
    private final Runnable look=new Runnable(){@Override public void run() {
        if(!open)return;
        // A press on a handle turns 5 lb on for a blink. Only weight that stays closes the page.
        heavy=weight.on()?heavy+1:0;
        if(heavy>=3){close();return;}
        show();
        page.postDelayed(this,LOOK_MS);
    }};
    private static long now(){return SystemClock.elapsedRealtime();}
    /** The back key: first the sheet, then the page. */
    void back(){if(sheet!=null)leave();else close();}
    void close() {
        if(!open)return;
        open=inFront=false;
        page.removeCallbacks(look);
        kit.cancel();
        stage.removeView(page);
        if(a.back==mine)a.back=prior;
        gone.run();
    }

    // ------------------------------------------------------------------ the list

    private void show() {
        Accessories.View v=kit.view(now());
        String why=never.isEmpty()?v.blocked:never;
        Drawer.put(banner,why);
        StringBuilder now=new StringBuilder();
        for(Accessories.Item i:v.items)now.append(i.key).append(i.linked).append(' ');
        if(!now.toString().equals(shape)){shape=now.toString();build(v.items);}
        Row next=null;                                  // the first one that is missing is the one thing to do here
        for(Row r:rows)if(next==null && !r.linked(v))next=r;
        for(Row r:rows)r.show(v,why.isEmpty(),r==next);
        if(more.isEnabled()!=why.isEmpty())enable(more,why.isEmpty(),Look.FILL);
        flow(v);
    }
    private void build(List<Accessories.Item> items) {
        list.removeAllViews();
        int handles=0,bars=0,y=0,n=0;
        for(Accessories.Item i:items){if(i.kind==Accessories.Kind.HANDLE)handles++;if(i.kind==Accessories.Kind.BAR)bars++;}
        boolean all=handles>1 && bars>0;
        handles=Math.max(handles,2);bars=Math.max(bars,1);
        rows=new Row[handles+bars+2];
        Look.heading(a,list,"Handles and bar",y,null);y+=68;
        FrameLayout group=Rows.group(list,y,(handles+bars)*ROW);
        for(;n<handles+bars;n++)
            rows[n]=n<handles?new Row(group,Accessories.Kind.HANDLE,n,n*ROW,ROW):new Row(group,Accessories.Kind.BAR,n-handles,n*ROW,ROW);
        y=Rows.foot(a,list,"Which handle is which? Press a button on it: its row lights up.",y+(handles+bars)*ROW+18,2)+24;
        more=button(list,"Connect another handle or bar",Look.SIDE,y,460,72,Look.FILL);
        more.setOnClickListener(v->{if(sheet==null){any=true;kit.connect(Accessories.Kind.HANDLE,now());show();}});
        more.setVisibility(all?View.VISIBLE:View.GONE);
        y+=all?72+56:32;
        Look.heading(a,list,"Arms",y,null);y+=68;
        group=Rows.group(list,y,2*ARM);
        rows[n++]=new Row(group,Accessories.Kind.LEFT_ARM,0,0,ARM);
        rows[n]=new Row(group,Accessories.Kind.RIGHT_ARM,0,ARM,ARM);
        y=Rows.foot(a,list,"New batteries? Put them in, then press the button on it. It should come back by itself. If it does not, tap Reconnect.",y+2*ARM+18,3);
        Look.space(list,y,60);
    }
    /** One accessory, or the empty place for one. */
    private final class Row {
        final Accessories.Kind kind;final int place;
        final FrameLayout card;
        final Picture picture;
        final TextView name,life,battery,about,first,second;
        String was="";
        Accessories.Item item;
        Row(FrameLayout group,Accessories.Kind kind,int place,int y,int high) {
            this.kind=kind;this.place=place;
            card=GymScreen.place(group,new FrameLayout(a),0,y,Look.WIDE,high);
            if(y>0)Look.line(card,TEXT,0,Look.WIDE-TEXT);
            picture=GymScreen.place(card,new Picture(kind),32,(high-108)/2,108,108);
            int top=(high-110)/2;
            name=Look.words(card,"",TEXT,top,560,38,28,Look.semi(a),Look.LABEL);
            life=Look.words(card,"",TEXT,top+41,590,32,23,Look.medium(a),Look.SECOND);
            battery=Look.words(card,"",TEXT,top+77,590,32,22,Look.regular(a),Look.SECOND);
            about=Look.words(card,"",TEXT,top+77,590,32,22,Look.regular(a),Look.SECOND);
            first=button(card,"",788,(high-(kind.arm()?64:140))/2,188,64,Look.RAISED);
            second=button(card,"",788,(high+12)/2,188,64,Look.RAISED);
        }
        private Accessories.Item find(Accessories.View v) {
            int n=0;
            for(Accessories.Item i:v.items)if(i.kind==kind && n++==place)return i.linked || kind.arm()?i:null;
            return null;
        }
        boolean linked(Accessories.View v){Accessories.Item i=find(v);return i!=null && i.linked;}
        /** next: nothing here is more urgent than to connect this one. */
        void show(Accessories.View v,boolean may,boolean next) {
            item=find(v);
            boolean linked=item!=null && item.linked;
            String title=kind==Accessories.Kind.HANDLE?"Handle "+(place+1):kind.title,state=item==null?"Not linked":Accessories.life(item,now()),
                    power=linked?Accessories.battery(item).replace(" %","%"):"",
                    more=linked?Accessories.about(item).replace("  ·  "," · ").replace("software ","v"):"";
            if(!more.isEmpty())more=" · "+more;
            int left=item==null?0:item.battery;
            boolean pressed=item!=null && item.pressed;
            if(kind.arm() && linked) {
                ArmState.Side s=arms==null?null:kind==Accessories.Kind.LEFT_ARM?arms.left():arms.right();
                if(!pressed)state=s==null?"Linked":Accessories.position(s);
            }
            if(!linked && !kind.arm())more="Tap Connect, then press its button";
            String now=title+state+power+more+pressed+may+linked+left+next;
            if(now.equals(was))return;
            was=now;
            Drawer.put(name,title);Drawer.put(life,state);Drawer.put(battery,power);Drawer.put(about,more);
            about.setTranslationX(Look.wide(battery));          // goes on in the same line
            life.setTextColor(pressed?a.accent():linked?Look.LABEL:Look.SECOND);
            battery.setTextColor(left==Accessories.LOW?Look.WARN:left==Accessories.CRITICAL?Rows.BAD:Look.SECOND);
            card.setBackground(pressed?Look.shape(Look.RAISED,36):null);
            picture.show(linked,pressed);
            first.setTranslationY(linked || kind.arm()?0:38);      // one button alone stands in the middle
            if(!linked) {
                name(first,"Connect",()->{any=false;kit.connect(kind,now());});
                second.setVisibility(View.GONE);
            } else {
                name(first,"Reconnect",()->{any=false;kit.check(item.key,now());});
                name(second,"Disconnect",()->disconnect(item));
                second.setVisibility(kind.arm()?View.GONE:View.VISIBLE);      // the original has no such button for an arm either
            }
            enable(first,may,next?a.accent():pressed?Look.THUMB:Look.RAISED);enable(second,may,pressed?Look.THUMB:Look.RAISED);
        }
        private void name(TextView v,String text,Runnable tap) {
            Drawer.put(v,text);
            v.setContentDescription(text+" "+title(kind,place));
            v.setOnClickListener(x->{if(sheet==null){tap.run();TrainerPage.this.show();}});
        }
    }
    private static String title(Accessories.Kind k,int place){return k==Accessories.Kind.HANDLE?"handle "+(place+1):k.title.toLowerCase(java.util.Locale.US);}
    private TextView button(FrameLayout p,String text,int x,int y,int w,int h,int fill) {
        TextView v=Look.button(a,p,text,x,y,w,h,fill,()->{});
        enable(v,true,fill);
        return v;
    }
    /** Not now: grey, and the line at the top says why. */
    private static void enable(TextView v,boolean may,int fill) {
        v.setEnabled(may);
        v.setBackground(Look.shape(may?fill:0xff242426,v.getLayoutParams().height/2));
        v.setTextColor(may?GymScreen.ink(fill):Look.THIRD);
    }

    // ------------------------------------------------------------------ questions

    private void relink(Accessories.Item i) {
        any=false;
        String the=(i.kind==Accessories.Kind.HANDLE?"handle":i.name()).toLowerCase(java.util.Locale.US);
        question(i.kind,"Relink the "+the+"?",
                i.kind.arm()?"The trainer forgets this arm and looks for it again. Until it is found, the trainer cannot see how the arm stands or whether it is locked."
                        :"The trainer forgets this "+the+" and looks for it again. Its button does nothing until it is found.",
                "Relink",()->kit.relink(i.key,now()));
    }
    private void disconnect(Accessories.Item i) {
        String the=i.name().toLowerCase(java.util.Locale.US);
        question(i.kind,"Disconnect "+(i.kind==Accessories.Kind.BAR?"the bar":the)+"?",
                "Its button will do nothing until you connect it here again.",
                "Disconnect",()->kit.disconnect(i.key,now()));
    }
    private void question(Accessories.Kind kind,String title,String text,String yes,Runnable go) {
        sheet(kind,title,text,false);
        shown="question";
        asked=go;
        answer(yes,true,()->{asked=null;go.run();show();});
        answer("Cancel",false,this::leave);
    }

    // ------------------------------------------------------------------ the flow

    private void flow(Accessories.View v) {
        if(asked!=null)return;
        if(v.step==Accessories.Step.NONE){if(sheet!=null)drop();return;}
        String now=v.step+v.problem+v.kind+v.leaving;
        if(!now.equals(shown)) {
            shown=now;
            step(v);
        }
        if(v.step==Accessories.Step.SEARCH || v.step==Accessories.Step.CHECK) {
            Drawer.put(words,v.progress==0?"One moment…":v.progress<.5f?"Looking…":"Still looking…");
            bar.set(v.progress);
        }
    }
    private void step(Accessories.View v) {
        Accessories.Kind k=v.item==null?v.kind:v.item.kind;
        String name=k==Accessories.Kind.HANDLE?"Handle":k.title;
        switch(v.step) {
            case UNLINK:
                sheet(k,"Disconnecting…","The trainer forgets the "+name.toLowerCase(java.util.Locale.US)+".",false);
                answer("Cancel",false,this::leave);
                break;
            case CHECK:
                sheet(k,"Press the button",Accessories.press(k)+". If it is still linked, it answers and nothing else is needed.",true);
                answer("Cancel",false,this::leave);
                break;
            case SEARCH:
                sheet(k,"Press the button",(any?"Press a side button of the handle, or the bar’s button":Accessories.press(k))+". It must have batteries and be near the trainer.",true);
                answer("Cancel",false,this::leave);
                break;
            case DONE: {
                boolean linked=v.item!=null && v.item.linked && !v.leaving;
                sheet(k,name+(linked?" connected":" disconnected"),linked?"It is ready to use."+(v.item.tail.isEmpty()?"":" No. …"+v.item.tail)
                        :"Its button no longer moves the weight.",false);
                if(linked)place(sheet,new Tick(),452,196,84,84);
                answer("Done",true,this::leave);
                if(linked && !k.arm())answer("Connect another one",false,()->{any=true;kit.connect(k,now());show();});
                break;
            }
            default: {
                boolean silent=v.problem.equals(Accessories.SILENT),nothing=v.problem.equals(Accessories.NOT_FOUND);
                sheet(k,silent?"No answer":nothing?"Nothing found":"Not possible now",
                        silent?"Either the batteries are empty or in the wrong way round, or it has lost its link. Then link it again."
                        :nothing?"Make sure "+(any?"it":"the "+name.toLowerCase(java.util.Locale.US))+" has batteries and is near the trainer, then try again."
                        :v.problem+".",false);
                if(silent && v.item!=null) {
                    Accessories.Item i=v.item;
                    answer("Link it again",true,()->relink(i));
                } else answer("Try again",true,()->{kit.retry(now());show();});
                answer("Close",false,this::leave);
            }
        }
    }
    private void leave(){asked=null;kit.cancel();drop();show();}
    private void drop(){if(sheet!=null)page.removeView((View)sheet.getParent());sheet=null;shown="";asked=null;}
    /** The card in the middle: picture, title, text, and with wait the running line. Answers stand below. */
    private void sheet(Accessories.Kind k,String title,String text,boolean wait) {
        String keep=shown;
        drop();
        shown=keep;
        FrameLayout shade=Look.box(page,0,0,1080,1920,0xb8000000,0);
        shade.setClickable(true);
        sheet=Look.box(shade,150,0,780,0,Look.FILL,48);
        sheet.setClipChildren(false);                   // the ring around the button is wider than the picture
        Picture p=place(sheet,new Picture(k),280,60,220,220);
        p.show(true,wait);
        p.waiting=wait;
        Look.middle(sheet,title,40,310,700,54,40,Look.heavy(a),Look.LABEL);
        TextView t=Look.lines(sheet,text,60,378,660,4,25,Look.regular(a),0xffd1d1d6);
        t.setGravity(Gravity.CENTER_HORIZONTAL);
        end=378+Look.tall(t);
        words=Look.middle(sheet,"",60,end+34,660,36,23,Look.medium(a),Look.SECOND);
        bar=place(sheet,new Bar(),110,end+84,560,8);
        bar.setVisibility(wait?View.VISIBLE:View.GONE);
        end+=wait?132:44;
    }
    /** Below what is there already; the sheet grows with it and stays in the middle. */
    private void answer(String text,boolean main,Runnable tap) {
        Look.button(a,sheet,text,110,end,560,76,main?a.accent():Look.RAISED,tap).setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,25);
        end+=88;
        FrameLayout.LayoutParams at=(FrameLayout.LayoutParams)sheet.getLayoutParams();
        at.height=end+32;at.topMargin=(1920-at.height)/2;
        sheet.requestLayout();
    }

    // ------------------------------------------------------------------ drawings

    private final class Bar extends View {
        private final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        private float part;
        Bar(){super(a);}
        void set(float v){if(v!=part){part=v;invalidate();}}
        @Override protected void onDraw(Canvas c) {
            float h=getHeight(),w=getWidth();
            p.setColor(Look.RAISED);c.drawRoundRect(0,0,w,h,h/2,h/2,p);
            p.setColor(a.accent());if(part>0)c.drawRoundRect(0,0,Math.max(h,w*part),h,h/2,h/2,p);
        }
    }
    private final class Tick extends View {
        private final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        Tick(){super(a);}
        @Override protected void onDraw(Canvas c) {
            float s=getWidth()/120f;
            c.scale(s,s);
            p.setStyle(Paint.Style.FILL);
            p.setColor(Look.FILL);c.drawCircle(60,60,60,p);
            p.setColor(Look.LABEL);c.drawCircle(60,60,50,p);
            p.setColor(Look.GROUND);p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(9);p.setStrokeCap(Paint.Cap.ROUND);p.setStrokeJoin(Paint.Join.ROUND);
            c.drawPath(Shapes.open(40,61,54,75,81,46),p);
        }
    }
    /** A handle, the bar or an arm on a 100-unit grid; the button to press is the dot, with a ring that grows while the trainer waits. */
    private final class Picture extends View {
        private final Accessories.Kind kind;
        private final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF box=new RectF(36,46,64,70);
        private boolean on,lit;
        boolean waiting;
        Picture(Accessories.Kind kind){super(a);this.kind=kind;p.setStrokeCap(Paint.Cap.ROUND);p.setStrokeJoin(Paint.Join.ROUND);}
        void show(boolean on,boolean lit){this.on=on;this.lit=lit;invalidate();}
        private void line(Canvas c,float width,int color,float... xy) {
            p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(width);p.setColor(color);c.drawPath(Shapes.open(xy),p);
        }
        @Override protected void onDraw(Canvas c) {
            float s=getWidth()/100f,x,y;
            c.save();
            c.scale(s,s);
            int ink=on?0xffd1d1d6:Look.THIRD,soft=on?Look.THUMB:0xff3a3a3c;
            switch(kind) {
                case HANDLE:                                    // strap and grip
                    line(c,4,soft,50,6,50,22);
                    line(c,5,ink,50,22,20,68);line(c,5,ink,50,22,80,68);
                    line(c,17,ink,20,74,80,74);
                    line(c,6,Look.FILL,34,74,66,74);
                    x=20;y=74;break;
                case BAR:
                    line(c,4,soft,14,30,14,52);line(c,4,soft,86,30,86,52);
                    line(c,11,ink,8,58,92,58);
                    p.setStyle(Paint.Style.FILL);p.setColor(ink);c.drawRoundRect(box,8,8,p);
                    x=50;y=58;break;
                default: {                                      // the column, the arm and its joint
                    boolean left=kind==Accessories.Kind.LEFT_ARM;
                    if(!left){c.scale(-1,1,50,50);}
                    line(c,13,soft,76,10,76,92);
                    line(c,10,ink,76,40,28,66);
                    p.setStyle(Paint.Style.FILL);p.setColor(ink);c.drawCircle(76,40,14,p);
                    line(c,4,soft,28,66,28,88);
                    x=76;y=40;
                }
            }
            int color=waiting || lit?a.accent():on?Look.LABEL:soft;
            if(waiting) {
                float t=SystemClock.uptimeMillis()%1400/1400f;
                p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(2.5f);
                p.setColor((int)(230*(1-t))<<24|color&0xffffff);c.drawCircle(x,y,8+20*t,p);
                postInvalidateOnAnimation();
            } else if(lit) {
                p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(3);p.setColor(color);c.drawCircle(x,y,14,p);
            }
            p.setStyle(Paint.Style.FILL);p.setColor(Look.GROUND);c.drawCircle(x,y,8,p);
            p.setColor(color);c.drawCircle(x,y,5.5f,p);
            c.restore();
        }
    }
}
