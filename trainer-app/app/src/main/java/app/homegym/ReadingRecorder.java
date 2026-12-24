package app.homegym;

import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.Service;
import android.content.Intent;
import android.os.*;
import android.util.Log;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.*;
import java.util.Arrays;
import java.util.Locale;
import java.util.zip.GZIPOutputStream;

/** Writes down what the trainer says while somebody trains, so that a wrong rep can be looked into afterwards. Only listens.
 *  Started and stopped as root (docs/TRAINER.md); ends by itself after the given minutes. */
public final class ReadingRecorder extends Service implements MotorBinder.Events {
    static final String FOLDER="readings",MINUTES="minutes";
    private static final int KEPT=4,FLUSH_MS=5000;
    private static final long ROOM=300L<<20;
    private HandlerThread thread;
    private Handler work;
    // work thread
    private MotorBinder motor;
    private PrintStream out;
    private long flushed;

    /** One reading as text. */
    static String line(MotorSample s) {
        return String.format(Locale.US,"r %d %d %d %d %d %s %s %s %s %s %s %s %s %s %s %d %d %d %d %s",s.receivedMs,s.boardMs,s.racked?1:0,s.docked?1:0,
                s.cartUnlocked?1:0,n(s.base),n(s.ecc),n(s.rom),n(s.spotted),n(s.total),n(s.tension),n(s.position),n(s.left),n(s.right),n(s.speed),
                s.controlMode,s.spotterMode,s.romMode,s.repPhase,n(s.boardLiftSpeed));
    }
    private static String n(double v){return Float.toString((float)v);}
    /** Settings, errors, board features and handle buttons. Not the device information: it holds serial numbers. */
    static boolean kept(int type){return type==4131 || type==4135 || type==4137 || type==4140 || type==8195;}

    @Override public IBinder onBind(Intent i){return null;}
    @SuppressLint("ForegroundServiceType") @Override public int onStartCommand(Intent i,int flags,int id) {
        int minutes=i==null?0:i.getIntExtra(MINUTES,0);
        if(minutes<=0){stopSelf();return START_NOT_STICKY;}
        startForeground(2,new Notification.Builder(this).setSmallIcon(R.drawable.mark).setContentTitle("Readings are written down").build());
        if(thread==null) {
            thread=new HandlerThread("readings");thread.start();
            work=new Handler(thread.getLooper());
            work.post(this::begin);
        }
        work.removeCallbacks(end);
        work.postDelayed(end,Math.min(minutes,240)*60000L);
        return START_NOT_STICKY;
    }
    private final Runnable end=this::stopSelf;
    @Override public void onDestroy() {
        if(work!=null)work.post(()->{
            if(motor!=null)motor.close();
            if(out!=null)out.close();
            out=null;thread.quit();
        });
        super.onDestroy();
    }
    private void begin() {
        File folder=new File(getFilesDir(),FOLDER);
        folder.mkdirs();
        File[] old=folder.listFiles();
        if(old!=null) {
            Arrays.sort(old);
            for(int i=0;i<old.length-KEPT+1;i++)old[i].delete();
        }
        if(folder.getUsableSpace()<ROOM){Log.w("HomeGymReadings","not enough room");stopSelf();return;}
        long now=SystemClock.elapsedRealtime(),wall=System.currentTimeMillis();
        try{out=new PrintStream(new GZIPOutputStream(new FileOutputStream(new File(folder,wall+".txt.gz")),32768,true),false,"UTF-8");}
        catch(IOException full){Log.e("HomeGymReadings","no file",full);stopSelf();return;}
        out.println("# homegym-readings 1 wall="+wall+" up="+now);
        motor=new MotorBinder(this,MotorEndpoint.here(this),getPackageName()+":readings",this);
        motor.open();
    }
    @Override public void up(){put(()->"u "+SystemClock.elapsedRealtime());}
    @Override public void down(){put(()->"d "+SystemClock.elapsedRealtime());}
    @Override public void status(int s,long ms){put(()->"s "+ms+" "+s);}
    @Override public void message(String json,long ms) {
        put(()->{
            JSONObject e=new JSONObject(json);
            int type=e.getInt("msgtype");
            return type==4132?line(MotorSample.parse(e,ms)):kept(type)?"m "+ms+" "+type+" "+e:null;
        });
    }
    private interface Text {String get() throws JSONException;}
    private void put(Text text) {
        work.post(()->{
            if(out==null)return;
            try {
                String line=text.get();
                if(line!=null)out.println(line);
            } catch(JSONException damaged){out.println("x "+SystemClock.elapsedRealtime());}
            long now=SystemClock.elapsedRealtime();
            if(now-flushed>FLUSH_MS){flushed=now;out.flush();}      // a kill costs five seconds
            if(out.checkError()){Log.w("HomeGymReadings","disk full");stopSelf();}
        });
    }
}
