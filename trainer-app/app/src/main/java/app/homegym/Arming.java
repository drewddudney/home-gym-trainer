package app.homegym;

/** One decision for every outgoing message, in both processes. */
final class Arming {
    enum Level {
        WATCH,      // read only: information requests, nothing else. Not even a rack: another app may own the weight
        NEUTRAL,    // may rack, load 5 lb, set features. Never turns weight on, never loads more than 5 lb
        FULL        // everything up to the cap
    }
    private Arming(){}
    /** cap: tenths lb per arm, highest peak() allowed. */
    static boolean permits(Level level,int cap,MotorMessages.Message m) {
        if(m.info())return true;
        if(level==Level.WATCH)return false;
        if(m.spec!=null)return level==Level.FULL?m.spec.peak()<=Math.max(cap,LoadSpec.MIN):m.spec.neutral();
        return !m.engage() || (level==Level.FULL && cap>=LoadSpec.MIN);
    }
}
