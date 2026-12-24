package app.homegym;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The coaching cues of one turn: which of them came true, which one is shown, and whether it is spoken. The conditions and the words
 *  come from the home server. A condition is looked at when one of its numbers changed; what comes true within
 *  0.8 s competes, the most important one is shown; every rep and every cue gets the screen once in a set. All that came true is saved.
 *  Main thread, no clock of its own, no say about weight. */
final class CueRules {
    static final int SHOWN_MS=5000;
    private static final int GATHER_MS=800,LAST_MS=5000;

    /** One condition and its words. */
    static final class Rule {
        final String id,text,male,female;              // male, female: names of the recordings, "" = none
        final Set<String> movements=new HashSet<>();
        private final String expression,version,category;
        private final int priority;
        private final Term when;
        private final Set<String> names=new HashSet<>();
        private Rule(JSONObject o) throws JSONException {
            id=o.getString("id");expression=o.getString("expression");version=o.optString("formFeedbackVersion");
            JSONArray of=o.getJSONArray("movementIds");
            for(int i=0;i<of.length();i++)movements.add(of.getString(i));
            JSONObject c=o.optJSONObject("category"),said=o.getJSONArray("texts").getJSONObject(0);
            category=c==null?"":c.optString("name");priority=c==null?0:c.optInt("priority");
            text=said.getString("text").trim();
            String m="",f="";
            JSONArray voices=said.optJSONArray("audios");
            for(int i=0;voices!=null && i<voices.length();i++) {
                JSONObject v=voices.getJSONObject(i);
                String clip=v.optString("id");
                if(!clip.matches("[0-9a-f-]{36}"))continue;
                if(v.optString("type").equalsIgnoreCase("male"))m=clip;else f=clip;
            }
            male=m;female=f;
            when=new Reader(expression,names).all();
            if(text.isEmpty())throw new JSONException("No words");
        }
    }
    /** Skips what it does not understand: one new kind of condition must not cost the others. */
    static List<Rule> read(JSONArray served) {
        List<Rule> all=new ArrayList<>();
        for(int i=0;i<served.length();i++) {
            try {all.add(new Rule(served.getJSONObject(i)));}
            catch(JSONException | IllegalArgumentException unknown){/* left out */}
        }
        return all;
    }

    /** A cue that came true. */
    static final class Tip {
        final Rule rule;
        final int rep;                                 // the rep it is about; 0 = nothing is counted
        private final long wallMs;
        private final String why;
        boolean shown,aloud;
        private Tip(Rule rule,int rep,long wallMs,String why){this.rule=rule;this.rep=rep;this.wallMs=wallMs;this.why=why;}
        /** For the saved set. reps: what was counted in the end. */
        JSONObject json(int reps) {
            try {
                JSONObject o=new JSONObject().put("feedback",rule.text).put("triggerId",rule.id).put("version",rule.version)
                        .put("repNumber",Math.min(rep,reps)).put("priority",rule.priority).put("category",rule.category)
                        .put("sectionName","MovementFormFeedback").put("expression",rule.expression).put("expressionEvaluated",why)
                        .put("triggeredAt",LiftPayload.utc(wallMs)).put("shownInSetSummary",shown);
                // Without reps the same cue may come more than once.
                return rep>0?o:o.put("id",java.util.UUID.nameUUIDFromBytes((rule.id+wallMs).getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString());
            } catch(JSONException impossible){throw new IllegalStateException(impossible);}
        }
    }

    final int turn;
    /** Goes to RepCounter with the rules of the turn. null = this movement has no cues. */
    final CueMotion motion;
    private final Map<String,Set<Rule>> watching=new HashMap<>();      // by the number they look at
    private final boolean counts;
    private final int goal,seconds;
    private final Map<String,Tip> said=new LinkedHashMap<>();
    private final Set<String> usedCues=new HashSet<>();
    private final Set<Integer> usedReps=new HashSet<>();
    private final List<Tip> waiting=new ArrayList<>();
    private long since;
    private Map<String,Object> values=new HashMap<>();
    private int earlier,reps;                          // reps before this stretch; all so far
    private long beganMs;

    CueRules(int turn,String movementId,List<Rule> all,boolean counts,int goal,int seconds) {
        this.turn=turn;this.counts=counts;this.goal=goal;this.seconds=seconds;
        boolean any=false;
        for(Rule r:all)if(r.movements.contains(movementId)) {
            any=true;
            for(String name:r.names) {
                Set<Rule> of=watching.get(name);
                if(of==null)watching.put(name,of=new LinkedHashSet<>());
                of.add(r);
            }
        }
        motion=any?new CueMotion(!counts):null;
    }

