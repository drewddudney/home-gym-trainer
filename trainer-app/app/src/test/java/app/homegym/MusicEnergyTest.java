package app.homegym;

import static org.junit.Assert.*;
import org.junit.Test;

/** Digital timing and workout state checks. No device, output or microphone. */
public class MusicEnergyTest {
    @Test public void aQueuedReadingCannotLeadTheSpeakerEvenAcrossTimeWrap() {
        byte[] block=new byte[MusicOutput.bytes(10)];
        // Equal and opposite signed values in the two channels must not cancel.
        for(int i=0;i<block.length;i+=4){block[i+1]=48;block[i+3]=-48;}
        MusicEnergy energy=new MusicEnergy();
        long now=Integer.MAX_VALUE-49L;
        energy.written(block,block.length,4410,44100,now);
        assertEquals(0,energy.heard(now+99));
        assertTrue((energy.heard(now+100)&255)>200);
        assertEquals(0,energy.heard(now+201));
    }
    @Test public void partialWritesAreJoinedAndUnwrittenTailIsIgnored() {
        MusicEnergy energy=new MusicEnergy();
        byte[] data=new byte[MusicOutput.bytes(20)];
        java.util.Arrays.fill(data,MusicOutput.bytes(10),data.length,(byte)95);
        energy.written(data,200*4,200,44100,100);
        energy.written(data,241*4,441,44100,100);
        assertEquals(0,energy.heard(110));
        data[1]=127;
        energy.written(data,200*4,200,44100,110);
        assertEquals(0,energy.heard(115));
        energy.written(data,241*4,441,44100,110);
        assertNotEquals(0,energy.heard(120));
    }
    @Test public void lightsStayOnThroughTheWholeWorkoutAndLeaveOnlyForTrouble() {
        LiftView v=new LiftView();v.turn=new LiftTurn();
        for(LiftView.Stage s:LiftView.Stage.values()) {
            v.stage=s;
            assertEquals(s.name(),s!=LiftView.Stage.TROUBLE && s!=LiftView.Stage.PAUSED && s!=LiftView.Stage.FINISHED,MusicLights.allowed(v));
        }
        v.stage=LiftView.Stage.REST;v.weightOn=true;assertTrue(MusicLights.allowed(v));
        v.stage=LiftView.Stage.READY;v.notice="Turn weight off";v.blocked="Waiting for trainer";assertTrue(MusicLights.allowed(v));
        for(LiftState.Phase p:LiftState.Phase.values()) {
            v.lift=new LiftState(p,0,null,LiftState.Who.NOBODY,true,true,true,false,"","",null,5,0,0,0);
            assertEquals(p.name(),p!=LiftState.Phase.FAULT && p!=LiftState.Phase.LOST,MusicLights.allowed(v));
        }
        v.lift=null;v.unread=true;assertFalse(MusicLights.allowed(v));
    }
    @Test public void theSmallVideoLeavesTheArmGuideAndThePartnerGraphsFree() {
        assertArrayEquals(new int[]{190,520},LiftHud.spot(LiftView.Stage.READY,false,true));
        assertArrayEquals(new int[]{40,520},LiftHud.spot(LiftView.Stage.READY,true,false));
        assertArrayEquals(new int[]{40,520},LiftHud.spot(LiftView.Stage.LIFTING,false,false));
        assertArrayEquals(new int[]{40,1000},LiftHud.spot(LiftView.Stage.LIFTING,false,true));
    }
    @Test public void repsAreNotBeatsAndAHandOffDoesNotProduceAPhantomRep() {
        LightScene.Motion m=new LightScene.Motion();
        m.update(100,0x71abcdef,3,7);
        m.update(150,0xffabcdef,3,7);
        assertEquals(0,m.rep,0);
        m.update(200,0x60abcdef,3,8);
        assertEquals(1,m.rep,0);
        m.update(250,0x60abcdef,4,9);
        assertEquals(0,m.rep,0);
    }
    @Test public void aQuietPassageIsDimAndNotDark() {
        LightScene.Motion m=new LightScene.Motion();
        long now=100;
        for(int i=0;i<60;i++)m.update(now+=33,0x60abcdef,1,0);
        assertEquals(1,m.strength,.02f);
        for(int i=0;i<150;i++)m.update(now+=33,0,1,0);
        assertEquals(.38f,m.strength,.02f);
        assertEquals(0,m.bass+m.body+m.air,.01f);
    }
}
