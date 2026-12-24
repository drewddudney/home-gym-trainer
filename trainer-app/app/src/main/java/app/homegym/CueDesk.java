package app.homegym;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** The coaching cues of the running workout: which turn listens, which cue is on the screen, what is saved with a set.
 *  LiftSession tells it what happens. It answers with words only and never asks for weight. Main thread. */
final class CueDesk {
    private final LiftHost host;
    private final LiftJournal journal;
    private final Map<Integer,CueRules> open=new HashMap<>();      // by turn id, until the set is saved
    private CueRules now;                                          // the turn with weight on
    private CueRules.Tip shown;
    private int turn,saved;                                        // whose cue that is; the set that was saved last
    private long ends;
    private List<CueRules.Tip> seen=Collections.emptyList();       // in that set

    CueDesk(LiftHost host,LiftJournal journal){this.host=host;this.journal=journal;}

    /** The rules for the rep counter; when this movement has cues, with somebody who listens to the cables. */
    RepRules listen(LiftTurn t) {
        CueRules c=open.get(t.id);
        if(c==null || c.motion==null)open.put(t.id,c=new CueRules(t.id,t.movementId,host.tips(),t.rules.counts,t.goal,t.seconds));
        return c.motion==null?t.rules:t.rules.with(c.motion);
    }
    void began(LiftTurn t) {
        shown=null;now=open.get(t.id);
        if(now!=null)now.begin(t.reps());
    }
    /** reps: of the whole turn so far. */
    void moved(int reps){if(now!=null)now.moved(reps,host.now(),host.wall());}
    void rep(RepResult r){if(now!=null)now.rep(r,host.now(),host.wall());}
    /** Weight is off: what still waits is decided at once. */
    void over(LiftTurn t,int reps) {
        moved(reps);
        choose(t,true,0);
        now=null;
    }
    /** leftMs: until the clock of the set is over. True when the screen changes. */
    boolean tick(LiftTurn t,long leftMs) {
        boolean came=choose(t,false,leftMs);
        if(shown==null || host.now()<ends)return came;
        shown=null;
        return true;
    }
    private boolean choose(LiftTurn t,boolean atOnce,long leftMs) {
        CueRules.Tip tip=now==null || now.turn!=t.id?null:now.due(host.now(),atOnce,leftMs);
        if(tip==null)return false;
        shown=tip;turn=t.id;ends=host.now()+CueRules.SHOWN_MS;     // a newer one takes the place of the one before
        now.seen(tip);
        host.tip(tip,t);
        return true;
    }
    /** Before the set itself: then it leaves with its cues, and only once. */
    void save(LiftTurn t) {
        CueRules c=open.remove(t.id);
        if(c==null)return;
        List<CueRules.Tip> on=new ArrayList<>();
        for(CueRules.Tip tip:c.said()){journal.cue(t,tip.json(t.reps()));if(tip.shown)on.add(tip);}
        saved=t.id;seen=on;
    }
    void show(LiftView v) {
        boolean set=v.stage==LiftView.Stage.LIFTING || v.stage==LiftView.Stage.SHORT;
        v.tip=set && shown!=null && turn==v.token?shown.rule.text:"";
        v.tips=seen;v.tipsOf=saved;
    }
}
