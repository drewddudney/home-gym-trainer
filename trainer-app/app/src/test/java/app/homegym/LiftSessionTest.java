package app.homegym;

import static org.junit.Assert.*;

import org.json.JSONException;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import app.homegym.LiftView.Stage;

/** Every line of the stage table in PLAN 3.3, with a clock moved by hand. */
public class LiftSessionTest {
    @Before @After public void clean(){Records.forget();}
    static final String REST=LiftPlanTest.REST;
    /** A trainer that answers one step (100 ms) after it was asked. */
    static final class Motor implements LiftControl {
        final List<String> log=new ArrayList<>();
        Listener to;
        LiftState last;
        String blocked="";
        LiftState.Phase phase=LiftState.Phase.CLOSED,next=LiftState.Phase.NEUTRAL;
        LoadSpec spec=LoadSpec.NEUTRAL,want=spec;
        int token,wantToken,reps,cap=1000;
        boolean racked=true,on,guard=true,stuck;           // stuck: no answer to a rack any more
        String problem="",note="";boolean keeps;                // keeps: the note stays until the next one
        List<RepResult> done=new ArrayList<>();
        long since;
        final Rig r;
        Motor(Rig r) throws Exception {this.r=r;}
        @Override public void open(Listener l){to=l;if(phase==LiftState.Phase.CLOSED){log.add("open");phase=LiftState.Phase.CONNECTING;}}
        @Override public void close(){log.add("close");}
        @Override public void prepare(int t,LoadSpec s,RepRules rules,int already) {
            if(stuck && phase==LiftState.Phase.LOST)return;
            assertFalse("a setting may only follow weight off",on);
            if(phase==LiftState.Phase.FAULT){log.add("dropped "+t);return;}          // as MotorLink: only a tap ends it
            log.add("load "+t+" "+s.base+(already>0?" after "+already:""));
            wantToken=t;want=s;next=LiftState.Phase.READY;reps=already;
        }
        @Override public void tapped(){if(phase==LiftState.Phase.FAULT && !dead){log.add("tapped");phase=next=LiftState.Phase.NEUTRAL;problem="";wantToken=token=0;want=LoadSpec.NEUTRAL;}}
        boolean dead;                                      // the reason still stands: a tap does not help
        @Override public void neutral(){log.add("5 lb");if(phase==LiftState.Phase.FAULT)return;wantToken=0;want=LoadSpec.NEUTRAL;next=LiftState.Phase.NEUTRAL;if(on && !stuck)rack(SetResult.End.WEIGHT_OFF);}
        @Override public void on(int t,LiftState.Who who,LoadSpec shown){assertSame(spec,shown);log.add("on "+t+" "+who);assertEquals(token,t);weightOn();}
        @Override public void off(LiftState.Who who){log.add("off "+who);if(on && !stuck)rack(SetResult.End.WEIGHT_OFF);}
        @Override public LiftState state(){return last;}
        @Override public int cap(){return cap;}
        void weightOn() {assertEquals(LiftState.Phase.READY,phase);racked=false;on=true;phase=LiftState.Phase.ON;since=r.now;done=new ArrayList<>();tell();}
        void rep() {
            RepResult x=new RepResult();x.number=++reps;x.volume=spec.base/10.0;x.base=spec.base/10.0;x.beginMs=r.now-1000;x.endMs=r.now;x.high=x.range=20;x.distance=40;
            x.averageWeight=x.base;x.beginWallMs=r.wall()-1000;x.endWallMs=r.wall();done.add(x);to.rep(token,x);
        }
        /** The board racks at once; the state follows one step later, the stretch comes first. */
        void rack(SetResult.End why) {
            SetResult s=new SetResult();s.end=why;s.spec=spec;s.reps=done;s.activeMs=r.now-since;s.beginWallMs=r.wall()-s.activeMs;s.endWallMs=r.wall();
            for(RepResult x:done)s.volume+=x.volume;
            s.oneRepMax=done.size();racked=true;on=false;
            to.stretch(token,s);
        }
        void step() {
            if(phase==LiftState.Phase.LOST || phase==LiftState.Phase.FAULT && next==null)return;
            if(!on && next!=null){phase=next;token=wantToken;spec=want;problem="";}
            tell();
        }
        void trouble(LiftState.Phase p,String why) {boolean was=on;if(was)rack(SetResult.End.LOST);phase=p;next=null;token=0;problem=why;tell();}
        void tell() {to.lift(last=new LiftState(phase,token,spec,LiftState.Who.NOBODY,racked,racked,guard,phase==LiftState.Phase.READY && cap>0,blocked,problem,null,spec.base/10.0,reps,0,0,note));if(!keeps)note="";}
    }
    static final class Rig implements LiftHost,LiftJournal {
        long now=100000;
        final Motor m=new Motor(this);
        final List<String> log=new ArrayList<>(),cues=new ArrayList<>();
        final List<LiftTurn> asked=new ArrayList<>();
        LiftView v;JSONObject saved;
        Workout w;LiftSession s;
        Rig(int people,JSONObject... rows) throws Exception {this(LiftPlanTest.who(people,LiftPlanTest.detail(rows)),LiftPlanTest.plan(people,rows));}
        Rig(Workout w,List<LiftTurn> turns) throws Exception {this.w=w;s=new LiftSession(w,turns,m,this,this);}
        Rig start() throws Exception {s.start();run(500);m.log.clear();cues.clear();log.clear();return this;}
        void run(long ms) throws Exception {for(long end=now+ms;now<end;){now+=100;m.step();s.tick();}}
        void act(LiftIntent.Kind k) throws Exception {act(k,0);}
        void act(LiftIntent.Kind k,int value) throws Exception {s.act(LiftIntent.screen(k,value));}
        /** Handle press, n reps two seconds each, and, if asked, weight off. */
        void lift(int n,boolean off) throws Exception {m.weightOn();for(int i=0;i<n;i++){run(2000);m.rep();}if(off)off();}
        void off() throws Exception {m.rack(SetResult.End.WEIGHT_OFF);run(100);}
        void set(int n) throws Exception {lift(n,true);}
        String at() throws Exception {return v.stage+" "+v.turn.setId+(v.turn.lifter<0?"":":"+v.turn.lifter)+(v.turn.side<0?"":":"+v.turn.side);}
        String rows() throws Exception {StringBuilder b=new StringBuilder();for(LiftTurn t:v.turns)b.append(b.length()>0?" ":"").append(t.setId).append(t.status==LiftTurn.Status.DONE?"+":t.status==LiftTurn.Status.SKIPPED?"-":"?").append(t.reps());return b.toString();}
        long left() throws Exception {return v.clockEndsMs-now;}
        String cues() throws Exception {String c=cues.toString();cues.clear();return c;}
        String log() throws Exception {String c=log.toString();log.clear();return c;}
        String motor() throws Exception {String c=m.log.toString();m.log.clear();return c;}

        @Override public long now(){return now;}
        @Override public long wall(){return 1700000000000L+now;}
        @Override public void changed(LiftView view){v=view;}
        @Override public void cue(Cue cue,LiftTurn turn){assertNotNull(turn);cues.add(cue.name());}
        @Override public JSONObject movement(String id){return LiftPlanTest.MOVES.get(id);}
        @Override public void refreshWeights(Workout w,List<LiftTurn> plan,List<LiftTurn> open) {
            asked.clear();asked.addAll(open);
            for(LiftTurn t:open)assertTrue("the new plan and people",plan.contains(t) && t.lifter<w.uids.length);
        }

        /** The home server cannot be asked, or it answers and knows no weight. */
        void away(){for(LiftTurn t:new ArrayList<>(asked))s.offline(t.id);}
        void silent(){for(LiftTurn t:new ArrayList<>(asked))s.unknown(t.id);}

        @Override public void begin(Workout workout,List<LiftTurn> turns){log.add("begin");}
        @Override public void checkpoint(JSONObject session){try{saved=new JSONObject(session.toString());}catch(JSONException e){throw new AssertionError(e);}}
        @Override public void rep(LiftTurn turn,RepResult rep){log.add("rep "+turn.id+"/"+rep.number);}
        @Override public void set(LiftTurn t,List<String> prs){assertEquals(LiftTurn.Status.DONE,t.status);assertTrue(t.endedWallMs>=t.beganWallMs && t.beganWallMs>0);log.add("set "+t.id+" "+t.reps());}
        final List<String> kept=new ArrayList<>();
        RepResult replacementRep;
        @Override public void replace(LiftTurn old,LiftTurn now,RepResult firstRep){
            if(old.rows.length>1)kept.add("replace "+old.rows[1]);
            log.add("replace "+old.id+" "+(now==null?"-":""+now.id));
            replacementRep=firstRep;
            if(firstRep!=null)rep(now,firstRep);
        }
        @Override public void add(LiftTurn turn){log.add("add "+turn.id);}
        @Override public void joined(Workout now,List<LiftTurn> turns){w=now;log.add("joined "+now.uids.length);}
        JSONObject joinState;
        @Override public void joined(Workout now,List<LiftTurn> turns,JSONObject state){
            LiftJournal.super.joined(now,turns,state);joinState=saved;
        }
        @Override public void heart(int lifter,long wallMs,int bpm){log.add("heart "+lifter+" "+bpm);}
        @Override public void energy(int lifter,double kcal){}
        @Override public void finish(int lifter,long endWallMs,String reason){log.add("finish "+lifter+" "+reason);ended=endWallMs;}
        long ended;
        /** What LiftStore.unfinished() gives back. */
        JSONObject reopened(LiftTurn cut,List<RepResult> reps) throws Exception {
            JSONObject o=new JSONObject(saved.toString()).put("workout",LiftJson.workout(w));
            for(int i=0;i<v.turns.size();i++)for(int k=0;k<v.turns.get(i).parts.size();k++) {
                org.json.JSONArray a=new org.json.JSONArray();
                for(RepResult x:v.turns.get(i).parts.get(k).reps)a.put(LiftJson.rep(x));
                o.getJSONArray("turns").getJSONObject(i).getJSONArray("parts").getJSONObject(k).put("reps",a);
            }
            if(cut!=null) {
                org.json.JSONArray a=new org.json.JSONArray();
                for(RepResult x:reps)a.put(LiftJson.rep(x));
                o.put("partial",new JSONObject().put("turn",cut.id).put("reps",a));
            }
            return o;
        }
    }
    private static JSONObject row(String id,String move,int reps,int seconds,Object... more) throws Exception {return LiftPlanTest.row(id,move,reps,seconds,more);}
    private static Rig two() throws Exception {return new Rig(1,row("a","press",5,0),row("b","press",5,0),row("c","bar",5,0)).start();}

    // ---- READY and LIFTING
    @Test public void releaseOfSkipRestAfterExpiryCannotFinishTheWorkout() throws Exception {
        Rig r=new Rig(1,row("a","press",5,0),row("r",REST,0,30),row("b","press",5,0)).start();
        r.set(5);r.run(29800);
        LiftView shown=r.v;
        LiftMenu.Words menu=LiftMenu.Words.of(shown);
        int aimed=shown.token;
        assertEquals("Skip Rest",menu.next);
        assertTrue(menu.targets(aimed,r.v));
        r.run(100);
        assertEquals("READY b:0",r.at());
        // The expiry has reached the session but the next screen frame is still pending.
        assertFalse(menu.targets(aimed,r.v));
        assertFalse(LiftMenu.Words.of(r.v).targets(aimed,r.v));
        assertTrue(LiftMenu.Words.of(r.v).finishes);
    }

