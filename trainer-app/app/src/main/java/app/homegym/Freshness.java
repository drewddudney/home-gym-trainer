package app.homegym;

/** When the server is asked again while a page is there. The answer of the start is not enough: after a restart the app is up
 *  before the network, and the app lives for days, over the night in which the next day's workout is made.
 *  Times are milliseconds since the trainer started, sleep included. */
final class Freshness {
    static final long KEEP_MS=600000,WOKEN_MS=60000,FIRST_MS=5000,LAST_MS=60000;
    private long good,asked=-1;
    private int failed;
    void answer(long now,boolean ok) {
        asked=now;
        if(ok){good=now;failed=0;}else failed++;
    }
    /** The screen came on again. */
    void woken(long now) {
        if(failed>0)failed=1;                              // the pause between two tries starts from the beginning
        else if(now-good>=WOKEN_MS)good=now-KEEP_MS;
    }
    boolean due(long now) {
        if(asked<0)return false;                           // the question of the start is still out
        if(failed==0)return now-good>=KEEP_MS;
        return now-asked>=Math.min(LAST_MS,FIRST_MS<<Math.min(failed-1,4));
    }
}
