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
    @Test public void ticksAreShortAndTheAlarmIsNot() {
        assertTrue(Sounds.tone(Cue.TICK).length<Sounds.RATE/8);
        assertTrue(Sounds.tone(Cue.WEIGHT_SET).length<Sounds.RATE/10);
        assertTrue(Sounds.tone(Cue.ALARM).length>Sounds.RATE*2);
    }
}
