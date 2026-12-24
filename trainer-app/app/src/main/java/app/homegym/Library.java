package app.homegym;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

import app.homegym.Model.Entry;
import app.homegym.Model.Move;
import app.homegym.Model.Plan;
import app.homegym.Model.Record;

import static android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM;
import static app.homegym.GymScreen.place;

/** Explore and Custom share a local catalogue and the active lifter's set history. */
final class Library extends FrameLayout {
    private static final int WHITE=0xffffffff;
    private final MainActivity a;
    private final Map<String,Integer> indexes=new HashMap<>();
    private final Map<String,JSONObject> metadata=new HashMap<>();
    private final JSONObject workoutDisplay;
    private final JSONArray rails;
    private final List<Runnable> shelfUpdates=new ArrayList<>();
    private final boolean custom;
    private final int color;
    private final Map<String,Integer> finishes = new HashMap<>(), completed = new HashMap<>();
    private final Map<String,Long> recent = new HashMap<>();
    private final Map<String,Integer> popularity = new HashMap<>();
    // Activity-scoped navigation state. Never restore a prior profile's filters or offsets.
    static final class State {
        final String owner;
        final Plan[] catalogue;
        final boolean custom;
        final String title;
        final List<Integer> order;
        final Map<String,JSONObject> cards;
        final Map<Integer,Integer> positions=new HashMap<>();
        int top, sort, weight, reps, below;
        boolean programs, allMoves;
        String category, area, listed;
        List<Integer> list;
        State(Library page) { this(page,"",Collections.emptyList()); }
        State(Library page,String title,List<Integer> order) {
            owner=page.a.names[0];
            catalogue=page.a.PLANS;
            custom=page.custom;
            this.title=title;
            this.order=new ArrayList<>(order);
            cards=new HashMap<>(page.metadata);
            top=page.scroll.getScrollY();
            programs=page.programs;
            allMoves=page.allMoves;
            category=page.category;
            area=page.area;
            listed=page.listed; list=page.list; below=page.below;
            sort=page.sort;
            weight=page.weight;
            reps=page.reps;
            positions.putAll(page.positions);
        }
    }
    private final Map<Integer,Integer> positions=new HashMap<>();
    private final Map<String,Long> lastDone=new HashMap<>();
    private final ScrollView scroll;
    private final FrameLayout body;
    private int sort, weight=5, reps=10;
    private boolean programs, allMoves;
    private String category="", area="";
    private String listed="";                              // the shelf that is open as a page of its own
    private List<Integer> list;
    private int below;                                     // where the page was when that shelf was opened
    private FrameLayout menu;
    private static final String[] TYPES={"Strength","Full Body","Core"};

    static View create(MainActivity a,boolean custom) { return new Library(a,custom); }

    private Library(MainActivity a,boolean custom) {
        super(a);
        this.a=a;
        this.custom=custom;
        color=a.accent();
        workoutDisplay=a.household()?a.dashboard.optJSONObject("workoutDisplay"):null;
        rails=a.household()?a.dashboard.optJSONArray(custom?"customRows":"exploreRows"):null;
        for(int i=0;i<a.PLANS.length;i++)indexes.put(a.PLANS[i].id,i);
        if(rails!=null)for(int i=0;i<rails.length();i++) {
            JSONObject shelf=rails.optJSONObject(i);
            JSONArray cards=shelf==null?null:shelf.optJSONArray("cards");
            if(cards==null)continue;
            for(int j=0;j<cards.length();j++) {
                JSONObject card=cards.optJSONObject(j);
                if(card!=null&&!metadata.containsKey(card.optString("id")))metadata.put(card.optString("id"),card);
            }
        }
        for (Plan plan : a.PLANS) {
            for (Move m : plan.moves) {
                count(popularity,key(m));
            }
        }
        for (Record r : a.previous) {
            for (int owner=0; owner<r.owners.length; owner++) {
                if (!a.names[0].equals(r.owners[owner])) continue;
                if(!key(r.plan).isEmpty()){
                    count(finishes,key(r.plan));
                    if(!lastDone.containsKey(key(r.plan))) lastDone.put(key(r.plan),r.finishedMs);
                }
                for (Entry e:r.entries) {
                    if (e.owner!=owner) continue;
                    String name=key(r.plan.moves[e.move]);
                    count(completed,name);
                    if (!recent.containsKey(name)) recent.put(name,r.finishedMs);
                }
            }
        }
        scroll=place(this,new ScrollView(a),0,0,1080,1920);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOnScrollChangeListener((v,x,y,oldX,oldY)->{
            for(Runnable update:shelfUpdates)update.run();
        });
        scroll.setOverScrollMode(OVER_SCROLL_NEVER);
        setBackgroundColor(Look.GROUND);
        body=new FrameLayout(a);
        scroll.addView(body,new ScrollView.LayoutParams(1080,LayoutParams.WRAP_CONTENT));
        State saved=a.libraryState;
        a.libraryState=null;
        if(saved!=null && saved.catalogue==a.PLANS && saved.owner.equals(a.names[0]) && saved.custom==custom) {
            positions.putAll(saved.positions);
            category=saved.category; area=saved.area;
            programs=saved.programs; allMoves=saved.allMoves;
            listed=saved.listed; list=saved.list; below=saved.below;
            sort=saved.sort; reps=saved.reps; weight=saved.weight;
            scroll.post(()->scroll.scrollTo(0,saved.top));
        }
        Look.box(this,0,0,1080,34,Look.GROUND,0);          // nothing runs through the clock
        Look.fade(this,34,46,true,Look.GROUND);
        Look.fade(this,1760,160,false,Look.GROUND);
        show();
    }

