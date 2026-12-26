package app.homegym;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import java.util.ArrayList;
import java.util.List;
import static org.junit.Assert.*;

public class RepCounterTest {
    private static final JSONArray MOTIONS=TestData.read("motions.json").optJSONArray("motions");
    private static final JSONObject RULES=TestData.read("rep_rules.json");

    static MotorSample sample(long ms,double at,double speed,double left,boolean racked,boolean docked,LoadSpec s,double total,double spotted) throws Exception {
        JSONObject b=new JSONObject().put("base_weight_applied_lbs",s.base/10.0).put("ecc_weight_applied_lbs",0).put("rom_weight_applied_lbs",0)
                .put("spotted_weight_applied_lbs",spotted).put("total_weight_applied_lbs",racked?5:total).put("motor_tension_lbs",racked?4.8:total)
                .put("position_motor_in",at).put("position_cable_left_in",left).put("position_cable_right_in",at-left).put("speed_motor_ips",speed)
                .put("is_racked",racked).put("is_grounded",docked).put("control_mode",s.isSpring()?26:10).put("spotter_mode",s.spotter).put("rom_weight_mode",s.romMode);
        return MotorSample.parse(new JSONObject().put("timestamp-mcb",ms).put("body",b),ms+7);
    }
    private static final class Run {
        final List<long[]> published=new ArrayList<>();
        final List<RepResult> taken=new ArrayList<>();
        SetResult set;
        RepCounter.Step over;
        long overMs;
    }
    private static double level(JSONObject g){return g.optDouble("spring",0);}
    /** One of the motions of motions.json: rows of time, position and speed. */
    private static Run run(JSONObject g,boolean rackAtEnd) throws Exception {
        double base=g.getDouble("base"),spring=level(g);
        LoadSpec spec=spring>0?LoadSpec.spring(4,true):new LoadSpec((int)Math.round(base*10),(int)Math.round(g.getDouble("ecc")*10),0,0,0);
        RepRules rules=new RepRules(g.getString("start").equals("low"),g.getInt("arms")==2,false,true,false,false,g.getInt("reps"));
        if(spring>0)rules=rules.with(new Springs.Rules(60,3));
        RepCounter n=new RepCounter(rules,spec,0);
        JSONArray rows=g.getJSONArray("rows"),spot=g.optJSONArray("spot");
        Run out=new Run();
        for(int i=0;i<rows.length();i++) {
            JSONArray r=rows.getJSONArray(i);
            long t=r.getLong(0);
            double at=r.getDouble(1),spotted=spot!=null && t>=spot.getLong(0)?spot.getDouble(1):0;
            int was=n.reps();
            RepCounter.Step s=n.sample(sample(t,at,r.getDouble(2),g.getInt("arms")==1?at:at/2,false,at==0,spec,base+spotted+spring/2*at,spotted),1_000_000+t);
            for(int k=was+1;k<=n.reps();k++)out.published.add(new long[]{k,t});
            out.taken.addAll(n.take());
            if(s==RepCounter.Step.OVER_DOCKED || s==RepCounter.Step.OVER_RACKED){out.over=s;out.overMs=t;break;}
        }
        if(rackAtEnd && out.over==null)n.sample(sample(g.getLong("rack_at"),0,0,0,true,false,spec,5,0),0);
        out.set=n.end(out.over==RepCounter.Step.OVER_DOCKED?SetResult.End.DOCKED:SetResult.End.WEIGHT_OFF,0);
        out.taken.addAll(n.take());
        return out;
    }

