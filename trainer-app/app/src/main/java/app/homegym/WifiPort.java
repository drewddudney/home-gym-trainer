package app.homegym;

import java.util.List;

/** All this app asks of the tablet's Wi-Fi. Called on the thread of WifiDesk only: an answer may take seconds.
 *  Real: WifiAndroid. For the tests, and for the test tablet, which has no Wi-Fi: FakeWifi. */
interface WifiPort {
    int OPEN=0,WPA=1,OTHER=2;                          // how a network is locked. OTHER cannot be joined here
    /** A network in reach. level in dBm. */
    final class Seen {
        final String name;final int lock,level,mhz;
        Seen(String name,int lock,int level,int mhz){this.name=name;this.lock=lock;this.level=level;this.mhz=mhz;}
    }
    /** A network Android has the password of. on: Android may join it by itself. ours: this app has added it, so it may forget it. */
    final class Saved {
        final int id,lock;final String name;final boolean on,ours;
        Saved(int id,String name,int lock,boolean on,boolean ours){this.id=id;this.name=name;this.lock=lock;this.on=on;this.ours=ours;}
    }
    final class Now {
        static final Now OFF=new Now(false,-1,"","",0,0,false);
        final boolean on,shaking;                      // shaking: the password is being checked
        final int id,level,mhz;                        // id -1: linked to nothing
        final String name,address;
        Now(boolean on,int id,String name,String address,int level,int mhz,boolean shaking) {
            this.on=on;this.id=id;this.name=name;this.address=address;this.level=level;this.mhz=mhz;this.shaking=shaking;
        }
        boolean joined(){return id>=0 && !address.isEmpty();}
    }
    Now now();
    boolean turn(boolean on);
    void scan();
    /** Why seen() stays empty: "", "permission" or "location". */
    String blind();
    List<Seen> seen();
    List<Saved> saved();
    /** Hands a network and its password to Android, which keeps it. -1: refused, for example because another app saved it. */
    int add(String name,int lock,String password,boolean hidden);
    /** Join this one now; all others are held back until allow(). */
    boolean only(int id);
    void allow(int id);
    /** The one the trainer comes back to by itself from now on: the root rejoin helper takes the highest priority. Lifts it above all
     *  others when this app has added it, and puts everything else this app has added below. */
    void prefer(int id);
    /** Only networks this app has added. */
    boolean forget(int id);
    /** Look for a known network now. */
    void again();
    void save();
    /** Counts up each time a network did not accept its password. */
    int refusals();
    boolean internet();
    /** Asks the home server; takes up to ten seconds, called on a thread of its own. */
    boolean server();
}
