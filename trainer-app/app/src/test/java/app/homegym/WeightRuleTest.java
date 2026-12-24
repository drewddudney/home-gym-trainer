package app.homegym;

import org.json.JSONArray;
import org.junit.Test;
import static org.junit.Assert.*;

public class WeightRuleTest {
    private static final Modes PLAIN=new Modes(0,0,0,0,2);
    private static String text(LoadSpec s) throws Exception {return s.base/10.0+" "+s.ecc/10.0+" "+s.rom/10.0;}

    /** The setting is the one whose whole set is worth the suggestion. The other version tries every weight. */
    @Test public void theBestSettingForASuggestion() throws Exception {
        JSONArray rows=TestData.read("weights.json").getJSONArray("weights");
        assertEquals(240,rows.length());
        for(int i=0;i<rows.length();i++) {
            JSONArray r=rows.getJSONArray(i);
            double flex=r.getDouble(5);
            LoadSpec s=WeightRule.spec(r.getDouble(0),r.getInt(1),new Modes(r.getDouble(3),r.getDouble(4),flex,flex>0?2:0,0),r.getBoolean(2),1000);
            assertEquals("case "+i+" "+r,r.getDouble(6)+" "+r.getDouble(7)+" "+r.getDouble(8),text(s));
        }
    }
    /** Every weight, rep goal, mode and cap: allowed by the board, under the cap, close to the wish. */
    @Test public void neverAboveTheCap() throws Exception {
        Modes[] modes={PLAIN,new Modes(.25,0,0,0,1),new Modes(0,.25,0,0,4),new Modes(0,0,.25,3,2),new Modes(.25,.25,0,0,2),new Modes(.6,1,0,0,0)};
        for(Modes m:modes)for(boolean bar:new boolean[]{false,true})for(int cap:new int[]{0,50,55,100,250,1000,4000})
            for(int reps:new int[]{0,1,2,3,8,30})for(double t=.5;t<=140;t+=.5) {
                LoadSpec s=WeightRule.spec(t,reps,m,bar,cap);
                int most=Math.min(Math.max(cap,50),1000);
                assertTrue(s.peak()<=most);
                assertTrue(bar || s.base%10==0 && s.ecc%10==0 && s.rom%10==0);
                assertEquals(m.spotter,s.spotter);
                if(s.rom>0 && m.flex>0)assertEquals(m.curve,s.romMode);
                else assertEquals(0,s.romMode);
                if(t>=8 && s.peak()<most-30)assertEquals(m+" "+t+" "+reps,t,WeightRule.total(s,reps),bar?.5:1);
            }
    }
    @Test public void dialStepsKeepTheShares() throws Exception {
        Modes chains=new Modes(0,.25,0,0,2),ecc=new Modes(.25,0,0,0,2);
        LoadSpec s=WeightRule.spec(41,8,chains,false,1000);
        assertEquals("38.0 0.0 10.0",text(s));
        assertEquals("39.0 0.0 10.0",text(WeightRule.step(s,chains,false,1,1000)));
        assertEquals("36.0 0.0 9.0",text(WeightRule.step(s,chains,false,-2,1000)));
        LoadSpec bar=WeightRule.spec(57,8,ecc,true,1000);
        assertEquals("54.0 13.5 0.0",text(bar));
        assertEquals("54.5 13.5 0.0",text(WeightRule.step(bar,ecc,true,1,1000)));
        for(int i=0;i<60;i++)bar=WeightRule.step(bar,ecc,true,-1,1000);
        for(int i=0;i<60;i++)bar=WeightRule.step(bar,ecc,true,1,1000);
        assertEquals("the eccentric share does not drift","54.0 13.5 0.0",text(bar));
        LoadSpec low=WeightRule.step(LoadSpec.NEUTRAL,PLAIN,false,-5,1000);
        assertEquals(50,low.base);
        assertEquals(1000,WeightRule.step(low,PLAIN,false,500,1000).base);
        assertEquals(50,WeightRule.step(low,PLAIN,false,500,50).peak());
        assertEquals("extras give way to the cap","97.0 0.0 3.0",text(WeightRule.at(970,chains,false,1000)));
    }
    @Test public void noHistoryIsFivePounds() throws Exception {
        assertEquals("5.0 0.0 0.0",text(WeightRule.spec(-1,10,PLAIN,false,1000)));
        assertEquals("5.0 0.0 0.0",text(WeightRule.spec(-1,10,PLAIN,true,1000)));
    }
    @Test public void timedRowsCountAsReps() throws Exception {
        assertEquals(8,WeightRule.repsFor(8,30));
        assertEquals(9,WeightRule.repsFor(0,30));
        assertEquals(6,WeightRule.repsFor(0,20));
        assertEquals(0,WeightRule.repsFor(0,0));
    }
}
