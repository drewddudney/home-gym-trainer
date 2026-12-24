package app.homegym;

/**
 * One workout writer inside this process. Other apps and accessories can
 * still act independently. The caller must validate fresh controller samples
 * before reporting a load and serialize command dispatch on its worker.
 */
final class WorkoutOwnership {
    enum Load { UNKNOWN, IDLE, ENGAGING, ACTIVE, STOPPING }

    static final class Turn {
        final String lifter, setId;
        final long generation;

        private Turn(String lifter, String setId, long generation) {
            this.lifter = lifter;
            this.setId = setId;
            this.generation = generation;
        }
    }

    private static final Object lock = new Object();
    private static WorkoutOwnership writer;
    private static long generation;
    private Turn turn;
    private Load load = Load.UNKNOWN;

    private WorkoutOwnership() {}

    static WorkoutOwnership acquire() {
        synchronized (lock) {
            if (writer != null) return null;
            writer = new WorkoutOwnership();
            return writer;
        }
    }

    /** Each handoff, including a return to the same set, needs new evidence. */
    Turn begin(String lifter, String setId) {
        synchronized (lock) {
            if (writer != this || generation == Long.MAX_VALUE
                    || lifter == null || lifter.trim().isEmpty()
                    || setId == null || setId.trim().isEmpty()
                    || (turn != null && load != Load.IDLE)) return null;
            turn = new Turn(lifter, setId, ++generation);
            load = Load.UNKNOWN;
            return turn;
        }
    }

    boolean current(Turn token) {
        synchronized (lock) {
            return writer == this && token != null && token == turn;
        }
    }

    Load load() {
        synchronized (lock) {
            return load;
        }
    }

    boolean confirmIdle(Turn token) {
        synchronized (lock) {
            // While engagement is pending, the old idle state can still
            // arrive. Require a stop request or a verified active transition.
            if (!current(token) || load == Load.ENGAGING) return false;
            load = Load.IDLE;
            return true;
        }
    }

    boolean engaging(Turn token) {
        synchronized (lock) {
            if (!current(token) || load != Load.IDLE) return false;
            load = Load.ENGAGING;
            return true;
        }
    }

    boolean confirmActive(Turn token) {
        synchronized (lock) {
            if (!current(token)) return false;
            if (load == Load.STOPPING) return false;
            if (load != Load.ENGAGING && load != Load.ACTIVE) {
                // An unexpected active reading invalidates any prior idle.
                load = Load.UNKNOWN;
                return false;
            }
            load = Load.ACTIVE;
            return true;
        }
    }

    boolean stopping(Turn token) {
        synchronized (lock) {
            if (!current(token) || (load != Load.ENGAGING && load != Load.ACTIVE)) return false;
            load = Load.STOPPING;
            return true;
        }
    }

    /** Orderly handoff. A stop request on its own cannot release ownership. */
    boolean release() {
        synchronized (lock) {
            if (writer != this || load != Load.IDLE) return false;
            lost();
            return true;
        }
    }

    /** Disconnect or abort. This invalidates the session without inferring
     * that a physical load was removed. Late cleanup cannot displace a peer. */
    void lost() {
        synchronized (lock) {
            if (writer != this) return;
            load = Load.UNKNOWN;
            turn = null;
            writer = null;
        }
    }
}
