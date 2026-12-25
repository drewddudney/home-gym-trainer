package app.homegym;

import app.homegym.Model.Move;
import app.homegym.Model.Plan;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import static org.junit.Assert.*;

/** One number for one set: what the workout page says is what the dial begins with. */
public class StartWeightsTest {
    private static final String[] MODES={"","eccentric","chains","flex","burnout","dropSet"};
    private static List<JSONObject> bars() throws Exception {
        JSONArray a=TestData.read("bars.json").getJSONArray("bars");
        List<JSONObject> all=new ArrayList<>();
        for(int i=0;i<a.length();i++)all.add(a.getJSONObject(i).put("name","Move "+i));
        assertEquals(48,all.size());
        return all;
    }
    private static JSONObject handles() throws Exception {
        JSONObject o=new JSONObject(bars().get(0).toString()).put("id","handles");
        o.getJSONObject("onMachineInfo").put("accessory","Handles");
        return o;
    }
    /** Ten reps, half a minute, and a warm-up of 60 percent, the first two with this weight mode. */
    private static final class Case {
        final List<LiftTurn> turns;
        final Plan plan;
        Case(JSONObject movement,String mode) throws Exception {
            String id=movement.getString("id");
            Map<String,JSONObject> all=new HashMap<>();
            all.put(id,movement);
            JSONArray sets=new JSONArray();
            for(int i=0;i<3;i++) {
                JSONObject row=new JSONObject().put("id","set"+i).put("movementId",id).put("blockNumber",i+1).put("round",1).put("repetition",1).put("repetitionTotal",1)
                        .put(i==1?"prescribedDuration":"prescribedReps",i==1?30:10);
                if(i==2)row.put("weightPercentage",60).put("warmUp",true);else if(!mode.isEmpty())row.put(mode,true);
                sets.put(row);
            }
            Workout w=new Workout("s",new String[]{"a"},new String[]{"a"},new String[]{"Ann"},new String[]{"x"},new JSONObject(),"daily",0,true);
            turns=LiftPlan.read(new JSONObject().put("id","w").put("sets",sets),all,w);
            plan=new Plan("w","w","",0,"","daily","",new Move("A",1,10,0,id,""),new Move("A",1,8,0,id,"",30,0),new Move("A",1,10,0,id,"",0,0,60));
        }
        StartWeights page(double lb,int cap) throws Exception {
            StartWeights.Found f=new StartWeights.Found(3);
            LiftTurn[] first=StartWeights.steps(turns,plan);
            for(int s=0;s<3;s++){f.shapes[s]=new StartWeights.Shape(first[s]);f.totals[0][s]=lb;}
            StartWeights page=new StartWeights(plan,plan,new String[]{"a",""}).mode(true,cap);
            page.learn(f);
            return page;
        }
        /** Starts the workout from this page and compares every set. */
        void same(StartWeights page,boolean recovery,int cap,String what) {
            for(LiftTurn t:turns){t.spec=null;t.suggested=-1;t.changedByHand=false;}
            LiftFlow.asShown(turns,plan,page.totals(),page.edits(),recovery,cap);
            for(LiftTurn t:turns) {
                int step=t.setId.charAt(3)-'0',shown=page.weight(0,step,recovery);
                if(t.spec.base!=shown)fail(what+" "+t.setId+": page "+shown+", dial "+t.spec.base);
                String dial=t.rules.bar?LiftHud.pounds(t.spec.base*2)+" lb total":LiftHud.pounds(t.spec.base)+" lb";
                if(!dial.equals(page.text(step,shown)))fail(what+": page "+page.text(step,shown)+", dial "+dial);
                if(!t.changedByHand && !LiftWeights.spec(t,cap).equals(t.spec))fail(what+" "+t.setId+": the same answer of the server gives "+LiftWeights.spec(t,cap));
                if(t.spec.peak()>cap)fail(what+" over the limit");
            }
        }
    }

