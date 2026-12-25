package app.homegym;

import java.util.*;
import app.homegym.LiftIntent.Kind;
import app.homegym.LiftView.Stage;
import org.junit.Test;
import static app.homegym.LiftPlanTest.row;
import static app.homegym.WatchPackets.*;
import static org.junit.Assert.*;

/** Real wrist packets through both queues and the session. As on the two-person table,
 *  lifter zero wears watch one. Keep the actual notification beside each press. */
public class WatchPathTest {
    private final Map<String,Integer> counts=new TreeMap<>(),quick=new TreeMap<>();
    @Test public void twoWatches() throws Exception {
        for(int seed=0;seed<Integer.getInteger("watch.walks",80);seed++){
            try{new Room(seed).walk();}
            catch(Throwable t){throw new AssertionError("seed "+seed,t);}
            finally{Records.forget();}
        }
        if(System.getProperty("watch.walks")!=null)System.out.println(counts+" quick "+quick);
    }
    @Test public void anUndisplayedSpringLevelCannotGetAStartProof() throws Exception {
        WatchDeskTest.Table t=new WatchDeskTest.Table(2,row("s","spring",6,0));
        t.r.act(Kind.SET_WEIGHT,60);t.r.run(3000);
        assertTrue(t.r.v.mayTurnOn && t.r.m.spec.isSpring());
        assertFalse(t.live().known);assertEquals(0,t.live().eligible);
    }

