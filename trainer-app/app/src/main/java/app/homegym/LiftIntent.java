package app.homegym;

/** One wish from a person. Made by the screen, menus and watch. Only LiftSession.act() reads it. */
final class LiftIntent {
    enum Kind {ON,OFF,STEP_WEIGHT,SET_WEIGHT,MODES,PAUSE,RESUME,NEXT,BACK,JUMP,SKIP_REST,ADD_REST,END_SET,STAY,SWAP,JOIN,LEAVE,FINISH,DISCARD,TEST}
    final Kind kind;
    final LiftState.Who from;
    final int lifter;              // who asked, -1 = the screen
    final int token;               // LiftView.token the person was looking at, 0 = whatever is current
    final int value;               // STEP_WEIGHT: steps; SET_WEIGHT: tenths lb per arm; ADD_REST: seconds; JUMP: turn id; TEST: an answer of WeightTest
    final Object data;             // ON: proven LoadSpec; timer: Stage; MODES: Modes; SWAP: LiftPlan.Swap; JOIN: Household.Member
    LiftIntent(Kind kind,LiftState.Who from,int lifter,int token,int value,Object data) {
        this.kind=kind;this.from=from;this.lifter=lifter;this.token=token;this.value=value;this.data=data;
    }
    static LiftIntent screen(Kind kind){return new LiftIntent(kind,LiftState.Who.SCREEN,-1,0,0,null);}
    static LiftIntent screen(Kind kind,int value){return new LiftIntent(kind,LiftState.Who.SCREEN,-1,0,value,null);}
}
