package app.homegym;

import android.view.View;
import android.widget.FrameLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static app.homegym.GymScreen.*;

/** Every program the home server offers, with the filters that mean something for them. */
final class ProgramList extends FrameLayout {
    private static final int MORE=24;
    private final MainActivity a;
    private final Household.Member who;
    private final ScrollView scroll;
    private final FrameLayout body;
    private final Runnable changed=this::load;
    private final Map<Programs.Filter,Set<String>> marked;
    private Programs.Shelf shelf;
    private boolean offline,choosing;
    private int turn,shown=MORE,wanted;

    static void open(MainActivity a,boolean filters){open(a,filters,new EnumMap<>(Programs.Filter.class),0);}
    private static void open(MainActivity a,boolean filters,Map<Programs.Filter,Set<String>> marked,int top) {
        ProgramList page=new ProgramList(a,filters,marked,top);
        a.reset(page::back);
        place(a.stage,page,0,0,1080,1920);
        a.clock();
    }
    private ProgramList(MainActivity a,boolean filters,Map<Programs.Filter,Set<String>> marked,int top) {
        super(a);
        this.a=a;this.marked=marked;
        who=a.primary;choosing=filters;wanted=top;
        setBackgroundColor(Look.GROUND);
        scroll=place(this,new ScrollView(a),0,160,1080,1760);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(OVER_SCROLL_NEVER);
        body=new FrameLayout(a);
        scroll.addView(body,new ScrollView.LayoutParams(1080,LayoutParams.WRAP_CONTENT));
        render();
    }
    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        ProgramDesk.watch(changed);
        load();
    }
    @Override protected void onDetachedFromWindow() {
        ProgramDesk.unwatch(changed);
        turn++;
        super.onDetachedFromWindow();
    }
    private void back() {
        if(choosing){choosing=false;render();}
        else a.choosePlan();
    }
    private void load() {
        int now=++turn;
        ProgramDesk.shelf(who,(kept,why)->{
            if(now!=turn)return;
            offline=why!=null;
            shelf=kept==null?null:Programs.shelf(kept);
            render();
        });
    }
    private int marks() {
        int n=0;
        for(Set<String> s:marked.values())n+=s.size();
        return n;
    }
    private void render() {
        for(int i=getChildCount()-1;i>=0;i--)if(getChildAt(i)!=scroll)removeViewAt(i);
        body.removeAllViews();
        Look.round(a,this,Look.Mark.BACK,Look.SIDE,74,64,"Back",()->a.back.run());
        Look.words(this,choosing?"Filters":"All Programs",124,66,560,80,52,Look.heavy(a),WHITE);
        List<Programs.Card> found=shelf==null?java.util.Collections.<Programs.Card>emptyList():Programs.filter(shelf.all,marked);
        int marks=marks();
        if(shelf!=null && !shelf.all.isEmpty())
            Look.button(a,this,choosing?"Show "+found.size()+(found.size()==1?" Program":" Programs"):marks==0?"Filters":"Filters · "+marks,
                    choosing?740:840,74,choosing?300:200,64,choosing || marks>0?a.accent():Look.FILL,()->{choosing=!choosing;shown=MORE;render();});
        int y=20;
        String age=ProgramShelf.age(offline,shelf==null?0:shelf.at);
        if(!age.isEmpty()){y+=Look.tall(Look.lines(body,age,Look.SIDE,y,Look.WIDE,3,24,Look.medium(a),Look.WARN))+24;}
        if(shelf==null)Look.words(body,offline?"":"Loading programs…",Look.SIDE,y,Look.WIDE,70,26,Look.medium(a),Look.SECOND);
        else if(choosing)y=choices(y);
        else if(found.isEmpty())Look.lines(body,marks>0?"No program has all of this. Take a filter away.":ProgramShelf.NONE,Look.SIDE,y,Look.WIDE,3,26,Look.medium(a),Look.SECOND);
        else {
            for(int i=0;i<found.size() && i<shown;i++) {
                Programs.Card c=found.get(i);
                ProgramShelf.card(a,body,c,Look.SIDE+510*(i%2),y+(ProgramShelf.HIGH+26)*(i/2),490,shelf.run!=null && shelf.run.program.equals(c.id),
                        ()->{int top=scroll.getScrollY();ProgramPage.open(a,c.id,0,()->open(a,false,marked,top));});
            }
            y+=(ProgramShelf.HIGH+26)*((Math.min(found.size(),shown)+1)/2);
            if(found.size()>shown)Look.button(a,body,"Show More",400,y+10,280,72,Look.FILL,()->{shown+=MORE;render();});
        }
        a.tile(body,0,y+100,1,60,0,0);
        if(wanted>0 && shelf!=null){int top=wanted;wanted=0;scroll.post(()->scroll.scrollTo(0,top));}
    }
    private int choices(int y) {
        for(Map.Entry<Programs.Filter,List<String>> group:Programs.choices(shelf.all).entrySet()) {
            Look.words(body,group.getKey().title,Look.SIDE,y,Look.WIDE,44,28,Look.title(a),WHITE);
            y+=62;
            int x=Look.SIDE;
            Set<String> on=marked.get(group.getKey());
            for(String value:group.getValue()) {
                boolean set=on!=null && on.contains(value);
                TextView t=Look.middle(body,value,x,y,100,60,23,Look.medium(a),set?Look.GROUND:WHITE);
                int w=Math.min(Look.WIDE,52+Look.wide(t));
                if(x+w>1040 && x>Look.SIDE){x=Look.SIDE;y+=74;}
                FrameLayout.LayoutParams at=(FrameLayout.LayoutParams)t.getLayoutParams();
                at.leftMargin=x;at.topMargin=y;at.width=w;
                t.setBackground(Look.shape(set?WHITE:Look.FILL,30));
                t.setSelected(set);
                Look.tap(a,t,value,30,()->{
                    Set<String> all=marked.get(group.getKey());
                    if(all==null)marked.put(group.getKey(),all=new HashSet<>());
                    if(!all.remove(value))all.add(value);
                    render();
                });
                x+=w+12;
            }
            y+=100;
        }
        if(marks()>0){Look.button(a,body,"Clear Filters",Look.SIDE,y+10,240,64,Look.FILL,()->{marked.clear();render();});y+=80;}
        return y;
    }
}
