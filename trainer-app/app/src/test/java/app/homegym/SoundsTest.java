package app.homegym;

import org.junit.Test;
import java.util.Arrays;
import static org.junit.Assert.*;

public class SoundsTest {
    @Test public void everyCueHasItsOwnCleanTone() {
        Cue[] all=Cue.values();
        short[][] tones=new short[all.length][];
        for(int i=0;i<all.length;i++) {
            short[] t=tones[i]=Sounds.tone(all[i]);
            int peak=0;
            for(short v:t)peak=Math.max(peak,Math.abs(v));
            assertTrue(all[i]+" is too quiet: "+peak,peak>5000);
            assertTrue(all[i]+" clips: "+peak,peak<32767);
            assertTrue(all[i]+" starts with a click",Math.abs(t[0])<50);
            assertTrue(all[i]+" ends with a click",Math.abs(t[t.length-1])<200);
            for(int k=0;k<i;k++)assertFalse(all[i]+" sounds like "+all[k],Arrays.equals(t,tones[k]));
        }
    }
    /** The files are what is heard; the tones above only stand in for a missing one. */
    @Test public void everyFileCanBePlayed() throws Exception {
        java.io.File[] files=new java.io.File("src/main/assets/cues").listFiles();
        if(files==null)return;
        java.util.Set<String> names=new java.util.HashSet<>();
        for(Cue c:Cue.values())names.add(Sounds.name(c));
        for(java.io.File f:files) {
            assertTrue("no cue is called "+f.getName(),names.contains(f.getName()));
            short[] t=Sounds.pcm(java.nio.file.Files.readAllBytes(f.toPath()));
            assertNotNull(f.getName(),t);
            int peak=0;
            for(short v:t)peak=Math.max(peak,Math.abs(v));
            assertTrue(f.getName()+" "+peak,peak>18000 && peak<32767);
            double most=0;                                    // the loudest 50 ms: over music a quiet sound is no sound
            for(int from=0;from+2205<=t.length;from+=441) {
                double sum=0;
                for(int i=from;i<from+2205;i++)sum+=(double)t[i]*t[i];
                most=Math.max(most,Math.sqrt(sum/2205)/32768);
            }
            assertTrue(f.getName()+" is quiet: "+most,most>.25);
            assertTrue(f.getName()+" clicks",Math.abs(t[0])<400 && Math.abs(t[t.length-1])<200);
            assertTrue(f.getName()+" is long",t.length<Sounds.RATE*1.8);
        }
    }
    @Test public void aStrangeFileIsNotPlayed() {
        java.nio.ByteBuffer b=java.nio.ByteBuffer.allocate(48).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        b.put("RIFF".getBytes()).putInt(40).put("WAVEfmt ".getBytes()).putInt(16).putShort((short)1).putShort((short)1).putInt(Sounds.RATE).putInt(Sounds.RATE*2).putShort((short)2).putShort((short)16);
        b.put("data".getBytes()).putInt(4).putShort((short)7).putShort((short)-9);
        assertArrayEquals(new short[]{7,-9},Sounds.pcm(b.array()));
        b.putInt(24,22050);assertNull("another speed would sound lower",Sounds.pcm(b.array()));
        b.putInt(24,Sounds.RATE).putInt(40,400);assertNull("cut off",Sounds.pcm(b.array()));
        assertNull(Sounds.pcm(new byte[10]));
    }
    @Test public void ticksAreShortAndTheAlarmIsNot() {
        assertTrue(Sounds.tone(Cue.TICK).length<Sounds.RATE/8);
        assertTrue(Sounds.tone(Cue.WEIGHT_SET).length<Sounds.RATE/10);
        assertTrue(Sounds.tone(Cue.ALARM).length>Sounds.RATE*2);
    }
    @Test public void theAlarmIsNeverSilent() {
        assertEquals("media off, alarm off",5,Sounds.loud(0,7,0,15));
        assertEquals("a loud trainer has a loud alarm",7,Sounds.loud(0,7,15,15));
        assertEquals(6,Sounds.loud(3,7,12,15));
        assertEquals("never turned down",7,Sounds.loud(7,7,0,15));
        assertEquals(3,Sounds.loud(0,5,0,0));
    }
}
