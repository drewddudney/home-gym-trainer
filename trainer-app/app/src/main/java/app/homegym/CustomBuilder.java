package app.homegym;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.util.HashMap;
import java.util.Map;

import app.homegym.CustomDraft.Block;
import app.homegym.CustomDraft.Place;
import static app.homegym.GymScreen.place;

/** The page on which a custom workout is put together. Every tap is kept on the disk; only Save Workout makes a workout of it. */
final class CustomBuilder extends FrameLayout {
    private static final int RESTS[]={5,10,15,20,25,30,35,40,45,50,55,60,75,90,105,120,150,180,240,300,420,600};
    private static final int LESS=600,PILL=250,UP=868,DOWN=926,CROSS=984,TEXT=166;     // the columns of the buttons in every row, and of the words
    private final MainActivity a;
    private final Household.Member who;
    private final CustomDraft d;
    private final Map<String,JSONObject> movements;
    private final boolean fresh;
    private final TextView what,name,about,needs,state,save;
    private final View edit;
    private final FrameLayout page,body;                   // everything that is scrolled, and in it the blocks
    private DetailsArt figure;
    private boolean legs;                                  // the figure shows them
    private final ScrollView scroll;
    private final Map<Place,View> pictures=new HashMap<>();
    private View over;                                     // the sets or the list of movements

    static void show(MainActivity a,Household.Member who,CustomDraft d,Map<String,JSONObject> movements) {
        CustomBuilder page=new CustomBuilder(a,who,d,movements);
        a.reset(page::back);
        place(a.stage,page,0,0,1080,1920);
        a.clock();
        if(!d.note.isEmpty())CustomPage.say(a,d.note);
    }

    private CustomBuilder(MainActivity a,Household.Member who,CustomDraft d,Map<String,JSONObject> movements) {
        super(a);
        this.a=a;this.who=who;this.d=d;this.movements=movements;
        fresh=d.base.isEmpty();
        setBackgroundColor(Look.GROUND);
        scroll=place(this,new ScrollView(a),0,0,1080,1920);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(OVER_SCROLL_IF_CONTENT_SCROLLS);
        page=new FrameLayout(a);
        scroll.addView(page,new ScrollView.LayoutParams(1080,ViewGroup.LayoutParams.WRAP_CONTENT));
        name=Look.lines(page,"",Look.SIDE,TITLE,720,2,58,Look.heavy(a),Look.LABEL);
        name.setLineSpacing(2,1);
        Look.tap(a,name,"Name",16,()->CustomName.show(a,d.title,s->{d.title=s;changed(false);}));
        edit=place(page,new Sign(a,Sign.EDIT,Look.SECOND),0,0,48,48);
        about=Look.words(page,"",Look.SIDE,0,760,40,25,Look.medium(a),0xffc7c7cc);
        needs=Look.lines(page,"",Look.SIDE,0,760,3,22,Look.medium(a),Look.SECOND);
        body=place(page,new FrameLayout(a),0,0,1080,ViewGroup.LayoutParams.WRAP_CONTENT);

        Look.fade(this,0,190,true,Look.GROUND);
        Look.fade(this,1700,220,false,Look.GROUND);
        Look.round(a,this,Look.Mark.BACK,Look.SIDE,74,64,"Back",this::back);
        what=Look.words(this,fresh?"New workout":"Edit workout",124,73,700,36,24,Look.semi(a),Look.LABEL);
        state=Look.words(this,"",124,109,830,30,20,Look.medium(a),Look.SECOND);
        FrameLayout away=Look.box(this,976,74,64,64,0,0);
        away.setBackground(Look.glass(32));
        place(away,new Sign(a,Sign.TRASH,Look.LABEL),0,0,64,64);
        Look.tap(a,away,"Throw this draft away",32,this::away);
        Look.button(a,this,"Add Movements",Look.SIDE,1800,490,88,Look.RAISED,()->pick(null)).setContentDescription("Add movements");
        save=Look.button(a,this,"Save Workout",550,1800,490,88,Look.FILL,this::save);
        save.setContentDescription("Save workout");
        draw();
    }
    private static final int TITLE=176;

