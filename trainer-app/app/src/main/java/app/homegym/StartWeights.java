package app.homegym;

import android.content.Context;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import app.homegym.Model.Entry;
import app.homegym.Model.Move;
import app.homegym.Model.Plan;

/** The weights on the workout page, by lifter (0 and 1) and step of the plan. With weight control each one is the setting the dial
 *  will show: the same turns, the same question to the home server and the same WeightRule. So page and dial never name two numbers.
 *  Sets written down by hand stay with whole pounds per arm, as their rows are stored. Tenths of a pound per arm; screen thread, except find. */
final class StartWeights {
    /** Nobody knows a weight: the lifter sets it. */
    static final int NEEDED=Session.NEEDS_WEIGHT;

    /** How the trainer plays a step. */
    static final class Shape {
        final Modes modes;final boolean bar;final int reps,percent;
        Shape(Modes modes,boolean bar,int reps,int percent){this.modes=modes;this.bar=bar;this.reps=reps;this.percent=percent;}
        Shape(LiftTurn t){this(t.modes,t.rules.bar,WeightRule.repsFor(t.goal,t.seconds),LiftPlan.percent(t.recipe));}
        /** From an effective weight in pounds per arm, as the server and the history name it. easier = recovery. */
        LoadSpec of(double total,boolean easier,int cap){return WeightRule.spec(easier?total*LiftFlow.easier(percent):total,reps,modes,bar,cap);}
        /** From a weight somebody set on the page: this is the number on the dial. */
        LoadSpec set(int tenths,boolean easier,int cap){return WeightRule.at(easier?(int)Math.round(tenths*LiftFlow.easier(percent)):tenths,modes,bar,cap);}
    }
    /** What find() read. shapes null = not stored here. totals: the server's answer, last: from sets lifted here. */
    static final class Found {
        final Shape[] shapes;final double[][] totals,last;
        final boolean[] asked=new boolean[2];       // the server has answered for this person
        Found(int steps){shapes=new Shape[steps];totals=new double[2][steps];last=new double[2][steps];}
    }
    static final String NONE="No history",LAST="From history",SAVED="Saved suggestion",ASKED="Suggested";

    final Plan plan,source;                        // source: the workout as it is stored; plan: with movements exchanged on the page
    boolean known;                                 // find() has answered for this page
    private final String[] who;                    // identity of each lifter, "" = nobody
    private final Shape[] shapes;
    private final double[][] totals;
    private final String[][] from;
    private final boolean[][] silent;              // the server was asked and knows no weight: the dial starts at 5 lb
    private final Map<String,Integer> edits=new HashMap<>();   // by person, step and movement: an exchange back finds its own again
    private boolean dial;
    private int cap=LoadSpec.MAX;

    StartWeights(Plan plan,Plan source,String[] who) {
        this.plan=plan;this.source=source;this.who=who;
        int n=plan.moves.length;
        shapes=new Shape[n];totals=new double[2][n];from=new String[2][n];silent=new boolean[2][n];
        for(int i=0;i<n;i++) {
            Move m=plan.moves[i];
            shapes[i]=new Shape(new Modes(0,0,0,0,LoadSpec.SPOT_OFF),false,WeightRule.repsFor(m.target,m.seconds),m.weightPercentage);
            from[0][i]=from[1][i]=NONE;
        }
    }
    /** dial = the trainer will give this weight, never more than cap. Else reps are written down by hand. */
    StartWeights mode(boolean dial,int cap){this.dial=dial;this.cap=cap;return this;}
    /** Why the numbers go no higher, "" without a limit. */
    String limit(){return dial && cap<LoadSpec.MAX?"Weight limit: "+WeightLimit.name(cap)+" per arm.":"";}
    void bar(int step){Shape s=shapes[step];shapes[step]=new Shape(s.modes,true,s.reps,s.percent);}
    boolean isBar(int step){return shapes[step].bar;}
    void total(int owner,int step,double lb,String where) {
        if(plan.moves[step].unweighted || !(lb>0))return;
        totals[owner][step]=lb;from[owner][step]=where;
    }
    /** For the dial. */
    double[][] totals() {
        double[][] all={totals[0].clone(),totals[1].clone()};
        for(int o=0;o<2;o++)for(int i=0;i<all[o].length;i++)if(silent[o][i])all[o][i]=0;
        return all;
    }