    @Test public void startLoadsTheFirstTurnAndWaits() throws Exception {
        Rig r=new Rig(1,row("a","press",5,0),row("b","bar",5,0));
        r.s.start();
        assertEquals("[begin]",r.log());assertEquals("[open, load 1 50]",r.motor());assertEquals(2,r.asked.size());
        assertEquals("READY a:0",r.at());assertFalse("not proven yet",r.v.mayTurnOn);
        r.run(60000);
        assertEquals("READY a:0",r.at());assertTrue(r.v.mayTurnOn);assertTrue(r.v.mayChangeWeight);assertEquals("",r.v.blocked);
        assertEquals("never by itself, and asked once","[]",r.motor());assertEquals("[]",r.cues());assertEquals(60,r.v.sessionMs/1000);
    }
    /** Weight on and off with the handles left on the trainer: the motor link has no stretch to tell. */
    @Test public void weightOnAndOffWithoutPulling() throws Exception {
        Rig r=two();
        r.act(LiftIntent.Kind.ON);r.run(1500);assertEquals("LIFTING a:0",r.at());
        r.m.on=false;r.m.racked=true;r.m.phase=LiftState.Phase.READY;r.m.tell();
        assertEquals("READY a:0",r.at());assertFalse(r.v.weightOn);assertTrue("the dial works again",r.v.mayTurnOn);
        r.act(LiftIntent.Kind.ON);r.run(500);r.act(LiftIntent.Kind.NEXT);         // waits for weight off, which brings no stretch either
        assertEquals("READY b:0",r.at());
        assertEquals("a-0 b?0 c?0",r.rows());
        r.act(LiftIntent.Kind.ON);r.run(500);
        r.m.phase=LiftState.Phase.LOST;r.m.next=null;r.m.tell();r.run(300);
        assertEquals("weight may still be on","TROUBLE b:0",r.at());
        r.m.on=false;r.m.racked=true;r.m.phase=LiftState.Phase.NEUTRAL;r.m.next=LiftState.Phase.NEUTRAL;r.m.token=0;r.run(300);
        r.act(LiftIntent.Kind.RESUME);r.run(500);
        assertEquals("a tap goes on","READY b:0",r.at());assertTrue(r.v.mayTurnOn);
    }
    @Test public void aKillLosesLittleOfAClock() throws Exception {
        Rig r=new Rig(1,row("a","press",5,0),row("r",REST,0,30),row("b","press",5,0)).start();
        r.set(5);assertEquals("REST r",r.at());
        r.run(12000);
        long left=r.saved.getLong("left");
        assertTrue(""+left,left>=17900 && left<=23000);
    }
    @Test public void aSetFromDialToNextTurn() throws Exception {
        Rig r=two();
        r.act(LiftIntent.Kind.ON);
        assertEquals("[on 1 SCREEN]",r.motor());assertEquals("LIFTING a:0",r.at());assertTrue(r.v.weightOn);assertFalse(r.v.mayChangeWeight);
        for(int i=1;i<=5;i++){r.run(2000);r.m.rep();assertEquals(i,r.v.reps);assertEquals(i,r.v.graph.size());}
        assertEquals("[WEIGHT_ON, TWO_LEFT, ONE_LEFT, GOAL]",r.cues());assertEquals(25,r.v.volume[0]);assertEquals(5,r.v.lastRep.number);
        r.run(1000);
        assertEquals("the lifter decides when it is over","LIFTING a:0",r.at());
        r.off();
        assertEquals("GAP b:0",r.at());assertEquals("[SET_END]",r.cues());assertEquals("a+5 b?0 c?0",r.rows());assertTrue(r.log().endsWith("rep 1/5, set 1 5]"));
        assertEquals("loaded at once, not after the gap","[load 2 50]",r.motor());assertEquals(4900,r.left());
        r.run(4900);
        assertEquals("READY b:0",r.at());assertEquals("[]",r.motor());
    }
    @Test public void gapEndsAtOnceWhenWeightComesOn() throws Exception {
        Rig r=two();r.set(5);r.run(1000);
        assertEquals("GAP b:0",r.at());assertTrue(r.v.mayTurnOn);
        r.m.weightOn();assertEquals("LIFTING b:0",r.at());
        r.run(9000);assertEquals("LIFTING b:0",r.at());
    }
    @Test public void moreThanTheGoalIsFine() throws Exception {
        Rig r=two();r.set(8);
        assertEquals("a+8 b?0 c?0",r.rows());assertEquals("[WEIGHT_ON, TWO_LEFT, ONE_LEFT, GOAL, SET_END]",r.cues());
    }
    @Test public void nothingCountedIsReadyAgain() throws Exception {
        Rig r=two();r.lift(0,false);r.run(5000);r.off();
        assertEquals("READY a:0",r.at());assertEquals("a?0 b?0 c?0",r.rows());assertEquals("[]",r.log());
        r.run(30000);assertEquals("READY a:0",r.at());assertTrue(r.v.mayTurnOn);
    }
    @Test public void handlesParkedWithWeightStillOnDoNotStartTheSetAgain() throws Exception {
        Rig r=two();r.lift(3,false);
        r.m.rack(SetResult.End.DOCKED);
        r.m.phase=LiftState.Phase.ON;r.m.on=true;r.m.tell();            // the app's rack is still on its way
        assertEquals("SHORT a:0",r.at());assertTrue(r.v.weightOn);assertFalse(r.v.mayTurnOn);
        r.m.on=false;r.run(200);assertEquals("SHORT a:0",r.at());assertFalse(r.v.weightOn);
        r.m.weightOn();assertEquals("LIFTING a:0",r.at());
    }

    /** The trainer takes about a second from 5 lb to the weight. */
    private static void climbs(Rig r,double total) throws Exception {
        org.json.JSONObject body=MotorFixtures.body(r.m.spec,false,10).put("total_weight_applied_lbs",total);
        MotorSample now=MotorSample.parse(new org.json.JSONObject().put("msgtype",4132).put("timestamp-mcb",r.now).put("body",body),r.now);
        r.m.to.lift(new LiftState(LiftState.Phase.ON,r.m.token,r.m.spec,LiftState.Who.SCREEN,false,false,true,false,"","",now,total,r.m.reps,0,0,""));
    }
    @Test public void oneSoundWhenAllTheWeightIsThere() throws Exception {
        Rig r=two();r.act(LiftIntent.Kind.SET_WEIGHT,400);r.run(500);r.cues();
        r.m.weightOn();
        assertEquals("[WEIGHT_ON]",r.cues());
        double full=r.m.spec.base/10.0;
        climbs(r,5);climbs(r,full/2);climbs(r,full-1);assertEquals("[]",r.cues());
        climbs(r,full);assertEquals("[WEIGHT_FULL]",r.cues());
        climbs(r,full);climbs(r,5);climbs(r,full);assertEquals("once","[]",r.cues());
        r.m.rep();r.m.rack(SetResult.End.WEIGHT_OFF);r.run(300);r.cues();
        r.m.weightOn();climbs(r,full);assertEquals("again when it comes back on","[WEIGHT_ON, WEIGHT_FULL]",r.cues());
    }

    // ---- SHORT
    @Test public void shortSetWaitsTenSecondsThenIsSaved() throws Exception {
        Rig r=two();r.set(3);
        assertEquals("SHORT a:0",r.at());assertEquals("[WEIGHT_ON, TWO_LEFT, WEIGHT_OFF]",r.cues());assertFalse(r.log().contains("set"));
        r.run(9800);assertEquals("SHORT a:0",r.at());
        r.run(200);assertEquals("GAP b:0",r.at());assertEquals("[set 1 3]",r.log());assertEquals("[SET_END]",r.cues());
    }
    @Test public void repsAddUpWhenWeightComesBackOn() throws Exception {
        Rig r=two();r.set(3);r.run(5000);r.log();
        r.m.weightOn();assertEquals("LIFTING a:0",r.at());assertEquals(3,r.v.reps);
        r.run(20000);assertEquals("the countdown is gone","LIFTING a:0",r.at());
        r.m.rep();r.m.rep();assertEquals(5,r.v.reps);assertEquals(5,r.v.graph.size());
        r.off();
        assertEquals("GAP b:0",r.at());assertEquals("[rep 1/4, rep 1/5, set 1 5]",r.log());assertEquals(2,r.v.turns.get(0).parts.size());
        assertEquals("best of all parts",3,r.v.turns.get(0).parts.get(1).oneRepMax,0);
    }
    @Test public void aBreatherLastsAsLongAsItTakes() throws Exception {
        Rig r=two();r.set(3);r.run(4000);r.log();r.cues();
        r.act(LiftIntent.Kind.STAY,0);
        r.run(300000);
        assertEquals("SHORT a:0",r.at());assertEquals("[]",r.log());assertEquals("[]",r.cues());assertTrue(r.v.mayTurnOn);
        r.m.weightOn();r.m.rep();r.m.rep();r.off();
        assertEquals("one set of five","[rep 1/4, rep 1/5, set 1 5]",r.log());assertEquals("GAP b:0",r.at());
        r=two();r.set(3);r.act(LiftIntent.Kind.STAY,0);r.run(60000);r.log();
        r.act(LiftIntent.Kind.END_SET,0);
        assertEquals("[set 1 3]",r.log());
    }
    @Test public void weightMayChangeBetweenTheParts() throws Exception {
        Rig r=two();r.set(3);r.motor();
        r.act(LiftIntent.Kind.STEP_WEIGHT,2);
        assertEquals("[load 1 70 after 3]",r.motor());assertEquals("SHORT a:0",r.at());
    }

    // ---- open ended
    @Test public void dropSetHasNoGoalAndAnyRepsWillDo() throws Exception {
        Rig r=new Rig(1,row("a","press",10,0,"dropSet",true),row("b","press",5,0)).start();
        assertEquals(0,r.v.goal);assertTrue(r.v.turn.openEnded);
        r.set(4);
        assertEquals("GAP b:0",r.at());assertEquals("[WEIGHT_ON, SET_END]",r.cues());
    }

    // ---- timed
    @Test public void timedSetCountsDownThenOverAndTheLifterEndsIt() throws Exception {
        Rig r=new Rig(1,row("a","press",0,20),row("b","press",5,0)).start();
        assertFalse(r.v.clockRuns);
        r.m.weightOn();assertEquals(20000,r.left());assertTrue(r.v.clockRuns);
        r.run(19900);assertEquals("[WEIGHT_ON, TICK, TICK, TICK]",r.cues());
        r.run(5100);assertEquals("[GOAL]",r.cues());assertEquals("LIFTING a:0",r.at());assertEquals(-5000,r.left());
        r.off();assertEquals("GAP b:0",r.at());assertEquals("[set 1 0]",r.log());
    }
    @Test public void timedSetInTwoParts() throws Exception {
        Rig r=new Rig(1,row("a","press",0,20),row("b","press",5,0)).start();
        r.lift(0,false);r.run(500);r.off();assertEquals("a slip","READY a:0",r.at());
        r.lift(0,false);r.run(12000);r.off();assertEquals("SHORT a:0",r.at());
        r.run(3000);r.m.weightOn();assertEquals(8000,r.left());
        r.run(8000);r.off();assertEquals("GAP b:0",r.at());
    }
    @Test public void repsAndTimeOnOneSet() throws Exception {
        Rig r=new Rig(1,row("a","press",8,30),row("b","press",8,30),row("c","press",8,30)).start();
        r.lift(8,true);assertEquals("reps reached","GAP b:0",r.at());
        r.run(5000);assertEquals(8,r.v.goal);r.lift(3,false);r.run(25000);r.off();assertEquals("time reached","GAP c:0",r.at());
        r.run(5000);r.lift(3,true);assertEquals("neither","SHORT c:0",r.at());
    }

    // ---- floor and rest
    @Test public void floorSetRunsByItself() throws Exception {
        Rig r=new Rig(1,row("a","side",0,30),row("b","press",5,0));
        r.s.start();
        assertEquals("GET_READY a:0",r.at());assertEquals("ten seconds before a 30 second set",10000,r.left());
        r.run(9900);assertEquals("[TICK, TICK, TICK]",r.cues());
        r.run(100);assertEquals("CLOCK a:0",r.at());assertEquals("[SET_START]",r.cues());assertEquals(30000,r.left());
        r.run(30000);assertEquals("GET_READY a:1",r.at());assertEquals("[TICK, TICK, TICK, SET_END]",r.cues());
        assertEquals(30000,r.v.turns.get(0).parts.get(0).activeMs,100);assertSame(LoadSpec.NEUTRAL,r.v.turns.get(0).parts.get(0).spec);
        r.run(40000);assertEquals("GAP b:0",r.at());assertFalse("only 5 lb until then",String.join(" ",r.m.log.subList(0,r.m.log.size()-1)).contains("load"));
        r=new Rig(1,row("a","plank",0,50));r.s.start();assertEquals(5000,r.left());
        r.run(65000);assertEquals(Stage.FINISHED,r.v.stage);
    }
    @Test public void restCountsDownAndNeverTurnsWeightOn() throws Exception {
        Rig r=new Rig(1,row("a","press",5,0),row("r",REST,0,45),row("b","press",5,0)).start();
        r.set(5);
        assertEquals("REST r",r.at());assertEquals("[5 lb]",r.motor());assertEquals("b",r.v.next.setId);assertEquals(44900,r.left());r.cues();
        r.act(LiftIntent.Kind.ADD_REST,10);assertEquals(54900,r.left());r.act(LiftIntent.Kind.ADD_REST,-20);assertEquals(34900,r.left());
        r.run(34800);assertEquals("[TICK, TICK, TICK]",r.cues());assertEquals("REST r",r.at());
        r.run(100);assertEquals("READY b:0",r.at());assertEquals("[GO]",r.cues());assertEquals("[load 3 50]",r.motor());
        assertEquals("the rest is a row too, with its real time",35000,r.v.turns.get(1).parts.get(0).activeMs);
        r.run(60000);assertEquals("READY b:0",r.at());assertEquals("[]",r.motor());
    }
    @Test public void restCanBeSkippedAndItsDialSetsTheNextTurn() throws Exception {
        Rig r=new Rig(1,row("a","press",5,0),row("r",REST,0,45),row("b","bar",5,0)).start();
        r.set(5);r.run(2000);r.motor();
        assertTrue(r.v.mayChangeWeight);r.act(LiftIntent.Kind.STEP_WEIGHT,3);
        assertEquals("three pounds on a bar are 1.5 per arm",130,r.v.weight);assertEquals("nothing is loaded in a rest","[]",r.motor());
        r.act(LiftIntent.Kind.SKIP_REST);
        assertEquals("READY b:0",r.at());assertEquals("[load 3 65]",r.motor());
        r=new Rig(1,row("a","press",5,0),row("r",REST,0,45),row("b","bar",5,0)).start();r.set(5);
        r.act(LiftIntent.Kind.NEXT);assertEquals("nothing rested, no row","a+5 r-0 b?0",r.rows());
    }

