package app.homegym;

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

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static app.homegym.DetailsArt.Symbol.*;
import static app.homegym.GymScreen.place;

/** Workout preview. All positions are in the 1080 x 1920 trainer viewport. */
final class Details extends FrameLayout {
    private static final int WHITE = 0xffffffff, MUTED = Look.SECOND, PALE = 0xffd1d1d6;
    private static final int HERO=860;                     // how far the picture reaches down
    private final MainActivity a;
    private final Model.Plan plan;
    private final boolean lower;
    private final boolean listed;
    private final String area;
    private final JSONObject display;
    private final JSONArray sets;
    private final List<Block> blocks=new ArrayList<>();
    private final int accent;
    private FrameLayout artwork;
    private View movie;
    private boolean previewOpen;
    private FrameLayout overlay;
    private FrameLayout sheet;
    private final FrameLayout footer;

    static View create(MainActivity a) {
        return new Details(a);
    }

    static boolean closeSheet(View screen) {
        if (!(screen instanceof Details)) return false;
        Details page = (Details)screen;
        if (page.overlay == null) return false;
        for (int i = 0; i < page.overlay.getChildCount(); i++) {
            View open=page.overlay.getChildAt(i);
            if (open instanceof MovementPage && ((MovementPage)open).stepBack()) return true;
        }
        page.removeView(page.overlay);
        page.overlay = page.sheet = null;
        page.previewOpen=false;
        page.updatePlayback();
        for (int i = 0; i < page.getChildCount(); i++) {
            page.getChildAt(i).setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_AUTO);
        }
        return true;
    }

    private Details(MainActivity activity) {
        super(activity);
        a = activity;
        accent = a.accent();
        plan = a.plan();
        listed=a.planIndex>=0 && a.planIndex<a.PLANS.length && (plan==a.PLANS[a.planIndex] || a.editedPractice());
        JSONObject details=listed&&a.household()?a.dashboard.optJSONObject("workoutDisplay"):null;
        display=details==null?null:details.optJSONObject(plan.id);
        area=!listed?"":Library.focusName(a.area(a.planIndex).isEmpty() && display!=null?
                display.optString("targetArea"):a.area(a.planIndex));
        lower=area.contains("Lower");
        sets=validatedSets();
        layoutBlocks();
        setBackgroundColor(Look.GROUND);
        ScrollView scroll = place(this, new ScrollView(a), 0, 0, 1080, 1920);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(OVER_SCROLL_IF_CONTENT_SCROLLS);
        FrameLayout body = new FrameLayout(a);
        scroll.addView(body, new ScrollView.LayoutParams(1080, LayoutParams.WRAP_CONTENT));
        preview(body);
        movements(body);
        Look.fade(this,0,170,true,Look.GROUND);
        Look.fade(this,1720,200,false,Look.GROUND);
        Look.round(a,this,Look.Mark.BACK,Look.SIDE,74,64,"Back",()->a.back.run());
        navigation();
        options();
        footer = place(this, new FrameLayout(a), 0, 1800, 1080, 88);
        controls();
    }

    private Library.State shelf() {
        Library.State s=a.libraryState;
        return listed && s!=null && s.catalogue==a.PLANS && s.owner.equals(a.names[0])
                && s.order.contains(a.planIndex)?s:null;
    }

    /** Where this workout stands on the shelf it was opened from. */
    private void navigation() {
        Library.State s=shelf();
        if(s==null || !a.household())return;
        int current=s.order.indexOf(a.planIndex);
        Look.words(this,s.title,124,74,460,64,24,Look.medium(a),0xffd1d1d6);
        FrameLayout bar=place(this,new FrameLayout(a),604,74,260,64);
        bar.setBackground(Look.glass(32));
        Look.middle(bar,(current+1)+" of "+s.order.size(),64,0,132,64,21,Look.semi(a),WHITE);
        for(int delta:new int[]{-1,1}) {
            int target=current+delta;
            Look.Art icon=place(bar,new Look.Art(a,delta<0?Look.Mark.BACK:Look.Mark.NEXT,WHITE,.85f),delta<0?0:196,0,64,64);
            if(target<0||target>=s.order.size())icon.setAlpha(.3f);
            else Look.tap(a,icon,delta<0?"Previous workout":"Next workout",32,()->{
                if(shelf()!=s)return;
                a.selectPlan(s.order.get(target));
                a.details();
            });
        }
    }
    private void options() {
        boolean loads=plan.moves.length!=0,own=listed && CustomPage.own(a,plan);
        if(loads || own)Look.round(a,this,Look.Mark.MORE,976,74,64,own?"Change this workout":"Workout options",()->{
            List<String> names=new ArrayList<>();
            if(own)names.addAll(java.util.Arrays.asList(CustomPage.CHANGES));
            if(loads)names.add("Reset starting weights");
            a.ask(plan.name,"",names.toArray(new String[0]),i->{
                if(own && i<CustomPage.CHANGES.length)CustomPage.change(a,plan,i);else clearEdits();
            });
        });
        if(listed && !a.guestHere())drawBookmark(place(this,new FrameLayout(a),888,74,64,64));
    }

    @Override protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        updatePlayback();
    }

    private static final int RISE=-420;                    // the lifter is in the middle of a clip, not in its upper half
    /** Keep one muted player. Detach the background while a movement preview
     * owns the decoder, and let PiMedia release it on navigation or sleep. */
    private void updatePlayback() {
        if(artwork==null)return;
        if(previewOpen || getWindowVisibility()!=VISIBLE) {
            if(movie!=null)artwork.removeView(movie);
            movie=null;
            if(previewOpen && artwork.getChildCount()==0)
                place(artwork,PiMedia.cover(a,plan.moves[0]),0,RISE,1080,1920);
        } else if(movie==null) {
            artwork.removeAllViews();
            // PiMedia keeps the matching poster visible until its first frame.
            movie=place(artwork,PiMedia.demo(a,plan.moves[0],120-RISE,570),0,RISE,1080,1920);
        }
    }

    private static GradientDrawable tile(int color,int radius) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(radius);
        bg.setColor(color);
        return bg;
    }

    private FrameLayout box(FrameLayout parent,int x,int y,int w,int h,int color,int radius) {
        FrameLayout v = place(parent, new FrameLayout(a), x,y,w,h);
        v.setBackground(tile(color,radius));
        return v;
    }

    private DetailsArt symbol(FrameLayout parent,DetailsArt.Symbol icon,int x,int y,int w,int h) {
        return place(parent, new DetailsArt(a,icon,lower), x,y,w,h);
    }

    private TextView text(FrameLayout parent,String value,int x,int y,int w,int h,int px,
                          Typeface face,int color,boolean center) {
        TextView t = place(parent, new TextView(a),x,y,w,h);
        t.setIncludeFontPadding(false);
        t.setGravity(Gravity.CENTER_VERTICAL | (center ? Gravity.CENTER_HORIZONTAL : Gravity.LEFT));
        t.setTypeface(face);
        t.setTextSize(TypedValue.COMPLEX_UNIT_PX,px);
        t.setTextColor(color);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        t.setText(value);
        return t;
    }

    private void preview(FrameLayout body) {
        if(a.household()) {
            boolean playable=plan.moves.length>0 && !plan.moves[0].movementId.isEmpty();
            if(playable) {
                artwork=place(body,new FrameLayout(a),0,0,1080,HERO);
                artwork.setClipChildren(true);
                updatePlayback();
            } else if(!plan.assetId.isEmpty())place(body,Library.artwork(a,plan),0,0,1080,HERO);
            place(body,new View(a),0,0,1080,HERO+1).setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[]{0x40000000,0x00000000,0x40000000,0xc0000000,0xff000000}));
        }
        boolean figure=listed && !area.isEmpty();
        int wide=figure?740:Look.WIDE;
        TextView title=Look.lines(body,plan.name,Look.SIDE,0,wide,2,58,Look.heavy(a),WHITE);
        title.setLineSpacing(2,1);
        if(Look.wide(title)>wide*1.8f)title.setTextSize(TypedValue.COMPLEX_UNIT_PX,Math.max(36,58*wide*1.8f/Look.wide(title)));
        ((FrameLayout.LayoutParams)title.getLayoutParams()).topMargin=HERO-96-Look.tall(title);
        String about=listed?Look.dots(a.minutes(a.planIndex)>0?a.minutes(a.planIndex)+" min":"",area):"Single movement";
        about=Look.dots(about,equipment());
        if(a.editedPractice())about=Look.dots(about,"Adjusted");
        else if(completed())about=Look.dots(about,"Done before");
        Look.fit(Look.words(body,about,Look.SIDE,HERO-84,wide,40,25,Look.medium(a),0xffc7c7cc),wide,25,.8f);
        if(!figure)return;
        DetailsArt muscles=symbol(body,MUSCLES,838,HERO-262,202,218);
        muscles.focus(area);
        muscles.setContentDescription("Works "+area);
    }
    private boolean completed() {
        Library.State state=shelf();
        JSONObject card=state==null?null:state.cards.get(plan.id);
        if(card!=null && card.optBoolean("completed"))return true;
        if(listed && a.household())for(Model.Record record:a.previous)
            if(plan.id.equals(record.plan.id))for(String name:record.owners)if(a.names[0].equals(name))return true;
        return false;
    }
    /** What it needs, in words. */
    private String equipment() {
        JSONArray items=display==null?null:display.optJSONArray("accessories");
        String out="";
        java.util.Set<String> had=new java.util.HashSet<>();
        for(int i=0;items!=null && i<items.length();i++) {
            String name;
            switch(items.optString(i,"").toLowerCase(Locale.US)) {
                case "handles":case "handle":name="handles";break;
                case "straightbar":case "bar":case "barbell":name="bar";break;
                case "rope":case "bench":case "mat":case "roller":name=items.optString(i).toLowerCase(Locale.US);break;
                default:continue;
            }
            if(had.add(name))out+=(out.isEmpty()?"":", ")+name;
        }
        return out.isEmpty()?out:out.substring(0,1).toUpperCase(Locale.US)+out.substring(1);
    }

    private void drawBookmark(FrameLayout v) {
        boolean saved = a.bookmarked(a.planIndex);
        v.removeAllViews();
        v.setBackground(Look.glass(32));
        place(v,new Look.Art(a,saved?Look.Mark.SAVED:Look.Mark.SAVE,WHITE,.95f),0,0,64,64);
        Look.tap(a,v,saved ? "Remove bookmark" : "Bookmark workout",32,() -> {
            a.bookmark(a.planIndex,!saved);
            drawBookmark(v);
        });
    }

    private static String prescription(Model.Move m) {
        String target = m.prescription();
        return m.weightPercentage==100 ? target : target+"  •  "+m.weightPercentage+"%";
    }

    // Rows are display references only. The workout engine retains the full
    // flattened prescription, including a separate weight for every set.
    private static final class Block {
        final int first,count,rounds,displayed;
        Block(int first,int count,int rounds,int displayed) {
            this.first=first;
            this.count=count;
            this.rounds=rounds;
            this.displayed=displayed;
        }
    }

    private JSONArray validatedSets() {
        JSONArray all=display==null?null:display.optJSONArray("sets");
        if(all==null||all.length()!=plan.moves.length)return null;
        for(int i=0;i<all.length();i++)if(all.optJSONObject(i)==null)return null;
        return all;
    }

    private String detail(int index) {
        String value=prescription(plan.moves[index]);
        if(sets==null)return value;
        JSONObject set=sets.optJSONObject(index);
        if(set.optBoolean("warmUp"))value+="  •  Warm-up";
        if(set.optBoolean("dropSet"))value+="  •  Drop set";
        return value;
    }

    private boolean identicalRounds(int start,int end,int length) {
        if(length<1 || (end-start)%length!=0)return false;
        for(int i=start+length;i<end;i++) {
            int first=start+(i-start)%length;
            Model.Move m=plan.moves[i], original=plan.moves[first];
            if((a.editedPractice() && !a.originalStep(i).movementId.equals(a.originalStep(first).movementId))
                    || !m.movementId.equals(original.movementId) || !m.name.equals(original.name)
                    || !detail(i).equals(detail(first)) || m.unweighted!=original.unweighted
                    || (m.restSeconds!=original.restSeconds &&
                    !(i==plan.moves.length-1 && m.restSeconds==0)))return false;
        }
        return true;
    }

    private void layoutBlocks() {
        if(sets==null || sets.length()==0)return;
        boolean numbered=false;
        for(int i=0;i<sets.length();i++)if(sets.optJSONObject(i).optInt("blockNumber")>0)numbered=true;
        for(int first=0;first<sets.length();) {
            JSONObject initial=sets.optJSONObject(first);
            int end=first+1;
            while(end<sets.length()) {
                JSONObject next=sets.optJSONObject(end);
                if(next.optInt("blockNumber")!=initial.optInt("blockNumber")
                        || (!numbered && next.optBoolean("blockStart")))break;
                end++;
            }
            int count=end-first, rounds=initial.optInt("repetitionTotal");
            if(rounds==0) {
                rounds=1;
                // Older custom sessions can lack round counts. Only fold
                // complete cycles within a block, never a partial match.
                for(int length=1;length<=count/2;length++) {
                    if(identicalRounds(first,end,length)) {
                        rounds=count/length;
                        break;
                    }
                }
            } else if(count%rounds!=0 || !identicalRounds(first,end,count/rounds))rounds=1;
            int steps=count/rounds;
            int declared=initial.optInt("repetitionTotal");
            blocks.add(new Block(first,steps,rounds,declared>0 && declared<=count?declared:rounds));
            first=end;
        }
    }

    /** Every movement of a block once, with all its sets, in the order they are done. */
    private void movements(FrameLayout body) {
        int count=plan.moves.length,y=HERO+10;
        if(count==0) {
            Look.words(body,"Preview only",Look.SIDE,y,Look.WIDE,50,34,Look.title(a),WHITE);
            Look.words(body,"The complete set list is unavailable for this workout.",Look.SIDE,y+54,Look.WIDE,40,24,Look.medium(a),MUTED);
            return;
        }
        if(!blocks.isEmpty())for(int b=0;b<blocks.size();b++) {
            Block block=blocks.get(b);
            int all=block.count*block.rounds,length=cycle(block.first,all);
            int sets=Math.max(block.displayed,all/length);
            String rest=rest(block.first,all);
            y=head(body,"Block "+(b+1),Look.dots(sets+(sets==1?" set":" sets"),rest),y);
            for(int j=0;j<length;j++) {
                int index=block.first+j;
                y=row(body,index,length,all/length,rest.isEmpty() && plan.moves[index].restSeconds>0?plan.moves[index].restSeconds+" sec rest":"",y,j>0);
            }
            y+=34;
        } else {
            String rest=rest(0,count);
            if(a.alone()) {
                y=head(body,"Free Lift","As many sets as you like",y);
                y=row(body,0,"See how it is done, and your history",y,false,()->movement(0,1,1));
            } else {
                y=head(body,a.household()?"Workout":"Block 1",Look.dots(plan.sets()+(plan.sets()==1?" set":" sets"),rest),y);
                for(int i=0;i<count;i++)y=row(body,i,1,1,rest.isEmpty() && plan.moves[i].restSeconds>0?plan.moves[i].restSeconds+" sec rest":"",y,i>0);
            }
            y+=34;
        }
        TextView hint=Look.lines(body,a.alone()?"":a.editedPractice()?"Movements were replaced for this workout. Tap one to change it back.":a.household()?"Tap a movement to change it or its starting weight.":"Tap a movement to set its starting weight.",
                Look.SIDE,y,Look.WIDE,2,21,Look.medium(a),Look.THIRD);
        Look.space(body,y+Look.tall(hint),190);
    }
    private int head(FrameLayout body,String name,String about,int y) {
        Look.words(body,name,Look.SIDE,y,400,50,32,Look.title(a),WHITE);
        Look.right(body,about,440,y,600,50,22,Look.medium(a),MUTED);
        return y+58;
    }
    /** After how many steps the same movements come again, whatever their sets ask for. */
    private int cycle(int first,int all) {
        for(int length=1;length<=all/2;length++) {
            boolean same=all%length==0;
            for(int i=length;same && i<all;i++) {
                Model.Move m=plan.moves[first+i],was=plan.moves[first+i%length];
                same=m.movementId.equals(was.movementId) && m.name.equals(was.name) && m.unweighted==was.unweighted
                        && (!a.editedPractice() || a.originalStep(first+i).movementId.equals(a.originalStep(first+i%length).movementId));
            }
            if(same)return length;
        }
        return all;
    }
    /** "45 sec rest" when every rest of a block is as long; the last set needs none. */
    private String rest(int first,int all) {
        int one=0;
        for(int i=first;i<first+all;i++) {
            int s=plan.moves[i].restSeconds;
            if(s==0 && i<first+all-1 && one>0)return "";
            if(s>0 && one>0 && s!=one)return "";
            if(s>0 && one==0 && i>first)return "";
            if(s>0)one=s;
        }
        return one>0?one+" sec rest":"";
    }
    /** "8 reps", "4 × 8 reps", "1 × 8 reps warm-up, 3 × 8 reps" */
    private String sets(int index,int stride,int count) {
        StringBuilder out=new StringBuilder();
        for(int i=0;i<count;) {
            String one=detail(index+i*stride);
            int n=1;
            while(i+n<count && detail(index+(i+n)*stride).equals(one))n++;
            int real=count==1?plan.moves[index].sets:n;
            out.append(out.length()==0?"":", ").append(real==1 && count==1?"":real+" × ").append(one.replace("  •  Warm-up"," warm-up").replace("  •  Drop set"," drop set").replace("  •  "," at "));
            i+=n;
        }
        return out.toString();
    }
    private int row(FrameLayout body,int index,int stride,int count,String rest,int y,boolean line) {
        return row(body,index,Look.dots(sets(index,stride,count),rest),y,line,()->movement(index,stride,count));
    }
    private int row(FrameLayout body,int index,String about,int y,boolean line,Runnable open) {
        Model.Move m=plan.moves[index];
        FrameLayout row=place(body,new FrameLayout(a),0,y,1080,112);
        if(line)Look.line(row,166,0,874);
        FrameLayout frame=Look.box(row,Look.SIDE,10,104,92,Look.FILL,18);
        frame.setClipToOutline(true);
        if(a.household()) {
            View cover=place(frame,PiMedia.cover(a,m),0,4,104,84);
            cover.setBackgroundColor(Look.FILL);
            if(cover instanceof android.widget.ImageView)((android.widget.ImageView)cover).setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        } else place(frame,a.cover(m.name),0,0,104,92);
        Look.fit(Look.words(row,m.name,166,20,790,38,27,Look.semi(a),WHITE),790,27,.8f);
        Look.words(row,about,166,59,790,32,22,Look.medium(a),MUTED);
        place(row,new Look.Art(a,Look.Mark.NEXT,Look.THIRD,.9f),1000,36,40,40);
        Look.tap(a,row,m.name+", "+about,0,open);
        return y+112;
    }

    private void movement(int index,int stride,int count) {
        Model.Move move=plan.moves[index];
        if(!a.household() || move.movementId.isEmpty()) {
            if(move.unweighted)explain(move.name,detail(index));else weights(index);
            return;
        }
        if(!move.unweighted && a.awaitWeights(()->movement(index,stride,count)))return;
        dim(0xff000000);
        previewOpen=true;
        updatePlayback();
        place(overlay,new MovementPreview(a,index,stride,count,detail(index),this::weights,
                this::controls,()->closeSheet(this)),0,0,1080,1920);
    }

    /** Both footers change the same workout setting. Keep the saved full loads
     * unchanged. Recovery is applied only for display and at practice start. */
    static void weightMode(MainActivity a,FrameLayout parent,int x,int y,boolean wide,Runnable changed) {
        int left=wide?159:143, right=wide?181:161;
        FrameLayout mode=a.tile(parent,x,y,left+right,48,0xff1d2127,24);
        FrameLayout thumb=a.tile(mode,0,0,left,48,a.accent(),24);
        TextView full=a.center(mode,"Full Weight",0,0,left,48,21,a.semi,WHITE);
        full.setLetterSpacing(-.025f);
        TextView recovery=a.center(mode,"▼   Recovery",left,0,right,48,wide?21:20,a.semi,WHITE);
        Runnable reflect=()->{
            FrameLayout.LayoutParams p=(FrameLayout.LayoutParams)thumb.getLayoutParams();
            p.leftMargin=a.recovery?left:0;
            p.width=a.recovery?right:left;
            thumb.setLayoutParams(p);
            full.setSelected(!a.recovery);
            recovery.setSelected(a.recovery);
            full.setTextColor(a.recovery?0xffb3bac5:WHITE);
            recovery.setTextColor(a.recovery?WHITE:0xffb3bac5);
        };
        reflect.run();
        for(TextView button:new TextView[]{full,recovery}) {
            boolean useRecovery=button==recovery;
            a.tap(button,useRecovery?"Recovery weight":"Full weight",()->{
                if(a.session!=null || !a.hasWindowFocus() || a.recovery==useRecovery)return;
                a.recovery=useRecovery;
                reflect.run();
                if(changed!=null)changed.run();
            });
        }
    }

    private void controls() {
        footer.removeAllViews();
        if(plan.moves.length==0) {
            Look.middle(footer,"This workout cannot start here",290,0,500,88,24,Look.semi(a),MUTED).setBackground(Look.shape(Look.FILL,44));
            return;
        }
        if(a.alone())a.recovery=false;
        FrameLayout mode=a.alone()?null:Look.box(footer,Look.SIDE,0,316,88,Look.FILL,44);
        for(int i=0;mode!=null && i<2;i++) {
            boolean recovery=i==1,on=a.recovery==recovery;
            TextView t=Look.middle(mode,recovery?"Recovery":"Full Weight",5+153*i,5,153,78,21,on?Look.semi(a):Look.medium(a),on?WHITE:MUTED);
            if(on)t.setBackground(Look.shape(Look.THUMB,39));
            t.setSelected(on);
            Look.tap(a,t,recovery?"Recovery weight":"Full weight",39,()->{
                if(a.session!=null || !a.hasWindowFocus() || a.recovery==recovery)return;
                a.recovery=recovery;
                controls();
            });
        }
        circle(Look.Mark.LINK,372,"Equipment connection",()->a.equipment(this::controls));
        circle(Look.Mark.MUSIC,472,"Music",a::controls);
        if(a.boardSelected())Look.middle(footer,"Sim board",372,-34,188,30,18,Look.semi(a),accent);
        Look.button(a,footer,"Start",576,0,364,88,accent,()->{
            if(a.household())a.setPaired(false);
            a.start();
        }).setContentDescription("Start workout");
        FrameLayout pair=circle(Look.Mark.PAIR,952,"Choose workout partner",a.household()?this::choosePartner:()->partners(true));
        if(!a.household() && !a.hasPartner()) {
            pair.setEnabled(false);
            pair.setAlpha(.35f);
        } else if(!a.household() && a.paired)Look.box(pair,66,4,16,16,accent,8);
    }
    private FrameLayout circle(Look.Mark mark,int x,String label,Runnable click) {
        FrameLayout v=Look.box(footer,x,0,88,88,Look.FILL,44);
        place(v,new Look.Art(a,mark,WHITE,1.15f),0,0,88,88);
        Look.tap(a,v,label,44,click);
        return v;
    }

    private void dim(int shade) {
        closeSheet(this);
        for (int i=0; i<getChildCount(); i++) {
            getChildAt(i).setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        }
        overlay = box(this,0,0,1080,1920,shade,0);
        overlay.setOnClickListener(v -> closeSheet(this));
        overlay.setContentDescription("Dismiss");
    }

    private void show(int height,String title) {
        dim(0xb3000000);
        sheet = place(overlay,new FrameLayout(a),130,(1920-height)/2,820,height);
        LiftSheet.shield(sheet);
        sheet.setBackground(Look.shape(Look.FILL,48));
        Look.fit(Look.middle(sheet,title,40,44,740,70,40,Look.heavy(a),WHITE),740,40,.6f);
    }

    /** next: what this page is for. It has the colour, the others are grey. */
    private void action(String label,int y,Runnable click,boolean next) {
        TextView button=Look.button(a,sheet,label,190,y,440,72,next?accent:Look.RAISED,click==null?()->{}:click);
        button.setTextSize(TypedValue.COMPLEX_UNIT_PX,25);
        if(click==null) {
            button.setAlpha(.4f);
            button.setEnabled(false);
        }
    }

    private void choosePartner(){choosePartner(a.partnerOptions(),-1,0);}

    void addedPartner(String name) {
        if(overlay!=null || !isAttachedToWindow())return;
        String[] options=a.partnerOptions();
        for(int i=0;i<options.length;i++)if(name.equals(options[i])){
            choosePartner(options,i,Math.max(0,i*154-280));
            return;
        }
    }

    private void choosePartner(String[] options,int selected,int scrollX) {
        int extra=selected>=0?48:0;
        show(640+extra,"Who is training?");
        text(sheet,options.length==0?"Add a second profile on the start page to lift together.":
                "Select a partner to start a workout together.",24,166,772,54,24,Look.medium(a),PALE,true);
        if(selected>=0)partnerFeedback(options[selected]);
        int width=options.length*154+129, viewport=Math.min(744,width);
        HorizontalScrollView scroll=place(sheet,new HorizontalScrollView(a),(820-viewport)/2,272+extra,viewport,164);
        FrameLayout chips=new FrameLayout(a);
        scroll.addView(chips,new HorizontalScrollView.LayoutParams(width,160));
        for(int i=0;i<options.length;i++) {
            int option=i;
            String partner=options[i];
            boolean chosen=i==selected;
            FrameLayout chip=box(chips,154*i,0,154,160,0,20);
            chip.setSelected(chosen);
            GradientDrawable avatar=tile(a.color(partner),57);
            if(chosen)avatar.setStroke(3,accent);
            text(chip,a.initials(partner),20,0,114,114,25,Look.semi(a),GymScreen.ink(a.color(partner)),true).setBackground(avatar);
            text(chip,partner,5,117,144,36,17,Look.semi(a),Look.SECOND,true);
            if(chosen)symbol(box(chip,97,0,32,32,accent,16),TICK,0,0,32,32);
            a.tap(chip,(chosen?"Deselect ":"Select ")+partner,
                    ()->choosePartner(options,chosen?-1:option,scroll.getScrollX()));
        }
        if(scrollX>0)scroll.post(()->scroll.scrollTo(scrollX,0));
        FrameLayout add=box(chips,width-129,0,129,160,0,20);
        symbol(add,PLUS,0,0,129,116);
        a.tap(add,"Add profile",()->{
            int x=scroll.getScrollX();
            show(440,"Add a profile?");
            text(sheet,"Open profile setup to add a workout partner?",20,145,780,56,24,Look.medium(a),PALE,true);
            action("Add Profile",235,()->{closeSheet(this);a.addProfile();},true);
            action("Cancel",323,()->choosePartner(options,selected,x),false);
        });
        action("Start Partner Workout",504+extra,selected<0?null:()->{
            closeSheet(this);
            if(!java.util.Arrays.equals(a.partnerOptions(),options)) {
                choosePartner(a.partnerOptions(),-1,0);
                return;
            }
            a.pickPartner(selected);
            if(!a.hasPartner() || !options[selected].equals(a.names[1]))return;
            a.setPaired(true);
            a.start();
        },true);
    }

    private void partnerFeedback(String name) {
        // Each step has two turns. Only the original plan has a supplied solo
        // duration, and a partner's actual pace and rest can vary.
        long minutes=listed && !a.editedPractice() && plan.durationSeconds>0
                ?Math.round(2.0*plan.durationSeconds/60.0):0;
        String prefix="Workout with ",suffix=minutes>0?" for about "+minutes+" min":"";
        TextView label=text(sheet,"",24,214,772,46,21,Look.medium(a),Look.SECOND,true);
        float space=768-label.getPaint().measureText(prefix+suffix);
        if(Guest.NAME.equals(name)){label.setTextSize(TypedValue.COMPLEX_UNIT_PX,18);label.setText(Guest.SHARED);return;}
        label.setText(prefix+TextUtils.ellipsize(name,label.getPaint(),space,TextUtils.TruncateAt.END)+suffix);
        label.setContentDescription(prefix+name+suffix);
    }

    private void partners(boolean selected) {
        show(684,"Who is training?");
        String partner = a.names[1];
        text(sheet,"Select a partner to start a workout together.",24,166,772,54,24,Look.medium(a),PALE,true);
        text(sheet,selected ? "Workout with "+partner : "Solo workout",20,214,780,46,21,Look.medium(a),Look.SECOND,true);
        FrameLayout chip = box(sheet,269,320,154,160,0,20);
        GradientDrawable avatar = tile(a.color(partner),57);
        if (selected) avatar.setStroke(3,accent);
        text(chip,a.initials(partner),20,0,114,114,25,Look.semi(a),GymScreen.ink(a.color(partner)),true).setBackground(avatar);
        text(chip,partner,5,117,144,36,17,Look.semi(a),Look.SECOND,true);
        if (selected) {
            FrameLayout tick = box(chip,97,0,32,32,accent,16);
            symbol(tick,TICK,0,0,32,32);
        }
        a.tap(chip,selected ? "Deselect "+partner : "Select "+partner,() -> partners(!selected));
        FrameLayout add = box(sheet,423,320,129,160,0,20);
        symbol(add,PLUS,0,0,129,116);
        a.tap(add,"Choose profiles",() -> {closeSheet(this);a.profile();});
        action(selected ? "Start Partner Workout" : "Start Solo Workout",560,() -> {
            closeSheet(this);
            a.setPaired(selected);
            a.start();
        },true);
    }

    private void explain(String title,String note) {
        show(384,title);
        text(sheet,note,20,150,780,52,24,Look.medium(a),PALE,true);
        action("Done",250,() -> closeSheet(this),true);
    }

    private void clearEdits() {
        if(a.awaitWeights(this::clearEdits))return;
        show(440,"Reset starting weights?");
        text(sheet,"Restore starting weights. Saved history stays intact.",
                24,144,772,60,23,Look.medium(a),PALE,true);
        action("Reset",235,() -> {
            a.resetLoads();
            closeSheet(this);
        },true);
        action("Cancel",323,() -> closeSheet(this),false);
    }

    private void previewMovement(int index,int[] pending) {
        Model.Move m=plan.moves[index];
        if(!a.household() || m.movementId.isEmpty()){
            explain(m.name,detail(index));
            return;
        }
        show(1100,m.name);
        previewOpen=true;
        updatePlayback();
        text(sheet,detail(index),28,145,764,50,26,Look.medium(a),PALE,true);
        FrameLayout demo=box(sheet,208,215,404,718,0xff000000,24);
        demo.setClipToOutline(true);
        // Playback is asynchronous. Keep the matching cover if no clip is available.
        View movie=PiMedia.demo(a,m);
        movie.setBackgroundColor(0x00000000);
        place(demo,movie,0,0,404,718);
        action(!m.unweighted?"Back to Weights":"Done",975,() -> {
            if(!m.unweighted)weights(index,pending);
            else closeSheet(this);
        },false);
    }

    private void weights(int index) {
        if(a.awaitWeights(() -> weights(index)))return;
        weights(index,null);
    }

    private String setNumber(int index) {
        for(Block block:blocks) {
            if(index<block.first || index>=block.first+block.rounds*block.count || block.rounds<=1)continue;
            return "Set "+(1+(index-block.first)/block.count)+" of "+block.rounds;
        }
        return "Step "+(index+1);
    }

    private void weights(int index,int[] pending) {
        Model.Move m = plan.moves[index];
        boolean preview=a.household() && !m.movementId.isEmpty(),bar=a.weights().isBar(index);
        show(a.household() && !preview?688:776,m.name);
        String subtitle = (a.household()?setNumber(index):m.sets + (m.sets==1 ? " set" : " sets"))
                + " · "+Look.dots(detail(index))+(a.household()?" · Starting weight":" · Simulated weight");
        text(sheet,subtitle,16,145,788,48,24,Look.medium(a),PALE,true);
        StartWeights page = a.weights();
        int[] edits = new int[a.hasPartner()?2:1];
        for (int i=0; i<edits.length; i++) {
            edits[i]=pending==null?page.weight(i,index,false):pending[i];
            int owner = i;
            int y = 218+114*i;
            text(sheet,a.names[i],58,y,255,a.household()?48:80,29,Look.semi(a),a.color(a.names[i]),false);
            TextView source=a.household()?text(sheet,"",58,y+45,255,31,19,Look.medium(a),PALE,false):null;
            TextView value = text(sheet,"",402,y,202,80,bar?30:36,Look.semi(a),WHITE,true);
            Runnable refresh = () -> {
                value.setText(page.text(index,edits[owner]));
                if(source!=null)source.setText(edits[owner]==StartWeights.NEEDED?"Enter before lifting":page.where(owner,index,edits[owner]));
            };
            refresh.run();
            for (int step : new int[]{-1,1}) {
                TextView adjust = text(sheet,step<0 ? "−" : "+",step<0?320:606,y,80,80,40,Look.medium(a),WHITE,true);
                adjust.setBackground(tile(Look.RAISED,40));
                a.tap(adjust,(step<0?"Decrease ":"Increase ")+a.names[i]+" weight",() -> {
                    edits[owner] = page.step(index,edits[owner],step);
                    refresh.run();
                });
            }
        }
        String limit=page.limit();
        text(sheet,!limit.isEmpty()?limit+(a.recovery?" Recovery caps the set at 80%.":""):a.recovery ? "Recovery caps the set at 80%. Adjust full weight here." : "Full weight for this workout.",
                24,430,772,46,21,Look.medium(a),Look.SECOND,true);
        action("Apply",490,() -> {
            for (int i=0; i<edits.length; i++) page.edit(i,index,edits[i]);
            closeSheet(this);
        },true);
        action("Cancel",576,() -> closeSheet(this),false);
        if(preview)action("Preview Movement",662,()->{
            previewMovement(index,edits);
        },false);
        else if (!a.household()) action(Demo.available(a,m.name)?"Change Demo":"Link Demo",662,() -> a.pickDemo(m.name),false);
    }
}
