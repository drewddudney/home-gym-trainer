package app.homegym;

import org.json.JSONException;
import org.json.JSONObject;

/** Ordinary service messages, without a reservation. No raw packet entry point.
 * The physical endpoint permits only the fixed device-information query.
 * A successful Binder return never establishes load state or ownership. */
final class OrdinaryChannel {
    private OrdinaryChannel(){}
    static final class Packet {
        private final String json;
        private final boolean rack;
        boolean isRack(){return rack;}
        private Packet(int type,JSONObject body)throws JSONException {
            rack=type==4136 && Boolean.TRUE.equals(body.opt("rack_en"));
            json=new JSONObject().put("msgtype",type).put("body",body).toString();
        }
        String wire(boolean fixture){
            if(!fixture && this!=INFO)throw new SecurityException("Physical load commands disabled");
            return json;
        }
    }
    static final Packet INFO;
    static {
        try {INFO=new Packet(4134,new JSONObject().put("component_type",9));}
        catch(JSONException e){throw new ExceptionInInitializerError(e);}
    }

    static Packet simulation(BoardTurn.Request action,int pounds)throws JSONException{
        JSONObject body=new JSONObject().put("location",2);
        switch(action){
            case PROFILE:
                if(pounds<5||pounds>100)throw new IllegalArgumentException();
                return new Packet(19,body.put("control_mode",10).put("base_weight_lbs",pounds));
            case RACK: case ENGAGE:
                return new Packet(4136,body.put("rack_en",action==BoardTurn.Request.RACK));
            default:throw new IllegalArgumentException();
        }
    }
    static Packet finishSimulation()throws JSONException{return new Packet(18,new JSONObject());}

    /** One explicit request after listener startup. Reject registration echoes,
     * duplicate timestamps and all accessory replies. No device ID is retained. */
    static final class Check {
        enum State {AVAILABLE,PENDING,REPLIED,DENIED,EXPIRED,CHANGED}
        private State state=State.AVAILABLE;
        private long floor,sent;
        synchronized boolean start(long stamp,long now){
            if(state!=State.AVAILABLE || stamp<0 || now<0)return false;
            floor=stamp;sent=now;state=State.PENDING;
            return true;
        }
        synchronized State state(long now){
            if(state==State.PENDING && (now<sent || now-sent>=2000))state=State.EXPIRED;
            return state;
        }
        synchronized void refused(){if(state==State.PENDING)state=State.DENIED;}
        synchronized void receive(JSONObject event,long received,long now){
            if(state(now)!=State.PENDING || received<=sent || received>now ||
                    event.has("pc_test") || event.optInt("msgtype")!=4130 ||
                    event.optLong("timestamp-mcb",-1)<=floor)return;
            JSONObject b=event.optJSONObject("body");
            if(b==null || !"500-0102".equals(b.optString("part_number")))return;
            state="5.2.18.0".equals(b.optString("firmware_version"))?State.REPLIED:State.CHANGED;
        }
    }
}
