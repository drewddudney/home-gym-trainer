package app.homegym;

import android.content.SharedPreferences;
import org.json.JSONObject;
import org.junit.Test;
import java.io.File;
import java.util.*;
import static org.junit.Assert.*;

/** Sleep, levels, Wi-Fi rule and the drawer's words. */
public class AroundTest {
    // ---- sleep
    private long clock=100000;
    private final List<String> calls=new ArrayList<>(),answers=new ArrayList<>();
    private LiftState state;
    private int cap=250;
    private LiftState lift(LiftState.Phase phase,boolean racked,long board,long received) {
        try {
            JSONObject b=new JSONObject("{base_weight_applied_lbs:5,total_weight_applied_lbs:5,motor_tension_lbs:5,position_motor_in:0,position_cable_left_in:0,position_cable_right_in:0,speed_motor_ips:0,is_grounded:true,control_mode:1}").put("is_racked",racked);
            MotorSample m=MotorSample.parse(new JSONObject().put("timestamp-mcb",board).put("body",b),received);
            return new LiftState(phase,0,null,LiftState.Who.NOBODY,racked,true,true,false,"","",m,5,0,0,0);
        } catch(Exception e){throw new AssertionError(e);}
    }
    private final LiftControl motor=new LiftControl() {
        public void open(Listener l){calls.add("open");}
        public void close(){calls.add("close");}
        public void prepare(int t,LoadSpec s,RepRules r,int n){calls.add("prepare");}
        public void on(int t,LiftState.Who w,LoadSpec shown){calls.add("on");}
        public void off(LiftState.Who w){calls.add("off");}
        public void neutral(){calls.add("neutral");}
        public LiftState state(){return state;}
        public int cap(){return cap;}
    };
    private final File file=new File(System.getProperty("java.io.tmpdir"),"sleep-"+System.nanoTime());
    private SleepRequest request() {
        file.deleteOnExit();
        return new SleepRequest(file,motor,new SleepRequest.Answer() {
            public void allowed(){answers.add("allowed");}
            public void refused(String why){answers.add("refused");}
        });
    }
    /** Looks every 20 ms with a new racked reading each time. */
    private boolean looks(SleepRequest r,int count,LiftState.Phase phase,boolean racked) {
        for(int i=0;i<count;i++){clock+=20;state=lift(phase,racked,clock,clock);if(!r.step(clock))return false;}
        return true;
    }
    @Test public void sleepRacksThenProvesThenWrites() {
        state=lift(LiftState.Phase.ON,false,1,clock);
        SleepRequest r=request();
        assertTrue(r.step(clock));
        assertTrue(looks(r,20,LiftState.Phase.ON,false));
        assertEquals(Collections.singletonList("off"),calls);
        assertFalse(file.exists());
        assertTrue(looks(r,20,LiftState.Phase.SETTING,true));
        assertEquals(Arrays.asList("off","neutral"),calls);      // racked but the 5 lb are not proven yet
        assertFalse(file.exists());
        assertTrue(looks(r,10,LiftState.Phase.NEUTRAL,true));      // 180 ms are not enough
        assertFalse(file.exists());
        assertTrue(looks(r,1,LiftState.Phase.NEUTRAL,true));
        assertTrue(file.exists());
        assertEquals(Collections.singletonList("allowed"),answers);
        assertTrue(file.delete());                                 // the helper took it
        assertFalse(looks(r,1,LiftState.Phase.NEUTRAL,true));
        assertEquals(1,answers.size());
    }
    @Test public void oneUnrackedReadingStartsTheProofAgain() {
        SleepRequest r=request();
        assertTrue(looks(r,8,LiftState.Phase.NEUTRAL,true));
        assertTrue(looks(r,1,LiftState.Phase.NEUTRAL,false));
        assertTrue(looks(r,10,LiftState.Phase.NEUTRAL,true));
        assertFalse(file.exists());
        assertTrue(looks(r,1,LiftState.Phase.NEUTRAL,true));
        assertTrue(file.exists());
    }
    @Test public void sleepIsNeverWrittenWhileUnrackedAndGivesUp() {
        SleepRequest r=request();
        for(int i=0;i<200;i++) {
            boolean more=looks(r,1,LiftState.Phase.NEUTRAL,i%10!=0);  // racked most of the time, never for long enough
            assertFalse(file.exists());
            if(!more)break;
        }
        assertEquals(Collections.singletonList("refused"),answers);
    }
    @Test public void repeatedOrOldReadingsProveNothing() {
        state=lift(LiftState.Phase.NEUTRAL,true,5,clock);
        SleepRequest r=request();
        for(int i=0;i<200 && r.step(clock);i++)clock+=20;           // the same reading over and over
        assertFalse(file.exists());
        assertEquals(Collections.singletonList("refused"),answers);
    }
    @Test public void weightAfterTheRequestTakesItBack() {
        SleepRequest r=request();
        assertTrue(looks(r,12,LiftState.Phase.NEUTRAL,true));
        assertTrue(file.exists());
        assertFalse(looks(r,1,LiftState.Phase.ON,false));
        assertFalse(file.exists());
        assertEquals(Arrays.asList("neutral","off"),calls);
        assertEquals(Arrays.asList("allowed","refused"),answers);
    }
    @Test public void withoutAHelperTheRequestIsRemoved() {
        SleepRequest r=request();
        assertFalse(looks(r,300,LiftState.Phase.NEUTRAL,true));
        assertFalse(file.exists());
        assertEquals(Collections.singletonList("allowed"),answers);
    }
    @Test public void aClosedLinkAllowsSleepUnlessItsLastReadingWasUnracked() {
        state=lift(LiftState.Phase.CLOSED,true,5,1000);
        assertTrue(request().step(clock));
        assertTrue(file.delete());
        assertTrue(calls.isEmpty());
        state=lift(LiftState.Phase.CLOSED,false,5,1000);
        SleepRequest r=request();
        for(int i=0;i<200 && r.step(clock);i++)clock+=20;
        assertFalse(file.exists());
        assertEquals(Arrays.asList("allowed","refused"),answers);
    }
    @Test public void readOnlyBuildSleepsOnRackedReadingsAlone() {
        cap=0;
        assertTrue(looks(request(),12,LiftState.Phase.CONNECTING,true));
        assertTrue(file.exists());
        assertTrue(file.delete());
    }

