package app.homegym;

import app.homegym.LiftIntent.Kind;
import app.homegym.LiftSessionTest.Rig;
import app.homegym.LiftView.Stage;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Test;

import java.util.*;

import static app.homegym.LiftPlanTest.row;
import static org.junit.Assert.*;

/** Main-loop interleavings. The model owns the last screen frame, handle presses and the reps sent by the board. */
public class LiftPathTest {
    @After public void clear(){Records.forget();}

    private static Rig plan(int people) throws Exception {
        return new Rig(people,row("a","press",3,0),row("r",LiftPlanTest.REST,0,5),
                row("b","row",3,0),row("c","plank",0,5),row("d","bar",4,0)).start();
    }
    private static LiftIntent wish(Kind k,LiftView shown,Random dice) {
        Object data=null;
        int value=0;
        switch(k) {
            case ON:data=shown.lift.spec;break;
            case JOIN:data=FreeLiftTest.person(1);break;
            case LEAVE:value=dice.nextInt(shown.gone.length);break;
            case MODES:data=new Modes(.25,0,0,0,LoadSpec.SPOTTER);break;
            case SWAP:
                LiftPlan.Swap s=new LiftPlan.Swap();
                s.fromTurn=shown.token;s.movementId=dice.nextBoolean()?"row":"press";
                s.movement=LiftPlanTest.MOVES.get(s.movementId);data=s;break;
            case TEST:value=1+dice.nextInt(7);break;
            case STEP_WEIGHT:value=dice.nextBoolean()?1:-1;break;
            case SET_WEIGHT:value=shown.lifter==1?600:120;break;
            case ADD_REST:value=10;break;
            case JUMP:value=shown.turns.get(dice.nextInt(shown.turns.size())).id;break;
            default:
        }
        return new LiftIntent(k,LiftState.Who.SCREEN,-1,shown.token,value,data);
    }

    /** Each reachable stage, plus the gaps before a rack acknowledgement and before the next state. */
    @Test public void everyWish() throws Exception {
        Random dice=new Random(804);
        for(int n=1;n<=2;n++)for(Stage stage:Stage.values())for(int lag=0;lag<=2;lag++)for(Kind k:Kind.values()) {
            if(stage==Stage.HANDOVER && n==1 || stage==Stage.REST && n==2)continue;
            if(lag>0 && stage!=Stage.LIFTING && stage!=Stage.PAUSED && stage!=Stage.SHORT && stage!=Stage.TROUBLE)continue;
            Rig r=plan(n);
            switch(stage) {
                case LIFTING:case PAUSED:case TROUBLE:
                    if(lag>0 || stage==Stage.LIFTING)r.lift(2,false);
                    r.m.stuck=true;
                    if(lag==2 || stage==Stage.LIFTING && lag==1)r.act(Kind.OFF);
                    if(stage==Stage.PAUSED)r.act(Kind.PAUSE);
                    if(stage==Stage.TROUBLE){r.m.phase=LiftState.Phase.LOST;r.m.next=null;r.m.tell();}
                    break;
                case SHORT:r.lift(2,false);r.m.rack(SetResult.End.WEIGHT_OFF);if(lag==0)r.run(100);break;
                case HANDOVER:case REST:r.set(3);break;
                case GET_READY:case CLOCK:
                    r.act(Kind.JUMP,r.v.turns.get(r.v.turns.size()-1-n).id);
                    if(stage==Stage.CLOCK)r.act(Kind.SKIP_REST);
                    break;
                case GAP:r.act(Kind.JUMP,3);r.run(6000);r.set(3);break;
                case FINISHED:r.act(Kind.FINISH);break;
                default:
            }
            assertEquals(stage,r.v.stage);
            LiftView was=r.v;
            r.s.act(wish(k,was,dice));
            if(r.m.on)assertEquals(was.token,r.v.token);
            if(r.m.on && r.m.stuck)r.m.rack(SetResult.End.WEIGHT_OFF);
            r.run(300);
            if(k==Kind.PAUSE || stage==Stage.PAUSED && k!=Kind.RESUME)assertFalse(r.v.mayTurnOn);
            if(k==Kind.OFF || k==Kind.PAUSE)assertFalse(r.m.on);
            if(k==Kind.PAUSE && r.m.phase!=LiftState.Phase.LOST)assertEquals(LoadSpec.NEUTRAL,r.m.spec);
        }
    }

