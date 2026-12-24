package app.homegym;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/** Training programs as the home server tells them, cut down to what our pages show, and kept on this trainer for the time without
 *  it: one list per person ("programs-ID"), one file per program ("program-ID"). No screen code. */
final class Programs {
    private static final int PAGE=100,PAGES=5,LENGTHS=48;
    private Programs(){}

    static final class Card {
        String id="",title="",asset="",area="",level="",coach="";     // area: what all its workouts train together
        int weeks,perWeek,minutes;                         // minutes: the average workout, 0 = not known
        boolean done;                                      // finished once, by this person
        final List<String> goals=new ArrayList<>(),effects=new ArrayList<>();
    }
    static final class Rail {String title="";final List<Card> cards=new ArrayList<>();}
    /** One workout of a program. id is its place there, workout the recipe. */
    static final class Day {
        String id="",workout="",title="",area="";
        int number,week,day,seconds;
        int minutes(){return Math.round(seconds/60f);}
    }
    static final class Program {
        final Card card=new Card();
        String about="";
        final List<String> gear=new ArrayList<>();
        final List<Day> days=new ArrayList<>();
        Day day(String place){for(Day d:days)if(d.id.equals(place))return d;return null;}
        int weeks(){int n=card.weeks;for(Day d:days)n=Math.max(n,d.week);return n;}
        List<Day> week(int w){List<Day> out=new ArrayList<>();for(Day d:days)if(d.week==w)out.add(d);return out;}
    }
    /** Where somebody is in the program that counts for him. */
    static final class Run {
        String enrollment="",program="",place="";          // place = the Day that comes next, "" = the server does not say
        int next;                                          // its number
        final Set<Integer> done=new TreeSet<>();           // numbers of the finished workouts
    }
    static final class Shelf {
        final List<Card> all=new ArrayList<>();
        final List<Rail> rails=new ArrayList<>();
        Run run;
        long at;                                           // when the home server said this
        Card card(String id){for(Card c:all)if(c.id.equals(id))return c;return null;}
    }

    // ---------------------------------------------------------------- the home server

    /** Everything Explore says about programs for this person. known: the list from before, for what does not change. */
    static JSONObject shelf(PiClient c,JSONObject known,long now) throws IOException {
        JSONArray tiles=pages(c,"/v6/api/program-tiles?");
        Set<String> done=ids(pages(c,"/v6/api/program-tiles?Completed=true&"));
        Map<String,String> names=names(optional(c,"/v6/api/goals"));
        Object effects=optional(c,"/v6/api/training-effect-goals");
        if(effects instanceof JSONObject)names.putAll(names(((JSONObject)effects).opt("goals")));
        Map<String,String> coaches=names(optional(c,"/v6/api/coaches"));
        Map<String,Integer> lengths=new HashMap<>();
        if(known!=null)for(Card x:shelf(known).all)if(x.minutes>0)lengths.put(x.id,x.minutes);
        int asked=0;
        for(String id:ids(tiles))if(!lengths.containsKey(id) && asked++<LENGTHS)
            lengths.put(id,average(array(optional(c,"/v6/api/program-workouts?programId="+PiClient.identifier(id)))));
        try {
            return new JSONObject().put("cards",cards(tiles,done,names,coaches,lengths))
                    .put("rails",rails(array(optional(c,"/v6/api/explore/programs")))).put("run",run(c)).put("at",now);
        } catch(JSONException impossible){throw new IOException("Programs",impossible);}
    }
    /** The program that counts for this person, null = none. */
    static JSONObject run(PiClient c) throws IOException {
        Object now=optional(c,"/v6/api/users/"+c.uid+"/program-subscriptions/current");
        return now instanceof JSONObject && c.uid.equals(((JSONObject)now).opt("userId"))?run((JSONObject)now):null;
    }
    /** One program with all its workouts. */
    static JSONObject program(PiClient c,String id) throws IOException {
        Object full=c.get("/v6/programs/"+PiClient.identifier(id));
        if(!(full instanceof JSONObject) || !id.equals(((JSONObject)full).opt("id")))throw new IOException("Not this program");
        Map<String,String> names=names(optional(c,"/v6/api/goals"));
        return program((JSONObject)full,names,names(optional(c,"/v6/api/coaches")));
    }
    private static JSONArray pages(PiClient c,String path) throws IOException {
        JSONArray all=new JSONArray();
        for(int i=0;i<PAGES;i++) {
            JSONArray some=array(optional(c,path+"limit="+PAGE+"&offset="+i*PAGE));
            for(int j=0;j<some.length();j++)all.put(some.opt(j));
            if(some.length()<PAGE)break;
        }
        return all;
    }
    /** Not every home server has every list. */
    private static Object optional(PiClient c,String path) throws IOException {
        try {return c.get(path);}
        catch(PiClient.HttpError e) {
            if(e.status==404 || e.status==501)return null;
            throw e;
        }
    }

