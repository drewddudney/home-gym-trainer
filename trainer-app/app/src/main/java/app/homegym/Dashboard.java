package app.homegym;

import android.app.DatePickerDialog;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.RippleDrawable;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;
import java.text.NumberFormat;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Locale;

import app.homegym.Model.Plan;
import app.homegym.Model.Record;

import static app.homegym.GymScreen.place;
import static app.homegym.Look.*;

/** Home: the week, the workout of the chosen day, and below it what all the lifting came to. */
final class Dashboard extends FrameLayout {
    private static final int WEEK=182,HERO=330,PICTURE=520;       // where the days and the workout begin, and how tall its picture is
    private final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final MainActivity a;
    private final int accent;
    private final Calendar today = Calendar.getInstance();
    private final DashboardStats stats;
    private final int peak;
    private final NumberFormat numbers = NumberFormat.getInstance(Locale.US);
    private final ScrollView scroll;
    private final FrameLayout content,days,hero,board;
    private final java.util.Map<Integer,JSONArray> schedule=new java.util.HashMap<>();
    private final java.util.Map<String,Integer> byId=new java.util.HashMap<>();
    private int dayOffset, firstOffset = -2, daily = -1, alternate = -1;
    private final boolean household;
    private float downX, downY;
    private boolean swipeDate;

    static View create(MainActivity a) { return new Dashboard(a); }
    boolean currentDay() { return stats.today==DashboardStats.day(Calendar.getInstance()); }

    private Dashboard(MainActivity activity) {
        super(activity);
        a = activity;
        accent = a.accent();
        household = a.household();
        stats = new DashboardStats(a.previous, a.names[0], today, household ? a.dashboard : null,
                household && a.primary.hasLocalResults(), household ? a.primary.lifted() : java.util.Collections.<JSONObject>emptyList());
        int best=0;
        for(int i=1;i<stats.weeks.length;i++)if(stats.weeks[i]>stats.weeks[best])best=i;
        peak=best;
        if(household) {
            JSONObject calendar=a.dashboard.optJSONObject("homeCalendar");
            if(calendar!=null) {
                SimpleDateFormat iso=new SimpleDateFormat("yyyy-MM-dd",Locale.US);
                iso.setLenient(false);
                iso.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
                java.util.Iterator<String> it=calendar.keys();
                while(it.hasNext()) {
                    String key=it.next();
                    JSONArray cards=calendar.optJSONArray(key);
                    if(cards!=null) schedule.put((int)(DashboardStats.day(iso,key)-stats.today),cards);
                }
            }
            for (int i=0;i<a.PLANS.length;i++)byId.put(a.PLANS[i].id,i);
        }
        selectCards();
        setBackgroundColor(GROUND);

        scroll=place(this,new ScrollView(a),0,0,1080,1920);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(OVER_SCROLL_NEVER);
        content=new FrameLayout(a);
        scroll.addView(content,new ScrollView.LayoutParams(1080,LayoutParams.WRAP_CONTENT));
        head();
        days=place(content,new FrameLayout(a),0,WEEK,1080,122);
        hero=place(content,new FrameLayout(a),0,HERO,1080,PICTURE);
        board=place(content,new FrameLayout(a),0,HERO+PICTURE,1080,LayoutParams.WRAP_CONTENT);
        board();
        box(this,0,0,1080,34,GROUND,0);                    // nothing runs through the clock
        fade(this,34,46,true,GROUND);
        fade(this,1760,160,false,GROUND);
        refresh();
    }

    private void head() {
        int hour=today.get(Calendar.HOUR_OF_DAY);
        words(content,formatted(today,"EEEE, MMMM d"),SIDE,62,700,30,23,semi(a),SECOND);
        String hello=(hour<12?"Good morning":hour<18?"Good afternoon":"Good evening")+", "+a.names[0];
        fit(words(content,hello,SIDE,94,820,66,52,heavy(a),LABEL),820,52,.7f);
        View all=place(content,new View(a),0,54,860,112);
        a.tap(all,"Show today",this::scrollToToday);
        all.setForeground(null);
        Look.round(a,content,Mark.CALENDAR,896,74,64,"Calendar",this::calendarPicker);
        TextView who=middle(content,a.initials(a.names[0]),976,74,64,64,23,semi(a),GymScreen.ink(accent));
        who.setBackground(shape(accent,32));
        Look.tap(a,place(content,new View(a),966,64,84,84),a.names[0]+" • Change profile",42,a::profile);
    }