    private String key(Plan p) { return a.household() ? p.id : p.name; }
    private String key(Move m) { return a.household() ? m.movementId : m.name; }

    private void count(Map<String,Integer> totals,String key) {
        totals.put(key, n(totals,key)+1);
    }

    private static int n(Map<String,Integer> totals,String key) {
        Integer i=totals.get(key);
        return i==null?0:i;
    }

    private FrameLayout strip(int y,int h,int width) {
        HorizontalScrollView row=place(body,new HorizontalScrollView(a),0,y,1080,h);
        row.setOverScrollMode(OVER_SCROLL_NEVER);
        row.setHorizontalScrollBarEnabled(false);
        FrameLayout inner=new FrameLayout(a);
        // HorizontalScrollView measures content with UNSPECIFIED width on Android 6.
        // The virtual shelf must remain scrollable past the last attached card.
        inner.setMinimumWidth(Math.max(1080,width));
        row.addView(inner,new HorizontalScrollView.LayoutParams(Math.max(1080,width),h));
        return inner;
    }

    private interface CardFactory { View create(FrameLayout row,int index,int x); }

    // Keep the scroll range of the full shelf. Only the viewport and a short
    // buffer need text layouts, artwork, tap targets and thumbnail listeners.
    private void shelf(int y,int height,int count,int left,int step,CardFactory cards) {
        int width=Math.max(1080,2*left+step*count-GAP);
        FrameLayout row=strip(y,height,width);
        HorizontalScrollView list=(HorizontalScrollView)row.getParent();
        int start=Math.min(positions.containsKey(y)?positions.get(y):0,width-1080);
        class Window {
            int first=-1, last=-1;
            final android.util.SparseArray<View> active=new android.util.SparseArray<>();
            void fill(int x) {
                int low=Math.max(0,(x-left)/step-2);
                int high=Math.min(count,(x+1080-left)/step+3);
                if(first==low && last==high)return;
                first=low; last=high;
                for(int i=active.size()-1;i>=0;i--) {
                    int k=active.keyAt(i);
                    if(k<low || k>=high) {
                        row.removeView(active.valueAt(i));
                        active.removeAt(i);
                    }
                }
                for(int k=low;k<high;k++) if(active.get(k)==null)
                    active.put(k,cards.create(row,k,left+step*k));
            }
        }
        Window window=new Window();
        Runnable update=()->{
            int top=scroll.getScrollY();
            if(y>top+2060 || y+height<top-100) {
                if(window.first>=0) {
                    row.removeAllViews();window.active.clear();window.first=window.last=-1;
                }
            } else window.fill(list.getScrollX());
        };
        shelfUpdates.add(update);
        if(y<=scroll.getScrollY()+2060)window.fill(start);
        list.setOnScrollChangeListener((v,x,sy,oldX,oldY)->{
            positions.put(y,x);
            window.fill(x);
        });
        if(start>0)list.post(()->list.scrollTo(start,0));
    }

    private static final int GAP=20,BELOW=110;             // between cards, and for the words under a picture

