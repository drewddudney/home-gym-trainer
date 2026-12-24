package app.homegym;

/** One simulated controller turn. A receipt is not an observation. */
final class BoardTurn {
    enum Phase {WAITING, PROFILE, READY, STARTING, ACTIVE, STOPPING, ENDED, FAILED}
    enum Request {NONE, PROFILE, ENGAGE, RACK}
    final int pounds;
    Phase phase=Phase.WAITING;
    private int idle;
    private long sent, stamp=-1, receipt=-1, requestedAt, echoStamp=-1, engageSent;
    private final boolean hasSavedReps;
    private boolean echoed, everOn;
    BoardTurn(int pounds) {this(pounds,false);}
    BoardTurn(int pounds,boolean hasSavedReps) {
        this.hasSavedReps=hasSavedReps;
        this.pounds=pounds;
        if(pounds<5||pounds>100)phase=Phase.FAILED;
    }
    void echo(double weight,int mode,int location,long boardMs) {
        if(phase==Phase.WAITING||phase==Phase.FAILED)return;
        if(boardMs<requestedAt || weight!=pounds || mode!=10 || location!=2)phase=Phase.FAILED;
        else if(phase==Phase.PROFILE){echoed=true;echoStamp=boardMs;}
    }
    private static boolean fresh(LiveSensors.Snapshot s,long now) {
        // A snapshot may have been taken before the worker handled the action.
        return s!=null && s.fresh && now>=s.receivedMs && now-s.receivedMs<LiveSensors.GAP_MS;
    }
    static boolean idle(LiveSensors.Snapshot s) {
        return s.fresh && s.racked && s.grounded && s.linked && !s.cartUnlocked && s.mode==10
                && s.leftIn==0 && s.rightIn==0 && s.motorIn==0
                && s.speedIps==0 && s.totalLb==5 && s.tensionLb==0;
    }
    Request sample(LiveSensors.Snapshot s,long now) {
        if(phase==Phase.FAILED)return Request.NONE;
        // A blocking request can delay the watchdog. Check the deadline
        // before a late callback can advance the state and hide the timeout.
        if(expired(now) || !fresh(s,now))return fail();
        if((stamp>=0 && (s.timestampMs-stamp>=LiveSensors.GAP_MS
                || s.receivedMs-receipt>=LiveSensors.GAP_MS || s.receivedMs<receipt))||s.fault||s.gap||s.mode!=10||!s.linked||s.cartUnlocked)return fail();
        if(s.timestampMs<=stamp)return Request.NONE;
        stamp=s.timestampMs;receipt=s.receivedMs;
        switch(phase) {
            case WAITING:
                if(!idle(s))return fail();
                if(++idle>=3){phase=Phase.PROFILE;requestedAt=stamp;sent=now;return Request.PROFILE;}
                break;
            case PROFILE:
                if(!idle(s))return fail();
                if(echoed && s.timestampMs>echoStamp && s.baseLb==pounds && s.receivedMs>sent)phase=Phase.READY;
                break;
            case READY:
                if(!idle(s)||s.baseLb!=pounds)return fail();
                break;
            case STARTING:
                if(s.baseLb!=pounds || (s.racked ? !idle(s) : s.totalLb!=pounds))return fail();
                if(!s.racked && s.receivedMs>engageSent){everOn=true;phase=Phase.ACTIVE;}
                break;
            case ACTIVE:
                if(s.baseLb!=pounds||!s.racked && s.totalLb!=pounds)return fail();
                if(s.racked)phase=idle(s)?afterRack(s):Phase.FAILED;
                break;
            case STOPPING:
                if(s.baseLb!=pounds || (!s.racked && s.totalLb!=pounds))return fail();
                if(!s.racked && s.receivedMs>engageSent)everOn=true;
                if(s.racked && s.receivedMs>sent) {
                    if(!everOn || !idle(s))return fail();
                    phase=afterRack(s);
                }
                break;
            case ENDED:
                if(!idle(s)||s.baseLb!=pounds)return fail();
                break;
            default:break;
        }
        return Request.NONE;
    }
    Request press(Phase expected,LiveSensors.Snapshot s,long now) {
        // An OFF gesture stays OFF even if the first active frame arrived
        // after touch-down. A late OFF at idle can never engage the board.
        if(phase!=expected && !(expected==Phase.STARTING && phase==Phase.ACTIVE))return Request.NONE;
        if(phase==Phase.READY && echoed && fresh(s,now) && idle(s) && s.baseLb==pounds
                && s.timestampMs==stamp && s.receivedMs==receipt) {
            // A zero-rep rack allows a retry within the same turn. Require
            // this attempt's own engagement before acknowledging its stop.
            everOn=false;engageSent=sent=now;phase=Phase.STARTING;return Request.ENGAGE;
        }
        if(phase==Phase.ACTIVE||phase==Phase.STARTING) {
            sent=now;phase=Phase.STOPPING;return Request.RACK;
        }
        return Request.NONE;
    }
    private boolean expired(long now) {
        return (phase==Phase.PROFILE||phase==Phase.STARTING||phase==Phase.STOPPING)
                && (now<sent || now-sent>=1500);
    }
    Request timeout(long now) {
        return expired(now)?fail():Request.NONE;
    }
    private Phase afterRack(LiveSensors.Snapshot s) {
        return s.reps>0?Phase.ENDED:Phase.READY;
    }
    boolean canFinish(LiveSensors.Snapshot s) {
        return s!=null && idle(s) && s.baseLb==pounds && s.timestampMs==stamp && s.receivedMs==receipt &&
                ((phase==Phase.ENDED && s.reps>0) || (phase==Phase.READY && hasSavedReps));
    }
    Request fail() {
        boolean stop=phase==Phase.STARTING||phase==Phase.ACTIVE;
        phase=Phase.FAILED;
        return stop?Request.RACK:Request.NONE;
    }
}
