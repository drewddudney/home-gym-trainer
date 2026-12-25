package app.homegym;

import static org.junit.Assert.*;
import org.junit.Test;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public class PermitTest {
    private static final String UNIT=digits('1',64),MOTOR=digits('a',64),NONCE="0123456789abcdef0123456789abcdef";
    private static final String[] STAGES={"watch","neutral","trial","full"};
    private static String digits(char c,int n){return new String(new char[n]).replace('\0',c);}
    private static String text(String stage) {
        return "permit=1\nunit="+UNIT+"\nmotor="+MOTOR+"\nenrollment="+NONCE+"\nstage="+stage+"\nserver=8744\nmusic=8758\nothers=\n";
    }
    private static Permit parse(String s){byte[] b=s.getBytes(StandardCharsets.UTF_8);return Permit.parse(b,b.length);}
    private static void damaged(String why,String s) {
        Permit p=parse(s);
        assertEquals(why,Permit.DAMAGED,p.word);
        assertFalse(p.valid());assertEquals("watch",p.stage());
        assertEquals("","",p.unit+p.motor+p.enrollment);
        assertEquals(Permit.SERVER,p.server);assertEquals(Permit.MUSIC,p.music);assertEquals(0,p.others.length);
    }

    @Test public void everyStageIsRead() {
        for(String stage:STAGES) {
            Permit p=parse(text(stage).replace("8744","1").replace("8758","65535").replace("others=","others=com.example.one,org.example.two_2"));
            assertTrue(p.valid());assertEquals(stage,p.word);assertEquals(stage,p.stage());
            assertEquals(UNIT,p.unit);assertEquals(MOTOR,p.motor);assertEquals(NONCE,p.enrollment);
            assertEquals(1,p.server);assertEquals(65535,p.music);
            assertArrayEquals(new String[]{"com.example.one","org.example.two_2"},p.others);
        }
        assertEquals("the first one is given before there is an enrollment","watch",parse(text("watch").replace(NONCE,"")).word);
        assertEquals("the order of the lines does not matter","full",parse("stage=full\n"+text("full").replace("stage=full\n","")).word);
    }
    /** Cut off anywhere, it is nothing: also in the middle of the last line, where another training app would be missing. */
    @Test public void halfAFileNeverCounts() {
        String whole=text("full").replace("others=","others=com.example.one,com.example.two");
        assertEquals("full",parse(whole).word);
        for(int n=0;n<whole.length();n++)damaged("the first "+n+" bytes",whole.substring(0,n));
        for(String end:new String[]{"\n","x","\0","\0\0\0\0","permit=1\n"})damaged("something behind it",whole+end);
    }
    @Test public void oneOddThingAndNothingCounts() {
        String good=text("full");
        for(String line:good.split("\n")) {
            damaged("without "+line,good.replace(line+"\n",""));
            damaged("twice "+line,good+line+"\n");
            damaged("a space in "+line,good.replace(line+"\n",line+" \n"));
            damaged("a return in "+line,good.replace(line+"\n",line+"\r\n"));
            damaged("the name of "+line,good.replace(line,line.toUpperCase(java.util.Locale.US)));
        }
        String[][] wrong={{"permit=1","permit=2"},{"permit=1","permit="},{"permit=1","permit=01"},{"unit="+UNIT,"unit="},{"unit="+UNIT,"unit="+UNIT.substring(1)},{UNIT,digits('G',64)},
                {MOTOR,digits('A',64)},{"motor="+MOTOR,"motor="},{MOTOR,MOTOR+"a"},{NONCE,""},{NONCE,NONCE.substring(1)},{NONCE,NONCE+"0"},{NONCE,digits('X',32)},
                {"stage=full","stage="},{"stage=full","stage=FULL"},{"stage=full","stage=none"},{"stage=full","stage=damaged"},{"stage=full","stage=full,watch"},
                {"server=8744","server=0"},{"server=8744","server=65536"},{"server=8744","server=99999"},{"server=8744","server=08744"},{"server=8744","server=-1"},
                {"server=8744","server=8758"},{"music=8758","music="},{"music=8758","music=8758.0"},{"music=8758","music=123456789012"},
                {"others=","others=,"},{"others=","others=one"},{"others=","others=com.one,"},{"others=","others=com.one,,com.two"},{"others=","others=com.one com.two"},{"others=","others=com.1ne"},
                {"others=","others=com.\u00f6ne"},{"permit=1","# permit\npermit=1"},{"permit=1","=1"},{"permit=1","permit=1\nmore=1"},{"permit=1","permit=1\n"}};
        for(String[] w:wrong)damaged(w[1],good.replace(w[0],w[1]));
        damaged("longer than any",good.replace("others=","others="+digits('a',4096)+".b"));
        assertEquals(Permit.DAMAGED,Permit.parse(new byte[0],0).word);
    }
    /** The folder is the app's own: it could put a file of its own there, or a link. So only what root wrote counts. */
    @Test public void onlyAFileOfRootThatNobodyElseCanWrite() {
        int file=0100000;
        assertTrue(Permit.trusted(file|0640,0,300));assertTrue(Permit.trusted(file|0600,0,1));assertTrue(Permit.trusted(file|0644,0,4096));
        for(int owner:new int[]{1,1000,2000,10061})assertFalse("written by "+owner,Permit.trusted(file|0640,owner,300));
        for(int mode:new int[]{0660,0642,0666,0777,0620,0602})assertFalse(Integer.toOctalString(mode),Permit.trusted(file|mode,0,300));
        for(int kind:new int[]{0120000,0040000,0010000,0060000,0020000,0140000,0})assertFalse("no ordinary file",Permit.trusted(kind|0640,0,300));
        assertFalse(Permit.trusted(file|0640,0,0));assertFalse(Permit.trusted(file|0640,0,4097));
    }
    /** From the file to what goes to the motor, for every stage and every way it can fail: never one step more than it says. */
    @Test public void whatAStageAllows() throws Exception {
        String serial="0123456789",unit=MotorEndpoint.hex(MotorEndpoint.sha().digest(serial.getBytes("UTF-8")));
        LoadSpec five=LoadSpec.NEUTRAL,more=new LoadSpec(60,0,0,0,LoadSpec.SPOT_OFF);
        for(int i=0;i<STAGES.length;i++) {
            Permit p=parse(text(STAGES[i]).replace(UNIT,unit));
            assertEquals(MotorEndpoint.TRAINER,MotorEndpoint.pick("mt8163",23,serial,p.unit));
            String stage=Commissioning.effective(p,NONCE,false);
            assertEquals(STAGES[i],stage);
            Arming.Level level=MotorEndpoint.TRAINER.level(stage);
            assertEquals("rack",i>0,Arming.permits(level,50,MotorMessages.RACK));
            assertEquals("5 lb",i>0,Arming.permits(level,50,MotorMessages.profile(five)));
            assertEquals("weight on",i>1,Arming.permits(level,50,MotorMessages.ENGAGE));
            assertFalse("above the limit",Arming.permits(level,50,MotorMessages.profile(more)));
            assertTrue("a question",Arming.permits(level,50,MotorMessages.info(9)));
            // another trainer, no trainer, no permit
            assertEquals(MotorEndpoint.NONE,MotorEndpoint.pick("mt8163",23,serial+"0",p.unit));
            assertEquals(MotorEndpoint.NONE,MotorEndpoint.pick("mt8163",22,serial,p.unit));
            assertEquals(MotorEndpoint.NONE,MotorEndpoint.pick("mt8163",23,serial,""));
            // another installation, one without any, a file that is not one, a debug build
            for(String nonce:new String[]{"",NONCE.replace('0','1'),NONCE.substring(1),NONCE+"0"})assertEquals("watch",Commissioning.effective(p,nonce,false));
            assertEquals("watch",Commissioning.effective(p,NONCE,true));
        }
        for(Permit nothing:new Permit[]{parse(""),parse("stage=full\n")}) {
            assertEquals(MotorEndpoint.NONE,MotorEndpoint.pick("mt8163",23,serial,nothing.unit));
            assertEquals("watch",Commissioning.effective(nothing,NONCE,false));
            assertEquals("watch",Commissioning.effective(nothing,"",false));
        }
    }
    @Test public void everyClosedDoorSaysWhy() {
        Permit full=parse(text("full"));
        String[] said={Commissioning.locked(parse(""),false,false,"watch",false),Commissioning.locked(full,false,false,"watch",false),Commissioning.locked(full,true,true,"watch",false),
                Commissioning.locked(full,true,false,"watch",true),Commissioning.locked(full,true,false,"watch",false),
                Commissioning.locked(parse(text("watch")),true,false,"watch",false),Commissioning.locked(parse(text("neutral")),true,false,"neutral",false)};
        assertEquals("each says something else",said.length,Stream.of(said).filter(s->!s.isEmpty()).distinct().count());
        assertEquals("",Commissioning.locked(full,true,false,"full",false));
        assertEquals("",Commissioning.locked(parse(text("trial")),true,false,"trial",false));
        assertEquals("on this computer there is none, and nothing may go wrong for that",false,Permit.here().valid());
    }

    /** Only root writes it. Nothing in the app may make, change, move or delete it. */
    @Test public void noCodeInTheAppWritesIt() throws Exception {
        Pattern named=Pattern.compile("\"[^\"\n]*\\bpermit\\b[^\"\n]*\"|Permit\\.PATH");
        List<Path> all;
        try(Stream<Path> files=Files.walk(new File("src").toPath())){all=files.filter(f->f.toString().endsWith(".java") && !f.toString().contains("/test/")).collect(Collectors.toList());}
        assertTrue("found "+all.size(),all.size()>150);
        for(Path f:all) {
            String code=MotorCodeTest.bare(new String(Files.readAllBytes(f),StandardCharsets.UTF_8));
            String name=f.getFileName().toString();
            if(name.equals("Permit.java")) {
                for(String no:new String[]{"FileOutputStream","FileWriter","RandomAccessFile","O_WRONLY","O_RDWR","O_CREAT","Os.write","Os.rename","rename","delete","unlink","chmod","chown","mkdir","File("})
                    assertFalse(no,code.contains(no));
            } else if(!name.equals("WeightProof.java"))assertFalse(name+" names the permit",named.matcher(code).find());     // its line has a word "permit="
            assertFalse(name+" goes through the whole folder",Pattern.compile("getFilesDir\\(\\)\\.(list|delete)").matcher(code).find());
        }
    }
    /** What a build is may not say what it may do: one app for everybody. */
    @Test public void theBuildKnowsNoTrainer() throws Exception {
        String build=new String(Files.readAllBytes(new File("build.gradle").toPath()),StandardCharsets.UTF_8);
        for(String no:new String[]{"buildConfigField","trainer.json'","manifestPlaceholders","exec"})assertFalse(no,build.contains(no));
    }
}
