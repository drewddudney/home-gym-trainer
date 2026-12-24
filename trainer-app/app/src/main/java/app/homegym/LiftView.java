package app.homegym;

import java.util.List;

/** One picture of the workout for the HUD, the rest page and the watches. LiftSession fills a new one for every
 *  change; nobody writes to it afterwards. All weights here are SCREEN pounds (bar already doubled), tenths. */
final class LiftView {
    enum Stage {READY,LIFTING,SHORT,GAP,REST,HANDOVER,GET_READY,CLOCK,PAUSED,TROUBLE,FINISHED}
    Stage stage;
    int token;                                 // current turn id
    LiftTurn turn;                             // read only
    LiftTurn next;                             // for UP NEXT, may be null
    List<LiftTurn> turns;                      // read only, for the set dots and plan rows
    Workout workout;
    int lifter;                                // whose turn, EVERYONE for shared rows
    boolean[] gone;                            // by lifter: finished early and left
    boolean weightOn,mayTurnOn,mayChangeWeight,unread;      // unread: after trouble only a tap at the trainer goes on
    String blocked="",notice="";               // notice: "Turn weight off to switch", "Bar tilt - weight turned off", ...
    int weight,added;                          // dial target; chains, flex or eccentric on top
    double dial;                               // live number while on, lb
    int reps,goal;                             // goal 0 = none
    long clockEndsMs;                          // elapsedRealtime; counts down to 0, then overtime counts up
    boolean clockRuns;
    long sessionMs;                            // unpaused time
    int[] volume;                              // lb per lifter so far
    RepResult lastRep;
    List<RepResult> graph;                     // reps of this turn
    List<String> records;                      // Strength, Power, BlockVolume: earned in the set on the dial or, until the next one is lifted, in the last
    boolean record;                            // before the set: this weight for these reps would be a new best single
    String tip="";                              // coaching cue on the screen, for 5 s
    List<CueRules.Tip> tips;                   // those that were on the screen in the set of tipsOf, for its summary
    int tipsOf;                                // turn id
    LiftState lift;                            // raw facts for the arm guide and trouble page
}