    /** The row every page of this kind begins with: its name, and on the right the round buttons and the person. */
    private int top(String name) {
        Look.words(body,name,Look.SIDE,66,480,80,60,Look.heavy(a),WHITE);
        TextView who=Look.middle(body,a.initials(a.names[0]),976,74,64,64,23,Look.semi(a),GymScreen.ink(color));
        who.setBackground(Look.shape(color,32));
        Look.tap(a,who,"Profile",32,a::profile);
        return 896;                                        // the place of the next round button
    }
    private void filter(int x) {
        FrameLayout f=Look.round(a,body,Look.Mark.FILTER,x,74,64,"Filters",()->{
            if(programs && !custom && a.household()) {a.libraryState=new State(this);ProgramList.open(a,true);return;}
            focusMenu();
        });
        if(!area.isEmpty() && !programs)f.setBackground(Look.shape(color,32));
    }
    /** What part of the body: a small menu under its button. A tap beside it closes it. */
    private void focusMenu() {
        List<String> options=new ArrayList<>();
        options.add("");
        for(int i=0;i<a.PLANS.length;i++)if(!options.contains(a.area(i)))options.add(a.area(i));
        Runnable prior=a.back;
        menu=place(this,new FrameLayout(a),0,0,1080,1920);
        Runnable close=()->{removeView(menu);a.back=prior;};
        a.back=close;
        a.tap(menu,"Close filters",close);
        menu.setForeground(null);
        FrameLayout sheet=place(menu,new FrameLayout(a),620,152,420,options.size()*80+16);
        LiftSheet.shield(sheet);
        sheet.setBackground(Look.shape(Look.RAISED,30));
        for(int i=0;i<options.size();i++) {
            String item=options.get(i),name=item.isEmpty()?"All workouts":focusName(item);
            FrameLayout row=Look.box(sheet,8,8+80*i,404,80,0,0);
            Look.words(row,name,28,0,290,80,26,Look.medium(a),WHITE);
            if(area.equals(item))place(row,new Look.Art(a,Look.Mark.TICK,color),330,16,48,48);
            if(i>0)Look.line(sheet,36,8+80*i,376);
            Look.tap(a,row,name,22,()->{close.run();area=item;scroll.scrollTo(0,0);positions.clear();show();});
        }
    }

    private void show() {
        shelfUpdates.clear();
        body.removeAllViews();
        a.back=a::home;
        if(list!=null)shelfPage();
        else if(custom)customPage();
        else explore();
    }
    /** One shelf as a page: everything on it, two in a row. */
    private void open(String title,List<Integer> items) {
        below=scroll.getScrollY();
        listed=title;list=items;
        scroll.scrollTo(0,0);
        show();
    }
    private void closeShelf() {
        int top=below;
        list=null;listed="";below=0;
        show();
        scroll.post(()->scroll.scrollTo(0,top));
    }
    private void shelfPage() {
        a.back=this::closeShelf;
        Look.round(a,body,Look.Mark.BACK,Look.SIDE,74,64,"Back",this::closeShelf);
        Look.fit(Look.words(body,listed,124,66,800,80,52,Look.heavy(a),WHITE),800,52,.6f);
        Look.words(body,count(list.size()),Look.SIDE,160,600,40,24,Look.medium(a),Look.SECOND);
        grid(list,224,listed);
    }
    private static String count(int n){return n+(n==1?" workout":" workouts");}

    private boolean eligible(int index) {
        String focus=a.area(index);
        if (!area.isEmpty()&&!area.equals(focus)) return false;
        if (custom || category.isEmpty()) return true;
        JSONObject card=metadata.get(a.PLANS[index].id);
        if(card!=null) {
            JSONArray tags=card.optJSONArray("tags");
            if(tags!=null && tags.length()>0) {
                for(int n=0;n<tags.length();n++)if(category.equalsIgnoreCase(tags.optString(n)))return true;
                return false;
            }
            if(category.equalsIgnoreCase(card.optString("chip")))return true;
        }
        if (focusName(focus).equalsIgnoreCase(focusName(category))) return true;
        Plan p=a.PLANS[index];
        if("Strength".equals(category)) {
            for(Move m:p.moves) if(m.target>0)return true;
            return false;
        }
        String search=p.name.toLowerCase(java.util.Locale.US).replace('-',' ');
        return search.contains(category.toLowerCase(java.util.Locale.US).replace('-',' '));
    }

    private List<Integer> plans() {
        List<Integer> list=new ArrayList<>();
        for(int i=0; i<a.PLANS.length;i++) if (eligible(i)) list.add(i);
        return list;
    }

