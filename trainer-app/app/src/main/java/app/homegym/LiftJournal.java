package app.homegym;

import org.json.JSONObject;
import java.util.List;

/** Permanent record. Every call is made on the main thread, copies what it needs, returns at once and is written
 *  in call order by one disk thread. Uploads follow by themselves. Real: LiftStore. Tests: a list. */
interface LiftJournal {
    void begin(Workout workout,List<LiftTurn> turns);
    /** Whole LiftSession state for reopening. Newest wins. */
    void checkpoint(JSONObject session);
    void rep(LiftTurn turn,RepResult rep);
    /** The complete row so far: every part of the turn joined. Sent again if more parts follow. prs: Strength, Power, BlockVolume. */
    void set(LiftTurn turn,List<String> prs);
    /** A coaching cue of this turn, before or after set(). feedback = the text; triggerId, version, repNumber, priority, category,
     *  shownInSetSummary if known. The ids, the time and the person are filled in here. */
    default void cue(LiftTurn turn,JSONObject cue){}
    /** Swap: new rows first, then the old ones go. */
    default void replace(LiftTurn old,LiftTurn now){replace(old,now,null);}
    /** A retry retires the old row in the same transaction as its first new rep. */
    void replace(LiftTurn old,LiftTurn now,RepResult firstRep);
    void add(LiftTurn turn);                   // free lift
    void joined(Workout now,List<LiftTurn> turns);
    /** The new roster and its turn list must become durable together. */
    default void joined(Workout now,List<LiftTurn> turns,JSONObject state){joined(now,turns);checkpoint(state);}
    void heart(int lifter,long wallMs,int bpm);
    void energy(int lifter,double kcal);
    /** reason null = saved; NoCompletedSets or UserChoice = discarded. */
    void finish(int lifter,long endWallMs,String reason);
    /** Several people at the same moment. */
    default void finish(List<Integer> lifters,long endWallMs,List<String> reasons) {
        for(int i=0;i<lifters.size();i++)finish(lifters.get(i),endWallMs,reasons.get(i));
    }
    interface Trouble {void journal(String message);}   // disk full, refused row; main thread
}