    private class Room extends WatchHubTest.World implements WatchRadio {
        final Random x;
        final WatchDeskTest.Table table=new WatchDeskTest.Table(2,row("a","press",3,0),row("b","bar",4,0),row("c","row",3,0));
        final LiftSessionTest.Rig r=table.r;
        final WatchHub hub=new WatchHub(this,this);
        final String[] ids={"0","1"};
        final byte[][] display=new byte[2][],old=new byte[2][];
        final int[] links=new int[2];
        final long[] last=new long[2];
        final Map<byte[],Long> issued=new IdentityHashMap<>();
        final Set<byte[]> used=new HashSet<>();
        final Map<Integer,Press> requests=new HashMap<>();
        int serial,stop;
        long mainAt,radioAt;
        Press incoming;
        Live sent;
        Room(int seed) throws Exception {x=new Random(seed);now=r.now;}
        int lag(){return x.nextInt(20)==0?x.nextInt(3100):x.nextInt(65);}
        void radio(Runnable job){radioAt=Math.max(radioAt,now+lag());later(job,radioAt-now);}
        void main(Runnable job){mainAt=Math.max(mainAt,now+lag());later(()->{r.now=now;job.run();show();},mainAt-now);}
        void show() {
            Live live=table.live();
            if(live.same(sent))return;
            sent=live;radio(()->hub.show(live));
        }
        void join(int i) {
            String id=ids[i];
            hub.connected(id,0);
            hub.subscribed(id,0,LIVE_OUT,new byte[]{1,0},false);
            hub.write(id,0,HELLO_IN,new byte[]{7,(byte)i,0},false);
            hub.write(id,0,HELLO_IN,new byte[]{8,1,(byte)i},false);
        }
        @Override public Current current(String id) {
            int i=Integer.parseInt(id),link=links[i],at=stop;
            return ()->link==links[i] && at==stop;
        }
        @Override public boolean tell(String id,int digit,byte[] b) {
            int i=Integer.parseInt(id);
            if(digit==LIVE_OUT){display[i]=b;if(b[0]==9){old[i]=b;issued.put(b,now);}}
            later(hub::sent,12);
            return true;
        }
        @Override public void answer(String id,int request,int status,int offset,byte[] b) {
            Press p=requests.get(request);
            assertFalse(p.answered);p.answered=true;
            if(status!=WatchPackets.OK && p.reason==null)p.reason=p.shown==null || p.shown[0]!=9?"no offer":"invalid offer";
        }
        @Override public void command(Command c,WatchHub.Answer answer) {
            Press p=incoming;
            main(()->{
                boolean here=r.v.stage!=Stage.FINISHED && !r.v.gone[1-c.wearer];
                if(!answer.begin(table.desk.generation(),table.desk.sessionId())) {
                    p.reason=links[c.wearer]!=p.link?"link":now-p.at>=WatchHub.LATE_MS?"timeout":c.on()?"invalid offer":"changed";
                    assertFalse("lost stop "+c.what,here && c.cancelsOn());
                    return;
                }
                boolean on=r.m.on,canEdit=r.v.mayChangeWeight;
                int g=table.desk.generation();
                int lifter=r.v.lifter,weight=r.v.weight;
                boolean handing=r.v.stage==Stage.HANDOVER;
                int before=table.wishes.size();
                int result=table.desk.run(c,table,k->false,now);
                if(here && c.cancelsOn()) {
                    assertEquals(WatchPackets.OK,result);assertTrue(table.wishes.size()>before);
                    if(c.what!=END || lifter==1-c.wearer)assertFalse(r.m.on);
                }
                if(!on && r.m.on) {
                    assertTrue(c.on());assertEquals(9,p.shown[0]);assertEquals(1-c.wearer,lifter);
                    assertEquals(weight,5*((p.shown[4]&255)+256*(p.shown[5]&255)));
                    assertEquals(p.link,links[c.wearer]);assertEquals(p.stops,stop);
                    assertEquals(g&255,p.shown[10]&255);
                    assertTrue(used.add(p.shown) && now-issued.get(p.shown)<WatchHub.LATE_MS);
                }
                if(result==WatchPackets.OK && (c.what==NEXT || c.what==BACK && !handing || c.what==SET_WEIGHT))
                    assertEquals("crossed sets "+c.what,1-c.wearer,lifter);
                p.reason=result==WatchPackets.OK?(c.on()?"started":"ok"):result==NO_WORKOUT?"away":result==PARTNERS_SET?"partner":
                        result==FAILED?"trouble":c.on()?"settle":!canEdit?"locked":"covered or changed aim";
                radio(()->answer.send(result));
            });
        }
        class Press {
            final int stops=stop,link;
            final boolean fast;
            final long at=now;
            final byte[] shown;
            boolean answered;
            String reason;
            Press(int i,int what) {
                fast=now-last[i]<=WatchHub.LIVE_MS;last[i]=now;
                link=links[i];shown=x.nextInt(5)==0?old[i]:display[i];
                byte[] b={4,(byte)what,(byte)i,(byte)(what==SET_WEIGHT?20+x.nextInt(130):0),0};
                if(what==0){
                    b=new byte[]{10,1,(byte)i,0,0,0,0,0,0,0,0,0,0};
                    if(shown!=null && shown[0]==9)System.arraycopy(shown,10,b,3,10);
                }
                byte[] data=b;
                if(WatchPackets.command(b).cancelsOn())stop++;
                int id=++serial;requests.put(id,this);
                radio(()->{incoming=this;hub.write(ids[i],id,COMMAND_IN,data,true,at);});
            }
        }
        void walk() {
            hub.ready();hub.show(sent=table.live());join(0);join(1);run(300);
            int[] wishes={0,0,0,WEIGHT,PAUSE,RESUME,SET_WEIGHT,SET_WEIGHT,NEXT,BACK,END};
            for(int n=0;n<30 && r.v.stage!=Stage.FINISHED;n++){
                int i=x.nextBoolean() && r.v.lifter>=0?1-r.v.lifter:x.nextInt(2);
                switch(x.nextInt(13)) {
                    case 0:links[i]++;radio(()->{hub.disconnected(ids[i],8);join(i);});break;
                    case 1:main(()->{if(r.v.mayTurnOn)r.m.weightOn();else if(r.m.on)r.m.rep();});break;
                    case 2:main(()->r.s.act(LiftIntent.screen(x.nextBoolean()?Kind.STEP_WEIGHT:Kind.NEXT,1)));break;
                    case 3:main(()->table.desk.cover(x.nextBoolean()));break;
                    default:new Press(i,wishes[x.nextInt(n<10?10:11)]);
                }
                main(()->{r.m.step();r.s.tick();});
                run(x.nextInt(x.nextInt(5)==0?3900:180));
            }
            run(11000);
            for(Press p:requests.values()) {
                assertNotNull("unfinished",p.reason);
                counts.merge(p.reason,1,Integer::sum);
                if(p.fast)quick.merge(p.reason,1,Integer::sum);
            }
        }
        @Override public void open(Ear ear){}
        @Override public void close(){}
        @Override public void advertise(boolean quick){later(()->hub.advertising(0),10);}
        @Override public void silence(){}
        @Override public void hangUp(String id){}
        @Override public boolean hold(String id){return true;}
        @Override public void patience(String id,Request r){r.done(ASKED);}
    }
}
