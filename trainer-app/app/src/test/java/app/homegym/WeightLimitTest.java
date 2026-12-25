package app.homegym;

import static org.junit.Assert.*;
import org.junit.Test;

public class WeightLimitTest {
    @Test public void namesTheChoicesAndAnythingElse() {
        assertEquals("5 lb",WeightLimit.name(LoadSpec.MIN));assertEquals("10 lb",WeightLimit.name(100));assertEquals("25 lb",WeightLimit.name(250));
        assertEquals("No limit",WeightLimit.name(LoadSpec.MAX));assertEquals("17.5 lb",WeightLimit.name(175));
    }
    /** Updates leave it alone, unless weight is controlled in another way since then. On a trainer that was set up again nobody has tried it. */
    @Test public void theChoiceStaysUntilWeightIsControlledInAnotherWay() {
        int now=MotorCode.REVISION;
        assertFalse(WeightLimit.reset(true,now,"a","a"));
        assertFalse("nobody has chosen one yet: it is 5 lb, and that is no news",WeightLimit.reset(false,0,"","a"));
        for(int same=MotorCode.SINCE;same<=now;same++)assertFalse("revision "+same,WeightLimit.reset(true,same,"a","a"));
        for(int other:new int[]{0,MotorCode.SINCE-1,now+1})assertTrue("revision "+other,WeightLimit.reset(true,other,"a","a"));
        assertTrue(WeightLimit.reset(true,now,"a","b"));
        assertTrue(WeightLimit.reset(true,now,"","b"));
    }
    @Test public void aWorkoutSaysThatItGetsLighter() {
        java.util.Set<String> names=new java.util.LinkedHashSet<>();
        assertEquals("",WeightLimit.before(names,50));
        names.add("Bench Press");
        assertEquals("Bench Press gets less weight than planned: the weight limit is 5 lb per arm.",WeightLimit.before(names,50));
        names.add("Seated Row");
        assertEquals("2 movements get less weight than planned: the weight limit is 25 lb per arm.",WeightLimit.before(names,250));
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