    /** Weight came on. repsAlready: from earlier stretches of this turn. */
    void begin(int repsAlready) {
        values=new HashMap<>();earlier=reps=repsAlready;
        beganMs=motion==null?-1:motion.begun();
    }
    /** What the cables did, as far as it belongs before the rep after this one. */
    void moved(int repsSoFar,long now,long wall) {
        if(motion==null)return;
        for(CueMotion.Fact f;(f=motion.next(repsSoFar))!=null;)news(f.values,now,wall);
    }
    void rep(RepResult r,long now,long wall) {
        if(motion==null)return;
        moved(r.number-1,now,wall);
        if(beganMs<0)beganMs=r.beginMs;
        Map<String,Object> v=new LinkedHashMap<>();
        v.put("RepCountSinceSetResumed",r.number-earlier);v.put("CompletedRepsSinceSetResumed",r.number-earlier);
        v.put("LastRepEndTimeMCB",r.endMs);v.put("MinPosition",r.low);
        v.put("LeftArmUsage",arm(r.leftArm));v.put("RightArmUsage",arm(r.rightArm));
        v.put("MinROM",r.lowInRange);v.put("MaxROM",r.highInRange);
        news(v,now,wall);
    }
    private static int arm(String use){return "Grounded".equals(use)?0:"ExtendedMoving".equals(use)?1:"ExtendedNotMoving".equals(use)?2:-1;}

    private void news(Map<String,Object> v,long now,long wall) {
        Set<Rule> look=new LinkedHashSet<>();
        for(Map.Entry<String,Object> e:v.entrySet()) {
            Set<Rule> of=watching.get(e.getKey());
            if(of!=null && !same(e.getValue(),values.get(e.getKey())))look.addAll(of);
        }
        values.putAll(v);
        if(!look.isEmpty()) {
            Map<String,BigDecimal> numbers=new HashMap<>();
            for(Map.Entry<String,Object> e:values.entrySet())numbers.put(e.getKey(),number(e.getValue()));
            for(Rule r:look)if(holds(r,numbers))came(r,now,wall);
        }
        // Only now: the rep that reaches the goal is still judged.
        Object n=values.get("RepCountSinceSetResumed"),end=values.get("LastRepEndTimeMCB");
        if(n!=null)reps=earlier+(Integer)n;
        values.put("CompletedSetGoal",goal>=1 && goal<=reps || seconds>0 && end!=null && ((Long)end-beganMs)/1000.0>=seconds);
    }
    private static boolean same(Object a,Object b) {
        BigDecimal x=number(a),y=number(b);
        return x==null || y==null?a==b:x.compareTo(y)==0;
    }
    /** Five decimals, true = 1; null = not known. */
    private static BigDecimal number(Object o) {
        if(o==null)return null;
        if(o instanceof Boolean)return (Boolean)o?BigDecimal.ONE:BigDecimal.ZERO;
        double d=((Number)o).doubleValue();
        if(Double.isNaN(d) || Double.isInfinite(d))return null;
        return new BigDecimal(o.toString()).setScale(5,RoundingMode.HALF_UP);
    }
    /** A number that is missing answers no, wherever it stands. */
    private static boolean holds(Rule r,Map<String,BigDecimal> numbers) {
        for(String name:r.names)if(numbers.get(name)==null)return false;
        return r.when.value(numbers).signum()!=0;
    }
    private void came(Rule r,long now,long wall) {
        StringBuilder why=new StringBuilder();
        r.when.write(why,values);
        Tip tip=new Tip(r,counts?reps+1:0,wall,why.toString());
        String key=counts?tip.rep+"/"+r.id:wall+"/"+r.id;
        Tip old=said.get(key);
        tip.shown=old!=null && old.shown;              // the same once more, with newer numbers
        said.put(key,tip);
        if(waiting.isEmpty())since=now;
        waiting.add(tip);
    }

    /** The cue for the screen, once the others had time to come. atOnce: the stretch is over. leftMs: to the end of a set by the clock. */
    Tip due(long now,boolean atOnce,long leftMs) {
        if(waiting.isEmpty() || !atOnce && now-since<GATHER_MS)return null;
        Tip best=null;
        for(Tip t:waiting)if(!usedReps.contains(t.rep) && !usedCues.contains(t.rule.id) && (best==null || t.rule.priority>best.rule.priority))best=t;
        waiting.clear();
        if(best==null)return null;
        usedReps.add(best.rep);usedCues.add(best.rule.id);
        best.aloud=seconds>0?leftMs>LAST_MS:goal<=0 || best.rep<goal-1;     // the last reps belong to the count
        return best;
    }
    /** The newest version of every cue of this turn, in the order they came. */
    List<Tip> said(){return new ArrayList<>(said.values());}
    /** It is on the screen. */
    void seen(Tip tip) {
        tip.shown=true;
        for(Tip t:said.values())if(t.rule==tip.rule && t.rep==tip.rep)t.shown=true;
    }

