package app.homegym;

import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Active calories of a workout nobody's watch measured, or only a part of it. Our own fit to workouts with a
 *  watch: the time of the sets and of the rests between them, at 3.6 times the resting rate of the person. What the cables did and how
 *  heavy it was was tried as well and made the number worse, floor work costs the same per minute, so none of it is in here.
 *  Months it had not seen: off by a fifth on average.
 *  It is worked out for the page and never saved as calories: the saved form knows only "measured by the watch" and "said by the trainer",
 *  and the iPhone app writes what it finds there into Apple Health. */
final class Burn {
    static final double BUSY=3.6,LONG=3.1,REFERENCE=1.03,POWER=.66;
    private static final long GAP=300000,IDLE=900000;          // a rest counts in full up to here, then a while at the lower rate, then not
    private static final long LATE=180000;                     // a watch that comes this late has missed something

    /** What is known of the person. */
    static final class Body {
        final double rate;                                     // kcal a minute at rest (Mifflin-St Jeor)
        private Body(double rate){this.rate=rate;}
        /** null = weight or height is not in the account. */
        static Body of(int pounds,int inches,String birth,String gender,long now) {
            if(pounds<60 || pounds>700 || inches<40 || inches>96)return null;
            double age=35;
            if(birth!=null && birth.matches("\\d{4}-\\d{2}-\\d{2}.*"))
                age=Math.max(12,Math.min(95,1970+now/31556952000.-Integer.parseInt(birth.substring(0,4))-(Integer.parseInt(birth.substring(5,7))-.5)/12));
            String g=gender==null?"":gender.trim().toUpperCase(java.util.Locale.US);
            double sex=g.equals("M") || g.equals("MALE")?5:g.equals("F") || g.equals("FEMALE")?-161:-78;
            return new Body((10*pounds*.45359237+6.25*inches*2.54-5*age+sex)/1440);
        }
        double busy(double minutes){return minutes*rate*Math.pow(rate/REFERENCE,POWER);}
    }
    /** The account as the home server sends it, kept for a workout without a connection. */
    static void learn(SharedPreferences prefs,String uid,JSONObject account) {
        String s=account.optInt("weightPounds")+"|"+account.optInt("heightInches")+"|"+text(account,"dateOfBirth")+"|"+text(account,"gender");
        if(Body.of(account.optInt("weightPounds"),account.optInt("heightInches"),"","",0)!=null)prefs.edit().putString("body."+uid,s).apply();
        else if(!prefs.contains("body."+uid))prefs.edit().putString("body."+uid,"").apply();      // asked, and there is nothing
    }
    /** Said in place of a number. Before the account was ever read here, nobody is sent to enter what may be there already. */
    static String blank(SharedPreferences prefs,String uid){return prefs.contains("body."+uid)?BLANK:UNREAD;}
    static Body body(SharedPreferences prefs,String uid) {
        String[] s=prefs.getString("body."+uid,"").split("\\|",-1);
        try {return s.length!=4?null:Body.of(Integer.parseInt(s[0]),Integer.parseInt(s[1]),s[2],s[3],System.currentTimeMillis());}
        catch(NumberFormatException damaged){return null;}
    }

    final long kcal,measured;                                  // measured: the part of the watch, -1 = none
    final boolean estimated;
    final String words;
    private Burn(double kcal,double measured,boolean estimated,String words) {
        this.kcal=LiftHistory.round(kcal);this.measured=measured<0?-1:LiftHistory.round(measured);this.estimated=estimated;this.words=words;
    }
    /** Said in place of a number while the account has no height or weight. */
    static final String UNREAD="This trainer has not read your account from your home server yet. Once it has, this is estimated from your height and weight.";
    static final String BLANK="Put your height and weight into your account, and this is estimated from your next workout on. A watch measures it without them.";
    private static final String HOW="Estimated from how long you trained and the body data in your account, usually within 20 %. ";