    private void explore() {
        filter(top("Browse"));
        Look.segments(a,body,new String[]{"Workouts","Programs"},programs?1:0,330,74,440,64,i->{
            if(programs==(i==1))return;
            programs=i==1; positions.clear(); show();
        });
        if(programs) {
            place(body,new ProgramShelf(a,()->a.libraryState=new State(this)),0,160,1080,LayoutParams.WRAP_CONTENT);
            return;
        }
        JSONArray labels=a.household()?a.dashboard.optJSONArray("trainingLabels"):null;
        List<String> types=new ArrayList<>();
        if(labels!=null && labels.length()>0)for(int i=0;i<labels.length();i++)types.add(labels.optString(i));
        else Collections.addAll(types,TYPES);
        String chosen=category;
        for(int i=types.size()-1;i>=0;i--) {               // one that finds nothing helps nobody
            category=types.get(i);
            if(!category.equals(chosen) && plans().isEmpty())types.remove(i);
        }
        category=chosen;
        types.add(0,"All");
        int chips=176;
        HorizontalScrollView[] row=new HorizontalScrollView[1];
        row[0]=Look.chips(a,body,types,category.isEmpty()?0:Math.max(0,types.indexOf(category)),chips,i->{
            int across=row[0].getScrollX();
            category=i==0 || types.get(i).equals(category)?"":types.get(i);
            positions.clear();
            positions.put(chips,across);
            show();
        });
        int across=positions.containsKey(chips)?positions.get(chips):0;
        if(across>0)row[0].post(()->row[0].scrollTo(across,0));
        row[0].setOnScrollChangeListener((v,x,y,oldX,oldY)->positions.put(chips,x));
        if(!category.isEmpty() || !area.isEmpty()) {
            List<Integer> found=plans();
            String what=Look.dots(area.isEmpty()?"":focusName(area),category);
            if(found.isEmpty()){notice(276,"Nothing here for "+what+".","Show all workouts",this::browse);return;}
            Look.words(body,Look.dots(what,count(found.size())),Look.SIDE,264,1000,40,24,Look.medium(a),Look.SECOND);
            grid(found,326,what);
            return;
        }
        List<String> titles=new ArrayList<>(),sets=new ArrayList<>();
        List<List<Integer>> shelves=new ArrayList<>(),collections=new ArrayList<>();
        if(rails!=null && rails.length()>0) {
            boolean library=false;
            for(int k=0;k<rails.length();k++) {
                JSONObject group=rails.optJSONObject(k);
                if(group==null)continue;
                String title=group.optString("title");
                List<Integer> items=railItems(group);
                if(title.equalsIgnoreCase("YOUR LIBRARY: SAVED")) {
                    library=true;
                    for(int j=items.size()-1;j>=0;j--)if(!a.bookmarked(items.get(j)))items.remove(j);
                    for(int index:plans())if(a.bookmarked(index)&&!items.contains(index))items.add(index);
                }
                if(items.isEmpty())continue;
                boolean set=title.toLowerCase(java.util.Locale.US).startsWith("collection:");
                (set?sets:titles).add(shelfName(title));
                (set?collections:shelves).add(items);
            }
            if(!library) {
                List<Integer> saved=saved();
                if(!saved.isEmpty()){titles.add("Saved");shelves.add(saved);}
            }
        } else {
            List<Integer> picks=plans(),frequent=new ArrayList<>(),own=new ArrayList<>();
            for(int i:picks) {
                if(finishes.containsKey(key(a.PLANS[i])))frequent.add(i);
                if(!a.household() || "custom".equals(a.PLANS[i].kind))own.add(i);
            }
            Collections.sort(frequent,(x,y)->Integer.compare(n(finishes,key(a.PLANS[y])),n(finishes,key(a.PLANS[x]))));
            if(own.equals(picks)) {                    // not the same shelf twice
                if(a.household())picks=Collections.emptyList();else own.clear();
            }
            String[] names={"All Workouts","Saved","Most Done","Custom Workouts"};
            List<List<Integer>> all=java.util.Arrays.asList(picks,saved(),frequent,own);
            for(int i=0;i<4;i++)if(!all.get(i).isEmpty()){titles.add(names[i]);shelves.add(all.get(i));}
        }
        if(shelves.isEmpty() && collections.isEmpty()){notice(276,"There are no workouts here yet. Build the first one.","Build a Workout",()->CustomPage.create(a));return;}
        if(shelves.size()==1 && collections.isEmpty()) {
            Look.heading(a,body,titles.get(0),272,null);
            grid(shelves.get(0),338,titles.get(0));
            return;
        }
        int y=272;
        for(int i=0;i<shelves.size();i++) {
            boolean first=i==0;
            y=shelf(titles.get(i),shelves.get(i),y,first?640:392,first?360:220);
        }
        if(!collections.isEmpty()) {
            Look.heading(a,body,"Collections",y,null);
            y+=68;
            for(int i=0;i<collections.size();i++)collection(sets.get(i),collections.get(i),Look.SIDE+340*(i%3),y+278*(i/3));
            y+=278*((collections.size()+2)/3);
        }
        Look.space(body,y,150);
    }
    private List<Integer> saved() {
        List<Integer> out=new ArrayList<>();
        for(int i:plans())if(a.bookmarked(i))out.add(i);
        return out;
    }
    /** "YOUR LIBRARY: MOST DONE" and "COLLECTION: GOLF" of the home server say more than a shelf needs. */
    static String shelfName(String title) {
        int colon=title.indexOf(':');
        String left=colon<0?"":title.substring(0,colon).trim().toLowerCase(java.util.Locale.US),name=title;
        if(left.equals("your library") || left.equals("collection"))name=title.substring(colon+1).trim();
        if(name.equalsIgnoreCase("custom"))return "Custom Workouts";
        if(!name.equals(name.toUpperCase(java.util.Locale.US)))return name;
        StringBuilder out=new StringBuilder();
        for(String word:name.split(" "))if(!word.isEmpty())
            out.append(out.length()==0?"":" ").append(word.charAt(0)).append(word.substring(1).toLowerCase(java.util.Locale.US));
        return out.toString();
    }
    /** Heading, one row to swipe, and the way to all of it. Returns where the next one begins. */
    private int shelf(String title,List<Integer> items,int y,int w,int h) {
        int step=w+GAP,below=longest(items,w)>w-10?BELOW:BELOW-30;
        Look.heading(a,body,title,y,step*items.size()>WIDTH+GAP?()->open(title,items):null);
        shelf(y+66,h+below,items.size(),Look.SIDE,step,(row,index,x)->card(row,items,index,x,0,w,h,title));
        return y+66+h+below+28;
    }
    private static final int WIDTH=1000;
    /** The widest name on this shelf: with short ones it needs only one line under its pictures. */
    private float longest(List<Integer> items,int w) {
        Paint p=new Paint();
        p.setTypeface(Look.semi(a));p.setTextSize(size(w));
        float most=0;
        for(int i:items)most=Math.max(most,p.measureText(a.PLANS[i].name));
        return most;
    }
    private static int size(int w){return w>450?26:24;}
    private void collection(String name,List<Integer> items,int x,int y) {
        FrameLayout tile=place(body,new FrameLayout(a),x,y,320,254);
        picture(a,tile,a.PLANS[items.get(0)],items.get(0),320,180,22);
        Look.words(tile,name,2,192,316,32,24,Look.semi(a),WHITE);
        Look.words(tile,count(items.size()),2,224,316,28,20,Look.medium(a),Look.SECOND);
        Look.tap(a,tile,name,22,()->open(name,items));
    }
    /** Two in a row. Only what is near the window exists: a list can have hundreds. */
    private void grid(List<Integer> items,int y,String title) {
        int w=490,h=276,step=h+BELOW+26,rows=(items.size()+1)/2;
        FrameLayout box=place(body,new FrameLayout(a),0,y,1080,rows*step);
        android.util.SparseArray<View> active=new android.util.SparseArray<>();
        Runnable update=()->{
            int top=scroll.getScrollY()-y,low=Math.max(0,top/step-1),high=Math.min(rows,(top+1920)/step+2);
            for(int i=active.size()-1;i>=0;i--)if(active.keyAt(i)/2<low || active.keyAt(i)/2>=high) {
                box.removeView(active.valueAt(i));
                active.removeAt(i);
            }
            for(int i=low*2;i<high*2 && i<items.size();i++)if(active.get(i)==null)
                active.put(i,card(box,items,i,Look.SIDE+510*(i%2),step*(i/2),w,h,title));
        };
        shelfUpdates.add(update);
        update.run();
        Look.space(body,y+rows*step,130);
    }

