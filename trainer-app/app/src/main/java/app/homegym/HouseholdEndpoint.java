package app.homegym;

import android.os.Build;
import java.io.IOException;

/** The household server, always at the trainer's own address: a private tunnel or "adb reverse" leads to it. */
final class HouseholdEndpoint {
    static final boolean EMULATOR="ranchu".equals(Build.HARDWARE)||"goldfish".equals(Build.HARDWARE);
    static final String BASE="http://127.0.0.1:"+BuildConfig.SERVER_PORT;
    static final String STORE="pi-v1";
    /** What an emulator is called. Only a household that was set up with this name takes its simulated lifts: never a real one. */
    static final String TEST_TABLET="test-tablet";

    static String identity() throws IOException {
        String value=EMULATOR?TEST_TABLET:Build.SERIAL;
        if(value==null || Build.UNKNOWN.equals(value))throw new IOException("Trainer identity unavailable");
        return value;
    }
    static String device() throws IOException {return identity();}
}
