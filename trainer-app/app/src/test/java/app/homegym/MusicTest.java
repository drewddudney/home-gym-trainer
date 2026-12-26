package app.homegym;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.Assert.*;

/** The music path against a small AirPlay service of our own on loopback. */
public class MusicTest {
    /** Speaks the service's HTTP: pass, state long poll, buttons, and a sound stream at the speed of the clock. */
    static final class Service implements Closeable {
        final ServerSocket server;
        final List<String> buttons=new CopyOnWriteArrayList<>();
        final List<JSONObject> passes=new CopyOnWriteArrayList<>();
        final List<Socket> open=new CopyOnWriteArrayList<>();
        volatile int soundCount,denyPasses,stallMs;
        volatile boolean breakSound,refuse;
        volatile int artRequests,artDelay;
        private final Object lock=new Object();
        private JSONObject state=new JSONObject("{version:1,mediaVersion:0,hasMedia:false,live:false,transportState:'NO_MEDIA_PRESENT',volume:100,mute:false}");
        volatile String pass="pass-musictest-one1";
        Service(int port) throws Exception {
            server=new ServerSocket(port,20,InetAddress.getByName("127.0.0.1"));
            Thread t=new Thread(()->{while(!server.isClosed())try{Socket s=server.accept();open.add(s);Thread w=new Thread(()->serve(s));w.setDaemon(true);w.start();}catch(IOException e){return;}});
            t.setDaemon(true);t.start();
        }
        String base(){return "http://127.0.0.1:"+server.getLocalPort();}
        void set(String more) {
            synchronized(lock) {try {
                JSONObject add=new JSONObject(more),next=new JSONObject(state.toString());
                for(Iterator<String> k=add.keys();k.hasNext();){String key=k.next();next.put(key,add.get(key));}
                next.put("version",state.getInt("version")+1);
                state=next;
                lock.notifyAll();
            } catch(org.json.JSONException wrong){throw new AssertionError(wrong);}}
        }
        void song(int media){set("{mediaVersion:"+media+",hasMedia:true,live:true,transportState:'PLAYING',title:'Song "+media+"',artist:'Band',album:'Record',livePcmPath:'/local/cast/media?v="+media+"&format=pcm'}");}
        private void serve(Socket s) {
            try {
                DataInputStream in=new DataInputStream(new BufferedInputStream(s.getInputStream()));
                OutputStream out=new BufferedOutputStream(s.getOutputStream());
                while(true) {
                    String first=in.readLine();
                    if(first==null)return;
                    String auth="";int length=0;
                    for(String h;(h=in.readLine())!=null && !h.isEmpty();) {
                        if(h.toLowerCase().startsWith("authorization: "))auth=h.substring(15);
                        if(h.toLowerCase().startsWith("content-length: "))length=Integer.parseInt(h.substring(16).trim());
                    }
                    byte[] body=new byte[length];in.readFully(body);
                    String path=first.split(" ")[1];
                    if(refuse){s.close();return;}
                    if(path.equals("/v6/api/users/authenticate")) {
                        passes.add(new JSONObject(new String(body,"UTF-8")));
                        answer(out,200,"application/json",new JSONObject().put("token",pass).toString().getBytes("UTF-8"));continue;
                    }
                    if(!auth.equals("Bearer "+pass)){denyPasses++;answer(out,401,"application/json","{}".getBytes());continue;}
                    if(path.startsWith("/local/cast/state")) {
                        int since=Integer.parseInt(path.replaceAll(".*since=(-?\\d+).*","$1")),wait=Integer.parseInt(path.replaceAll(".*wait=(\\d+).*","$1"));
                        String now;
                        synchronized(lock) {
                            if(state.getInt("version")==since)lock.wait(wait*1000L+1);
                            now=state.toString();
                        }
                        answer(out,200,"application/json",now.getBytes("UTF-8"));
                    } else if(path.equals("/local/cast/control")) {
                        JSONObject c=new JSONObject(new String(body,"UTF-8"));
                        boolean known;synchronized(lock){known=c.getInt("mediaVersion")==state.getInt("mediaVersion");}
                        buttons.add(c.getString("action")+(known?"":" old"));
                        answer(out,known?200:409,"application/json","{}".getBytes());
                    } else if(path.startsWith("/local/cast/art?")){artRequests++;if(artDelay>0)Thread.sleep(artDelay);answer(out,503,"text/plain",new byte[0]);}
                    else if(path.equals("/local/cast/now"))answer(out,200,"application/json","{\"artVersion\":1,\"durationMs\":180000,\"positionMs\":61000,\"playing\":true}".getBytes());
                    else if(path.startsWith("/local/cast/media")){soundCount++;sound(out);return;}
                    else answer(out,404,"application/json","{}".getBytes());
                }
            } catch(Exception gone){} finally {try{s.close();}catch(IOException e){}}
        }
        private void answer(OutputStream out,int code,String type,byte[] body) throws IOException {
            out.write(("HTTP/1.1 "+code+" X\r\nContent-Type: "+type+"\r\nContent-Length: "+body.length+"\r\n\r\n").getBytes());
            out.write(body);out.flush();
        }
        /** 10 ms at a time. Every frame carries its number, so a listener can prove that none is missing. */
        private void sound(OutputStream out) throws Exception {
            out.write("HTTP/1.1 200 X\r\nContent-Type: audio/x-tonal-pcm\r\nConnection: close\r\n\r\n".getBytes());
            long began=System.nanoTime();
            int frame=0;
            for(long late=0;;) {
                byte[] part=new byte[441*4];
                for(int i=0;i<441;i++,frame++){part[i*4]=(byte)frame;part[i*4+1]=(byte)(frame>>8);part[i*4+2]=(byte)(frame>>16);part[i*4+3]=1;}
                out.write(part);out.flush();
                if(breakSound){breakSound=false;return;}
                if(stallMs>0){int ms=stallMs;stallMs=0;Thread.sleep(ms);late+=ms;}
                long due=began+(frame*10L/441+late)*1000000L-System.nanoTime();
                if(due>0)Thread.sleep(due/1000000,(int)(due%1000000));
            }
        }
        public void close() throws IOException {server.close();for(Socket s:open)s.close();}
    }
    /** A speaker that hears 44100 frames a second and holds as much as a real one. */
    static final class Ear implements MusicOutput.Sink {
        final List<Integer> heard=new ArrayList<>();
        volatile float level=-1;volatile boolean closed,playing;volatile int writes,hz=44100;
        private long written,consumed,at;
        private synchronized void clock() {
            long now=System.nanoTime();
            if(playing && at!=0)consumed=Math.min(written,consumed+(now-at)*hz/1000000000L);
            at=now;
        }
        public synchronized int write(byte[] data,int count) {
            clock();
            int room=(int)Math.min(count/4,MusicOutput.bytes(MusicOutput.TRACK_MS)/4-(written-consumed));
            for(int i=0;i<room;i++)heard.add(data[i*4]&255|(data[i*4+1]&255)<<8|(data[i*4+2]&255)<<16);
            written+=room;writes++;
            return room*4;
        }
        public synchronized int waiting(){clock();return (int)(written-consumed);}
        public void rate(int value){clock();hz=value;}
        public synchronized void play(){clock();playing=true;}
        public synchronized void pause(){clock();playing=false;written=consumed=0;}
        public void level(float value){level=value;}
        public void close(){closed=true;}
        synchronized List<Integer> heard(){return new ArrayList<>(heard);}
    }

