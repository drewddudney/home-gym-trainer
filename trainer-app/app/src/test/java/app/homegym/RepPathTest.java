package app.homegym;

import java.util.*;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

/** Drive each cable separately. One full repetition is a trip between the same two
 *  positions and back. The first two establish the range before any half pulls. */
public class RepPathTest {
    @Test public void cables() throws Exception {
        for(int seed=0;seed<Integer.getInteger("rep.walks",100);seed++) {
            try{new Set(seed).lift();}
            catch(Throwable e){throw new AssertionError("seed "+seed,e);}
        }
    }
    private static final class Set {
        final LoadSpec load=new LoadSpec(300,0,0,0,0);
        final JSONObject body=MotorFixtures.body(load,false,10);
        final JSONObject packet=new JSONObject().put("body",body);
        final Random x;
        final int style,n;
        final boolean both,low;
        final double length;
        final RepCounter counter;
        final List<RepResult> taken=new ArrayList<>();
        long ms=10000;
        int pulls,full;
        Set(int seed) throws Exception {
            x=new Random(seed);
            style=seed%4;both=style==0 || style==3;
            low=style==2 || seed%8<4;
            length=18+x.nextDouble()*9;n=3+x.nextInt(6);
            counter=new RepCounter(new RepRules(low,both,style==2,true,false,style==3,n),load,0);
        }
        void point(double part,double speed,boolean rack) throws Exception {
            ms+=20;
            if(!rack && x.nextInt(40)==0)return;
            double moving=6+length*part,left,right;
            if(both)left=right=moving;
            else if(style==2 && pulls%2!=0){left=6;right=moving;}
            else {left=moving;right=style==2?6:0;}
            left+=.02*(x.nextDouble()-.5);right+=.02*(x.nextDouble()-.5);
            body.put("is_racked",rack).put("position_cable_left_in",left).put("position_cable_right_in",right)
                    .put("position_motor_in",left+right).put("speed_motor_ips",speed*(both?2:1)+x.nextDouble()-.5);
            RepCounter.Step step=counter.sample(MotorSample.parse(packet.put("timestamp-mcb",ms),ms+5),ms+5);
            if(rack)assertEquals(RepCounter.Step.OVER_RACKED,step);
            else assertTrue(step==RepCounter.Step.NOTHING || step==RepCounter.Step.BEGAN);
            if(counter.reps()>taken.size())taken.addAll(counter.take());
            assertTrue(counter.reps()<=full);
        }
        void rest(double at,int frames) throws Exception {for(int i=0;i<frames;i++)point(at,0,false);}
        void sweep(double from,double to) throws Exception {
            if(pulls>=2 && Math.abs(to-from)==1 && x.nextInt(5)==0){
                move(from,.5,30);rest(.5,10+x.nextInt(80));move(.5,to,30);
            } else move(from,to,36+x.nextInt(30));
        }
        void move(double from,double to,int frames) throws Exception {
            for(int i=1;i<=frames;i++) {
                double angle=Math.PI*i/frames;
                point(from+(to-from)*(.5-.5*Math.cos(angle)),(to-from)*length*Math.PI*25/frames*Math.sin(angle),false);
            }
        }
        void lift() throws Exception {
            int start=low?0:1;
            rest(start,20);
            for(int i=0;i<n;i++) {
                boolean half=i>=2 && i<n-1 && x.nextInt(4)==0;
                double far=half?.5:1-start;
                if(!half)full++;
                sweep(start,far);rest(far,x.nextInt(25));sweep(far,start);rest(start,x.nextInt(25));
                pulls++;
            }
            point(start,0,true);
            SetResult set=counter.end(SetResult.End.WEIGHT_OFF,ms+5);
            taken.addAll(counter.take());
            assertEquals(full,counter.reps());assertEquals(full,taken.size());assertEquals(set.reps,taken);
            for(int i=0;i<full;i++){
                RepResult r=taken.get(i);
                assertEquals(i+1,r.number);
                if(i>0)assertTrue(taken.get(i-1).endMs<=r.beginMs);
            }
        }
    }
}