    // ---- two sides, two people
    @Test public void bothSidesWithTheSameWeight() throws Exception {
        Rig r=new Rig(1,row("a","row",5,0),row("b","press",5,0)).start();
        r.act(LiftIntent.Kind.STEP_WEIGHT,30);r.run(200);r.set(5);
        assertEquals("GAP a:0:1",r.at());assertTrue(r.motor().endsWith("load 2 350]"));
        r.run(5000);r.set(5);assertEquals("GAP b:0",r.at());
    }
    @Test public void handOverWaitsForProofThenFiveSeconds() throws Exception {
        Rig r=new Rig(2,row("a","press",5,0),row("p","plank",0,30),row("b","press",5,0)).start();
        r.lift(5,false);
        r.m.phase=LiftState.Phase.ON;
        r.m.rack(SetResult.End.WEIGHT_OFF);
        assertEquals("HANDOVER a:1",r.at());assertFalse(r.v.clockRuns);assertEquals("[5 lb]",r.motor());
        assertTrue(r.v.weightOn);assertEquals("its number stays until it is off",5,r.v.dial,0);
        r.m.racked=false;r.m.phase=LiftState.Phase.SETTING;r.m.next=null;r.run(1000);
        assertEquals("HANDOVER a:1",r.at());assertEquals(LiftSession.SWITCH,r.v.notice);assertEquals("the other one's weight must wait","[]",r.motor());
        r.act(LiftIntent.Kind.STEP_WEIGHT,5);r.act(LiftIntent.Kind.SKIP_REST);assertEquals("a step does not hurry it","[]",r.motor());assertEquals(100,r.v.weight);
        r.m.racked=true;r.m.next=LiftState.Phase.NEUTRAL;r.cues();r.run(100);
        assertEquals("[TURN]",r.cues());assertEquals(5000,r.left());
        r.run(4900);assertEquals("a press now must not bring the other one's weight","HANDOVER a:1 []",r.at()+" "+r.motor());assertFalse(r.v.mayTurnOn);
        r.run(100);assertEquals("READY a:1",r.at());assertEquals("[load 2 100]",r.motor());r.run(100);
        r.set(5);assertEquals("together","GET_READY p",r.at());assertEquals(50,r.v.volume[1]);
        r.run(40000);assertEquals("HANDOVER b:0",r.at());
    }
    @Test public void skippingOneSideDoesNotFinishTheHandover() throws Exception {
        Rig r=new Rig(2,row("a","row",5,0)).start();
        r.s.suggested(4,50);
        r.set(5);r.run(5000);r.set(5);
        assertEquals("HANDOVER a:1:0",r.at());
        r.run(500);
        assertEquals("Skip Set",LiftMenu.Words.of(r.v).next);
        r.act(LiftIntent.Kind.NEXT);
        r.run(200);
        assertEquals("5 lb until handover ends",50,r.m.spec.base);
        assertEquals("HANDOVER a:1:1",r.at());
        assertFalse(r.v.mayTurnOn);
        assertEquals(LiftState.Phase.NEUTRAL,r.m.phase);
        r.run(5000);
        assertTrue(r.v.mayTurnOn);
        assertEquals(500,r.m.spec.base);
    }

    @Test public void oneLeavesTheOtherGoesOn() throws Exception {
        Rig r=new Rig(2,row("a","press",5,0),row("p","plank",0,30),row("b","press",5,0)).start();
        r.set(5);r.run(6000);r.lift(2,false);r.log();
        r.s.act(new LiftIntent(LiftIntent.Kind.LEAVE,LiftState.Who.SCREEN,1,0,0,null));
        assertEquals("weight off, reps saved, then gone","[set 2 2, finish 1 null]",r.log());assertEquals("GET_READY p",r.at());
        assertNull(r.v.turn.rows[1]);assertNotNull(r.v.turn.rows[0]);
        r.run(40000);r.run(6000);assertEquals("READY b:0",r.at());
        r.set(5);assertEquals(Stage.FINISHED,r.v.stage);assertTrue(r.log().endsWith("finish 0 null]"));
    }
    private static void leaves(Rig r,int who) throws Exception {r.s.act(new LiftIntent(LiftIntent.Kind.LEAVE,LiftState.Who.SCREEN,who,0,0,null));r.run(200);}
    private static String owners(Rig r) throws Exception {StringBuilder b=new StringBuilder();for(LiftTurn t:r.v.turns)if(t.status==LiftTurn.Status.OPEN)b.append(b.length()>0?" ":"").append(t.setId).append(t.lifter<0?":*":":"+t.lifter);return b.toString();}
    /** The end question asks kept(): with "nothing was lifted" it would offer only to discard this set. */
    @Test public void theOnlySetOpenedAgainStillCounts() throws Exception {
        Rig r=new Rig(1,row("a","press",5,0),row("b","press",5,0)).start();
        assertFalse(r.s.kept());r.set(5);r.run(6000);assertFalse("it is in the turns",r.s.kept());
        r.act(LiftIntent.Kind.BACK);r.act(LiftIntent.Kind.BACK);r.run(200);
        assertEquals("READY a:0",r.at());assertEquals(0,r.v.turns.get(0).reps());assertTrue(r.s.kept());r.log();
        r.act(LiftIntent.Kind.FINISH);r.run(200);
        assertEquals(Stage.FINISHED,r.v.stage);assertEquals("the first try is saved",5,r.v.turns.get(0).reps());assertEquals("[finish 0 null]",r.log().toString());assertFalse(r.s.kept());
    }
    @Test public void backGoesPastTheOneWhoLeft() throws Exception {
        Rig r=new Rig(2,row("a","press",5,0),row("b","press",5,0),row("c","press",5,0)).start();
        r.set(5);r.run(6000);r.set(5);r.run(6000);assertEquals("READY b:0",r.at());
        leaves(r,1);r.log();
        r.act(LiftIntent.Kind.BACK);r.act(LiftIntent.Kind.BACK);r.run(200);
        assertEquals("not to a:1","a:0",r.v.turn.setId+":"+r.v.turn.lifter);
        r.run(6000);r.set(4);r.run(12000);
        assertFalse(r.log().contains("finish"));assertEquals("the own set once more, his stays","a:0 b:0",r.v.turns.get(0).setId+":0 "+r.v.turn.setId+":"+r.v.turn.lifter);
        assertEquals(4,r.v.turns.get(0).reps());assertEquals(5,r.v.turns.get(1).reps());
    }
    @Test public void noWayLeadsToTheOneWhoLeft() throws Exception {
        Rig r=new Rig(2,row("a","press",5,0),row("b","press",5,0),row("p","plank",0,30),row("c","press",5,0),row("d","row",5,0)).start();
        leaves(r,1);assertEquals("a:0 b:0 p:* c:0 d:0 d:0",owners(r));
        for(LiftTurn t:r.v.turns)if(t.lifter==1){r.act(LiftIntent.Kind.JUMP,t.id);r.run(100);assertEquals("jump to "+t.setId,0,Math.max(r.v.lifter,0));}
        LiftSheet.Row row=LiftSheet.Row.of(r.v).get(0);assertTrue(row.open==null || row.open.lifter!=1);
        r.act(LiftIntent.Kind.JUMP,r.v.turns.get(0).id);r.run(100);
        r.s.act(swap(0,"bar"));r.run(100);
        assertEquals("exchanged for the one who is here","a:0 b:0 p:* c:0 d:0 d:0",owners(r));
        assertEquals("bar",r.v.turn.movementId);
        r.s.act(swap(r.v.turns.get(r.v.turns.size()-1).id,"plank"));r.run(100);
        for(LiftTurn t:r.v.turns)if(t.lifter<0)assertNull("no row for him in "+t.setId,t.rows[1]);
        r.s.act(swap(r.v.turns.get(r.v.turns.size()-1).id,"row"));r.run(100);
        for(LiftTurn t:r.v.turns)assertTrue(t.setId+" of "+t.lifter,t.lifter!=1 || t.status!=LiftTurn.Status.OPEN);
    }
    /** Floor work done by both, then once more by the one who stays: the other one's row is not touched. */
    @Test public void whatWasDoneTogetherStaysHis() throws Exception {
        Rig r=new Rig(2,row("p","plank",0,30),row("a","press",5,0)).start();
        r.run(45000);String his=r.v.turns.get(0).rows[1];assertNotNull(his);assertEquals("p",r.v.turns.get(0).setId);assertEquals(LiftTurn.Status.DONE,r.v.turns.get(0).status);
        leaves(r,1);r.kept.clear();
        r.act(LiftIntent.Kind.BACK);r.act(LiftIntent.Kind.BACK);r.run(50000);
        assertEquals("p",r.v.turns.get(0).setId);assertEquals(LiftTurn.Status.DONE,r.v.turns.get(0).status);
        assertNull(r.v.turns.get(0).rows[1]);
        assertEquals("[replace null]",r.kept.toString());
    }