    // ---------------------------------------------------------------- its answers, cut down. Kept in this form

    static JSONArray cards(JSONArray tiles,Set<String> done,Map<String,String> names,Map<String,String> coaches,Map<String,Integer> lengths) throws JSONException {
        JSONArray out=new JSONArray();
        Set<String> had=new HashSet<>();
        for(int i=0;i<tiles.length();i++) {
            JSONObject t=tiles.optJSONObject(i);
            String id=text(t,"programId"),title=text(t,"title");
            if(id.isEmpty() || title.isEmpty() || !had.add(id))continue;
            String coach=coaches.get(text(t,"coachId"));
            out.put(new JSONObject().put("id",id).put("title",title).put("asset",text(t,"assetId"))
                    .put("area",text(t,"targetArea")).put("level",word(text(t,"level")))
                    .put("coach",coach==null?text(t,"coachName"):coach).put("weeks",t.optInt("weeks")).put("perWeek",t.optInt("workoutsPerWeek"))
                    .put("minutes",lengths.containsKey(id)?lengths.get(id):0).put("done",done.contains(id))
                    .put("goals",named(t.optJSONArray("goalIds"),names)).put("effects",named(t.optJSONArray("trainingGoalIds"),names)));
        }
        return out;
    }
    static JSONArray rails(JSONArray groups) throws JSONException {
        JSONArray out=new JSONArray();
        for(int i=0;i<groups.length() && i<16;i++) {
            JSONObject g=groups.optJSONObject(i);
            JSONArray tiles=g==null?null:g.optJSONArray("tiles");
            if(tiles!=null && tiles.length()>0)out.put(new JSONObject().put("title",text(g,"title")).put("ids",new JSONArray(ids(tiles))));
        }
        return out;
    }
    static JSONObject run(JSONObject sub) {
        if(!"STARTED".equals(sub.opt("status")) || text(sub,"id").isEmpty() || text(sub,"programId").isEmpty())return null;
        JSONArray did=sub.optJSONArray("completedWorkouts");
        Set<Integer> done=new TreeSet<>();
        for(int i=0;did!=null && i<did.length();i++) {
            JSONObject w=did.optJSONObject(i);
            if(w!=null && w.optInt("workoutNumber")>0)done.add(w.optInt("workoutNumber"));
        }
        try {
            return new JSONObject().put("enrollment",text(sub,"id")).put("program",text(sub,"programId"))
                    .put("place",text(sub,"nextProgramWorkoutId")).put("next",sub.optInt("nextWorkoutNumber")).put("done",new JSONArray(done));
        } catch(JSONException impossible){return null;}
    }
    static JSONObject program(JSONObject full,Map<String,String> names,Map<String,String> coaches) throws IOException {
        try {
            Map<String,String> areas=new HashMap<>(),titles=new HashMap<>();
            JSONArray workouts=full.optJSONArray("workouts"),rows=full.optJSONArray("programWorkouts"),days=new JSONArray();
            for(int i=0;workouts!=null && i<workouts.length();i++) {
                JSONObject w=workouts.optJSONObject(i);
                areas.put(text(w,"programWorkoutId"),text(w,"targetArea"));
                titles.put(text(w,"programWorkoutId"),text(w,"title"));
            }
            for(int i=0;rows!=null && i<rows.length();i++) {
                JSONObject r=rows.optJSONObject(i);
                String id=text(r,"id"),title=text(r,"workoutTitle");
                if(id.isEmpty() || text(r,"workoutId").isEmpty())continue;
                if(title.isEmpty() && titles.containsKey(id))title=titles.get(id);
                days.put(new JSONObject().put("id",id).put("workout",text(r,"workoutId")).put("title",title).put("number",r.optInt("workoutNumber"))
                        .put("week",r.optInt("programWeek")).put("day",r.optInt("programDay")).put("seconds",r.optInt("duration"))
                        .put("area",areas.containsKey(id)?areas.get(id):""));
            }
            String coach=coaches.get(text(full,"coachId"));
            JSONArray gear=full.optJSONArray("accessories");
            return new JSONObject().put("id",text(full,"id")).put("title",text(full,"name")).put("about",text(full,"description"))
                    .put("asset",text(full,"assetId")).put("area",text(full,"targetArea")).put("level",word(text(full,"level"))).put("coach",coach==null?"":coach)
                    .put("weeks",full.optInt("weeks")).put("perWeek",full.optInt("workoutsPerWeek")).put("minutes",average(rows))
                    .put("goals",named(full.optJSONArray("goalIds"),names)).put("gear",gear==null?new JSONArray():gear).put("days",days);
        } catch(JSONException odd){throw new IOException("Program",odd);}
    }

