package app.homegym;

import java.util.Collections;

import org.junit.Test;

import app.homegym.Model.Entry;
import app.homegym.Model.Move;
import app.homegym.Model.Plan;
import app.homegym.Model.Record;

import static org.junit.Assert.*;

public class SessionTest {
    private static final Plan PAIR = new Plan("Circuit",
            new Move("Press", 2, 3, 20), new Move("Row", 1, 2, 15));

    @Test public void timedSetResumesWithoutAddingPoundsOrChangingTheFollowingLoad() {
        Plan p=new Plan("Warm up",new Move("Stretch",1,0,1,"","",30,0),new Move("Press",1,5,19));
        Session s=Session.start(p,new String[]{"A"},new int[][]{{1,19}},100);
        s.elapsed(7);
        s=Session.restore(s.snapshot());
        s.elapsed(30);
        assertEquals(7,s.snapshot().reps);
        s.resume();
        s.elapsed(31);
        s.endSet(30100);
        Record current=Session.restore(s.snapshot()).snapshot();
        assertEquals(30,current.entries.get(0).reps);
        assertEquals(0,current.volume(0));
        assertEquals(1,current.move());
        assertEquals(19,current.weights[0][1]);
    }

    @Test public void restoredSensorPeaksAndExtraRepsStayWithTheirOwner() {
        Session s=pair();
        s.observeReps(3,180,16);
        s.pause();
        s=Session.restore(s.snapshot());
        assertEquals(180,s.finishPractice(120).entries.get(0).peakW,0);
        s.resume();
        s.adjust(8);
        s.observeReps(4,130,19);
        s=Session.restore(s.snapshot());
        s.resume();
        s.endSet(130,150,11);
        Record r=s.snapshot();
        assertEquals(176,r.volume(0));
        assertEquals(180,r.entries.get(0).peakW,0);
        assertEquals(19,r.entries.get(0).peakRomIn,0);
        assertEquals(-1,r.turnPeakW,0);
        assertEquals(-1,r.turnPeakRomIn,0);
        assertEquals(0,r.reps);
        assertEquals(13,r.weights[r.owner()][r.move()]);
    }

    private static Session pair() {
        return Session.start(PAIR, new String[]{"A", "B"}, new int[][]{{44, 30}, {13, 15}}, 100);
    }

    @Test public void everyTurnUsesItsOwnLifterAndMovementAfterProcessRestarts() {
        Session session = pair();
        // Expected owner, movement, round, load before adjustment, adjustment, reps.
        int[][] turns = {
                {0, 0, 0, 44, 1, 2},
                {1, 0, 0, 13, 0, 3},
                {0, 0, 1, 45, 0, 1},
                {1, 0, 1, 13, 0, 1},
                {0, 1, 0, 30, 0, 2},
                {1, 1, 0, 15, 0, 1}
        };
        String id = session.snapshot().id;
        for (int i = 0; i < turns.length; i++) {
            int[] expected = turns[i];
            Record s = session.snapshot();
            assertEquals(id, s.id);
            assertEquals(expected[0], s.owner());
            assertEquals(expected[1], s.move());
            assertEquals(expected[2], s.round());
            assertEquals(expected[3], s.weights[s.owner()][s.move()]);
            session.adjust(expected[4]);
            for (int rep = 0; rep < expected[5]; rep++) session.rep();
            session = Session.restore(session.snapshot());
            assertTrue(session.snapshot().paused);
            session.resume();
            session.endSet(200 + i);
            session.endSet(300 + i); // duplicate tap cannot skip the next turn
            Record result = session.snapshot();
            assertEquals(i + 1, result.entries.size());
            assertEquals(0, result.reps);
            Entry entry = result.entries.get(i);
            assertEquals(expected[0], entry.owner);
            assertEquals(expected[1], entry.move);
            assertEquals(expected[2], entry.round);
            assertEquals(expected[3] + expected[4], entry.weight);
            assertEquals(expected[5], entry.reps);
        }
        Record finished = session.snapshot();
        assertEquals(205L, finished.finishedMs);
        assertEquals(45 * 3 + 30 * 2, finished.volume(0));
        assertEquals(13 * 4 + 15, finished.volume(1));
    }

