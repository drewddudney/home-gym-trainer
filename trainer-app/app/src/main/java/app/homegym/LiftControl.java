package app.homegym;

/** The only door from the workout to the weight. Real: MotorLink. Tests and screen work: FakeLift.
 *  Every call is made on the main thread and returns at once. Every callback arrives on the main thread. */
interface LiftControl {
    interface Listener {
        /** Merged: at most one per main-loop pass, always the newest. */
        void lift(LiftState state);
        /** Never merged, in order. rep 1 and rep 2 arrive together. */
        void rep(int token,RepResult rep);
        /** Weight went off or the cables stayed docked. The setting stays loaded; weight may come back on for the same token. */
        void stretch(int token,SetResult result);
    }
    /** Connect, rack, prove it, load 5 lb, arm the guard. Repeated calls do nothing. */
    void open(Listener listener);
    /** Rack, load 5 lb, prove both, end the guard session, disconnect. */
    void close();
    /** Load one turn. Racks first if needed. READY follows, or FAULT after 3 s. token > 0 and never reused.
     *  Dropped without a trace in LOST and FAULT: after trouble a person taps first, see tapped(). */
    void prepare(int token,LoadSpec spec,RepRules rules,int repsAlready);
    /** Somebody has read what went wrong and tapped to go on: FAULT ends, 5 lb is loaded, prepare() works again. Nothing
     *  else ends a FAULT. Without effect while the reason still stands. */
    default void tapped(){}
    /** Weight on. Ignored unless READY, mayTurnOn and token is the loaded turn. Sent once, never repeated. */
    void on(int token,LiftState.Who who,LoadSpec shown);
    default void on(int token,LiftState.Who who){on(token,who,state().spec);}
    /** Weight off. Always accepted, from any phase; repeated until readings show it. */
    void off(LiftState.Who who);
    /** Rack, prove, load 5 lb. Used for rests, partner hand-over, pause, menus. */
    void neutral();
    LiftState state();
    /** Highest peak() allowed right now, tenths. 0 = weight is not switched on in this build. */
    int cap();
}
