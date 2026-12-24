package app.homegym;

import org.json.JSONObject;
import org.junit.Test;
import java.util.ArrayList;
import java.util.List;
import static org.junit.Assert.*;

/** Where the marks of the workout's line lie, and what they say. */
public class PlanBarTest {
    private final List<LiftTurn> turns=new ArrayList<>();
    private LiftTurn add(int block,int round,String set,int lifter,LiftTurn.Kind kind,LiftTurn.Status status) {
        LiftTurn t=new LiftTurn();
        t.id=turns.size()+1;t.block=block;t.round=round;t.setId=set;t.lifter=lifter;t.kind=kind;t.status=status;
        turns.add(t);
        return t;
    }
    /** So many movements, so many times, the first ones done; a rest after every set when asked. */
    private void block(int block,int moves,int rounds,int done,boolean rests) {
        for(int r=1;r<=rounds;r++)for(int m=1;m<=moves;m++) {
            LiftTurn.Status s=done-->0?LiftTurn.Status.DONE:LiftTurn.Status.OPEN;
            add(block,r,block+"/"+r+"/"+m,0,LiftTurn.Kind.REPS,s).rounds=rounds;
            if(rests)add(block,r,block+"/"+r+"/r"+m,LiftTurn.EVERYONE,LiftTurn.Kind.REST,s);
        }
    }
    private PlanBar bar(int now) {
        LiftView v=new LiftView();
        int blocks=0;
        for(LiftTurn t:turns)blocks=Math.max(blocks,t.block);
        for(LiftTurn t:turns){t.blocks=blocks;t.rounds=Math.max(t.rounds,t.round);}
        v.turns=turns;v.turn=turns.get(now);v.token=v.turn.id;v.gone=new boolean[2];
        for(int i=now+1;i<turns.size() && v.next==null;i++)if(turns.get(i).kind!=LiftTurn.Kind.REST)v.next=turns.get(i);
        v.workout=new Workout("s",new String[]{"a"},new String[]{"a"},new String[]{"Ann"},new String[]{"x"},new JSONObject(),"daily",0,true);
        PlanBar b=PlanBar.of(v,40,908);
        float x=40;
        for(PlanBar.Piece p:b.pieces){assertTrue("in order, never over each other",p.l>=x-.01f && p.r>p.l);x=p.r;}
        if(!b.pieces.isEmpty())assertEquals("over the whole width",948,x,.5);
        return b;
    }
    /** "xxN...": x done, N now, . to come, - left out; a space between rounds, | between blocks. */
    private static String picture(PlanBar b) {
        StringBuilder s=new StringBuilder();
        PlanBar.Piece last=null;
        for(PlanBar.Piece p:b.pieces) {
            float gap=last==null?0:p.l-last.r;
            if(gap>20)s.append('|');else if(gap>6)s.append(' ');
            s.append("xN.-".charAt(p.tone.ordinal()));
            last=p;
        }
        return s.toString();
    }