    private List<Integer> railItems(JSONObject group) {
        List<Integer> items=new ArrayList<>();
        JSONArray cards=group.optJSONArray("cards");
        if(cards==null)return items;
        for(int j=0;j<cards.length();j++) {
            JSONObject card=cards.optJSONObject(j);
            if(card==null)continue;
            Integer index=indexes.get(card.optString("id"));
            if(index!=null && eligible(index) && !items.contains(index))items.add(index);
        }
        return items;
    }

    private void browse() {
        scroll.smoothScrollTo(0,0);
        area=category="";
        positions.clear();
        show();
    }

    private void notice(int y,String message,String offer,Runnable open) {
        Look.words(body,message,Look.SIDE,y,1000,60,26,Look.medium(a),Look.SECOND);
        if(open!=null)Look.button(a,body,offer,Look.SIDE,y+80,320,72,Look.RAISED,open);
    }

    // A workout cover and a movement thumbnail are different assets. Leave
    // the shelf's gradient visible when only an exercise demo is available.
    static View artwork(MainActivity a,Plan p) {
        View cover=PiMedia.cover(a,new Plan(p.name,p.id,p.assetId));
        cover.setBackgroundColor(0);
        return cover;
    }

    private static String join(String first,String next) {
        if(first.isEmpty())return next;
        return next.isEmpty()?first:first+" · "+next;
    }