    /** A page that was opened for another turn, or knows other rules, changes nothing. */
    @Test public void modesOfAnotherMovement() throws Exception {
        Rig r=new Rig(1,row("a","press",5,0),row("b","plain",5,0),row("c","four",5,0)).start();
        int a=r.v.token;
        r.set(5);r.run(6000);assertEquals("READY b:0",r.at());r.motor();
        for(Modes m:new Modes[]{new Modes(.25,0,0,0,LoadSpec.SPOT_OFF),new Modes(0,.25,0,0,LoadSpec.SPOT_OFF),new Modes(0,0,.25,2,LoadSpec.SPOT_OFF),
                new Modes(0,0,0,0,LoadSpec.SPOTTER),new Modes(0,0,0,0,LoadSpec.BURNOUT),new Modes(0,0,0,0,LoadSpec.DROP)}) {
            r.s.act(new LiftIntent(LiftIntent.Kind.MODES,LiftState.Who.SCREEN,-1,0,0,m));
            assertTrue("not for this movement",LiftSession.same(new Modes(0,0,0,0,LoadSpec.SPOT_OFF),r.v.turn.modes));assertFalse(r.v.notice.isEmpty());
        }
        assertEquals("[]",r.motor());
        r.act(LiftIntent.Kind.JUMP,r.v.turns.get(2).id);r.run(300);
        r.s.act(new LiftIntent(LiftIntent.Kind.MODES,LiftState.Who.SCREEN,-1,a,0,new Modes(0,0,.25,2,LoadSpec.SPOTTER)));
        assertEquals("a page of another turn",0,r.v.turn.modes.flex,0);
        r.s.act(new LiftIntent(LiftIntent.Kind.MODES,LiftState.Who.SCREEN,-1,r.v.token,0,new Modes(0,0,.25,2,LoadSpec.SPOT_OFF)));
        assertEquals("always the curve of this movement",4,r.v.turn.modes.curve);assertEquals(.25,r.v.turn.modes.flex,0);
    }
    @Test public void modesDuringARestAreForTheNextSet() throws Exception {
        Rig r=new Rig(1,row("a","press",5,0),row("r",REST,0,60),row("b","press",5,0)).start();
        r.set(5);r.run(6000);assertEquals("REST r",r.at());
        r.s.act(new LiftIntent(LiftIntent.Kind.MODES,LiftState.Who.SCREEN,-1,r.v.turns.get(2).id,0,new Modes(.25,0,0,0,LoadSpec.SPOT_OFF)));
        assertEquals(.25,r.v.turns.get(2).modes.ecc,0);
    }
    /** 18.5 of 20 s, then exactly what the clock still wants. */
    @Test public void aTimedSetEndsAtTheGoal() throws Exception {
        for(String move:new String[]{"press","hold"}) {
            Rig r=new Rig(1,row("a",move,0,20),row("b","press",5,0)).start();
            r.m.weightOn();r.run(18500);r.off();assertEquals("SHORT a:0",r.at());
            r.run(3000);r.m.weightOn();r.run(1500);r.off();
            assertEquals("done",LiftTurn.Status.DONE,r.v.turns.get(0).status);assertEquals("b",r.v.turn.setId);
            assertEquals(20000,r.v.turns.get(0).parts.get(0).activeMs+r.v.turns.get(0).parts.get(1).activeMs,300);
        }
        Rig both=new Rig(1,row("a","press",10,20),row("b","press",5,0)).start();
        both.lift(6,false);both.run(6500);both.off();assertEquals("SHORT a:0",both.at());
        both.run(3000);both.m.weightOn();both.run(1500);both.off();assertEquals("reps or time","b",both.v.turn.setId);assertEquals(6,both.v.turns.get(0).reps());
        Rig slip=new Rig(1,row("a","press",0,20)).start();
        slip.m.weightOn();slip.run(1000);slip.off();assertEquals("a slip is no set","READY a:0",slip.at());assertTrue(slip.v.turn.parts.isEmpty());
    }
    /** Weight on, nothing pulled, paused, and the link never comes back: no stretch() will ever come. */
    @Test public void pausedWithoutALinkForGood() throws Exception {
        for(LiftIntent.Kind k:new LiftIntent.Kind[]{LiftIntent.Kind.RESUME,LiftIntent.Kind.NEXT,LiftIntent.Kind.FINISH,LiftIntent.Kind.BACK,LiftIntent.Kind.JUMP}) {
            Rig r=new Rig(1,row("a","press",5,0),row("b","press",5,0)).start();
            r.m.weightOn();r.run(200);r.m.stuck=true;
            r.act(LiftIntent.Kind.PAUSE);r.run(300);r.m.phase=LiftState.Phase.LOST;r.m.problem="Reading lost";r.m.tell();r.run(300);
            r.act(k,k==LiftIntent.Kind.JUMP?r.v.turns.get(1).id:0);r.run(3000);
            assertEquals(k.name(),k==LiftIntent.Kind.RESUME?"TROUBLE a:0":k==LiftIntent.Kind.FINISH?"FINISHED a:0":k==LiftIntent.Kind.BACK?"PAUSED a:0":"PAUSED b:0",r.at());
            if(k!=LiftIntent.Kind.FINISH){r.act(LiftIntent.Kind.RESUME);r.run(5000);assertEquals("then the page that says why","TROUBLE",r.v.stage.name());assertEquals("Reading lost",r.v.notice);
                r.act(LiftIntent.Kind.FINISH);assertEquals(Stage.FINISHED,r.v.stage);}
            assertFalse("nothing is loaded without a link",r.motor().contains("load"));
        }
    }
    @Test public void killBetweenJoiningAndTheNextCheckpoint() throws Exception {
        Rig r=new Rig(1,row("a","press",5,0),row("p","plank",0,30)).start();
        JSONObject cut=r.reopened(null,null);
        r.s.act(new LiftIntent(LiftIntent.Kind.JOIN,LiftState.Who.SCREEN,-1,0,0,member("u9")));
        // The join transaction alone now restores all the new row IDs and turns.
        Rig joined=new Rig(r.w,r.v.turns);
        joined.s=LiftSession.restore(r.joinState.put("workout",LiftJson.workout(r.w)),joined.m,joined,joined);
        assertEquals("a:0 a:1 p:*",LiftPlanTest.order(joined.v.turns));
        assertEquals(r.v.turns.get(2).rows[1],joined.v.turns.get(2).rows[1]);
        // A checkpoint written by an older app can still have only one slot.
        cut.put("workout",LiftJson.workout(r.w));
        Rig n=new Rig(r.w,r.v.turns);
        n.s=LiftSession.restore(cut,n.m,n,n);
        n.run(200);
        leaves(n,1);
        assertTrue(n.v.gone[1]);
        assertEquals(Stage.PAUSED,n.v.stage);
    }

    @Test public void joiningDuringTheLastSecondDoesNotEarnTheWholeFloorSet() throws Exception {
        Rig r=new Rig(1,row("a","plank",0,30),row("b","plank",0,30)).start();
        r.run(38500);
        assertEquals(Stage.CLOCK,r.v.stage);
        assertEquals(1000,r.left());
        assertTrue(LiftMenu.Words.of(r.v).doors);
        r.s.act(new LiftIntent(LiftIntent.Kind.JOIN,LiftState.Who.SCREEN,-1,0,0,member("u9")));
        r.run(1000);
        LiftTurn done=r.v.turns.get(0);
        assertEquals(30000,done.parts.get(0).activeMs);
        assertNotNull(LiftPayload.row(done,0));
        assertNull(LiftPayload.row(done,1));
        assertNotNull(LiftPayload.row(r.v.turn,1));
    }

    @Test public void aPartnerJoins() throws Exception {
        Rig r=new Rig(1,row("a","press",5,0),row("r",REST,0,30),row("b","press",5,0),row("s",REST,0,30),row("c","row",5,0)).start();
        r.set(5);r.run(3000);assertEquals("REST r",r.at());r.log();
        r.s.act(new LiftIntent(LiftIntent.Kind.JOIN,LiftState.Who.SCREEN,-1,0,0,member("u9")));
        assertEquals("a:0 r:* b:0 b:1 c:0:0 c:0:1 c:1:0 c:1:1",LiftPlanTest.order(r.v.turns));
        assertEquals("READY b:0",r.at());assertEquals(2,r.w.uids.length);assertEquals(2,r.v.volume.length);assertTrue(r.log().contains("joined 2"));
        for(LiftTurn t:r.asked)if(t.lifter==1)assertEquals(-1,t.suggested,0);
        r.run(200);r.set(5);assertEquals("HANDOVER b:1",r.at());
        r.s.act(new LiftIntent(LiftIntent.Kind.JOIN,LiftState.Who.SCREEN,-1,0,0,member("u8")));assertEquals("two at most",2,r.w.uids.length);
    }
    private static Household.Member member(String id) throws Exception {
        return new Household.Member("p"+id,id,"Dee",0,null,Collections.<Model.Plan>emptyList(),Collections.<Model.Record>emptyList());
    }

    // ---- next, back, jump
    @Test public void nextRacksSavesAndSkips() throws Exception {
        Rig r=two();r.lift(3,false);r.motor();r.log();
        r.act(LiftIntent.Kind.NEXT);
        assertEquals("[off SCREEN, load 2 50]",r.motor());assertEquals("[set 1 3]",r.log());assertEquals("GAP b:0",r.at());
        r.act(LiftIntent.Kind.END_SET);assertEquals("nothing counted, no row","[]",r.log());assertEquals("READY c:0",r.at());assertEquals("a+3 b-0 c?0",r.rows());
        r.act(LiftIntent.Kind.NEXT);assertEquals(Stage.FINISHED,r.v.stage);assertEquals("[finish 0 null]",r.log());
    }
    @Test public void aWishForAnOldTurnIsIgnored() throws Exception {
        Rig r=two();r.set(5);
        r.s.act(new LiftIntent(LiftIntent.Kind.NEXT,LiftState.Who.WATCH,0,1,0,null));assertEquals("GAP b:0",r.at());
        r.run(200);r.motor();
        r.s.act(new LiftIntent(LiftIntent.Kind.ON,LiftState.Who.SCREEN,0,1,0,null));assertEquals("[]",r.motor());assertTrue(r.v.notice.contains("changed"));
        r.s.act(new LiftIntent(LiftIntent.Kind.ON,LiftState.Who.WATCH,0,1,0,null));assertEquals("the same from a wrist","[]",r.motor());
        r.s.act(new LiftIntent(LiftIntent.Kind.OFF,LiftState.Who.WATCH,0,1,0,null));assertEquals("off always","[off WATCH]",r.motor());
        r.run(4100);assertEquals("",r.v.notice);
    }
    @Test public void backOnceRestartsTwiceGoesBack() throws Exception {
        Rig r=two();r.set(5);r.run(6000);r.set(2);assertEquals("SHORT b:0",r.at());r.log();r.motor();
        r.act(LiftIntent.Kind.BACK);
        assertEquals("READY b:0",r.at());assertEquals(0,r.v.reps);assertEquals("[load 4 50]",r.motor());assertEquals("nothing is thrown away yet","[]",r.log());
        r.run(4000);r.set(5);
        assertEquals("the new try takes the place of the old one","[replace 2 4, rep 4/1, rep 4/2, rep 4/3, rep 4/4, rep 4/5, set 4 5]",r.log());
        assertEquals("a+5 b+5 c?0",r.rows());
        r.act(LiftIntent.Kind.BACK);r.act(LiftIntent.Kind.BACK);
        assertEquals("READY b:0",r.at());assertEquals("a+5 b?0 c?0",r.rows());assertEquals("[]",r.log());
        r.act(LiftIntent.Kind.NEXT);
        assertEquals("not lifted again: the old set stands","a+5 b+5 c?0",r.rows());assertEquals("[]",r.log());assertEquals("READY c:0",r.at());
    }
    @Test public void backTwiceFromAPartKeepsIt() throws Exception {
        Rig r=two();r.set(5);r.run(6000);r.set(2);r.run(100);
        r.act(LiftIntent.Kind.BACK);r.run(1000);r.act(LiftIntent.Kind.BACK);
        assertEquals("READY a:0",r.at());assertEquals("a?0 b?2 c?0",r.rows());
        r.act(LiftIntent.Kind.NEXT);assertEquals("a+5 b?2 c?0",r.rows());assertEquals("READY b:0",r.at());assertEquals(2,r.v.reps);
        assertTrue(r.motor().endsWith("load 2 50 after 2]"));
        r.run(200);r.set(3);assertEquals("a+5 b+5 c?0",r.rows());
    }
    @Test public void backWithWeightOnRacksFirst() throws Exception {
        Rig r=two();r.lift(3,false);r.motor();r.act(LiftIntent.Kind.BACK);
        assertEquals("[off SCREEN, load 4 50]",r.motor());assertEquals("READY a:0",r.at());
        r.run(4000);r.act(LiftIntent.Kind.BACK);assertEquals("first set: just again","READY a:0",r.at());
    }
    @Test public void aKillAtTheReplacementWriteFindsTheFirstNewRep() throws Exception {
        Rig r=two();r.set(5);r.act(LiftIntent.Kind.BACK);r.act(LiftIntent.Kind.BACK);r.run(500);
        assertTrue(r.s.kept());
        r.lift(2,false);
        // The write that retires the old row renews the checkpoint. No later write has reached disk.
        JSONObject cut=r.reopened(null,null);
        cut.getJSONArray("turns").put(0,LiftJson.turn(r.v.turn));
        cut.put("at",r.v.token);
        if(r.replacementRep!=null)cut.put("partial",new JSONObject().put("turn",r.v.token)
                .put("reps",new org.json.JSONArray().put(LiftJson.rep(r.replacementRep))));
        Rig n=new Rig(r.w,r.v.turns);
        n.s=LiftSession.restore(cut,n.m,n,n);
        assertEquals(1,n.v.reps);
        assertEquals(1,n.v.graph.get(0).number);
    }

    @Test public void aSlipDoesNotReplaceTheOldTry() throws Exception {
        Rig r=two();r.set(5);r.run(100);r.act(LiftIntent.Kind.BACK);r.act(LiftIntent.Kind.BACK);r.run(200);r.log();
        r.lift(0,true);assertEquals("[]",r.log());r.act(LiftIntent.Kind.NEXT);assertEquals("a+5 b?0 c?0",r.rows());
    }
    @Test public void jumpLeavesTheOthersOpenUntilTheEnd() throws Exception {
        Rig r=two();r.act(LiftIntent.Kind.JUMP,3);
        assertEquals("READY c:0",r.at());assertEquals("a?0 b?0 c?0",r.rows());
        r.act(LiftIntent.Kind.JUMP,2);r.run(200);r.set(5);assertEquals("GAP c:0",r.at());
        r.act(LiftIntent.Kind.JUMP,2);assertEquals("a done set is no goal","GAP c:0",r.at());assertTrue(r.v.notice.contains("done"));
        r.run(100);r.set(5);
        assertEquals(Stage.FINISHED,r.v.stage);assertEquals("a-0 b+5 c+5",r.rows());assertTrue(r.log().endsWith("finish 0 null]"));
        assertTrue(r.motor().endsWith("5 lb]"));
    }

