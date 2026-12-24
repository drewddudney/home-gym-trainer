package app.homegym;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** One person's strength score. The home server works it out from the lifted sets; here it is only
 *  read, kept for the time without a connection, and shown. The last answer stays on this trainer. */
final class Strength {
    static final int WHOLE=0,UPPER=1,LOWER=2,CORE=3;
    private static final String[] KEYS={"overall","upper","lower","core"};
    static final String[] NAMES={"Whole Body","Upper Body","Lower Body","Core"};
    static final String[] MUSCLES={"Chest","Back","Shoulders","Biceps","Triceps","Quads","Glutes","Hamstrings","Abs","Obliques"};
    static final long DAY=86400000L;
    private static final long AGAIN=60000;                     // Home comes and goes; one question a minute is enough
    private static final String TAG="Strength";

    /** The score after one workout. */
    static final class Point {
        final long at;
        final int[] score=new int[4];
        final boolean estimated;
        final String activity;
        Point(JSONObject o) throws JSONException {
            at=Records.time(o.getString("activityTime"));
            for(int i=0;i<4;i++) {
                score[i]=o.getInt(KEYS[i]);
                if(score[i]<0 || score[i]>100000)throw new JSONException("score");
            }
            estimated=o.getBoolean("estimated");
            activity=o.isNull("workoutActivityId")?"":o.getString("workoutActivityId");
        }
    }
    final long asked;                                          // wall clock of the answer
    final Point now;                                           // null = not every part of the body was trained yet
    final List<Point> line;                                    // oldest first
    final Map<String,Integer> muscles=new TreeMap<>();
    final List<String> missing=new ArrayList<>();
    final boolean anchored;                                    // goes on from a recorded score

    Strength(JSONObject o,long asked) throws JSONException {
        if(o.getInt("version")!=1)throw new JSONException("version");
        this.asked=asked;
        anchored=o.getBoolean("anchored");
        List<Point> all=new ArrayList<>();
        JSONArray h=o.getJSONArray("history");
        for(int i=0;i<h.length();i++)all.add(new Point(h.getJSONObject(i)));
        Collections.sort(all,(a,b)->Long.compare(a.at,b.at));
        line=Collections.unmodifiableList(all);
        JSONObject c=o.isNull("current")?null:o.getJSONObject("current");
        now=c==null?null:new Point(c);
        if(c!=null) {
            JSONObject m=c.getJSONObject("muscles");
            for(Iterator<String> i=m.keys();i.hasNext();){String k=i.next();muscles.put(k,m.getInt(k));}
        }
        JSONArray gone=o.optJSONArray("missing");
        for(int i=0;gone!=null && i<gone.length();i++)missing.add(gone.getString(i));
    }

    /** How much a score moved in so many days before `at`. 0 also when there is nothing to compare with. */
    int change(int which,int days) {
        if(now==null)return 0;
        Point before=null;
        for(Point p:line)if(p.at<=now.at-days*DAY)before=p;
        return before==null?0:now.score[which]-before.score[which];
    }
    /** The point of this workout and the one before it; null = the server had not seen the workout. */
    Point[] of(String activity) {
        for(int i=line.size()-1;i>=0;i--)if(line.get(i).activity.equals(activity))return new Point[]{i==0?null:line.get(i-1),line.get(i)};
        return null;
    }
    /** The last point of every day since `from`, for the curve; the one before `from` comes first so that the line starts at the edge. */
    List<Point> since(long from) {
        List<Point> out=new ArrayList<>();
        // In the first week an estimate jumps with every new movement: that is finding the level, not getting stronger.
        long first=line.isEmpty()?0:line.get(0).at,level=!line.isEmpty() && line.get(line.size()-1).at-first>28*DAY?first+7*DAY:first;
        for(Point p:line) {
            if(p.estimated && p.at<level)continue;
            boolean early=p.at<from,replace=!out.isEmpty() && (early || out.get(out.size()-1).at/DAY==p.at/DAY && out.get(out.size()-1).at>=from);
            if(replace)out.set(out.size()-1,p);else out.add(p);
        }
        return out;
    }

    // ---------------------------------------------------------------- the last answer, and a new one

    private static final Map<String,Strength> KNOWN=new ConcurrentHashMap<>();
    private static final Map<String,Long> TRIED=new ConcurrentHashMap<>();      // since the start of the trainer
    private static final Map<String,String> SILENT=new ConcurrentHashMap<>();   // why the last question got no score
    private static final ExecutorService work=Executors.newSingleThreadExecutor(r->new Thread(r,"strength"));

    static Strength known(String uid){return KNOWN.get(uid);}
    static boolean silent(String uid){return SILENT.containsKey(uid);}
    static String why(String uid){String s=SILENT.get(uid);return s==null?"Asking your home server":s;}
    /** Reads the kept answer, then asks the home server unless that was just done (`now` asks anyway). told runs on the main thread after
     *  each step that could show something new. */
    static void ask(Context c,Household.Member who,boolean now,Runnable told) {
        Context app=c.getApplicationContext();
        Handler main=new Handler(Looper.getMainLooper());
        Long last=TRIED.get(who.uid);
        boolean ask=now || last==null || SystemClock.elapsedRealtime()-last>AGAIN;
        if(!ask && KNOWN.containsKey(who.uid))return;
        if(ask)TRIED.put(who.uid,SystemClock.elapsedRealtime());
        work.execute(()->{
            File kept=new File(app.getNoBackupFilesDir(),"strength-"+who.uid+".json");
            if(!KNOWN.containsKey(who.uid)) {
                Strength s=read(kept);
                if(s!=null){KNOWN.put(who.uid,s);main.post(told);}
            }
            if(!ask)return;
            try {
                HouseholdRoute.powered(()->{
                    try(PiClient client=PiClient.forRecording(who.profileId,who.uid)) {      // this address knows no colors, which the usual sign-in asks for
                        JSONObject answer=(JSONObject)client.get("/v6/api/users/"+client.uid+"/strength-estimate");
                        long at=System.currentTimeMillis();
                        KNOWN.put(who.uid,new Strength(answer,at));
                        write(kept,new JSONObject().put("asked",at).put("answer",answer));
                    }
                });
                SILENT.remove(who.uid);
            } catch(Exception offline) {                       // also a server that does not know the question
                Log.i(TAG,"no answer, "+offline.getClass().getSimpleName());
                SILENT.put(who.uid,offline instanceof PiClient.HttpError?"Your home server has no score now":"Your home server does not answer now");
            }
            main.post(told);
        });
    }
    private static Strength read(File f) {
        try(InputStream in=new FileInputStream(f)) {
            ByteArrayOutputStream out=new ByteArrayOutputStream(65536);
            byte[] b=new byte[16384];
            for(int n;(n=in.read(b))>0;)out.write(b,0,n);
            JSONObject o=new JSONObject(new String(out.toByteArray(),StandardCharsets.UTF_8));
            return new Strength(o.getJSONObject("answer"),o.getLong("asked"));
        } catch(IOException | JSONException absent){return null;}
    }
    private static void write(File f,JSONObject o) {
        File part=new File(f.getPath()+".part");
        try(FileOutputStream out=new FileOutputStream(part)){out.write(o.toString().getBytes(StandardCharsets.UTF_8));}
        catch(IOException full){part.delete();return;}
        if(!part.renameTo(f))part.delete();
    }
}