    private String cardSummary(int index,Plan plan,JSONObject info) {
        String duration=a.minutes(index)>0?a.minutes(index)+" min":"";
        if(plan.moves.length==0)return join(duration,"Preview only");
        if("custom".equals(plan.kind)) {
            if(info!=null && "Saved here".equals(info.optString("chip")))return join(duration,"Saved here");       // still on its way to the home server
            Long last=lastDone.get(key(plan));
            String stamp=info==null?"":info.optString("last");
            if(last!=null)stamp=new java.text.SimpleDateFormat("yyyy-MM-dd",java.util.Locale.US).format(new java.util.Date(last));
            if(stamp.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}.*"))
                return join(duration,"Last done "+Integer.parseInt(stamp.substring(5,7))+"/"+Integer.parseInt(stamp.substring(8,10))+"/"+stamp.substring(2,4));
        }
        JSONObject detail=workoutDisplay==null?null:workoutDisplay.optJSONObject(plan.id);
        String area=a.area(index);
        if(area.isEmpty() && detail!=null)area=detail.optString("targetArea");
        String level=info==null?"":info.optString("level");
        if(level.isEmpty() && detail!=null)level=detail.optString("level");
        if(level.isEmpty() && a.household() && "daily".equals(plan.kind))level=a.dashboard.optString("dailyLevel");
        level=focusName(level);
        if("All".equals(level)||"All levels".equals(level))level="All Levels";
        return join(join(duration,focusName(area)),level);
    }

    /** The picture of a workout without any words on it. Without a picture of its own it shows which muscles work. */
    static View picture(MainActivity a,FrameLayout parent,Plan p,int index,int w,int h,int round) {
        FrameLayout frame=Look.box(parent,0,0,w,h,Look.FILL,round);
        frame.setClipToOutline(true);
        View cover=a.household()?artwork(a,p):a.cover(p.moves[0].name);
        DetailsArt body=muscles(a,frame,a.area(index),w,h);
        body.setAlpha(0);
        body.postDelayed(()->{                             // most pictures are here before that
            if(cover instanceof android.widget.ImageView && ((android.widget.ImageView)cover).getDrawable()==null)body.animate().alpha(.85f).setDuration(200);
        },700);
        return place(frame,cover,0,0,w,h);
    }
    /** The same for a program: its picture, or which muscles all its workouts train together. */
    static void picture(MainActivity a,FrameLayout frame,Programs.Card c,int w,int h) {
        if(c.asset.isEmpty() && !c.area.isEmpty())muscles(a,frame,c.area,w,h);
        else place(frame,artwork(a,new Plan(c.title,c.id,c.asset)),0,0,w,h);
    }
    private static DetailsArt muscles(MainActivity a,FrameLayout frame,String area,int w,int h) {
        String focus=focusName(area);
        DetailsArt body=place(frame,new DetailsArt(a,DetailsArt.Symbol.MUSCLES,focus.contains("Lower")),(w-202)/2,(h-218)/2,202,218);
        body.focus(focus);
        body.setScaleX(h/250f);body.setScaleY(h/250f);
        body.setAlpha(.85f);
        return body;
    }
    private View card(FrameLayout row,List<Integer> plans,int index,int x,int y,int w,int h,String shelf) {
        int i=plans.get(index);
        Plan p=a.PLANS[i];
        FrameLayout card=place(row,new FrameLayout(a),x,y,w,h+BELOW);
        picture(a,card,p,i,w,h,22);
        JSONObject info=metadata.get(p.id);
        if((info!=null && info.optBoolean("completed")) || finishes.containsKey(key(p))) {
            View tick=place(card,new Look.Art(a,Look.Mark.TICK,WHITE,.8f),w-52,14,38,38);
            tick.setBackground(Look.shape(0x99000000,19));
            tick.setContentDescription("Done before");
        }
        TextView title=Look.lines(card,p.name,2,h+14,w-10,2,size(w),Look.semi(a),WHITE);
        title.setLineSpacing(3,1);
        Look.words(card,Look.dots(cardSummary(i,p,info)),2,h+14+Look.tall(title)+4,w-10,28,20,Look.medium(a),Look.SECOND);
        Look.tap(a,card,p.name,22,()->{
            a.libraryState=new State(this,shelf,plans);
            a.selectPlan(i);
            a.details();
        });
        return card;
    }

