package app.homegym;

import org.json.JSONException;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/** The trainer's AirPlay service on loopback: what the phone plays, its sound, its cover, and the buttons back to the
 *  phone. Fixed paths only, no redirects. The one-hour pass for it lives in memory. Never call it on the main thread. */
final class MusicCast {
    static final String BASE="http://127.0.0.1:"+BuildConfig.MUSIC_PORT;
    private static final String PASS="/v6/api/users/authenticate",STATE="/local/cast/state",CONTROL="/local/cast/control",
            NOW="/local/cast/now",ART="/local/cast/art";
    private static final String SOUND="/local/cast/media\\?v=\\d{1,18}&format=pcm";
    private static final int WAIT_S=20,MAX_JSON=64*1024,MAX_ART=2*1024*1024;
    interface Listener {
        /** Poll thread. null = the service does not answer. */
        void state(JSONObject state);
    }
    private final String base;
    private final Object gate=new Object();
    private Thread poller;
    private volatile boolean closed;
    private String pass;
    private long passUntil;

    MusicCast(String base){this.base=base;}

    void listen(Listener listener) {
        synchronized(gate) {
            if(poller!=null || closed)return;
            poller=new Thread(()->poll(listener),"music");
            poller.setDaemon(true);
            poller.start();
        }
    }
    /** Try again now: the screen came back, the service may have too. */
    void nudge(){synchronized(gate){gate.notifyAll();}}
    void close(){closed=true;nudge();}

    private void poll(Listener listener) {
        long since=-1;
        int failures=0;
        while(!closed) {
            try {
                JSONObject state=json(STATE+"?since="+since+"&wait="+(since<0?0:WAIT_S),null,(WAIT_S+10)*1000);
                failures=0;
                long version=state.getLong("version");
                if(version!=since){since=version;listener.state(state);}
            } catch(Exception unavailable) {
                since=-1;
                if(++failures==2)listener.state(null);     // one miss is a restart, not an outage
                synchronized(gate) {
                    try {if(!closed)gate.wait(Math.min(30000,500L<<Math.min(failures,6)));}
                    catch(InterruptedException stop){return;}
                }
            }
        }
    }

    /** previous, play, pause or next. false = the phone cannot be reached, or it already plays something else. */
    boolean control(String action,long version) {
        try {
            json(CONTROL,new JSONObject().put("action",action).put("mediaVersion",version),10000);
            return true;
        } catch(Exception refused){return false;}
    }
    /** {artVersion, durationMs, positionMs, playing} or null. */
    JSONObject now() {
        try {return json(NOW,null,4000);}
        catch(Exception unavailable){return null;}
    }
    byte[] art(long version) {
        try {
            HttpURLConnection c=open(ART+"?v="+version,8000);
            try {return c.getResponseCode()==200?read(c,MAX_ART):null;} finally {c.disconnect();}
        } catch(Exception unavailable){return null;}
    }
    /** The raw sound of a state's livePcmPath. The caller reads and disconnects. */
    HttpURLConnection sound(String path,int silenceMs) throws IOException,JSONException {
        if(path==null || !path.matches(SOUND))throw new IOException("Unexpected sound path");
        return open(path,silenceMs);
    }

    private HttpURLConnection open(String path,int readMs) throws IOException,JSONException {
        String ticket=PASS.equals(path)?null:pass();
        HttpURLConnection c=(HttpURLConnection)new URL(base+path).openConnection(Proxy.NO_PROXY);
        c.setInstanceFollowRedirects(false);
        c.setUseCaches(false);
        c.setConnectTimeout(4000);
        c.setReadTimeout(readMs);
        if(ticket!=null)c.setRequestProperty("Authorization","Bearer "+ticket);
        return c;
    }
    private JSONObject json(String path,JSONObject body,int readMs) throws IOException,JSONException {
        for(int attempt=0;;attempt++) {
            HttpURLConnection c=open(path,readMs);
            try {
                if(body!=null) {
                    byte[] bytes=body.toString().getBytes("UTF-8");
                    c.setRequestMethod("POST");
                    c.setDoOutput(true);
                    c.setRequestProperty("Content-Type","application/json");
                    c.setFixedLengthStreamingMode(bytes.length);
                    try(OutputStream out=c.getOutputStream()){out.write(bytes);}
                }
                int code=c.getResponseCode();
                if(code==401 && attempt==0){synchronized(this){pass=null;}continue;}
                if(code!=200)throw new IOException("HTTP "+code);
                return new JSONObject(new String(read(c,MAX_JSON),"UTF-8"));
            } finally {c.disconnect();}
        }
    }
    /** The backend's own pass for the trainer itself, not for a person. */
    private synchronized String pass() throws IOException,JSONException {
        long now=System.nanoTime()/1000000;
        if(pass!=null && now<passUntil)return pass;
        SimpleDateFormat iso=new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'+00:00'",Locale.US);
        iso.setTimeZone(TimeZone.getTimeZone("UTC"));
        String value=json(PASS,new JSONObject().put("kid","LOCAL_PC_ONLY").put("timestamp",iso.format(new Date()))
                .put("hmac","home-gym-music").put("authID","home-gym-music"),10000).getString("token");
        if(value.length()<16 || value.length()>8192)throw new IOException("Unexpected pass");
        pass=value;
        passUntil=now+45*60000L;
        return value;
    }
    private static byte[] read(HttpURLConnection c,int limit) throws IOException {
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        byte[] buffer=new byte[8192];
        try(InputStream in=c.getInputStream()) {
            for(int n;(n=in.read(buffer))!=-1;) {
                if(out.size()+n>limit)throw new IOException("Answer too large");
                out.write(buffer,0,n);
            }
        }
        return out.toByteArray();
    }
}
