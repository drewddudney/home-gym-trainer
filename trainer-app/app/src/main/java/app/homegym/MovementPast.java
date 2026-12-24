package app.homegym;

import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.ListView;
import android.widget.TextView;
import java.text.NumberFormat;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import app.homegym.Model.Entry;
import app.homegym.Model.Record;
import static app.homegym.GymScreen.place;

/** What one person did with a movement so far: records, coaching cues, workouts. The History tab of the workout page and of the
 *  page to replace a movement. */
final class MovementPast extends FrameLayout {
    private static final ExecutorService REQUESTS=Executors.newSingleThreadExecutor();
    private final MainActivity a;
    private final Household.Member who;
    private final String movement,name;
    private final SimpleDateFormat date=new SimpleDateFormat("MMM d, yyyy",Locale.US);
    private final NumberFormat numbers=NumberFormat.getInstance(Locale.US);
    private Future<?> request;
    private MovementHistory archive;
    private boolean offline;

    MovementPast(MainActivity a,Household.Member who,String movement,String name) {
        super(a);
        this.a=a;this.who=who;this.movement=movement;this.name=name;
        setBackgroundColor(Look.GROUND);
        refresh();
    }
    @Override protected void onDetachedFromWindow() {
        if(request!=null){request.cancel(true);request=null;}
        super.onDetachedFromWindow();
    }

    private static final class Workout {
        final long when;
        final List<Entry> sets=new ArrayList<>();
        long volume;
        boolean measured=true;
        Workout(long when){this.when=when;}
    }

    private void refresh() {
        removeAllViews();
        if(archive!=null){showArchive();return;}
        if(offline){savedHistory();return;}
        Look.middle(this,"Loading history…",Look.SIDE,843,Look.WIDE,64,24,Look.medium(a),Look.SECOND);
        if(request!=null)return;
        request=REQUESTS.submit(()->{
            MovementHistory result=null;
            try {result=MovementHistory.read(who,movement);}
            catch(Exception unavailable){ /* Keep this person's saved rep details available. */ }
            final MovementHistory loaded=result;
            a.runOnUiThread(()->{
                if(!isAttachedToWindow() || a.isFinishing() || a.isDestroyed())return;
                request=null;
                archive=loaded;
                offline=loaded==null;
                refresh();
            });
        });
    }

    private void showArchive() {
        if(archive.workouts.isEmpty() && archive.strength==null && archive.power==null && archive.volume==null) {
            nothing("No history yet","Your sets of "+name+" show up here.");
            return;
        }
        ListView list=list();
        final List<MovementHistory.Workout> workouts=archive.workouts;
        list.addHeaderView(recordsHeader(),null,false);
        list.setAdapter(new BaseAdapter() {
            public int getCount(){return workouts.size();}
            public MovementHistory.Workout getItem(int i){return workouts.get(i);}
            public long getItemId(int i){return i;}
            public boolean isEnabled(int i){return false;}
            public boolean areAllItemsEnabled(){return false;}
            public View getView(int index,View recycled,ViewGroup parent) {
                FrameLayout row=recycled==null?new FrameLayout(a):(FrameLayout)recycled;
                row.removeAllViews();
                workout(row,getItem(index));
                return row;
            }
        });
        edges();
    }
    private ListView list() {
        ListView list=place(this,new ListView(a),0,0,1080,1920);
        list.setDivider(null);
        list.setSelector(new android.graphics.drawable.ColorDrawable(0));
        list.setVerticalScrollBarEnabled(false);
        list.setOverScrollMode(OVER_SCROLL_NEVER);
        list.setPadding(0,0,0,170);
        list.setClipToPadding(false);
        return list;
    }
    /** What is scrolled goes out under the buttons above and below. */
    private void edges() {
        for(int i=0;i<2;i++)Look.fade(this,0,190,true,Look.GROUND);    // twice: numbers show through the glass of the buttons
        Look.fade(this,1720,200,false,Look.GROUND);
    }
    private void nothing(String title,String about) {
        Look.middle(this,title,Look.SIDE,800,Look.WIDE,60,36,Look.title(a),Look.LABEL);
        Look.fit(Look.middle(this,about,Look.SIDE,864,Look.WIDE,44,24,Look.medium(a),Look.SECOND),Look.WIDE,24,.8f);
    }
    private int title(FrameLayout top) {
        TextView t=Look.lines(top,name,Look.SIDE,176,Look.WIDE,2,52,Look.heavy(a),Look.LABEL);
        t.setLineSpacing(2,1);
        return 176+Look.tall(t);
    }

