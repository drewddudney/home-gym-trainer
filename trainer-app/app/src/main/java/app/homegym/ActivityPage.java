package app.homegym;

import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

import app.homegym.Model.Record;

import static app.homegym.GymScreen.*;

/** The list of "Your Activity": workouts by week with the pounds of each week. */
final class ActivityPage {
    interface Words {
        int owner(Record r);
        /** Who, how and where it is kept, "" for an ordinary saved workout. */
        String more(Record r);
        void open(Record r);
    }
    /** A week's heading (record null) or one workout. */
    static final class Line {
        final String title,when;
        final long pounds;
        final Record record;
        Line(String title,String when,long pounds,Record record){this.title=title;this.when=when;this.pounds=pounds;this.record=record;}
    }
    private ActivityPage(){}

    /** rows: newest first. */
    static List<Line> lines(List<Record> rows,Words words,Calendar now) {
        List<Line> out=new ArrayList<>();
        Calendar c=(Calendar)now.clone();
        long today=DashboardStats.day(now),monday=today-(now.get(Calendar.DAY_OF_WEEK)+5)%7,week=Long.MAX_VALUE,sum=0;
        int head=0;
        for(Record r:rows) {
            c.setTimeInMillis(r.startedMs);
            long day=DashboardStats.day(c),start=day-(c.get(Calendar.DAY_OF_WEEK)+5)%7;
            if(start!=week) {
                if(week!=Long.MAX_VALUE)out.set(head,new Line(name(week,monday,now),"",sum,null));
                week=start;sum=0;head=out.size();
                out.add(null);
            }
            int owner=words.owner(r);
            sum+=owner<0?0:r.volume(owner);
            boolean near=today-day<5 && day<=today;
            SimpleDateFormat f=new SimpleDateFormat(near?"EEE 'at' hh:mm a":c.get(Calendar.YEAR)==now.get(Calendar.YEAR)?"MMM d 'at' hh:mm a":"MMM d, yyyy 'at' hh:mm a",Locale.US);
            f.setTimeZone(now.getTimeZone());
            out.add(new Line(r.plan.name,f.format(c.getTime()),0,r));
        }
        if(week!=Long.MAX_VALUE)out.set(head,new Line(name(week,monday,now),"",sum,null));
        return out;
    }
    private static String name(long week,long monday,Calendar now) {
        if(week==monday)return "This Week";
        Calendar a=Calendar.getInstance(TimeZone.getTimeZone("UTC")),b=Calendar.getInstance(TimeZone.getTimeZone("UTC"));
        a.setTimeInMillis(week*86400000L);b.setTimeInMillis((week+6)*86400000L);
        SimpleDateFormat full=new SimpleDateFormat("MMM d",Locale.US),day=new SimpleDateFormat("d",Locale.US);
        full.setTimeZone(a.getTimeZone());day.setTimeZone(a.getTimeZone());
        String s=full.format(a.getTime())+" - "+(a.get(Calendar.MONTH)==b.get(Calendar.MONTH)?day:full).format(b.getTime());
        return b.get(Calendar.YEAR)==now.get(Calendar.YEAR)?s:s+", "+b.get(Calendar.YEAR);
    }

    /** What a workout lifted on this trainer says next to its time; nothing when it is simply saved. */
    static String kept(Record r) {
        LiftHistory.Done d=LiftHistory.known(LiftHistory.activity(r));
        if(d==null)return "";
        String t=d.status==LiftStore.Status.SENT?"":d.status==LiftStore.Status.REFUSED?"Not accepted":"Saved here";
        return !d.simulated?t:t.isEmpty()?"Simulated weight":"Simulated weight  •  "+t;
    }

