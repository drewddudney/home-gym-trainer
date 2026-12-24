package app.homegym;

import app.homegym.Model.Move;
import app.homegym.Model.Plan;
import org.junit.Test;
import static org.junit.Assert.*;

public class PracticeMovesTest {
    private final Move press=new Move("Press",1,10,0,"press","",0,15,100,false,true);
    private final Move hold=new Move("Hold",1,0,0,"hold","",30,0);
    private final Move end=new Move("Press",1,10,0,"press","",0,0,100,false,true);
    private final Plan original=new Plan("Partner","plan","",130,"","custom","original",press,hold,end);

    @Test public void swapAndRestoreRetainTheExactPauseAndRecipe() {
        Plan practice=PracticeMoves.swap(original,original,0,2,2,hold);
        assertEquals("",practice.recipeDigest);
        assertEquals(15,practice.moves[0].restSeconds);
        assertEquals(0,practice.moves[2].restSeconds);
        assertSame(hold,practice.moves[1]);
        assertSame(press,original.moves[0]);
        assertSame(end,original.moves[2]);
        assertTrue(practice.moves[0].unweighted);
        assertEquals(30,practice.moves[0].seconds);
        assertSame(original,PracticeMoves.swap(original,practice,0,2,2,press));
        assertThrows(IllegalArgumentException.class,()->PracticeMoves.swap(original,original,0,1,2,hold));
    }
    @Test public void restoringOnlyOneOfTwoChangesNeverEnablesRecording() {
        Plan first=PracticeMoves.swap(original,original,0,2,2,hold);
        Plan second=PracticeMoves.swap(original,first,1,1,1,press);
        Plan partial=PracticeMoves.swap(original,second,0,2,2,press);
        assertTrue(partial.recipeDigest.isEmpty());
        assertSame(original,PracticeMoves.swap(original,partial,1,1,1,hold));
    }
}
