package app.homegym;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.text.SpannableString;
import android.text.TextPaint;
import android.text.style.MetricAffectingSpan;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import static app.homegym.GymScreen.place;

/** One movement over its demonstration: what may take its place, and what the lifter did with it before.
 *  The same page before a workout (MovementPreview) and during one (LiftSwap). A tap on a card shows that movement,
 *  only the button below changes the workout. */
abstract class MovementPage extends FrameLayout {
    /** A movement to choose. about: its row of the catalogue, null = unknown. */
    static final class Card {
        final String id,name,asset;
        final JSONObject about;
        final Object data;                             // what the page that made it needs to save it
        Card(String id,String name,String asset,JSONObject about,Object data){this.id=id;this.name=name;this.asset=asset;this.about=about;this.data=data;}
        /** Bar, Rope ... "" = handles or nothing, as on every second card. */
        String tag() {
            switch(accessory(about)) {
                case "StraightBar":return "Bar";
                case "Rope":return "Rope";
                case "AnkleStraps":return "Ankle straps";
                case "PilatesLoops":return "Loops";
                default:return "";
            }
        }
    }
    static String accessory(JSONObject about) {
        JSONObject info=about==null?null:about.optJSONObject("onMachineInfo");
        return info==null || info.isNull("accessory")?"":info.optString("accessory");
    }

    final MainActivity a;
    private final Household.Member who;
    private final Runnable close;
    private final FrameLayout front;
    Card plan,original;                                // what is planned now, and what the recipe says
    private Card shown;
    private List<Card> best;                           // null = still looking
    private View movie;
    private boolean history;
    private MovementList list;

    MovementPage(MainActivity a,Household.Member who,Card plan,Card original,Runnable close) {
        super(a);
        this.a=a;this.who=who;this.plan=shown=plan;this.original=original;this.close=close;
        setBackgroundColor(Look.GROUND);
        LiftSheet.shield(this);
        front=place(this,new FrameLayout(a),0,0,1080,1920);
        Look.round(a,this,Look.Mark.BACK,Look.SIDE,74,64,"Back to workout",this::back);
    }

    // ---- what differs

    abstract boolean replaceable();
    /** Every movement that could take the place, by name. Asked when the list opens. */
    abstract List<Card> all();
    abstract void save(Card c);
    /** Another tab beside the best matches, "" = none. Its content goes under it. */
    String extra(){return "";}
    void extra(FrameLayout front){}
    /** Left of the button at the end of the page: FOOT is its top, 88 its height, and 700 as far as it may go. */
    void foot(FrameLayout front){}
    String saveLabel(){return "Save Adjustments";}
    void info(){}
    boolean onExtra;

    // ---- the page

