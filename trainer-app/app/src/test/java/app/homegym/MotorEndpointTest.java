package app.homegym;

import org.junit.Test;
import static org.junit.Assert.*;

public class MotorEndpointTest {
    @Test public void onlyKnownHardware() {
        assertEquals(MotorEndpoint.SIMULATOR,MotorEndpoint.pick("ranchu",23,"x"));
        assertEquals(MotorEndpoint.SIMULATOR,MotorEndpoint.pick("goldfish",30,null));
        // Same tablet type, but not this trainer.
        assertEquals(MotorEndpoint.NONE,MotorEndpoint.pick("mt8163",23,"another"));
        assertEquals(MotorEndpoint.NONE,MotorEndpoint.pick("mt8163",23,null));
        assertEquals(MotorEndpoint.NONE,MotorEndpoint.pick("qcom",34,"x"));
        assertEquals(MotorEndpoint.NONE,MotorEndpoint.pick(null,23,"x"));
    }
    @Test public void levels() {
        for(String build:new String[]{"watch","neutral","full","FULL","",null}) {
            assertEquals(Arming.Level.FULL,MotorEndpoint.SIMULATOR.level(build));
            assertEquals(Arming.Level.WATCH,MotorEndpoint.NONE.level(build));
            Arming.Level real="full".equals(build)?Arming.Level.FULL:"neutral".equals(build)?Arming.Level.NEUTRAL:Arming.Level.WATCH;
            assertEquals(real,MotorEndpoint.TRAINER.level(build));
        }
    }
    @Test public void freshInstallAndChangedEnrollmentCannotArm() {
        String pin="0123456789abcdef0123456789abcdef";
        for(String level:new String[]{"neutral","trial","full"}) {
            assertEquals("watch",Commissioning.checked(level,pin,""));
            assertEquals("watch",Commissioning.checked(level,pin,pin.substring(1)));
            assertEquals("watch",Commissioning.checked(level,pin,pin.replace('a','b')));
            assertEquals(level,Commissioning.checked(level,pin,pin));
        }
        assertEquals("watch",Commissioning.checked("full","",""));
        assertEquals("watch",Commissioning.checked("unexpected",pin,pin));
    }
    @Test public void cap() {
        assertEquals(50,MotorEndpoint.clamp(0));assertEquals(50,MotorEndpoint.clamp(-700));assertEquals(50,MotorEndpoint.clamp(54));
        assertEquals(250,MotorEndpoint.clamp(250));assertEquals(1000,MotorEndpoint.clamp(99999));
        assertEquals(LoadSpec.MAX,MotorEndpoint.SIMULATOR.first());assertEquals("5 lb on the trainer",LoadSpec.MIN,MotorEndpoint.TRAINER.first());
        assertEquals(LoadSpec.MIN,MotorEndpoint.NONE.cap(null));
    }
}
