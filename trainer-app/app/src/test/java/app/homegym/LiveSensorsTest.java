package app.homegym;

import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public final class LiveSensorsTest {
    private final LiveSensors stream=new LiveSensors();

    private static final class ServiceClock implements ControlLease.Clock {
        long ms,expiry;
        LeasePort owner;
        public long now(){return ms;}
    }

    // A server can accept a request, then lose its reply. Separate request,
    // service and receipt times let the tests cover ambiguous ownership.
    private static final class LeasePort implements ControlLease.Port {
        final ServiceClock clock;
        final ControlLease lease;
        boolean signed=true,loseReply,loseRelease;
        int requests,releases;
        long checkMs,replyMs;
        LeasePort(ServiceClock clock) {
            this.clock=clock;
            lease=new ControlLease(clock,this);
        }
        public boolean authorized(){clock.ms+=checkMs;return signed;}
        public boolean reserve(long duration) throws Exception {
            requests++;
            if(clock.owner!=null && clock.owner!=this && clock.ms<clock.expiry)return false;
            clock.owner=this;
            clock.expiry=clock.ms+duration;
            clock.ms+=replyMs;
            if(loseReply)throw new java.io.IOException();
            return true;
        }
        public boolean release() throws Exception {
            releases++;
            if(clock.owner!=this || clock.ms>=clock.expiry)return false;
            clock.owner=null;
            if(loseRelease)throw new java.io.IOException();
            return true;
        }
    }

    @Test public void externallyRevokedOwnerCannotAcknowledgeAnIdleSampleBeforeHeartbeat() {
        ServiceClock clock=new ServiceClock();
        LeasePort first=new LeasePort(clock),replacement=new LeasePort(clock);
        assertTrue(first.lease.acquire());
        clock.ms=300;
        clock.owner=null; // An observer stopped the old grant and the server retired it.
        assertTrue(replacement.lease.acquire());
        assertTrue(first.lease.maintain()); // local deadline alone cannot detect revocation
        assertFalse(first.lease.confirmOwner());
        assertEquals(ControlLease.State.LOST,first.lease.state());
        assertSame(replacement,clock.owner);
        assertFalse(first.lease.confirmOwner());
        assertEquals(2,first.requests);
    }

    @Test public void checkingEligibilityDoesNotReserveEvenForAMatchingSigner() {
        ServiceClock clock=new ServiceClock();
        LeasePort p=new LeasePort(clock);
        assertTrue(p.lease.eligible());
        assertFalse(p.lease.held());
        assertNull(clock.owner);
        p.signed=false;
        assertFalse(p.lease.eligible());
        assertEquals(ControlLease.State.DENIED,p.lease.state());
        assertFalse(p.lease.acquire());
        assertFalse(p.lease.release());
        assertEquals(0,p.requests+p.releases);
    }

    @Test public void incompatibleSignerNeverRequestsControlEvenIfServiceWouldAccept() {
        LeasePort p=new LeasePort(new ServiceClock());
        p.signed=false;
        assertFalse(p.lease.acquire());
        assertEquals(ControlLease.State.DENIED,p.lease.state());
        p.signed=true;
        assertFalse(p.lease.acquire());
        assertFalse(p.lease.maintain());
        assertFalse(p.lease.release());
        assertEquals(0,p.requests);
        assertEquals(0,p.releases);
    }

    @Test public void twoConnectionsCannotShareControlOrReuseADeniedTurn() {
        ServiceClock time=new ServiceClock();
        LeasePort a=new LeasePort(time), b=new LeasePort(time);
        assertTrue(a.lease.acquire());
        assertFalse(b.lease.acquire());
        assertFalse(b.lease.release());
        assertSame(a,time.owner);
        time.ms=ControlLease.RENEW_MS-1;
        assertTrue(a.lease.maintain());
        assertEquals(1,a.requests);
        time.ms++;
        assertTrue(a.lease.maintain());
        assertEquals(2,a.requests);
        assertTrue(a.lease.release());
        assertTrue(a.lease.release());
        assertEquals(1,a.releases);
        assertFalse(a.lease.held());
        assertFalse(b.lease.acquire());
        assertTrue(new LeasePort(time).lease.acquire());
        assertFalse(a.lease.acquire());
    }

    @Test public void sleepingWorkerCannotReacquireOrReleaseTheNewOwnersToken() {
        ServiceClock time=new ServiceClock();
        LeasePort a=new LeasePort(time), b=new LeasePort(time);
        assertTrue(a.lease.acquire());
        time.ms=time.expiry;
        assertTrue(b.lease.acquire());
        assertFalse(a.lease.maintain());
        assertEquals(ControlLease.State.LOST,a.lease.state());
        assertEquals(1,a.requests);
        assertFalse(a.lease.release());
        assertSame(b,time.owner);
    }

    @Test public void delayedRenewalCannotBeTreatedAsContinuous() {
        ServiceClock time=new ServiceClock();
        LeasePort p=new LeasePort(time);
        assertTrue(p.lease.acquire());
        time.ms=ControlLease.RENEW_MS;
        p.replyMs=ControlLease.CUTOFF_MS-time.ms;
        assertFalse(p.lease.maintain());
        assertEquals(2,p.requests);
        assertEquals(ControlLease.State.LOST,p.lease.state());
        assertFalse(p.lease.held());
        assertTrue(p.lease.release());
    }

    @Test public void blockingSignerCheckCannotSendARenewalAfterCutoff() {
        ServiceClock time=new ServiceClock();
        LeasePort p=new LeasePort(time);
        assertTrue(p.lease.acquire());
        time.ms=ControlLease.RENEW_MS;
        p.checkMs=ControlLease.DURATION_MS;
        assertFalse(p.lease.maintain());
        assertEquals(1,p.requests);
        assertFalse(p.lease.held());
    }

    @Test public void lostRepliesForbidDispatchAndPermitOnlyOneCleanupAttempt() {
        LeasePort p=new LeasePort(new ServiceClock());
        p.loseReply=true;
        assertFalse(p.lease.acquire());
        assertSame(p,p.clock.owner);
        assertFalse(p.lease.held());
        assertFalse(p.lease.acquire());
        p.loseRelease=true;
        assertFalse(p.lease.release());
        assertEquals(ControlLease.State.RELEASE_UNKNOWN,p.lease.state());
        assertFalse(p.lease.release());
        assertEquals(1,p.releases);
        assertFalse(p.lease.maintain());
    }

    @Test public void backwardClockOrOverflowInvalidatesOwnership() {
        ServiceClock time=new ServiceClock();
        LeasePort p=new LeasePort(time);
        time.ms=100;
        assertTrue(p.lease.acquire());
        time.ms=99;
        assertFalse(p.lease.held());
        time.ms=105;
        assertFalse(p.lease.maintain());
        time.ms=Long.MAX_VALUE;
        LeasePort b=new LeasePort(time);
        assertFalse(b.lease.acquire());
        assertEquals(0,b.requests);
    }

    private static JSONObject sample(long stamp,boolean rack,double position,double speed) throws Exception {
        return new JSONObject().put("msgtype",4132).put("timestamp-mcb",stamp)
                .put("timestamp-service",1700000000000L+stamp)
                .put("body",new JSONObject().put("is_racked",rack).put("is_grounded",rack)
                        .put("control_mode",10).put("is_cart_unlocked",false).put("motor_linked",true)
                        .put("position_motor_in",position).put("position_cable_left_in",position)
                        .put("position_cable_right_in",position).put("speed_motor_ips",speed)
                        .put("motor_tension_lbs",rack?4.9:20).put("base_weight_applied_lbs",20)
                        .put("total_weight_applied_lbs",rack?5:20).put("rep_count",88));
    }

    @Test public void idleClockDoesNotSubstituteForLocalFreshness() throws Exception {
        assertFalse(stream.read(0).fresh);
        JSONObject first=sample(500000,true,0,0);
        assertTrue(stream.accept(first,100));
        assertFalse(stream.read(99).fresh);
        assertTrue(stream.read(100).fresh);
        assertFalse(stream.accept(first,299));
        assertFalse(stream.accept(sample(499999,false,3,10),300));
        assertFalse(stream.accept(new JSONObject().put("msgtype",4130),398));
        LiveSensors.Snapshot state=stream.read(399);
        assertTrue(state.fresh && state.racked && state.grounded && !state.active);
        assertEquals(1,state.samples);
        assertEquals(0,state.reps);
        assertEquals(5,state.totalLb,0);
        assertEquals(20,state.baseLb,0);
        assertFalse(stream.read(400).fresh);
        assertTrue(stream.read(400).gap);
        assertTrue(state.fresh);
    }

    @Test public void motionRequiresRackAndDoesNotBridgeDroppedPackets() throws Exception {
        assertFalse(stream.accept(sample(1,false,2,12),1));
        assertTrue(stream.accept(sample(21,true,0,0),21));
        assertTrue(stream.accept(sample(121,false,9,90),121));
        assertTrue(stream.read(121).active);
        assertFalse(stream.accept(sample(421,false,1,-80),221)); // Board gap with fresh receipt
        assertTrue(stream.read(221).gap);
        assertFalse(stream.accept(sample(441,false,0,-10),241));
        assertTrue(stream.accept(sample(461,true,0,0),261));
        assertEquals(0,stream.read(261).peakW,0);
        assertTrue(stream.accept(sample(481,false,1,10),281));
        assertFalse(stream.accept(sample(501,false,0,-10),600)); // Local gap despite close board times
        assertEquals(0,stream.read(600).reps);
    }

    @Test public void malformedSamplesCannotPreserveAnActiveReading() throws Exception {
        for(String field:new String[]{"motor_linked","position_motor_in","base_weight_applied_lbs",
                "motor_tension_lbs","position_cable_left_in","position_cable_right_in","speed_motor_ips",
                "is_racked","is_grounded","is_cart_unlocked","control_mode"}) {
            stream.reset();
            assertTrue(stream.accept(sample(1,true,0,0),11));
            JSONObject bad=sample(2,false,1,10);
            bad.getJSONObject("body").put(field,"0");
            assertFalse(field,stream.accept(bad,12));
            assertFalse(field,stream.read(12).fresh);
        }
        assertFalse(stream.accept(sample(3,true,0,0).put("timestampMcbMs",100),13));
        assertFalse(stream.accept(sample(4,true,1000,0),14));
        assertTrue(stream.accept(sample(5,true,0,0),15));
        assertFalse(stream.accept(new JSONObject().put("msgtype",4137),16));
        assertFalse(stream.accept(sample(6,true,0,0),17));
        assertTrue(stream.read(17).fault);
        stream.reset();
        assertTrue(stream.accept(sample(1,true,0,0),18));
    }

    @Test public void independentFanAndTemperatureCannotRefreshMotorMeasurements() throws Exception {
        assertTrue(stream.accept(sample(10,true,0,0),10));
        JSONObject heat=new JSONObject().put("msgtype",4120).put("timestamp-mcb",400)
                .put("body",new JSONObject().put("location",0).put("temp_motor_c",26.7)
                        .put("fan_per",42).put("fan_speed_rpm",0));
        assertTrue(stream.accept(heat,400));
        LiveSensors.Snapshot s=stream.read(400);
        assertFalse(s.fresh);
        assertTrue(s.thermalFresh);
        assertEquals(42,s.fanPct,0);
        assertEquals(0,s.fanRpm,0);
        assertEquals(26.7,s.motorC,0.01);
        assertFalse(stream.read(2900).thermalFresh);
    }

    private long tick;
    private void tick(boolean rack,double x,double velocity) throws Exception {
        tick+=100;
        JSONObject event=sample(tick,rack,x,velocity);
        event.put("timestampMcbMs",event.remove("timestamp-mcb"));
        event.put("timestampServiceMs",event.remove("timestamp-service"));
        event.put("pc_test",true);
        assertTrue(stream.accept(event,tick));
    }

    private void grounded(double x) throws Exception {
        tick+=100;
        JSONObject event=sample(tick,false,x,0);
        event.getJSONObject("body").put("is_grounded",true);
        assertTrue(stream.accept(event,tick));
        assertFalse(stream.read(tick).active);
    }

    @Test public void slowDockAndOneFastSampleCannotCompleteASetupPull() throws Exception {
        tick(true,0,0);
        for(int i=1;i<=20;i++)tick(false,i*1.2,12);
        for(int i=1;i<=75;i++)tick(false,24-i*0.24,-2.4);
        tick(false,5.4,-6);
        grounded(0);
        tick(true,0,0);
        assertEquals(0,stream.read(tick).reps);
    }

    @Test public void v5TopStartEndsAtTopWithoutCountingTheDock() throws Exception {
        tick(true,0,0);
        for(int i=1;i<=35;i++)tick(false,i*1.2,12);
        for(int i=0;i<3;i++)tick(false,42,0);
        assertEquals(0,stream.read(tick).reps);
        for(int rep=1;rep<=3;rep++) {
            for(int i=1;i<=30;i++)tick(false,42-i*1.2,-12);
            for(int i=1;i<=30;i++)tick(false,6+i*1.2,12);
            assertEquals(rep,stream.read(tick).reps);
        }
        for(int i=0;i<20;i++)tick(false,42,0);
        for(int i=1;i<=175;i++)tick(false,42-i*0.24,-2.4);
        grounded(0);
        tick(true,0,0);
        assertEquals(3,stream.read(tick).reps);
    }

    @Test public void raisedStationaryStartMeasuresDownThenUp() throws Exception {
        tick(true,0,0);
        tick(false,24,0);
        for(int i=1;i<=15;i++)tick(false,24-i*1.2,-12);
        assertEquals(0,stream.read(tick).reps);
        for(int i=1;i<=15;i++)tick(false,6+i*1.2,12);
        assertEquals(1,stream.read(tick).reps);
        for(int i=1;i<=100;i++)tick(false,24-i*0.24,-2.4);
        grounded(0);
        assertEquals(1,stream.read(tick).reps);
        assertEquals(18,stream.read(tick).peakRomIn,0.01);
    }

    @Test public void repeatedGroundingPreservesFinishedRepsOnly() throws Exception {
        tick(true,0,0);
        for(int i=1;i<=20;i++)tick(false,i*1.2,12);
        for(int i=1;i<=15;i++)tick(false,24-i*1.2,-12);
        for(int i=1;i<=10;i++)tick(false,6+i*1.2,12);
        for(int i=0;i<5;i++)grounded(0);
        assertEquals(1,stream.read(tick).reps);
        assertEquals(0,stream.read(tick).romIn,0);
        for(int i=1;i<=20;i++)tick(false,i*1.2,12);
        assertEquals(1,stream.read(tick).reps);
        for(int i=1;i<=15;i++)tick(false,24-i*1.2,-12);
        assertEquals(2,stream.read(tick).reps);
    }

    @Test public void expiredExcursionCannotBeFinishedByAReplayedReturn() throws Exception {
        tick(true,0,0);
        for(int i=1;i<=20;i++)tick(false,i*1.2,12);
        assertFalse(stream.accept(sample(tick-100,false,0,-12),tick+100));
        assertFalse(stream.accept(sample(tick,false,0,-12),tick+200));
        assertEquals(0,stream.read(tick+200).reps);
        assertTrue(stream.read(tick+300).gap);
        assertFalse(stream.accept(sample(tick+100,false,0,-12),tick+301));
        assertEquals(0,stream.read(tick+301).reps);
    }

    @Test public void v5TwoRepStrokeSlowDockAndRackThenDifferentLifter() throws Exception {
        // Reviewed emulator trajectory, 100 ms ticks, 12 in/s and no
        // firmware-derived count. Setup rises from zero to 24, bottom is 6.
        tick(true,0,0);
        for(int i=1;i<=20;i++)tick(false,i*1.2,12);
        for(int i=0;i<3;i++)tick(false,24,0);
        assertEquals(0,stream.read(tick).reps);
        for(int i=1;i<=15;i++)tick(false,24-i*1.2,-12);
        assertEquals(1,stream.read(tick).reps);
        for(int i=1;i<=15;i++)tick(false,6+i*1.2,12);
        for(int i=1;i<=15;i++)tick(false,24-i*1.2,-12);
        for(int i=0;i<20;i++)tick(false,6,0);
        for(int i=1;i<=25;i++)tick(false,6-i*0.24,-2.4);
        tick(true,0,0);
        LiveSensors.Snapshot prior=stream.read(tick);
        assertEquals(2,prior.reps);
        assertEquals(27.116,prior.peakW,0.01);
        assertEquals(24,prior.peakRomIn,0.01);
        assertFalse(prior.active);
        tick(true,0,0);
        assertEquals(2,stream.read(tick).reps);
        tick(false,0,0);
        LiveSensors.Snapshot next=stream.read(tick);
        assertEquals(0,next.reps);
        assertEquals(0,next.peakW,0);
        assertEquals(0,next.peakRomIn,0);
    }

    @Test public void incompletePullAndGroundTransitionDoNotScore() throws Exception {
        tick(true,0,0);tick(false,5,50);tick(false,0,-50);
        tick(false,10,100);tick(false,6,-40);
        JSONObject dock=sample(tick+100,false,0,-60);
        dock.getJSONObject("body").put("is_grounded",true);
        assertTrue(stream.accept(dock,tick+100));
        assertEquals(0,stream.read(tick+100).reps);
        assertFalse(stream.read(tick+100).active);
    }

    private LiveSensors.Snapshot fixture(long t,boolean rack) throws Exception {
        JSONObject sample=sample(t,rack,0,0);
        sample.getJSONObject("body").put("motor_tension_lbs",0).put("is_grounded",true);
        assertTrue(stream.accept(sample,t));
        return stream.read(t);
    }
    @Test public void staleSameWeightEchoCannotUnlockTheNextPartner() throws Exception {
        BoardTurn turn=prepare();
        turn.echo(20,10,2,299);
        turn.sample(fixture(400,true),400);
        assertEquals(BoardTurn.Phase.FAILED,turn.phase);
    }
    @Test public void resumedRepsNeedFreshProofButNoExtraRep() throws Exception {
        BoardTurn turn=new BoardTurn(20,true);
        for(int t=100;t<=300;t+=100)turn.sample(fixture(t,true),t);
        turn.echo(20,10,2,400);
        turn.sample(fixture(400,true),400);
        assertFalse(turn.canFinish(stream.read(400)));
        turn.sample(fixture(500,true),500);
        assertTrue(turn.canFinish(stream.read(500)));
        assertFalse(turn.canFinish(stream.read(800)));
    }
    @Test public void unsolicitedRackBeforeFirstRepAllowsRetry() throws Exception {
        BoardTurn turn=prepare();
        turn.echo(20,10,2,301);
        turn.sample(fixture(400,true),400);
        turn.press(BoardTurn.Phase.READY,stream.read(400),400);
        turn.sample(fixture(500,false),500);
        turn.sample(fixture(600,true),600);
        assertFalse(turn.canFinish(stream.read(600)));
        assertEquals(BoardTurn.Request.ENGAGE,turn.press(BoardTurn.Phase.READY,stream.read(600),600));
    }
    @Test public void delayedLocalReceiptFailsEvenWithShortBoardInterval() throws Exception {
        BoardTurn turn=prepare();
        turn.echo(20,10,2,301);
        JSONObject delayed=sample(400,true,0,0);
        delayed.getJSONObject("body").put("motor_tension_lbs",0).put("is_grounded",true);
        stream.accept(delayed,600);
        turn.sample(stream.read(600),600);
        assertEquals(BoardTurn.Phase.FAILED,turn.phase);
    }

    @Test public void offDuringEngagementCanStillStopAfterFirstActiveSample() throws Exception {
        BoardTurn turn=prepare();
        turn.echo(20,10,2,301);
        turn.sample(fixture(400,true),400);
        assertEquals(BoardTurn.Request.ENGAGE,turn.press(BoardTurn.Phase.READY,stream.read(400),400));
        turn.sample(fixture(500,false),500);
        assertEquals(BoardTurn.Request.NONE,turn.press(BoardTurn.Phase.READY,stream.read(500),500));
        assertEquals(BoardTurn.Request.RACK,turn.press(BoardTurn.Phase.STARTING,stream.read(500),500));
        turn.sample(fixture(600,true),600);
        assertEquals(BoardTurn.Request.NONE,turn.press(BoardTurn.Phase.STARTING,stream.read(600),600));
        assertEquals(BoardTurn.Request.NONE,turn.press(BoardTurn.Phase.ACTIVE,stream.read(600),600));
        assertEquals(BoardTurn.Phase.READY,turn.phase);
    }

    private BoardTurn prepare() throws Exception {
        BoardTurn turn=new BoardTurn(20);
        assertEquals(BoardTurn.Request.NONE,turn.sample(fixture(100,true),100));
        assertEquals(BoardTurn.Request.NONE,turn.sample(fixture(200,true),200));
        assertEquals(BoardTurn.Request.PROFILE,turn.sample(fixture(300,true),300));
        assertEquals(BoardTurn.Phase.PROFILE,turn.phase);
        return turn;
    }
    @Test public void matchingProfileNeedsAFollowingSampleAndOnlyOneEngagement() throws Exception {
        BoardTurn turn=prepare();
        turn.sample(fixture(400,true),400);
        assertEquals(BoardTurn.Request.NONE,turn.press(BoardTurn.Phase.READY,stream.read(400),400));
        turn.echo(20,10,2,301);
        assertEquals(BoardTurn.Phase.PROFILE,turn.phase);
        turn.sample(fixture(500,true),500);
        assertEquals(BoardTurn.Request.ENGAGE,turn.press(BoardTurn.Phase.READY,stream.read(500),500));
        assertEquals(BoardTurn.Request.NONE,turn.press(BoardTurn.Phase.READY,stream.read(500),500));
        turn.sample(fixture(600,false),600);
        assertEquals(BoardTurn.Phase.ACTIVE,turn.phase);
        assertFalse(turn.canFinish(stream.read(600)));
        assertEquals(BoardTurn.Request.RACK,turn.fail());
        assertEquals(BoardTurn.Request.NONE,turn.press(BoardTurn.Phase.READY,stream.read(600),600));
    }
    @Test public void oldPartnersEchoRejectsTheNewTurn() throws Exception {
        BoardTurn turn=prepare();
        turn.echo(44,10,2,301);
        turn.echo(20,10,2,301);
        turn.sample(fixture(400,true),400);
        assertEquals(BoardTurn.Phase.FAILED,turn.phase);
        assertFalse(turn.canFinish(stream.read(400)));
    }
    @Test public void staleOrUnsupportedLoadNeverEngages() throws Exception {
        assertEquals(BoardTurn.Phase.FAILED,new BoardTurn(1).phase);
        assertEquals(BoardTurn.Phase.FAILED,new BoardTurn(101).phase);
        BoardTurn turn=prepare();
        turn.echo(20,10,2,301);
        turn.sample(fixture(400,true),400);
        assertEquals(BoardTurn.Request.NONE,turn.press(BoardTurn.Phase.READY,stream.read(700),700));
        turn.sample(fixture(900,true),900);
        assertEquals(BoardTurn.Phase.FAILED,turn.phase);
    }
}