    private FrameLayout recordsHeader() {
        FrameLayout top=new FrameLayout(a);
        int y=title(top)+34;
        int all=(archive.strength==null?0:1)+(archive.power==null?0:1)+(archive.volume==null?0:1);
        if(all>0) {
            int w=Look.WIDE/all,at=0,high=0;
            if(archive.strength!=null) {
                MovementHistory.Lift best=archive.strengthSet;
                int reps=best==null?0:best.each>0?best.each:best.reps;
                record(top,Look.SIDE+w*at++,y,w,"One-rep max",archive.strength,"lb",best==null?"":best.weight+" lb × "+reps+(best.each>0?" per side":""));
                high=best==null?0:28;
            }
            if(archive.power!=null)record(top,Look.SIDE+w*at++,y,w,"Power",archive.power,"W","");
            if(archive.volume!=null)record(top,Look.SIDE+w*at++,y,w,"Volume",archive.volume,"lb","");
            for(int i=1;i<all;i++)place(top,new View(a),Look.SIDE+w*i,y+10,1,104+high).setBackgroundColor(Look.LINE);
            y+=124+high;
        }
        if(!archive.cues.isEmpty()) {
            y+=44;
            Look.words(top,"Coaching Cues",Look.SIDE,y,Look.WIDE,50,32,Look.title(a),Look.LABEL);
            y+=60;
            for(int i=0;i<archive.cues.size();i++) {
                MovementHistory.Cue cue=archive.cues.get(i);
                if(i>0)Look.line(top,Look.SIDE,y,Look.WIDE);
                TextView text=Look.lines(top,cue.text,Look.SIDE,y+18,680,2,24,Look.medium(a),Look.LABEL);
                int h=Math.max(66,Look.tall(text)+36);
                Look.right(top,Look.dots(cue.count+(cue.count==1?" time":" times"),date.format(new Date(cue.latest))),740,y,300,h,20,Look.medium(a),Look.SECOND);
                y+=h;
            }
        }
        if(!archive.workouts.isEmpty()) {
            y+=44;
            Look.words(top,"Workouts",Look.SIDE,y,Look.WIDE,50,32,Look.title(a),Look.LABEL);
            y+=62;
        }
        top.setMinimumHeight(y);
        return top;
    }
    private void record(FrameLayout top,int x,int y,int w,String what,MovementHistory.Peak peak,String unit,String set) {
        TextView value=Look.middle(top,"",x,y,w,58,46,Look.heavy(a),Look.LABEL);
        value.setText(MovementPage.amount(a,numbers.format(peak.value)+" "+unit,24));
        Look.middle(top,what,x,y+60,w,28,22,Look.medium(a),0xffc7c7cc);
        if(!set.isEmpty()){Look.middle(top,set,x,y+90,w,28,20,Look.medium(a),Look.SECOND);y+=28;}
        Look.middle(top,date.format(new Date(peak.when)),x,y+90,w,28,20,Look.medium(a),Look.SECOND);
    }

    private static final int SETS=304,EACH=148;            // where the sets of a workout begin, and how wide one is
    private void workout(FrameLayout row,MovementHistory.Workout w) {
        String kj=w.measuredWork && w.work>0?String.format(Locale.US,"%.1f kJ",(w.work/100)/10.0):"";
        day(row,w.when,w.measuredVolume?w.volume:0,kj);
        int y=18,awards=0;
        for(int i=0;i<w.sets.size();i++) {
            if(i>0 && i%5==0){y+=84+awards*28;awards=0;}
            MovementHistory.Lift set=w.sets.get(i);
            int x=SETS+EACH*(i%5);
            boolean load=set.weight>0 || set.level>0;
            String main=set.level>0?"Level "+set.level:set.weight>0?set.weight+" lb":set.reps>0?set.reps+" reps":set.seconds>0?set.seconds+" sec":"–";
            set(row,x,y,main,load && set.reps>0?(set.goal>0?set.reps+"/"+set.goal:set.reps+" reps")+(set.warmup?" warm-up":""):"",set.warmup || !load && set.reps<=0 && set.seconds<=0);
            for(int j=0;j<set.awards.size();j++)
                Look.words(row,set.awards.get(j),x,y+66+j*28,EACH-6,26,20,Look.semi(a),a.accent());
            awards=Math.max(awards,set.awards.size());
        }
        row.setMinimumHeight(Math.max(y+84+awards*28,kj.isEmpty()?0:130));
    }
    private void day(FrameLayout row,long when,long volume,String more) {
        Look.line(row,Look.SIDE,0,Look.WIDE);
        Look.words(row,date.format(new Date(when)),Look.SIDE,18,250,34,24,Look.semi(a),Look.LABEL);
        int y=54;
        for(String s:new String[]{volume>0?numbers.format(volume)+" lb":"",more})if(!s.isEmpty()){Look.words(row,s,Look.SIDE,y,250,28,20,Look.medium(a),Look.SECOND);y+=28;}
    }
    /** quiet: a set to warm up with, or none. */
    private void set(FrameLayout row,int x,int y,String main,String below,boolean quiet) {
        TextView t=Look.words(row,"",x,y,EACH-6,36,28,Look.semi(a),quiet?Look.SECOND:Look.LABEL);
        t.setText(MovementPage.amount(a,main,20));
        Look.words(row,below,x,y+38,EACH-2,28,20,Look.medium(a),Look.SECOND);
    }