    @Test public void aSetLeftOutNeedsNoRest() throws Exception {
        Rig r=new Rig(1,row("a","press",5,0),row("r",REST,0,60),row("b","press",5,0),row("q",REST,0,60),row("c","press",5,0),row("d","press",5,0),
                row("u",REST,0,60),row("e","press",5,0)).start();
        r.act(LiftIntent.Kind.NEXT);assertEquals("READY b:0",r.at());
        r.act(LiftIntent.Kind.BACK);r.act(LiftIntent.Kind.BACK);assertEquals("READY a:0",r.at());
        r.run(200);r.set(5);r.run(200);assertEquals("done after all: its rest comes","REST r",r.at());
        r.act(LiftIntent.Kind.NEXT);assertEquals("READY b:0",r.at());r.run(4000);
        r.act(LiftIntent.Kind.NEXT);assertEquals("READY c:0",r.at());r.run(200);r.set(5);r.run(6000);assertEquals("READY d:0",r.at());
        r.act(LiftIntent.Kind.NEXT);assertEquals("the set before was lifted","REST u",r.at());
        r.act(LiftIntent.Kind.NEXT);assertEquals("READY e:0",r.at());
    }
    @Test public void leavingASetHalfDoneKeepsTheRest() throws Exception {
        Rig r=new Rig(1,row("a","press",5,0),row("r",REST,0,60),row("b","press",5,0)).start();
        r.lift(2,false);r.act(LiftIntent.Kind.NEXT);r.run(200);assertEquals("REST r",r.at());assertFalse(r.m.on);
    }

    // ---- pause
    @Test public void pauseRacksKeepsTheRepsAndLoadsAgain() throws Exception {
        Rig r=two();r.lift(3,false);r.motor();
        r.act(LiftIntent.Kind.PAUSE);
        assertEquals("PAUSED a:0",r.at());assertEquals("[5 lb]",r.motor());assertEquals(3,r.v.reps);
        r.run(100);assertFalse(r.v.weightOn);
        long t=r.v.sessionMs;r.run(100000);
        assertEquals(t,r.v.sessionMs);assertEquals("PAUSED a:0",r.at());assertEquals("[]",r.motor());
        r.act(LiftIntent.Kind.STEP_WEIGHT,1);r.act(LiftIntent.Kind.ON);assertEquals("[]",r.motor());
        r.act(LiftIntent.Kind.RESUME);assertEquals("READY a:0",r.at());assertEquals("[load 1 50 after 3]",r.motor());
        r.run(200);r.set(2);assertEquals("a+5 b?0 c?0",r.rows());
    }
    @Test public void pauseHoldsTheClocks() throws Exception {
        Rig r=new Rig(1,row("p","plank",0,30),row("r",REST,0,60),row("a","press",5,0));r.s.start();
        r.run(4000);r.act(LiftIntent.Kind.PAUSE);r.run(50000);r.act(LiftIntent.Kind.RESUME);
        assertEquals("GET_READY p",r.at());assertEquals(6000,r.left());
        r.run(16000);r.act(LiftIntent.Kind.PAUSE);r.run(50000);assertEquals(20000,r.left());r.act(LiftIntent.Kind.RESUME);
        assertEquals("CLOCK p",r.at());r.run(20000);
        assertEquals("REST r",r.at());assertEquals("the pause is no work",30000,r.v.turns.get(0).parts.get(0).activeMs);
    }
    @Test public void nextAndBackWhilePausedOnlyMoveThePlace() throws Exception {
        Rig r=new Rig(1,row("a","press",5,0),row("r",REST,0,60),row("b","press",5,0)).start();
        r.act(LiftIntent.Kind.PAUSE);r.motor();
        r.act(LiftIntent.Kind.NEXT);assertEquals("nothing lifted, nothing to rest from","PAUSED b:0",r.at());
        r.run(5000);r.act(LiftIntent.Kind.BACK);r.act(LiftIntent.Kind.BACK);assertEquals("rests are passed over","PAUSED a:0",r.at());
        assertEquals("[]",r.motor());r.act(LiftIntent.Kind.RESUME);assertEquals("READY a:0",r.at());
    }
    @Test public void pauseWhenTheGoalWasReached() throws Exception {
        Rig r=two();r.lift(5,false);r.act(LiftIntent.Kind.PAUSE);r.act(LiftIntent.Kind.RESUME);
        assertEquals("READY b:0",r.at());assertEquals("a+5 b?0 c?0",r.rows());
    }

    // ---- trouble
    @Test public void lostReadingsStopAndATapGoesOn() throws Exception {
        Rig r=two();r.lift(3,false);r.cues();
        r.m.trouble(LiftState.Phase.LOST,"Reading lost");
        assertEquals("TROUBLE a:0",r.at());assertEquals("Reading lost",r.v.notice);assertEquals(3,r.v.reps);r.motor();
        r.act(LiftIntent.Kind.NEXT);r.act(LiftIntent.Kind.RESUME);assertEquals("TROUBLE a:0",r.at());assertEquals("[]",r.motor());
        r.run(60000);assertEquals("no countdown saves it","TROUBLE a:0",r.at());
        r.m.phase=LiftState.Phase.NEUTRAL;r.m.next=LiftState.Phase.NEUTRAL;r.m.guard=false;r.run(1000);
        r.act(LiftIntent.Kind.RESUME);assertEquals("the guard must be there","TROUBLE a:0",r.at());
        r.m.guard=true;r.run(5000);assertEquals("not by itself","TROUBLE a:0",r.at());
        r.act(LiftIntent.Kind.RESUME);assertEquals("READY a:0",r.at());assertEquals("[load 1 50 after 3]",r.motor());
        r.run(200);r.set(2);assertEquals("a+5 b?0 c?0",r.rows());
    }
    @Test public void aFaultCanBeTriedAgain() throws Exception {
        Rig r=two();
        r.m.trouble(LiftState.Phase.FAULT,LoadTurn.NOT_SET);assertEquals("TROUBLE a:0",r.at());r.motor();
        r.act(LiftIntent.Kind.RESUME);assertEquals("[tapped, load 1 50]",r.motor());
        r.m.phase=LiftState.Phase.FAULT;r.m.problem=LoadTurn.NOT_SET;r.m.tell();assertEquals("the old fault is still in the pipe","READY a:0",r.at());
        r.m.phase=LiftState.Phase.NEUTRAL;r.m.problem="";
        r.run(300);assertTrue(r.v.mayTurnOn);
        r.m.trouble(LiftState.Phase.FAULT,"fatal");assertEquals("a new fault right after the tap is shown at once","TROUBLE a:0",r.at());r.m.dead=true;r.run(100);r.act(LiftIntent.Kind.RESUME);r.run(2000);
        assertEquals("still broken","TROUBLE a:0",r.at());
    }
    /** A restart of the board or of the motor service is over: nobody taps something away that needs the switch at the bottom. */
    @Test public void aFatalFaultWaitsForTheTrainer() throws Exception {
        Rig r=two();r.lift(2,false);
        r.m.trouble(LiftState.Phase.FAULT,"Cable"+LoadTurn.FATAL);r.m.dead=true;r.run(1000);
        assertEquals("TROUBLE a:0",r.at());assertEquals("Cable"+LoadTurn.FATAL,r.v.notice);r.motor();
        r.act(LiftIntent.Kind.RESUME);r.run(1000);assertEquals("TROUBLE a:0",r.at());assertEquals("[]",r.motor());
        r.m.dead=false;r.m.problem="Cable";r.m.tell();r.run(2000);assertEquals("not by itself","TROUBLE a:0",r.at());
        r.act(LiftIntent.Kind.RESUME);assertEquals("READY a:0",r.at());assertEquals("[tapped, load 1 50 after 2]",r.motor());
    }
    /** The trainer never answers: after ten seconds that is said, and one tap is enough when it is there. */
    @Test public void aTrainerThatNeverAnswersIsTrouble() throws Exception {
        Rig r=new Rig(1,row("a","press",5,0));
        r.m.stuck=true;r.s.start();r.m.phase=LiftState.Phase.CONNECTING;r.m.next=null;
        for(int i=0;i<95;i++){r.now+=100;r.m.tell();r.s.tick();}
        assertEquals("READY a:0",r.at());assertEquals("Connecting to the trainer",r.v.blocked);
        for(int i=0;i<10;i++){r.now+=100;r.m.tell();r.s.tick();}
        assertEquals("TROUBLE a:0",r.at());
        r.act(LiftIntent.Kind.RESUME);assertEquals("TROUBLE a:0",r.at());
        r.m.stuck=false;r.m.phase=LiftState.Phase.NEUTRAL;r.run(5000);assertEquals("not by itself","TROUBLE a:0",r.at());
        r.act(LiftIntent.Kind.RESUME);r.run(300);assertEquals("READY a:0",r.at());assertTrue(r.v.mayTurnOn);
    }
    /** What the trainer says stands there as long as it says it, once; the bar's word only while the set is not done. */
    @Test public void notesOfTheTrainer() throws Exception {
        Rig r=two();r.m.keeps=true;r.lift(2,false);
        r.m.note=MotorLink.TILTED;r.run(3000);assertEquals(MotorLink.TILTED,r.v.notice);r.run(3000);assertEquals(MotorLink.TILTED,r.v.notice);
        r.m.note="";r.run(1000);assertNotEquals(MotorLink.TILTED,r.v.notice);
        for(int i=0;i<3;i++){r.run(2000);r.m.rep();}r.run(100);assertEquals(5,r.v.reps);
        r.m.note=MotorLink.TILTED;r.run(200);assertNotEquals("the set is done",MotorLink.TILTED,r.v.notice);
    }
    /** Review A1: the end of the set and the fault arrive in one breath, and the next turn was asked for in between. */
    @Test public void aFaultAtTheEndOfASetLoadsNothingUntilTheTap() throws Exception {
        Rig r=two();r.lift(5,false);r.motor();
        r.m.trouble(LiftState.Phase.FAULT,"The screen did not answer");
        assertEquals("TROUBLE b:0",r.at());assertEquals("a+5 b?0 c?0",r.rows());
        String log=r.motor();assertTrue(log,log.endsWith("5 lb]"));
        r.run(5000);assertEquals("not by itself","[]",r.motor());assertEquals("TROUBLE b:0",r.at());
        r.act(LiftIntent.Kind.RESUME);assertEquals("[tapped, load 2 50]",r.motor());r.run(300);assertTrue(r.v.mayTurnOn);
    }
    @Test public void aFaultDuringARestWaitsForTheTapToo() throws Exception {
        Rig r=new Rig(1,row("a","press",5,0),row("r",REST,0,30),row("b","press",5,0)).start();r.set(5);
        r.m.trouble(LiftState.Phase.FAULT,"Cable");r.run(1000);assertEquals("REST r",r.at());assertEquals("read in the rest already","Cable",r.v.notice);r.motor();
        r.run(32000);assertEquals("TROUBLE b:0",r.at());assertEquals("Cable",r.v.notice);assertFalse(r.motor().contains("load"));
        r.act(LiftIntent.Kind.RESUME);r.run(300);assertEquals("READY b:0",r.at());assertTrue(r.v.mayTurnOn);
        // the pause page shows it, and resume is the tap
        r.act(LiftIntent.Kind.PAUSE);r.m.trouble(LiftState.Phase.FAULT,"Cable");r.run(3000);assertEquals("PAUSED b:0",r.at());
        r.act(LiftIntent.Kind.RESUME);r.run(300);assertEquals("READY b:0",r.at());assertTrue(r.v.mayTurnOn);
    }
    /** Whatever the motor side believes: weight belongs to a set on the screen, with the setting of that set. */
    @Test public void weightAnywhereElseGoesOffAtOnce() throws Exception {
        Rig[] all={two(),two(),new Rig(1,row("a","press",5,0),row("r",REST,0,30),row("b","press",5,0)).start(),new Rig(2,row("a","press",5,0)).start(),two()};
        all[0].m.trouble(LiftState.Phase.FAULT,"x");
        all[1].act(LiftIntent.Kind.PAUSE);
        all[2].set(5);all[3].set(5);
        all[4].act(LiftIntent.Kind.FINISH);
        String[] at={"TROUBLE a:0","PAUSED a:0","REST r","HANDOVER a:1","FINISHED a:0"};
        for(int i=0;i<at.length;i++) {
            Rig r=all[i];assertEquals(at[i],r.at());r.motor();r.now+=1000;
            r.m.phase=LiftState.Phase.ON;r.m.racked=false;r.m.token=r.v.token;r.m.spec=r.v.turn.spec==null?new LoadSpec(300,0,0,0,0):r.v.turn.spec;r.m.tell();
            assertEquals(at[i],"[off APP]",r.motor());assertEquals(at[i],r.at());
        }
    }
    /** Review A2: the board still holds the old weight and somebody presses the handle. */
    @Test public void aSetWithAnotherSettingIsNotCounted() throws Exception {
        Rig r=two();LoadSpec old=r.m.spec;
        r.act(LiftIntent.Kind.STEP_WEIGHT,4);r.motor();
        r.m.phase=LiftState.Phase.ON;r.m.token=1;r.m.spec=old;r.m.racked=false;r.m.tell();
        assertEquals("[off APP]",r.motor());assertEquals("READY a:0",r.at());
        SetResult s=new SetResult();s.end=SetResult.End.WEIGHT_OFF;s.spec=old;s.reps=new ArrayList<>();s.activeMs=5000;r.s.stretch(1,s);
        assertEquals("READY a:0",r.at());assertEquals("a?0 b?0 c?0",r.rows());
        r.m.racked=true;r.m.phase=LiftState.Phase.READY;r.run(300);assertTrue(r.v.mayTurnOn);r.set(5);assertEquals("a+5 b?0 c?0",r.rows());
    }
    @Test public void whoeverLeavesInTroubleHasNotTappedForTheOther() throws Exception {
        Rig r=new Rig(2,row("a","press",5,0),row("b","press",5,0)).start();r.lift(2,false);
        r.m.trouble(LiftState.Phase.LOST,"Reading lost");r.m.phase=LiftState.Phase.FAULT;r.m.tell();r.motor();
        r.act(LiftIntent.Kind.LEAVE,0);r.run(7000);
        assertEquals("TROUBLE a:1",r.at());assertFalse(r.motor().contains("load"));
        r.act(LiftIntent.Kind.RESUME);r.run(6000);assertEquals("READY a:1",r.at());assertTrue(r.v.mayTurnOn);
    }
    /** Review A4. The build could move weight, but another app has the trainer: no walk through the workout, trouble. */
    @Test public void anotherAppTakesTheTrainer() throws Exception {
        Rig r=two();r.lift(3,false);
        r.m.cap=0;r.m.blocked=HouseholdOut.ON;r.m.trouble(LiftState.Phase.FAULT,HouseholdOut.ON);
        assertEquals("TROUBLE a:0",r.at());assertEquals(HouseholdOut.ON,r.v.blocked);
        r.act(LiftIntent.Kind.RESUME);r.run(3000);assertEquals("TROUBLE a:0",r.at());
        r.m.cap=1000;r.m.blocked="";r.m.problem="It was on";r.m.tell();r.motor();r.run(5000);assertEquals("not by itself","TROUBLE a:0",r.at());assertEquals("[]",r.motor());
        r.act(LiftIntent.Kind.RESUME);assertEquals("[tapped, load 1 50 after 3]",r.motor());r.run(300);assertTrue(r.v.mayTurnOn);
    }
    /** After an update the limit may be 5 lb again. The dial that does not go up says why. */
    @Test public void aWeightCutByTheLimitSaysSo() throws Exception {
        Rig r=new Rig(1,row("a","press",5,0),row("b","press",5,0));r.m.cap=50;r.start();
        assertEquals("nobody knows a weight, so nothing was cut","",r.v.notice);
        r.s.suggested(1,40);r.run(500);
        assertEquals(50,r.v.weight);assertEquals("Weight limit: 5 lb per arm",r.v.notice);
        r.lift(2,false);assertEquals("","",r.v.notice);r.off();r.run(200);
        r.s.act(LiftIntent.screen(LiftIntent.Kind.SET_WEIGHT,300));assertEquals("Weight limit: 5 lb per arm",r.v.notice);
        r.run(5000);r.act(LiftIntent.Kind.STEP_WEIGHT,1);assertEquals("Weight limit: 5 lb per arm",r.v.notice);assertEquals(50,r.v.weight);
        r.m.cap=100;r.run(5000);r.act(LiftIntent.Kind.STEP_WEIGHT,5);assertEquals(100,r.v.weight);assertEquals("",r.v.notice);
        r.act(LiftIntent.Kind.STEP_WEIGHT,1);assertEquals("Weight limit: 10 lb per arm",r.v.notice);
        assertEquals("a test of the weight leads nowhere at 5 lb",WeightTest.NONE,limited(50));assertEquals(WeightTest.OFFER,limited(100));
    }
    private static int limited(int cap) throws Exception {
        Rig r=new Rig(1,row("a","press",5,0));r.m.cap=cap;r.start();r.s.unknown(1);
        return r.v.turn.test;
    }
    @Test public void lostDuringARestShowsItselfWhenTheSetIsDue() throws Exception {
        Rig r=new Rig(1,row("a","press",5,0),row("r",REST,0,30),row("b","press",5,0)).start();r.set(5);r.cues();
        r.m.trouble(LiftState.Phase.LOST,"Reading lost");r.run(1000);
        assertEquals("REST r",r.at());assertEquals("Reading lost",r.v.notice);
        r.run(30000);assertEquals("TROUBLE b:0",r.at());
    }
    @Test public void finishWithoutALinkSavesWhatWasCounted() throws Exception {
        Rig r=two();r.lift(3,false);r.log();
        r.m.on=false;r.m.phase=LiftState.Phase.LOST;r.m.next=null;r.m.tell();       // no stretch came
        assertEquals("[WEIGHT_ON, TWO_LEFT, ALARM]",r.cues());
        r.act(LiftIntent.Kind.FINISH);
        assertEquals("[set 1 3, finish 0 null]",r.log());assertEquals("a+3 b-0 c-0",r.rows());assertEquals(15,r.v.volume[0]);
        assertEquals(3,r.v.graph.size());
    }
    @Test public void aSettingThatNeverArrivedIsAskedAgain() throws Exception {
        Rig r=two();r.motor();
        r.m.wantToken=0;r.m.next=LiftState.Phase.NEUTRAL;r.run(100);                 // the link came back by itself
        assertEquals("[load 1 50]",r.motor());
    }