    /** What the hands did is what is counted and measured. */
    @Test public void everyMotionGivesItsReps() throws Exception {
        assertEquals(18,MOTIONS.length());
        for(int i=0;i<MOTIONS.length();i++) {
            JSONObject g=MOTIONS.getJSONObject(i);
            String name=g.getString("name");
            Run run=run(g,false);
            assertEquals(name,g.getInt("reps"),run.set.reps.size());
            assertEquals(name,run.set.reps,run.taken);
            assertEquals(name,g.has("over")?RepCounter.Step.OVER_DOCKED:null,run.over);
            if(g.has("over"))assertEquals(name,g.getDouble("over"),run.overMs,80);
            JSONArray each=g.optJSONArray("each");
            double volume=0;
            for(int k=0;each!=null && k<each.length();k++) {
                JSONObject w=each.getJSONObject(k);
                RepResult r=run.set.reps.get(k);
                String at=name+" rep "+(k+1);
                JSONArray up=w.getJSONArray("up"),down=w.getJSONArray("down");
                double way=w.getDouble("high")-w.getDouble("low"),spotted=g.has("spot") && up.getLong(0)>=g.getJSONArray("spot").getLong(0)?g.getJSONArray("spot").getDouble(1):0;
                assertEquals(at,k+1,r.number);
                assertEquals(at,w.getDouble("low"),r.low,.1);assertEquals(at,w.getDouble("high"),r.high,.01);assertEquals(at,way,r.range,.3);
                // The hands begin slowly: a way is seen some readings later, and where it ends is the last inch.
                assertEquals(at+" up",up.getLong(0),r.upFromMs,140);assertEquals(at+" at the top",up.getLong(1),r.upToMs,140);
                assertEquals(at+" down",down.getLong(0),r.downFromMs,140);assertEquals(at+" back",down.getLong(1),r.downToMs,140);
                assertEquals(at,Math.PI/2*way/((up.getLong(1)-up.getLong(0))/1000.),r.maxUp,.1);
                assertEquals(at,-Math.PI/2*way/((down.getLong(1)-down.getLong(0))/1000.),r.maxDown,.1);
                double middle=g.getDouble("base")+spotted+level(g)/2*(w.getDouble("low")+way/2);
                assertEquals(at,middle,r.averageWeight,.02*middle);assertEquals(at,middle*way,r.work,.03*middle*way);
                assertEquals(at,spotted,r.spotted,0);
                if(level(g)==0)assertEquals(at,RepCounter.volume(g.getDouble("base"),0,0,g.getDouble("ecc"),spotted,k+1,g.getInt("arms")),r.volume,1e-9);
                volume+=r.volume;
                // The first two are shown together, every other one within a second of its far end.
                JSONObject shown=each.getJSONObject(Math.max(k,1));
                long top=shown.getJSONArray("up").getLong(1);
                assertEquals(at,k+1,run.published.get(k)[0]);
                assertTrue(at+" shown at "+run.published.get(k)[1],run.published.get(k)[1]>=top-140 && run.published.get(k)[1]<=top+1000);
                assertEquals(1_000_000+r.beginMs,r.beginWallMs);
                assertTrue(r.tension.length>0 && r.tension.length<=32 && r.tension.length==r.power.length);
            }
            if(each!=null) {
                JSONObject w=each.getJSONObject(0);
                double low=w.getDouble("low"),high=w.getDouble("high");
                assertEquals(name,high-low,run.set.range,.5);
                // A spring goes by its time and not by its reps.
                double want=level(g)==0?volume:run.set.activeMs/1000./3*(g.getDouble("base")+level(g)/2*(low+high)/2);
                assertEquals(name,want,run.set.volume,level(g)==0?1e-9:.03*want);
            }
            // The rack itself ends the stretch at once and loses no rep.
            if(!g.has("over")) {
                run=run(g,true);
                assertEquals(name,g.getInt("reps"),run.set.reps.size());
                assertEquals(name,g.getLong("rack_at"),run.set.endMs);
            }
        }
    }
    /** Weight off in the middle of a set: a rep counts when its way up was done. */
    @Test public void weightOffInTheMiddle() throws Exception {
        JSONObject five=MOTIONS.getJSONObject(0);
        JSONObject last=five.getJSONArray("each").getJSONObject(4);
        long[] cuts={last.getJSONArray("up").getLong(0)+500,last.getJSONArray("up").getLong(1)+100};
        for(int i=0;i<2;i++) {
            JSONObject g=new JSONObject(five.toString());
            JSONArray rows=new JSONArray();
            for(int k=0;five.getJSONArray("rows").getJSONArray(k).getLong(0)<=cuts[i];k++)rows.put(five.getJSONArray("rows").getJSONArray(k));
            Run run=run(g.put("rows",rows).put("rack_at",cuts[i]+20),true);
            assertEquals("cut "+i,4+i,run.set.reps.size());
            assertEquals(cuts[i]+20,run.set.endMs);
        }
    }
    @Test public void noFalseRepsAtRestOrPickingUpTheHandles() throws Exception {
        RepCounter n=new RepCounter(new RepRules(true,true,false,true,false,false,8),LoadSpec.NEUTRAL,0);
        long t=0;
        for(int i=0;i<200;i++)assertEquals(RepCounter.Step.NOTHING,n.sample(sample(t+=20,.02*(i%9),4.5*(i%50==0?1:0),0,true,true,LoadSpec.NEUTRAL,5,0),t));
        assertEquals(0,n.reps());
        assertEquals(5,n.shown(),0);
        for(int i=0;i<100;i++)n.sample(sample(t+=20,30+Math.sin(i/5.0)*3,9*Math.cos(i/5.0),15,false,false,LoadSpec.NEUTRAL,5,0),t);
        assertEquals(0,n.reps());
        assertEquals(0,n.end(SetResult.End.WEIGHT_OFF,t).reps.size());
    }
    @Test public void oneBadReadingMakesNoRep() throws Exception {
        JSONObject g=MOTIONS.getJSONObject(0);
        LoadSpec s=new LoadSpec(200,0,0,0,0);
        RepCounter clean=new RepCounter(new RepRules(true,true,false,true,false,false,5),s,0),dirty=new RepCounter(new RepRules(true,true,false,true,false,false,5),s,0);
        JSONArray rows=g.getJSONArray("rows");
        for(int i=0;i<rows.length();i++) {
            JSONArray r=rows.getJSONArray(i);
            MotorSample good=sample(r.getLong(0),r.getDouble(1),r.getDouble(2),r.getDouble(1)/2,false,false,s,20,0);
            clean.sample(good,0);dirty.sample(good,0);
            if(i%40==25) {
                dirty.sample(good,0);                                                                   // the same board time twice
                dirty.sample(sample(r.getLong(0)+10,r.getDouble(1)+60,90,0,false,false,s,20,0),0);      // a jump
                dirty.sample(sample(r.getLong(0)+11,2000,0,0,false,false,s,20,0),0);                    // nonsense
            }
        }
        assertEquals(clean.reps(),dirty.reps());
        SetResult a=clean.end(SetResult.End.WEIGHT_OFF,0),b=dirty.end(SetResult.End.WEIGHT_OFF,0);
        assertEquals(a.volume,b.volume,0);
        assertEquals(a.maxPower,b.maxPower,1e-9);
    }
    @Test public void aSecondStretchGoesOnCounting() throws Exception {
        JSONObject g=MOTIONS.getJSONObject(0);
        LoadSpec s=new LoadSpec(200,50,0,0,0);
        RepCounter n=new RepCounter(new RepRules(true,true,false,true,false,false,10),s,5);
        assertEquals(5,n.reps());
        JSONArray rows=g.getJSONArray("rows");
        for(int i=0;i<rows.length();i++){JSONArray r=rows.getJSONArray(i);n.sample(sample(r.getLong(0),r.getDouble(1),r.getDouble(2),r.getDouble(1)/2,false,false,s,20,0),0);}
        assertEquals(10,n.reps());
        SetResult set=n.end(SetResult.End.WEIGHT_OFF,0);
        assertEquals(6,set.reps.get(0).number);
        assertEquals((20+2.5)*2,set.reps.get(0).volume,1e-9);
        assertEquals(RepCounter.oneRepMax(s,10,new RepRules(true,true,false,true,false,false,10)),set.oneRepMax,1e-9);
        assertEquals(-1,set.struggling,0);
    }

