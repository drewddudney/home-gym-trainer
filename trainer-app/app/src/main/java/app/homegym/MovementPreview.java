package app.homegym;

import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.TextView;
import org.json.JSONException;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import app.homegym.Model.Move;
import static app.homegym.GymScreen.*;

/** The page of a movement before the workout: replace it, or set the starting weight of each set.
 *  Set actions refer to the steps of the original plan. */
final class MovementPreview extends MovementPage {
    interface Editor { void open(int index); }
    private static final ExecutorService LOOK=Executors.newSingleThreadExecutor();
    private final Household.Member owner;
    private final Model.Plan recipe;
    private final Move move;
    private final boolean replaceable;
    private final int first, stride, count;
    private final String detail;
    private final Editor edit;
    private final Runnable detailsChanged;
    private final List<Runnable> weightLabels=new ArrayList<>();
    private Map<String,JSONObject> movements=Collections.emptyMap();

    MovementPreview(MainActivity a,int first,int stride,int count,String detail,Editor edit,Runnable changed,Runnable dismiss) {
        super(a,a.primary,card(a,a.plan().moves[first],Collections.<String,JSONObject>emptyMap()),
                card(a,a.canReplace(first)?a.originalStep(first):a.plan().moves[first],Collections.<String,JSONObject>emptyMap()),dismiss);
        this.first=first;this.stride=stride;this.count=count;this.detail=detail;this.edit=edit;
        detailsChanged=changed;owner=a.primary;recipe=a.plan();move=recipe.moves[first];
        replaceable=a.canReplace(first);
        onExtra=!replaceable;
        refresh();
        look();
    }
    /** Until the catalogue is read the loader's short form of it says which equipment. */
    private static Card card(MainActivity a,Move m,Map<String,JSONObject> movements) {
        JSONObject about=movements.get(m.movementId);
        if(about==null) {
            JSONObject all=a.dashboard.optJSONObject("movementPicker"),row=all==null?null:all.optJSONObject(m.movementId);
            try {
                about=new JSONObject().put("onMachine",row!=null && row.optBoolean("cables"))
                        .put("onMachineInfo",new JSONObject().put("accessory",row==null?"":row.optString("accessory")));
            } catch(JSONException impossible){throw new IllegalStateException(impossible);}
        }
        return new Card(m.movementId,m.name,m.assetId,about,m);
    }
    private void look() {
        Move from=a.canReplace(first)?a.originalStep(first):move;
        LOOK.execute(()->{
            Map<String,JSONObject> all=Recipes.movements(a.getApplicationContext());
            if(all==null)all=Collections.emptyMap();
            List<Matches.Pick> found=new ArrayList<>();
            if(replaceable) {
                LiftTurn t=new LiftTurn();
                t.movementId=move.movementId;t.originalMovementId=from.movementId.equals(move.movementId)?"":from.movementId;
                found=Matches.best(new Workout("",new String[]{owner.uid},new String[]{owner.profileId},new String[]{owner.name},new String[]{""},new JSONObject(),"",0,true),0,t,all);
            }
            Map<String,JSONObject> known=all;
            List<Matches.Pick> picks=found;
            post(()->{
                if(!isAttachedToWindow())return;
                movements=known;
                know(card(a,move,known),card(a,from,known));
                List<Card> best=new ArrayList<>();
                List<Card> all1=replaceable?all():new ArrayList<>();
                for(Matches.Pick p:picks)for(Card c:all1)if(c.id.equals(p.movementId))best.add(c);
                if(best.isEmpty() && replaceable)for(Move m:a.alternatives(first,false))if(best.size()<Matches.MOST+1)best.add(card(a,m,known));
                matches(best);
            });
        });
    }

    @Override boolean replaceable(){return replaceable;}
    @Override List<Card> all() {
        List<Card> out=new ArrayList<>();
        for(Move m:a.alternatives(first,true))out.add(card(a,m,movements));
        return out;
    }
    @Override void save(Card c){apply((Move)c.data);}
    private void apply(Move choice) {
        if(!isAttachedToWindow() || !a.hasWindowFocus() || a.session!=null ||
                owner!=a.primary || a.plan()!=recipe || !a.canReplace(first))return;
        // A timer-only preview may have opened while other sets were loading.
        if(a.awaitWeights(()->apply(choice)))return;
        a.replaceForPractice(first,stride,count,choice);
    }
    @Override void info() {
        a.ask("Replace movement","Tap a movement to look at it. Save Adjustments puts it in place of "+recipe.moves[first].name+" for "+count+(count==1?" set":" sets")
                +" of this workout. The workout itself keeps its plan, and the original is one tap away.",new String[0],i->{});
    }
    /** The same setting as in the foot of the page below. */
    @Override void foot(FrameLayout front) {
        if(move.unweighted)return;
        FrameLayout mode=place(front,new FrameLayout(a),0,0,1080,1920);
        mode(mode);
    }
    private void mode(FrameLayout at) {
        at.removeAllViews();
        weight(a,at,a.recovery,i->{
            boolean recovery=i==1;
            if(a.session!=null || !a.hasWindowFocus() || a.recovery==recovery)return;
            a.recovery=recovery;
            mode(at);
            detailsChanged.run();
            // Keep the movie and the scroll position through a mode change.
            for(Runnable update:weightLabels)update.run();
        });
    }
    @Override String extra(){return move.unweighted?replaceable?"Planned Sets":"Sets":"Starting Weights";}
    @Override void refresh(){if(weightLabels!=null)weightLabels.clear();super.refresh();}
    @Override void extra(FrameLayout front) {
        StartWeights page=move.unweighted?null:a.weights();
        int people=page!=null && a.hasPartner()?2:1,wide=page!=null?200:250;
        String[] goal=Look.dots(detail).split(" · ",2);
        FrameLayout row=rail(a,front,2*Look.SIDE-16+(wide+16)*count);
        for(int i=0;i<count;i++) {
            int index=first+i*stride;
            FrameLayout card=Look.box(row,Look.SIDE+i*(wide+16),0,wide,people==2?262:page==null && goal.length<2?146:206,Look.FILL,28);
            String name="Set "+(i+1);
            Look.words(card,name,24,18,120,34,22,Look.medium(a),Look.SECOND);
            if(page==null) {
                Look.words(card,"",24,62,wide-34,60,44,Look.heavy(a),Look.LABEL).setText(amount(a,goal[0],20));
                if(goal.length>1)Look.lines(card,goal[1],24,126,wide-48,2,20,Look.medium(a),Look.SECOND);
                continue;
            }
            place(card,new CustomBuilder.Sign(a,CustomBuilder.Sign.EDIT,Look.THIRD,.9f),wide-56,15,40,40);
            for(int owner=0;owner<people;owner++) {
                int lifter=owner,y=people==2?64+owner*96:84;
                if(people==2)Look.words(card,a.names[owner],24,y,wide-40,28,20,Look.medium(a),Look.SECOND);
                TextView value=Look.words(card,"",24,people==2?y+28:y,wide-34,people==2?48:64,people==2?38:52,Look.heavy(a),Look.LABEL);
                Runnable update=()->{
                    String w=page.text(index,page.weight(lifter,index,a.recovery));
                    boolean known=Character.isDigit(w.charAt(0));
                    value.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,known?people==2?38:52:27);
                    value.setText(amount(a,w,people==2?20:22));
                };
                weightLabels.add(update);
                update.run();
            }
            Look.tap(a,card,"Edit starting weight for "+name,28,()->edit.open(index));
        }
    }
}
