package app.homegym;

import app.homegym.LiftState.Phase;
import app.homegym.MotorLink.Engage;
import java.util.ArrayDeque;
import java.util.Random;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

/** Same board as LoadTurnTest. Add the two queues, the independent rack senders and a
 *  synchronous service call that can hold a sender while the board keeps moving. */
public class MotorPathTest {
    private static final LoadSpec A=new LoadSpec(300,0,0,0,0),B=new LoadSpec(600,0,0,0,0);
    @Test public void queues() {
        for(int seed=0;seed<Integer.getInteger("motor.walks",120);seed++) {
            try{new Board(seed).walk();}
            catch(Throwable t){throw new AssertionError("seed "+seed,t);}
        }
    }

    @Test public void silenceBetweenFaultAndFivePounds() {
        Random x=new Random(57555);
        LoadTurnTest.Rig r=new LoadTurnTest.Rig(x).neutral().ready(1,B);
        r.dropSettings=true;
        r.act(r.turn.fault("fault",false,r.now));
        r.run(300+x.nextInt(400));
        assertTrue(r.turn.offProven());
        r.readings=false;r.press(true);
        r.run(LoadTurn.FRESH_MS+100);
        assertTrue(r.racked);
        r.dropSettings=false;r.readings=true;r.run(800);
        assertEquals(LoadSpec.NEUTRAL,r.loaded);
    }

    @Test public void firstTurnBeforeTheNeutralEcho() {
        Random x=new Random(81);
        LoadTurnTest.Rig r=new LoadTurnTest.Rig(x);
        MotorLink.Feature tilt=new MotorLink.Feature(1,MotorMessages.tilt(true),MotorMessages.tilt(false));
        r.echoDelay=200+x.nextInt(100);
        r.turn.open();r.act(r.turn.link(1,r.now));r.run(300);
        r.phase(Phase.SETTING);
        r.act(r.turn.prepare(1,A,r.now));
        tilt.ask(true,true);assertNotNull(tilt.due(r.now)); // lost answer
        boolean ready=false;
        for(int i=0;i<50;i++) {
            r.run(75);
            if(!ready)ready=tilt.setup(r.turn.phase(),true);
            if(ready && tilt.due(r.now)!=null)tilt.heard(1,r.now);
        }
        r.phase(Phase.READY);
        assertTrue(tilt.confirmed());
    }

    @Test public void duplicateCannotConfirmASettingStillInTheQueue() {
        Random x=new Random(4131);
        LoadTurnTest.Rig r=new LoadTurnTest.Rig(x).neutral().ready(1,A);
        LoadSpec heavy=new LoadSpec(300,100,0,0,0);
        r.ready(2,heavy);
        r.hangTill=r.now+700;
        r.act(r.turn.prepare(3,A,r.now));
        r.run(20+x.nextInt(120));
        r.act(r.turn.echo(MotorFixtures.echo(A),r.now)); // another copy of the first reply
        r.run(100);
        assertEquals(heavy,r.loaded);assertFalse(r.turn.allow());
        r.run(1200);
        r.phase(Phase.READY);assertEquals(A,r.loaded);
    }

