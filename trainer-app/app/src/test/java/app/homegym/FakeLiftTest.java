package app.homegym;

import org.junit.Test;
import java.util.ArrayList;
import java.util.List;
import static org.junit.Assert.*;

public class FakeLiftTest {
    private final FakeLift lift=new FakeLift();
    private final List<RepResult> reps=new ArrayList<>();
    private final List<Integer> together=new ArrayList<>();
    private final List<SetResult> parts=new ArrayList<>();
    private long now=1000;
    private int tickReps;
    private final LiftControl.Listener ear=new LiftControl.Listener() {
        public void lift(LiftState s){}
        public void rep(int token,RepResult r){reps.add(r);tickReps++;assertEquals(7,token);}
        public void stretch(int token,SetResult r){parts.add(r);assertEquals(7,token);}
    };
    private void run(int ms) {
        for(int end=(int)(now+ms);now<end;) {
            now+=20;tickReps=0;lift.tick(now);
            if(tickReps>0)together.add(tickReps);
        }
    }
    private static RepRules rules(){return new RepRules(true,true,false,true,false,true,8);}

    @Test public void oneSetFromLoadToOff() {
        lift.tick(now);lift.open(ear);
        run(400);
        assertEquals(LiftState.Phase.NEUTRAL,lift.state().phase);
        lift.on(7,LiftState.Who.SCREEN);run(40);
        assertTrue("nothing loaded, nothing on",lift.state().racked);
        lift.pulls=8;
        lift.prepare(7,new LoadSpec(300,0,0,0,LoadSpec.SPOTTER),rules(),0);
        assertFalse(lift.state().mayTurnOn);
        run(400);
        assertEquals(LiftState.Phase.READY,lift.state().phase);
        lift.on(6,LiftState.Who.SCREEN);run(40);
        assertTrue("other turn",lift.state().racked);
        lift.on(7,LiftState.Who.SCREEN);
        run(900+8*2400+100);
        assertEquals(8,reps.size());
        assertEquals("rep 1 arrives with rep 2",Integer.valueOf(2),together.get(0));
        assertEquals(8,lift.state().reps);
        assertEquals(30,lift.state().shown,.01);
        lift.off(LiftState.Who.SCREEN);run(60);
        assertTrue(lift.state().racked);
        assertEquals(1,parts.size());
        assertEquals(8,parts.get(0).reps.size());
        assertEquals(8*30*2,parts.get(0).volume,.001);
        assertEquals(LiftState.Phase.READY,lift.state().phase);
    }
    @Test public void aBlockedArmKeepsItOff() {
        lift.tick(now);lift.open(ear);run(400);
        lift.blocked="Lock the right arm";
        lift.prepare(7,new LoadSpec(100,0,0,0,0),rules(),0);run(400);
        assertFalse(lift.state().mayTurnOn);
        assertEquals("Lock the right arm",lift.state().blocked);
        lift.on(7,LiftState.Who.SCREEN);run(40);
        assertTrue(lift.state().racked);
    }
    @Test public void lostReadingsEndTheStretchAndNothingComesBackByItself() {
        lift.tick(now);lift.open(ear);run(400);
        lift.prepare(7,new LoadSpec(100,0,0,0,0),rules(),0);run(400);
        lift.press(false);run(6000);
        assertEquals(LiftState.Who.HANDLE,lift.state().changedBy);
        lift.lose();
        assertEquals(SetResult.End.LOST,parts.get(0).end);
        assertTrue(lift.state().racked);
        lift.on(7,LiftState.Who.SCREEN);run(500);
        assertEquals(LiftState.Phase.LOST,lift.state().phase);
        lift.recover();run(500);
        assertEquals(LiftState.Phase.NEUTRAL,lift.state().phase);
        assertTrue(lift.state().racked);
    }
}