    /** The weight on the page. 0 = a step without weight. */
    int weight(int owner,int step,boolean recovery) {
        if(plan.moves[step].unweighted)return 0;
        Integer mine=edits.get(key(owner,step));
        return mine!=null?set(step,mine,recovery):start(owner,step,recovery);
    }
    private int start(int owner,int step,boolean recovery) {
        double lb=totals[owner][step];
        if(lb<=0 || (dial && silent[owner][step]))return NEEDED;
        return dial?shapes[step].of(lb,recovery,cap).base:whole(step,(int)Math.round(lb),recovery);
    }
    private int set(int step,int tenths,boolean recovery) {
        return dial?shapes[step].set(tenths,recovery,cap).base:whole(step,(int)Math.round(tenths/10.0),recovery);
    }
    private int whole(int step,int lb,boolean recovery) {
        lb=Math.max(Session.MIN_WEIGHT,Math.min(Session.MAX_WEIGHT,lb));
        return 10*(recovery?WeightMemory.recovery(plan.moves[step],lb):lb);
    }
    /** One tap on + or -: a pound per arm, for a bar on the dial half a pound per arm. */
    int step(int step,int tenths,int way) {
        if(tenths==NEEDED)return dial?LoadSpec.MIN:10*Session.MIN_WEIGHT;
        if(!dial)return whole(step,tenths/10+way,false);
        Shape s=shapes[step];
        return WeightRule.step(s.set(tenths,false,cap),s.modes,s.bar,way,cap).base;
    }
    /** The full weight somebody chose for a step. */
    void edit(int owner,int step,int tenths) {
        if(tenths==NEEDED || tenths==start(owner,step,false))edits.remove(key(owner,step));
        else edits.put(key(owner,step),tenths);
    }
    /** Only what was changed on the page, 0 = not. */
    int[][] edits() {
        int[][] all=new int[2][plan.moves.length];
        for(int o=0;o<2;o++)for(int i=0;i<all[o].length;i++) {
            Integer mine=edits.get(key(o,i));
            if(mine!=null && !plan.moves[i].unweighted)all[o][i]=set(i,mine,false);
        }
        return all;
    }
    String where(int owner,int step,int tenths) {
        return tenths!=start(owner,step,false)?"Manual":dial && silent[owner][step]?NONE:from[owner][step];
    }
    void clear(){edits.clear();}
    /** The page goes on with another partner or another movement: everybody's own changes stay, and the numbers of steps that are the same. */
    StartWeights keep(StartWeights before) {
        edits.putAll(before.edits);
        if(before.plan.moves.length==plan.moves.length)for(int i=0;i<plan.moves.length;i++) {
            if(before.plan.moves[i]!=plan.moves[i])continue;
            shapes[i]=before.shapes[i];
            for(int o=0;o<2;o++)if(!who[o].isEmpty() && who[o].equals(before.who[o])){
                totals[o][i]=before.totals[o][i];from[o][i]=before.from[o][i];silent[o][i]=before.silent[o][i];
            }
        }
        return this;
    }
    /** For the page where reps are written down: whole pounds per arm. */
    int[] pounds(int owner,boolean recovery) {
        boolean was=dial;
        dial=false;
        int[] all=new int[plan.moves.length];
        for(int i=0;i<all.length;i++){int w=weight(owner,i,recovery);all[i]=w==NEEDED?NEEDED:w/10;}
        dial=was;
        return all;
    }
    private String key(int owner,int step){return (who[owner].isEmpty()?""+owner:who[owner])+"/"+step+"/"+plan.moves[step].movementId;}

    /** The bar hangs on both arms: the page and the dial name the sum. */
    String text(int step,int tenths){return text(tenths,isBar(step));}
    static String text(int tenths,boolean bar) {
        return tenths==NEEDED?"Set weight":bar?tenths/5+" lb total":tenths/10+(tenths%10==0?"":".5")+" lb";
    }

    void learn(Found f) {
        known=true;
        for(int i=0;i<shapes.length;i++) {
            if(f.shapes[i]!=null)shapes[i]=f.shapes[i];
            for(int o=0;o<2;o++) {
                silent[o][i]=f.asked[o] && f.shapes[i]!=null && f.totals[o][i]<=0;
                if(f.totals[o][i]>0)total(o,i,f.totals[o][i],ASKED);
                else if(!from[o][i].equals(SAVED) && !from[o][i].equals(ASKED))total(o,i,f.last[o][i],LAST);
            }
        }
    }