    // ---- weights and modes
    @Test public void suggestionsReachTheMotor() throws Exception {
        Rig r=new Rig(1,row("a","press",5,0,"chains",true),row("b","press",5,0,"chains",true)).start();
        r.s.suggested(1,54);
        assertEquals("more than what is loaded: 5 lb first","[5 lb]",r.motor());assertEquals(510,r.v.weight);assertFalse(r.v.mayTurnOn);
        r.run(500);assertEquals("[]",r.motor());assertEquals("[]",r.cues());
        r.run(300);assertEquals("[load 1 510]",r.motor());assertEquals("and says so","[WEIGHT_SET]",r.cues());assertTrue(r.v.mayTurnOn);assertEquals(130,r.v.added);assertEquals(54,r.v.turn.suggested,0);
        r.s.suggested(1,54);assertEquals("nothing new, nothing sent","[]",r.motor());
        r.s.suggested(2,40);r.s.suggested(2,-1);assertEquals(40,r.v.turns.get(1).suggested,0);
        r.run(200);r.act(LiftIntent.Kind.STEP_WEIGHT,-5);r.s.suggested(1,70);
        assertEquals("a weight set by hand stays",460,r.v.weight);assertEquals("a quarter of the base",120,r.v.added);
        r.run(300);r.cues();r.set(5);
        assertEquals("the next set follows what was lifted",460,r.v.weight);
        r.s.suggested(2,70);assertEquals("the server's older answer comes too late",460,r.v.weight);
    }
    /** Without the home server the remembered weight is used and asked about again after every set; an answer is asked for once. */
    @Test public void rememberedWeightsAreAskedAgain() throws Exception {
        Rig r=new Rig(1,row("a","press",5,0),row("b","bar",5,0),row("c","row",5,0)).start();
        for(LiftTurn t:r.asked)r.s.guessed(t.id,30);
        r.run(1000);assertEquals("[5 lb, load 1 300]",r.motor());r.set(5);
        assertEquals("both sides of the row and the bar",3,r.asked.size());
        r.s.suggested(2,44);assertEquals("the server is back",440,r.v.turns.get(1).spec.base);
        r.s.guessed(3,31);r.run(6000);r.set(5);
        assertEquals("the bar is known now",2,r.asked.size());assertEquals("row",r.asked.get(0).movementId);
        r.s.suggested(3,35);r.s.suggested(4,35);r.asked.clear();r.run(6000);r.set(5);r.run(6000);r.set(5);
        assertTrue(r.asked.isEmpty());
    }
    @Test public void warmUpsDoNotSetTheWorkingWeight() throws Exception {
        Rig r=new Rig(1,row("a","press",10,0,"warmUp",true,"weightPercentage",60),row("b","press",10,0)).start();
        r.s.suggested(1,30);r.s.suggested(2,50);r.run(200);r.act(LiftIntent.Kind.STEP_WEIGHT,-10);r.run(200);
        r.set(10);assertEquals(500,r.v.weight);
    }
    @Test public void barShowsBothArms() throws Exception {
        Rig r=new Rig(1,row("a","bar",5,0,"eccentric",true)).start();
        r.act(LiftIntent.Kind.STEP_WEIGHT,1);
        assertEquals(110,r.v.weight);assertEquals(30,r.v.added);assertEquals("[load 1 55]",r.motor());
        r.s.act(new LiftIntent(LiftIntent.Kind.SET_WEIGHT,LiftState.Who.WATCH,0,1,425,null));assertEquals(850,r.v.weight);
        r.run(300);assertEquals("[WEIGHT_SET]",r.cues());r.m.weightOn();r.run(100);assertEquals(85,r.v.dial,0);
        r.motor();r.act(LiftIntent.Kind.STEP_WEIGHT,1);assertEquals("not with weight on","[]",r.motor());assertEquals(LiftSession.WEIGHT_OFF_FIRST,r.v.notice);
    }
    @Test public void modesHoldForTheSetsPlannedTheSameWay() throws Exception {
        Rig r=new Rig(1,row("a","press",10,0),row("b","press",10,0),row("c","press",10,0,"burnout",true)).start();
        r.s.suggested(1,40);r.s.suggested(2,40);
        r.s.act(new LiftIntent(LiftIntent.Kind.MODES,LiftState.Who.SCREEN,-1,0,0,new Modes(.25,0,0,0,LoadSpec.SPOTTER)));
        assertEquals("as hard as before",380,r.v.weight);assertEquals(100,r.v.added);
        assertEquals(100,r.v.turns.get(1).spec.ecc);
        assertEquals("its plan wants the same weight on top: nothing","0.25",""+r.v.turns.get(2).modes.ecc);
        r.s.act(new LiftIntent(LiftIntent.Kind.MODES,LiftState.Who.SCREEN,-1,0,0,new Modes(0,0,0,0,LoadSpec.DROP)));
        assertEquals("a drop set has no goal",0,r.v.goal);assertTrue(r.v.turn.openEnded);
        r.s.act(new LiftIntent(LiftIntent.Kind.MODES,LiftState.Who.SCREEN,-1,0,0,new Modes(0,0,0,0,LoadSpec.SPOTTER)));
        assertEquals(10,r.v.goal);assertFalse(r.v.turn.openEnded);
    }
    private static void modes(Rig r,double ecc,double chains,int help) {
        r.s.act(new LiftIntent(LiftIntent.Kind.MODES,LiftState.Who.SCREEN,-1,0,0,new Modes(ecc,chains,0,0,help)));
    }
    private static String helps(Rig r) {
        StringBuilder s=new StringBuilder();
        for(LiftTurn t:r.v.turns)if(t.onMachine())s.append(t.modes.spotter).append(t.spec.spotter==t.modes.spotter?" ":"! ");
        return s.toString().trim();
    }
    /** In the household records: burnout chosen in round 1 of a movement planned with the spotter came back in rounds 2 and 3. */
    @Test public void theHelpAPersonChoseStaysWithTheMovement() throws Exception {
        Rig r=new Rig(2,row("a","press",5,0,"spotter",true),row("b","bar",5,0),row("c","press",5,0),row("d","press",5,0,"dropSet",true),
                row("e","press",5,0,"blockNumber",2)).start();
        assertEquals("as planned","2 2 0 0 0 0 4 4 0 0",helps(r));
        modes(r,0,0,LoadSpec.BURNOUT);
        assertEquals("his sets of this movement in this block, but a drop set stays one","1 2 0 0 1 0 4 4 0 0",helps(r));
        r.set(5);r.run(6000);r.m.next=null;
        Rig k=r;k.s=LiftSession.restore(k.reopened(null,null),k.m,k,k);k.v=k.s.view();k.act(LiftIntent.Kind.RESUME);k.run(300);
        k.s.act(swap(k.v.turns.get(4).id,"bar"));k.run(100);assertEquals("another movement has the help of the plan",0,k.v.turns.get(4).modes.spotter);
        k.s.act(swap(k.v.turns.get(4).id,"press"));k.run(100);
        assertEquals("and back, also after the app was closed",1,k.v.turns.get(4).modes.spotter);assertEquals(0,k.v.turns.get(5).modes.spotter);
        k.act(LiftIntent.Kind.BACK);k.act(LiftIntent.Kind.BACK);k.run(300);assertEquals("done once more: his choice still","HANDOVER a:0",k.at());assertEquals(1,k.v.turn.modes.spotter);
        modes(k,0,0,LoadSpec.SPOT_OFF);assertEquals("off is a choice, too",0,k.v.turns.get(4).modes.spotter);
    }
    @Test public void theHelpOfADropSetIsPartOfIt() throws Exception {
        Rig r=new Rig(1,row("a","press",10,0,"dropSet",true)).start();
        modes(r,0,0,LoadSpec.SPOTTER);assertEquals(LoadSpec.DROP,r.v.turn.modes.spotter);assertEquals("This is a drop set",r.v.notice);
        modes(r,.25,0,LoadSpec.DROP);assertEquals("weight on top may change",.25,r.v.turn.modes.ecc,0);
    }
    @Test public void aModeKeepsTheEffortAlsoByHand() throws Exception {
        Rig r=new Rig(1,row("a","press",10,0),row("b","press",10,0,"chains",true),row("c","press",10,0)).start();
        r.s.suggested(1,30);r.act(LiftIntent.Kind.STEP_WEIGHT,10);assertEquals(400,r.v.weight);
        modes(r,.25,0,LoadSpec.SPOT_OFF);assertEquals("40 without, 38 + 10 with: never heavier for a tap on a mode",380,r.v.weight);assertEquals(100,r.v.added);
        assertEquals("planned otherwise: as planned","0.0 0.25",r.v.turns.get(1).modes.ecc+" "+r.v.turns.get(1).modes.chains);
        assertEquals("and so the one after that",0,r.v.turns.get(2).modes.ecc,0);
        modes(r,.25,0,LoadSpec.SPOTTER);assertEquals("help changes no weight",380,r.v.weight);assertEquals(LoadSpec.SPOTTER,r.v.turn.spec.spotter);
        modes(r,0,0,LoadSpec.SPOTTER);assertEquals("off again",400,r.v.weight);
    }
    @Test public void neverAboveTheCap() throws Exception {
        Rig r=new Rig(1,row("a","press",5,0),row("b","press",5,0));r.m.cap=200;r.start();
        r.s.suggested(1,90);r.run(1000);assertEquals("[5 lb, load 1 200]",r.motor());
        r.act(LiftIntent.Kind.STEP_WEIGHT,1);assertEquals(200,r.v.weight);
        r.m.cap=100;r.run(100);r.set(5);assertEquals("lower limit since","[load 1 200, load 2 100]",r.motor());
    }
    @Test public void aReadOnlyBuildPlaysThePlanWithoutWeight() throws Exception {
        Rig r=new Rig(2,row("a","press",5,0),row("b","press",5,0));r.m.cap=0;r.s.start();r.run(1000);
        assertEquals(LiftSession.NOT_HERE,r.v.blocked);assertFalse(r.v.mayTurnOn);r.act(LiftIntent.Kind.ON);
        r.act(LiftIntent.Kind.NEXT);r.run(6000);assertEquals("READY a:1",r.at());
        assertFalse(r.motor().contains("load"));
    }