    /** null = nothing to say. here = lifted on this trainer: a saved number is the watch's then. */
    static Burn of(JSONObject s,Body b,boolean here) {
        long saved=LiftSummary.calories(s);
        if(!here && saved>=0)return new Burn(saved,-1,false,"As saved in your history.");
        List<long[]> sets=sets(s);
        long begin=time(s.optString("UTCTimestamp")),end=time(s.optString("endTime"));
        if(!sets.isEmpty()){begin=begin<=0?sets.get(0)[0]:Math.min(begin,sets.get(0)[0]);end=Math.max(end,sets.get(sets.size()-1)[1]);}
        boolean known=b!=null && !sets.isEmpty();
        if(saved>=0) {
            Burn all=new Burn(saved,saved,false,"Active calories, measured by your watch during the workout.");
            long came=firstBeat(s);
            if(!known || came-begin<LATE)return all;
            // Its number is the sum since its own start. It may have run all the time and only the link came late: then it already fits the whole.
            double whole=spent(sets,begin,end,begin,end,b),missed=spent(sets,begin,end,begin,came,b),rest=whole-missed;
            if(missed<1 || Math.abs(Math.log(Math.max(saved,1)/whole))<=Math.abs(Math.log(Math.max(saved,1)/Math.max(rest,1))))return all;
            return new Burn(saved+missed,saved,true,"Your watch joined after "+minutes(came-begin)+" and measured "+saved+" Cal. The time before is estimated at "
                    +LiftHistory.round(missed)+" Cal.");
        }
        if(!known)return null;
        JSONObject part=s.optJSONObject("watchPart");
        long until=part==null?0:time(part.optString("until"));
        if(until>begin && until<end) {
            double kcal=part.optDouble("kcal",0),left=spent(sets,begin,end,until,end,b);
            if(kcal>=1)return new Burn(kcal+left,kcal,true,"Your watch measured "+LiftHistory.round(kcal)+" Cal and left after "+minutes(until-begin)
                    +". The time after that is estimated at "+LiftHistory.round(left)+" Cal.");
        }
        double kcal=spent(sets,begin,end,begin,end,b);
        return kcal<1?null:new Burn(kcal,-1,true,HOW+"Wear a watch to have it measured.");
    }

    /** kcal between two times of a workout. */
    static double spent(List<long[]> sets,long begin,long end,long from,long to,Body b) {
        double busy=0,slow=0;
        long last=begin;
        for(int i=0;i<=sets.size();i++) {
            long[] set=i<sets.size()?sets.get(i):new long[]{end,end};
            busy+=inside(last,Math.min(set[0],last+GAP),from,to);
            slow+=inside(last+GAP,Math.min(set[0],last+GAP+IDLE),from,to);
            busy+=inside(set[0],set[1],from,to);
            last=Math.max(last,set[1]);
        }
        return b.busy((busy*BUSY+slow*LONG)/60000);
    }
    private static double inside(long a,long b,long from,long to){return Math.max(0,Math.min(b,to)-Math.max(a,from));}

    /** Begin and end of every set, one after the other; two arms in turn or two sets at once count once. */
    static List<long[]> sets(JSONObject s) {
        List<long[]> all=new ArrayList<>(),out=new ArrayList<>();
        JSONArray groups=s.optJSONArray("movementSets");
        for(int i=0;groups!=null && i<groups.length();i++) {
            JSONArray sets=groups.optJSONObject(i)==null?null:groups.optJSONObject(i).optJSONArray("sets");
            for(int k=0;sets!=null && k<sets.length();k++)collect(sets.optJSONObject(k),all);
        }
        Collections.sort(all,(a,b)->Long.compare(a[0],b[0]));
        for(long[] a:all) {
            long[] before=out.isEmpty()?null:out.get(out.size()-1);
            if(before!=null && a[0]<=before[1])before[1]=Math.max(before[1],a[1]);
            else out.add(a);
        }
        return out;
    }
    private static void collect(JSONObject set,List<long[]> to) {
        if(set==null)return;
        long a=time(set.optString("beginTime")),b=time(set.optString("endTime"));
        // Rows of the server may leave out the end; the seconds under load are always there.
        if(a>1e12 && b<=a)b=a+1000L*Math.max(0,Math.min(3600,set.optInt("duration")));
        if(a>1e12 && b>a && b-a<=3600000)to.add(new long[]{a,b});
        else for(String side:new String[]{"leftSideMovementSet","rightSideMovementSet"})if(set.optJSONObject(side)!=null)collect(set.optJSONObject(side),to);
    }
    private static long firstBeat(JSONObject s) {
        JSONObject heart=s.optJSONObject("workoutHeartRate");
        JSONArray beats=heart==null?null:heart.optJSONArray("workoutHeartRateValues");
        return beats==null || beats.length()==0?0:time(beats.optJSONObject(0).optString("timestamp"));
    }
    private static String minutes(long ms){long m=Math.max(1,Math.round(ms/60000.));return m==1?"1 minute":m+" minutes";}
    private static long time(String iso){try {return iso==null || iso.length()<19?0:Records.time(iso);}catch(RuntimeException odd){return 0;}}
    private static String text(JSONObject o,String key){return o.isNull(key)?"":o.optString(key).replace("|","");}
}
