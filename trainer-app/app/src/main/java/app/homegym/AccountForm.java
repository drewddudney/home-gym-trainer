package app.homegym;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.GregorianCalendar;
import java.util.List;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** What somebody may change about himself: what was typed, why it cannot be right, and the words for the home server.
 *  Height and body weight go into arm heights and calories, so a slip of the finger must not get through. */
final class AccountForm {
    private AccountForm(){}
    enum Field {
        FIRST("First name",true),LAST("Last name",true),WEIGHT("Body weight",false),HEIGHT("Height",false),BIRTH("Date of birth",false);
        final String title;final boolean letters;
        Field(String title,boolean letters){this.title=title;this.letters=letters;}
        int room(){return letters?40:this==BIRTH?8:3;}
    }
    static final int LIGHT=50,HEAVY=600,SHORT=48,TALL=90,YOUNG=10,OLD=110;   // SHORT and TALL: what the arm heights are made for
    static final String[] LEVELS={"BEGINNER","INTERMEDIATE","ADVANCED"},LEVEL_NAMES={"Beginner","Intermediate","Advanced"};
    static final String[] GENDERS={"FEMALE","MALE","NON-BINARY",""},GENDER_NAMES={"Female","Male","Non-binary","No answer"};
    /** In minutes. The server knows exactly these. */
    static final int[][] SPANS={{15,30},{30,45},{45,60}};

    static String clean(String s){return s==null?"":s.trim().replaceAll("\\s+"," ");}

    /** What the field shows while it is typed: only digits are kept, the signs between them come by themselves. */
    static String shown(Field f,String typed) {
        if(f.letters)return typed;
        if(typed.isEmpty())return f==Field.BIRTH?"MM/DD/YYYY":f==Field.HEIGHT?"feet, then inches":"pounds";
        if(f==Field.WEIGHT)return typed+" lb";
        if(f==Field.HEIGHT)return typed.charAt(0)+"' "+(typed.length()>1?typed.substring(1)+"\"":"");
        String blank="MMDDYYYY",s=typed+blank.substring(typed.length());
        return s.substring(0,2)+"/"+s.substring(2,4)+"/"+s.substring(4);
    }
    /** The digits or letters of what is stored now. */
    static String typed(Field f,JSONObject account) {
        switch(f) {
            case FIRST:return string(account,"firstName");
            case LAST:return string(account,"lastName");
            case WEIGHT:{long w=Math.round(account.optDouble("weightPounds",0));return w>0 && w<1000?Long.toString(w):"";}
            case HEIGHT:{long h=Math.round(account.optDouble("heightInches",0));return h>=12 && h<120?h/12+""+h%12:"";}
            default:String d=string(account,"dateOfBirth");
                return d.matches("\\d{4}-\\d{2}-\\d{2}")?d.substring(5,7)+d.substring(8)+d.substring(0,4):"";
        }
    }
    private static String string(JSONObject o,String key){Object v=o.opt(key);return v instanceof String?(String)v:"";}

    static int inches(String typed) {
        if(typed.isEmpty())return 0;
        int in=typed.length()>1?Integer.parseInt(typed.substring(1)):0;
        return in>11?-1:(typed.charAt(0)-'0')*12+in;
    }
    /** "" = this can be saved. others: the first names of everybody else here. */
    static String wrong(Field f,String typed,List<String> others,Calendar today) {
        switch(f) {
            case FIRST:
                String name=clean(typed);
                if(name.isEmpty())return "Type a name";
                for(String o:others)if(o.trim().equalsIgnoreCase(name))return "Somebody here already has this name";
                if(Guest.NAME.equalsIgnoreCase(name))return "That name is for visitors";
                return "";
            case LAST:return "";
            case WEIGHT:
                if(typed.isEmpty())return "Type your weight in pounds";
                int lb=Integer.parseInt(typed);
                return lb<LIGHT || lb>HEAVY?"Between "+LIGHT+" and "+HEAVY+" lb":"";
            case HEIGHT:
                if(typed.isEmpty())return "Type feet, then inches: 507 or 57 is 5' 7\"";
                int in=inches(typed);
                return in<0?"Inches go from 0 to 11":in<SHORT || in>TALL?"Between 4' 0\" and 7' 6\"":"";
            default:
                if(typed.length()<8)return "Month, day and all four digits of the year";
                Calendar day=day(typed);
                if(day==null)return "There is no such day";
                int age=age(day,today);
                return age<YOUNG || age>OLD?"Check the year":"";
        }
    }
    private static Calendar day(String mdy) {
        Calendar c=new GregorianCalendar();
        c.clear();c.setLenient(false);
        c.set(Integer.parseInt(mdy.substring(4)),Integer.parseInt(mdy.substring(0,2))-1,Integer.parseInt(mdy.substring(2,4)));
        try {c.getTimeInMillis();return c;} catch(IllegalArgumentException none){return null;}
    }
    static int age(Calendar born,Calendar today) {
        int years=today.get(Calendar.YEAR)-born.get(Calendar.YEAR),m=today.get(Calendar.MONTH)-born.get(Calendar.MONTH);
        return m<0 || m==0 && today.get(Calendar.DAY_OF_MONTH)<born.get(Calendar.DAY_OF_MONTH)?years-1:years;
    }
    /** Only what changes: everything else on the server stays as it is. */
    static JSONObject body(Field f,String typed) throws JSONException {
        JSONObject o=new JSONObject();
        switch(f) {
            case FIRST:return o.put("firstName",clean(typed));
            case LAST:return o.put("lastName",clean(typed));
            case WEIGHT:return o.put("weightPounds",Integer.parseInt(typed));
            case HEIGHT:return o.put("heightInches",inches(typed));
            default:return o.put("dateOfBirth",typed.substring(4)+"-"+typed.substring(0,2)+"-"+typed.substring(2,4));
        }
    }
    static JSONObject span(int i) throws JSONException {
        return new JSONObject().put("workoutDurationMin",SPANS[i][0]*60).put("workoutDurationMax",SPANS[i][1]*60);
    }
    /** Does the server now say what was sent? */
    static boolean holds(JSONObject account,JSONObject sent) {
        for(java.util.Iterator<String> i=sent.keys();i.hasNext();) {
            String k=i.next();
            Object want=sent.opt(k),is=account.opt(k);
            if(want instanceof Number?!(is instanceof Number) || ((Number)is).doubleValue()!=((Number)want).doubleValue()
                    :!want.equals(is) && !(want.equals("") && account.isNull(k)))return false;
        }
        return true;
    }
    /** Two letters for the round badge. */
    static String initials(String first,String last){return initial(first)+initial(last);}
    private static String initial(String s){return s.isEmpty()?"":s.substring(0,s.offsetByCodePoints(0,1)).toUpperCase(Locale.US);}

