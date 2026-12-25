package app.homegym;

/** What the watch link needs from Bluetooth. Real: WatchBluetooth. Tests and the test tablet, which has no Bluetooth, bring
 *  their own. A watch's link is never cut from here, only one of a phone that takes a watch's place. */
interface WatchRadio {
    /** The characteristics of the service, in the order and with the rights the household bridge gives them. */
    enum Port {
        HEART(WatchPackets.HEART_IN,8|4,16),STATE(WatchPackets.STATE_OUT,2|16,1),HELLO(WatchPackets.HELLO_IN,8,16),LIVE(WatchPackets.LIVE_OUT,2|16,1),
        COMMAND(WatchPackets.COMMAND_IN,8,16),TEXT(WatchPackets.TEXT_OUT,2,1),CUE(WatchPackets.CUE_OUT,2|16,1);
        final int digit,properties,permissions;    // properties: 2 read, 4 and 8 write, 16 tell. permissions: 1 read, 16 write
        Port(int digit,int properties,int permissions){this.digit=digit;this.properties=properties;this.permissions=permissions;}
        boolean tells(){return (properties&16)!=0;}
        static Port of(int digit){for(Port p:values())if(p.digit==digit)return p;return null;}
    }
    int OK=0,REFUSED=257;                          // BluetoothGatt.GATT_SUCCESS, GATT_FAILURE

    /** News from the air, all on the link's own thread. address = one central, a watch or a phone. */
    interface Ear {
        void ready();                              // Bluetooth is on and the service stands
        void gone(String why);                     // Bluetooth went off: every link is over
        void advertising(int error);               // the answer to advertise(): 0 = on air
        void connected(String address,int status);
        void disconnected(String address,int status);
        void read(String address,int request,int digit,int offset);
        void write(String address,int request,int digit,byte[] value,boolean answer,long received);
        void subscribed(String address,int request,int digit,byte[] value,boolean answer);
        void subscription(String address,int request,int digit);          // asks what is subscribed
        void sent();                               // the last tell() is out
    }
    void open(Ear ear);
    void close();
    /** quick: ten a second in place of four. */
    void advertise(boolean quick);
    void silence();
    /** silence() costs nobody their link. */
    default boolean quiet(){return false;}
    /** Ends the link of a phone. */
    void hangUp(String address);
    /** Keeps the link when nothing else on this tablet uses it. false = it is gone already. */
    boolean hold(String address);
    interface Request {
        boolean current();                         // valid off-thread, for one connection only
        void done(String result);                  // on the link thread
    }
    /** ASKED means submitted. Neither the Binder reply nor the journal measures acceptance. */
    void patience(String address,Request request);
    String ASKED="asked";
    interface Current {boolean valid();}
    /** Binder may already know about a disconnect or a stop queued behind a stalled link thread. */
    default Current current(String address){return ()->true;}
    boolean tell(String address,int digit,byte[] value);
    void answer(String address,int request,int status,int offset,byte[] value);
}