    // ---------------------------------------------------------------- what is kept, for the pages

    static Shelf shelf(JSONObject kept) {
        Shelf s=new Shelf();
        if(kept==null)return s;
        s.at=kept.optLong("at");
        s.run=running(kept.optJSONObject("run"));
        JSONArray cards=kept.optJSONArray("cards"),rails=kept.optJSONArray("rails");
        for(int i=0;cards!=null && i<cards.length();i++)if(cards.optJSONObject(i)!=null)s.all.add(card(cards.optJSONObject(i),new Card()));
        for(int i=0;rails!=null && i<rails.length();i++) {
            JSONObject r=rails.optJSONObject(i);
            JSONArray ids=r==null?null:r.optJSONArray("ids");
            Rail rail=new Rail();
            rail.title=text(r,"title");
            for(int j=0;ids!=null && j<ids.length();j++) {
                Card c=s.card(ids.optString(j));
                if(c!=null && !rail.cards.contains(c))rail.cards.add(c);
            }
            if(!rail.cards.isEmpty())s.rails.add(rail);
        }
        return s;
    }
    static Run running(JSONObject kept) {
        if(kept==null || text(kept,"program").isEmpty())return null;
        Run r=new Run();
        r.enrollment=text(kept,"enrollment");r.program=text(kept,"program");r.place=text(kept,"place");r.next=kept.optInt("next");
        JSONArray done=kept.optJSONArray("done");
        for(int i=0;done!=null && i<done.length();i++)r.done.add(done.optInt(i));
        return r;
    }
    static Program program(JSONObject kept) {
        if(kept==null || text(kept,"id").isEmpty())return null;
        Program p=new Program();
        card(kept,p.card);
        p.about=text(kept,"about");
        strings(kept.optJSONArray("gear"),p.gear);
        JSONArray days=kept.optJSONArray("days");
        for(int i=0;days!=null && i<days.length();i++) {
            JSONObject o=days.optJSONObject(i);
            Day d=new Day();
            d.id=text(o,"id");d.workout=text(o,"workout");d.title=text(o,"title");d.area=text(o,"area");
            d.number=o.optInt("number");d.week=Math.max(1,o.optInt("week"));d.day=o.optInt("day");d.seconds=o.optInt("seconds");
            p.days.add(d);
        }
        java.util.Collections.sort(p.days,(a,b)->Integer.compare(a.number,b.number));
        return p;
    }
    private static Card card(JSONObject o,Card c) {
        c.id=text(o,"id");c.title=text(o,"title");c.asset=text(o,"asset");c.area=text(o,"area");c.level=text(o,"level");c.coach=text(o,"coach");
        c.weeks=o.optInt("weeks");c.perWeek=o.optInt("perWeek");c.minutes=o.optInt("minutes");c.done=o.optBoolean("done");
        strings(o.optJSONArray("goals"),c.goals);strings(o.optJSONArray("effects"),c.effects);
        return c;
    }

    // ---------------------------------------------------------------- words

    /** "4x/week for 12 weeks" */
    static String rhythm(Card c) {
        String week=c.perWeek>0?c.perWeek+"x/week":"",weeks=c.weeks>0?c.weeks+(c.weeks==1?" week":" weeks"):"";
        return week.isEmpty()?weeks:weeks.isEmpty()?week:week+" for "+weeks;
    }
    static String size(Card c) {
        String length=c.minutes>0?"About "+c.minutes+" min":"";
        return length.isEmpty()?c.level:c.level.isEmpty()?length:length+" ▪ "+c.level;
    }
    static String name(Day d){return d.title.isEmpty()?"Workout "+d.number:d.title;}
    static String place(Run r,Program p) {
        int all=p==null?0:p.days.size();
        return r.next<=0?"":"Workout "+r.next+(all>0?" of "+all:"");
    }
    /** What is lost and what is not when a program ends before its last workout. */
    static String ends(String title,Run r,Program p) {
        String at=place(r,p);
        return title+" ends"+(at.isEmpty()?"":" at "+at.toLowerCase(Locale.US))+". Your place in it is not kept: if you start it again, it begins at workout 1."
                +" Every workout you finished stays in your history.";
    }

    // ---------------------------------------------------------------- filters

