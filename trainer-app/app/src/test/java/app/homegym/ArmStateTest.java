package app.homegym;

import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public class ArmStateTest {
    private final ArmState arms=new ArmState();
    private void send(int type,String body) throws Exception {
        arms.message(new JSONObject("{\"msgtype\":"+type+",\"timestamp-mcb\":1,\"body\":"+body+"}"),77);
    }

    @Test public void silentBoardNeverShutsTheDialAndIsNotCalledKnown() {
        assertEquals("",arms.blocked());
        assertFalse(arms.left().known);
        assertTrue(arms.left().locked);
        assertEquals(0,arms.lastButtonMs(false));
        assertTrue(arms.linked(false));
        assertEquals("",arms.notice());
    }
    @Test public void heightBlocksWhileTheArmIsBetweenTwoDetents() throws Exception {
        send(4128,"{\"left_cart_position\":9,\"right_cart_position\":6}");
        assertEquals("",arms.blocked());
        assertEquals(9,arms.left().height,0);
        assertEquals(6,arms.right().height,0);
        send(4128,"{\"left_cart_position\":9,\"right_cart_position\":0}");
        assertEquals("Lock the right arm",arms.blocked());
        assertEquals("last detent stays on the guide",6,arms.right().height,0);
        assertFalse(arms.right().locked);
        send(4128,"{\"left_cart_position\":0,\"right_cart_position\":0}");
        assertEquals("Lock both arms",arms.blocked());
        send(4128,"{\"left_cart_position\":1,\"right_cart_position\":4}");
        assertEquals("",arms.blocked());
        assertTrue(arms.right().known);
    }
    @Test public void everyJointMustBeLocked() throws Exception {
        send(4133,"{\"side\":0,\"position\":4,\"is_unlocked\":false}");
        send(4129,"{\"left_position\":4,\"left_unlocked\":false,\"right_position\":5,\"right_unlocked\":false}");
        send(4128,"{\"left_cart_position\":9,\"right_cart_position\":9}");
        assertEquals("",arms.blocked());
        assertEquals(4,arms.left().angle,0);
        assertEquals(5,arms.right().rotation);
        send(4133,"{\"side\":0,\"position\":0,\"is_unlocked\":true}");
        assertEquals("Lock the left arm",arms.blocked());
        assertEquals(4,arms.left().angle,0);
        send(4133,"{\"side\":0,\"position\":5,\"is_unlocked\":false}");
        assertEquals("",arms.blocked());
        // column: a detent that is not reached is not locked, whatever the flag says
        send(4129,"{\"left_position\":4,\"left_unlocked\":false,\"right_position\":0,\"right_unlocked\":false}");
        assertEquals("Lock the right arm",arms.blocked());
        send(4129,"{\"left_position\":4,\"left_unlocked\":true,\"right_position\":5,\"right_unlocked\":false}");
        assertEquals("Lock the left arm",arms.blocked());
    }
    @Test public void theNewerArmMessageCountsToo() throws Exception {
        send(4113,"{\"is_rotation_and_telescope_locked\":false,\"is_rotation_locked\":true,\"location\":0,\"rotation_position\":1,\"side\":0,\"telescope_position\":0}");
        assertEquals("Lock the left arm",arms.blocked());
        send(4113,"{\"is_rotation_and_telescope_locked\":true,\"is_rotation_locked\":true,\"location\":0,\"rotation_position\":3,\"side\":0,\"telescope_position\":2}");
        assertEquals("",arms.blocked());
        assertEquals(3,arms.left().angle,0);
        send(4113,"{\"is_rotation_and_telescope_locked\":true,\"location\":7,\"rotation_position\":3}");
        assertFalse("unknown side is dropped",arms.right().known);
    }
    @Test public void unreadableSensorIsNamedAndNeverShownAsAPosition() throws Exception {
        send(4128,"{\"left_cart_position\":255,\"right_cart_position\":9}");
        assertEquals("Left arm position cannot be read",arms.blocked());
        assertEquals(0,arms.left().height,0);
        assertFalse(arms.left().readable);
        send(4128,"{\"left_cart_position\":8,\"right_cart_position\":9}");
        assertEquals("",arms.blocked());
    }
    @Test public void cartFlagOfTheReadingsBlocksToo() {
        arms.cart(true);
        assertEquals("Lock the arms",arms.blocked());
        arms.cart(false);
        assertEquals("",arms.blocked());
    }
    @Test public void pressIsTimedAndReleaseIsNot() throws Exception {
        send(8195,"{\"button_event\":1,\"button_id\":0,\"part_num\":300,\"button_state\":1}");
        assertEquals(77,arms.lastButtonMs(false));
        assertEquals(0,arms.lastButtonMs(true));
        arms.message(new JSONObject("{\"msgtype\":8195,\"body\":{\"button_event\":3,\"part_num\":300}}"),99);
        assertEquals(77,arms.lastButtonMs(false));
        arms.message(new JSONObject("{\"msgtype\":8195,\"body\":{\"button_event\":1,\"part_num\":1100}}"),120);
        assertEquals(120,arms.lastButtonMs(true));
        arms.message(new JSONObject("{\"msgtype\":8195,\"body\":{\"button_event\":1,\"part_num\":200}}"),130);
        assertEquals("the ring is neither",77,arms.lastButtonMs(false));
    }
    @Test public void theWeakerHandleDecides() throws Exception {
        assertEquals(-1,arms.battery(ArmState.HANDLES).percent);
        send(8199,"{\"component_type\":5,\"part_num\":300,\"serial_number\":1,\"battery_state\":1,\"battery_level_pct\":80}");
        send(8199,"{\"component_type\":5,\"part_num\":300,\"serial_number\":2,\"battery_state\":2,\"battery_level_pct\":12}");
        assertEquals(12,arms.battery(ArmState.HANDLES).percent);
        assertTrue(arms.battery(ArmState.HANDLES).low);
        assertFalse(arms.battery(ArmState.BAR).low);
        assertEquals("Handle battery low",arms.notice());
        send(8199,"{\"component_type\":5,\"part_num\":300,\"serial_number\":2,\"battery_state\":1,\"battery_level_pct\":0,\"battery_level_mv\":1610}");
        assertEquals("",arms.notice());
        assertEquals("0 % with a good state is no measurement",80,arms.battery(ArmState.HANDLES).percent);
        send(8199,"{\"component_type\":3,\"battery_state\":3,\"is_plugged_in\":true}");
        assertEquals("charging is not a warning","",arms.notice());
    }
    @Test public void leavingHandleIsNoticed() throws Exception {
        send(8192,"{\"event\":4,\"part_num\":300}");
        assertFalse(arms.linked(false));
        assertTrue(arms.linked(true));
        send(8192,"{\"event\":1,\"part_num\":300}");
        assertTrue(arms.linked(false));
    }
    @Test public void rememberedPositionsAreShownButNotTrusted() throws Exception {
        send(4128,"{\"left_cart_position\":9,\"right_cart_position\":2}");
        send(4133,"{\"side\":1,\"position\":5,\"is_unlocked\":false}");
        ArmState next=new ArmState();
        next.remember(arms.positions());
        assertEquals(9,next.left().height,0);
        assertEquals(5,next.right().angle,0);
        assertFalse(next.left().known);
        next.message(new JSONObject("{\"msgtype\":4128,\"body\":{\"left_cart_position\":3,\"right_cart_position\":3}}"),1);
        next.remember("1,1,1,1,1,1");
        assertEquals("news beats memory",3,next.left().height,0);
        next.remember("x");next.remember(null);next.remember("1,2");
        assertEquals("",next.blocked());
    }
    @Test public void damagedMessagesChangeNothing() throws Exception {
        arms.message(new JSONObject("{\"msgtype\":4128}"),1);
        send(4128,"{}");send(4129,"{}");send(4133,"{}");send(4113,"{}");send(8195,"{}");send(8192,"{}");send(4131,"{}");
        assertEquals("",arms.blocked());
        assertFalse(arms.left().known);
    }
}
