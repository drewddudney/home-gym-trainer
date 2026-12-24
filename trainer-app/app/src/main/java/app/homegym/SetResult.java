package app.homegym;

import java.util.List;

/** One stretch of weight-on inside a turn. A turn may have several; LiftSession joins them. Immutable after end(). */
final class SetResult {
    enum End {WEIGHT_OFF,DOCKED,GUARD,LOST}
    End end;
    long beginWallMs,endWallMs,beginMs,endMs;
    long activeMs;                 // begin to end, docked tail included
    long tensionMs;                // docked samples left out
    LoadSpec spec;                 // as echoed: eccentric already in whole pounds
    List<RepResult> reps;          // numbers go on from the previous stretch
    double volume,work,averageWeight,range,spotted,maxPower;
    double oneRepMax;              // best so far in this turn, bar already doubled
    // 0..1, or -1 for all eight below 6 reps
    double struggling=-1,inconsistent=-1,rangeStruggling=-1,rangeInconsistent=-1;
    double timeStruggling=-1,timeInconsistent=-1,speedStruggling=-1,speedInconsistent=-1;
}
