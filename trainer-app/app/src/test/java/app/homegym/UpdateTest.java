package app.homegym;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.*;
import static org.junit.Assert.*;

/** New versions: what the page says, which file is taken, and when the request is taken back. */
public class UpdateTest {
    // ---- the news and its words
    private static JSONObject answer(String state) throws Exception {
        return new JSONObject().put("state",state).put("checking",false).put("why","").put("checkedAt","2030-01-01T12:00:00.000Z")
                .put("version","0.18.0").put("code",38).put("size",1000).put("sha256",hash(new byte[0])).put("motorRevision",MotorCode.REVISION).put("server","1.1")
                .put("notes",new JSONArray().put("A quieter rest page"));
    }
    private static String hash(byte[] data) throws Exception {return UpdateFile.hex(MessageDigest.getInstance("SHA-256").digest(data));}
    @Test public void whatTheServerSays() throws Exception {
        UpdateNews n=UpdateNews.read(answer("ready"),35);
        assertEquals(UpdateNews.Step.READY,n.step);
        assertEquals("0.18.0 is ready",n.title());
        assertEquals("Install",n.button());
        assertEquals("0.18.0 is ready",n.line("0.17.4"));
        assertFalse(n.limitFalls());
        assertTrue(UpdateNews.read(answer("ready").put("motorRevision",MotorCode.REVISION+1),35).limitFalls());
        assertEquals(UpdateNews.Step.NONE,UpdateNews.read(answer("ready"),38).step);          // never the same or an older one
        assertEquals(UpdateNews.Step.NONE,UpdateNews.read(answer("ready"),40).step);
        assertEquals(UpdateNews.Step.LOOKING,UpdateNews.read(answer("ready").put("checking",true),35).step);
        assertEquals(UpdateNews.Step.SERVER_OLD,UpdateNews.read(answer("server-too-old").put("server","1.3"),35).step);
        assertTrue(UpdateNews.read(answer("server-too-old").put("server","1.3"),35).text("0.17.4").contains("server 1.3"));
        n=UpdateNews.read(new JSONObject("{state:off,checking:false}"),35);
        assertEquals("Updates are off",n.title());
        assertTrue(n.command().endsWith("updates on"));
        n=UpdateNews.read(new JSONObject("{state:failed,checking:false,why:'GitHub does not answer.',checkedAt:null}"),35);
        assertEquals("GitHub does not answer.",n.text(""));
        n=UpdateNews.read(new JSONObject("{state:none,checking:false,why:'',checkedAt:null}"),35);
        assertEquals("Not looked yet",n.title());
    }
    @Test public void anOddAnswerIsNoOffer() throws Exception {
        Object[][] wrong={{"state","new"},{"version","1; rm"},{"size",0},{"size",UpdateNews.MOST_BYTES+1},{"sha256","AB"},{"code","x"},{"notes",JSONObject.NULL},{"checkedAt","today"},{"server","<b>"}};
        for(Object[] w:wrong)try{UpdateNews.read(answer("ready").put((String)w[0],w[1]),35);fail(w[0]+" "+w[1]);}catch(org.json.JSONException good){}
    }
    @Test public void everyStateHasPlainWords() throws Exception {
        UpdateNews ready=UpdateNews.read(answer("ready").put("server","1.3"),35);
        Set<String> titles=new HashSet<>();
        for(UpdateNews.Step s:UpdateNews.Step.values()) {
            UpdateNews n=ready.to(s,"A reason.");
            assertTrue(s.name(),titles.add(n.title()) || s==UpdateNews.Step.SERVER_BEFORE);
            assertTrue(s.name(),n.text("0.17.4").matches("(?s)[A-Z].*[.:?].*"));
            assertFalse(s.name(),(n.title()+n.text("0.17.4")+n.line("0.17.4")).contains("null"));
            boolean waits=s==UpdateNews.Step.ASKING || s==UpdateNews.Step.LOOKING || s==UpdateNews.Step.INSTALLING;
            assertEquals(s.name(),waits || s==UpdateNews.Step.OFF || s==UpdateNews.Step.INSTALLED,n.button().isEmpty());
        }
        assertTrue(ready.to(UpdateNews.Step.NO_HELPER,"").command().equals("python3 trainer-app/tools/commission.py update --owner-approved"));
        assertEquals("This is 0.18.0 now. Before it was 0.17.4.",ready.to(UpdateNews.Step.INSTALLED,"0.17.4").text("0.18.0"));
    }
    /** The helper's words and the page's sentences belong together. */
    @Test public void everyWordOfTheHelperIsKnown() throws Exception {
        File helper=new File("tools/device/helper.sh");
        if(!helper.exists())helper=new File("../tools/device/helper.sh");
        String text=new String(Files.readAllBytes(helper.toPath()),"UTF-8");
        String other=UpdateRequest.sentence("something else");
        Set<String> words=new TreeSet<>();
        java.util.regex.Matcher m=java.util.regex.Pattern.compile("(?:tell |why=|goback )([a-z]+)").matcher(text);
        while(m.find())words.add(m.group(1));
        assertEquals(new TreeSet<>(Arrays.asList("computer","space","key","damaged","older","refused","restarted","stage","silent","stuck","working")),words);
        for(String w:words)assertEquals(w,w.equals("refused"),UpdateRequest.sentence(w).equals(other));
        assertTrue(text.contains(UpdateRequest.FILE) && text.contains(UpdateRequest.SAID) && text.contains(UpdateFile.FILE));
    }