    @Test public void dockedHandlesEndTheSet() throws Exception {
        JSONArray all=RULES.getJSONArray("waits");
        assertEquals(72,all.length());
        for(int i=0;i<all.length();i++) {
            JSONObject v=all.getJSONObject(i);
            assertEquals(v.toString(),v.getDouble("ms"),RepCounter.patience(v.getInt("reps"),v.getInt("goal"),v.getDouble("interval"),v.getDouble("low")),1e-6);
        }
    }
    /** Weight on, and nobody uses it. */
    @Test public void weightThatNobodyUsesGoesOff() throws Exception {
        LoadSpec s=new LoadSpec(100,0,0,0,0);
        RepCounter n=new RepCounter(new RepRules(true,true,false,true,false,false,8),s,0);
        long t=0,on;
        for(int round=0;round<2;round++) {                 // off and on again: the time begins anew
            for(int i=0;i<3000;i++)assertEquals(RepCounter.Step.NOTHING,n.sample(sample(t+=20,0,0,0,true,true,s,5,0),t));
            for(int i=0;i<999;i++)assertEquals(RepCounter.Step.NOTHING,n.sample(sample(t+=20,0,0,0,false,true,s,10,0),t));
        }
        for(on=t;n.sample(sample(t+=20,0,0,0,false,true,s,10,0),t)!=RepCounter.Step.PARKED;)assertTrue(t-on<100);
        for(boolean counts:new boolean[]{true,false}) {     // out of the trainer, laid down or held still
            n=new RepCounter(new RepRules(true,true,false,counts,false,false,counts?8:0),s,0);
            on=t;
            assertEquals(RepCounter.Step.BEGAN,n.sample(sample(t+=20,20,0,10,false,false,s,10,0),t));
            for(int i=0;i<2500;i++)assertEquals(RepCounter.Step.NOTHING,n.sample(sample(t+=20,20+.4*Math.sin(i),.1,10,false,false,s,10,0),t));
            assertEquals("a pull of one arm",RepCounter.Step.NOTHING,n.sample(sample(t+=20,22,1,12,false,false,s,10,0),t));
            long moved=t;
            RepCounter.Step step=RepCounter.Step.NOTHING;
            while(step==RepCounter.Step.NOTHING && t-moved<400000)step=n.sample(sample(t+=20,22,0,12,false,false,s,10,0),t);
            assertEquals(RepCounter.Step.OVER_STILL,step);
            assertEquals(counts?RepCounter.STILL_MS:RepCounter.HOLD_MS,t-moved,100);
            assertEquals("over is over",RepCounter.Step.NOTHING,n.sample(sample(t+=20,30,5,15,false,false,s,10,0),t));
            assertEquals(t-20-on-20,n.end(SetResult.End.WEIGHT_OFF,t).activeMs);
        }
    }
    /** As recorded on the trainer: the right cable 41.85 in out and 30 s without a movement, then the board calls that place zero. */
    private static MotorSample out(long ms,double left,double right,boolean docked,double total) throws Exception {
        return sample(ms,left+right,0,left,false,docked,new LoadSpec(100,0,0,0,0),total,0);
    }
    @Test public void theTrainerLettingGoEndsTheStretch() throws Exception {
        LoadSpec s=new LoadSpec(100,0,0,0,0);
        for(boolean counts:new boolean[]{true,false}) {
            RepRules rules=new RepRules(true,true,false,counts,false,false,counts?8:0);
            RepCounter n=new RepCounter(rules,s,0);
            long t=0;
            assertEquals(RepCounter.Step.BEGAN,n.sample(out(t+=20,-3.69,41.85,false,10),t));
            for(int i=0;i<1500;i++)assertEquals(RepCounter.Step.NOTHING,n.sample(out(t+=20,-3.69,41.85,false,10),t));
            assertEquals(RepCounter.Step.OVER_LET_GO,n.sample(out(t+=20,0,0,true,10),t));
            assertEquals("over is over",RepCounter.Step.NOTHING,n.sample(out(t+=20,2,2,false,10),t));
            SetResult r=n.end(SetResult.End.WEIGHT_OFF,t);
            assertEquals("the hold counts up to there",30000,r.activeMs,20);assertEquals(0,r.reps.size());

            n=new RepCounter(rules,s,0);                    // a gap in the readings at that moment
            for(int i=0;i<1500;i++)n.sample(out(t+=20,20,20,false,10),t);
            assertEquals(RepCounter.Step.OVER_LET_GO,n.sample(out(t+=60,.4,-.2,true,10),t));

            n=new RepCounter(rules,s,0);                    // somebody lets go of the handles: 130 in/s
            for(int i=0;i<1500;i++)n.sample(out(t+=20,20,20,false,10),t);
            for(double at=20;at>0;at-=2.6)assertNotEquals(RepCounter.Step.OVER_LET_GO,n.sample(out(t+=20,at,at,false,10),t));
            assertNotEquals(RepCounter.Step.OVER_LET_GO,n.sample(out(t+=20,0,0,true,10),t));

            n=new RepCounter(rules,s,0);                    // one wrong reading in the middle of a set
            for(int i=0;i<500;i++)n.sample(out(t+=20,20,20,false,10),t);
            assertNotEquals(RepCounter.Step.OVER_LET_GO,n.sample(out(t+=20,0,0,true,10),t));

            n=new RepCounter(rules,s,0);                    // only one of the two
            for(int i=0;i<1500;i++)n.sample(out(t+=20,20,20,false,10),t);
            assertNotEquals(RepCounter.Step.OVER_LET_GO,n.sample(out(t+=20,0,20,false,10),t));
        }
    }
    @Test public void movementsWithoutRepsEndAfterOneSecond() throws Exception {
        RepCounter n=new RepCounter(new RepRules(true,true,false,false,false,false,0),LoadSpec.NEUTRAL,0);
        long t=0;
        assertEquals(RepCounter.Step.NOTHING,n.sample(sample(t+=20,0,0,0,false,true,LoadSpec.NEUTRAL,5,0),t));
        assertEquals("not docked and not racked",RepCounter.Step.BEGAN,n.sample(sample(t+=20,5,1,3,false,false,LoadSpec.NEUTRAL,5,0),t));
        for(int i=0;i<51;i++)assertEquals(RepCounter.Step.NOTHING,n.sample(sample(t+=20,0,0,0,false,true,LoadSpec.NEUTRAL,5,0),t));
        assertEquals(RepCounter.Step.OVER_DOCKED,n.sample(sample(t+=20,0,0,0,false,true,LoadSpec.NEUTRAL,5,0),t));
        SetResult s=n.end(SetResult.End.DOCKED,t);
        assertEquals(1040,s.activeMs);
        assertEquals(0,s.tensionMs);
    }