    // ---------------------------------------------------------------- leaving

    private void back() {
        if(over!=null){close();return;}
        if(d.changed>0 && !(fresh && d.movements()==0 && d.title.isEmpty()))
            Toast.makeText(a,"Your draft is kept on the Custom page.",Toast.LENGTH_LONG).show();
        else CustomStore.drop(who.uid,d.id);
        a.custom();
    }
    private void away() {
        a.ask(fresh?"Throw it away?":"Drop the changes?",fresh?"This draft is gone then.":"The workout stays as it was.",new String[]{fresh?"Discard draft":"Discard changes"},i->{
            CustomStore.drop(who.uid,d.id);
            a.custom();
        });
    }
    private void save() {
        String no=d.lacks();
        if(d.title.trim().isEmpty() && d.movements()>0){CustomName.show(a,"",s->{d.title=s;changed(false);save();});return;}
        if(!no.isEmpty()){CustomPage.say(a,no);return;}
        CustomPage.save(a,who,d,movements,why->CustomPage.say(a,why));
    }

    // ---------------------------------------------------------------- pages over this one

    private void open(View page){over=page;place(this,page,0,0,1080,1920);alone(this,page,true);}
    /** Only the page in front is read out. */
    static void alone(ViewGroup parent,View page,boolean on) {
        for(int i=0;i<parent.getChildCount();i++)if(parent.getChildAt(i)!=page)
            parent.getChildAt(i).setImportantForAccessibility(on?IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS:IMPORTANT_FOR_ACCESSIBILITY_AUTO);
    }
    private void close() {
        if(over instanceof CustomPicker && ((CustomPicker)over).stepBack())return;
        gone();
        draw();
    }
    private void gone(){removeView(over);over=null;alone(this,null,false);}
    private void pick(Block to) {
        open(new CustomPicker(a,movements,to==null?0:d.blocks.indexOf(to)+1,to==null?CustomDraft.TOGETHER:CustomDraft.TOGETHER-to.movements(),(picked,together)->{
            if(to!=null)d.add(to,picked);else d.add(picked,together);
            gone();changed(false);
            if(to==null)scroll.post(()->scroll.smoothScrollTo(0,page.getHeight()));
        },this::close));
    }
    private void sets(Block b,Place p){open(new CustomSets(a,p,movements.get(p.movement),b.movements()>1,()->changed(true),this::close));}

    // ---------------------------------------------------------------- the page

    /** quiet: the page below is not seen. */
    private void changed(boolean quiet) {
        d.changed=System.currentTimeMillis();d.note="";
        CustomStore.keep(who.uid,d);
        if(!quiet)draw();
    }
    private void act(Runnable change){change.run();changed(false);}

