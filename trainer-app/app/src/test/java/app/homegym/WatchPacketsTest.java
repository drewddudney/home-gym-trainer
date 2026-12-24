package app.homegym;

import static org.junit.Assert.*;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

/** Byte for byte what a watch is told. The other version of the packets is in tools/make_test_data.py. */
public class WatchPacketsTest {
    static String hex(byte[] b){StringBuilder s=new StringBuilder();if(b!=null)for(byte x:b)s.append(String.format("%02x",x));return s.toString();}
    static byte[] bytes(String hex){byte[] b=new byte[hex.length()/2];for(int i=0;i<b.length;i++)b[i]=(byte)Integer.parseInt(hex.substring(2*i,2*i+2),16);return b;}
    static WatchPackets.Live live(JSONObject in) throws Exception {
        WatchPackets.Live v=new WatchPackets.Live();
        v.open=in.getBoolean("open");v.paused=in.getBoolean("paused");v.lifting=in.getBoolean("lifting");v.on=in.getBoolean("on");
        v.mayChange=in.getBoolean("mayChange");v.known=in.getBoolean("known");v.bar=in.getBoolean("bar");
        v.loaded=in.getBoolean("loaded");v.playing=in.getBoolean("playing");v.phone=in.getBoolean("phone");
        v.people=in.getInt("people");v.turn=in.getInt("turn");v.mode=in.getInt("mode");
        v.weight=in.getDouble("weight");v.low=in.getDouble("low");v.high=in.getDouble("high");
        v.move=in.getString("move");v.title=in.getString("title");v.artist=in.getString("artist");
        v.rest=in.getInt("rest");v.frozen=in.getBoolean("frozen");v.restEnds=in.getLong("restEnds");v.restLeft=in.getLong("restLeft");
        return v;
    }

    @Test public void everyStateHasItsBytes() throws Exception {
        JSONArray steps=TestData.read("watch.json").getJSONArray("steps");
        WatchPackets p=new WatchPackets();
        int states=0,cues=0;
        for(int i=0;i<steps.length();i++) {
            JSONObject s=steps.getJSONObject(i);
            JSONArray told=s.getJSONArray("told");
            String at="step "+i;
            if(s.has("cue")) {
                JSONArray c=s.getJSONArray("cue");
                int left=c.getInt(1);
                assertEquals(at,told.getJSONArray(0).getString(1),hex(p.cue(c.getInt(0)==1,left,c.getInt(2))));
                cues++;
                continue;
            }
            long t=s.getLong("t");
            int bits=p.put(live(s.getJSONObject("in")),s.getJSONObject("in").getInt("watches"),t),expected=0;
            for(int k=0;k<told.length();k++) {
                int d=told.getJSONArray(k).getInt(0);
                expected|=1<<d;
                assertEquals(at+" told",told.getJSONArray(k).getString(1),hex(p.read(d,t)));
            }
            assertEquals(at+" what is told",expected,bits);
            assertEquals(at+" state",s.getString("state"),hex(p.read(WatchPackets.STATE_OUT,t)));
            assertEquals(at+" live",s.getString("live"),hex(p.read(WatchPackets.LIVE_OUT,t)));
            assertEquals(at+" text",s.getString("text"),hex(p.read(WatchPackets.TEXT_OUT,t)));
            assertEquals(at+" live later",s.getString("live2"),hex(p.read(WatchPackets.LIVE_OUT,s.getLong("t2"))));
            states++;
        }
        assertTrue(states+" states, "+cues+" cues",states>=200 && cues>=30);
    }
    /** What the watch app writes. Its own tests make the same bytes from the same file. */
    @Test public void everythingTheWatchAppWritesIsUnderstood() throws Exception {
        JSONObject g=TestData.read("watch.json");
        JSONArray sends=g.getJSONArray("sends");
        int commands=0;
        for(int i=0;i<sends.length();i++) {
            JSONObject s=sends.getJSONObject(i);
            byte[] b=bytes(s.getString("bytes"));
            String at=s.toString();
            if(s.has("command")) {
                JSONArray a=s.getJSONArray("command");
                WatchPackets.Command c=WatchPackets.command(b);
                assertEquals(at,a.getInt(0),c.what);assertEquals(at,a.getInt(1),c.wearer);assertEquals(at,a.getInt(2),c.value);
                assertFalse(at,c.on());
                commands|=1<<c.what;
            } else if(s.has("heart")) {
                JSONArray a=s.getJSONArray("heart");
                assertArrayEquals(at,new int[]{a.getInt(0),a.getInt(1)},WatchPackets.heart(b));
            } else {
                JSONArray a=s.getJSONArray("hello");
                WatchPackets.Hello h=WatchPackets.hello(b);
                assertEquals(at,a.getInt(0),h.wearer);assertEquals(at,0,h.kind);assertEquals(at,a.getString(1),h.name);
            }
        }
        assertEquals("every command but weight on",(1<<WatchPackets.END+1)-2,commands);
        JSONObject no=g.getJSONObject("refusals");
        assertEquals(WatchPackets.NO_WORKOUT,no.getInt("notInWorkout"));assertEquals(WatchPackets.NOT_NOW,no.getInt("notNow"));
        assertEquals(WatchPackets.FAILED,no.getInt("failed"));assertEquals(WatchPackets.UNKNOWN,no.getInt("unknown"));
        assertEquals(WatchPackets.PARTNERS_SET,no.getInt("partnersSet"));
    }
    @Test public void theServiceIsTheOneTheWatchLooksFor() throws Exception {
        JSONObject g=TestData.read("watch.json");
        assertEquals(g.getString("service"),WatchPackets.id(WatchPackets.SERVICE).toString());
        JSONArray all=g.getJSONArray("characteristics");
        assertEquals(7,all.length());
        for(int i=0;i<7;i++) {
            String id=all.getJSONObject(i).getString("id");
            int d=WatchPackets.digit(java.util.UUID.fromString(id));
            assertTrue(id,d>=2);
            WatchRadio.Port port=WatchRadio.Port.of(d);
            assertEquals(id,all.getJSONObject(i).getInt("properties"),port.properties);
            assertEquals(id,all.getJSONObject(i).getInt("permissions"),port.permissions);
            assertEquals(id,all.getJSONObject(i).getBoolean("tells"),port.tells());
        }
        assertEquals(0,WatchPackets.digit(java.util.UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")));
    }
}