    @Test public void reachingTheTargetDoesNotEndTheSetAndCompletionIsFinal() {
        Session session = Session.start(new Plan("Solo", new Move("Row", 1, 2, 20)),
                new String[]{"A"}, new int[][]{{20}}, 100);
        session.endSet(101);
        session.rep();
        session.adjust(10);
        session.rep();
        session.rep();
        assertEquals(2, session.snapshot().reps);
        assertFalse(session.snapshot().complete());
        session.endSet(150);
        session = Session.restore(session.snapshot());
        session.pause();
        session.resume();
        session.adjust(-5);
        session.rep();
        session.endSet(300);
        Record result = session.snapshot();
        assertFalse(result.paused);
        assertEquals(150L, result.finishedMs);
        assertEquals(40, result.volume(0));
        assertEquals(1, result.entries.size());
    }

    @Test public void pauseFreezesBothEmptyAndPartialTurns() {
        Session session = pair();
        session.pause();
        session.adjust(30);
        session.rep();
        assertEquals(0, session.snapshot().reps);
        session.resume();
        session.rep();
        session.pause();
        session.rep();
        session.endSet(101);
        assertEquals(1, session.snapshot().reps);
        assertTrue(session.snapshot().entries.isEmpty());
        session.resume();
        session.endSet(110);
        assertEquals(44, session.snapshot().volume(0));
    }

    @Test public void snapshotsAndIncomingArraysCannotAlterAnActiveSession() {
        String[] owners = {"A"};
        int[][] loads = {{44, 30}};
        Session session = Session.start(PAIR, owners, loads, 100);
        owners[0] = "B";
        loads[0][0] = 5;
        Record snapshot = session.snapshot();
        session.adjust(Integer.MAX_VALUE);
        assertEquals(44, snapshot.weights[0][0]);
        assertEquals(100, session.snapshot().weights[0][0]);
        session = Session.restore(snapshot);
        snapshot.weights[0][0] = 5;
        snapshot.owners[0] = "B";
        snapshot.plan.moves[0] = null;
        session.resume();
        assertEquals(44, session.snapshot().weights[0][0]);
        assertEquals("A", session.snapshot().owners[0]);
        session.adjust(Integer.MIN_VALUE);
        assertEquals(1, session.snapshot().weights[0][0]);
    }

    @Test public void endingPracticeLogsOnlyActualTurnsAndLeavesTheCheckpointUsable() {
        Session session=pair();
        session.pause();
        assertThrows(IllegalStateException.class,()->session.finishPractice(200));
        session.resume();
        session.rep();session.endSet(150);session.rep();session.rep();session.pause();
        Record history=session.finishPractice(220);
        assertEquals(44,history.volume(0));
        assertEquals(26,history.volume(1));
        assertEquals(2,history.entries.size());
        assertTrue(history.complete());
        Record original=Session.restore(session.snapshot()).snapshot();
        assertEquals(1,original.entries.size());
        assertEquals(2,original.reps);
        assertFalse(original.complete());
    }

    @Test public void corruptHistoryCannotMoveTheTurnOrSilentlyMarkItFinished() {
        Record s = pair().snapshot();
        Entry outOfOrder = new Entry(1, 0, 0, 13, 2);
        assertThrows(IllegalArgumentException.class, () -> Session.restore(
                new Record(s.id, s.plan, s.owners, s.weights, 100, 0,
                        Collections.singletonList(outOfOrder), 0, false)));
        assertThrows(IllegalArgumentException.class, () -> Session.restore(
                new Record(s.id, s.plan, s.owners, s.weights, 100, 200, s.entries, 0, false)));
        assertThrows(IllegalArgumentException.class, () ->
                Session.start(PAIR, new String[]{"A", " a "}, s.weights, 100));
        assertThrows(IllegalArgumentException.class, () ->
                Session.start(PAIR, s.owners, new int[][]{{44, 30}, {13}}, 100));
    }
}