    @Test public void pageAndDialSayTheSameForEveryBarMovement() throws Exception {
        int seen=0;
        for(JSONObject m:bars())for(String mode:MODES) {
            Case c=new Case(m,mode);
            for(int half=10;half<=200;half++)for(int cap:new int[]{LoadSpec.MAX,250}) {
                StartWeights page=c.page(half/2.0,cap);
                String what=m.getString("id")+" "+mode+" "+half/2.0+" lb, limit "+cap;
                assertTrue(page.isBar(0));
                if(mode.isEmpty() && cap==LoadSpec.MAX)assertEquals(what,half+" lb total",page.text(0,page.weight(0,0,false)));
                c.same(page,false,cap,what);
                c.same(page,true,cap,what+" recovery");
                seen++;
            }
        }
        assertEquals(48*6*191*2,seen);
    }
    /** Where the server was asked and knows nothing, the dial starts at 5 lb. A page for reps by hand may still name the last time. */
    @Test public void whatTheServerDoesNotKnowStartsAtFivePounds() throws Exception {
        Case c=new Case(handles(),"");
        StartWeights page=c.page(0,LoadSpec.MAX);
        for(boolean answered:new boolean[]{false,true}) {
            StartWeights.Found f=new StartWeights.Found(3);
            LiftTurn[] first=StartWeights.steps(c.turns,c.plan);
            for(int s=0;s<3;s++){f.shapes[s]=new StartWeights.Shape(first[s]);f.last[0][s]=17;}
            if(answered)f.totals[0][1]=20;
            f.asked[0]=answered;
            page.learn(f);
            page.mode(true,LoadSpec.MAX);
            assertEquals(answered?StartWeights.NEEDED:170,page.weight(0,0,false));
            assertEquals(answered?200:170,page.weight(0,1,false));
            assertEquals(answered?StartWeights.NONE:StartWeights.LAST,page.where(0,0,page.weight(0,0,false)));
            for(LiftTurn t:c.turns){t.spec=null;t.suggested=-1;}
            LiftFlow.asShown(c.turns,c.plan,page.totals(),page.edits(),false,LoadSpec.MAX);
            assertEquals("the session makes 5 lb of it",answered,c.turns.get(0).spec==null && c.turns.get(0).suggested<0);
            page.mode(false,LoadSpec.MAX);assertEquals(170,page.weight(0,0,false));
        }
        page.mode(true,LoadSpec.MAX);page.edit(0,0,120);assertEquals(120,page.weight(0,0,false));assertEquals("",page.limit());
        page.mode(true,50);assertEquals(50,page.weight(0,0,false));assertEquals(50,page.step(0,50,1));assertEquals("Weight limit: 5 lb per arm.",page.limit());
        page.mode(false,50);assertEquals("nothing pulls when it is written down by hand","",page.limit());
        page.mode(true,LoadSpec.MAX);
        assertEquals("another partner: still nothing",StartWeights.NEEDED,new StartWeights(c.plan,c.plan,new String[]{"a","b"}).keep(page).mode(true,LoadSpec.MAX).weight(0,2,false));
    }
    @Test public void aWeightSetOnThePageIsTheWeightOfTheDial() throws Exception {
        for(JSONObject m:bars())for(String mode:MODES) {
            Case c=new Case(m,mode);
            StartWeights page=c.page(20,LoadSpec.MAX);
            for(int half=10;half<=200;half++) {
                String what=m.getString("id")+" "+mode+" set to "+half/2.0;
                for(int s=0;s<3;s++)page.edit(0,s,half*5);
                assertEquals(what,half*5,page.weight(0,0,false));
                assertEquals(what,half+" lb total",page.text(0,page.weight(0,0,false)));
                c.same(page,false,LoadSpec.MAX,what);
                c.same(page,true,LoadSpec.MAX,what+" recovery");
                assertEquals("one tap is one pound on the bar",Math.min(half+1,200)*5,page.step(0,half*5,1));
                assertEquals(Math.max(half-1,10)*5,page.step(0,half*5,-1));
            }
        }
    }
    @Test public void handlesStayWithWholePoundsPerArm() throws Exception {
        for(String mode:MODES) {
            Case c=new Case(handles(),mode);
            for(int half=10;half<=200;half++) {
                StartWeights page=c.page(half/2.0,LoadSpec.MAX);
                int shown=page.weight(0,0,false);
                assertEquals(0,shown%10);
                assertEquals(shown/10+" lb",page.text(0,shown));
                c.same(page,false,LoadSpec.MAX,mode+" "+half/2.0);
                c.same(page,true,LoadSpec.MAX,mode+" "+half/2.0+" recovery");
                assertEquals(Math.min(shown+10,1000),page.step(0,shown,1));
                assertEquals(Math.max(shown-10,50),page.step(0,shown,-1));
            }
        }
    }
    /** The set that showed 78 on the page and 79 on the dial, from the page through the workout to the last page. */
    @Test public void seventyNineStaysSeventyNine() throws Exception {
        Case c=new Case(bars().get(0),"");
        StartWeights page=c.page(39.5,LoadSpec.MAX);
        assertEquals("79 lb total",page.text(0,page.weight(0,0,false)));
        c.same(page,false,LoadSpec.MAX,"79");
        LiftView v=new LiftView();
        v.stage=LiftView.Stage.READY;v.turn=c.turns.get(0);v.token=1;v.weight=v.turn.spec.base*2;v.turns=c.turns;v.graph=new ArrayList<>();v.records=new ArrayList<>();
        assertEquals("lb total",LiftHud.Face.of(v,0).unit);
        assertEquals("79",LiftHud.pounds(v.weight));
        assertEquals("79",LiftHud.pounds(v.turn.spec.base*2));
    }
    @Test public void setsWrittenDownByHandKeepWholePounds() throws Exception {
        Case c=new Case(bars().get(0),"");
        StartWeights page=c.page(39.5,LoadSpec.MAX).mode(false,LoadSpec.MAX);
        assertEquals("80 lb total",page.text(0,page.weight(0,0,false)));
        assertArrayEquals(new int[]{40,40,40},page.pounds(0,false));
        assertArrayEquals("a warm-up stays",new int[]{32,32,40},page.pounds(0,true));
        assertEquals(410,page.step(0,400,1));
        page.edit(0,0,30);
        assertArrayEquals("under 5 lb, a hand weight",new int[]{3,40,40},page.pounds(0,false));
        assertEquals("the trainer gives at least 5",50,page.mode(true,LoadSpec.MAX).weight(0,0,false));
    }
    @Test public void changesOfThePageFollowTheirPersonAndMovement() throws Exception {
        Case c=new Case(bars().get(0),"");
        StartWeights page=c.page(39.5,LoadSpec.MAX);
        assertEquals("Suggested",page.where(0,0,395));
        page.edit(0,0,450);
        assertEquals("Manual",page.where(0,0,450));
        StartWeights pair=new StartWeights(c.plan,c.plan,new String[]{"b","a"}).mode(true,LoadSpec.MAX).keep(page);
        assertEquals("nobody knows a weight of the new person",StartWeights.NEEDED,pair.weight(0,0,false));
        assertEquals("Set weight",pair.text(0,StartWeights.NEEDED));
        assertEquals(450,pair.weight(1,0,false));
        Plan other=new Plan("w","w","",0,"","daily","",new Move("B",1,10,0,"else",""),c.plan.moves[1],c.plan.moves[2]);
        StartWeights swapped=new StartWeights(other,c.plan,new String[]{"a",""}).mode(true,LoadSpec.MAX).keep(page);
        assertEquals("another movement, another weight",StartWeights.NEEDED,swapped.weight(0,0,false));
        assertEquals(395,swapped.weight(0,1,false));
        assertEquals("back again",450,new StartWeights(c.plan,c.plan,new String[]{"a",""}).mode(true,LoadSpec.MAX).keep(swapped).weight(0,0,false));
        page.edit(0,0,395);
        assertEquals("the suggestion again",0,page.edits()[0][0]);
    }
}