    @Test public void threeMovementsThreeTimesAreThreeGroupsOfThree() {
        block(1,3,3,4,false);
        PlanBar b=bar(4);
        assertEquals("xxx xN. ...",picture(b));
        assertEquals("Round 2 of 3",b.caption);
        assertEquals(9,b.turns);assertEquals(5,b.open);
    }
    @Test public void restsHaveNoMarkAndTheSetAfterThemIsNext() {
        block(1,2,2,1,true);turns.get(1).status=LiftTurn.Status.OPEN;
        PlanBar b=bar(1);
        assertEquals("xN ..",picture(b));assertEquals(4,b.turns);assertEquals("Round 1 of 2",b.caption);
    }
    @Test public void theBlockOfNowIsWiderAndEveryBlockShowsItsSets() {
        block(1,1,2,2,true);block(2,3,3,1,true);block(3,2,3,0,true);
        PlanBar b=bar(6);
        assertEquals("x x|xN. ... ...|.. .. ..",picture(b));
        assertEquals("Block 2 of 3 · Round 1 of 3",b.caption);
        PlanBar.Piece done=b.pieces.get(0),now=b.pieces.get(3);
        assertTrue(now.here && !done.here);assertEquals(2.2,(now.r-now.l)/(done.r-done.l),.01);
        assertTrue("seen from two metres",now.r-now.l>20 && done.r-done.l>12);
    }
    @Test public void aMovementByItselfHasNoWordForItsRounds() {
        block(1,1,4,1,true);block(2,1,3,0,true);
        assertEquals("Block 1 of 2",bar(2).caption);assertEquals("x N . .|. . .",picture(bar(2)));
    }
    @Test public void sidesAndPeopleShareTheMarkOfTheirSet() {
        for(int r=1;r<=2;r++)for(int who=0;who<2;who++)for(int side=0;side<2;side++)
            add(1,r,"s"+r,who,LiftTurn.Kind.REPS,r==1 && who==0?LiftTurn.Status.DONE:LiftTurn.Status.OPEN);
        PlanBar b=bar(2);
        assertEquals("xxN. ....",picture(b));
        assertEquals(0,b.pieces.get(1).lifter);assertEquals(1,b.pieces.get(2).lifter);
        assertEquals("one mark",b.pieces.get(0).r,b.pieces.get(1).l,.01);
    }
    @Test public void whoHasLeftHasNoMarksAndASkippedSetIsNotDone() {
        block(1,1,3,1,false);turns.get(1).status=LiftTurn.Status.SKIPPED;
        assertEquals("x - N",picture(bar(2)));
        add(1,3,"1/3/1",1,LiftTurn.Kind.REPS,LiftTurn.Status.SKIPPED);
        LiftView v=new LiftView();
        v.turns=turns;v.turn=turns.get(2);v.gone=new boolean[]{false,true};
        assertEquals("x - N",picture(PlanBar.of(v,40,908)));
    }
    @Test public void aLongWorkoutClosesTheOtherBlocks() {
        block(1,2,4,8,true);block(2,2,3,0,true);block(3,2,2,0,true);     // the usual Daily Lift, 36 rows
        assertEquals("xx xx xx xx|N. .. ..|.. ..",picture(bar(16)));
        turns.clear();
        for(int i=1;i<=6;i++)block(i,4,4,i==1?16:0,true);
        assertEquals("rounds only","xxxx|N... .... .... ....|....|....|....|....",picture(bar(32)));
        turns.clear();
        for(int i=1;i<=12;i++)block(i,4,5,i==1?20:i==2?3:0,true);
        assertEquals("one piece each","x|xxxN .... .... .... ....|.|.|.|.|.|.|.|.|.|.",picture(bar(46)).replaceAll("\\|\\.(?=$|\\|)","|."));
        turns.clear();
        block(1,12,12,30,false);
        for(PlanBar.Piece p:bar(30).pieces)assertTrue(p.r-p.l>=1);
    }
    @Test public void theLastSetIsStillVisibleInADenseCustomWorkout() {
        for(int i=1;i<CustomDraft.BLOCKS;i++)block(i,1,1,1,false);
        block(CustomDraft.BLOCKS,CustomDraft.TOGETHER,CustomDraft.ROUNDS,0,false);
        PlanBar b=bar(turns.size()-1);
        assertEquals(PlanBar.Tone.NOW,b.pieces.get(b.pieces.size()-1).tone);
    }
    @Test public void aLongPlanAlsoFits() {
        for(int i=1;i<=64;i++)block(i,1,1,0,false);
        bar(63);
        turns.clear();
        block(1,1,512,0,false);
        bar(511);
    }
    @Test public void nothingToShow() {
        LiftView v=new LiftView();
        assertTrue(PlanBar.of(v,40,908).pieces.isEmpty());
        v.turns=turns;assertTrue(PlanBar.of(v,40,908).pieces.isEmpty());
    }
}
