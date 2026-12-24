package app.homegym;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import app.homegym.Model.Entry;
import app.homegym.Model.Record;

/** Home's trends and new bests of the movements with the bar, always the whole bar as on the dial. The home server
 *  counts pounds per arm, so for these movements its own rule is worked out here once more, from their complete history.
 *  Everything else of its answer stays as it is. */
final class BarLifts {
    /** In the stored dashboard: {movement: {name, points: [[day, as the server counts, whole bar]]}}, null = could not be read. */
    static final String KEY="homeBars";
    private static final int PAGE=100,SERIES=20,BEST_DAYS=60,ITEMS=4;
    private static final Map<String,Object[]> HELD=new ConcurrentHashMap<>();       // what it was read for, what was read; until the next start
    private BarLifts(){}

    /** {movement: the workouts} of those that need it: with the bar, and lifted in a workout whose sets the list has. */
    static Map<String,String> used(List<Record> history,Map<String,Boolean> bars) {
        Map<String,String> used=new HashMap<>();
        for(Record r:history)for(Entry e:r.entries) {
            String id=r.plan.moves[e.move].movementId,rows=used.get(id);
            if(e.weight>0 && bars.containsKey(id) && (rows==null || !rows.endsWith(r.id)))used.put(id,rows==null?r.id:rows+r.id);
        }
        return used;
    }
    static void read(PiClient client,JSONObject dash,List<Record> history) throws JSONException {
        Map<String,Boolean> bars=Recipes.bars();
        JSONObject all=new JSONObject();
        for(Map.Entry<String,String> m:used(history,bars).entrySet()) {
            String key=client.uid+"/"+m.getKey(),rows=m.getValue();
            Object[] held=HELD.get(key);
            if(held==null || !rows.equals(held[0]))try {
                HELD.put(key,held=new Object[]{rows,movement(client,PiClient.identifier(m.getKey()),bars)});
            } catch(Exception unavailable) {
                android.util.Log.w("GymLink","Bar history: "+unavailable);
                held=null;
            }
            all.put(m.getKey(),held==null?JSONObject.NULL:held[1]);
        }
        dash.put(KEY,all);
    }
    private static JSONObject movement(PiClient client,String id,Map<String,Boolean> bars) throws IOException, JSONException {
        JSONArray rows=new JSONArray();
        for(int offset=0,total=1;offset<total;offset+=PAGE) {
            JSONArray page=(JSONArray)client.get("/v6/api/users/"+client.uid+"/movements/"+id+"/summaries",PAGE,offset);
            if(offset==0)total=client.total;
            if(total<0 || total>10000 || total!=client.total || page.length()!=Math.min(PAGE,total-offset))throw new IOException("Movement history changed");
            for(int i=0;i<page.length();i++)rows.put(page.getJSONObject(i));
        }
        return points(rows,bars);
    }
    /** One point for each workout: its heaviest working set. */
    static JSONObject points(JSONArray workouts,Map<String,Boolean> bars) throws JSONException {
        JSONArray points=new JSONArray();
        String name="";
        for(int i=0;i<workouts.length();i++) {
            JSONObject w=workouts.getJSONObject(i);
            LiftHistory.bars(w,bars);
            JSONArray groups=w.getJSONArray("movementSets");
            for(int k=0;k<groups.length() && name.isEmpty();k++)name=groups.getJSONObject(k).optString("movementName").trim();
            JSONArray p=point(groups);
            if(p!=null)points.put(p);
        }
        return new JSONObject().put("name",name).put("points",points);
    }
    /** Null = nothing lifted, or a row does not say how heavy the bar was. */
    private static JSONArray point(JSONArray groups) throws JSONException {
        double raw=0;
        int bar=0;
        String begin="";
        for(int i=0;i<groups.length();i++) {
            JSONArray sets=groups.getJSONObject(i).optBoolean("offMachine")?null:groups.getJSONObject(i).optJSONArray("sets");
            for(int k=0;sets!=null && k<sets.length();k++) {
                JSONObject s=sets.getJSONObject(k);
                double lb=s.optBoolean("warmUp")?0:s.optDouble("weight",0);
                if(!(lb>0))continue;
                if(!s.has("barWeight"))return null;
                raw=Math.max(raw,lb);bar=Math.max(bar,s.getInt("barWeight"));
                String at=s.optString("beginTime");
                if(begin.isEmpty() || at.compareTo(begin)<0)begin=at;
            }
        }
        long at=Records.time(begin);
        if(raw<=0 || at<=0)return null;
        Calendar c=Calendar.getInstance();
        c.setTimeInMillis(at);
        return new JSONArray().put(DashboardStats.day(c)).put(raw).put(bar);
    }

