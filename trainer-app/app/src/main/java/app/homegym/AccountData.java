package app.homegym;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/** Transient display values for one open account. Never added to the household snapshot. */
final class AccountData {
    String first="",last="",username="",email="",weight="",height="",birth="",gender="";
    String goal="",description="",level="",days="",duration="";
    long volume=-1,workouts=-1,movements=-1,programs=-1;
    int catalog;
    JSONObject row,effects;                            // as the server says them, for AccountEditor
    final List<Weight> calibration=new ArrayList<>();

    static final class Weight {
        final String name;
        final long pounds;
        Weight(String name,long pounds){this.name=name;this.pounds=pounds;}
    }

    static AccountData read(Household.Member member) throws Exception {
        try(HouseholdRoute.Snapshot route=new HouseholdRoute.Snapshot(true);
            PiClient client=new PiClient(member.profileId,member.name)) {
            if(!member.uid.equals(client.uid))throw new IOException("Account changed");
            AccountData data=read(client);
            route.requireIntact();
            return data;
        }
    }
    static AccountData read(PiClient client) throws Exception {
        JSONObject profile=(JSONObject)client.get("/v6/api/users/userinfo");
        AccountData data=new AccountData();
        data.profile(client.uid,profile);
        Object stats=optional(client,"/v6/users/"+client.uid+"/statistics");
        if(stats instanceof JSONObject)data.statistics(client.uid,(JSONObject)stats);
        Object options=optional(client,"/v6/api/training-effect-goals");
        if(options instanceof JSONObject)data.effects=(JSONObject)options;
        JSONArray goals=data.effects==null?null:data.effects.optJSONArray("goals");
        if(goals==null || goals.length()==0) {
            options=optional(client,"/v6/api/goals");
            if(options instanceof JSONArray)goals=(JSONArray)options;
        }
        if(goals!=null)data.goals(client.uid,profile,goals);
        Object catalog=optional(client,"/v6/api/movements");
        if(catalog instanceof JSONArray) {
            Object rows=optional(client,"/v6/api/users/"+client.uid+"/calibration-activities");
            data.movements(client.uid,(JSONArray)catalog,rows instanceof JSONArray?(JSONArray)rows:null);
        }
        return data;
    }

    private static Object optional(PiClient client,String path) throws InterruptedException {
        if(Thread.currentThread().isInterrupted())throw new InterruptedException();
        try {return client.get(path);}
        catch(IOException unavailable){return null;}
    }

    private static String text(JSONObject row,String key) {
        Object field=row==null?null:row.opt(key);
        return field instanceof String?((String)field).trim():"";
    }

    void profile(String uid,JSONObject row) throws IOException {
        if(!uid.equals(row.opt("id")))throw new IOException("Account changed");
        this.row=row;
        first=text(row,"firstName");last=text(row,"lastName");
        username=text(row,"username");email=text(row,"email");
        int pounds=row.optInt("weightPounds"),inches=row.optInt("heightInches");
        if(pounds>0)weight=pounds+"lbs";
        if(inches>0)height=(inches/12)+"' "+(inches%12)+"\"";
        String iso=text(row,"dateOfBirth");
        if(iso.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}"))
            birth=iso.substring(5,7)+"/"+iso.substring(8)+"/"+iso.substring(2,4);
        String selection=text(row,"gender").toUpperCase(Locale.US);
        if("MALE".equals(selection)||"M".equals(selection))gender="M";
        else if("FEMALE".equals(selection)||"F".equals(selection))gender="F";
        else if("NON-BINARY".equals(selection))gender="NB";
        level=text(row,"level");
        int n=row.optInt("workoutsPerWeek");
        if(n>0)days=n+(n==1?" day":" days")+" per week";
        int min=row.optInt("workoutDurationMin")/60,max=row.optInt("workoutDurationMax")/60;
        if(max>0 && max>=min)duration=(min>0 && min<max?min+"-":"")+max+" min";
        else if(min>0 && max==0)duration=min+"+ min";
    }

    private static long total(JSONObject stats,String key) {
        JSONObject block=stats.optJSONObject(key);
        return block==null?-1:block.optLong("total",-1);
    }
    void statistics(String uid,JSONObject stats) {
        if(!stats.isNull("userId") && !uid.equals(stats.opt("userId")))return;
        volume=total(stats,"volume");workouts=total(stats,"workouts");
        movements=total(stats,"movements");programs=total(stats,"programs");
    }

    void goals(String uid,JSONObject profile,JSONArray options) {
        String id=text(profile,"goalId");
        if(!uid.equals(profile.opt("id")) || id.isEmpty())return;
        Map<String,String> names=new HashMap<>();
        for(int i=0;i<options.length();i++){
            JSONObject row=options.optJSONObject(i);
            String key=text(row,"id"),label=text(row,"name");
            if(key.isEmpty() || label.isEmpty())continue;
            names.put(key,label);
            if(id.equals(key)){
                goal=label;
                description=text(row,"description");
            }
        }
        JSONArray choices=profile.optJSONArray("goals");
        if(choices==null || goal.isEmpty())return;
        List<String> subGoals=new ArrayList<>();
        for(int tier=2;tier<=3;tier++)for(int i=0;i<choices.length();i++){
            JSONObject row=choices.optJSONObject(i);
            if(row==null || row.optInt("tier")!=tier ||
                    (!row.isNull("userID") && !uid.equals(row.opt("userID"))))continue;
            String label=names.get(text(row,"goalID"));
            if(label!=null && !goal.equals(label) && !subGoals.contains(label))subGoals.add(label);
        }
        if(!subGoals.isEmpty()) {
            if(!description.isEmpty())description+="\n";
            description+="Sub Goals: "+subGoals.get(0);
            for(int i=1;i<subGoals.size();i++)description+=", "+subGoals.get(i);
        }
    }

    void movements(String uid,JSONArray items,JSONArray activities) {
        Map<String,String> names=new HashMap<>();
        for(int i=0;i<items.length();i++) {
            JSONObject row=items.optJSONObject(i);
            String id=text(row,"id");
            if(id.isEmpty() || PiPlans.REST.equals(id) || row.optBoolean("isGeneric"))continue;
            names.put(id,text(row,"name"));
        }
        catalog=names.size();
        if(activities==null)return;
        TreeMap<Integer,Weight> ordered=new TreeMap<>();
        for(int i=0;i<activities.length();i++){
            JSONObject row=activities.optJSONObject(i);
            if(row==null || !uid.equals(row.opt("userId")) || !row.optBoolean("current"))continue;
            String name=names.get(text(row,"movementId"));
            long pounds=Math.round(row.optDouble("targetBaseWeight",0));
            if(name==null || name.isEmpty() || pounds<=0)continue;
            int order=row.optInt("order",i);
            if(ordered.put(order,new Weight(name,pounds))!=null)return;
        }
        calibration.addAll(ordered.values());
    }
}
