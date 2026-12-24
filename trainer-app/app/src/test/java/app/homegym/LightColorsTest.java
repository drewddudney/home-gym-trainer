package app.homegym;

import static org.junit.Assert.*;
import java.util.Arrays;
import org.junit.Test;

public class LightColorsTest {
    private static int[] cover(int... parts) {                 // colour, share of 576 dots, ...
        int[] dots=new int[576];
        int at=0;
        for(int i=0;i<parts.length;i+=2){Arrays.fill(dots,at,Math.min(576,at+parts[i+1]),0xff000000|parts[i]);at+=parts[i+1];}
        for(;at<576;at++)dots[at]=0xff000000;
        return dots;
    }
    private static float hue(int c){return LightColors.hue(c>>16&255,c>>8&255,c&255);}
    private static float apart(float a,float b){float d=Math.abs(a-b)%360;return Math.min(d,360-d);}

    @Test public void aGreyCoverHasNoColoursOfItsOwn() {
        assertNull(LightColors.pick(cover(0x808080,300,0xf0f0f0,200)));
        assertNull(LightColors.pick(cover(0x808080,500,0xff0000,10)));          // a red dot on grey is no colour
    }
    @Test public void theColoursOfTheCoverAreInTheLights() {
        int[] four=LightColors.pick(cover(0x2040c0,250,0xc03020,200));
        assertEquals(4,four.length);
        boolean blue=false,red=false;
        for(int c:four){blue|=apart(hue(c),228)<16;red|=apart(hue(c),6)<16;}
        assertTrue(blue && red);
    }
    @Test public void aCoverOfOneColourGivesItsNeighbours() {
        for(int c:LightColors.pick(cover(0x1060d0,500)))assertTrue(apart(hue(c),215)<65);
    }
    @Test public void nothingIsMud() {
        for(int[] set:new int[][]{LightColors.SETS[0],LightColors.SETS[2],LightColors.pick(cover(0xd0b000,300,0x20a040,200)),LightColors.pick(cover(0xff0000,300,0x00ffff,200))})
            for(int c:set)assertTrue(Math.max(c>>16&255,Math.max(c>>8&255,c&255))>250);
        LightColors gold=new LightColors(2);
        for(int i=0;i<64;i++) {                                                  // dim gold is brown: it goes to rose instead
            int c=gold.deep(i/64f),r=c>>16&255,g=c>>8&255,b=c&255;
            assertFalse("brown "+Integer.toHexString(c),r>b+40 && g>b+40);
        }
    }
    @Test public void thereIsNoSeamInTheColours() {
        for(int set=0;set<4;set++) {
            LightColors colors=new LightColors(set);
            for(int i=0;i<256;i++) {
                int a=colors.at(i/256f),b=colors.at((i+1)/256f),c=colors.deep(i/256f),d=colors.deep((i+1)/256f);
                for(int s=0;s<=16;s+=8) {
                    assertTrue(Math.abs((a>>s&255)-(b>>s&255))<16);
                    assertTrue(Math.abs((c>>s&255)-(d>>s&255))<30);
                }
            }
        }
    }
    @Test public void theCoverComesASecondLaterAndNothingJumps() {
        LightColors colors=new LightColors(0);
        int before=colors.at(.1f);
        colors.turnTo(LightColors.SETS[1]);
        assertEquals(before,colors.at(.1f));
        for(int i=0;i<40;i++)colors.step(.033f);
        assertEquals(new LightColors(1).at(.1f),colors.at(.1f));
    }
}