    private static class Board extends LoadTurnTest.Rig {
        final ArrayDeque<Runnable> send=new ArrayDeque<>(),held=new ArrayDeque<>();
        final MotorLink.Feature tilt=new MotorLink.Feature(1,MotorMessages.tilt(true),MotorMessages.tilt(false));
        final Random wire;
        Engage press,engage;
        boolean sending,wanted,down,bar,unlocked,clean=true;
        int threads,token;
        long since,bad,stop;
        LoadSpec target;
        Board(int seed){super(new Random(seed));wire=new Random(seed*37L);}
        // The service has taken a command. Delivery (or even a second delivery) can trail its reply.
        void board(Runnable job) {
            if(clean || wire.nextInt(8)!=0)job.run();
            else at(10+wire.nextInt(600),job);
            if(!clean && wire.nextInt(24)==0)at(10+wire.nextInt(600),job);
        }
        int delay(int max){return clean?5:5+random.nextInt(max);}
        boolean lose(){return !clean && random.nextInt(16)==0;}
        void service(Runnable job){if(now<hangTill)held.add(job);else job.run();}
        void queue(Runnable job) {
            send.add(job);
            if(!sending)next();
        }
        void next() {
            sending=!send.isEmpty();
            if(sending)at(delay(lose()?600:60),()->send.remove().run());
        }
        void fire() {
            wanted=true;
            if(threads>0 && (now-since<=500 || threads==4))return;
            launch();
        }
        void launch() {
            wanted=false;threads++;since=now;
            at(delay(35),()->service(()->{
                if(!down && !lose())board(()->rack(true));
                threads--;
                if(wanted)launch();
            }));
        }
        void echo(LoadSpec spec) {
            if(lose())return;
            Runnable r=()->service(()->act(turn.echo(MotorFixtures.echo(spec),now)));
            at(delay(lose()?900:30),r);
            if(lose())at(delay(400),r);
        }
        @Override void act(LoadTurn.Do d) {
            switch(d) {
                case RACK:
                    settings++;
                    if(engage!=null && engage.cancel())turn.engageLeft(false,now);
                    fire();
                    break;
                case SEND_SETTING:
                    assertTrue(turn.offProven());
                    int mine=++settings,which=turn.sending();
                    long queued=now;
                    LoadSpec spec=turn.want();
                    queue(()->{
                        if(!MotorLink.current(mine,settings,turn.last(),queued,now)){
                            at(5,()->turn.unsent(which));next();return;
                        }
                        turn.dispatch(which);
                        service(()->{
                            if(!down && !lose())board(()->{loaded=spec;echo(spec);});
                            at(5,()->turn.gone(which));next();
                        });
                    });
                    break;
                case ENGAGE:
                    Engage e=engage;
                    queue(()->{
                        boolean go=e.fresh(turn.last(),now,bar,tilt) && !unlocked;
                        if(!e.cancel()){next();return;}
                        if(go) {
                            assertTrue("unprotected send",!bar || tilt.confirmed());
                            assertEquals(token,turn.token());
                            assertEquals(target,turn.proven());
                        }
                        service(()->{
                            if(go && !down && !lose())board(()->rack(false));
                            at(5,()->act(turn.engageLeft(go,now)));next();
                        });
                    });
                    break;
                default:
            }
        }
        void on() {
            if(press!=null && !press.taken.get())return;
            Engage e=press=new Engage(now);
            int t=token;
            LoadSpec shown=turn.proven();
            at(delay(50),()->{
                if(unlocked || bar && !tilt.confirmed() || e.begin(turn,t,shown,now)!=LoadTurn.Do.ENGAGE){e.cancel();return;}
                engage=e;act(LoadTurn.Do.ENGAGE);
            });
        }
        void cancel() {
            if(press!=null && press.cancel() && press==engage)act(turn.engageLeft(false,now));
        }
        void prepare(LoadSpec s,boolean bar) {
            cancel();
            if(turn.phase()==Phase.FAULT || turn.phase()==Phase.LOST)return;
            this.bar=bar;tilt.ask(bar,false);tilt.heard(bar?1:0,now);
            target=s;act(turn.prepare(++token,s,now));
        }
        void read(long stamp,LoadSpec s,boolean off,boolean open) {
            if(down)return;
            try {
                MotorSample m=open?MotorSample.parse(new JSONObject().put("timestamp-mcb",stamp)
                        .put("body",MotorFixtures.body(s,off,1).put("is_cart_unlocked",true)),now):MotorFixtures.sample(s,off,stamp,now);
                act(turn.sample(m,now,bar && !tilt.confirmed()?"tilt":""));
                if(turn.last()!=m)return;
                if(!off && !turn.racking()) {
                    assertEquals(Phase.ON,turn.phase());assertEquals(token,turn.token());
                    assertEquals(target,s);assertEquals(s,turn.proven());
                }
            } catch(Exception ex){throw new AssertionError(ex);}
        }
        void capture(long stamp,LoadSpec spec,boolean off,boolean open) {
            Runnable r=()->service(()->read(stamp,spec,off,open));
            if(lose())at(delay(350),r);else r.run();
            if(lose())at(delay(120),r);
        }
        @Override void run(int ms) {
            for(long end=now+ms;now<end;) {
                now+=5;board+=5;
                if(now>=hangTill)while(!held.isEmpty())held.remove().run();
                deliver();
                if(!down && now%20==0 && !lose())capture(board,loaded,racked,unlocked);
                if(now%75==0)act(turn.tick(now));
                if(racked)stop=0;
                if(stop!=0 && now-stop>LoadTurn.ALARM_MS && !down && now>hangTill+500)fail("stop");
                if(racked || loaded.neutral() || down || now<hangTill || turn.phase()==Phase.ON
                        && turn.token()==token && loaded.equals(target) && loaded.equals(turn.proven()))bad=0;
                else if(bad==0)bad=now;
                else if(now-bad>LoadTurn.ALARM_MS)fail("wrong load");
            }
        }
        void walk() {
            neutral();prepare(A,true);run(800);
            clean=false;
            for(int i=0;i<36;i++) {
                switch(random.nextInt(22)) {
                    case 0:case 1:case 2:prepare(random.nextBoolean()?A:B,random.nextBoolean());break;
                    case 3:case 4:case 5:case 6:on();break;
                    case 7:case 8:case 9:
                        press(racked);
                        if(!lose())at(delay(60),()->service(()->act(turn.button(now))));
                        break;
                    case 10:case 11:cancel();act(turn.off(now));stop=now;break;
                    case 12:cancel();target=null;act(turn.neutral(now));stop=now;break;
                    case 13:act(turn.fault("fault",false,now));stop=now;break;
                    case 14:if(now>=hangTill)hangTill=now+random.nextInt(5001);break;
                    case 15:down=!down;act(turn.link(down?0:1,now));stop=now;break;
                    case 16:unlocked=!unlocked;break;
                    case 17:tilt.heard(tilt.confirmed()?3:1,now);break;
                    case 18:loaded=B;echo(B);break;
                    default:tap();
                }
                run(delay(random.nextBoolean()?60:550));
            }
            // Restore the service, drain every old job, then try the dial without closing or reopening.
            if(down)stop=now;
            clean=true;unlocked=down=false;act(turn.link(1,now));
            run((int)Math.max(0,hangTill-now)+4000);
            assertFalse("still busy",turn.busy());
            assertTrue("did not settle",turn.phase()==Phase.READY || turn.phase()==Phase.ON
                    || turn.phase()==Phase.NEUTRAL || turn.phase()==Phase.FAULT);
            if(racked && turn.phase()==Phase.READY) {
                assertFalse(turn.late(now));assertTrue(turn.rested(now));assertEquals(target,loaded);
            }
            cancel();act(turn.off(now));run(1800);
            assertTrue(racked && !turn.busy() && turn.offProven());
            tap();run(400);prepare(B,true);run(500);
            phase(Phase.READY);assertEquals(B,loaded);assertTrue(turn.rested(now));
            on();run(200);phase(Phase.ON);assertFalse(racked);
        }
    }
}