    private void draw() {
        boolean named=!d.title.trim().isEmpty();
        CustomDraft.About sum=d.about(movements);
        int sets=d.sets(),n=d.movements();
        name.setText(named?d.title:"Workout name");
        name.setTextColor(named?Look.LABEL:Look.THIRD);
        name.setTextSize(TypedValue.COMPLEX_UNIT_PX,58);
        if(Look.wide(name)>1250)name.setTextSize(TypedValue.COMPLEX_UNIT_PX,Math.max(40,58*1250f/Look.wide(name)));
        int y=TITLE+Look.tall(name);
        android.text.Layout words=name.getLayout();
        int line=words.getLineCount()-1;
        at(edit,Look.SIDE+(int)words.getLineWidth(line)+14,TITLE+(words.getLineTop(line)+words.getLineBottom(line))/2-24);
        about.setText(n==0?"":"About "+sum.minutes()+" min · "+Library.focusName(sum.area)+" · "+sets+(sets==1?" set":" sets"));
        at(about,Look.SIDE,y+14);
        String kit=MovementPage.kit(sum.kit);
        needs.setText(n==0?"":MovementPage.kit(sum.muscles)+(kit.isEmpty()?"":"\n"+kit));
        at(needs,Look.SIDE,y+60);
        String focus=Library.focusName(sum.area);
        if(figure==null || legs!="Lower".equals(focus)) {
            page.removeView(figure);
            legs="Lower".equals(focus);
            figure=place(page,new DetailsArt(a,DetailsArt.Symbol.MUSCLES,legs),838,TITLE,202,218);
        }
        figure.setVisibility(n==0?INVISIBLE:VISIBLE);figure.focus(focus);
        String no=d.lacks();
        state.setText(n==0?"":no.isEmpty()?a.people.offline?"Your home server is away. Save anyway: it gets the workout later.":"Kept as a draft until you save it":no);
        at(what,124,state.length()==0?88:73);
        boolean ready=no.isEmpty() || n>0 && !named;                        // without a name it asks for one
        save.setBackground(Look.shape(ready?a.accent():Look.FILL,44));save.setTextColor(ready?GymScreen.ink(a.accent()):Look.THIRD);

        at(body,0,n==0?0:Math.max(TITLE+218,y+60+Look.tall(needs))+44);
        body.removeAllViews();
        y=0;
        for(int i=0;i<d.blocks.size();i++)y=block(d.blocks.get(i),i,y)+44;
        if(d.blocks.isEmpty()) {
            FrameLayout start=place(body,new FrameLayout(a),290,720,500,300);
            FrameLayout plus=Look.box(start,185,20,130,130,a.accent(),65);
            place(plus,new Look.Art(a,Look.Mark.ADD,GymScreen.ink(a.accent()),1.9f),0,0,130,130);
            Look.middle(start,"Add your first movement",0,180,500,50,30,Look.title(a),Look.LABEL);
            Look.tap(a,start,"Add your first movement",48,()->pick(null));
        }
        Look.space(body,y,180);
    }
    private static void at(View v,int x,int y) {
        LayoutParams p=(LayoutParams)v.getLayoutParams();
        p.leftMargin=x;p.topMargin=y;
        v.setLayoutParams(p);
    }

    private int block(Block b,int at,int top) {
        FrameLayout card=place(body,new FrameLayout(a),0,top,1080,100);
        int n=b.movements(),y=68;
        TextView title=Look.words(card,"Block "+(at+1),Look.SIDE,0,300,60,32,Look.title(a),Look.LABEL);
        if(n!=1)Look.words(card,CustomDraft.word(b.kind()),Look.SIDE+Look.wide(title)+16,2,200,60,22,Look.medium(a),Look.SECOND);
        if(n>1)pill(card,"Split",484,6,100,"Split block "+(at+1),()->act(()->d.split(at)));
        stepper(card,2,b.rounds+(n<2?b.rounds==1?" set":" sets":b.rounds==1?" round":" rounds"),"Fewer "+(n<2?"sets":"rounds")+", block "+(at+1),"More "+(n<2?"sets":"rounds")+", block "+(at+1),
                b.rounds>1?()->act(()->b.rounds(b.rounds-1)):null,b.rounds<CustomDraft.ROUNDS?()->act(()->b.rounds(b.rounds+1)):null);
        small(card,Sign.UP,UP,2,"Move block "+(at+1)+" up",at>0?()->act(()->d.move(at,-1)):null);
        small(card,Sign.DOWN,DOWN,2,"Move block "+(at+1)+" down",at+1<d.blocks.size()?()->act(()->d.move(at,1)):null);
        small(card,Sign.CROSS,CROSS,2,"Remove block "+(at+1),()->act(()->d.blocks.remove(b)));
        int first=-1,last=-1;
        for(int i=0;i<b.places.size();i++)if(!b.places.get(i).rest()){if(first<0)first=i;last=i;}
        for(int i=0;i<b.places.size();i++) {
            Place p=b.places.get(i);
            if(i>0)Look.line(card,TEXT,y,Look.SIDE+Look.WIDE-TEXT);
            y=p.rest()?rest(card,b,p,y):movement(card,b,p,y,i==first,i==last);
        }
        Block next=at+1<d.blocks.size()?d.blocks.get(at+1):null;
        boolean more=n>0 && n<CustomDraft.TOGETHER,join=next!=null && n>0 && next.movements()>0 && n+next.movements()<=CustomDraft.TOGETHER;
        if(more) {
            Look.line(card,TEXT,y,Look.SIDE+Look.WIDE-TEXT);
            FrameLayout add=place(card,new FrameLayout(a),Look.SIDE,y+4,420,64);
            place(add,new Look.Art(a,Look.Mark.ADD,Look.SECOND,.85f),0,0,104,64);
            Look.words(add,"Add to this block",TEXT-Look.SIDE,0,290,64,23,Look.medium(a),0xffc7c7cc);
            Look.tap(a,add,"Add a movement to block "+(at+1),24,()->pick(b));
        }
        if(join) {
            boolean two=n+next.movements()==2;
            pill(card,(two?"Superset with Block ":"Join with Block ")+(at+2),740,y+12,300,two?"Make these a superset":"Join these blocks",()->act(()->d.join(at)));
        }
        if(more)y+=72;
        card.getLayoutParams().height=y;
        return top+y;
    }