    private JSONArray tiles(int offset) {
        return schedule.get(offset);
    }

    private JSONObject tile(int index) {
        JSONArray cards=tiles(dayOffset);
        if(cards!=null)for(int i=0;i<cards.length();i++) {
            JSONObject card=cards.optJSONObject(i);
            if(card!=null && a.PLANS[index].id.equals(card.opt("id")))return card;
        }
        return null;
    }

    private boolean isProgram(int index) {
        return index>=0 && index<a.PLANS.length &&
                (household ? "program".equals(a.PLANS[index].kind) : index==1);
    }

    private void selectCards() {
        if (a.PLANS.length==0) return;
        if (!household) {
            daily = a.planIndex == 1 ? 0 : a.planIndex;
            alternate = a.PLANS.length>1 ? 1 : -1;
            return;
        }
        daily=alternate=-1;
        if(dayOffset==0) for (int i=0;i<a.PLANS.length;i++) {
            if ("daily".equals(a.PLANS[i].kind)) {daily=i;break;}
        }
        JSONArray cards=tiles(dayOffset);
        if(cards!=null)for(int i=0;i<cards.length();i++) {
            JSONObject card=cards.optJSONObject(i);
            Integer index=card==null?null:byId.get(card.optString("id"));
            if(index==null || index==daily)continue;
            if(daily<0)daily=index;
            else {alternate=index; break;}
        }
        if(schedule.isEmpty() && dayOffset==0) {
            for (int i=0;i<a.PLANS.length;i++) if(isProgram(i)) {
                if(daily<0)daily=i;
                else alternate=i;
                break;
            }
            if(daily<0)daily=0;
        }
        if(daily>=0 && a.planIndex!=daily && a.planIndex!=alternate)a.selectPlan(daily);
    }

    private boolean noSelection() {
        return daily<0 || dayOffset<0;
    }

    private String cardTitle(int index) {
        if ("daily".equals(a.PLANS[index].kind))return a.PLANS[index].name;
        JSONObject card=tile(index);
        String title=card==null?"":card.optString("title");
        return title.isEmpty()?a.PLANS[index].name:title;
    }
    private String program(int index) {
        JSONObject card=isProgram(index)?tile(index):null;
        return card==null?"":card.optString("program");
    }

    private static String human(String raw) {
        if(raw.isEmpty())return "";
        String text=raw.toLowerCase(Locale.US).replace('_',' ').replace(" body","");
        return text.substring(0,1).toUpperCase(Locale.US)+text.substring(1);
    }

    private String duration(int index) {
        if (household && a.PLANS[index].durationSeconds<=0) return "";
        return a.minutes(index)+" min";
    }

    /** "48 min · Upper · Advanced". */
    private String facts(int index) {
        Plan plan=a.PLANS[index];
        JSONObject card=tile(index);
        String level=!household?"":card!=null?card.optString("level"):"daily".equals(plan.kind)?a.dashboard.optString("dailyLevel"):"";
        return dots(dots(duration(index),human(a.area(index))),human(level));
    }
    private String sizes(Plan plan) {
        if(plan.moves.length==0)return "";
        java.util.HashSet<String> unique=new java.util.HashSet<>();
        for(Model.Move m:plan.moves)unique.add(m.movementId.isEmpty()?m.name:m.movementId);
        return unique.size()+(unique.size()==1?" movement · ":" movements · ")+plan.sets()+(plan.sets()==1?" set":" sets");
    }
    private boolean done(int index) {
        Record last=stats.sessions.get(stats.today+dayOffset);
        return last!=null && (household?!last.plan.id.isEmpty() && last.plan.id.equals(a.PLANS[index].id)
                :last.plan.name.equals(a.PLANS[index].name));
    }

