package app.homegym;

import org.junit.After;
import org.junit.Test;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import app.homegym.WorkoutOwnership.Load;
import app.homegym.WorkoutOwnership.Turn;

import static org.junit.Assert.*;

public final class WorkoutOwnershipTest {
    private WorkoutOwnership owner;

    @After public void disconnect() {
        if (owner != null) owner.lost();
    }

    private Turn start() {
        owner = WorkoutOwnership.acquire();
        assertNotNull(owner);
        Turn first = owner.begin("A", "press-1");
        assertNotNull(first);
        return first;
    }

    @Test public void simultaneousWritersCannotBothEnter() throws Exception {
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        java.util.concurrent.Callable<WorkoutOwnership> contender = () -> {
            ready.countDown();
            go.await();
            return WorkoutOwnership.acquire();
        };
        FutureTask<WorkoutOwnership> a = new FutureTask<>(contender);
        FutureTask<WorkoutOwnership> b = new FutureTask<>(contender);
        new Thread(a).start();
        new Thread(b).start();
        try {
            assertTrue(ready.await(5, TimeUnit.SECONDS));
        } finally {
            go.countDown();
        }
        WorkoutOwnership first = a.get(5, TimeUnit.SECONDS);
        WorkoutOwnership second = b.get(5, TimeUnit.SECONDS);
        owner = first != null ? first : second;
        assertNotNull(owner);
        assertTrue(first == null || second == null);
        assertNull(WorkoutOwnership.acquire());
    }

    @Test public void emptyIdentityAndUnverifiedLoadCannotAuthorizeATurn() {
        owner = WorkoutOwnership.acquire();
        assertNotNull(owner);
        assertNull(owner.begin(null, "press"));
        assertNull(owner.begin(" ", "press"));
        assertNull(owner.begin("A", null));
        assertNull(owner.begin("A", "\t"));
        assertFalse(owner.current(null));
        assertFalse(owner.confirmIdle(null));
        assertFalse(owner.release());
        Turn turn = owner.begin("A", "press");
        assertTrue(owner.current(turn));
        assertEquals(Load.UNKNOWN, owner.load());
        assertFalse(owner.engaging(turn));
        assertNull(owner.begin("B", "press"));
        assertFalse(owner.release());
    }

    @Test public void noHandoffUntilStopIsObserved() {
        Turn first = start();
        assertTrue(owner.confirmIdle(first));
        assertTrue(owner.engaging(first));
        assertEquals(Load.ENGAGING, owner.load());
        assertFalse(owner.engaging(first));
        assertFalse(owner.confirmIdle(first));
        assertNull(owner.begin("B", "press-1"));
        assertTrue(owner.confirmActive(first));
        assertEquals(Load.ACTIVE, owner.load());
        assertFalse(owner.release());
        assertNull(owner.begin("B", "press-1"));
        assertTrue(owner.stopping(first));
        assertFalse(owner.stopping(first));
        assertFalse(owner.confirmActive(first));
        assertEquals(Load.STOPPING, owner.load());
        assertNull(owner.begin("B", "press-1"));
        assertFalse(owner.release());
        assertNull(WorkoutOwnership.acquire());
        assertTrue(owner.confirmIdle(first));
        Turn second = owner.begin("B", "press-1");
        assertEquals("B", second.lifter);
        assertEquals("press-1", second.setId);
        assertTrue(second.generation > first.generation);
        assertFalse(owner.confirmIdle(first));
        assertFalse(owner.engaging(first));
        assertFalse(owner.engaging(second));
        assertTrue(owner.confirmIdle(second));
        assertTrue(owner.engaging(second));
        assertFalse(owner.stopping(first));
        assertFalse(owner.confirmActive(first));
        assertEquals(Load.ENGAGING, owner.load());
        assertTrue(owner.stopping(second));
        assertTrue(owner.confirmIdle(second));
        assertTrue(owner.release());
        assertFalse(owner.current(second));
        assertFalse(owner.confirmIdle(second));
        assertNull(owner.begin("A", "press-2"));
    }

    @Test public void actualRackWhileActiveAllowsFreshVerificationEvenWithoutAppStop() {
        Turn first = start();
        assertTrue(owner.confirmIdle(first));
        assertTrue(owner.engaging(first));
        assertTrue(owner.confirmActive(first));
        assertTrue(owner.confirmIdle(first));
        Turn resumed = owner.begin(first.lifter, first.setId);
        assertTrue(resumed.generation > first.generation);
        assertFalse(owner.current(first));
        assertFalse(owner.engaging(resumed));
        assertTrue(owner.confirmIdle(resumed));
        assertTrue(owner.engaging(resumed));
    }

    @Test public void lostActiveSessionCannotAffectNewWriterEvenForSameLifterAndSet() {
        Turn old = start();
        assertTrue(owner.confirmIdle(old));
        assertTrue(owner.engaging(old));
        assertTrue(owner.confirmActive(old));
        WorkoutOwnership previous = owner;
        previous.lost();
        assertEquals(Load.UNKNOWN, previous.load());
        assertFalse(previous.current(old));
        Turn replacement = start();
        assertTrue(replacement.generation > old.generation);
        assertFalse(owner.current(old));
        assertFalse(owner.confirmIdle(old));
        assertEquals(Load.UNKNOWN, owner.load());
        assertFalse(owner.engaging(replacement));
        assertFalse(previous.confirmIdle(old));
        assertFalse(previous.release());
        previous.lost();
        assertNull(WorkoutOwnership.acquire());
        assertTrue(owner.confirmIdle(replacement));
        assertFalse(owner.engaging(old));
        assertTrue(owner.engaging(replacement));
    }

    @Test public void unrequestedActiveReadingRevokesEarlierIdle() {
        Turn t = start();
        assertTrue(owner.confirmIdle(t));
        assertFalse(owner.confirmActive(t));
        assertEquals(Load.UNKNOWN, owner.load());
        assertFalse(owner.engaging(t));
        assertFalse(owner.release());
        assertNull(owner.begin("B", "press-1"));
    }
}
