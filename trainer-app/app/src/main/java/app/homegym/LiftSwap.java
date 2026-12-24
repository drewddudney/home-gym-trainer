package app.homegym;

import android.widget.FrameLayout;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** The page of one movement during a workout: replace it, take it easier, look at its history, or go to it.
 *  LiftFlow opens it with weight off only and gives it the matches. */
final class LiftSwap extends MovementPage {
    interface Owner {
        void swap(LiftTurn from,Matches.Pick to);
        /** Recovery weight for this movement; null = it cannot be changed any more. */
        Boolean light(LiftTurn t);
        void light(LiftTurn t,boolean on);
        void go(LiftTurn t);
        void about(String title,String text);
        void close();
    }
    private final Owner owner;
    private LiftTurn turn;
    private final Map<String,JSONObject> movements;
    private final boolean free;
    private boolean now;

    /** turn: the first open set of the movement, or, when all are done, its last one. now: it is the current one. */
    LiftSwap(MainActivity a,Household.Member who,LiftTurn turn,boolean free,boolean now,Map<String,JSONObject> movements,Owner owner) {
        super(a,who,card(turn.movementId,turn.name,turn.assetId,movements),original(turn,free,movements),owner::close);
        this.turn=turn;this.free=free;this.now=now;this.movements=movements;this.owner=owner;
        refresh();
    }
    private static Card card(String id,String name,String asset,Map<String,JSONObject> movements) {
        JSONObject m=movements.get(id);
        return new Card(id,name,asset==null?"":asset,m,m==null?null:new Matches.Pick(m,false));
    }
    private static Card original(LiftTurn t,boolean free,Map<String,JSONObject> movements) {
        JSONObject m=free || t.originalMovementId.isEmpty()?null:movements.get(t.originalMovementId);
        if(m==null)return card(t.movementId,t.name,t.assetId,movements);
        Matches.Pick p=new Matches.Pick(m,true);
        return new Card(p.movementId,p.name,p.assetId,m,p);
    }
    /** The workout went on below the page. It is still about this movement, but its next open set is another one. */
    void follow(LiftTurn turn,boolean now) {
        if(this.turn==turn && this.now==now)return;
        this.turn=turn;this.now=now;
        again();
    }
    void found(List<Matches.Pick> picks) {
        List<Card> all=new ArrayList<>();
        for(Matches.Pick p:picks)if(!free || FreeLift.fits(p.movement))all.add(card(p));
        matches(all);
        if(free && all.isEmpty())list();               // "Handle Move" is like nothing else: straight to all of them
    }
    private static Card card(Matches.Pick p){return new Card(p.movementId,p.name,p.assetId,p.movement,p);}

    @Override boolean replaceable(){return turn!=null && turn.status!=LiftTurn.Status.DONE;}
    @Override List<Card> all() {
        List<Card> out=new ArrayList<>();
        if(free)for(JSONObject m:movements.values())           // any movement with the handles, the bar ...
            if(m.optBoolean("isGeneric") && "published".equals(m.optString("publishState")) && !m.optBoolean("customMovement") && FreeLift.fits(m))
                out.add(card(new Matches.Pick(m,false)));
        for(Matches.Pick p:Matches.all(movements))if(!free || FreeLift.fits(p.movement))out.add(card(p));
        return out;
    }
    @Override void save(Card c){if(c.data!=null)owner.swap(turn,(Matches.Pick)c.data);}
    @Override String saveLabel(){return free?"Change Movement":super.saveLabel();}
    @Override void info() {
        owner.about(free?"Change movement":"Replace movement",free?"Tap a movement to look at it. Change Movement takes it from your next set on. The sets you did stay."
                :"Tap a movement to look at it. Save Adjustments puts it in place of "+plan.name+" for every set that is still open. The sets you did stay, and the saved workout keeps its plan.");
    }
    @Override void foot(FrameLayout front) {
        Boolean light=owner.light(turn);
        if(light!=null) {
            boolean on=light;
            weight(a,front,on,i->{if(on!=(i==1)){owner.light(turn,i==1);refresh();}});
        }
        if(!now && turn.status!=LiftTurn.Status.DONE)
            Look.button(a,front,"Go to This Set",light==null?Look.SIDE:372,FOOT,250,88,Look.FILL,()->owner.go(turn)).setContentDescription("Go to "+plan.name.toLowerCase(Locale.US));
    }
}