    // A swipe over the days or the workout goes to the day before or after.
    @Override public boolean onInterceptTouchEvent(MotionEvent event) {
        if (event.getActionMasked()==MotionEvent.ACTION_DOWN) {
            downX=event.getX();
            downY=event.getY();
            float y=downY+scroll.getScrollY();
            swipeDate=y>=WEEK && y<HERO+PICTURE+130;
        } else if (swipeDate && event.getActionMasked()==MotionEvent.ACTION_MOVE) {
            float dx=Math.abs(event.getX()-downX);
            if (dx>40 && dx>2*Math.abs(event.getY()-downY)) return true;
        }
        return false;
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (!swipeDate) return super.onTouchEvent(event);
        if (event.getActionMasked()==MotionEvent.ACTION_UP) {
            float dx=event.getX()-downX;
            if (Math.abs(dx)>115) selectDay(dayOffset+(dx<0 ? 1 : -1));
        }
        return true;
    }

    private void scrollToToday() {
        firstOffset = -2;
        selectDay(0);
        scroll.smoothScrollTo(0,0);
    }

    private Calendar date(int offset) {
        Calendar d = (Calendar)today.clone();
        d.add(Calendar.DAY_OF_MONTH,offset);
        return d;
    }

    private static String formatted(Calendar d, String pattern) {
        return new SimpleDateFormat(pattern,Locale.US).format(d.getTime());
    }

    private void calendarPicker() {
        Calendar selected = date(dayOffset);
        new DatePickerDialog(a, (picker,year,month,day) -> {
            selected.set(year,month,day);
            selectDay((int)(DashboardStats.day(selected) - stats.today));
        }, selected.get(Calendar.YEAR),selected.get(Calendar.MONTH),selected.get(Calendar.DAY_OF_MONTH)).show();
    }

    private void selectDay(int offset) {
        dayOffset = offset;
        if (offset < firstOffset || offset >= firstOffset+7) firstOffset = offset - 2;
        // A local preview rotation. Only a saved workout marks a day in the past.
        if (!household && offset >= 0 && a.PLANS.length>2) {
            daily = offset == 0 ? 0 : 2 + (offset-1) % (a.PLANS.length - 2);
        }
        if(household)selectCards();
        if (daily>=0 && offset>=0) a.selectPlan(daily);
        refresh();
    }

    private void refresh() {
        week();
        hero.removeAllViews();
        int tall=noSelection()?empty():workout();
        hero.getLayoutParams().height=tall;
        ((LayoutParams)board.getLayoutParams()).topMargin=HERO+tall+56;
        content.requestLayout();
    }

    /** Seven days. A day with a dot in the colour of the person was lifted on, a grey dot is planned. */
    private void week() {
        days.removeAllViews();
        for(int i=0;i<7;i++) {
            int offset=firstOffset+i;
            Calendar day=date(offset);
            boolean now=offset==0,on=offset==dayOffset;
            FrameLayout cell=box(days,SIDE+Math.round(i*WIDE/7f),0,WIDE/7,122,0,0);
            int w=WIDE/7;
            middle(cell,formatted(day,"EEE"),0,4,w,26,19,on?semi(a):medium(a),on?LABEL:SECOND);
            TextView n=middle(cell,Integer.toString(day.get(Calendar.DAY_OF_MONTH)),(w-60)/2,38,60,60,27,on||now?semi(a):medium(a),
                    on?now?GymScreen.ink(accent):GROUND:now?accent:LABEL);
            if(on)n.setBackground(shape(now?accent:LABEL,30));
            JSONArray planned=tiles(offset);
            boolean lifted=stats.sessions.containsKey(stats.today+offset);
            if(lifted || offset>=0 && (!household || planned!=null && planned.length()>0
                    || now && byId.size()>0 && "daily".equals(a.PLANS[0].kind)))box(cell,w/2-4,108,8,8,lifted?accent:THUMB,4);
            Look.tap(a,cell,formatted(day,"EEEE, MMMM d"),30,()->selectDay(offset));
        }
    }

