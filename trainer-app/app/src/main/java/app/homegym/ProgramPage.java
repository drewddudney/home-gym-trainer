package app.homegym;

import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.List;
import java.util.Locale;

import static app.homegym.GymScreen.*;

/** One training program: what it is, its weeks, and for the person in front to start it, go on with it, start it again or leave it. */
final class ProgramPage extends FrameLayout {
    private final MainActivity a;
    private final Household.Member who;
    private final String id;                               // "" = the one this person is in
    private final Runnable from;
    private final int accent;
    private final ScrollView scroll;
    private final FrameLayout body;
    private final Runnable changed=this::changed;
    private Programs.Shelf shelf;
    private Programs.Program program,other;                // other: the running one, when that is not this one
    private boolean offline;
    private FrameLayout bar;                               // the name of the program, once its picture is scrolled away
    private String asked="";
    private int turn,wanted,week;                          // week: the one that is shown, 0 = the one that counts now
    private boolean whole;                                 // all of the description

    static void open(MainActivity a,String id,int top,Runnable from){open(a,id,top,0,from);}
    private static void open(MainActivity a,String id,int top,int week,Runnable from) {
        ProgramPage page=new ProgramPage(a,id,top,week,from);
        a.reset(from);
        place(a.stage,page,0,0,1080,1920);
        a.clock();
    }
    private ProgramPage(MainActivity a,String id,int top,int week,Runnable from) {
        super(a);
        this.a=a;this.id=id;this.from=from;
        who=a.primary;accent=a.accent();wanted=top;this.week=week;
        setBackgroundColor(Look.GROUND);
        scroll=place(this,new ScrollView(a),0,0,1080,1920);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(OVER_SCROLL_NEVER);
        body=new FrameLayout(a);
        scroll.addView(body,new ScrollView.LayoutParams(1080,LayoutParams.WRAP_CONTENT));
        scroll.setOnScrollChangeListener((v,x,y,oldX,oldY)->fade());
        render();
    }
    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        ProgramDesk.watch(changed);
        ProgramDesk.nudge();
        load();
    }
    @Override protected void onDetachedFromWindow() {
        ProgramDesk.unwatch(changed);
        turn++;
        super.onDetachedFromWindow();
    }
    private void changed() {
        String no=ProgramDesk.refusal(who.uid);
        load();
        if(!no.isEmpty() && a.hasWindowFocus())a.ask("Nothing was changed",no,new String[0],i->{});
    }
    private void load() {
        int now=++turn;
        asked="";
        ProgramDesk.shelf(who,(kept,why)->{
            if(now!=turn)return;
            offline=why!=null;
            shelf=kept==null?null:Programs.shelf(kept);
            String run=shelf==null || shelf.run==null?"":shelf.run.program;
            need(now,this.id.isEmpty()?run:this.id);
            need(now,run);
            render();
        });
        if(!id.isEmpty())need(now,id);
        render();
    }
    /** The same program is asked for once, whichever answer comes first. */
    private void need(int now,String wantedProgram) {
        if(wantedProgram.isEmpty() || asked.contains(wantedProgram))return;
        asked+=wantedProgram+" ";
        ProgramDesk.program(who,wantedProgram,(kept,why)->{
            if(now!=turn)return;
            offline|=why!=null;
            Programs.Program p=Programs.program(kept);
            if(p==null){render();return;}
            if(wantedProgram.equals(id) || id.isEmpty())program=p;
            else other=p;
            render();
        });
    }

    // ---------------------------------------------------------------- the page

    private Programs.Run run(){return shelf==null?null:shelf.run;}
    private Programs.Run mine(){Programs.Run r=run();return r!=null && program!=null && r.program.equals(program.card.id)?r:null;}
    private String running() {
        Programs.Run r=run();
        if(r==null)return "";
        Programs.Card c=shelf.card(r.program);
        return c!=null?c.title:other!=null && other.card.id.equals(r.program)?other.card.title:"Another program";
    }

    private void render() {
        for(int i=getChildCount()-1;i>=0;i--)if(getChildAt(i)!=scroll)removeViewAt(i);
        body.removeAllViews();
        int y=program==null?waiting():page();
        Look.space(body,y,190);
        bar=Look.box(this,0,0,1080,160,Look.GROUND,0);     // the page must not run through the clock and the arrow
        if(program!=null)Look.fit(Look.words(bar,program.card.title,128,66,820,80,34,Look.title(a),WHITE),820,34,.7f);
        fade();
        Look.round(a,this,Look.Mark.BACK,Look.SIDE,74,64,"Back",from);
        foot();
        if(wanted>0 && program!=null){int top=wanted;wanted=0;scroll.post(()->scroll.scrollTo(0,top));}
    }
    private void fade(){if(bar!=null)bar.setAlpha(program==null?0:Math.max(0,Math.min(1,(scroll.getScrollY()-440)/120f)));}
    private int waiting() {
        boolean none=id.isEmpty() && shelf!=null && shelf.run==null;
        TextView t=Look.lines(body,none?"You are not in a program.":offline?"Your home server does not answer, and this program is not on this trainer yet.":"Loading the program…",
                140,760,800,3,27,Look.medium(a),Look.SECOND);
        t.setGravity(android.view.Gravity.CENTER_HORIZONTAL);
        if(none)Look.button(a,body,"See Programs",390,860,300,80,accent,a::choosePlan);
        return 960;
    }
    private int page() {
        Programs.Card c=program.card;
        Programs.Run mine=mine(),run=run();
        // The muscles end above the title, a picture goes on behind it.
        Library.picture(a,place(body,new FrameLayout(a),0,0,1080,700),c,1080,c.asset.isEmpty()?620:700);
        place(body,new View(a),0,0,1080,700).setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x66000000,0,0x33000000,0xb3000000,Look.GROUND}));
        String about=c.coach.isEmpty()?"":"With "+c.coach;
        for(String goal:c.goals)about=Look.dots(about,goal);
        Look.fit(Look.words(body,c.title,Look.SIDE,596,Look.WIDE,76,62,Look.heavy(a),WHITE),Look.WIDE,62,.6f);
        Look.words(body,about,Look.SIDE,674,Look.WIDE,38,25,Look.medium(a),Look.SECOND);
        int y=740;
        String age=ProgramShelf.age(offline,shelf==null?0:shelf.at);
        if(!age.isEmpty())y=paragraph(age,y,3,24,Look.WARN)+24;
        y=facts(c,y)+34;
        if(mine!=null)y=progress(mine,y)+36;
        else if(run!=null)y=paragraph("You are in "+running()+". Only one program runs at a time.",y,3,25,Look.SECOND)+24;
        else if(card()!=null && card().done)y=paragraph("You finished this program before.",y,2,25,Look.SECOND)+24;
        if(!program.about.isEmpty()) {
            int from=y;
            y=paragraph(program.about,y,whole?40:3,26,0xffd1d1d6);
            TextView all=(TextView)body.getChildAt(body.getChildCount()-1);
            android.text.Layout set=all.getLayout();
            if(whole || (set!=null && set.getLineCount()>0 && set.getEllipsisCount(set.getLineCount()-1)>0)) {
                Look.words(body,whole?"Less":"More",Look.SIDE,y+6,200,36,24,Look.semi(a),accent);
                Look.tap(a,place(body,new View(a),Look.SIDE-10,from,Look.WIDE+20,y+48-from),whole?"Less about this program":"More about this program",18,()->{whole=!whole;render();});
                y+=42;
            }
            y+=30;
        }
        if(!program.gear.isEmpty()) {
            String gear="";
            for(String g:program.gear)gear+=(gear.isEmpty()?"":", ")+(g.equalsIgnoreCase("StraightBar")?"Bar":g);
            Look.words(body,"Equipment",Look.SIDE,y,240,40,24,Look.medium(a),Look.SECOND);
            Look.right(body,gear,280,y,760,40,24,Look.medium(a),WHITE);
            y+=64;
        }
        return weeks(mine,y+6);
    }
    /** Weeks, workouts a week, minutes and level, side by side. */
    private int facts(Programs.Card c,int y) {
        java.util.List<String[]> all=new java.util.ArrayList<>();
        if(c.weeks>0)all.add(new String[]{Integer.toString(c.weeks),c.weeks==1?"week":"weeks"});
        if(c.perWeek>0)all.add(new String[]{Integer.toString(c.perWeek),"a week"});
        if(c.minutes>0)all.add(new String[]{Integer.toString(c.minutes),"min each"});
        if(!c.level.isEmpty())all.add(new String[]{c.level,"level"});
        if(all.isEmpty())return y;
        int w=Look.WIDE/all.size();
        for(int i=0;i<all.size();i++) {
            Look.fit(Look.middle(body,all.get(i)[0],Look.SIDE+w*i,y,w,44,34,Look.title(a),WHITE),w-16,34,.6f);
            Look.middle(body,all.get(i)[1],Look.SIDE+w*i,y+44,w,30,20,Look.medium(a),Look.SECOND);
            if(i>0)place(body,new View(a),Look.SIDE+w*i,y+10,1,54).setBackgroundColor(Look.RAISED);
        }
        return y+74;
    }
    /** One week at a time: a long program has more than a hundred workouts. */
    private int weeks(Programs.Run mine,int y) {
        int all=program.weeks();
        if(all==0)return y;
        Programs.Day next=mine==null?null:program.day(mine.place);
        int shown=Math.max(1,Math.min(all,week>0?week:next!=null?next.week:1)),step=Math.max(82,Math.min(110,(Look.WIDE+14)/all));
        HorizontalScrollView row=place(body,new HorizontalScrollView(a),0,y,1080,68);
        row.setHorizontalScrollBarEnabled(false);
        row.setOverScrollMode(OVER_SCROLL_NEVER);
        FrameLayout in=new FrameLayout(a);
        int wide=Math.max(1080,2*Look.SIDE-14+step*all);
        in.setMinimumWidth(wide);
        row.addView(in,new HorizontalScrollView.LayoutParams(wide,68));
        for(int w=1;w<=all;w++) {
            int at=w;
            boolean on=w==shown,done=mine!=null && !program.week(w).isEmpty();
            if(done)for(Programs.Day d:program.week(w))done&=mine.done.contains(d.number);
            TextView t=Look.middle(in,Integer.toString(w),Look.SIDE+step*(w-1),0,68,68,24,Look.semi(a),on?Look.GROUND:done?accent:WHITE);
            GradientDrawable face=Look.shape(on?WHITE:Look.FILL,34);
            if(done && !on)face.setStroke(3,accent);
            t.setBackground(face);
            t.setSelected(on);
            Look.tap(a,t,"Week "+w+(done?", done":""),34,()->{week=at;int top=scroll.getScrollY();wanted=top;render();});
        }
        if(step*shown>900)row.post(()->row.scrollTo(step*(shown-1)-400,0));
        y+=104;
        List<Programs.Day> days=program.week(shown);
        int finished=0;
        if(mine!=null)for(Programs.Day d:days)if(mine.done.contains(d.number))finished++;
        Look.heading(a,body,"Week "+shown,y,null);
        if(mine!=null)Look.right(body,finished+" of "+days.size()+" done",640,y,400,52,22,Look.medium(a),Look.SECOND);
        y+=64;
        for(int i=0;i<days.size();i++) {
            if(i>0)Look.line(body,Look.SIDE+76,y,Look.WIDE-76);
            day(days.get(i),mine,y);
            y+=108;
        }
        return y;
    }
    private Programs.Card card(){return shelf==null?null:shelf.card(program.card.id);}
    private int paragraph(String words,int y,int most,int px,int ink) {
        TextView t=Look.lines(body,words,Look.SIDE,y,Look.WIDE,most,px,Look.regular(a),ink);
        return y+Look.tall(t);
    }
    private int progress(Programs.Run run,int y) {
        place(body,new Look.Bar(a,run.done.size(),program.days.size(),accent),Look.SIDE,y,Look.WIDE,8);
        Look.words(body,Programs.place(run,program),Look.SIDE,y+18,560,34,22,Look.medium(a),Look.SECOND);
        Look.right(body,run.done.size()+" of "+program.days.size()+" done",640,y+18,400,34,22,Look.medium(a),Look.SECOND);
        if(program.day(run.place)==null)return paragraph("Your home server does not say which workout is next.",y+62,2,24,Look.SECOND);
        return y+52;
    }
    private static String about(Programs.Day d) {
        String area=Library.focusName(d.area);
        return Look.dots(area,d.seconds>0?d.minutes()+" min":"");
    }
    private void day(Programs.Day d,Programs.Run run,int y) {
        boolean done=run!=null && run.done.contains(d.number),next=run!=null && run.place.equals(d.id);
        String name=Programs.name(d),about=about(d);
        FrameLayout row=place(body,new FrameLayout(a),0,y,1080,108);
        TextView n=Look.middle(row,done?"":Integer.toString(d.number),Look.SIDE,30,48,48,20,Look.semi(a),next?accent:Look.SECOND);
        GradientDrawable face=Look.shape(done?accent:0,24);
        if(!done)face.setStroke(3,next?accent:Look.RAISED);
        n.setBackground(face);
        if(done)place(row,new Look.Art(a,Look.Mark.TICK,GymScreen.ink(accent),.9f),Look.SIDE,30,48,48);
        Look.words(row,name,116,20,680,38,27,Look.semi(a),WHITE);
        Look.words(row,next?Look.dots("Next",about):about,116,58,680,30,21,Look.medium(a),next?accent:Look.SECOND);
        place(row,new Look.Art(a,Look.Mark.NEXT,Look.THIRD,.9f),1000,34,40,40);
        Look.tap(a,row,name+", week "+d.week+(done?", done":next?", next":""),0,()->look(d));
    }

    // ---------------------------------------------------------------- what the person can do

    private void foot() {
        Look.fade(this,1730,190,false,Look.GROUND);
        ProgramWish wish=ProgramDesk.wish(who.uid);
        if(wish!=null) {
            Look.lines(this,wish.says(ProgramDesk.stuck()),Look.SIDE,1812,wish.sent()?1000:700,2,24,Look.medium(a),Look.WARN);
            if(!wish.sent())Look.button(a,this,"Cancel",800,1800,240,88,Look.RAISED,()->{if(!ProgramDesk.cancel(who.uid))render();});
            return;
        }
        if(program==null || shelf==null)return;
        Programs.Run mine=mine();
        if(mine==null) {
            if(!program.days.isEmpty())Look.button(a,this,"Start Program",290,1800,500,88,accent,this::start);
            return;
        }
        Programs.Day next=program.day(mine.place);
        if(next!=null)Look.button(a,this,"Continue",290,1800,500,88,accent,()->look(next));
        Look.round(a,this,Look.Mark.MORE,952,1800,88,"Program options",()->{
            boolean again=mine.next>1 && card()!=null;
            a.ask(program.card.title,"",again?new String[]{"Start again","Leave program"}:new String[]{"Leave program"},i->{if(again && i==0)again();else leave();});
        });
    }
    private void start() {
        Programs.Run run=run();
        if(run==null){wish(ProgramWish.Kind.START);return;}
        Programs.Program old=other!=null && other.card.id.equals(run.program)?other:null;
        a.ask("Start this program?",Programs.ends(running(),run,old),new String[]{"Start "+program.card.title},i->wish(ProgramWish.Kind.START));
    }
    private void again() {
        Programs.Run run=mine();
        if(run!=null)a.ask("Start again?",program.card.title+" begins again at workout 1. Now it is at "+Programs.place(run,program).toLowerCase(Locale.US)
                +". Every workout you finished stays in your history.",new String[]{"Start again"},i->wish(ProgramWish.Kind.AGAIN));
    }
    private void leave() {
        Programs.Run run=mine();
        if(run!=null)a.ask("Leave this program?",Programs.ends(program.card.title,run,program),new String[]{"Leave program"},i->wish(ProgramWish.Kind.LEAVE));
    }
    private void wish(ProgramWish.Kind kind) {
        if(!ProgramDesk.ask(who,kind,program.card.id,program.card.title) && ProgramDesk.wish(who.uid)==null)
            a.ask("Nothing was changed","This trainer has no space left to remember it.",new String[0],i->{});
        render();
    }
    private void look(Programs.Day d) {
        int top=scroll.getScrollY(),at=week;
        look(a,d,()->open(a,id,top,at,from));
    }
    private static boolean opening;
    /** The page of one workout. back: what its way back leads to. */
    static void look(MainActivity a,Programs.Day d,Runnable back) {
        if(opening)return;
        opening=true;
        Household.Member who=a.primary;
        View asked=a.stage.getChildAt(0);
        ProgramDesk.day(who,d,(plan,display,why)->{
            opening=false;
            if(!asked.isAttachedToWindow() || a.primary!=who || !a.hasWindowFocus() || a.lift.shown())return;
            if(plan!=null && plan.moves.length>0)a.details(plan,display,back);
            else a.ask(Programs.name(d),why instanceof PiClient.HttpError || why==null?"This workout is not on your home server, so it cannot be opened here."
                    :"Your home server does not answer, and this workout was never opened on this trainer.",new String[0],i->{});
        });
    }
}