    static String focusName(String value) {
        String label=value.replace('_',' ').trim();
        if(label.isEmpty())return label;
        if(label.toUpperCase(java.util.Locale.US).endsWith(" BODY") && label.length()>5)
            label=label.substring(0,label.length()-5);
        return label.substring(0,1).toUpperCase(java.util.Locale.US)+label.substring(1).toLowerCase(java.util.Locale.US);
    }

    private void customPage() {
        List<Integer> workouts=new ArrayList<>(),classes=new ArrayList<>();
        Map<String,Move> shown=new LinkedHashMap<>();
        for(int i:plans()) {
            Plan plan=a.PLANS[i];
            if (a.household()) {
                if ("custom".equals(plan.kind)) workouts.add(i);
                else if ("class".equals(plan.kind) || "daily".equals(plan.kind) || "saved".equals(plan.kind))
                    classes.add(i);
            } else (i<2?classes:workouts).add(i);
            for(Move m:plan.moves) {
                Move prior=shown.get(key(m));
                if (prior==null || (prior.weightPercentage!=100 && m.weightPercentage==100))
                    shown.put(key(m),m);
            }
        }
        if(rails!=null)for(int k=0;k<rails.length();k++) {
            JSONObject group=rails.optJSONObject(k);
            if(group==null)continue;
            if("Custom Workouts".equalsIgnoreCase(group.optString("title")))workouts=railItems(group);
            if("Custom Classes".equalsIgnoreCase(group.optString("title")))classes=railItems(group);
        }
        if(a.household() && area.isEmpty() && category.isEmpty())others(shown);
        int side=top("Custom");
        filter(side);
        CustomPage.buttons(a,body,side-80);
        int y=172;
        if(workouts.isEmpty()){notice(y,"No custom workouts here yet.",area.isEmpty()?"Build a Workout":"Show All",area.isEmpty()?()->CustomPage.create(a):this::browse);y+=200;}
        else y=shelf("Workouts",workouts,y,360,202);
        if(!classes.isEmpty())y=shelf("Classes",classes,y,360,202);
        Look.heading(a,body,"Movements",y,null);
        int line=y;
        Look.segments(a,body,new String[]{"Frequent","Recent","Popular"},sort,580,y-2,460,56,i->{sort=i;positions.remove(line+72);show();});
        y+=72;
        List<Move> ordered=new ArrayList<>(shown.values());
        Collections.sort(ordered,(first,second) -> {
            if(sort==1) {
                Long was=recent.get(key(first)),last=recent.get(key(second));
                return Long.compare(last==null?0:last,was==null?0:was);
            }
            Map<String,Integer> frequency=sort==0?completed:popularity;
            return Integer.compare(n(frequency,key(second)),n(frequency,key(first)));
        });
        if(ordered.isEmpty()) {
            notice(y,"No matching movements.","Show all",this::browse);
            dial(y+200);
            return;
        }
        if(allMoves) {
            for(int i=0;i<ordered.size();i++)movement(body,ordered.get(i),Look.SIDE+(i%6)*170,y+226*(i/6));
            y+=226*((ordered.size()-1)/6+1);
        } else {
            shelf(y,210,ordered.size(),Look.SIDE,170,(cards,index,x)->movement(cards,ordered.get(index),x,0));
            y+=218;
        }
        Look.button(a,body,allMoves?"Show Less":"All Movements",780,y,260,60,Look.FILL,()->{allMoves=!allMoves;show();});
        dial(y);
    }

    /** The movements that are in no workout yet come after the others: every one can be lifted by itself. */
    private void others(Map<String,Move> shown) {
        JSONObject all=a.dashboard.optJSONObject("movementPicker");
        if(all==null)return;
        java.util.Set<String> there=new java.util.HashSet<>();
        for(Move m:shown.values())there.add(m.movementId);
        List<Move> more=new ArrayList<>();
        for(java.util.Iterator<String> i=all.keys();i.hasNext();) {
            String id=i.next();
            JSONObject m=all.optJSONObject(id);
            if(m==null || there.contains(id))continue;
            boolean counts=m.optBoolean("counts");
            more.add(new Move(m.optString("name"),1,counts?10:0,0,id,m.optString("asset"),counts?0:30,45,100,!m.optBoolean("cables") || !counts,m.optBoolean("sides")));
        }
        Collections.sort(more,(l,r)->l.name.compareToIgnoreCase(r.name));
        for(Move m:more)shown.put(key(m),m);
    }