    // ---------------------------------------------------------------- conditions

    /** && || == > >= < <= + - * with the usual order, numbers, names and brackets; yes = 1. */
    private abstract static class Term {
        abstract BigDecimal value(Map<String,BigDecimal> v);
        /** With the numbers behind the names, for the history. */
        abstract void write(StringBuilder s,Map<String,Object> v);
        static BigDecimal yes(boolean b){return b?BigDecimal.ONE:BigDecimal.ZERO;}
    }
    private static final class Both extends Term {
        final String sign;final Term a,b;
        Both(String sign,Term a,Term b){this.sign=sign;this.a=a;this.b=b;}
        @Override BigDecimal value(Map<String,BigDecimal> v) {
            BigDecimal x=a.value(v),y=b.value(v);
            switch(sign) {
                case "&&":return yes(x.signum()!=0 && y.signum()!=0);
                case "||":return yes(x.signum()!=0 || y.signum()!=0);
                case "==":return yes(x.compareTo(y)==0);
                case ">":return yes(x.compareTo(y)>0);
                case "<":return yes(x.compareTo(y)<0);
                case ">=":return yes(x.compareTo(y)>=0);
                case "<=":return yes(x.compareTo(y)<=0);
                case "+":return x.add(y,MathContext.DECIMAL32);
                case "-":return x.subtract(y,MathContext.DECIMAL32);
                default:return x.multiply(y,MathContext.DECIMAL32);
            }
        }
        @Override void write(StringBuilder s,Map<String,Object> v){a.write(s,v);s.append(sign).append(' ');b.write(s,v);}
    }
    private static final class One extends Term {
        final String name;final BigDecimal number;final Term inner;final boolean minus;
        One(String name,BigDecimal number,Term inner,boolean minus){this.name=name;this.number=number;this.inner=inner;this.minus=minus;}
        @Override BigDecimal value(Map<String,BigDecimal> v) {
            BigDecimal x=inner!=null?inner.value(v):number!=null?number:v.get(name);
            return minus?x.negate():x;
        }
        @Override void write(StringBuilder s,Map<String,Object> v) {
            if(minus){s.append("-u ");inner.write(s,v);}
            else if(inner!=null){s.append("( ");inner.write(s,v);s.append(") ");}
            else if(name!=null && number==null)s.append(name).append('(').append(v.get(name)).append(") ");
            else s.append(name).append(' ');
        }
    }
    /** Reads one condition; throws IllegalArgumentException for anything else. */
    private static final class Reader {
        private static final String[][] SIGNS={{"||"},{"&&"},{"=="},{">=","<=",">","<"},{"+","-"},{"*"}};
        private final String s;
        private final Set<String> names;
        private int at;
        Reader(String s,Set<String> names){this.s=s;this.names=names;}
        Term all() {
            Term t=rank(0);
            gap();
            if(at<s.length())throw new IllegalArgumentException(s);
            return t;
        }
        private Term rank(int r) {
            if(r==SIGNS.length)return one();
            Term t=rank(r+1);
            for(String sign;(sign=sign(r))!=null;)t=new Both(sign,t,rank(r+1));
            return t;
        }
        private String sign(int r) {
            gap();
            for(String sign:SIGNS[r])if(s.startsWith(sign,at)){at+=sign.length();return sign;}
            return null;
        }
        private Term one() {
            gap();
            if(at>=s.length())throw new IllegalArgumentException(s);
            char c=s.charAt(at);
            if(c=='-'){at++;return new One(null,null,one(),true);}
            if(c=='(') {
                at++;
                Term t=rank(0);
                gap();
                if(at>=s.length() || s.charAt(at++)!=')')throw new IllegalArgumentException(s);
                return new One(null,null,t,false);
            }
            int from=at;
            while(at<s.length() && (Character.isLetterOrDigit(s.charAt(at)) || s.charAt(at)=='_' || s.charAt(at)=='.'))at++;
            String word=s.substring(from,at);
            if(word.isEmpty())throw new IllegalArgumentException(s);
            if(Character.isDigit(c) || c=='.')return new One(word,new BigDecimal(word),null,false);
            names.add(word);
            return new One(word,null,null,false);
        }
        private void gap(){while(at<s.length() && Character.isWhitespace(s.charAt(at)))at++;}
    }
}
