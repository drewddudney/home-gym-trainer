package app.homegym;

import app.homegym.Model.Entry;
import app.homegym.Model.Move;
import app.homegym.Model.Plan;
import app.homegym.Model.Record;

import java.util.Calendar;
import java.util.Collections;
import java.util.TimeZone;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public class HistoryProjectionTest {
    private final Move row=new Move("Row",1,1,0,"pull","");
    private final Move hold=new Move("Hold",1,0,0,"hold","",5,0);
    private final Plan plan=new Plan("Circuit","routine","",30,"","custom","digest",row,hold,row);
    private final long started=1704196800000L;

    private Household.Member member(String profile,String uid,String name,Record... rows) {
        return new Household.Member(profile,uid,name,0,new JSONObject(),
                Collections.singletonList(plan),java.util.Arrays.asList(rows));
    }

    private Record saved(int turns,boolean log) {
        Household.Member[] pair={member("p1","owner1","First"),member("p2","owner2","Second")};
        long[] clock={0};
        Session s=Session.startHousehold(plan,pair,new int[][]{{44,1,48},{11,1,13}},
                started,log,()->clock[0]);
        for(int i=0;i<turns;i++) {
            if(i>0){s.pause();s.resume(started+clock[0]);}
            clock[0]+=5000;
            if(i/2==1)s.elapsed(5);else s.rep();
            s.endSet(started+clock[0]);
        }
        if(!s.snapshot().complete())s.pause();
        Record r=s.snapshot().complete()?s.snapshot():s.finishPractice(started+clock[0]);
        return Store.decode(r.id,r.finishedMs,Store.encode(r,-1,false),log?1:0);
    }

    @Test public void pairedRowsRestoreIntoSeparateOwnersWithoutCountingTimedSecondsAsReps() {
        Record r=saved(6,true);
        Household.Member a=member("p1","owner1","New label"),b=member("p2","owner2","Second");
        for(Household.Member m:new Household.Member[]{b,a}) {
            m.include(r);
            m.include(r);
            assertEquals(1,m.records.size());
            Record own=m.records.get(0);
            assertFalse(own.recording);
            assertNull(own.roster);
            assertFalse(Store.eligible(own,false));
            assertArrayEquals(new String[]{m.name},own.owners);
            assertEquals(3,own.entries.size());
            for(Entry e:own.entries)assertEquals(0,e.owner);
            assertEquals(1,own.entries.get(2).round);
            assertEquals(0,own.entries.get(1).reps);
            assertNull(m.last(hold));
        }
        assertEquals(92,a.records.get(0).volume(0));
        assertEquals(24,b.records.get(0).volume(0));
        assertEquals(48,a.last(row).weight);
        assertEquals(13,b.last(row).weight);
    }

    @Test public void pendingSaveUpdatesTotalsAndCalendarThenYieldsToMatchingPiRow() throws Exception {
        Record r=saved(1,true);
        Household.Member a=member("p1","owner1","First");
        a.include(r);
        Calendar today=Calendar.getInstance(TimeZone.getTimeZone("UTC"));
        today.setTimeInMillis(started);
        JSONObject stale=new JSONObject().put("summary",new JSONObject()
                .put("totalWorkouts",0).put("totalVolume",0).put("activeDays30",0));
        DashboardStats stats=new DashboardStats(a.records,a.name,today,stale,a.hasLocalResults());
        assertEquals(1,stats.workouts);
        assertEquals(44,stats.total);
        assertEquals(44,stats.weeks[25]);
        assertEquals(1,stats.activeDays);
        assertEquals(44,stats.daily.get(stats.today).longValue());
        Record pi=new Record("pi:owner1:"+r.activityIds[0],plan,new String[]{"First"},
                new int[][]{{39,1,48}},r.startedMs,r.finishedMs,
                Collections.singletonList(new Entry(0,0,0,39,1)),0,false,39);
        Household.Member fresh=member("p1","owner1","First",pi);
        fresh.include(r);
        assertEquals(1,fresh.records.size());
        assertSame(pi,fresh.records.get(0));
        assertFalse(fresh.hasLocalResults());
        assertEquals(39,fresh.last(row).weight);
    }

    @Test public void excludesPracticeChangedProfileAndUnplayedPartner() {
        Record r=saved(1,true);
        assertNull(HistoryProjection.forMember(member("other","owner1","First"),r));
        assertNull(HistoryProjection.forMember(member("p1","different","First"),r));
        assertNull(HistoryProjection.forMember(member("p2","owner2","Second"),r));
        assertNull(HistoryProjection.forMember(member("p1","owner1","First"),saved(6,false)));
    }

    @Test public void aHandoffWithoutASecondSetDoesNotCreditTheIncomingLifter() {
        for(boolean recording:new boolean[]{true,false}){
            Record partial=saved(1,recording);
            assertEquals("First",HistoryProjection.participants(partial));
            assertEquals(0,HistoryProjection.resultOwner(partial,1));
            assertFalse(HistoryProjection.participated(partial,1));
            assertFalse(HistoryProjection.participated(partial,-1));
            Record both=saved(2,recording);
            assertEquals("First + Second",HistoryProjection.participants(both));
            assertEquals(1,HistoryProjection.resultOwner(both,1));
            assertEquals(10,HistoryProjection.elapsed(both));
        }
    }

    @Test public void aSummaryExistsWithoutSetsAndHasItsOwnRecordedClock() {
        Record summary=new Record("pi:owner1:old",plan,new String[]{"First"},new int[][]{{1,1,1}},
                started,started+67000L,Collections.emptyList(),0,false,25);
        assertEquals("First",HistoryProjection.participants(summary));
        assertEquals(67,HistoryProjection.elapsed(summary));
        // Every round can have a target of its own.
        Entry partial=Entry.history(1,0,0,0,0,14,20);
        Entry second=Entry.history(1,1,0,0,0,30,30);
        assertEquals(14,HistoryProjection.duration(summary,partial));
        assertEquals(20,partial.goalSeconds);
        assertEquals(30,HistoryProjection.duration(summary,second));
        assertEquals(-1,HistoryProjection.duration(summary,new Entry(0,1,1,0,0,0)));
        Record legacy=new Record("pi:owner1:old",plan,new String[]{"First"},new int[][]{{1,1,1}},
                started,started+67000L,Collections.singletonList(new Entry(0,1,1,0,0,0)),0,false,25);
        assertTrue(PiHistory.needsDetail(legacy));
        Record projection=HistoryProjection.forMember(member("p1","owner1","First"),saved(4,true));
        assertNotNull(projection);
        assertEquals(5,HistoryProjection.duration(projection,projection.entries.get(1)));
        assertEquals(0,projection.entries.get(1).reps);
    }
}
