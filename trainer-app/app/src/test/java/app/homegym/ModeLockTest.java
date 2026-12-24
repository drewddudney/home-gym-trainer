package app.homegym;

import org.junit.After;
import org.junit.Test;
import static org.junit.Assert.*;

/** On a trainer nothing new comes on by itself: a spring and the curves 1 and 4 wait for their word in the file. */
public class ModeLockTest {
    @After public void shut(){ModeLock.use(0);}
    private static final LoadSpec SPRING=LoadSpec.spring(1,true),ONE=new LoadSpec(100,0,25,1,0),FOUR=new LoadSpec(100,0,25,4,0);

    private static String open(boolean simulated) {
        return ""+ModeLock.allows(SPRING,simulated)+ModeLock.allows(ONE,simulated)+ModeLock.allows(FOUR,simulated);
    }
    @Test public void allThreeAreShutUntilSomebodyOpensThem() {
        assertEquals("falsefalsefalse",open(false));
        assertFalse(ModeLock.open(ModeLock.SPRING,false) || ModeLock.curve(1,false) || ModeLock.curve(4,false));
        for(String none:new String[]{"","\n","\n\n  \n"}){ModeLock.use(ModeLock.parse(none));assertEquals("falsefalsefalse",open(false));}
        assertEquals("the simulator hurts nobody","truetruetrue",open(true));
    }
    @Test public void eachWordOpensItsOwnModeOnly() {
        String[] words={"spring","flex1","flex4"},want={"truefalsefalse","falsetruefalse","falsefalsetrue"};
        for(int i=0;i<3;i++){ModeLock.use(ModeLock.parse(words[i]+"\n"));assertEquals(want[i],open(false));}
        ModeLock.use(ModeLock.parse("flex4\n spring \r\n"));assertEquals("truefalsetrue",open(false));
    }
    @Test public void aFileWithAnythingElseOpensNothing() {
        for(String odd:new String[]{"Spring","springs","spring,flex1","spring flex1","all","spring\nall","1"})assertEquals(odd,0,ModeLock.parse(odd));
    }
    @Test public void whatWasLiftedBeforeNeedsNoWord() {
        for(LoadSpec s:new LoadSpec[]{null,LoadSpec.NEUTRAL,new LoadSpec(1000,0,0,0,4),new LoadSpec(300,75,75,0,2),new LoadSpec(300,0,75,2,1),new LoadSpec(300,0,75,3,0)})
            assertTrue(ModeLock.allows(s,false));
        assertTrue(ModeLock.curve(2,false) && ModeLock.curve(3,false));assertFalse(ModeLock.curve(0,true) || ModeLock.curve(5,true));
    }
}