    /** Closes the list of all movements first. true = there was one. */
    boolean stepBack() {
        if(list==null)return false;
        removeView(list);list=null;
        front.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_AUTO);
        return true;
    }
    private void back(){if(!stepBack())close.run();}

    /** The matches are here. */
    void matches(List<Card> found){best=found;again();}
    /** The history knows nothing of the workout below and would only lose its place. */
    void again(){if(!history)refresh();}
    /** The same two movements with more to say about them. */
    void know(Card plan,Card original) {
        if(shown==this.plan)shown=plan;else if(shown==this.original)shown=original;
        this.plan=plan;this.original=original;
    }

    @Override protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if(visibility==VISIBLE && movie==null)film();else if(visibility!=VISIBLE)cut();
    }
    private void film() {
        cut();
        addView(movie=PiMedia.demo(a,new Model.Move(shown.name,1,1,0,shown.id,shown.asset),150,960),0,new LayoutParams(1080,1920));
    }
    private void cut(){if(movie!=null){PiMedia.stop(movie);removeView(movie);movie=null;}}
    @Override protected void onDetachedFromWindow(){cut();super.onDetachedFromWindow();}

    static final int FOOT=1800;
    private static final int TABS=1346,RAIL=1436;

    void refresh() {
        front.removeAllViews();
        if(history)place(front,new MovementPast(a,who,shown.id,shown.name),0,0,1080,1920);
        else movement();
        // The film is seen down to the name; from there on it is the black of the other pages.
        front.setBackground(history?null:new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x90000000,0x30000000,0,0,0,0,0x18000000,0x90000000,0xe8000000,0xff000000,0xff000000,0xff000000,0xff000000}));
        FrameLayout tabs=Look.segments(a,front,new String[]{replaceable()?"Replace":"Movement","History"},history?1:0,330,74,420,64,i->{
            if(history!=(i==1)){history=i==1;refresh();}
        });
        tabs.setBackground(Look.glass(32));
        if(replaceable())tabs.getChildAt(0).setContentDescription("Replacements");
        if(!history)foot(front);
        if(shown!=plan)
            Look.button(a,front,saveLabel(),720,FOOT,320,88,a.accent(),()->save(shown)).setContentDescription(saveLabel()+", "+shown.name);
    }

    private void movement() {
        String kit=kit(shown.about);
        TextView name=Look.lines(front,shown.name,Look.SIDE,0,Look.WIDE,2,58,Look.heavy(a),Look.LABEL);
        name.setLineSpacing(2,1);
        int end=TABS-34;
        if(!kit.isEmpty()) {
            Look.words(front,kit,Look.SIDE,end-38,Look.WIDE,38,25,Look.medium(a),0xffc7c7cc);
            end-=50;
        }
        String how=shown.about==null || shown.about.isNull("descriptionHow")?"":shown.about.optString("descriptionHow").trim();
        if(!how.isEmpty()) {                               // in words, too: a drawing does not say what to look out for
            TextView words=Look.lines(front,how,Look.SIDE,0,Look.WIDE,4,25,Look.medium(a),0xffe5e5ea);
            end-=Look.tall(words)+6;
            ((LayoutParams)words.getLayoutParams()).topMargin=end;
            end-=14;
        }
        ((LayoutParams)name.getLayoutParams()).topMargin=end-Look.tall(name);
        if(!replaceable()) {
            Look.words(front,extra(),Look.SIDE,TABS,Look.WIDE,60,32,Look.title(a),Look.LABEL);
            extra(front);
            return;
        }
        FrameLayout about=Look.box(front,976,74,64,64,0,0);
        about.setBackground(Look.glass(32));
        place(about,new CustomBuilder.Sign(a,CustomBuilder.Sign.ABOUT,Look.LABEL),0,0,64,64);
        Look.tap(a,about,"About replacing a movement",32,this::info);
        if(extra().isEmpty())Look.words(front,"Best Matches",Look.SIDE,TABS,600,60,32,Look.title(a),Look.LABEL);
        else Look.segments(a,front,new String[]{"Best Matches",extra()},onExtra?1:0,Look.SIDE,TABS,500,60,i->{if(onExtra!=(i==1)){onExtra=i==1;refresh();}});
        Look.button(a,front,"All Movements",780,TABS,260,60,Look.FILL,this::list);
        if(onExtra)extra(front);
        else cards(front);
    }
    /** What lies under the tabs and is swiped to the side. */
    static FrameLayout rail(MainActivity a,FrameLayout front,int width) {
        HorizontalScrollView scroll=place(front,new HorizontalScrollView(a),0,RAIL,1080,330);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setOverScrollMode(OVER_SCROLL_NEVER);
        FrameLayout rail=new FrameLayout(a);
        rail.setMinimumWidth(Math.max(1080,width));
        scroll.addView(rail,new HorizontalScrollView.LayoutParams(Math.max(1080,width),330));
        return rail;
    }

    /** The original first, then the best matches; a movement from the long list joins them. */
    private void cards(FrameLayout front) {
        List<Card> row=new ArrayList<>();
        row.add(original);
        if(!plan.id.equals(original.id))row.add(plan);
        if(best!=null)for(Card c:best)if(!has(row,c.id))row.add(c);
        if(!has(row,shown.id))row.add(1,shown);
        int step=210,after=Look.SIDE+step*row.size();
        FrameLayout rail=rail(a,front,after+Look.SIDE-20);
        for(int i=0;i<row.size();i++) {
            Card c=row.get(i);
            boolean first=c.id.equals(original.id),on=c.id.equals(shown.id);
            FrameLayout card=card(a,rail,c,Look.SIDE+step*i,0,190,on,on?"✓":"",first?"Original":c.tag(),on?null:pick(c));
            if(first)card.setContentDescription("Original, "+c.name);
        }
        if(best==null)Look.words(rail,"Looking for matches…",after+10,46,500,60,23,Look.medium(a),Look.SECOND);
        else if(row.size()==1)Look.words(rail,"No close matches. All movements has the rest.",after+10,46,760,60,23,Look.medium(a),Look.SECOND);
    }
    private static boolean has(List<Card> row,String id){for(Card c:row)if(c.id.equals(id))return true;return false;}
    private Runnable pick(Card c){return ()->show(c.id.equals(plan.id)?plan:c);}
    private void show(Card c) {
        if(c.id.equals(shown.id))return;
        shown=c;
        film();
        refresh();
    }

    /** A movement to tap: its picture and below it its name, also in the long lists. selected: it has a ring, and badge in its corner.
     *  As high as its words need, which stands in its layout. */
    static FrameLayout card(MainActivity a,FrameLayout parent,Card c,int x,int y,int w,boolean selected,String badge,String about,Runnable tap) {
        int high=w*9/10;
        FrameLayout card=place(parent,new FrameLayout(a),x,y,w,high),frame=Look.box(card,0,0,w,high,Look.FILL,24);
        frame.setClipToOutline(true);
        place(frame,picture(a,c),(w-high)/2,10,high,high-20);
        if(selected) {
            GradientDrawable ring=Look.shape(0,24);
            ring.setStroke(4,Look.LABEL);
            place(card,new View(a),0,0,w,high).setBackground(ring);
            if(!badge.isEmpty()) {
                TextView at=Look.middle(card,"✓".equals(badge)?"":badge,w-48,10,38,38,21,Look.semi(a),Look.GROUND);
                at.setBackground(Look.shape(Look.LABEL,19));
                if("✓".equals(badge))place(card,new Look.Art(a,Look.Mark.TICK,Look.GROUND,.9f),w-48,10,38,38);
            }
        }
        TextView name=Look.lines(card,c.name,0,high+12,w,4,20,Look.medium(a),Look.LABEL);
        name.setGravity(Gravity.CENTER_HORIZONTAL);
        name.setLineSpacing(2,1);
        int end=high+12+Look.tall(name);
        if(!about.isEmpty()){Look.middle(card,about,0,end+4,w,26,20,Look.medium(a),Look.SECOND);end+=30;}
        card.getLayoutParams().height=end+4;
        card.setSelected(selected);
        if(tap!=null)Look.tap(a,card,c.name,24,tap);
        return card;
    }
    /** The small picture of a movement, whole and without a ground of its own. */
    static View picture(MainActivity a,Card c) {
        View v=PiMedia.cover(a,new Model.Move(c.name,1,1,0,c.id,c.asset));
        v.setBackgroundColor(0);
        if(v instanceof ImageView)((ImageView)v).setScaleType(ImageView.ScaleType.FIT_CENTER);
        return v;
    }
    /** What has to be fetched for it, in words. */
    static String kit(JSONObject about) {
        List<String> all=new ArrayList<>();
        if(about!=null) {
            if(!accessory(about).isEmpty())all.add(accessory(about));
            JSONArray more=about.optJSONArray("offMachineAccessories");
            for(int i=0;more!=null && i<more.length();i++)all.add(more.optString(i));
        }
        return kit(all);
    }
    /** "Handles, ankle straps, bench" */
    static String kit(List<String> items) {
        StringBuilder s=new StringBuilder();
        for(String item:items) {
            String one="StraightBar".equals(item)?"bar":item.replaceAll("([a-z])([A-Z])","$1 $2").toLowerCase(Locale.US);
            s.append(s.length()==0?"":", ").append(one);
        }
        return s.length()==0?"":s.substring(0,1).toUpperCase(Locale.US)+s.substring(1);
    }

    /** "128 lb total": the number as it is, everything behind it small and quiet. Without a number it stays. */
    static CharSequence amount(Context c,String value,int unit) {
        int at=value.indexOf(' ');
        if(at<0 || !Character.isDigit(value.charAt(0)))return value;
        SpannableString s=new SpannableString(value);
        s.setSpan(new Unit(Look.medium(c),unit),at,value.length(),0);
        return s;
    }
    private static final class Unit extends MetricAffectingSpan {
        private final android.graphics.Typeface face;
        private final int px;
        Unit(android.graphics.Typeface face,int px){this.face=face;this.px=px;}
        @Override public void updateMeasureState(TextPaint p){p.setTypeface(face);p.setTextSize(px);}
        @Override public void updateDrawState(TextPaint p){updateMeasureState(p);p.setColor(Look.SECOND);}
    }
    /** Left in the foot: the whole weight or less of it, as on the page of the workout. */
    static void weight(MainActivity a,FrameLayout parent,boolean recovery,Look.Pick pick) {
        FrameLayout both=Look.segments(a,parent,new String[]{"Full Weight","Recovery"},recovery?1:0,Look.SIDE,FOOT,316,88,pick);
        for(int i=0;i<2;i++) {
            ((TextView)both.getChildAt(i)).setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,21);
            both.getChildAt(i).setContentDescription(i==0?"Full weight":"Recovery weight");
        }
    }

    final void list() {
        if(list!=null)return;
        List<Card> all=all();
        if(all.isEmpty())all=Collections.singletonList(original);
        list=place(this,new MovementList(a,all,shown.id,c->{stepBack();onExtra=false;show(c.id.equals(plan.id)?plan:c.id.equals(original.id)?original:c);},this::stepBack),0,0,1080,1920);
        front.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
    }
}