    /** Puts the whole bar into what Home shows. lifted: summaries of workouts the server has not counted yet. */
    static void apply(DashboardStats s,JSONObject known,List<JSONObject> lifted) {
        for(Iterator<String> it=known.keys();it.hasNext();) {
            String id=it.next();
            JSONObject m=known.optJSONObject(id);
            List<double[]> points=new ArrayList<>();
            JSONArray rows=m==null?null:m.optJSONArray("points");
            for(int i=0;rows!=null && i<rows.length();i++) {
                JSONArray p=rows.optJSONArray(i);
                if(p!=null && p.length()==3 && p.optLong(0)<=s.today)points.add(new double[]{p.optLong(0),p.optDouble(1),p.optDouble(2)});
            }
            boolean counted=best(points,1,s.today)!=null;                 // the server has it among its new bests, shown or not
            for(JSONObject one:lifted)try {
                JSONArray groups=one.getJSONArray("movementSets"),mine=new JSONArray();
                for(int i=0;i<groups.length();i++)if(id.equals(groups.getJSONObject(i).optString("movementId")))mine.put(groups.getJSONObject(i));
                JSONArray p=point(mine);
                if(p!=null && m!=null)points.add(new double[]{p.getLong(0),p.getDouble(1),p.getDouble(2)});
            } catch(JSONException damaged) { /* this workout is not counted */ }
            trend(s,id,points);
            for(int i=s.records.size()-1;i>=0;i--)if(id.equals(s.records.get(i).movementId)){s.records.remove(i);counted=true;}
            int[] now=best(points,2,s.today);
            if(now!=null) {
                DashboardStats.Lift lift=new DashboardStats.Lift(m.optString("name"));
                lift.movementId=id;lift.previous=now[0];lift.best=now[1];
                s.records.add(lift);
            }
            s.bestCount+=(now!=null?1:0)-(counted?1:0);
        }
        DashboardStats.byGain(s.records);
        while(s.records.size()>ITEMS)s.records.remove(s.records.size()-1);
        s.bestCount=Math.max(s.bestCount,s.records.size());
    }
    private static void trend(DashboardStats s,String id,List<double[]> points) {
        Collections.sort(points,(a,b) -> a[0]!=b[0]?Double.compare(a[0],b[0]):Double.compare(a[2],b[2]));
        for(int i=s.recent.size()-1;i>=0;i--) {
            DashboardStats.Lift lift=s.recent.get(i);
            if(!id.equals(lift.movementId))continue;
            if(points.isEmpty()){s.recent.remove(i);continue;}
            lift.samples.clear();lift.best=0;
            for(int k=0;k<points.size();k++) {
                int lb=(int)Math.rint(points.get(k)[2]);
                lift.best=Math.max(lift.best,lb);
                if(k>=points.size()-SERIES)lift.samples.add(lb);
            }
        }
    }
    /** {before, now} when the heaviest set of the last 60 days beats everything before them. */
    private static int[] best(List<double[]> points,int column,long today) {
        double before=0,now=0;
        for(double[] p:points)if(p[0]<=today-BEST_DAYS)before=Math.max(before,p[column]);else if(p[0]<=today)now=Math.max(now,p[column]);
        return before>0 && now>before?new int[]{(int)Math.rint(before),(int)Math.rint(now)}:null;
    }
}
