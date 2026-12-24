package app.homegym;

import org.json.JSONObject;
import java.util.ArrayList;
import java.util.List;

/** One thing to do. The workout is a list of these in playing order. Final fields come from the recipe,
 *  the rest is written only by LiftSession on the main thread. */
final class LiftTurn {
    enum Kind {REPS,TIMED,FLOOR,REST}          // FLOOR = timed, off the machine
    enum Status {OPEN,DONE,SKIPPED}
    static final int EVERYONE=-1;

    int id;                                    // > 0, unique in the workout, the token for LiftControl
    Kind kind;
    int lifter;                                // index into Workout.uids, EVERYONE for FLOOR and REST
    String[] rows;                             // saved row id per lifter; null where this lifter has none
    JSONObject recipe;                         // the untouched set row from /v6/api/workouts/{id}
    JSONObject played;                         // that row as it is with the movement it was changed to, null = as planned
    String setId,movementId,originalMovementId,name,assetId;   // originalMovementId "" unless swapped
    int side=-1;                               // -1 none, 0 first side, 1 second side
    int goal,seconds,percent=100;              // REPS with seconds>0 = reps and clock on one set
    boolean light;                             // recovery weight: at most 80 % of the full weight, percent says so then
    boolean warmUp,openEnded;                  // openEnded: drop set or free lift, no rep goal shown
    RepRules rules;
    Modes planned,modes;                       // modes = planned until the person changes it
    int block,blocks,round,rounds,set,sets;    // 1-based labels

    Status status=Status.OPEN;
    double suggested=-1;                       // total lb per arm after percent, -1 unknown
    LoadSpec spec;                             // what will be or was loaded
    boolean changedByHand;
    int test;                                  // the weight test of a movement nobody knows a weight for: WeightTest.NONE, OFFER, ...
    double effort=-1;                          // total lb per arm of a weight nobody suggested: a change of the modes keeps it
    final List<SetResult> parts=new ArrayList<>();
    long beganWallMs,endedWallMs;
    List<String> records=java.util.Collections.emptyList();   // Strength, Power, BlockVolume: earned when the set was kept
    JSONObject row(){return played==null?recipe:played;}
    int reps(){int n=0;for(SetResult p:parts)n+=p.reps.size();return n;}
    /** A set in recovery is a set of 80 %, for its weight and for the sets after it. A lighter one stays. */
    void light(boolean on) {
        if(spring())return;   // 80 % of a spring is no level
        light=on;percent=on?Math.min(LiftPlan.percent(recipe),80):LiftPlan.percent(recipe);
    }
    /** Its weight comes from a spring: the dial counts levels. */
    boolean spring(){return modes!=null && modes.spring>0;}
    boolean onMachine(){return kind==Kind.REPS || kind==Kind.TIMED;}
}
