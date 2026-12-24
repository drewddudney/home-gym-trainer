package app.homegym;

import java.util.Random;
import org.junit.Test;
import static org.junit.Assert.*;

/** The board can switch between its last reading and the death notification. The guard has
 *  a clock, a separate connection and no knowledge of when the switch actually happened. */
public class GuardPathTest {
    @Test public void deathsAndStalls() {
        for(int seed=0;seed<Integer.getInteger("guard.walks",150);seed++)walk(seed);
    }
    private static void walk(int seed) {
        Random x=new Random(seed);
        LoadTurnTest.Rig r=new LoadTurnTest.Rig(x);
        GuardPolicy g=new GuardPolicy();
        g.start(false,false,true,true,r.now);
        g.connected();g.link(1);g.open(1,false,r.now);
        long[] wire=new long[16];
        wire[GuardWire.EPOCH]=1;
        r.loaded=x.nextBoolean()?LoadSpec.spring(5,true):new LoadSpec(300,0,0,0,0);
        wire[GuardWire.BASE]=r.loaded.peak();wire[GuardWire.SPEC]=r.loaded.packed();
        wire[GuardWire.ALLOW]=wire[GuardWire.TOKEN]=1;
        int stop=800+10*x.nextInt(180),death=x.nextInt(3),gap=x.nextInt(4),hang=x.nextInt(5001);
        int drops=x.nextInt(3),rack=0,delay=x.nextInt(90)+1;
        int back=stop+(gap==0?0:hang),first=0;
        for(int t=0;t<=back+2600;t+=10,r.board+=10,r.now+=10) {
            if(t<stop || death==2)wire[GuardWire.WORK_MS]=r.now-r.now%75;
            if(t<stop || death==1)wire[GuardWire.UI_MS]=r.now-r.now%100;
            if(t>400 && t<stop && x.nextInt(75)==0)r.press(r.racked);
            if(t==stop) {
                assertTrue(g.armed());
                r.press(true);
                if(death==0)g.appGone(1,r.now);
                if(gap==2)g.link(0);
            }
            if(gap==2 && t>=back)g.link(1);
            if(rack!=0 && t>=rack){r.rack(true);rack=0;}
            g.app(wire,r.now);
            if(t%20==0 && (t<stop || t>=back) && x.nextInt(12)!=0) {
                MotorSample s=MotorFixtures.sample(r.loaded,r.racked,r.board,r.now);
                g.sample(s);
                if(x.nextBoolean())g.sample(s);
                if(x.nextInt(20)==0)g.echo(r.loaded.packed(),r.now);
            } else if(t%50!=0)continue;
            if(g.tick(r.now)) {
                assertTrue("healthy "+seed,t>=stop);
                if(first==0)first=t;
                if(drops-->0 || gap>=2 && t<back)continue;
                if(rack==0)rack=t+delay;
            }
            if(t<stop && g.mayArm(r.now))g.arm(1,r.now);
            if(t>=stop+1800 && first==0)fail("blind "+seed+" death "+death+" gap "+gap);
        }
        assertTrue("seed "+seed,r.racked && g.proven() && !g.racking());
    }
}
