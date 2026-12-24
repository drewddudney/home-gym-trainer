package app.homegym;

import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ListView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeMap;

import app.homegym.MovementPage.Card;
import static app.homegym.GymScreen.place;

/** What "All Movements" and the page of the workout builder to add some have in common: filters side by side, and pictures by family. */
abstract class MovementGrid extends FrameLayout {
    final MainActivity a;
    final List<Card> all;
    private final TextView none,clear;
    private final HorizontalScrollView bar;
    private final FrameLayout tray;
    private final ListView list;
    private final List<Object> rows=new ArrayList<>();         // String = heading, Card[] = up to five of them
    private final List<Set<String>> chosen=new ArrayList<>();
    private int open=-1;                                       // the filter that shows its values, -1 = none
    private static final int SEARCH=172,BAR=264,ACROSS=5,EACH=184,GAP=20;
    final BaseAdapter adapter=new BaseAdapter() {
        @Override public int getCount(){return rows.size();}
        @Override public Object getItem(int i){return rows.get(i);}
        @Override public long getItemId(int i){return i;}
        @Override public boolean areAllItemsEnabled(){return false;}
        @Override public boolean isEnabled(int i){return false;}
        @Override public View getView(int i,View old,ViewGroup parent) {
            FrameLayout row=old==null?new FrameLayout(a):(FrameLayout)old;
            row.removeAllViews();
            Object what=rows.get(i);
            int h=70;
            if(what instanceof String)Look.words(row,(String)what,Look.SIDE,i==0?4:12,Look.WIDE,44,30,Look.title(a),Look.LABEL);
            else {
                Card[] some=(Card[])what;
                for(int k=0;k<ACROSS;k++)if(some[k]!=null) {
                    Card c=some[k];
                    FrameLayout card=MovementPage.card(a,row,c,Look.SIDE+(EACH+GAP)*k,0,EACH,!badge(c).isEmpty(),badge(c),c.tag(),()->tap(c));
                    if(!badge(c).isEmpty())card.setContentDescription(c.name+", chosen");
                    h=Math.max(h,card.getLayoutParams().height);
                }
                h+=22;
            }
            row.setLayoutParams(new AbsListView.LayoutParams(1080,h));
            return row;
        }
    };

    MovementGrid(MainActivity a,List<Card> all,String title,String back,Runnable leave) {
        super(a);
        this.a=a;this.all=all;
        for(String[] f:MovementList.FILTERS)chosen.add(new HashSet<>());
        setBackgroundColor(Look.GROUND);
        LiftSheet.shield(this);
        list=place(this,new ListView(a),0,0,1080,0);
        list.setDivider(null);list.setSelector(android.R.color.transparent);list.setVerticalScrollBarEnabled(false);
        list.setOverScrollMode(OVER_SCROLL_NEVER);
        list.setPadding(0,0,0,150);list.setClipToPadding(false);
        none=Look.middle(this,"No movement fits. Clear a filter or the search.",Look.SIDE,760,Look.WIDE,60,24,Look.medium(a),Look.SECOND);
        Look.fade(this,1720,200,false,Look.GROUND);
        Look.round(a,this,Look.Mark.BACK,Look.SIDE,74,64,back,leave);
        Look.words(this,title,124,66,690,80,52,Look.heavy(a),Look.LABEL);
        clear=Look.button(a,this,"Clear Filters",840,74,200,64,Look.FILL,()->{for(Set<String> s:chosen)s.clear();filters();sift();});
        clear.setContentDescription("Clear filters");
        bar=place(this,new HorizontalScrollView(a),0,BAR,1080,56);
        bar.setHorizontalScrollBarEnabled(false);bar.setOverScrollMode(OVER_SCROLL_NEVER);
        tray=place(this,new FrameLayout(a),Look.SIDE,BAR+68,Look.WIDE,0);
        tray.setBackground(Look.shape(Look.FILL,28));
    }
    /** The words of the search. */
    abstract String search();
    /** A number or a tick in the corner of a chosen movement, "" = not chosen. */
    abstract String badge(Card c);
    abstract void tap(Card c);
    /** Something other than the search is touched. */
    void touched(){}

