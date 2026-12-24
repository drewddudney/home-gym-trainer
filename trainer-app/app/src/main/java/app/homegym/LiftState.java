package app.homegym;

/** Everything the app may know about the weight right now. Built on the motor thread, immutable, read anywhere. */
final class LiftState {
    enum Phase {
        CLOSED,      // no connection wanted
        CONNECTING,  // binding, waiting for status 1, racked proof or the guard
        NEUTRAL,     // racked, 5 lb loaded. Any weight-on is undone at once
        SETTING,     // racked, new setting sent, proof pending. Any weight-on is undone at once
        READY,       // racked, this turn's setting proven. A handle button may start it
        ON,          // weight is on with this turn's setting
        LOST,        // readings stopped or the link is down; rack loop running
        FAULT        // board error or no proof; needs a tap
    }
    enum Who {NOBODY,SCREEN,WATCH,HANDLE,BAR,DOCK,GUARD,APP,UNKNOWN}
    /** problem while weight may be on and does not go off: red full-screen page and alarm. */
    static final String STILL_ON="Weight may still be on. Press the button on a handle. Let the handles go back slowly. "
            +"If it is still on, switch the trainer off at the wall.";
    final Phase phase;
    final int token;               // turn id last given to prepare(), 0 in NEUTRAL
    final LoadSpec spec;           // proven setting, null while unknown
    final Who changedBy;           // last weight-on or weight-off
    final boolean racked,docked,guardReady,mayTurnOn;
    final String blocked;          // why mayTurnOn is false: "", "Lock the right arm", "Safety helper restarting", ...
    final String problem;          // for LOST and FAULT, else ""
    final MotorSample sample;      // newest, may be null
    final double shown;            // dial number, lb per arm, smoothed while on
    final int reps;                // counted so far in this turn, all stretches
    final double range,power;      // of the current rep: in, W
    final String note;             // short news for the lifter, a few seconds: "Weight comes on when your set is ready". Else ""
    LiftState(Phase phase,int token,LoadSpec spec,Who changedBy,boolean racked,boolean docked,boolean guardReady,
              boolean mayTurnOn,String blocked,String problem,MotorSample sample,double shown,int reps,double range,double power) {
        this(phase,token,spec,changedBy,racked,docked,guardReady,mayTurnOn,blocked,problem,sample,shown,reps,range,power,"");
    }
    LiftState(Phase phase,int token,LoadSpec spec,Who changedBy,boolean racked,boolean docked,boolean guardReady,boolean mayTurnOn,
              String blocked,String problem,MotorSample sample,double shown,int reps,double range,double power,String note) {
        this.phase=phase;this.token=token;this.spec=spec;this.changedBy=changedBy;this.racked=racked;this.docked=docked;
        this.guardReady=guardReady;this.mayTurnOn=mayTurnOn;this.blocked=blocked;this.problem=problem;
        this.sample=sample;this.shown=shown;this.reps=reps;this.range=range;this.power=power;this.note=note;
    }
    /** Two seconds without weight-off although it was sent again and again. */
    boolean stillOn(){return problem.equals(STILL_ON);}
    /** The board wants to be switched off and on. No tap goes on before that. */
    boolean fatal(){return problem.endsWith(LoadTurn.FATAL);}
}