    private int movement(FrameLayout card,Block b,Place p,int y,boolean first,boolean last) {
        JSONObject m=movements.get(p.movement);
        String title=m==null?"Unknown movement":m.optString("name").trim();
        FrameLayout row=place(card,new FrameLayout(a),0,y,1080,112),frame=Look.box(row,Look.SIDE,10,104,92,Look.FILL,18);
        frame.setClipToOutline(true);
        View picture=pictures.get(p);
        if(picture==null)pictures.put(p,picture=picture(a,m));
        else if(picture.getParent()!=null)((ViewGroup)picture.getParent()).removeView(picture);
        place(frame,picture,0,4,104,84);
        boolean many=b.movements()>1,pause=CustomDraft.restAfter(b,p)==null;
        int wide=(pause?many?742:868:many?UP:Look.SIDE+Look.WIDE)-TEXT-12;
        Look.fit(Look.words(row,title,TEXT,20,wide,38,27,Look.semi(a),Look.LABEL),wide,27,.72f);
        String line=Look.dots(CustomDraft.line(p,m)+(p.count<b.rounds?"  •  first "+(p.count==1?"round":p.count+" rounds"):""));
        TextView sets=Look.lines(row,line,TEXT,62,wide-34,3,22,Look.medium(a),Look.SECOND);
        int h=Math.max(112,62+Look.tall(sets)+20);
        android.text.Layout words=sets.getLayout();
        int end=words.getLineCount()-1;
        place(row,new Look.Art(a,Look.Mark.NEXT,Look.THIRD,.8f),TEXT+(int)words.getLineWidth(end)+2,59+words.getLineTop(end),32,32);   // a tap goes further
        row.getLayoutParams().height=h;
        Look.tap(a,row,title+", "+line+", change the sets",0,()->sets(b,p));
        if(pause)pill(row,"+ Rest",many?742:868,32,108,"Rest after "+title,()->act(()->d.rest(b,p,CustomDraft.PAUSE)));
        if(many) {
            small(row,Sign.UP,UP,28,"Move "+title+" up",first?null:()->act(()->d.move(b,p,-1)));
            small(row,Sign.DOWN,DOWN,28,"Move "+title+" down",last?null:()->act(()->d.move(b,p,1)));
        }
        if(many)small(row,Sign.CROSS,CROSS,28,"Remove "+title,()->{pictures.remove(p);act(()->d.remove(b,p));});       // alone it goes with its block
        return y+h;
    }
    private int rest(FrameLayout card,Block b,Place p,int y) {
        FrameLayout row=place(card,new FrameLayout(a),0,y,1080,76);
        Look.words(row,"Rest",TEXT,0,140,76,23,Look.medium(a),Look.SECOND);
        int now=p.sets.get(0).seconds,less=0,more=0,at=b.places.indexOf(p)-1;
        JSONObject m=at<0?null:movements.get(b.places.get(at).movement);
        String after=m==null?"":" after "+m.optString("name").trim();
        for(int s:RESTS){if(s<now)less=s;if(s>now && more==0)more=s;}
        int down=less,up=more;
        stepper(row,10,CustomDraft.clock(now),"Shorter rest"+after,"Longer rest"+after,down>0?()->act(()->rest(p,down)):null,up>0?()->act(()->rest(p,up)):null);
        small(row,Sign.CROSS,CROSS,10,"Remove the rest"+after,()->act(()->d.remove(b,p)));
        return y+76;
    }
    private static void rest(Place p,int seconds){for(CustomDraft.Dose x:p.sets)x.seconds=seconds;}

