package app.homegym;

/**
 * One foreground connection. CLEAR means only that the last Android snapshot
 * had no visible competitor. It grants no reservation and cannot decide whether
 * an off request should be sent or a physical load was removed.
 *
 * All times use elapsedRealtime. Conflicts, missing evidence and focus loss
 * after focus acquisition are terminal. Start a new connection for a recheck.
 */
final class StockGuard {
    enum State { WAITING, CLEAR, NO_FOCUS, STOCK, HOUSEHOLD, OTHER_CLIENT, UNKNOWN, STALE }

    static final long POLL_MS = 250;
    static final long MAX_AGE_MS = 1000;

    private State status = State.NO_FOCUS;
    private long focusedAt = -1, sampledAt = -1, lastNow = -1;

    // Check the previous observation before accepting a replacement. A delayed
    // poll cannot silently restore clearance after suspension or worker stalls.
    private boolean tracking(long nowMs) {
        if (status != State.WAITING && status != State.CLEAR
                && !(status == State.NO_FOCUS && focusedAt < 0)) return false;
        if (nowMs < 0 || nowMs < lastNow
                || (sampledAt >= 0 && nowMs - sampledAt >= MAX_AGE_MS)) {
            status = State.STALE;
            return false;
        }
        lastNow = nowMs;
        return true;
    }

    synchronized void focus(boolean focused, long nowMs) {
        if (!tracking(nowMs)) return;
        if (!focused) {
            status = State.NO_FOCUS;
        } else if (focusedAt < 0) {
            focusedAt = nowMs;
            status = State.WAITING;
        }
    }

    /**
     * Sample before starting enumeration. Pass a negative count when visibility
     * is incomplete, even if some process names are visible. Positive evidence
     * of a competitor remains useful in that case. ownBinding must identify a
     * live connection to the same verified service, independently of the count.
     */
    synchronized void observe(int totalClients, boolean ownBinding,
                              boolean stockRunning, boolean otherRunning,
                              long sampledMs, long nowMs) {
        if (!tracking(nowMs) || focusedAt < 0) return;
        if (sampledMs < focusedAt || sampledMs <= sampledAt || sampledMs > nowMs
                || nowMs - sampledMs >= MAX_AGE_MS) {
            status = State.STALE;
            return;
        }
        sampledAt = sampledMs;
        if (stockRunning) status = State.STOCK;
        else if (otherRunning) status = State.HOUSEHOLD;
        else if (totalClients > 1) status = State.OTHER_CLIENT;
        else if (!ownBinding || totalClients != 1) status = State.UNKNOWN;
        else status = State.CLEAR;
    }

    synchronized State state(long nowMs) {
        tracking(nowMs);
        return status;
    }

    // A cached process is the only candidate for Android's best-effort
    // background exit. The caller must freshly verify dock and foreground.
    synchronized boolean allowCachedExit(boolean lab,boolean exactStock,boolean cached,
            boolean hasServices,boolean household,boolean ownBinding,int count){
        return status==State.STOCK && !lab && exactStock && cached && !hasServices
                && !household && ownBinding && count==1;
    }

    boolean clearForStart(long nowMs) {
        return state(nowMs) == State.CLEAR;
    }
}