    private int workout() {
        int index=daily;
        Plan plan=a.PLANS[index];
        FrameLayout art=box(hero,SIDE,0,WIDE,PICTURE,0,0);
        View cover=Library.picture(a,art,plan,index,WIDE,PICTURE,36);
        if("daily".equals(plan.kind) || "custom".equals(plan.kind)) {      // figures side by side, with room for words below them that are not there
            cover.setPivotX(WIDE/2f);cover.setPivotY(0);
            cover.setScaleX(1.25f);cover.setScaleY(1.25f);
        }
        int w=plan.moves.length>0?740:WIDE;
        TextView title=lines(hero,cardTitle(index),SIDE,PICTURE+28,w,2,40,heavy(a),LABEL);
        int y=PICTURE+28+tall(title)+8;
        Look.tap(a,place(hero,new View(a),SIDE,0,WIDE,y),plan.name+" details",36,()->{a.selectPlan(index);a.details();});
        String of=program(index);
        if(!of.isEmpty()) {link(hero,of,SIDE,y,24);y+=40;}
        String facts=facts(index);
        boolean done=done(index);
        if(done)facts=dots("Done today",facts);
        words(hero,facts,SIDE,y,w,32,24,medium(a),SECOND);
        y+=36;
        if(of.isEmpty() && !sizes(plan).isEmpty()) {words(hero,sizes(plan),SIDE,y,w,32,24,medium(a),SECOND);y+=36;}
        if(plan.moves.length>0) {
            middle(hero,done?"Again":"Start",820,PICTURE+36,220,80,28,semi(a),done?LABEL:GymScreen.ink(accent)).setBackground(shape(done?RAISED:accent,40));
            Look.tap(a,place(hero,new View(a),820,PICTURE+36,220,80),"Play "+plan.name,40,()->{a.selectPlan(index);a.start();});
        }
        y=Math.max(y,PICTURE+36+80);
        return alternate<0?y:other(y+48);
    }
    /** The name of a program: it leads there, everything around it to the workout. */
    private void link(FrameLayout p,String of,int x,int y,int px) {
        TextView t=words(p,of,x,y,560,36,px,semi(a),accent);
        int w=Math.min(560,wide(t));
        place(p,new Art(a,Mark.NEXT,accent,.8f),x+w,y+2,32,36);
        Look.tap(a,place(p,new View(a),x-12,y-8,w+56,52),of+", your program",26,()->ProgramPage.open(a,"",0,a::home));
    }
    /** The second workout of the day in one row. */
    private int other(int y) {
        int index=alternate;
        Plan plan=a.PLANS[index];
        words(hero,dayOffset==0?"Also today":"Also planned",SIDE,y,700,34,24,semi(a),SECOND);
        y+=50;
        FrameLayout art=box(hero,SIDE,y,214,120,0,0);
        Library.picture(a,art,plan,index,214,120,20);
        String of=program(index);
        boolean done=done(index);
        Look.tap(a,place(hero,new View(a),SIDE-12,y-12,WIDE+24,144),plan.name+" details",28,()->{a.selectPlan(index);a.details();});
        words(hero,cardTitle(index),278,y+(of.isEmpty()?22:4),620,38,29,semi(a),LABEL);
        if(!of.isEmpty())link(hero,of,278,y+44,22);
        words(hero,done?dots("Done today",facts(index)):facts(index),278,y+(of.isEmpty()?66:84),620,30,22,medium(a),SECOND);
        if(plan.moves.length>0) {
            FrameLayout go=box(hero,960,y+20,80,80,FILL,40);
            place(go,new Art(a,Mark.PLAY,LABEL),3,0,80,80);
            Look.tap(a,go,"Play "+plan.name,40,()->{a.selectPlan(index);a.start();});
        }
        return y+132;
    }