    // ---- levels
    static final class Prefs implements SharedPreferences,SharedPreferences.Editor {
        final Map<String,Object> all=new HashMap<>();
        public Map<String,?> getAll(){return all;}
        public String getString(String k,String d){return all.containsKey(k)?(String)all.get(k):d;}
        public Set<String> getStringSet(String k,Set<String> d){return d;}
        public int getInt(String k,int d){return all.containsKey(k)?(Integer)all.get(k):d;}
        public long getLong(String k,long d){return d;}
        public float getFloat(String k,float d){return d;}
        public boolean getBoolean(String k,boolean d){return d;}
        public boolean contains(String k){return all.containsKey(k);}
        public Editor edit(){return this;}
        public void registerOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener l){}
        public void unregisterOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener l){}
        public Editor putString(String k,String v){all.put(k,v);return this;}
        public Editor putStringSet(String k,Set<String> v){return this;}
        public Editor putInt(String k,int v){all.put(k,v);return this;}
        public Editor putLong(String k,long v){return this;}
        public Editor putFloat(String k,float v){return this;}
        public Editor putBoolean(String k,boolean v){return this;}
        public Editor remove(String k){all.remove(k);return this;}
        public Editor clear(){all.clear();return this;}
        public boolean commit(){return true;}
        public void apply(){}
    }
    private int step=0;
    private final VolumeSync.Device tablet=new VolumeSync.Device() {
        public int steps(){return 15;}
        public int step(){return step;}
        public void step(int v){step=v;}
        @Override public int cues(String person){return person.equals("a")?85:0;}
    };
    @Test public void levelsBelongToThePersonWhoSetThem() {
        Prefs prefs=new Prefs();
        VolumeSync v=new VolumeSync(tablet,prefs);
        v.person("a");
        assertEquals(0,step);                                       // muted and nothing kept: stays muted
        v.move(VolumeSync.OVERALL,60,false);
        assertEquals(9,step);
        assertFalse(prefs.contains("a.overall"));                   // the finger is still down
        v.move(VolumeSync.OVERALL,60,true);
        v.move(VolumeSync.SOUNDS,30,true);
        v.person("b");
        assertEquals(9,step);                                       // b never chose: the tablet stays as it is
        assertEquals(100,v.percent(VolumeSync.SOUNDS));
        v.move(VolumeSync.OVERALL,20,true);
        assertEquals(3,step);
        v.person("a");
        assertEquals(9,step);
        assertEquals(30,v.percent(VolumeSync.SOUNDS));
        v.move(VolumeSync.OVERALL,2,true);
        assertEquals(1,step);                                       // not silent: the finger is not at zero
        v.move(VolumeSync.OVERALL,0,true);
        assertEquals(0,step);
    }
    /** Nobody moved the slider here: as the server knows it. 0 there stays 0, and one person's 0 is not the other's. */
    @Test public void theVoiceOfTheCuesIsAsLoudAsTheServerSaysUntilItIsMovedHere() {
        Prefs prefs=new Prefs();
        VolumeSync v=new VolumeSync(tablet,prefs);
        assertEquals(0,v.percent(VolumeSync.CUES));                 // nobody yet
        v.person("a");
        assertEquals(85,v.percent(VolumeSync.CUES));
        v.person("b");
        assertEquals(0,v.percent(VolumeSync.CUES));
        v.move(VolumeSync.CUES,40,true);
        assertEquals(40,prefs.getInt("b"+VolumeSync.CUES_KEY,-1));  // where CueBook reads it
        v.person("a");
        assertEquals(85,v.percent(VolumeSync.CUES));
        v.move(VolumeSync.CUES,0,true);
        v.person("b");v.person("a");
        assertEquals(0,v.percent(VolumeSync.CUES));                 // silent on purpose, not "never chosen"
    }
    @Test public void theSliderFollowsTheRealLevel() {
        VolumeSync v=new VolumeSync(tablet,new Prefs());
        int[] told={0};
        v.listen(()->told[0]++);
        step=12;                                                    // volume keys or another app
        v.refresh();
        assertEquals(80,v.percent(VolumeSync.OVERALL));
        assertEquals(1,told[0]);
        v.refresh();
        assertEquals(1,told[0]);
    }

    // ---- Wi-Fi
    @Test public void wifiRule() {
        WifiNotice.Rule r=new WifiNotice.Rule();
        assertNull(r.look(true,true,0));
        assertNull(r.look(false,true,1000));
        assertEquals("LOST wifi on",r.news);
        assertNull(r.look(false,true,8000));
        assertNull(r.look(true,true,8500));                         // a blip: nothing was shown, so nothing is "back"
        assertNull(r.look(false,true,10000));
        WifiNotice.Notice n=r.look(false,true,18000);
        assertEquals("No Wi-Fi",n.title);
        assertEquals(WifiNotice.Button.RECONNECT,n.button);
        r.press(n.button,18000);
        n=r.look(false,true,19000);
        assertEquals("Reconnecting…",n.title);
        assertEquals(WifiNotice.Button.NONE,n.button);
        n=r.look(false,true,43000);
        assertEquals(WifiNotice.Button.RESTART,n.button);
        r.press(n.button,43000);
        assertEquals("Restarting Wi-Fi…",r.look(false,false,60000).title);
        n=r.look(true,true,61000);
        assertEquals("Back online",n.title);
        assertEquals("BACK after 51 s, pressed RESTART",r.news);
        assertNull(r.look(true,true,65000));
        r.look(false,false,70000);
        n=r.look(false,false,80000);
        assertEquals("Wi-Fi is off",n.title);
        assertEquals(WifiNotice.Button.TURN_ON,n.button);
        r.close();
        assertNull(r.look(false,false,90000));
        assertNull(r.look(true,true,95000));
        assertNull(r.look(false,true,100000));
        assertNotNull(r.look(false,true,108000));                   // hidden for one drop only
        assertEquals("1 h 5 min",WifiNotice.Rule.ago(3900000));
    }
}
