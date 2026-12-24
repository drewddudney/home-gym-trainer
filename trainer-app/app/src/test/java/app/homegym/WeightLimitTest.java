package app.homegym;

import static org.junit.Assert.*;
import org.junit.Test;

public class WeightLimitTest {
    @Test public void namesTheChoicesAndAnythingElse() {
        assertEquals("5 lb",WeightLimit.name(LoadSpec.MIN));assertEquals("10 lb",WeightLimit.name(100));assertEquals("25 lb",WeightLimit.name(250));
        assertEquals("No limit",WeightLimit.name(LoadSpec.MAX));assertEquals("17.5 lb",WeightLimit.name(175));
    }
    /** What the choice means at the only place that decides: nothing above it is sent. */
    @Test public void theLimitIsKeptByTheGate() {
        LoadSpec five=LoadSpec.NEUTRAL,ten=new LoadSpec(100,0,0,0,LoadSpec.SPOTTER),peak=new LoadSpec(100,50,0,0,LoadSpec.SPOT_OFF);
        assertTrue(Arming.permits(Arming.Level.FULL,50,MotorMessages.profile(five)));
        assertFalse(Arming.permits(Arming.Level.FULL,50,MotorMessages.profile(ten)));
        assertTrue(Arming.permits(Arming.Level.FULL,100,MotorMessages.profile(ten)));
        assertFalse("eccentric counts, too",Arming.permits(Arming.Level.FULL,100,MotorMessages.profile(peak)));
        assertFalse(Arming.permits(Arming.Level.NEUTRAL,LoadSpec.MAX,MotorMessages.profile(ten)));
    }
}
