package app.homegym;

import org.json.JSONObject;
import org.junit.Test;
import java.io.IOException;
import java.util.*;
import static org.junit.Assert.*;

public class WatchAssignmentsTest {
    private static final JSONObject DIRECTORY = object("{\"watchAssignments\":1}");

    private static JSONObject object(String value) {
        try {return new JSONObject(value);}
        catch(Exception e){throw new AssertionError(e);}
    }

    private static Household.Member member(String profile, String uid, String name, int slot) {
        return new Household.Member(profile,uid,name,0,new JSONObject(), Collections.emptyList(), Collections.emptyList(),slot);
    }

    @Test public void assignmentsRequireAnExactOwnerNotJustAFamiliarLabel() throws Exception {
        JSONObject first = object("{\"id\":\"a\",\"displayName\":\"Alex\",\"tonalSlot\":1,\"nativeUserId\":\"uid1\"}");
        int slot = WatchAssignments.read(DIRECTORY, first, "uid1");
        assertEquals(1,slot);
        assertEquals(-1, WatchAssignments.read(DIRECTORY, object("{\"id\":\"b\",\"displayName\":\"Alex\"}"),"uid2"));
        assertThrows(IOException.class, () -> WatchAssignments.read(DIRECTORY, first, "uid2"));
        Household.Member person=member("a","uid1","Renamed",slot);
        WatchAssignments slots=WatchAssignments.of(Collections.singletonList(person));
        Workout workout=new Workout("session",new String[]{"uid1","uid2"},new String[]{"a","b"},
                new String[]{"Alex","Alex"},new String[]{"m","n"},new JSONObject(),"free",0,true);
        assertEquals(1, slots.slot(workout,0));
        assertEquals("Renamed", slots.name(1));
        assertEquals(-1, slots.slot(workout,1));
        workout.profileIds[1]="a";
        assertEquals(-1, slots.slot(workout,1));
        workout.profileIds[0]="b";
        assertEquals(-1, slots.slot(workout,0));
    }

    @Test public void conflictingOrMissingSlotsNeverSelectAWatch() throws Exception {
        assertSame(WatchAssignments.EMPTY, WatchAssignments.of(Arrays.asList(
                member("u0","u0","River",1),member("u1","u1","Kai",1))));
        assertSame(WatchAssignments.EMPTY, WatchAssignments.of(Arrays.asList(
                member("u0","u0","River",0),member("u1","u0","Kai",1))));
        assertSame(WatchAssignments.EMPTY, WatchAssignments.of(Collections.singletonList(
                member("guest-temp","guest-local","Guest",0))));
        for (Object bad:new Object[]{true, "1", -1, 2, 0.5}) {
            JSONObject row = new JSONObject().put("nativeUserId","uid").put("tonalSlot",bad);
            assertThrows(IOException.class, () -> WatchAssignments.read(DIRECTORY,row,"uid"));
        }
        // A server that knows no assignments gives nobody a watch, whatever the row says.
        JSONObject named=object("{\"id\":\"a\",\"displayName\":\"Alex\",\"tonalSlot\":0,\"nativeUserId\":\"uid\"}");
        assertEquals(-1, WatchAssignments.read(new JSONObject(),named,"uid"));
        assertEquals(0, WatchAssignments.read(DIRECTORY,named,"uid"));
    }

    @Test public void noReassignmentDuringALiftAndNoCommandsAfterRemoval() throws Exception {
        WatchDeskTest.Table t = WatchDeskTest.solo();
        assertEquals(1,t.live().people);
        t.desk.assignments(WatchDeskTest.Table.assignments(1));
        assertEquals(1,t.live().people);
        assertEquals(WatchPackets.NO_WORKOUT,t.run(WatchPackets.PAUSE,1,0));
        t.desk.show(null,t.r.now);
        t.desk.show(t.r.v,t.r.now);
        assertEquals(2,t.live().people);
        assertEquals(WatchPackets.NO_WORKOUT,t.run(WatchPackets.SET_WEIGHT,0,100));
        t.desk.show(null,t.r.now);
        t.desk.assignments(WatchAssignments.EMPTY);
        t.desk.show(t.r.v,t.r.now);
        assertEquals(0,t.live().people);
        assertEquals(0,t.live().eligible);
        for(int i:new int[]{-1,0,1,255})assertEquals(WatchPackets.NO_WORKOUT,t.run(WatchPackets.WEIGHT,i,1));
        assertFalse(t.r.m.on);
    }

    /** After a crash the workout is back before the household is read. Its watch has to come back with the people. */
    @Test public void aReopenedWorkoutTakesThePeopleAsSoonAsTheyAreKnown() throws Exception {
        WatchDeskTest.Table t = WatchDeskTest.solo();
        t.desk.show(null,t.r.now);
        t.desk.assignments(WatchAssignments.EMPTY);
        t.desk.show(t.r.v,t.r.now);
        assertEquals(0,t.live().people);
        t.desk.assignments(WatchDeskTest.Table.assignments(0));
        assertEquals(1,t.live().people);
        t.desk.assignments(WatchDeskTest.Table.assignments(1));        // and then it keeps them
        assertEquals(1,t.live().people);
    }
}