    private View movement(FrameLayout row,Move m,int x,int y) {
        FrameLayout card=place(row,new FrameLayout(a),x,y,150,206);
        FrameLayout frame=Look.box(card,0,0,150,136,Look.FILL,22);
        frame.setClipToOutline(true);
        View cover=a.household()?place(frame,PiMedia.cover(a,m),15,12,120,112):place(frame,a.cover(m.name),0,0,150,136);
        if(a.household() && cover instanceof android.widget.ImageView) {
            cover.setBackgroundColor(Look.FILL);
            ((android.widget.ImageView)cover).setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        }
        TextView name=Look.lines(card,m.name,0,146,150,2,18,Look.medium(a),WHITE);
        name.setGravity(Gravity.CENTER_HORIZONTAL);
        Look.tap(a,card,m.name,22,()->{a.libraryState=new State(this);a.single(m);});
        return card;
    }

    private void dial(int top) {
        FrameLayout dial=place(body,new FrameLayout(a),342,top,396,361);
        a.lift.giveWay(dial);
        View track=place(dial,new View(a) {
            final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
            @Override protected void onDraw(Canvas c) {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeCap(Paint.Cap.ROUND);
                p.setColor(Look.RAISED);
                p.setStrokeWidth(8);
                float fraction=(weight-5)/95f;
                c.drawArc(30,4,366,340,147,246,false,p);
                if(fraction>0) {
                    p.setColor(color);
                    c.drawArc(30,4,366,340,147,246*fraction,false,p);
                }
                double theta=Math.toRadians(147+246*fraction);
                p.setColor(WHITE);
                p.setStyle(Paint.Style.FILL);
                c.drawCircle(198+168*(float)Math.cos(theta),172+168*(float)Math.sin(theta),13.5f,p);
            }
        },0,0,396,303);
        TextView value=Look.middle(dial,String.valueOf(weight),90,100,216,115,74,Look.title(a),Look.SECOND);
        Look.middle(dial,"Tap to lift",94,206,208,31,19,Look.semi(a),Look.SECOND);
        boolean real=a.mayLift();
        Look.middle(dial,real?"Weight off":"Simulated",94,234,208,25,15,Look.semi(a),Look.SECOND);
        View preview=place(dial,new View(a),84,83,228,180);
        a.tap(preview,real?"Free lift, "+weight+" pounds per arm":"Preview free lift",() -> {
            if(real){a.freeLift(null,weight,false);return;}
            a.libraryState=new State(this);
            a.single(new Move("Free lift",1,reps,weight));
        });
        TextView mode=Look.middle(dial,real || reps==10?"Modes":reps+" reps",139,292,120,56,20,Look.semi(a),WHITE);
        mode.setBackground(Look.shape(Look.FILL,28));
        if(real)a.tap(mode,"Weight modes",() -> a.freeLift(null,weight,true));
        else a.tap(mode,"Choose rep goal",() -> {
            reps=reps==10?12:reps==12?15:reps==15?5:reps==5?8:10;
            mode.setText(reps+" reps");
        });
        TextView minus=Look.middle(dial,"−",48,281,75,75,42,Look.regular(a),WHITE);
        TextView plus=Look.middle(dial,"+",275,281,75,75,42,Look.regular(a),WHITE);
        Runnable refresh=() -> {
            value.setText(String.valueOf(weight));
            if(real)preview.setContentDescription("Free lift, "+weight+" pounds per arm");
            minus.setEnabled(weight>5);
            plus.setEnabled(weight<Session.MAX_WEIGHT);
            minus.setAlpha(minus.isEnabled()?1:.4f);
            plus.setAlpha(plus.isEnabled()?1:.4f);
            track.invalidate();
        };
        for(TextView step:new TextView[]{minus,plus}) {
            step.setBackground(Look.shape(Look.RAISED,38));
            a.tap(step,step==minus?"Decrease weight":"Increase weight",() -> {
                weight=Math.max(5,Math.min(Session.MAX_WEIGHT,weight+(step==minus?-1:1)));
                refresh.run();
            });
        }
        refresh.run();
    }
}
