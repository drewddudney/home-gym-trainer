package app.homegym;

import static org.junit.Assert.*;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import java.io.File;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.util.concurrent.atomic.AtomicBoolean;

public class GuardWireTest {
    @Rule public TemporaryFolder folder=new TemporaryFolder();

    @Test public void eachSideReadsTheOther() throws Exception {
        File f=new File(folder.getRoot(),"wire");
        GuardWire app=new GuardWire(f,GuardWire.MAIN),guard=new GuardWire(f,GuardWire.GUARD);
        assertNull("never written",guard.read());
        app.put(GuardWire.EPOCH,7,GuardWire.ALLOW,1);
        app.put(GuardWire.UI_MS,99);
        assertEquals(7,guard.read()[GuardWire.EPOCH]);
        assertEquals(1,guard.read()[GuardWire.ALLOW]);
        assertEquals(99,guard.read()[GuardWire.UI_MS]);
        assertNull(app.read());
        guard.put(GuardWire.ARMED,7);
        assertEquals(7,app.read()[GuardWire.ARMED]);
        assertEquals("survives the process",7,new GuardWire(f,GuardWire.GUARD).read()[GuardWire.EPOCH]);
        assertEquals(256,f.length());
    }
    @Test public void damageIsNotRead() throws Exception {
        File f=new File(folder.getRoot(),"wire");
        GuardWire app=new GuardWire(f,GuardWire.MAIN),guard=new GuardWire(f,GuardWire.GUARD);
        app.put(GuardWire.BASE,300);
        try(RandomAccessFile r=new RandomAccessFile(f,"rw")){r.seek(GuardWire.BASE*8);r.write(1);}
        assertNull(guard.read());
        app.put(GuardWire.BASE,300);
        assertEquals(300,guard.read()[GuardWire.BASE]);
    }
    @Test public void neverHalfAMessage() throws Exception {
        File f=new File(folder.getRoot(),"wire");
        GuardWire app=new GuardWire(f,GuardWire.MAIN),guard=new GuardWire(f,GuardWire.GUARD);
        AtomicBoolean stop=new AtomicBoolean();
        Thread writer=new Thread(()->{for(long i=1;!stop.get();i++)app.put(1,i,2,i,3,i,4,i,5,i,6,i,7,i,8,i,9,i);});
        writer.start();
        int got=0;long before=0;
        for(int n=0;n<200000;n++) {
            long[] v=guard.read();
            if(v==null)continue;
            got++;
            for(int i=2;i<=9;i++)assertEquals(v[1],v[i]);
            assertTrue(v[1]>=before);before=v[1];
        }
        stop.set(true);writer.join();
        assertTrue("read "+got,got>1000);
    }
    /** Weight is switched on in a build only on purpose. */
    @Test public void ordinaryBuildOnlyWatches() throws Exception {
        String build=new String(Files.readAllBytes(new File("build.gradle").toPath()),"UTF-8");
        assertTrue(build.contains("def local = [stage: 'watch', unit: '', motor: '', enrollment: ''"));
        assertTrue(build.contains("debug { buildConfigField 'String', 'MOTOR_LEVEL', '\"watch\"' }"));
        assertEquals("watch",BuildConfig.MOTOR_LEVEL);
        for(String other:new String[]{"watch","","FULL","full ","test"})assertEquals(Arming.Level.WATCH,MotorEndpoint.TRAINER.level(other));
        for(String level:new String[]{"watch","neutral","trial","full"})assertEquals(Arming.Level.WATCH,MotorEndpoint.NONE.level(level));
        assertEquals("without the settings of a trainer no device is one",MotorEndpoint.NONE,MotorEndpoint.pick("mt8163",23,"0123456789"));
    }
}
