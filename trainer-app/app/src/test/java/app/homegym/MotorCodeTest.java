package app.homegym;

import static org.junit.Assert.*;
import org.junit.Test;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/** Nobody changes the way weight is controlled without noticing it. */
public class MotorCodeTest {
    private static final int REVISION=3;
    private static final String HASH="6c4ac15933f0981bd010f589d47f6638977124f88577d748f5e79230e98659c7";

    /** Everything between the wish for a weight and the message to the motor, and everything that takes it off again. */
    private static final String[] DECIDES={
            // the way to the motor and who may use it
            "Permit","Commissioning","MotorEndpoint","MotorBinder","MotorMessages","OrdinaryChannel","BoardLink","Arming","HouseholdOut","ModeLock","WeightLimit",
            // one setting: what it is, when it goes out, when weight comes on and goes off
            "LoadSpec","Modes","Springs","LoadTurn","LoadReadback","MotorLink","MotorSample","ArmState","Accessories","LiftControl","LiftState",
            // the second process, and what a crash does
            "GuardClient","GuardWire","GuardPolicy","GuardService","GymApp",
            // which weight a set gets, and the end of a set
            "WeightRule","WeightTest","WeightMemory","StartWeights","LiftWeights","Records","LiftPlan","FreeLift","LiftTurn","LiftJson","LiftSession","RepCounter","RepRules",
            // weight on from the wrist
            "WatchDesk","LiftIntent"};
    /** These handle settings too, but only to show them, keep them or ask LiftSession and MotorLink for them. They cannot get past those two and the guard.
     *  SimulatedControl, BoardTurn and what belongs to them never reach a real motor. */
    private static final String[] SHOWS={"LiftFlow","LiftHud","LiftSheet","LiftRest","LiftPayload","Library","WatchLink","SetResult",
            "SleepRequest","WeightProof","ReadingRecorder"};    // these three only read: is it off?

    @Test public void otherCodeForTheWeightHasAnotherRevision() throws Exception {
        MessageDigest sha=MessageDigest.getInstance("SHA-256");
        for(String name:new TreeSet<>(Arrays.asList(DECIDES)))sha.update((name+"\n"+bare(source(name))+"\n").getBytes(StandardCharsets.UTF_8));
        String now=MotorEndpoint.hex(sha.digest());
        assertTrue("\n\nCode around the weight has changed. Does the trainer pull in another way now: other weights, another rise, another way of going off?"
                +"\nNo: write the new hash here, and everybody keeps their weight limit.\nYes: also raise REVISION and SINCE in MotorCode.java and REVISION here. Then the limit is 5 lb again until the owner has tried the app and raised it.\n"+now+"\n",HASH.equals(now));
        assertEquals("the same number here and in MotorCode.java",REVISION,MotorCode.REVISION);
    }
    @Test public void noFileIsForgotten() throws Exception {
        Set<String> known=new HashSet<>(Arrays.asList(DECIDES));
        assertEquals("one is there twice",DECIDES.length,known.size());
        for(String s:SHOWS)assertTrue(s,known.add(s));
        Pattern settings=Pattern.compile("\\b(LoadSpec|MotorMessages|Arming|GuardWire|MotorBinder|MotorEndpoint\\.CAP)\\b");
        for(File f:folder().listFiles()) {
            String name=f.getName().replace(".java","");
            if(!known.contains(name))assertFalse(name+" has to do with the weight. Decide in MotorCodeTest whether it belongs to DECIDES or to SHOWS",settings.matcher(bare(source(name))).find());
        }
    }
    @Test public void onlyCodeCounts() {
        assertEquals("inta=1;",bare("/** what */ int a = 1; // why\n"));
        assertEquals(bare("a(\"http://x\",'\"');//1"),bare("a( \"http://x\", '\"' ); /* 2 */"));
        assertNotEquals(bare("a(\"x y\")"),bare("a(\"xy\")"));
        assertNotEquals(bare("a(\"// 1\")"),bare("a(\"// 2\")"));
        assertEquals("a(\"\\\"//\");b",bare("a(\"\\\"//\"); b // c"));
    }

    private static File folder(){return new File("src/main/java/app/homegym");}
    private static String source(String name) throws Exception{return new String(Files.readAllBytes(new File(folder(),name+".java").toPath()),StandardCharsets.UTF_8);}
    /** Without comments and spaces: a better comment is no other code. Texts stay as they are. */
    static String bare(String java) {
        StringBuilder out=new StringBuilder();
        for(int i=0;i<java.length();i++) {
            char c=java.charAt(i);
            if(java.startsWith("//",i)) {
                i=java.indexOf('\n',i);
                if(i<0)break;
            } else if(java.startsWith("/*",i))i=java.indexOf("*/",i+2)+1;
            else if(c=='"' || c=='\'') {
                int from=i;
                for(i++;java.charAt(i)!=c;i++)if(java.charAt(i)=='\\')i++;
                out.append(java,from,i+1);
            } else if(c>' ')out.append(c);
        }
        return out.toString();
    }
}