    /** The field to search in, without its words. */
    final FrameLayout field() {
        FrameLayout box=Look.box(this,Look.SIDE,SEARCH,Look.WIDE,72,Look.FILL,36);
        place(box,new CustomBuilder.Sign(a,CustomBuilder.Sign.FIND,Look.SECOND),18,12,48,48);
        return box;
    }
    final void onScroll(Runnable begins) {
        list.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override public void onScrollStateChanged(AbsListView v,int state){if(state==SCROLL_STATE_TOUCH_SCROLL)begins.run();}
            @Override public void onScroll(AbsListView v,int first,int seen,int total){}
        });
    }

    /** The filters side by side; the open one shows its values below in a tray, and the list makes room for it. */
    final void filters() {
        FrameLayout row=new FrameLayout(a);
        tray.removeAllViews();
        boolean any=false;
        int x=Look.SIDE,high=0;
        for(int f=0;f<MovementList.FILTERS.length;f++) {
            int at=f,n=chosen.get(f).size();
            String[] filter=MovementList.FILTERS[f];
            any|=n>0;
            x+=12+chip(row,(f==5?"Level":CustomDraft.word(filter[0]))+(n>0?" · "+n:""),x,0,56,n>0?Look.LABEL:open==f?Look.THUMB:Look.FILL,
                    filter[0].toLowerCase(Locale.US)+(open==f?", hide":", show"),()->{open=open==at?-1:at;touched();filters();}).width;
            if(open!=f)continue;
            int left=16,y=16;
            for(int i=1;i<filter.length;i+=2) {
                String value=filter[i];
                boolean on=chosen.get(f).contains(value);
                LayoutParams p=chip(tray,filter[i+1],left,y,52,on?Look.LABEL:Look.RAISED,filter[i+1]+(on?", on":", off"),()->{
                    if(!chosen.get(at).remove(value))chosen.get(at).add(value);
                    touched();filters();sift();
                });
                if(left+p.width>Look.WIDE-16){p.leftMargin=left=16;p.topMargin=y+=64;}
                left+=12+p.width;
            }
            high=y+52+16;
        }
        int was=bar.getScrollX(),whole=Math.max(1080,x-12+Look.SIDE);
        bar.removeAllViews();
        row.setMinimumWidth(whole);
        bar.addView(row,new HorizontalScrollView.LayoutParams(whole,56));
        bar.post(()->bar.scrollTo(was,0));
        clear.setVisibility(any?VISIBLE:GONE);
        tray.setVisibility(high>0?VISIBLE:GONE);
        tray.getLayoutParams().height=high;
        LayoutParams p=(LayoutParams)list.getLayoutParams();
        p.topMargin=BAR+56+(high>0?high+12:0)+20;p.height=1920-p.topMargin;
        list.requestLayout();
    }
    private LayoutParams chip(FrameLayout row,String name,int x,int y,int h,int fill,String label,Runnable r) {
        TextView t=Look.middle(row,name,x,y,100,h,22,Look.medium(a),fill==Look.LABEL?Look.GROUND:Look.LABEL);
        t.getLayoutParams().width=Look.wide(t)+42;
        t.setBackground(Look.shape(fill,h/2));
        t.setSelected(fill==Look.LABEL);
        Look.tap(a,t,label,h/2,r);
        return (LayoutParams)t.getLayoutParams();
    }

    void sift() {
        rows.clear();
        TreeMap<String,List<Card>> groups=new TreeMap<>((x,y)->x.equals(y)?0:x.equals("ISOLATED")?-1:y.equals("ISOLATED")?1:x.compareTo(y));
        for(Card c:all)if(MovementList.fits(c,search(),chosen)) {
            String family=c.about==null || c.about.isNull("familyDisplay")?"":c.about.optString("familyDisplay");
            if(family.isEmpty())family="MORE";
            if(!groups.containsKey(family))groups.put(family,new ArrayList<>());
            groups.get(family).add(c);
        }
        for(String family:groups.keySet()) {
            rows.add(CustomDraft.word(family));
            List<Card> cards=groups.get(family);
            for(int i=0;i<cards.size();i+=ACROSS)rows.add(Arrays.copyOf(cards.subList(i,Math.min(i+ACROSS,cards.size())).toArray(new Card[0]),ACROSS));
        }
        none.setVisibility(rows.isEmpty()?VISIBLE:GONE);
        adapter.notifyDataSetChanged();
    }
    /** When the page is whole. */
    final void ready(){list.setAdapter(adapter);filters();sift();}
}