    static ListView place(MainActivity a,FrameLayout stage,List<Record> rows,Words words) {
        List<Line> lines=lines(rows,words,Calendar.getInstance());
        ListView list=GymScreen.place(stage,new ListView(a),0,176,1080,1744);
        list.setTag("workoutHistory");
        list.setDivider(null);
        list.setSelector(new android.graphics.drawable.ColorDrawable(0));
        list.setVerticalScrollBarEnabled(false);
        list.setOverScrollMode(ListView.OVER_SCROLL_NEVER);
        list.setPadding(0,0,0,80);
        list.setClipToPadding(false);
        list.setAdapter(new BaseAdapter() {
            public int getCount(){return lines.size();}
            public Line getItem(int i){return lines.get(i);}
            public long getItemId(int i){return i;}
            public int getViewTypeCount(){return 2;}
            public int getItemViewType(int i){return lines.get(i).record==null?0:1;}
            public boolean areAllItemsEnabled(){return false;}
            public boolean isEnabled(int i){return lines.get(i).record!=null;}
            public View getView(int i,View old,ViewGroup parent) {
                Line l=lines.get(i);
                if(l.record==null) {
                    Week v=old==null?new Week(a):(Week)old.getTag();
                    v.name.setText(l.title.replace(" - "," – "));
                    v.pounds.setText(l.pounds>0?LiftSummary.lb(LiftSummary.pounds(l.pounds)):"");
                    return v.cell;
                }
                Row v=old==null?new Row(a):(Row)old.getTag();
                v.show(l,words,i>0 && lines.get(i-1).record!=null);
                return v.cell;
            }
        });
        list.setOnItemClickListener((p,v,i,id)->{if(lines.get(i).record!=null)words.open(lines.get(i).record);});
        return list;
    }
    private static FrameLayout cell(MainActivity a,Object holder,int high) {
        FrameLayout cell=new FrameLayout(a);
        cell.setLayoutParams(new AbsListView.LayoutParams(1080,high));
        cell.setTag(holder);
        return cell;
    }
    private static final class Week {
        final FrameLayout cell;
        final TextView name,pounds;
        Week(MainActivity a) {
            cell=cell(a,this,126);
            name=Look.words(cell,"",Look.SIDE,48,640,52,36,Look.title(a),WHITE);
            pounds=Look.right(cell,"",690,52,350,48,24,Look.medium(a),Look.SECOND);
        }
    }
    /** The day, what was lifted, when and how long, and how much it came to. */
    private static final class Row {
        final FrameLayout cell;
        private final TextView week,day,name,when,pounds;
        private final View line;
        private final SimpleDateFormat weekday=new SimpleDateFormat("EEE",Locale.US),number=new SimpleDateFormat("d",Locale.US),time=new SimpleDateFormat("h:mm a",Locale.US);
        Row(MainActivity a) {
            cell=cell(a,this,112);
            week=Look.middle(cell,"",Look.SIDE-6,22,72,28,20,Look.medium(a),Look.SECOND);
            day=Look.middle(cell,"",Look.SIDE-6,50,72,40,30,Look.semi(a),WHITE);
            name=Look.words(cell,"",140,20,640,38,27,Look.semi(a),WHITE);
            when=Look.words(cell,"",140,59,640,32,22,Look.medium(a),Look.SECOND);
            pounds=Look.right(cell,"",780,36,210,42,30,Look.heavy(a),WHITE);
            GymScreen.place(cell,new Look.Art(a,Look.Mark.NEXT,Look.THIRD,.9f),1000,37,40,40);
            line=Look.line(cell,140,0,900);
            cell.setForeground(new android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x1cffffff),null,Look.shape(WHITE,0)));
        }
        void show(Line l,Words words,boolean below) {
            java.util.Date began=new java.util.Date(l.record.startedMs);
            String more=Look.dots(words.more(l.record)),length=LiftSummary.span(HistoryProjection.elapsed(l.record));
            int owner=words.owner(l.record);
            long lb=owner<0?0:l.record.volume(owner);
            week.setText(weekday.format(began));
            day.setText(number.format(began));
            name.setText(l.title);
            when.setText(Look.dots(time.format(began)+" · "+length,more));
            pounds.setText(lb>0?LiftSummary.unit(LiftSummary.lb(LiftSummary.pounds(lb))):"");
            line.setVisibility(below?View.VISIBLE:View.INVISIBLE);
            cell.setContentDescription(l.title+", "+l.when+", "+length+(more.isEmpty()?"":", "+more));
        }
    }
}