    // ---- swap
    private static LiftIntent swap(int turn,String to) throws Exception {
        LiftPlan.Swap s=new LiftPlan.Swap();s.fromTurn=turn;s.movementId=to;s.movement=LiftPlanTest.MOVES.get(to);
        return new LiftIntent(LiftIntent.Kind.SWAP,LiftState.Who.SCREEN,-1,0,0,s);
    }
    /** Ann has done her set, Bob takes floor work instead of his, and goes home: that turn is nobody's any more. */
    @Test public void aFloorSetOfSomebodyWhoLeftCanStillBeSwapped() throws Exception {
        Rig r=new Rig(2,row("a","press",5,0),row("b","press",5,0)).start();
        r.set(5);r.run(6000);assertEquals("READY a:1",r.at());
        r.s.act(swap(0,"plank"));assertEquals("GET_READY a",r.at());
        r.s.act(new LiftIntent(LiftIntent.Kind.LEAVE,LiftState.Who.SCREEN,1,0,0,null));
        r.s.act(swap(0,"row"));r.run(500);r.act(LiftIntent.Kind.NEXT);r.run(6000);
        assertEquals("READY b:0:0",r.at());assertTrue(r.v.mayTurnOn);
    }
    @Test public void swapNowAndLater() throws Exception {
        Rig r=two();r.s.act(swap(0,"row"));
        assertEquals("[replace 1 4, replace 2 6, add 5, add 7]",r.log());
        assertEquals("READY a:0:0",r.at());assertEquals("[load 4 50]",r.motor());assertEquals(4,r.asked.size());
        r.run(200);r.set(5);r.run(100);r.log();
        r.s.act(swap(5,"bar"));assertEquals("second side with another movement","READY a:0",r.at());assertEquals("[replace 5 8, replace 6 9, replace 7 -]",r.log());
        assertEquals("a+5 a?0 b?0 c?0",r.rows());assertEquals("press",r.v.turn.originalMovementId);
        r.run(200);r.m.weightOn();r.s.act(swap(0,"press"));assertTrue(r.v.notice.contains("off"));
    }
    /** 5 lb, then the weight really used for the sets beside it, not along the curve; in another block 5 lb again. */
    @Test public void aMovementNobodyKnowsAWeightFor() throws Exception {
        Rig r=new Rig(1,row("a","press",10,0),row("b","press",5,0,"round",2),row("c","press",5,0,"round",3,"weightPercentage",60),row("d","press",5,0,"round",4,"setGroup",2),
                row("e","press",5,0,"blockNumber",2)).start();
        for(LiftTurn t:r.v.turns)if(!t.setId.equals("d"))t.recipe.put("setGroup",1);
        r.silent();r.run(200);assertEquals(50,r.v.weight);assertEquals("Set your weight",LiftHud.Face.of(r.v,r.now).message);
        r.act(LiftIntent.Kind.STEP_WEIGHT,24);r.run(200);r.set(10);
        assertEquals("290 290 170 50 50",weights(r));
        r.run(8000);assertEquals("b",r.v.turn.setId);assertEquals(290,r.m.spec.base);assertEquals("Start when ready",LiftHud.Face.of(r.v,r.now).message);
        r.act(LiftIntent.Kind.STEP_WEIGHT,1);r.run(200);r.set(5);assertEquals("290 300 180 50 50",weights(r));
        for(LiftTurn t:r.v.turns)r.s.suggested(t.id,70);
        assertEquals("a late answer does not make them heavier","290 300 180 50 50",weights(r));
    }
    @Test public void theServersSilenceCountsMoreThanAMemory() throws Exception {
        Records.forget();
        Rig r=two();r.act(LiftIntent.Kind.STEP_WEIGHT,20);r.run(200);r.set(5);r.act(LiftIntent.Kind.FINISH);
        Rig n=two();assertEquals("nothing before an answer",50,n.v.weight);
        n.away();assertEquals("away: the last time",250,n.v.weight);n.run(1000);assertEquals(250,n.m.spec.base);
        n.silent();assertEquals("it answers and knows nothing",50,n.v.weight);n.run(200);assertEquals(50,n.m.spec.base);
        n.away();assertEquals("answered is answered","50 50 50",weights(n));
        Rig hand=two();hand.act(LiftIntent.Kind.STEP_WEIGHT,7);hand.silent();assertEquals("set by hand",120,hand.v.weight);
        Rig on=two();on.away();on.run(1000);on.m.weightOn();on.run(100);on.silent();assertEquals("not while it is on",250,on.v.turns.get(0).spec.base);
        Records.forget();
    }
    /** Recovery is a set of 80 % at most, for its weight and for everything that follows from it. */
    @Test public void recoveryStaysAtEightyPercent() throws Exception {
        for(int percent:new int[]{60,90,100,50}) {
            Rig r=new Rig(1,row("a","press",10,0,"weightPercentage",percent),row("b","press",10,0,"round",2),row("c","press",10,0,"round",3,"weightPercentage",90),row("d","press",10,0,"round",4,"weightPercentage",70));
            r.s.light("press",true);r.start();
            int[] share={percent,100,90,70};
            for(int i=0;i<4;i++)r.s.suggested(i+1,60.0*share[i]/100*LiftFlow.easier(share[i]));
            String light=Math.min(percent,80)*6+" 480 480 420";
            assertEquals(light,weights(r));
            r.run(200);r.act(LiftIntent.Kind.STEP_WEIGHT,2);r.act(LiftIntent.Kind.STEP_WEIGHT,-2);r.run(200);r.set(10);      // by hand, so the weight is worked out again
            assertEquals("after a set of "+percent+" %",light,weights(r));
            r.run(8000);r.act(LiftIntent.Kind.STEP_WEIGHT,2);r.run(200);r.set(10);assertEquals("500 500 440",weights(r).substring(weights(r).indexOf(' ')+1));
        }
    }
    @Test public void recoveryGoesWithTheWorkout() throws Exception {
        Records.forget();
        Rig r=new Rig(1,row("a","press",5,0),row("b","press",5,0),row("c","press",5,0)).start();
        r.s.suggested(1,50);r.s.suggested(2,50);r.s.suggested(3,50);r.s.light("press",true);
        assertEquals("400 400 400",weights(r));
        r.s.light("press",false);assertEquals("500 500 500",weights(r));
        r.s.light("press",true);r.run(1000);assertEquals(400,r.m.spec.base);r.set(5);r.run(200);
        r.s.light("press",false);assertTrue("lifted: it stays",r.v.turns.get(0).light);
        r.s.light("press",true);
        r.s=LiftSession.restore(r.reopened(null,null),r.m,r,r);r.v=r.s.view();
        for(LiftTurn t:r.v.turns){assertTrue("after a restart",t.light);assertEquals(80,t.percent);}
        assertEquals("400 400 400",weights(r));
        r.s.act(new LiftIntent(LiftIntent.Kind.JOIN,LiftState.Who.SCREEN,-1,0,0,member("u9")));assertEquals("one is done",5,r.v.turns.size());
        r.s.act(swap(0,"bar"));
        for(LiftTurn t:r.v.turns)assertTrue("another movement, a new partner",t.light);
        r.s.act(swap(0,"press"));assertEquals("and back",400,r.v.turn.spec.base);
        r.act(LiftIntent.Kind.FINISH);
        Rig n=two();n.s.light("press",true);n.away();assertEquals("the full weight was 50, also without the server",400,n.v.turn.spec.base);
        Rig full=two();full.away();assertEquals(500,full.v.turn.spec.base);
        Records.forget();
    }
    private static String weights(Rig r) {
        StringBuilder b=new StringBuilder();
        for(LiftTurn t:r.v.turns)b.append(b.length()>0?" ":"").append(t.spec.base);
        return b.toString();
    }
    @Test public void swappedBackToTheWeightThatWasLifted() throws Exception {
        Rig r=two();r.s.suggested(1,40);r.run(200);r.act(LiftIntent.Kind.STEP_WEIGHT,5);r.run(200);r.set(5);assertEquals(450,r.v.weight);
        r.s.act(swap(0,"bar"));assertEquals("bar",r.v.turn.movementId);r.motor();
        r.s.act(swap(0,"press"));
        assertEquals("not 5 lb, and not what the server thought before",450,r.v.weight);assertEquals("[load 5 450]",r.motor());
        r.s.suggested(5,30);assertEquals(450,r.v.weight);
    }
    @Test public void swapAfterSomeRepsKeepsThem() throws Exception {
        Rig r=two();r.set(3);r.log();r.s.act(swap(0,"bar"));
        assertEquals("a+3 b?0 c?0",r.rows());assertEquals("GAP b:0",r.at());assertEquals("bar",r.v.turn.movementId);assertEquals("press",r.v.turns.get(0).movementId);
        assertEquals("[replace 2 4, set 1 3]",r.log());
    }

    // ---- the end
    @Test public void finishAndDiscard() throws Exception {
        Rig r=two();r.set(5);r.log();r.act(LiftIntent.Kind.FINISH);
        assertEquals("[finish 0 null]",r.log());assertEquals("a+5 b-0 c-0",r.rows());assertEquals(r.wall(),r.ended);
        r.motor();r.act(LiftIntent.Kind.ON);r.act(LiftIntent.Kind.RESUME);r.run(5000);assertEquals("[]",r.motor());
        r=two();r.act(LiftIntent.Kind.FINISH);assertEquals("[finish 0 NoCompletedSets]",r.log());
        r=two();r.lift(5,false);r.log();r.act(LiftIntent.Kind.DISCARD);assertEquals("[set 1 5, finish 0 UserChoice]",r.log());
    }
    @Test public void heartRates() throws Exception {
        Rig r=two();r.s.heart(0,120);r.s.heart(1,120);r.s.heart(0,0);assertEquals("[heart 0 120]",r.log());
    }