    // ---------------------------------------------------------------- small parts, also of the other pages

    static View picture(MainActivity a,JSONObject m) {
        return MovementPage.picture(a,new MovementPage.Card(m==null?"":m.optString("id"),"",m==null || m.isNull("imageAssetId")?"":m.optString("imageAssetId"),m,null));
    }
    /** − value + in one shape. null = no further. */
    private void stepper(FrameLayout p,int y,String value,String fewer,String further,Runnable less,Runnable more) {
        FrameLayout pill=Look.box(p,LESS,y,PILL,56,Look.FILL,28);
        Look.middle(pill,value,60,0,PILL-120,56,22,Look.semi(a),Look.LABEL);
        sign(a,pill,Sign.LESS,0,0,68,56,0,fewer,less);
        sign(a,pill,Sign.MORE,PILL-68,0,68,56,0,further,more);
    }
    private void small(FrameLayout p,Sign.Shape mark,int x,int y,String label,Runnable r){sign(a,p,mark,x,y,56,56,0,label,r);}
    /** A mark to tap. r null = not now. */
    static FrameLayout sign(GymScreen a,FrameLayout p,Sign.Shape mark,int x,int y,int w,int h,int fill,String label,Runnable r) {
        FrameLayout box=Look.box(p,x,y,w,h,fill,h/2);
        place(box,new Sign(a,mark,mark==Sign.LESS || mark==Sign.MORE?Look.LABEL:Look.SECOND,h>70?1.3f:.9f),0,0,w,h);
        if(r==null){box.setAlpha(.3f);box.setContentDescription(label);}else Look.tap(a,box,label,h/2,r);
        return box;
    }
    private void pill(FrameLayout p,String name,int x,int y,int w,String label,Runnable r) {
        TextView t=Look.button(a,p,name,x,y,w,48,Look.FILL,r);
        t.setTextSize(TypedValue.COMPLEX_UNIT_PX,20);
        t.setContentDescription(label);
    }

    /** Marks as in Look, for these pages: round lines of one weight around the middle. */
    static final class Sign extends View {
        static final class Shape {
            private final float[][] lines;
            private Shape(float[]... lines){this.lines=lines;}
        }
        private static float[] l(float... xy){return xy;}
        static final Shape LESS=new Shape(l(-9,0,9,0)),MORE=new Shape(l(-9,0,9,0),l(0,-9,0,9)),CROSS=new Shape(l(-7,-7,7,7),l(7,-7,-7,7)),
                UP=new Shape(l(-8,4,0,-4,8,4)),DOWN=new Shape(l(-8,-4,0,4,8,-4)),
                TRASH=new Shape(l(-11,-8,11,-8),l(-4,-8,-4,-12,4,-12,4,-8),l(-8,-8,-7,12,7,12,8,-8),l(-2.5f,-3,-2,7),l(2.5f,-3,2,7)),
                EDIT=new Shape(l(-10,10,-8,3,5,-10,10,-5,-3,8,-10,10),l(2,-7,7,-2)),
                FIND=new Shape(l(4,4,11,11)),ABOUT=new Shape(l(0,-1,0,9),l(0,-8,0,-7.9f));
        private final Shape shape;
        private final float scale;
        private final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        Sign(Context c,Shape shape,int ink){this(c,shape,ink,1);}
        Sign(Context c,Shape shape,int ink,float scale) {
            super(c);
            this.shape=shape;this.scale=scale;
            p.setColor(ink);p.setStrokeWidth(3);
        }
        @Override protected void onDraw(Canvas c) {
            c.translate(getWidth()*.5f,getHeight()*.5f);
            c.scale(scale,scale);
            for(float[] xy:shape.lines)Shapes.line(c,p,xy,xy.length);
            if(shape==FIND){p.setStyle(Paint.Style.STROKE);c.drawCircle(-2.5f,-2.5f,8.5f,p);}
        }
    }
}