    // ---- the file
    private final File folder=new File(System.getProperty("java.io.tmpdir"),"update-"+System.nanoTime());
    private final byte[] app=new byte[200000];
    private UpdateNews.Offer offer(int size,String sha){return new UpdateNews.Offer("0.18.0",38,size,sha,1,"1.1",Collections.<String>emptyList());}
    private String copy(InputStream in,UpdateNews.Offer o,UpdateFile.Go go) {
        folder.mkdirs();folder.deleteOnExit();
        File to=new File(folder,UpdateFile.FILE);
        String how;
        try{UpdateFile.copy(in,to,o,go);how="";}
        catch(UpdateFile.Refused r){how=r.getMessage();}
        catch(UpdateFile.Stopped s){how="stopped";}
        catch(IOException e){how="broken";}
        assertEquals(how.isEmpty(),to.exists());
        assertFalse(new File(folder,UpdateFile.FILE+".part").exists());
        to.delete();
        return how;
    }
    @Test public void onlyTheAnnouncedFileGetsItsName() throws Exception {
        new Random(1).nextBytes(app);
        List<Integer> seen=new ArrayList<>();
        assertEquals("",copy(new ByteArrayInputStream(app),offer(app.length,hash(app)),p->seen.add(p)));
        assertEquals(Integer.valueOf(100),seen.get(seen.size()-1));
        assertEquals(UpdateFile.ANOTHER,copy(new ByteArrayInputStream(app),offer(app.length,hash(new byte[1])),p->true));
        assertEquals(UpdateFile.ANOTHER,copy(new ByteArrayInputStream(app),offer(app.length-1,hash(app)),p->true));
        assertEquals(UpdateFile.ANOTHER,copy(new ByteArrayInputStream(app,0,100000),offer(app.length,hash(app)),p->true));      // cut off
        assertEquals("stopped",copy(new ByteArrayInputStream(app),offer(app.length,hash(app)),p->false));
        assertEquals("broken",copy(new InputStream() {
            int left=70000;
            @Override public int read() throws IOException {if(--left<0)throw new IOException("reset");return 1;}
        },offer(app.length,hash(app)),p->true));
    }
    @Test public void onlyThisAppAndOnlyNewer() {
        assertEquals("",UpdateFile.problem(true,38,38,35,true));
        assertEquals(UpdateFile.ANOTHER,UpdateFile.problem(false,38,38,35,true));
        assertEquals(UpdateFile.ANOTHER,UpdateFile.problem(true,39,38,35,true));
        assertEquals(UpdateFile.OLDER,UpdateFile.problem(true,35,35,35,true));
        assertEquals(UpdateFile.OLDER,UpdateFile.problem(true,34,34,35,true));
        assertEquals(UpdateFile.SIGNATURE,UpdateFile.problem(true,38,38,35,false));
    }