    @Test public void aHandoverCannotStrandTheRemainingLifter() throws Exception {
        for(int leave=0;leave<2;leave++) {
            Rig r=plan(2);
            r.set(3);r.run(300);assertEquals(Stage.HANDOVER,r.v.stage);
            r.act(Kind.LEAVE,leave);
            Rig n=new Rig(r.v.workout,r.v.turns);
            n.s=LiftSession.restore(r.reopened(null,null),n.m,n,n);
            n.act(Kind.RESUME);n.run(5500);
            assertEquals(1-leave,n.v.lifter);
            assertTrue(n.v.mayTurnOn);
            n.act(Kind.BACK);n.run(300);assertEquals(Stage.READY,n.v.stage);
        }
    }

    @Test public void equalAdviceDoesNotDisableTheDial() throws Exception {
        Rig r=plan(1);
        r.s.suggested(r.v.token,12);r.run(1000);
        LiftHud.Finger f=new LiftHud.Finger();
        LiftView shown=r.v;
        f.down(shown);
        r.s.suggested(shown.token,12);r.run(500);
        assertNotSame(shown.lift.spec,r.v.turn.spec);
        assertEquals(Kind.ON,f.up(r.v));
        r.s.act(wish(Kind.ON,shown,new Random(1)));
        assertTrue(r.m.on);
    }