    private Service service;
    private final List<Ear> ears=new CopyOnWriteArrayList<>();
    private final ExecutorService main=Executors.newSingleThreadExecutor();
    private MusicCast cast;
    private MusicControls music;
    private volatile String blocker="";
    @Before public void start() throws Exception {
        service=new Service(0);
        cast=new MusicCast(service.base());
        music=new MusicControls(cast,()->{Ear e=new Ear();ears.add(e);return e;},main,()->blocker,line->{});
        on(music::start);
    }
    @After public void stop() throws Exception {
        on(()->{if(music.output()!=null)music.output().close();});
        cast.close();service.close();main.shutdownNow();
    }
    private void on(Runnable r) throws Exception {main.submit(r).get(5,TimeUnit.SECONDS);}
    private MusicNow now() throws Exception {return main.submit(()->music.now()).get(5,TimeUnit.SECONDS);}
    private static void until(String what,Callable<Boolean> yes) throws Exception {
        for(long end=System.nanoTime()+8000000000L;System.nanoTime()<end;Thread.sleep(10))if(yes.call())return;
        fail("Never: "+what);
    }
    private Ear last(){return ears.get(ears.size()-1);}

    @Test public void lightsReadTheSameStreamWithoutStealingFramesOrFollowingAPause() throws Exception {
        service.song(2);
        until("output",()->!ears.isEmpty() && last().writes>0);
        MusicOutput out=music.output();
        MusicEnergy meter=main.submit(()->out.meter(true)).get();
        assertNotNull(meter);
        until("meter reached the playback head",()->meter.heard(System.nanoTime()/1000000)!=0);
        until("a full second",()->last().heard().size()>=44100);
        List<Integer> heard=last().heard();
        for(int i=0;i<heard.size();i++)assertEquals(i,(int)heard.get(i));
        assertEquals(0,out.gaps);
        assertEquals(0,out.droppedMs);
        assertEquals(1,service.soundCount);
        service.set("{mute:true}");
        until("remote mute",()->last().level==0);
        assertNull(main.submit(()->out.meter(true)).get());
        service.set("{mute:false}");
        until("unmuted",()->last().level>0);
        MusicEnergy fresh=main.submit(()->out.meter(true)).get();
        assertNotNull(fresh);
        assertNotSame(meter,fresh);
        on(music::pause);
        assertNull(main.submit(()->out.meter(true)).get());
        assertFalse(last().playing);
    }

