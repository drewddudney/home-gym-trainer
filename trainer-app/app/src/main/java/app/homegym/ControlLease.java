package app.homegym;

/**
 * Single-use reservation for one worker, one verified service connection and
 * one unique client token. Run every method on the connection's worker.
 * A lease only coordinates writers. Its expiry, loss or release says nothing
 * about the physical load. A new connection requires a new lease and token.
 */
final class ControlLease {
    interface Clock { long now(); } // elapsedRealtime, including device sleep

    interface Port {
        // Verify identity and signing compatibility before attempting access.
        boolean authorized() throws Exception;
        boolean reserve(long durationMs) throws Exception;
        boolean release() throws Exception;
    }

    enum State { NEW, HELD, DENIED, LOST, RELEASED, RELEASE_UNKNOWN }

    // Local timing policy. Renew halfway through the request and stop using
    // the grant early to leave time for scheduling and transport latency.
    static final long DURATION_MS=2000;
    static final long RENEW_MS=DURATION_MS/2;
    static final long CUTOFF_MS=DURATION_MS*3/4;

    private final Clock clock;
    private final Port port;
    private State state=State.NEW;
    private long last=-1, sent;
    private boolean mayOwn;

    ControlLease(Clock clock,Port port) {
        this.clock=clock;
        this.port=port;
    }

    private long now() {
        long t=clock.now();
        if(t<0 || t<last || t>Long.MAX_VALUE-DURATION_MS) {
            state=State.LOST;
            return -1;
        }
        last=t;
        return t;
    }

    // A monitor can reject an ineligible client without ever reserving.
    boolean eligible() {
        if(state!=State.NEW)return false;
        try {
            if(port.authorized())return true;
            state=State.DENIED;
        } catch(Exception unavailable){state=State.LOST;}
        return false;
    }

    boolean acquire() {
        return state==State.NEW && reserve(false);
    }

    boolean held() {
        if(state!=State.HELD)return false;
        long t=now();
        if(t<0 || t-sent>=CUTOFF_MS)state=State.LOST;
        return state==State.HELD;
    }

    State state() {
        if(state==State.HELD)held();
        return state;
    }

    boolean maintain() {
        return held() && (last-sent<RENEW_MS || reserve(true));
    }

    // A locally unexpired grant can already have been revoked remotely.
    // Require a live renewal even inside the normal heartbeat interval.
    boolean confirmOwner() {
        return held() && reserve(true);
    }

    private boolean reserve(boolean renewing) {
        try {
            if(!port.authorized()) {
                state=renewing?State.LOST:State.DENIED;
                return false;
            }
            // Authorization may itself have blocked. A late renewal can be
            // granted as a new reservation even though continuity was lost.
            long start=now();
            if(start<0 || (renewing && start-sent>=CUTOFF_MS)) {
                state=State.LOST;
                return false;
            }
            mayOwn=true; // An exception can mean only the reply was lost.
            if(!port.reserve(DURATION_MS)) {
                mayOwn=renewing;
                state=renewing?State.LOST:State.DENIED;
                return false;
            }
            long reply=now();
            if(reply<0 || reply-start>=RENEW_MS || (renewing && reply-sent>=CUTOFF_MS)) {
                state=State.LOST;
                return false;
            }
            sent=start;
            state=State.HELD;
            return true;
        } catch(Exception unavailable) {
            state=State.LOST;
            return false;
        }
    }

    /** Terminal even on failure. Never release another connection's token. */
    boolean release() {
        if(state==State.NEW)state=State.DENIED;
        if(!mayOwn)return state==State.RELEASED;
        mayOwn=false;
        state=State.RELEASE_UNKNOWN;
        try {
            if(port.release())state=State.RELEASED;
        } catch(Exception unavailable) {
            // A second attempt cannot establish what the first call did.
        }
        return state==State.RELEASED;
    }
}