    // ---- the request
    private long clock=100000;
    private boolean racked=true,workout;
    private LiftState.Phase phase=LiftState.Phase.NEUTRAL;
    private final List<String> calls=new ArrayList<>();
    private final LiftControl motor=new LiftControl() {
        public void open(Listener l){}
        public void close(){}
        public void prepare(int t,LoadSpec s,RepRules r,int n){}
        public void on(int t,LiftState.Who w,LoadSpec shown){calls.add("on");}
        public void off(LiftState.Who w){calls.add("off");}
        public void neutral(){}
        public LiftState state() {
            try {
                JSONObject b=new JSONObject("{base_weight_applied_lbs:5,total_weight_applied_lbs:5,motor_tension_lbs:5,position_motor_in:0,position_cable_left_in:0,position_cable_right_in:0,speed_motor_ips:0,is_grounded:true,control_mode:1}").put("is_racked",racked);
                MotorSample m=MotorSample.parse(new JSONObject().put("timestamp-mcb",clock).put("body",b),clock);
                return new LiftState(phase,0,null,LiftState.Who.NOBODY,racked,true,true,false,"","",m,5,0,0,0);
            } catch(Exception e){throw new AssertionError(e);}
        }
        public int cap(){return 250;}
    };
    private final File file=new File(System.getProperty("java.io.tmpdir"),"install-"+System.nanoTime());
    private UpdateRequest request(){file.deleteOnExit();return new UpdateRequest(file,motor,()->workout,clock);}
    private boolean looks(UpdateRequest r,int count){for(int i=0;i<count;i++){clock+=20;if(!r.step(clock))return false;}return true;}
    @Test public void theRequestComesAfterTheProofAndTheHelperTakesIt() throws Exception {
        UpdateRequest r=request();
        assertTrue(looks(r,8));
        assertFalse(file.exists());
        assertTrue(looks(r,20));
        assertEquals("100",new String(Files.readAllBytes(file.toPath()),"US-ASCII"));     // seconds since the start
        assertTrue(file.delete());
        assertFalse(looks(r,1));
        assertEquals("",r.why);
        assertFalse(r.back());                             // it is too late for that
    }
    @Test public void weightTakesItBack() {
        UpdateRequest r=request();
        assertTrue(looks(r,30) && file.exists());
        racked=false;phase=LiftState.Phase.ON;
        assertFalse(looks(r,1));
        assertFalse(file.exists());
        assertEquals(UpdateRequest.WEIGHT,r.why);
        assertEquals(Collections.singletonList("off"),calls);
    }
    @Test public void aWorkoutTakesItBack() {
        UpdateRequest r=request();
        assertTrue(looks(r,30) && file.exists());
        workout=true;
        assertFalse(looks(r,1));
        assertFalse(file.exists());
        assertEquals(UpdateRequest.WORKOUT,r.why);
        r=request();                                       // and none is written while one is open
        assertFalse(looks(r,1));
        assertFalse(file.exists());
        assertEquals(UpdateRequest.WORKOUT,r.why);
    }
    @Test public void aWorkoutThatComesTooLateChangesNothing() {
        UpdateRequest r=request();
        assertTrue(looks(r,30) && file.delete());
        workout=true;
        assertFalse(looks(r,1));
        assertEquals("",r.why);
    }
    @Test public void withoutAHelperItIsGivenUp() {
        UpdateRequest r=request();
        assertTrue(looks(r,UpdateRequest.TAKEN_MS/20-200));
        assertTrue(file.exists());
        assertFalse(looks(r,400));
        assertFalse(file.exists());
        assertEquals(UpdateRequest.HELPER,r.why);
    }
    @Test public void withoutProofNothingIsAsked() {
        racked=false;
        UpdateRequest r=request();
        assertFalse(looks(r,400));
        assertFalse(file.exists());
        assertEquals(UpdateRequest.WEIGHT,r.why);
    }
    @Test public void cancelTakesItBack() {
        UpdateRequest r=request();
        assertTrue(r.back());
        assertTrue(looks(r,30) && file.exists());
        assertTrue(r.back());
        assertFalse(file.exists());
    }
}