    /** A day without a plan: what was lifted, or that there was nothing. */
    private int empty() {
        Record logged=stats.sessions.get(stats.today+dayOffset);
        boolean fresh=dayOffset==0 && household && stats.workouts==0;
        String title,note,go,say;
        Runnable act;
        if(logged!=null) {
            title=logged.plan.name;
            note=dots(logged.finishedMs>logged.startedMs && logged.startedMs>0?Math.max(1,Math.round((logged.finishedMs-logged.startedMs)/60000f))+" min":"",
                    logged.totalVolume>0?numbers.format(logged.totalVolume)+" lb":"");
            go="Your Activity";say="Open workout history";act=a::history;
        } else if(dayOffset>0) {
            title="Nothing planned yet";note="Planned workouts show up here.";go="Back to Today";say="Return to today";act=this::scrollToToday;
        } else if(dayOffset==0) {
            title=fresh?"Find your first workout":"Nothing planned today";note=fresh?"Take one from the list, or build your own.":"Pick anything you feel like.";
            go="Browse";say="Browse workouts";act=a::choosePlan;
        } else {
            title="No workout";note="Nothing was lifted on this day.";go="Back to Today";say="Return to today";act=this::scrollToToday;
        }
        FrameLayout panel=box(hero,SIDE,0,WIDE,PICTURE,FILL,36);
        int top=logged==null?130:150;
        if(logged!=null) {
            FrameLayout tick=box(panel,WIDE/2-32,70,64,64,accent,32);
            place(tick,new Art(a,Mark.TICK,GymScreen.ink(accent),1.3f),0,0,64,64);
        }
        fit(middle(panel,title,60,top,880,64,44,heavy(a),LABEL),880,44,.7f);
        if(!note.isEmpty())middle(panel,note,60,top+70,880,38,26,medium(a),SECOND);
        TextView b=button(a,panel,go,340,top+150,320,80,RAISED,act);
        b.setContentDescription(say);
        return PICTURE+16;
    }

    // ---------------------------------------------------------------- what it came to

    private static final int WEIGHT=176,POWER=WEIGHT+500,LIFTS=POWER+520,STEADY=LIFTS+520,SCORE=STEADY+400;

    private void board() {
        place(board,new View(a) {
            @Override protected void onDraw(Canvas c) {
                totals(c);
                c.translate(0,WEIGHT);weekly(c);
                c.translate(0,POWER-WEIGHT);power(c);newBests(c);
                c.translate(0,LIFTS-POWER);topLifts(c);
                c.translate(0,STEADY-LIFTS);consistency(c);
            }
        },0,0,1080,SCORE);
        hit(stats.workouts+(stats.workouts==1?" workout • ":" workouts • ")+numbers.format(stats.total)+" lb • "+stats.streak+" week streak • Open history",0,WIDE,110);
        section("Weight Lifted",SIDE,WEIGHT,WIDE,420,"Weight lifted over 26 weeks • Open history");
        section("Power",SIDE,POWER,480,440,"Power • Open history");
        section("New Bests",560,POWER,480,440,"New bests • Open history");
        section("Your Lifts",SIDE,LIFTS,WIDE,440,"Your lifts • Open history");
        section("Consistency",SIDE,STEADY,WIDE,330,"Consistency • Open history");
        if(household)StrengthPage.card(a,board,SIDE,SCORE);
        space(board,household?SCORE+380:SCORE,170);        // the last part can be scrolled clear of the bar
    }
    private void hit(String say,int y,int w,int h) {
        View v=place(board,new View(a),SIDE-20,y,w+40,h);
        a.tap(v,say,a::history);
        v.setForeground(new RippleDrawable(ColorStateList.valueOf(0x1cffffff),null,shape(0xffffffff,28)));
    }
    private void section(String name,int x,int y,int w,int h,String say) {
        TextView t=words(board,name,x,y,w,52,36,title(a),LABEL);
        place(board,new Art(a,Mark.NEXT,SECOND),x+wide(t)+4,y+4,40,48);
        View v=place(board,new View(a),x-20,y-10,w+40,h);
        a.tap(v,say,a::history);
        v.setForeground(new RippleDrawable(ColorStateList.valueOf(0x1cffffff),null,shape(0xffffffff,28)));
    }

