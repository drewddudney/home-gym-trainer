package app.homegym;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The line of the whole workout at the bottom of the screen: its blocks, in them the rounds, in them one mark for every set. So three movements
 *  done three times are three groups of three. The block of now is opened wide, the others are narrower, and in a long workout they lose
 *  their marks first, then their rounds. Only where things lie; LiftHud paints it. */
final class PlanBar {
    enum Tone {DONE,NOW,OPEN,SKIPPED}
    /** One turn, or in a closed block what is done and what is not. */
    static final class Piece {
        final float l,r;
        final int lifter;
        final Tone tone;
        final boolean here;                            // in the block of now
        Piece(float l,float r,int lifter,Tone tone,boolean here){this.l=l;this.r=r;this.lifter=lifter;this.tone=tone;this.here=here;}
    }
    /** Between marks, rounds and blocks; the first two also for the block of now. */
    private static final float MARK=3,ROUND=9,BLOCK=24,MARK_HERE=5,ROUND_HERE=18,WIDER=2.2f,LEAST=7;

    final List<Piece> pieces=new ArrayList<>();
    /** "Block 2 of 4 · Round 1 of 3". */
    String caption="";
    int turns,open;                                    // without rests

    /** Sets of one round. A set is one mark, whatever is in it: two sides, two people. */
    private static final class Round {final Map<String,List<LiftTurn>> marks=new LinkedHashMap<>();}
    private static final class Block {
        final Map<Integer,Round> rounds=new LinkedHashMap<>();
        boolean here;
        int marks(){int n=0;for(Round r:rounds.values())n+=r.marks.size();return n;}
        List<LiftTurn> all() {
            List<LiftTurn> all=new ArrayList<>();
            for(Round r:rounds.values())for(List<LiftTurn> m:r.marks.values())all.addAll(m);
            return all;
        }
    }

    static PlanBar of(LiftView v,float left,float width) {
        PlanBar b=new PlanBar();
        if(v.turns==null)return b;
        LiftTurn now=v.turn!=null && v.turn.kind==LiftTurn.Kind.REST?v.next:v.turn;      // in a rest: what it is a rest for
        Map<Integer,Block> blocks=new LinkedHashMap<>();
        for(LiftTurn t:v.turns) {
            if(!planned(v,t))continue;
            b.turns++;
            if(t.status==LiftTurn.Status.OPEN)b.open++;
            Block k=blocks.get(t.block);
            if(k==null)blocks.put(t.block,k=new Block());
            Round r=k.rounds.get(t.round);
            if(r==null)k.rounds.put(t.round,r=new Round());
            List<LiftTurn> mark=r.marks.get(t.setId);
            if(mark==null)r.marks.put(t.setId,mark=new ArrayList<>());
            mark.add(t);
            k.here|=t==now;
        }
        if(blocks.isEmpty())return b;
        b.lay(new ArrayList<>(blocks.values()),now,left,width);
        if(now!=null) {
            Block k=blocks.get(now.block);
            String block=blocks.size()>1?"Block "+now.block+" of "+Math.max(now.blocks,now.block):"";
            // a movement by itself: its sets are the rounds, and those are on the right already
            String round=k!=null && k.rounds.size()>1 && k.marks()>k.rounds.size()?"Round "+now.round+" of "+Math.max(now.rounds,now.round):"";
            b.caption=block+(block.isEmpty() || round.isEmpty()?"":" · ")+round;
        }
        return b;
    }
    /** Without rests and without what somebody who has left will not do any more. */
    private static boolean planned(LiftView v,LiftTurn t) {
        return t.kind!=LiftTurn.Kind.REST && (t.status!=LiftTurn.Status.SKIPPED || v.gone==null || t.lifter<0 || t.lifter>=v.gone.length || !v.gone[t.lifter]);
    }

    /** closed: 0 = every set has its mark, 1 = the other blocks show their rounds only, 2 = they are one piece. */
    private void lay(List<Block> all,LiftTurn now,float left,float width) {
        for(int closed=0;closed<3;closed++) {
            float gaps=BLOCK*(all.size()-1),parts=0;
            for(Block k:all) {
                int marks=k.marks(),rounds=k.rounds.size();
                if(k.here){gaps+=MARK_HERE*(marks-rounds)+ROUND_HERE*(rounds-1);parts+=WIDER*marks;}
                else if(closed==0){gaps+=MARK*(marks-rounds)+ROUND*(rounds-1);parts+=marks;}
                else if(closed==1){gaps+=MARK*(rounds-1);parts+=rounds;}
                else parts+=2;
            }
            float one=(width-gaps)/parts,tight=1,between=BLOCK;
            if(one<LEAST) {
                if(closed<2)continue;
                tight=.4f;                             // a block of its own length: less room between its marks
                float outer=BLOCK*(all.size()-1);
                gaps=outer+(gaps-outer)*tight;
                // Even the gaps alone can fill the line. Leave room for the marks, including the last set.
                if(gaps+parts>width) {
                    float scale=Math.min(1,width*.5f/gaps);
                    tight*=scale;between*=scale;gaps*=scale;
                }
                one=(width-gaps)/parts;
            }
            float x=left;
            for(Block k:all) {
                float mark=k.here?MARK_HERE*tight:MARK,round=k.here?ROUND_HERE*tight:closed==1?MARK:ROUND,w=k.here?WIDER*one:one;
                if(!k.here && closed==2)x=sum(k.all(),x,2*one);
                else {
                    boolean first=true;
                    for(Round r:k.rounds.values()) {
                        if(!first)x+=round;
                        first=false;
                        if(!k.here && closed==1) {
                            List<LiftTurn> in=new ArrayList<>();
                            for(List<LiftTurn> m:r.marks.values())in.addAll(m);
                            x=sum(in,x,w);
                            continue;
                        }
                        boolean next=false;
                        for(List<LiftTurn> m:r.marks.values()) {
                            if(next)x+=mark;
                            next=true;
                            float part=w/m.size();
                            for(int i=0;i<m.size();i++) {
                                LiftTurn t=m.get(i);
                                pieces.add(new Piece(x+i*part,x+(i+1)*part,t.lifter,t==now?Tone.NOW:tone(t),k.here));
                            }
                            x+=w;
                        }
                    }
                }
                x+=between;
            }
            return;
        }
    }
    private static Tone tone(LiftTurn t){return t.status==LiftTurn.Status.DONE?Tone.DONE:t.status==LiftTurn.Status.SKIPPED?Tone.SKIPPED:Tone.OPEN;}
    /** Many turns as one piece, filled as far as they are done. */
    private float sum(List<LiftTurn> all,float x,float w) {
        int done=0,open=0;
        for(LiftTurn t:all){if(t.status==LiftTurn.Status.DONE)done++;if(t.status==LiftTurn.Status.OPEN)open++;}
        float to=x+w*done/all.size();
        int who=all.get(0).lifter;
        if(done>0)pieces.add(new Piece(x,to,who,Tone.DONE,false));
        if(done<all.size())pieces.add(new Piece(to,x+w,who,open>0?Tone.OPEN:Tone.SKIPPED,false));
        return x+w;
    }
}
