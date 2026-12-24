package app.homegym;

import org.json.JSONObject;

/**
 * Passive, single-listener display projection. This is neither a safety
 * interlock nor evidence that the machine is unloaded. Use one instance
 * per listener generation. All receipt and read times use elapsedRealtime.
 */
final class LiveSensors {
    static final long GAP_MS=300;
    private static final long THERMAL_MS=2500;
    private static final float W_PER_LBF_IPS=0.11298483f;
    private static final int MOTOR=4132, THERMAL=4120, ERROR=4137;
    private long stamp=-1, received=-1, heatStamp=-1, heatReceived=-1;
    private boolean fault,gap,racked,grounded,linked,cartUnlocked,active,armed;
    private float left,right,position,speed,tension,base,total,power,peak,fanPct,fanRpm,motorC;
    private int samples,mode;
    private final Motion motion=new Motion();

    static final class Snapshot {
        final boolean valid,fresh,active,racked,grounded,linked,cartUnlocked,gap,fault,thermalFresh;
        final float leftIn,rightIn,motorIn,speedIps,tensionLb,baseLb,totalLb;
        final float romIn,peakRomIn,powerW,peakW,fanPct,fanRpm,motorC;
        final int mode,reps,samples;
        final long timestampMs,receivedMs;
        private Snapshot(LiveSensors s,long now) {
            timestampMs=s.stamp; receivedMs=s.received;
            gap=s.gap; fault=s.fault;
            valid=s.received>=0 && !fault && !gap;
            fresh=valid && recent(now,s.received,GAP_MS);
            active=fresh && s.active && !s.grounded;
            racked=fresh && s.racked; grounded=fresh && s.grounded;
            linked=fresh && s.linked; cartUnlocked=fresh && s.cartUnlocked;
            leftIn=s.left; rightIn=s.right; motorIn=s.position; speedIps=s.speed;
            tensionLb=s.tension; baseLb=s.base; totalLb=s.total;
            mode=s.mode; samples=s.samples;
            reps=s.motion.count;
            romIn=s.motion.range; peakRomIn=s.motion.peakRange;
            powerW=s.power; peakW=s.peak;
            thermalFresh=!fault && recent(now,s.heatReceived,THERMAL_MS);
            fanPct=s.fanPct; fanRpm=s.fanRpm; motorC=s.motorC;
        }
    }

    synchronized Snapshot read(long nowMs) {
        // A render thread can sample its clock before a concurrent callback
        // acquires this lock. Suppress that frame without destroying a newer set.
        if(received>=0 && nowMs>=received && nowMs-received>=GAP_MS && !gap)invalidate();
        return new Snapshot(this,nowMs);
    }

    synchronized void reset() {
        invalidate();
        gap=fault=false;
        stamp=received=heatStamp=heatReceived=-1;
        samples=0;
        fanPct=fanRpm=motorC=0;
    }

    private void invalidate() {
        gap=true;
        active=armed=racked=grounded=linked=cartUnlocked=false;
        left=right=position=speed=tension=base=total=power=peak=0;
        mode=0;
        motion.clear(0);
    }

    private static boolean recent(long now,long since,long limit) {
        return since>=0 && now>=since && now-since<limit;
    }

    /** Ignore other message types and duplicates. A bad motor event breaks
     * continuity immediately. No field from it is carried into a new set. */
    synchronized boolean accept(JSONObject event,long receivedMs) {
        if(event==null || receivedMs<0 || fault)return false;
        long type=integer(event.opt("msgtype"));
        if(type==ERROR) {invalidate();fault=true;return false;}
        if(type!=MOTOR && type!=THERMAL)return false;
        long t=timestamp(event);
        JSONObject b=event.optJSONObject("body");
        if(type==THERMAL)return heat(b,t,receivedMs);
        if(t<0 || b==null) {invalidate();return false;}
        if(t<=stamp || receivedMs<received)return false;
        if(stamp>=0 && (t-stamp>=GAP_MS || receivedMs-received>=GAP_MS))invalidate();
        stamp=t;
        try {
            long control=integer(b.opt("control_mode"));
            if(!recognized(control))throw new IllegalArgumentException();
            boolean rack=flag(b,"is_racked"), ground=flag(b,"is_grounded");
            boolean link=flag(b,"motor_linked"), unlocked=flag(b,"is_cart_unlocked");
            float x=value(b,"position_motor_in",0,999.999);
            float l=value(b,"position_cable_left_in",-999.999,999.999);
            float r=value(b,"position_cable_right_in",-999.999,999.999);
            float v=value(b,"speed_motor_ips",-1000,1000);
            float force=value(b,"motor_tension_lbs",-1000,1000);
            float setting=value(b,"base_weight_applied_lbs",0,1000);
            float applied=value(b,"total_weight_applied_lbs",0,1000);
            if(!link || unlocked || (!armed && !rack)) {
                invalidate();
                return false;
            }
            armed=true; gap=false;
            mode=(int)control; racked=rack; grounded=ground; linked=link; cartUnlocked=unlocked;
            float previous=position;
            position=x; left=l; right=r; speed=v; tension=force; base=setting; total=applied;
            received=receivedMs; samples++;
            if(rack || ground) {
                power=0;
                if(rack)active=false;
                motion.rebase(x);
            } else {
                if(!active) {
                    active=true;
                    peak=0;
                    motion.clear(previous);
                }
                // Magnitude at the reported motor coordinate. Never double
                // this estimate for a bar or assume it is a measured peak.
                power=Math.abs(v*force)*W_PER_LBF_IPS;
                peak=Math.max(peak,power);
                motion.observe(previous,x,v);
            }
            return true;
        } catch(IllegalArgumentException invalid) {
            invalidate();
            return false;
        }
    }

