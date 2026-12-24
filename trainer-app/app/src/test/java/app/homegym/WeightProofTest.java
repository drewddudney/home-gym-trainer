package app.homegym;

import org.junit.Test;
import static org.junit.Assert.*;

public class WeightProofTest {
    private static WeightProof.Look look(int n,int everyMs,int link,int weightAt) {
        WeightProof.Look l=new WeightProof.Look();
        l.link=link;
        for(int i=0;i<n;i++)l.sample(MotorFixtures.sample(LoadSpec.NEUTRAL,i!=weightAt,5000+i*everyMs,1000+i*everyMs));
        return l;
    }
    @Test public void aSteadySecondWithoutWeightIsOff(){assertEquals("OFF",look(60,20,1,-1).verdict(1000+60*20));}
    @Test public void oneReadingWithWeightIsOn() {
        assertEquals("ON",look(60,20,1,59).verdict(2200));
        assertEquals("ON",look(60,20,1,0).verdict(2200));
        assertEquals("ON",look(1,20,0,0).verdict(1000));   // also without a link: it was seen
    }
    @Test public void tooLittleProvesNothing() {
        assertEquals("nothing heard","UNKNOWN",new WeightProof.Look().verdict(5000));
        assertEquals("too few","UNKNOWN",look(24,50,1,-1).verdict(1000+24*50));
        assertEquals("too short","UNKNOWN",look(40,20,1,-1).verdict(1800));
        assertEquals("no link","UNKNOWN",look(60,20,0,-1).verdict(2200));
        assertEquals("link never told","UNKNOWN",look(60,20,-1,-1).verdict(2200));
        assertEquals("old","UNKNOWN",look(60,20,1,-1).verdict(2181+301));
        WeightProof.Look hole=look(30,20,1,-1);
        for(int i=0;i<30;i++)hole.sample(MotorFixtures.sample(LoadSpec.NEUTRAL,true,6000+i*20,2000+i*20));
        assertTrue(hole.gap>300);
        assertEquals("a hole in the middle","UNKNOWN",hole.verdict(2600));
    }
    @Test public void theSameReadingAgainIsNotCounted() {
        WeightProof.Look l=new WeightProof.Look();
        l.link=1;
        for(int i=0;i<60;i++)l.sample(MotorFixtures.sample(LoadSpec.NEUTRAL,true,5000,1000+i*20));
        assertEquals(1,l.all);
        assertEquals("UNKNOWN",l.verdict(2200));
    }
    private static long[] wire(long... pairs) {
        long[] v=new long[16];
        for(int i=0;i<pairs.length;i+=2)v[(int)pairs[i]]=pairs[i+1];
        return v;
    }
    @Test public void theAppIsOkOnlyWhileBothThreadsMove() {
        long[] a=wire(GuardWire.EPOCH,7,GuardWire.UI_MS,1000,GuardWire.WORK_MS,1000),b=wire(GuardWire.EPOCH,7,GuardWire.UI_MS,2000,GuardWire.WORK_MS,2050);
        assertEquals("ok",WeightProof.app(a,b,2100));
        assertEquals("quiet",WeightProof.app(b,b,2100));
        assertEquals("quiet",WeightProof.app(a,b,2700));
        assertEquals("quiet",WeightProof.app(a,wire(GuardWire.EPOCH,7,GuardWire.UI_MS,1000,GuardWire.WORK_MS,2050),2100));
        assertEquals("quiet",WeightProof.app(null,b,2100));
        assertEquals("quiet",WeightProof.app(a,wire(GuardWire.UI_MS,2000,GuardWire.WORK_MS,2050),2100));
        assertEquals("stamps from before a restart","quiet",WeightProof.app(a,b,500));
    }
    @Test public void theGuardIsArmedOnlyForTheSessionOfTheApp() {
        long[] app=wire(GuardWire.EPOCH,7);
        assertEquals("armed",WeightProof.guard(app,wire(GuardWire.ARMED,7,GuardWire.STAMP_MS,2000),2100));
        assertEquals("no",WeightProof.guard(app,wire(GuardWire.ARMED,6,GuardWire.STAMP_MS,2000),2100));
        assertEquals("no",WeightProof.guard(app,wire(GuardWire.ARMED,7,GuardWire.STAMP_MS,900),2100));
        assertEquals("no",WeightProof.guard(app,wire(GuardWire.ARMED,7,GuardWire.STAMP_MS,9000),2100));
        assertEquals("no",WeightProof.guard(app,wire(GuardWire.ARMED,7,GuardWire.STAMP_MS,2000,GuardWire.TRIPPED,7),2100));
        assertEquals("no",WeightProof.guard(wire(),wire(GuardWire.STAMP_MS,2000),2100));
        assertEquals("no",WeightProof.guard(app,null,2100));
    }
    @Test public void aReadingIsOneLineAndNoSerialNumbersAreKept() {
        String line=ReadingRecorder.line(MotorFixtures.sample(new LoadSpec(425,0,0,0,0),false,5000,1000));
        assertEquals("r 1000 5000 0 0 0 42.5 0.0 0.0 0.0 42.5 42.5 0.1 0.05 0.05 0.0 10 0 0 0 0.0",line);
        for(int secret:new int[]{4134,4113,4128,4129,4133,8192,8199})assertFalse(ReadingRecorder.kept(secret));
        assertTrue(ReadingRecorder.kept(8195));
    }
    @Test public void theOldAppAnswersInPlainWords() {
        assertNull(OldApp.after("TAKEN afterMs=300",""));
        assertEquals(OldApp.NO_HELPER,OldApp.after("NO_HELPER",""));
        assertEquals(OldApp.WEIGHT,OldApp.after("REFUSED ON racked=false",OldApp.WEIGHT));
        assertEquals(OldApp.WEIGHT,OldApp.after("TAKEN_BACK ON",OldApp.WEIGHT));
        assertEquals(OldApp.NOTHING,OldApp.after("WRITE_FAILED",OldApp.WEIGHT));
    }
}