    private float label(Canvas c,String s,float x,float baseline,float size,int color,Typeface face,Paint.Align align,float max) {
        text.setColor(color);
        text.setTextSize(size);
        text.setTypeface(face);
        text.setLetterSpacing(size>=30?0:-.011f);             // big ones are numbers: their commas need the room
        text.setTextAlign(align);
        if(max>0 && text.measureText(s)>max)s=TextUtils.ellipsize(s,text,max,TextUtils.TruncateAt.END).toString();
        c.drawText(s,x,baseline,text);
        return text.measureText(s);
    }
    private float left(Canvas c,String s,float x,float y,float size,int color,Typeface face){return label(c,s,x,y,size,color,face,Paint.Align.LEFT,0);}
    private float centre(Canvas c,String s,float x,float y,float size,int color,Typeface face){return label(c,s,x,y,size,color,face,Paint.Align.CENTER,0);}
    private float right(Canvas c,String s,float x,float y,float size,int color,Typeface face){return label(c,s,x,y,size,color,face,Paint.Align.RIGHT,0);}
    /** A big number and in small letters what it counts. */
    private void figure(Canvas c,String n,String of,float x,float y,float max) {
        float w=left(c,n,x,y,60,LABEL,heavy(a));
        label(c,of,x+w+10,y,24,SECOND,medium(a),Paint.Align.LEFT,max-w-10);
    }
    private void bar(Canvas c,float x,float y,float w,float h,float r,int color) {
        paint.setColor(color);
        c.drawRoundRect(x,y,x+w,y+h,r,r,paint);
    }
    private void dot(Canvas c,float x,float y,float r,int color){paint.setColor(color);c.drawCircle(x,y,r,paint);}
    private void rule(Canvas c,float x,float y,float w){paint.setColor(LINE);c.drawRect(x,y,x+w,y+1,paint);}

    private void totals(Canvas c) {
        String[] n={numbers.format(stats.total),numbers.format(stats.streak),numbers.format(stats.workouts)};
        String[] of={"lb lifted",stats.streak==1?"week in a row":"weeks in a row",stats.workouts==1?"workout":"workouts"};
        for(int i=0;i<3;i++) {
            float x=SIDE+WIDE*(2*i+1)/6f;
            centre(c,n[i],x,50,46,LABEL,heavy(a));
            centre(c,of[i],x,88,22,SECOND,medium(a));
            if(i>0){paint.setColor(LINE);c.drawRect(SIDE+WIDE*i/3f,16,SIDE+WIDE*i/3f+1,88,paint);}
        }
    }

    private String compact(long n) {
        return n<10000 ? numbers.format(n) : numbers.format(Math.round(n/1000d))+"K";
    }
    /** How tall the bar of a week is. A week with anything in it can be seen. */
    static float reach(long week,long most,float whole) {
        return week<=0 || most<=0?0:Math.max(12,whole*week/most);
    }

    private void weekly(Canvas c) {
        figure(c,compact(stats.average)+" lb","a week, last 12 weeks",SIDE,122,WIDE);
        right(c,"26 weeks",1040,122,22,SECOND,medium(a));
        long most=stats.weeks[peak];
        int month=-1;
        float base=376,step=WIDE/26f;
        for(int i=0;i<26;i++) {
            Calendar start=date((int)(stats.monday-stats.today)+(i-25)*7);
            float x=SIDE+step*i,h=reach(stats.weeks[i],most,176);
            if(h==0)bar(c,x+5,base-6,step-10,6,3,RAISED);
            else bar(c,x+5,base-h,step-10,h,8,i==peak?accent:blend(GROUND,accent,.55f));
            if(start.get(Calendar.MONTH)!=month) {
                month=start.get(Calendar.MONTH);
                boolean room=i==0?start.get(Calendar.DAY_OF_MONTH)<15:x<1000;      // two names side by side cannot be read
                if(room)left(c,formatted(start,"MMM"),x+5,base+30,18,THIRD,medium(a));
            }
        }
        if(most==0)left(c,"Your first workout starts this chart.",SIDE,250,24,SECOND,medium(a));
        else centre(c,compact(most),Math.max(80,Math.min(SIDE+step*(peak+.5f),1000)),base-176-14,20,LABEL,semi(a));
    }

    private void power(Canvas c) {
        int first=-1,last=-1,max=0;
        for (int i=0;i<stats.watts.length;i++) {
            int w=stats.watts[i];
            if (w>0) {
                if (first<0) first=i;
                last=i;
                max=Math.max(max,w);
            }
        }
        if (last<0) {
            left(c,"—",SIDE,122,60,LABEL,heavy(a));
            left(c,"No power readings yet",SIDE,166,22,SECOND,medium(a));
            return;
        }
        int current=stats.watts[last],base=stats.watts[first];
        figure(c,current+" W","average",SIDE,122,480);
        String then=formatted(date((int)(stats.monday-stats.today)+(first-25)*7),"MMM");
        String change=current>base?"Up from ":current<base?"Down from ":"The same as ";
        left(c,first==last?"Latest measured week":change+base+" W in "+then,SIDE,166,22,SECOND,medium(a));
        float[] line=new float[2*(last+1)];
        float x=0,y=0;
        for (int i=0;i<=last;i++) {
            line[2*i]=x=SIDE+4+430f*i/(stats.watts.length-1);
            line[2*i+1]=y=392-180f*stats.watts[i]/max;
        }
        paint.setColor(accent);
        paint.setStrokeWidth(4);
        Shapes.line(c,paint,line,line.length);
        dot(c,x,y,8,accent);
        rule(c,SIDE,398,440);
        left(c,formatted(date(-175),"MMM"),SIDE,428,18,THIRD,medium(a));
        right(c,"Now",480,428,18,THIRD,medium(a));
    }