    // ---- reopen
    @Test public void reopenedAfterAKillInsideASet() throws Exception {
        Rig r=two();r.set(5);r.run(6000);r.lift(3,false);
        JSONObject o=r.reopened(r.v.turn,r.m.done);
        Rig n=new Rig(r.w,r.v.turns);n.now=r.now+60000;
        n.s=LiftSession.restore(o,n.m,n,n);
        assertEquals("PAUSED b:0",n.at());assertEquals(3,n.v.reps);assertEquals("a+5 b?3 c?0",n.rows());assertEquals(40,n.v.volume[0]);
        assertEquals("nothing is loaded by itself","[open]",n.motor());n.run(5000);assertEquals("[]",n.motor());assertEquals(r.v.sessionMs,n.v.sessionMs,1000);
        n.act(LiftIntent.Kind.RESUME);assertEquals("[load 2 50 after 3]",n.motor());n.run(200);
        n.set(2);assertEquals("a+5 b+5 c?0",n.rows());assertEquals("[rep 2/4, rep 2/5, set 2 5]",n.log());
    }
    @Test public void reopenedInARestAndInANewTry() throws Exception {
        Rig r=new Rig(1,row("a","press",5,0),row("r",REST,0,60),row("b","press",5,0)).start();
        r.set(5);r.run(20000);r.act(LiftIntent.Kind.PAUSE);
        Rig n=new Rig(r.w,r.v.turns);n.s=LiftSession.restore(r.reopened(null,null),n.m,n,n);
        n.act(LiftIntent.Kind.RESUME);assertEquals("REST r",n.at());assertEquals(39900,n.left());
        r.act(LiftIntent.Kind.BACK);r.act(LiftIntent.Kind.BACK);assertEquals("a?0 r?0 b?0",r.rows());
        JSONObject o=new JSONObject(r.saved.toString()).put("workout",LiftJson.workout(r.w));
        assertEquals("the older try is what was saved",1,o.getJSONArray("turns").getJSONObject(0).getInt("id"));assertEquals(1,o.getInt("at"));
    }
    @Test public void foundAgainTheNextDay() throws Exception {
        Rig r=two();r.set(5);long last=r.wall();JSONObject o=r.reopened(null,null);
        Rig n=new Rig(r.w,r.v.turns);n.now=r.now+20*3600000L;
        n.s=LiftSession.restore(o,n.m,n,n);n.act(LiftIntent.Kind.FINISH);
        assertEquals("it ended with its last set",last,n.ended,200);
    }
    @Test public void savedStateStaysSmall() throws Exception {
        Rig r=two();r.set(5);
        assertFalse("reps have their own rows",r.saved.toString().contains("maxPower\":0,\"speedAt"));assertFalse(r.saved.has("workout"));
    }
    @Test public void aRestThatIsPausedCanBeMadeLongerOrShorter() throws Exception {
        Rig r=new Rig(1,row("a","press",5,0),row("r",REST,0,45),row("b","press",5,0)).start();
        r.set(5);r.run(9900);assertEquals(35000,r.left());
        r.act(LiftIntent.Kind.PAUSE);r.run(5000);assertEquals(35000,r.left());
        r.act(LiftIntent.Kind.ADD_REST,10);assertEquals(45000,r.left());r.act(LiftIntent.Kind.ADD_REST,-20);assertEquals(25000,r.left());
        r.act(LiftIntent.Kind.RESUME);assertEquals("REST r",r.at());assertEquals(25000,r.left());
        r.act(LiftIntent.Kind.PAUSE);r.act(LiftIntent.Kind.ADD_REST,-60);assertEquals("PAUSED r",r.at());assertEquals(1,r.left());
        r.act(LiftIntent.Kind.RESUME);r.run(100);assertEquals("READY b:0",r.at());assertEquals("[5 lb, 5 lb, 5 lb, load 3 50]",r.motor());
    }

    @Test public void navigationCannotReplaceEndWhileRacking() throws Exception {
        for(int people:new int[]{1,2})for(LiftIntent.Kind k:new LiftIntent.Kind[]{LiftIntent.Kind.NEXT,LiftIntent.Kind.BACK}) {
            Rig r=new Rig(people,row("a","press",5,0),row("b","bar",4,0)).start();
            r.lift(2,false);r.m.stuck=true;
            r.s.act(new LiftIntent(LiftIntent.Kind.LEAVE,LiftState.Who.WATCH,0,0,0,null));
            r.act(k);
            r.off();
            assertTrue(r.log.toString(),r.log.contains("finish 0 null"));
            assertEquals(2,r.v.turns.get(0).reps());
            if(people==1)assertEquals(Stage.FINISHED,r.v.stage);
            else assertTrue(r.v.gone[0]);
        }
    }

    @Test public void aWholePoundOfEccentricIsNotRounding() throws Exception {
        Rig r=new Rig(1,row("a","press",5,0,"eccentric",true)).start();
        assertEquals(10,r.m.spec.ecc);
        modes(r,0,0,LoadSpec.SPOT_OFF);
        assertEquals(0,r.v.turn.spec.ecc);
        assertFalse("the heavier setting is still proven",r.v.mayTurnOn);
        r.run(100);assertTrue(r.v.mayTurnOn);
        Rig bar=new Rig(1,row("a","bar",5,0,"eccentric",true)).start();
        assertEquals(15,bar.m.spec.ecc);
        bar.m.spec=bar.m.spec.held(MotorFixtures.echo(bar.m.spec));
        bar.m.tell();
        assertEquals(10,bar.m.spec.ecc);assertTrue(bar.v.mayTurnOn);
    }

    @Test public void reopeningAPartialSetAndRackingEmptyKeepsTheFirstRepTime() throws Exception {
        Rig r=two();
        r.lift(2,false);
        long first=r.m.done.get(0).beginWallMs;
        Rig n=new Rig(r.w,r.v.turns);n.now=r.now+60000;
        n.s=LiftSession.restore(r.reopened(r.v.turn,r.m.done),n.m,n,n);
        n.act(LiftIntent.Kind.RESUME);n.run(500);
        n.lift(0,true);n.act(LiftIntent.Kind.NEXT);
        assertTrue(n.v.turns.get(0).beganWallMs<=first);
        assertEquals(2,n.v.turns.get(0).reps());
    }

    @Test public void firstDialAlreadyBelongsToSomeoneBeforeTheFirstPull() throws Exception {
        for(LiftIntent.Kind k:new LiftIntent.Kind[]{LiftIntent.Kind.NEXT,LiftIntent.Kind.JUMP}) {
            Rig r=new Rig(2,row("a","press",5,0),row("b","bar",5,0)).start();
            r.s.suggested(2,60);
            assertTrue(r.v.mayTurnOn);
            r.act(k,2);r.run(300);
            assertEquals("a press meant for the first person",50,r.m.spec.base);
            assertEquals(Stage.HANDOVER,r.v.stage);
            Rig n=new Rig(r.w,r.v.turns);
            n.s=LiftSession.restore(r.reopened(null,null),n.m,n,n);
            n.act(LiftIntent.Kind.RESUME);n.run(300);
            assertEquals(Stage.HANDOVER,n.v.stage);
            n.run(5100);assertEquals(600,n.m.spec.base);assertTrue(n.v.mayTurnOn);
        }
    }

    @Test public void startNowDoesNotEndTheExerciseWhileRedrawWaits() throws Exception {
        Rig r=new Rig(1,row("a","plank",0,30),row("b","press",5,0)).start();
        r.run(9400);
        LiftView shown=r.v;
        assertEquals(Stage.GET_READY,shown.stage);
        r.run(100);assertEquals(Stage.CLOCK,r.v.stage);
        r.s.act(new LiftIntent(LiftIntent.Kind.SKIP_REST,LiftState.Who.SCREEN,-1,shown.token,0,shown.stage));
        assertEquals(Stage.CLOCK,r.v.stage);
        assertEquals(30000,r.left());
    }

    @Test public void skipCannotBecomeFinishWhenThePartnerLeavesBetweenFrames() throws Exception {
        Rig r=new Rig(2,row("a","press",5,0)).start();
        LiftMenu.Words menu=LiftMenu.Words.of(r.v);
        int token=r.v.token;
        assertEquals("Skip Set",menu.next);
        r.s.act(new LiftIntent(LiftIntent.Kind.LEAVE,LiftState.Who.WATCH,1,0,0,null));
        assertEquals(token,r.v.token);
        assertTrue(LiftMenu.Words.of(r.v).finishes);
        assertFalse(menu.targets(token,r.v));
        assertTrue(LiftMenu.Words.of(r.v).targets(token,r.v));
        r=two();r.act(LiftIntent.Kind.PAUSE);
        LiftView shown=r.v;
        r.run(1000);assertTrue(LiftPause.targets(shown,r.v));
        r.act(LiftIntent.Kind.NEXT);assertFalse(LiftPause.targets(shown,r.v));
    }

    @Test public void killAtJoinDoesNotRestartAClosedRest() throws Exception {
        for(int wait:new int[]{0,2000}) {
            Rig r=new Rig(1,row("a","press",5,0),row("r",REST,0,30),row("b","press",5,0)).start();
            r.set(5);r.run(wait);
            r.s.act(new LiftIntent(LiftIntent.Kind.JOIN,LiftState.Who.SCREEN,-1,0,0,member("u9")));
            r.saved=r.joinState;
            Rig n=new Rig(r.w,r.v.turns);
            n.s=LiftSession.restore(r.reopened(null,null),n.m,n,n);
            n.act(LiftIntent.Kind.RESUME);
            assertEquals("READY b:0",n.at());
        }
    }

    @Test public void killDuringFloorRetryDoesNotAppendTimeToTheSavedSet() throws Exception {
        Rig r=new Rig(1,row("a","plank",0,30),row("b","press",5,0)).start();
        r.run(41000);
        LiftTurn first=r.v.turns.get(0);
        assertEquals(1,first.parts.size());
        r.act(LiftIntent.Kind.BACK);r.act(LiftIntent.Kind.BACK);
        r.run(11000);assertEquals(Stage.CLOCK,r.v.stage);
        JSONObject cut=r.reopened(null,null);
        Rig n=new Rig(r.w,r.v.turns);
        n.s=LiftSession.restore(cut,n.m,n,n);
        n.act(LiftIntent.Kind.RESUME);n.run(41000);
        assertEquals(1,n.v.turns.get(0).parts.size());
        assertEquals("b",n.v.turn.setId);
    }

    @Test public void replacingTheMovementKeepsTheCurrentPartnerAndSide() throws Exception {
        for(boolean both:new boolean[]{false,true}) {
            Rig r=new Rig(2,row("a",both?"row":"press",5,0)).start();
            r.act(LiftIntent.Kind.NEXT);
            if(both){r.act(LiftIntent.Kind.NEXT);r.act(LiftIntent.Kind.NEXT);}
            r.run(300);
            assertEquals(1,r.v.lifter);
            assertEquals(Stage.HANDOVER,r.v.stage);
            LiftTurn from=LiftSheet.Row.of(r.v).get(0).open;
            LiftIntent change=swap(from.id,"bar");
            if(both) {
                LiftPlan.Swap s=(LiftPlan.Swap)change.data;
                s.movement=new JSONObject(s.movement.toString()).put("isTwoSided",true);
            }
            r.s.act(change);
            r.run(6000);
            assertEquals(1,r.v.lifter);
            assertEquals(both?1:-1,r.v.turn.side);
        }
    }

    @Test public void partialRepsCannotRestoreAnOlderHeavierSetting() throws Exception {
        Rig r=two();r.act(LiftIntent.Kind.SET_WEIGHT,600);r.run(1500);
        r.act(LiftIntent.Kind.PAUSE);r.run(500);r.act(LiftIntent.Kind.RESUME);r.run(100);
        r.act(LiftIntent.Kind.SET_WEIGHT,100);r.run(100);
        r.m.weightOn();
        // Reps are delivered together before the next main-loop clock tick.
        r.now+=1400;r.m.rep();r.now+=1400;r.m.rep();
        Rig n=new Rig(r.w,r.v.turns);n.now=r.now+1000;
        n.s=LiftSession.restore(r.reopened(r.v.turn,r.m.done),n.m,n,n);
        assertEquals(2,n.v.reps);
        assertEquals(100,n.v.turn.parts.get(0).spec.base);
        n.act(LiftIntent.Kind.RESUME);n.run(500);
        assertEquals(100,n.m.spec.base);
    }
}
