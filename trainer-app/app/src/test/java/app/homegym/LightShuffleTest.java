package app.homegym;

import app.homegym.LightScene.Mode;
import java.util.EnumSet;
import java.util.Random;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public class LightShuffleTest {
    private static MusicNow song(String title) throws Exception {
        return MusicNow.of(new JSONObject().put("title",title).put("artist","A")
                .put("live",true).put("hasMedia",true),true,null,0,null);
    }

    @Test public void visitsEverySupportedLookOnceAndNeverRepeatsAtTheBoundary() throws Exception {
        MusicCues all=MusicCues.read(new JSONObject("{workoutLights:{notes:[[1,'piano',56,100],"
                +"[2,'guitar',65,90],[3,'drums',0,110]]}}"));
        for(int seed=0;seed<50;seed++) {
            LightShuffle order=new LightShuffle(new Random(seed));
            Mode prior=Mode.OFF;
            for(int round=0;round<3;round++) {
                EnumSet<Mode> seen=EnumSet.noneOf(Mode.class);
                for(int i=0;i<8;i++) {
                    order.next(all);
                    assertNotEquals(prior,order.current());
                    assertTrue(seen.add(prior=order.current()));
                }
                assertFalse(seen.contains(Mode.OFF));
            }
        }
    }

    @Test public void noNotesAndPartialInstrumentCoverage() throws Exception {
        LightShuffle order=new LightShuffle(new Random(12));
        EnumSet<Mode> plain=EnumSet.of(Mode.EDGE,Mode.DISCO,Mode.FLIGHT,Mode.PULSE);
        for(int i=0;i<4;i++) {
            order.next(MusicCues.EMPTY);
            assertTrue(plain.remove(order.current()));
        }
        MusicCues bowed=MusicCues.read(new JSONObject("{workoutLights:{notes:[[1,'strings',77,90]]}}"));
        EnumSet<Mode> added=EnumSet.of(Mode.BAND,Mode.STRINGS);
        for(int i=0;i<2;i++) {
            order.next(bowed);
            assertTrue(added.remove(order.current()));
        }
        order.next(MusicCues.EMPTY);
        assertTrue(order.current().ordinal()<=Mode.EDGE.ordinal());
    }

    @Test public void onlySongSetOrNextAdvancesAndManualSelectionStaysPut() throws Exception {
        LightShuffle order=new LightShuffle(new Random(2));
        LiftView v=new LiftView();v.token=11;v.stage=LiftView.Stage.LIFTING;
        MusicCues empty=MusicCues.EMPTY;
        Mode first=order.follow(song(""),v,empty);
        assertEquals(first,order.follow(song("One"),v,empty));
        v.reps++;
        assertEquals(first,order.follow(song("One"),v,empty));
        v.token=12;v.stage=LiftView.Stage.REST;
        assertEquals(first,order.follow(song("One"),v,empty));
        v.token=13;v.stage=LiftView.Stage.LIFTING;
        Mode second=order.follow(song("One"),v,empty);
        assertNotEquals(first,second);
        Mode third=order.follow(song("Two"),v,empty);
        assertNotEquals(second,third);
        order.next(empty);
        assertNotEquals(third,order.follow(song("Two"),v,empty));
        order.manual(Mode.FLIGHT);
        assertEquals(Mode.FLIGHT,order.current());
        order.next(empty);
        assertNotEquals(Mode.FLIGHT,order.current());
    }
}
