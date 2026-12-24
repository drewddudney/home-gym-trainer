package app.homegym;

import java.util.List;

/** All this app asks of the tablet's Bluetooth for headphones and speakers. Called on the thread of HeadsetDesk only.
 *  On purpose there is no way here to turn Bluetooth off: the watches hang on it.
 *  Real: HeadsetAndroid. For the tests, and for the test tablet, which has no Bluetooth: FakeHeadset. */
interface HeadsetPort {
    enum Radio {NONE,OFF,CHANGING,ON}
    enum Bond {NEW,PAIRING,PAIRED}
    enum Link {AWAY,CALLING,LINKED,LEAVING}
    /** Something to listen with. The address never leaves the app and never goes to a log. */
    final class Device {
        final String address,name;final HeadsetList.Kind kind;final Bond bond;final Link link;
        Device(String address,String name,HeadsetList.Kind kind,Bond bond,Link link) {
            this.address=address;this.name=name;this.kind=kind;this.bond=bond;this.link=link;
        }
    }
    /** Why a call did nothing. MISSING: this Android has no such call. */
    enum Answer {OK,REFUSED,MISSING}
    Radio radio();
    void turnOn();
    /** The service that sends sound over Bluetooth answers. The first question starts it. */
    boolean ready();
    /** The paired ones, and what the last search has found. */
    List<Device> devices();
    boolean musicActive();
    boolean search();
    boolean searching();
    /** Ends a search of ours. */
    void still();
    boolean pair(String address);
    void unpair(String address);                       // also ends a pairing that is under way
    Answer connect(String address);
    Answer disconnect(String address);
    Answer forget(String address);
    /** Android sends the sound to headphones now. */
    boolean heard();
}