    @Test public void playsEveryFrameInOrderAndFollowsThePhone() throws Exception {
        until("service",()->now().reachable);
        assertEquals("Ready for AirPlay",now().headline());
        assertEquals("LOCAL_PC_ONLY",service.passes.get(0).getString("kid"));
        service.song(7);
        until("sound",()->!ears.isEmpty() && last().heard().size()>44100);
        assertEquals("Song 7",now().headline());
        assertEquals("Band  ·  Record",now().detail());
        assertTrue(now().playing);
        List<Integer> heard=last().heard();
        for(int i=0;i<heard.size();i++)assertEquals(i,(int)heard.get(i));      // nothing lost, nothing twice, no half frame
        assertEquals(0,music.output().gaps);
        assertEquals(0,music.output().droppedMs);
        service.set("{transportState:'PAUSED_PLAYBACK'}");
        until("quiet",()->!last().playing && !now().playing);
        service.song(8);
        until("the next song",()->ears.size()==2 && last().heard().size()>4410 && now().title.equals("Song 8"));
        until("the old speaker let go",()->ears.get(0).closed);
        service.set("{hasMedia:false,live:false,transportState:'NO_MEDIA_PRESENT'}");
        until("the phone left",()->last().closed && !now().phone);
    }
    @Test public void buttonsReachThePhoneAndPauseIsSilentAtOnce() throws Exception {
        service.song(3);
        until("sound",()->!ears.isEmpty() && last().heard().size()>4410);
        on(music::pause);
        assertFalse(last().playing);
        assertFalse(now().playing);
        service.set("{title:'Same song, new text'}");                       // news about the song must not start it again
        until("text",()->now().title.startsWith("Same"));
        Thread.sleep(300);
        assertFalse(last().playing);
        on(music::next);on(music::previous);on(music::play);
        until("four buttons",()->service.buttons.equals(Arrays.asList("pause","next","previous","play")));
        assertTrue(last().playing);
        assertTrue(now().playing);
        service.song(4);
        until("next song",()->now().title.equals("Song 4"));
        service.pass="pass-musictest-two2";                                // the hour is over: a new pass, the button still works
        on(music::toggle);
        until("pause of song 4",()->service.buttons.size()==5 && service.buttons.get(4).equals("pause"));
        assertTrue(service.denyPasses>0);
    }
    @Test public void aBrokenLineHealsAndAGapIsCounted() throws Exception {
        service.song(5);
        until("sound",()->!ears.isEmpty() && last().heard().size()>22050);
        service.breakSound=true;
        until("again by itself",()->ears.size()==2 && last().heard().size()>22050);
        assertEquals(0,music.output().gaps);
        service.stallMs=1500;
        until("gap",()->music.output().gaps==1);
        int before=last().heard().size();
        until("goes on",()->last().heard().size()>before+22050);
        assertEquals(1,music.output().gaps);
    }
    @Test public void levelsMultiplyAndAnotherAppKeepsUsSilent() throws Exception {
        service.set("{volume:50}");
        on(()->music.level(.5f));
        blocker="The original app is on";
        service.song(6);
        until("known but silent",()->now().title.equals("Song 6"));
        Thread.sleep(200);
        assertTrue(ears.isEmpty());
        assertFalse(now().playing);
        blocker="";
        on(music::start);                                                     // back on the screen, the other app is off
        until("sound",()->!ears.isEmpty() && last().level==.25f);
        service.set("{mute:true}");
        until("muted",()->last().level==0);
    }
    @Test public void aWorkoutSoundPushesTheMusicDownAndItComesBack() throws Exception {
        assertEquals(1,MusicOutput.share(5,Long.MIN_VALUE),0);
        assertEquals(MusicOutput.DIP,MusicOutput.share(99,100),0);
        assertEquals((1+MusicOutput.DIP)/2,MusicOutput.share(100+MusicOutput.RISE_MS/2,100),.01);
        assertEquals(1,MusicOutput.share(100+MusicOutput.RISE_MS,100),0);
        music.dip(300);                                                      // no music: nothing to push
        on(()->music.level(.5f));
        service.song(9);
        until("sound",()->!ears.isEmpty() && last().level==.5f && last().heard().size()>22050);
        music.dip(400);
        until("down",()->last().level==.5f*MusicOutput.DIP);
        on(()->music.level(1));                                              // the slider moved meanwhile
        assertEquals(MusicOutput.DIP,last().level,.001);
        long at=System.nanoTime();
        until("back",()->last().level==1);
        long ms=(System.nanoTime()-at)/1000000;
        assertTrue("back after "+ms,ms>300 && ms<1500);
        assertEquals(0,music.output().gaps);
    }
    @Test public void buttonsDoNotWaitForStalledArtwork() throws Exception {
        service.song(1);
        until("song",()->now().playing);
        service.artDelay=2000;
        on(music::look);
        until("art in flight",()->service.artRequests==1);
        long at=System.nanoTime();
        on(music::next);
        until("next",()->service.buttons.contains("next"));
        long ms=(System.nanoTime()-at)/1000000;
        System.out.println("Next while cover pending ms="+ms);
        assertTrue("blocked behind art for "+ms,ms<1000);
        until("art request finished",()->now().lengthMs>0);
    }

