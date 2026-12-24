package app.homegym;

import java.util.List;

/** What LiftSession needs from its surroundings. Real: LiftFlow (E). Tests: a fake with a hand-moved clock. */
interface LiftHost {
    long now();                                // elapsedRealtime ms
    long wall();                               // currentTimeMillis
    void changed(LiftView view);
    void cue(Cue cue,LiftTurn turn);
    /** Conditions and words for the coaching cues, for all movements. Empty = none. */
    default List<CueRules.Rule> tips(){return java.util.Collections.emptyList();}
    /** This cue is on the screen now. */
    default void tip(CueRules.Tip tip,LiftTurn turn){}
    /** This movement in the catalogue, null = not known here. */
    default org.json.JSONObject movement(String id){return null;}
    /** Ask the home server for the weights of the open turns. It wants the whole plan, as it is after an exchange or a new partner; the page may
     *  not have been shown that yet. The answer comes back through LiftSession.suggested(), or
     *  unknown() where it knows no weight, or offline() when it cannot be asked. */
    void refreshWeights(Workout w,List<LiftTurn> plan,List<LiftTurn> open);
}