    enum Filter {
        GOAL("Primary goal"),EFFECT("Training goal"),COACH("Coach"),LENGTH("Workout length"),LEVEL("Level"),DAYS("Days per week"),WEEKS("Number of weeks");
        final String title;
        Filter(String title){this.title=title;}
        List<String> of(Card c) {
            List<String> one=new ArrayList<>();
            switch(this) {
                case GOAL:return c.goals;
                case EFFECT:return c.effects;
                case COACH:if(!c.coach.isEmpty())one.add(c.coach);break;
                case LEVEL:if(!c.level.isEmpty())one.add(c.level);break;
                case DAYS:if(c.perWeek>0)one.add(c.perWeek+" days");break;
                case WEEKS:if(c.weeks>0)one.add(c.weeks>=5?"5 or more":c.weeks+(c.weeks==1?" week":" weeks"));break;
                default:if(c.minutes>0)one.add(c.minutes<=15?LENGTH_NAMES[0]:c.minutes<=25?LENGTH_NAMES[1]:c.minutes<=40?LENGTH_NAMES[2]:LENGTH_NAMES[3]);
            }
            return one;
        }
    }
    private static final String[] LENGTH_NAMES={"Up to 15 min","16 to 25 min","26 to 40 min","Over 40 min"};
    private static final List<String> LEVELS=java.util.Arrays.asList("Beginner","Intermediate","Advanced");

    /** Only what at least one offered program has: a choice that finds nothing helps nobody. */
    static Map<Filter,List<String>> choices(List<Card> cards) {
        Map<Filter,List<String>> out=new LinkedHashMap<>();
        for(Filter f:Filter.values()) {
            TreeSet<String> values=new TreeSet<>((a,b)->{int n=Integer.compare(order(a),order(b));return n!=0?n:a.compareTo(b);});
            for(Card c:cards)values.addAll(f.of(c));
            if(!values.isEmpty())out.put(f,new ArrayList<>(values));
        }
        return out;
    }
    private static int order(String value) {
        int level=LEVELS.indexOf(value);
        if(level>=0)return level;
        java.util.regex.Matcher m=java.util.regex.Pattern.compile("\\d+").matcher(value);
        return m.find()?Integer.parseInt(m.group()):0;
    }
    /** One of the marked values in every group that has marked ones. */
    static List<Card> filter(List<Card> cards,Map<Filter,Set<String>> marked) {
        List<Card> out=new ArrayList<>();
        for(Card c:cards) {
            boolean fits=true;
            for(Map.Entry<Filter,Set<String>> e:marked.entrySet())
                if(!e.getValue().isEmpty() && java.util.Collections.disjoint(e.getKey().of(c),e.getValue()))fits=false;
            if(fits)out.add(c);
        }
        return out;
    }

    // ---------------------------------------------------------------- small readers

    static int average(JSONArray rows) {
        long all=0;
        int n=0;
        for(int i=0;rows!=null && i<rows.length();i++) {
            JSONObject r=rows.optJSONObject(i);
            int s=r==null?0:r.optInt("duration");
            if(s>0){all+=s;n++;}
        }
        return n==0?0:(int)Math.round(all/60.0/n);
    }
    private static JSONArray array(Object value){return value instanceof JSONArray?(JSONArray)value:new JSONArray();}
    private static String text(JSONObject o,String key) {
        Object v=o==null?null:o.opt(key);
        return v instanceof String?((String)v).trim():"";
    }
    private static String word(String level) {
        String s=level.replace('_',' ').toLowerCase(Locale.US);
        return s.isEmpty()?s:s.substring(0,1).toUpperCase(Locale.US)+s.substring(1);
    }
    private static Set<String> ids(JSONArray tiles) {
        Set<String> out=new LinkedHashSet<>();
        for(int i=0;i<tiles.length();i++) {
            String id=text(tiles.optJSONObject(i),"programId");
            if(!id.isEmpty())out.add(id);
        }
        return out;
    }
    private static Map<String,String> names(Object rows) {
        Map<String,String> out=new HashMap<>();
        JSONArray all=array(rows);
        for(int i=0;i<all.length();i++) {
            JSONObject o=all.optJSONObject(i);
            if(!text(o,"id").isEmpty() && !text(o,"name").isEmpty())out.put(text(o,"id"),text(o,"name"));
        }
        return out;
    }
    private static JSONArray named(JSONArray ids,Map<String,String> names) {
        Set<String> out=new LinkedHashSet<>();
        for(int i=0;ids!=null && i<ids.length();i++)if(names.containsKey(ids.optString(i)))out.add(names.get(ids.optString(i)));
        return new JSONArray(out);
    }
    private static void strings(JSONArray from,List<String> to) {
        for(int i=0;from!=null && i<from.length();i++)if(from.opt(i) instanceof String && !to.contains(from.optString(i)))to.add(from.optString(i));
    }
}