    @Test public void randomWalks() throws Exception {
        for(int seed:new int[]{42,803,162,7777,4010}) {
            Random dice=new Random(seed);
            for(int round=0;round<240;round++) {
                int n=round%2+1;
                Rig r=round%4<2?plan(n):FreeLiftTest.rig(n,"row").start();
                Map<Integer,List<RepResult>> reps=new HashMap<>();
                LiftView shown=r.v;
                StringBuilder trace=new StringBuilder();
                boolean paused=false;
                try {
                    for(int i=0;i<100 && r.v.stage!=Stage.FINISHED;i++) {
                        LiftView was=r.v;
                        boolean on=r.m.on;
                        trace.append(" ").append(was.stage).append(was.token).append("/");
                        if(dice.nextInt(4)!=0)shown=was;
                        int event=dice.nextInt(16);
                        if(event<6) {
                            Kind k=event==0?Kind.ON:event==1?Kind.RESUME:Kind.values()[dice.nextInt(Kind.values().length)];
                            if(i<50 && (k==Kind.FINISH || k==Kind.DISCARD || k==Kind.LEAVE && n==1))k=dice.nextBoolean()?Kind.PAUSE:Kind.BACK;
                            trace.append(k);
                            if(k==Kind.ON && (!shown.mayTurnOn || shown.weightOn))continue;
                            r.m.stuck=on && dice.nextBoolean();
                            r.s.act(wish(k,shown,dice));
                            if(r.m.stuck && r.m.on && (k==Kind.OFF || k==Kind.PAUSE)) {
                                // A second wish before the board answers, sometimes followed by a second pause.
                                Kind next=dice.nextBoolean()?Kind.RESUME:Kind.NEXT;
                                r.s.act(wish(next,was,dice));
                                if(k==Kind.PAUSE)r.act(Kind.PAUSE);
                                r.m.rack(SetResult.End.WEIGHT_OFF);
                            }
                            r.m.stuck=false;
                            if(k==Kind.PAUSE)paused=true;
                            if(k==Kind.RESUME && r.v.stage!=Stage.PAUSED)paused=false;
                            if(k==Kind.OFF || k==Kind.PAUSE)assertFalse(r.m.on);
                            if(!on && r.m.on) {
                                assertEquals(Kind.ON,k);assertTrue(was.mayTurnOn);
                                assertEquals(shown.token,r.m.token);assertEquals(shown.lifter,was.lifter);
                                assertSame(shown.lift.spec,r.m.spec);
                                assertEquals(shown.weight,r.m.spec.dial()*(shown.turn.rules.bar?2:1));
                            }
                        } else {
                            trace.append(event);
                            if(event==6 && r.saved!=null && !r.s.kept() && r.saved.optInt("at")==was.token) {
                                JSONObject cut=checkpoint(r,reps);
                                Rig fresh=new Rig(r.v.workout,r.v.turns);
                                fresh.now=r.now;fresh.saved=r.saved;
                                fresh.s=LiftSession.restore(cut,fresh.m,fresh,fresh);
                                r=fresh;shown=r.v;paused=true;
                                assertEquals(Stage.PAUSED,r.v.stage);
                            } else if(event==7)r.s.suggested(was.token,was.lifter==1?60:12);
                            else if(event==8)r.s.unknown(was.token);
                            else if(event==9)r.m.trouble(LiftState.Phase.FAULT,"Fault");
                            else if(event==10 && shown.mayTurnOn && was.mayTurnOn && !was.weightOn && shown.token==was.token
                                    && shown.lift.spec==was.lift.spec)r.m.weightOn();
                            else if(event==11 && on)r.m.rack(SetResult.End.WEIGHT_OFF);
                            else if(event<=13 && on) {
                                r.now+=1000;r.m.rep();
                                reps.computeIfAbsent(was.token,t->new ArrayList<>()).add(r.m.done.get(r.m.done.size()-1));
                            } else {r.now+=dice.nextInt(8000);r.m.step();r.s.tick();}
                            if(!on && r.m.on)assertEquals(10,event);
                        }
                        if(r.v.stage==Stage.HANDOVER && r.v.clockRuns)assertEquals(LoadSpec.NEUTRAL,r.m.spec);
                        if(paused && r.m.phase!=LiftState.Phase.FAULT)assertEquals(LoadSpec.NEUTRAL,r.m.want);
                        if(paused)assertFalse(r.m.on || r.v.mayTurnOn);
                        if(r.m.on || r.v.mayTurnOn) {
                            assertEquals(r.v.token,r.m.token);assertEquals(r.v.turn.spec,r.m.spec);
                            assertFalse(r.v.gone[r.v.lifter]);
                        }
                        for(LiftTurn t:r.v.turns) {
                            List<RepResult> expected=reps.getOrDefault(t.id,Collections.emptyList());
                            assertEquals(expected.size(),t==r.v.turn?r.v.graph.size():t.reps());
                            if(t==r.v.turn)for(int j=0;j<expected.size();j++) {
                                RepResult actual=r.v.graph.get(j);
                                assertEquals(j+1,actual.number);
                                assertEquals(expected.get(j).endWallMs,actual.endWallMs);
                            }
                        }
                    }
                } catch(Exception | AssertionError bad){throw new AssertionError(seed+"/"+round+trace.toString(),bad);}
            }
        }
    }
    /** Refill parts by turn and rep number, with the remaining reps in partial, like LiftStore.read. */
    private static JSONObject checkpoint(Rig r,Map<Integer,List<RepResult>> reps) throws Exception {
        JSONObject cut=new JSONObject(r.saved.toString()).put("workout",LiftJson.workout(r.v.workout));
        JSONArray turns=cut.getJSONArray("turns");
        for(int i=0;i<turns.length();i++) {
            JSONObject t=turns.getJSONObject(i);
            int id=t.getInt("id");
            Iterator<RepResult> it=reps.getOrDefault(id,Collections.emptyList()).iterator();
            JSONArray parts=t.getJSONArray("parts");
            for(int j=0;j<parts.length();j++) {
                JSONObject p=parts.getJSONObject(j);
                JSONArray a=new JSONArray();
                for(int k=p.getInt("count");k>0;k--)a.put(LiftJson.rep(it.next()));
                p.put("reps",a);
            }
            if(it.hasNext()) {
                JSONArray a=new JSONArray();
                while(it.hasNext())a.put(LiftJson.rep(it.next()));
                cut.put("partial",new JSONObject().put("turn",id).put("reps",a));
            }
        }
        return cut;
    }
}
