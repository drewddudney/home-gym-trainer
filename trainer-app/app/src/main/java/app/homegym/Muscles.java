package app.homegym;

import android.content.Context;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/** Worked muscles of one workout and how ready each muscle is. A rule of thumb of our own: every repetition gives points to the muscles of
 *  its movement (assets/muscles.json, written by starter/assets.py), and 100 points tire a muscle for four days. Needs no server. */
final class Muscles {
    static final String[] GROUPS={"Back","Forearms","Shoulders","Triceps","Chest","Biceps","Abs","Obliques","Quads","Glutes","Hamstrings","Calves"};
    static final long WINDOW_MS=96*3600000L;
    private static final double MAIN=1.5,HELPS=.9;
    private static Muscles shared;
    private final Map<String,double[]> perRep=new java.util.concurrent.ConcurrentHashMap<>();

    Muscles(InputStream in) throws IOException,JSONException {
        ByteArrayOutputStream out=new ByteArrayOutputStream(32768);
        byte[] b=new byte[8192];
        for(int n;(n=in.read(b))>0;)out.write(b,0,n);
        JSONObject file=new JSONObject(out.toString("UTF-8")),all=file.getJSONObject("perRep");
        if(!file.getJSONArray("groups").toString().equals(new JSONArray(Arrays.asList(GROUPS)).toString()))throw new IOException("Muscle groups");
        JSONArray ids=all.names();
        for(int i=0;i<ids.length();i++) {
            JSONArray pairs=all.getJSONArray(ids.getString(i));
            double[] v=new double[GROUPS.length];
            for(int k=0;k<pairs.length();k+=2)v[pairs.getInt(k)]=pairs.getDouble(k+1);
            perRep.put(ids.getString(i),v);
        }
    }
    static synchronized Muscles here(Context c) {
        if(shared==null)try(InputStream in=c.getAssets().open("muscles.json")){shared=new Muscles(in);}
        catch(IOException | JSONException broken){throw new IllegalStateException(broken);}
        return shared;
    }

    /** Points per group for one repetition, null = nothing is known of this movement. */
    static double[] of(Context c,String movementId) {
        Muscles m=here(c);
        if(!m.perRep.containsKey(movementId))m.learn(Recipes.movements(c));
        return m.perRep.get(movementId);
    }
    /** A movement this app was built without: the first muscle its row names is the main one, the others help. */
    void learn(Map<String,JSONObject> movements) {
        for(Map.Entry<String,JSONObject> m:movements.entrySet()) {
            JSONArray names=m.getValue().optJSONArray("muscleGroups");
            if(names==null || names.length()==0 || perRep.containsKey(m.getKey()))continue;
            double[] v=new double[GROUPS.length];
            for(int i=0;i<names.length();i++) {
                int g=Arrays.asList(GROUPS).indexOf(names.optString(i));
                if(g>=0)v[g]=Math.max(v[g],i==0?MAIN:HELPS);
            }
            perRep.put(m.getKey(),v);
        }
    }

    /** Points per group before the limit of 100. Work off the machine does not count. */
    double[] load(JSONObject summary) {
        double[] sum=new double[GROUPS.length];
        JSONArray all=summary.optJSONArray("movementSets");
        for(int i=0;all!=null && i<all.length();i++) {
            JSONObject m=all.optJSONObject(i);
            double[] v=m==null || m.optBoolean("offMachine")?null:perRep.get(m.optString("movementId"));
            JSONArray sets=m==null?null:m.optJSONArray("sets");
            double reps=0;
            for(int k=0;sets!=null && k<sets.length();k++)reps+=Math.max(0,sets.optJSONObject(k).optDouble("repCount",0));
            if(v!=null)for(int g=0;g<v.length;g++)sum[g]+=reps*v[g];
        }
        return sum;
    }
    /** 0 to 100 per group. */
    int[] worked(JSONObject summary) {
        double[] load=load(summary);
        int[] out=new int[load.length];
        for(int g=0;g<out.length;g++)out[g]=(int)Math.min(100,Math.floor(load[g]+.5));
        return out;
    }
    static boolean any(int[] worked){for(int v:worked)if(v>0)return true;return false;}

    /** One workout of the last days. */
    static final class Past {
        final long beganMs;
        final double[] load;
        Past(long beganMs,double[] load){this.beganMs=beganMs;this.load=load;}
    }
    /** 100 = fresh, 0 = tired. It comes back evenly within four days; the workout that tires most counts. */
    static int[] ready(List<Past> workouts,long now) {
        int[] out=new int[GROUPS.length];
        for(int g=0;g<out.length;g++) {
            double tired=0;
            for(Past p:workouts) {
                double age=(now-p.beganMs)/(double)WINDOW_MS;
                if(age<0 || age>=1)continue;
                tired=Math.max(tired,Math.min(1,p.load[g]/100)*(1-age));
            }
            out[g]=(int)Math.max(0,Math.min(100,Math.floor(100*(1-tired)+.5)));
        }
        return out;
    }
}