    private void savedHistory() {
        List<Workout> days=new ArrayList<>();
        int heaviest=0;
        long volume=0;
        for(Record r:who.records) {
            if(!r.complete() || !r.id.startsWith("pi:"+who.uid+":") ||
                    r.owners.length!=1 || !who.name.equals(r.owners[0]))continue;
            Workout w=new Workout(r.startedMs);
            for(Entry e:r.entries) {
                if(e.owner!=0 || !movement.equals(r.plan.moves[e.move].movementId))continue;
                if(e.reps<=0)continue;
                w.sets.add(e);
                if(e.volume<0)w.measured=false;
                else w.volume+=e.volume;
                heaviest=Math.max(heaviest,e.weight);
            }
            if(w.sets.isEmpty())continue;
            if(w.measured)volume=Math.max(volume,w.volume);
            days.add(w);
        }
        FrameLayout top=new FrameLayout(a);
        int y=title(top)+12;
        Look.fit(Look.words(top,"The home server is away. These sets are saved on this trainer"+(a.bar(new Model.Move(name,1,1,0,movement,""))?", in pounds per arm.":"."),
                Look.SIDE,y,820,40,22,Look.medium(a),Look.SECOND),820,22,.8f);
        Look.button(a,top,"Retry",890,y-10,150,60,Look.FILL,()->{offline=false;refresh();});
        y+=74;
        if(days.isEmpty()) {
            place(this,top,0,0,1080,1920);
            nothing("No saved sets","There are none of "+name+" on this trainer yet.");
            return;
        }
        int all=(heaviest>0?1:0)+(volume>0?1:0),w=all==0?0:Look.WIDE/all;
        if(heaviest>0)stat(top,Look.SIDE,y,w,"Heaviest weight",heaviest);
        if(volume>0)stat(top,Look.SIDE+(all-1)*w,y,w,"Highest volume",volume);
        if(all==2)place(top,new View(a),Look.SIDE+w,y+10,1,72).setBackgroundColor(Look.LINE);
        if(all>0)y+=128;
        Look.words(top,"Workouts",Look.SIDE,y,Look.WIDE,50,32,Look.title(a),Look.LABEL);
        top.setMinimumHeight(y+62);
        ListView list=list();
        list.addHeaderView(top,null,false);
        list.setAdapter(new BaseAdapter() {
            public int getCount(){return days.size();}
            public Workout getItem(int index){return days.get(index);}
            public long getItemId(int index){return index;}
            public boolean isEnabled(int index){return false;}
            public boolean areAllItemsEnabled(){return false;}
            public View getView(int index,View recycled,ViewGroup parent) {
                Workout w=getItem(index);
                FrameLayout row=recycled==null?new FrameLayout(a):(FrameLayout)recycled;
                row.removeAllViews();
                day(row,w.when,w.measured?w.volume:0,"");
                for(int i=0;i<w.sets.size();i++) {
                    Entry e=w.sets.get(i);
                    set(row,SETS+EACH*(i%5),18+84*(i/5),e.weight>0?e.weight+" lb":e.reps+" reps",e.weight>0?e.reps+" reps":"",false);
                }
                row.setMinimumHeight(18+84*((w.sets.size()+4)/5));
                return row;
            }
        });
        edges();
    }
    private void stat(FrameLayout top,int x,int y,int w,String what,long value) {
        Look.middle(top,"",x,y,w,58,46,Look.heavy(a),Look.LABEL).setText(MovementPage.amount(a,numbers.format(value)+" lb",24));
        Look.middle(top,what,x,y+60,w,28,22,Look.medium(a),0xffc7c7cc);
    }
}