    // ---------------------------------------------------------------- goals

    /** One goal that leads, at most one behind it and at most two more. Which ones go together the server says. */
    static final class Goals {
        final List<String> leads=new ArrayList<>(),more=new ArrayList<>();
        String lead="",second="";
        private final JSONObject names=new JSONObject(),about=new JSONObject(),relations=new JSONObject();

        /** effects: the server's answer about training goals. */
        Goals(JSONObject account,JSONObject effects) throws JSONException {
            JSONArray all=effects.getJSONArray("goals"),links=effects.getJSONArray("relations");
            for(int i=0;i<all.length();i++) {
                JSONObject g=all.getJSONObject(i);
                if(!g.optBoolean("active",true) || string(g,"name").isEmpty())continue;
                names.put(g.getString("id"),g.getString("name"));
                about.put(g.getString("id"),string(g,"description"));
            }
            for(int i=0;i<links.length();i++) {
                JSONObject r=links.getJSONObject(i);
                String id=r.getString("id");
                if(!names.has(id))continue;
                relations.put(id,r);leads.add(id);
            }
            lead=string(account,"goalId");
            JSONArray now=account.optJSONArray("goals");
            for(int i=0;now!=null && i<now.length();i++) {
                JSONObject g=now.optJSONObject(i);
                if(g==null)continue;
                if(g.optInt("tier")==2)second=string(g,"goalID");
                else if(g.optInt("tier")==3)more.add(string(g,"goalID"));
            }
            fit();
        }
        String name(String id){return names.optString(id);}
        String about(String id){return about.optString(id);}
        List<String> seconds(){return choices("secondary");}
        List<String> mores(){return choices("tertiary");}
        private List<String> choices(String tier) {
            List<String> ids=new ArrayList<>();
            JSONObject r=relations.optJSONObject(lead);
            JSONArray a=r==null?null:r.optJSONArray(tier);
            for(int i=0;a!=null && i<a.length();i++)if(names.has(a.optString(i)) && !a.optString(i).equals(lead))ids.add(a.optString(i));
            return ids;
        }
        /** The smaller goals stay only as long as they go with the one that leads. */
        private void fit() {
            if(!seconds().contains(second))second="";
            more.retainAll(mores());
            more.remove(second);
            while(more.size()>2)more.remove(more.size()-1);
        }
        void lead(String id){lead=id;fit();}
        void second(String id){second=second.equals(id)?"":id;more.remove(second);}
        /** False: two are chosen already. */
        boolean more(String id) {
            if(more.remove(id))return true;
            if(more.size()>1)return false;
            if(second.equals(id))second="";
            return more.add(id);
        }
        boolean ready(){return leads.contains(lead);}
        JSONArray rows() throws JSONException {
            JSONArray a=new JSONArray().put(row(lead,1));
            if(!second.isEmpty())a.put(row(second,2));
            for(String id:more)a.put(row(id,3));
            return a;
        }
        private static JSONObject row(String id,int tier) throws JSONException{return new JSONObject().put("goalID",id).put("tier",tier);}
        static String key(JSONArray rows) {
            java.util.TreeSet<String> all=new java.util.TreeSet<>();
            for(int i=0;rows!=null && i<rows.length();i++){JSONObject r=rows.optJSONObject(i);if(r!=null)all.add(r.optInt("tier")+r.optString("goalID"));}
            return all.toString();
        }
    }
}
