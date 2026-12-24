package app.homegym;

import org.junit.Test;

import static app.homegym.StockGuard.State.*;
import static org.junit.Assert.*;

public final class StockGuardTest {
    private static StockGuard focused() {
        StockGuard guard = new StockGuard();
        guard.focus(true, 100);
        return guard;
    }

    private static StockGuard clear() {
        StockGuard guard = focused();
        guard.observe(1, true, false, false, 110, 120);
        assertTrue(guard.clearForStart(120));
        return guard;
    }

    private static void assertLatched(StockGuard guard, StockGuard.State reason) {
        assertEquals(reason, guard.state(1500));
        guard.focus(true, 1600);
        guard.observe(1, true, false, false, 1610, 1620);
        assertFalse(guard.clearForStart(1620));
        assertEquals(reason, guard.state(1620));
    }

    @Test public void foregroundNeedsItsOwnFreshObservation() {
        StockGuard guard = new StockGuard();
        guard.focus(false, 1);
        guard.observe(1, true, false, false, 10, 15);
        assertEquals(NO_FOCUS, guard.state(15));
        guard.focus(true, 20);
        assertEquals(WAITING, guard.state(20));
        assertFalse(guard.clearForStart(20));
        for (long ms = 21; ms <= 3000; ms += StockGuard.POLL_MS) {
            guard.observe(1, true, false, false, ms, ms + 5);
            assertTrue(guard.clearForStart(ms + 5));
        }
    }

    @Test public void namedConflictSurvivesPartialVisibilityAndLaterCleanSnapshot() {
        StockGuard stock = focused();
        stock.observe(-1, false, true, false, 110, 120);
        assertLatched(stock, STOCK);
        StockGuard household = focused();
        household.observe(-1, false, false, true, 110, 120);
        assertLatched(household, HOUSEHOLD);
    }

    @Test public void anotherAppBoundLaterRevokesAnEarlierClearance() {
        StockGuard guard = clear();
        guard.observe(2, true, false, true, 360, 380);
        assertFalse(guard.clearForStart(380));
        assertLatched(guard, HOUSEHOLD);
    }

    @Test public void additionalUnidentifiedClientBlocksEvenWithoutNamedProcesses() {
        StockGuard guard = clear();
        guard.observe(2, true, false, false, 360, 370);
        assertLatched(guard, OTHER_CLIENT);
    }

    @Test public void countAndLocalConnectionMustBothBeEstablished() {
        for (int count : new int[]{-1, 0, 1}) {
            StockGuard guard = clear();
            guard.observe(count, count != 1, false, false, 360, 370);
            assertLatched(guard, UNKNOWN);
        }
    }

    @Test public void focusLossInvalidatesWorkAlreadyInFlight() {
        StockGuard guard = clear();
        guard.focus(false, 400);
        guard.observe(1, true, false, false, 350, 450);
        assertLatched(guard, NO_FOCUS);
        // A fresh instance has no inherited authority or old conflict.
        StockGuard next = focused();
        assertFalse(next.clearForStart(100));
        next.observe(1, true, false, false, 110, 120);
        assertTrue(next.clearForStart(120));
    }

    @Test public void freshnessStartsBeforeEnumerationAndCantBeExtendedByFocus() {
        StockGuard guard = focused();
        guard.observe(1, true, false, false, 110, 510);
        guard.focus(true, 900);
        assertTrue(guard.clearForStart(110 + StockGuard.MAX_AGE_MS - 1));
        assertFalse(guard.clearForStart(110 + StockGuard.MAX_AGE_MS));
        assertLatched(guard, STALE);
    }

    @Test public void firstPollAfterSuspensionCannotHideAnObservationGap() {
        StockGuard guard = clear();
        guard.observe(1, true, false, false, 1200, 1210);
        assertLatched(guard, STALE);
    }

    @Test public void replayDelayedEnumerationOrClockRegressionCannotClear() {
        for (long[] times : new long[][]{
                {99, 130}, {110, 160}, {109, 140}, {181, 180}, {115, 119}
        }) {
            StockGuard guard = clear();
            guard.observe(1, true, false, false, times[0], times[1]);
            assertLatched(guard, STALE);
        }
        StockGuard delayed = focused();
        delayed.observe(1, true, false, false, 101, 101 + StockGuard.MAX_AGE_MS);
        assertLatched(delayed, STALE);
    }
    @Test public void cachedCleanupRequiresAllEvidenceAndNeverUnlocksTheTurn(){
        StockGuard guard=focused();
        assertFalse(guard.allowCachedExit(false,true,true,false,false,true,1));
        guard.observe(1,true,true,false,110,120);
        assertTrue(guard.allowCachedExit(false,true,true,false,false,true,1));
        assertFalse(guard.allowCachedExit(true,true,true,false,false,true,1));
        assertFalse(guard.allowCachedExit(false,false,true,false,false,true,1));
        assertFalse(guard.allowCachedExit(false,true,false,false,false,true,1));
        assertFalse(guard.allowCachedExit(false,true,true,true,false,true,1));
        assertFalse(guard.allowCachedExit(false,true,true,false,true,true,1));
        assertFalse(guard.allowCachedExit(false,true,true,false,false,false,1));
        for(int n:new int[]{-1,0,2,3})
            assertFalse(guard.allowCachedExit(false,true,true,false,false,true,n));
        guard.observe(1,true,false,false,210,220);
        assertLatched(guard,STOCK);
    }
}