    private void newBests(Canvas c) {
        figure(c,numbers.format(stats.bestCount),"in 60 days",560,122,480);
        left(c,stats.records.isEmpty()?"Your heaviest sets show up here.":"Your heaviest sets ever",560,166,22,SECOND,medium(a));
        for (int i=0; i<Math.min(stats.records.size(),4);i++) {
            DashboardStats.Lift lift=stats.records.get(i);
            float y=226+i*58;
            if(i>0)rule(c,560,y-38,480);
            String more=lift.previous>0?"+"+(lift.best-lift.previous):"";
            float w=more.isEmpty()?0:right(c,more,1040,y,22,accent,semi(a))+12;
            w+=right(c,lift.best+" lb",1040-w,y,22,LABEL,semi(a));
            label(c,lift.name,560,y,22,LABEL,medium(a),Paint.Align.LEFT,480-w-16);
        }
    }

    private void topLifts(Canvas c) {
        if (stats.recent.isEmpty()) left(c,"Your saved sets show up here.",SIDE,104,24,SECOND,medium(a));
        for (int i=0; i<Math.min(stats.recent.size(),4);i++) {
            DashboardStats.Lift lift=stats.recent.get(i);
            float top=72+i*92;
            if(i>0)rule(c,SIDE,top,WIDE);
            int n=lift.samples.size();
            label(c,lift.name,SIDE,top+42,26,LABEL,semi(a),Paint.Align.LEFT,500);
            left(c,"Best "+lift.best+" lb",SIDE,top+72,21,SECOND,medium(a));
            right(c,lift.samples.get(n-1)+" lb",1040,top+58,34,LABEL,heavy(a));
            int count=Math.min(n,20);
            int min=lift.best;
            for (int j=n-count;j<n;j++) min=Math.min(min,lift.samples.get(j));
            float[] line=new float[2*count];
            float y=0;
            for (int j=0;j<count;j++) {
                line[2*j]=580+(count==1 ? 260 : j*260f/(count-1));
                line[2*j+1]=y=top+24+44f*(lift.best-lift.samples.get(n-count+j))/Math.max(1,lift.best-min);
            }
            paint.setStrokeWidth(4);
            paint.setColor(accent);
            Shapes.line(c,paint,line,line.length);
            dot(c,840,y,7,accent);
        }
    }

    private void consistency(Canvas c) {
        right(c,stats.activeDays+(stats.activeDays==1?" day":" days")+" of the last 30",1040,38,22,SECOND,medium(a));
        long max=1;
        for (long amount : stats.daily.values()) max=Math.max(max,amount);
        float step=(WIDE-40)/26f;
        for (int day=0;day<7;day++) {
            float y=76+step*day;
            if ((day&1)==0) left(c,"MTWTFSS".substring(day,day+1),SIDE,y+23,18,THIRD,medium(a));
            for (int week=0;week<26;week++) {
                long key=stats.monday+(week-25)*7+day;
                if (key>stats.today) break;
                Long load=stats.daily.get(key);
                bar(c,SIDE+40+week*step,y,step-6,step-6,9,load==null ? FILL : blend(FILL,accent,.5f+.5f*load/max));
            }
        }
    }

    static int blend(int a, int b, float fraction) {
        float f=1-fraction;
        return android.graphics.Color.rgb((int)(((a>>16)&255)*f+((b>>16)&255)*fraction),
                (int)(((a>>8)&255)*f+((b>>8)&255)*fraction), (int)((a&255)*f+(b&255)*fraction));
    }

}