    @Test public void missedCoverIsRetriedAndProgressBelongsToOneSong() throws Exception {
        service.song(1);
        until("first song",()->now().playing);
        on(music::look);
        until("metadata",()->now().lengthMs>0);
        Thread.sleep(1100);
        on(music::look);
        until("second cover request",()->service.artRequests==2);
        service.song(2);
        until("new title",()->now().title.equals("Song 2"));
        assertEquals(0,now().lengthMs);
    }

    @Test public void theVolumeDoesNotJumpWhenPollingFails() throws Exception {
        service.set("{mute:true}");
        service.song(2);
        until("sound stream",()->!ears.isEmpty() && last().writes>0);
        assertEquals(0,last().level,0);
        service.refuse=true;
        service.set("{title:'changed'}");
        until("away",()->!now().reachable);
        assertEquals(0,last().level,0);
        MusicOutput uninterrupted=music.output();
        service.refuse=false;
        on(music::start);
        until("return",()->now().reachable);
        assertSame("healthy PCM replaced",uninterrupted,music.output());
        assertEquals(1,service.soundCount);
        assertEquals(0,last().level,0);
    }

    @Test public void pausedHandoffDoesNotResumeThePreviousPhone() throws Exception {
        service.song(7);
        until("speaker",()->!ears.isEmpty() && last().playing);
        MusicOutput old=music.output();
        service.set("{mediaVersion:8,transportState:'PAUSED_PLAYBACK',livePcmPath:'/local/cast/media?v=8&format=pcm'}");
        until("paused",()->!now().playing);
        service.song(8);
        until("playing",()->now().playing);
        assertNotSame("old PCM resumed",old,music.output());
        until("new stream",()->service.soundCount==2 && last().playing);
    }

    @Test public void frameCounterIsIndependentOfNetworkReadSizes() throws Exception {
        service.song(2);
        until("output",()->!ears.isEmpty() && last().writes>70);
        on(music::pause);
        assertEquals(last().heard().size()*1000L/44100,music.output().playedMs);
    }

    @Test public void positionRunsOnlyWhilePlaying() throws Exception {
        service.song(2);
        until("song",()->now().phone);
        on(music::look);
        until("length",()->now().lengthMs==180000);
        long t=System.nanoTime()/1000000;
        MusicNow n=now();
        assertEquals(61000,n.positionMs(t),500);
        assertEquals(66000,n.positionMs(t+5000),500);
        assertEquals(180000,n.positionMs(t+500000));
        assertEquals("1:01",MusicNow.clock(61999));
        assertEquals("Music is unavailable",MusicNow.NOTHING.headline());
    }
    @Test public void aDeadServiceIsSaidAndFoundAgain() throws Exception {
        until("service",()->now().reachable);
        service.refuse=true;
        service.set("{title:'x'}");
        until("away",()->!now().reachable);
        service.refuse=false;
        on(music::start);                                                     // coming back to the screen asks at once
        until("back",()->now().reachable);
    }
}