    @Test public void volumeScoresAndMaximum() throws Exception {
        JSONArray sets=RULES.getJSONArray("sets");
        int scores=0;
        for(int i=0;i<sets.length();i++) {
            JSONObject g=sets.getJSONObject(i);
            JSONArray rows=g.getJSONArray("reps");
            List<RepResult> list=new ArrayList<>();
            for(int k=0;k<rows.length();k++) {
                JSONObject r=rows.getJSONObject(k);
                String at="set "+i+" rep "+(k+1);
                assertEquals(at,r.getDouble("volume"),RepCounter.volume(g.getDouble("base"),g.getDouble("chains"),g.getDouble("flex"),g.getDouble("ecc"),r.getDouble("spotted"),k+1,g.getInt("arms")),1e-9);
                RepResult x=new RepResult();
                x.endMs=r.getLong("end");x.range=r.getDouble("range");x.maxUp=r.getDouble("speed");
                list.add(x);
                if(k<6)continue;
                SetResult s=new SetResult();
                RepCounter.score(list,s);
                assertEquals(at,r.getDouble("hard"),s.struggling,1e-9);assertEquals(at,r.getDouble("uneven"),s.inconsistent,1e-9);
                scores++;
            }
        }
        assertEquals(60,scores);
        JSONArray one=RULES.getJSONArray("singles");
        for(int i=0;i<one.length();i++) {
            JSONObject v=one.getJSONObject(i);
            LoadSpec s=new LoadSpec(v.getInt("base")*10,v.getInt("ecc")*10,(v.getInt("chains")+v.getInt("flex"))*10,v.getInt("flex")>0?2:0,0);
            assertEquals(v.toString(),v.getDouble("best"),RepCounter.oneRepMax(s,v.getInt("reps"),new RepRules(true,true,v.getBoolean("alternating"),true,false,v.getBoolean("bar"),0)),1e-6);
        }
    }
    @Test public void theScreenMovesBeforeTheFirstRep() throws Exception {
        JSONObject g=MOTIONS.getJSONObject(0);
        LoadSpec s=new LoadSpec(200,0,0,0,0);
        RepCounter n=new RepCounter(new RepRules(true,true,false,true,false,false,5),s,0);
        JSONArray rows=g.getJSONArray("rows");
        double range=0,power=0;
        for(int i=0;i<rows.length() && n.reps()==0;i++) {
            JSONArray r=rows.getJSONArray(i);
            n.sample(sample(r.getLong(0),r.getDouble(1),r.getDouble(2),r.getDouble(1)/2,false,false,s,Math.min(20,5+i*.35),0),0);
            range=Math.max(range,n.range());power=Math.max(power,n.power());
        }
        assertEquals(56,range,.5);
        assertEquals(69.1*20*RepCounter.WATTS,power,1);
        assertEquals(20,n.shown(),.3);
    }
    /** Pulls of these depths, 1 s up and 1 s down each, between low and high inches. */
    private static List<RepResult> pulls(double[][] ways) throws Exception {
        LoadSpec s=new LoadSpec(200,0,0,0,0);
        RepCounter n=new RepCounter(new RepRules(true,true,false,true,false,false,20),s,0);
        long t=0;
        double at=ways[0][0];
        for(int i=0;i<30;i++)n.sample(sample(t+=20,at,0,at/2,false,false,s,20,0),0);
        for(int i=0;i<ways.length;i++)for(int up=1;up>=0;up--) {
            double from=at,to=up==1?ways[i][1]:i+1<ways.length?ways[i+1][0]:ways[i][0];
            for(int k=1;k<=50;k++){at=from+(to-from)*(1-Math.cos(Math.PI*k/50))/2;n.sample(sample(t+=20,at,(to-from)*Math.PI/2*Math.sin(Math.PI*k/50),at/2,false,false,s,20,0),0);}
        }
        for(int i=0;i<30;i++)n.sample(sample(t+=20,at,0,at/2,false,false,s,20,0),0);
        return n.end(SetResult.End.WEIGHT_OFF,0).reps;
    }
    @Test public void aRepIsMeasuredAgainstTheMiddleOneOfTheOthers() throws Exception {
        List<RepResult> r=pulls(new double[][]{{10,33},{10,40},{10,40},{10,34},{10,40},{16,40},{16,46}});
        assertEquals(7,r.size());
        assertEquals("the first one is not compared",0,r.get(0).highInRange,0);
        assertEquals("nor is it anybody's measure",0,r.get(1).highInRange,0);
        assertEquals(0,r.get(2).highInRange,.01);
        assertEquals("6 of 30 inches short at the top",-.2,r.get(3).highInRange,.01);
        assertEquals(0,r.get(3).lowInRange,.01);
        assertEquals("the short one is not the measure for the next",0,r.get(4).highInRange,.01);
        assertEquals("6 inches short at the bottom",.2,r.get(5).lowInRange,.01);
        assertEquals(0,r.get(5).highInRange,.01);
        assertEquals("the same way, only further out",0,r.get(6).lowInRange,.01);
        assertEquals(0,r.get(6).highInRange,.01);
    }
}
