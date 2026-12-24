package app.homegym;

import static org.junit.Assert.*;
import org.junit.Test;

public class WatchPatienceTest {
    @Test public void markerIsBoundToBootProcessAndImage() {
        String boot="0f3c1f6e-7d6a-4a3f-9d8e-1a2b3c4d5e6f",image="45850:127";
        String stat="101 (droid.bluetooth) S 4 5 6 7 8 9 10 11 12 13 14 15 16 17 18 19 20 21 876 23";
        String marker=boot+" 101 876 "+image;
        assertTrue(WatchBluetooth.matches(marker,boot,stat,image));
        for(String bad:new String[]{null,"",boot,marker+" extra",marker.replace("101","102")})
            assertFalse(WatchBluetooth.matches(bad,boot,stat,image));
        assertFalse(WatchBluetooth.matches(marker,boot,stat.replace("876","900"),image));
        assertFalse(WatchBluetooth.matches(marker,boot,stat,"45851:127"));
        assertFalse(WatchBluetooth.matches(marker,boot,stat,"45850:128"));
        assertFalse(WatchBluetooth.matches(marker,"",stat,image));
        assertFalse(WatchBluetooth.matches(marker,boot.replace('0','1'),stat,image));
    }
}
