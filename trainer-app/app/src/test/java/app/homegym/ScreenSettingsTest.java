package app.homegym;

import org.junit.Test;
import java.util.ArrayList;
import java.util.List;
import static org.junit.Assert.*;

public class ScreenSettingsTest {
    private boolean allowed=true;
    private int level=132,timeout=600000;
    private final List<Float> window=new ArrayList<>();
    private final AroundTest.Prefs prefs=new AroundTest.Prefs();
    private final ScreenSettings.Device device=new ScreenSettings.Device() {
        public boolean allowed(){return allowed;}
        public int brightness(){return level;}
        public void brightness(int l){assertTrue(allowed);level=l;}
        public int timeout(){return timeout;}
        public void timeout(int ms){assertTrue(allowed);timeout=ms;}
        public void window(float part){window.add(part);}
    };
    private final ScreenSettings screen=new ScreenSettings(device,prefs);

    @Test public void percentAndBackIsTheSame() {
        for(int p=0;p<=100;p++)assertEquals(p,ScreenSettings.percent(ScreenSettings.level(p)));
        assertEquals(10,ScreenSettings.level(0));              // never black
        assertEquals(255,ScreenSettings.level(100));
        assertEquals(0,ScreenSettings.percent(0));             // another app can go lower
        assertEquals(255,ScreenSettings.level(400));
    }
    @Test public void changesAndroidsOwnValues() {
        assertEquals(50,screen.brightness());
        screen.brightness(80);
        assertEquals(206,level);assertTrue(window.isEmpty());assertTrue(prefs.all.isEmpty());
        assertEquals(10,screen.minutes());
        screen.minutes(30);
        assertEquals(1800000,timeout);
        screen.resume();
        assertTrue(window.isEmpty());                          // the window is never touched, the black sleep page has it
    }
    @Test public void withoutThePermissionOnlyThisWindow() {
        allowed=false;
        screen.brightness(0);screen.minutes(5);
        assertEquals(132,level);assertEquals(600000,timeout);
        assertEquals(10/255f,window.get(0),.0001);
        assertEquals(0,screen.brightness());
        new ScreenSettings(device,prefs).resume();           // after a new start
        assertEquals(10/255f,window.get(1),.0001);
        allowed=true;
        screen.resume();
        assertEquals(-1f,window.get(2),0);
        assertEquals(50,screen.brightness());                  // Android's value again
        assertTrue(prefs.all.isEmpty());
    }
    @Test public void words() {
        assertEquals("The screen goes dark after 10 minutes without a touch, never during a workout or with weight on.",ScreenSettings.words(10,true));
        assertTrue(ScreenSettings.words(60,true).contains("after 1 hour"));
        assertTrue(ScreenSettings.words(0,false).contains("less than a minute"));
        assertTrue(ScreenSettings.words(10,false).contains("needs a permission"));
        for(int m:ScreenSettings.MINUTES)assertTrue(m>=5);     // long enough for a rest between two sets that are logged by hand
    }
}
