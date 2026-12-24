package app.homegym;

import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.TextView;

import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import static app.homegym.GymScreen.*;

/** Programs in Explore: the one this person is in, the rows of the home server, and the way to the whole list. */
final class ProgramShelf extends FrameLayout {
    private final MainActivity a;
    private final Household.Member who;
    private final Runnable leave;                          // remembers where Explore was
    private final Runnable changed=this::load;
    private Programs.Shelf shelf;
    private Programs.Program mine;                         // the running one
    private boolean offline;
    private int turn;
    // What this page showed last. With it the page is whole at once: a part that came later pushed the rest away under the finger.
    private static String lastUid="";
    private static Programs.Shelf lastShelf;
    private static Programs.Program lastMine;

    ProgramShelf(MainActivity a,Runnable leave) {
        super(a);
        this.a=a;this.leave=leave;
        who=a.household()?a.primary:null;
        if(who!=null && who.uid.equals(lastUid)){shelf=lastShelf;mine=lastMine;}
        render();
    }
    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if(who==null)return;
        ProgramDesk.watch(changed);
        ProgramDesk.nudge();
        load();
    }
    @Override protected void onDetachedFromWindow() {
        ProgramDesk.unwatch(changed);
        turn++;
        super.onDetachedFromWindow();
    }
    private void load() {
        int now=++turn;
        ProgramDesk.shelf(who,(kept,why)->{
            if(now!=turn)return;
            offline=why!=null;
            shelf=kept==null?null:Programs.shelf(kept);
            keep();
            if(shelf!=null && shelf.run!=null && (mine==null || !mine.card.id.equals(shelf.run.program)))
                ProgramDesk.program(who,shelf.run.program,(program,no)->{
                    if(now!=turn || program==null)return;
                    mine=Programs.program(program);
                    keep();
                    render();
                });
            render();
        });
        render();
    }

    private void keep(){lastUid=who.uid;lastShelf=shelf;lastMine=mine;}

    /** "" while everything is as the home server says. */
    static String age(boolean offline,long at) {
        if(!offline)return "";
        return at<=0?"Your home server does not answer. Programs show up here when it does."
                :"Your home server does not answer. This is what it said on "+new SimpleDateFormat("MMM d, h:mm a",Locale.US).format(new Date(at))+".";
    }

    private void render() {
        removeAllViews();
        if(who==null) {
            note(20,"Practice mode has no programs. They come from your home server.",Look.SECOND);
            return;
        }
        int y=16;
        String age=age(offline,shelf==null?0:shelf.at);
        if(!age.isEmpty())y=note(y,age,Look.WARN);
        ProgramWish wish=ProgramDesk.wish(who.uid);
        Programs.Run run=shelf==null?null:shelf.run;
        if(run!=null)y=current(run,y);
        else if(shelf!=null && shelf.all.isEmpty() && wish==null){none(y);return;}
        else y=note(y,wish!=null?wish.says(ProgramDesk.stuck()):shelf==null?(offline?"There is no copy on this trainer yet.":"Loading programs…")
                :"You are not in a program. Pick one below.",Look.SECOND);
        if(run!=null && wish!=null)y=note(y,wish.says(ProgramDesk.stuck()),Look.WARN);
        if(shelf==null)return;
        Runnable all=()->{leave.run();ProgramList.open(a,false);};
        for(Programs.Rail rail:shelf.rails) {
            Look.heading(a,this,rail.title.isEmpty()?"Programs":rail.title,y+20,all);
            row(rail.cards,y+88);
            y+=88+HIGH+30;
        }
        y+=10;
        if(!shelf.all.isEmpty())Look.button(a,this,"All Programs",Look.SIDE,y,260,64,Look.FILL,all);
        Look.space(this,y+64,150);
    }
    /** The home server has none: say what there is instead. */
    private void none(int y) {
        y=note(y,NONE,Look.SECOND);
        Look.button(a,this,"Build a Workout",Look.SIDE,y,320,72,Look.RAISED,()->{leave.run();CustomPage.create(a);});
        Look.space(this,y+72,150);
    }
    static final String NONE="There are no programs on your home server. A workout of your own you can build right now.";
    private int note(int y,String words,int ink){return y+Look.tall(Look.lines(this,words,Look.SIDE,y,Look.WIDE,3,25,Look.medium(a),ink))+30;}

    /** The program this person is in, as large as it matters: one tap goes on with it. */
    private int current(Programs.Run run,int y) {
        Programs.Card c=shelf.card(run.program);
        if(c==null && mine!=null && mine.card.id.equals(run.program))c=mine.card;
        if(c==null)return note(y,"Loading your program…",Look.SECOND);
        Programs.Program full=mine!=null && mine.card.id.equals(run.program)?mine:null;
        FrameLayout card=GymScreen.place(this,new FrameLayout(a),Look.SIDE,y,Look.WIDE,720);
        picture(card,a,c,Look.WIDE,520);
        Look.fit(Look.words(card,c.title,2,540,640,60,46,Look.heavy(a),WHITE),640,46,.6f);
        Look.words(card,Programs.place(run,full),2,602,640,36,24,Look.medium(a),Look.SECOND);
        if(full!=null) {
            place(card,new Look.Bar(a,run.done.size(),full.days.size(),a.accent()),2,662,996,8);
            Look.words(card,run.done.size()+" of "+full.days.size()+" done",2,680,500,30,20,Look.medium(a),Look.SECOND);
        }
        String id=c.id;
        Runnable open=()->{leave.run();ProgramPage.open(a,id,0,a::choosePlan);};
        Look.tap(a,card,c.title+", your program",26,open);
        Programs.Day next=full==null?null:full.day(run.place);
        Look.button(a,card,next==null?"Open":"Continue",780,554,220,80,a.accent(),()->{
            if(next==null)open.run();
            else {leave.run();ProgramPage.look(a,next,a::choosePlan);}
        });
        return y+720+24;
    }
    private void row(List<Programs.Card> cards,int y) {
        HorizontalScrollView list=place(this,new HorizontalScrollView(a),0,y,1080,HIGH);
        list.setHorizontalScrollBarEnabled(false);
        list.setOverScrollMode(OVER_SCROLL_NEVER);
        FrameLayout inside=new FrameLayout(a);
        int most=Math.min(cards.size(),24),wide=Math.max(1080,2*Look.SIDE-20+most*510);       // the rest is in the whole list
        inside.setMinimumWidth(wide);
        list.addView(inside,new HorizontalScrollView.LayoutParams(wide,HIGH));
        for(int i=0;i<most;i++) {
            Programs.Card c=cards.get(i);
            card(a,inside,c,Look.SIDE+510*i,0,490,shelf.run!=null && shelf.run.program.equals(c.id),()->{leave.run();ProgramPage.open(a,c.id,0,a::choosePlan);});
        }
    }

    // ---------------------------------------------------------------- shared with the list and the page

    static final int HIGH=392;
    /** HIGH high: the picture, and under it name, rhythm, length and level. */
    static void card(MainActivity a,FrameLayout parent,Programs.Card c,int x,int y,int w,boolean yours,Runnable open) {
        FrameLayout card=place(parent,new FrameLayout(a),x,y,w,HIGH);
        picture(card,a,c,w,276);
        Look.words(card,c.title,2,290,w-10,36,26,Look.semi(a),WHITE);
        Look.words(card,Programs.rhythm(c),2,326,w-10,28,20,Look.medium(a),Look.SECOND);
        String size=Look.dots(Programs.size(c)),state=yours?"Your program":c.done?"Finished":"";
        TextView last=Look.words(card,state.isEmpty()?size:state+(size.isEmpty()?"":" · "+size),2,354,w-10,28,20,Look.medium(a),Look.SECOND);
        if(yours) {
            android.text.SpannableString mark=new android.text.SpannableString(last.getText());
            mark.setSpan(new android.text.style.ForegroundColorSpan(a.accent()),0,state.length(),0);
            last.setText(mark);
        }
        Look.tap(a,card,c.title,22,open);
    }
    private static void picture(FrameLayout parent,MainActivity a,Programs.Card c,int w,int h) {
        FrameLayout frame=Look.box(parent,0,0,w,h,Look.FILL,26);
        frame.setClipToOutline(true);
        Library.picture(a,frame,c,w,h);
    }
}
