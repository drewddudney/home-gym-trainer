package app.homegym;

import android.content.SharedPreferences;
import app.homegym.Model.Move;
import app.homegym.Model.Plan;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/** Last confirmed display suggestion per lifter and source recipe, never a motor setting.
 *  Kept to the thousandth of a pound per arm, so that the page and the dial round the same number; "weights.1" were whole pounds. */
final class WeightMemory {
    private static final int MOST=1_000_000;         // 1,000 lb
    private WeightMemory(){}
    static String key(Household.Member lifter,Plan plan) {
        if(lifter==null || plan.id.isEmpty() || !plan.recipeDigest.matches("[a-f0-9]{64}"))return "";
        String source=HouseholdEndpoint.STORE+"\n"+lifter.profileId+"\n"+lifter.uid+"\n"+plan.id;
        return "weights.2."+UUID.nameUUIDFromBytes(source.getBytes(StandardCharsets.UTF_8));
    }

    private static String old(String key){return key.replace("weights.2.","weights.1.");}

    static String encode(Plan p,double[] values) {
        int[] kept=new int[values==null?0:values.length];
        for(int i=0;i<kept.length;i++)kept[i]=(int)Math.round(Math.max(Math.min(values[i],2000),-1)*1000);
        return encode(p,kept,MOST);
    }
    private static String encode(Plan p,int[] values,int most) {
        if(values.length!=p.moves.length || values.length>1024)return "";
        boolean any=false;
        StringBuilder out=new StringBuilder(p.recipeDigest);
        for(int i=0;i<values.length;i++) {
            if(values[i]<0 || values[i]>most || (p.moves[i].unweighted && values[i]!=0))return "";
            any|=values[i]>0;
            out.append(',').append(values[i]);
        }
        return any?out.toString():"";
    }

    static double[] decode(Plan plan,String value){return decode(plan,value,MOST,1000);}
    private static double[] decode(Plan plan,String value,int most,double unit) {
        if(value==null || value.length()>9000 || !value.startsWith(plan.recipeDigest+","))return null;
        String[] parts=value.split(",",-1);
        if(parts.length!=plan.moves.length+1)return null;
        int[] row=new int[plan.moves.length];
        try {
            for(int i=0;i<row.length;i++)row[i]=Integer.parseInt(parts[i+1]);
        } catch(NumberFormatException damaged) {return null;}
        if(!encode(plan,row,most).equals(value))return null;
        double[] lb=new double[row.length];
        for(int i=0;i<lb.length;i++)lb[i]=row[i]/unit;
        return lb;
    }

    static void store(SharedPreferences prefs,Household.Member lifter,Plan plan,double[] suggestions) {
        String key=key(lifter,plan);
        if(key.isEmpty())return;
        String value=encode(plan,suggestions);
        if(!value.isEmpty() && !value.equals(prefs.getString(key,null)))
            prefs.edit().putString(key,value).remove(old(key)).apply();
    }
    static double[] read(SharedPreferences prefs,Household.Member lifter,Plan plan) {
        String key=key(lifter,plan);
        if(key.isEmpty())return null;
        try {
            double[] kept=decode(plan,prefs.getString(key,null));
            return kept!=null?kept:decode(plan,prefs.getString(old(key),null),Session.MAX_WEIGHT,1);
        }
        catch(ClassCastException damaged){return null;}
    }

    // Recommendation already includes this step's percentage. Cap the percentage
    // for recovery practice, without reducing a warm-up a second time.
    static int recovery(Move move,int pounds) {
        if(move.unweighted)return 0;
        if(pounds==Session.NEEDS_WEIGHT)return pounds;
        if(move.weightPercentage<=80)return pounds;
        return Math.max(Session.MIN_WEIGHT,Math.round(pounds*80f/move.weightPercentage));
    }
}