    /** Not on the screen thread. The turns of this workout as LiftFlow would start them, and for each person what the server says to them. */
    static Found find(Context c,Plan plan,Plan source,Household.Member[] who,boolean simulated,boolean ask,Trouble trouble) {
        Found f=new Found(plan.moves.length);
        ModeLock.read(c);
        Recipes.open(c);
        Recipes.Preview preview=Recipes.preview();
        Map<String,JSONObject> all=preview.rows;
        JSONObject recipe=null;                    // from the server, where nothing is stored
        for(int i=0;i<who.length;i++) {
            Household.Member m=who[i];
            if(m==null)continue;
            try {
                JSONObject detail=Recipes.get(c,source.id,m);
                if(detail!=null && !source.recipeDigest.isEmpty() && !source.recipeDigest.equals(PiPlans.recipeDigest(detail,source.kind)))detail=null;
                boolean guest=Guest.is(m.uid);         // nobody at home knows a weight for a guest
                if(detail==null && ask && i==0 && !guest)try(PiClient client=new PiClient(m.profileId,m.name)) {
                    if(m.uid.equals(client.uid))recipe=PiWeights.recipe(client,source);
                }
                if(detail==null)detail=recipe;
                if(detail==null)continue;
                Workout w=new Workout("",new String[]{m.uid},new String[]{m.profileId},new String[]{m.name},new String[]{""},detail,plan.kind,0,simulated);
                List<LiftTurn> turns;
                LiftTurn[] steps;
                try {
                    turns=LiftFlow.swapped(LiftPlan.read(detail,all,w),source,plan,all,simulated);
                    steps=steps(turns,plan);
                } catch(LiftPlan.Refused byHand) {     // not with weight, but its reps can be written down
                    if(ask && plan==source && !guest)try(PiClient client=new PiClient(m.profileId,m.name)) {
                        int[] lb=m.uid.equals(client.uid)?PiWeights.read(client,source,detail):new int[0];
                        for(int s=0;s<lb.length;s++)f.totals[i][s]=lb[s];
                    }
                    continue;
                }
                Records.recall(w);
                for(int s=0;s<steps.length;s++)if(steps[s]!=null && steps[s].onMachine()) {
                    f.shapes[s]=new Shape(steps[s]);
                    f.last[i][s]=Records.guess(w,steps[s]);
                }
                f.asked[i]=guest;
                if(!ask || guest)continue;
                Map<Integer,Double> answer;
                try(HouseholdRoute.Snapshot route=new HouseholdRoute.Snapshot(true)) {
                    answer=LiftWeights.fetch(w,0,turns);
                    route.requireIntact();
                }
                f.asked[i]=true;
                for(int s=0;s<steps.length;s++) {
                    Double lb=steps[s]==null || plan.moves[s].unweighted?null:answer.get(steps[s].id);
                    if(lb!=null)f.totals[i][s]=lb;
                }
            } catch(Exception e){trouble.happened(e);}
        }
        preview.done();
        return f;
    }
    interface Trouble {void happened(Exception e);}
    /** The first turn of each step. */
    static LiftTurn[] steps(List<LiftTurn> turns,Plan plan) throws LiftPlan.Refused {
        List<String> ids=LiftFlow.steps(turns);
        if(ids.size()!=plan.moves.length)throw new LiftPlan.Refused("Other steps");
        LiftTurn[] first=new LiftTurn[ids.size()];
        for(LiftTurn t:turns) {
            int i=ids.indexOf(t.setId);
            if(i>=0 && first[i]==null && t.movementId.equals(plan.moves[i].movementId))first[i]=t;
        }
        return first;
    }

    /** Without an answer of the server: what this person lifted last, along the rep curve when more reps are planned now. 0 = never. */
    static double last(Household.Member who,Move m) {
        Entry e=who==null || m.unweighted?null:who.last(m);
        if(e==null)return 0;
        double ratio=Math.min(RepCounter.curve(WeightRule.repsFor(m.target,m.seconds))/RepCounter.curve(e.reps),1);
        return Math.max(Math.rint(e.weight*m.weightPercentage/100.0*ratio*2)/2,.5);            // half pounds, as the server
    }
}