    private boolean heat(JSONObject b,long t,long now) {
        if(t<0 || b==null || t<=heatStamp || now<heatReceived || integer(b.opt("location"))!=0)return false;
        try {
            float pct=value(b,"fan_per",0,100);
            float rpm=value(b,"fan_speed_rpm",0,100000);
            float c=value(b,"temp_motor_c",-273,1000);
            heatStamp=t; heatReceived=now; fanPct=pct; fanRpm=rpm; motorC=c;
            return true;
        } catch(IllegalArgumentException invalid) {
            heatReceived=-1;
            return false;
        }
    }

    private static boolean recognized(long mode) {
        return (mode>=10 && mode<=16) || mode==24 || mode==26 || mode==27;
    }

    // The service and the simulator serialize the same board clock with
    // different keys. The service wall clock is never used for freshness.
    private static long timestamp(JSONObject event) {
        if(!event.has("timestamp-mcb"))return integer(event.opt("timestampMcbMs"));
        long t=integer(event.opt("timestamp-mcb"));
        return event.has("timestampMcbMs") && t!=integer(event.opt("timestampMcbMs"))?-1:t;
    }
    private static long integer(Object raw) {
        if(!(raw instanceof Number))return -1;
        Number n=(Number)raw;
        long x=n.longValue();
        return x>=0 && x<=(1L<<53)-1 && n.doubleValue()==x?x:-1;
    }
    private static boolean flag(JSONObject body,String key) {
        Object value=body.opt(key);
        if(!(value instanceof Boolean))throw new IllegalArgumentException();
        return (Boolean)value;
    }
    private static float value(JSONObject body,String key,double min,double max) {
        Object value=body.opt(key);
        if(!(value instanceof Number))throw new IllegalArgumentException();
        double x=((Number)value).doubleValue();
        if(!(x>=min && x<=max))throw new IllegalArgumentException();
        return (float)x;
    }

    /** Estimate completed excursions in either direction. A dock pickup and
     * the first descent are identical in both simulator plans. Without move
     * metadata this counts that pair on the descent, even for a top start.
     * Only travel supported by both displacement and velocity earns credit. */
    private static final class Motion {
        int count,direction;
        float origin,range,peakRange,outward,returned;
        void clear(float x) {count=0;peakRange=0;rebase(x);}
        void rebase(float x) {direction=0;restart(x);}
        void restart(float x) {origin=x;range=outward=returned=0;}
        void observe(float previous,float x,float velocity) {
            float delta=x-previous;
            boolean moving=Math.abs(velocity)>3 && delta*velocity>0;
            if(direction==0) {
                if(!moving)return;
                origin=previous;
                direction=delta>0?1:-1;
            }
            float distance=direction*(x-origin);
            float step=direction*delta;
            if(moving && step>0 && distance>range) {
                outward+=Math.min(step,distance-range);
                range=distance;
                peakRange=Math.max(peakRange,range);
            }
            // A slow dock cannot be converted to a rep by one faster sample
            // near home. Backtracking also cancels prior return travel.
            if(step>0) returned=Math.max(0,returned-step);
            else if(moving) returned-=step;
            if(moving && step<0 && outward>=7 && returned>=range*0.70f && distance<=range*0.30f) {
                count++;
                restart(x);
            } else if(distance<0) {
                // Continue following the return to its local minimum so the
                // next stroke is measured from there, in the same direction.
                restart(x);
            }
        }
    }
}
