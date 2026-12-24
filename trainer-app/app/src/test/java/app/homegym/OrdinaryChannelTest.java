package app.homegym;

import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public final class OrdinaryChannelTest {
    @Test public void physicalWireAcceptsOnlyFixedInfoQuery() throws Exception {
        JSONObject query=new JSONObject(OrdinaryChannel.INFO.wire(false));
        assertEquals(4134,query.getInt("msgtype"));
        assertEquals(2,query.length());
        assertEquals(9,query.getJSONObject("body").getInt("component_type"));
        assertEquals(1,query.getJSONObject("body").length());
        for(BoardTurn.Request action:BoardTurn.Request.values()){
            if(action==BoardTurn.Request.NONE)continue;
            OrdinaryChannel.Packet packet=OrdinaryChannel.simulation(action,42);
            assertThrows(SecurityException.class,()->packet.wire(false));
            JSONObject msg=new JSONObject(packet.wire(true));
            if(action==BoardTurn.Request.PROFILE)
                assertEquals(42,msg.getJSONObject("body").getInt("base_weight_lbs"));
            else assertEquals(action==BoardTurn.Request.RACK,msg.getJSONObject("body").getBoolean("rack_en"));
        }
        assertThrows(SecurityException.class,()->OrdinaryChannel.finishSimulation().wire(false));
    }

    private JSONObject reply(long timestamp,String part)throws Exception{
        return new JSONObject().put("msgtype",4130).put("timestamp-mcb",timestamp)
            .put("body",new JSONObject().put("part_number",part).put("firmware_version","5.2.18.0"));
    }
    @Test public void requireNewerBoardAndReceiptAndIgnoreAccessory()throws Exception{
        OrdinaryChannel.Check check=new OrdinaryChannel.Check();
        assertTrue(check.start(100,600));
        check.receive(reply(100,"500-0102"),620,630);
        check.receive(reply(110,"500-0102"),590,640);
        check.receive(reply(120,"500-0200"),630,650);
        assertEquals(OrdinaryChannel.Check.State.PENDING,check.state(655));
        check.receive(reply(130,"500-0102"),655,660);
        assertEquals(OrdinaryChannel.Check.State.REPLIED,check.state(661));
        assertFalse(check.start(140,662));
    }
    @Test public void denialOrLateReplyCannotBeTreatedAsSuccess()throws Exception{
        for(boolean denied:new boolean[]{true,false}){
            OrdinaryChannel.Check check=new OrdinaryChannel.Check();
            assertTrue(check.start(100,600));
            if(denied)check.refused();
            check.receive(reply(300,"500-0102"),2800,2810);
            assertEquals(denied?OrdinaryChannel.Check.State.DENIED:OrdinaryChannel.Check.State.EXPIRED,
                         check.state(2810));
        }
    }
}
