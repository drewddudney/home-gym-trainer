package app.homegym;

import android.annotation.SuppressLint;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Changing an account: the places to tap on the account pages, the typing pages and the goals. One change is saved at a time. */
@SuppressLint("ViewConstructor")
final class AccountEditor {
    private static final ExecutorService IO=Executors.newSingleThreadExecutor();
    private static final int ROW=92,LOW=84;            // heights of the rows; "About You" has more of them
    private final MainActivity a;
    private final AccountScreen page;
    private final Household.Member who;
    private String called;                             // changes with the first name, before the household is read again
    private FrameLayout over;                          // a typing page or the goals, over the account page
    private boolean busy;

    AccountEditor(MainActivity a,AccountScreen page,Household.Member who){this.a=a;this.page=page;this.who=who;called=who.name;}

    /** Back closes what is open here first. */
    boolean close() {
        if(busy)return true;
        if(over==null)return false;
        page.removeView(over);over=null;
        behind(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
        return true;
    }
    /** TalkBack reads the page on top only. */
    private void behind(int seen){for(int i=0;i<page.getChildCount();i++)if(page.getChildAt(i)!=over)page.getChildAt(i).setImportantForAccessibility(seen);}

    // ---------------------------------------------------------------- what can be tapped

    /** "Your Account": name, color and this person's own habits in a workout. ready: the home server has answered. Returns the end. */
    int account(AccountData d,boolean ready) {
        boolean named=!d.username.isEmpty() || !d.email.isEmpty();                   // our own server has neither
        int rows=named?4:2;
        FrameLayout g=Rows.group(page,178,rows*ROW);
        row(g,0,"First name",d.first,"Change first name",ready?()->type(AccountForm.Field.FIRST,d):null);
        row(g,1,"Last name",d.last,"Change last name",ready?()->type(AccountForm.Field.LAST,d):null);
        if(named){row(g,2,"User name",d.username,"",null);row(g,3,"Email",d.email,"",null);}
        int y=178+rows*ROW+16;
        if(named)y=Rows.foot(a,page,"The home server keeps user name and email as they are.",y,2);
        y+=52;
        if(!ready)return y;
        Look.heading(a,page,"Your color",y,null);
        y+=76;
        int now=a.color(who.name);
        if(chosen!=0)now=chosen;
        for(int i=0;i<ProfileCreator.COLORS.length;i++) {
            int c=ProfileCreator.COLORS[i];
            boolean mine=(c&0xffffff)==(now&0xffffff);
            FrameLayout dot=GymScreen.place(page,new FrameLayout(a),Look.SIDE+131*i,y,83,83);
            android.graphics.drawable.GradientDrawable fill=Look.shape(c,42);
            if(mine)fill.setStroke(7,Look.LABEL);
            dot.setBackground(fill);
            dot.setSelected(mine);
            Look.tap(a,dot,ProfileCreator.SWATCHES[i]+(mine?", your color":""),42,()->save(null,null,String.format(Locale.ROOT,"#%06X",c&0xffffff),null));
        }
        y+=83+64;
        Look.heading(a,page,"Your workouts",y,null);
        y+=68;
        Look.words(page,"Compare each set with",Look.SIDE,y,360,72,27,Look.medium(a),Look.LABEL);
        boolean off=a.prefs.getBoolean("ghost.off."+who.uid,false),best=a.prefs.getBoolean("ghost.best."+who.uid,false);
        Look.segments(a,page,new String[]{"Last time","Best set","Nothing"},off?2:best?1:0,440,y,600,72,k->{
            a.prefs.edit().putBoolean("ghost.off."+who.uid,k==2).putBoolean("ghost.best."+who.uid,k==1).apply();
            page.render();
        });
        return lines(page,"The volume and the voice of the coaching tips are yours too. They are in the menu behind the line at the top of the screen.",y+92,22);
    }
    private int chosen;                                // the new color, until the household is read again
    int color(){return chosen;}
    String initials(AccountData d){return AccountForm.initials(d.first,d.last);}

    /** "About You". Returns where the page can say that it waits. */
    int about(AccountData d,boolean ready) {
        Look.heading(a,page,"Body",452,null);
        FrameLayout g=Rows.group(page,514,4*LOW);
        spot(g,0,"Weight",d.weight.replace("lbs"," lb"),"Change body weight",ready?()->type(AccountForm.Field.WEIGHT,d):null);
        spot(g,1,"Height",d.height,"Change height",ready?()->type(AccountForm.Field.HEIGHT,d):null);
        spot(g,2,"Date of birth",d.birth,"Change date of birth",ready?()->type(AccountForm.Field.BIRTH,d):null);
        spot(g,3,"Gender",gender(d.gender),"Change gender",ready?()->a.ask("Gender",now(gender(d.gender)),AccountForm.GENDER_NAMES,i->change("gender",AccountForm.GENDERS[i])):null);
        Rows.foot(a,page,"Height sets how high the arms go. Height and weight count for calories. The trainer knows pounds, feet and inches.",514+4*LOW+12,2);
        Look.heading(a,page,"Training",960,null);
        org.json.JSONArray goals=d.effects==null?null:d.effects.optJSONArray("goals");
        boolean choice=!d.goal.isEmpty() || goals!=null && goals.length()>0;          // our own server has no goals to choose from
        int k=0;
        g=Rows.group(page,1022,(choice?4:3)*LOW);
        if(choice)spot(g,k++,"Goal",d.goal,"Change goals",ready && d.effects!=null?()->goals(d):null);
        spot(g,k++,"Level",level(d.level),"Change level",ready?()->a.ask("Level",now(d.level)+"\n\nBeginner: strength training is new.\nIntermediate: the main lifts are familiar.\nAdvanced: years of regular training.",
                AccountForm.LEVEL_NAMES,i->change("level",AccountForm.LEVELS[i])):null);
        spot(g,k++,"Workouts per week",d.days.replace(" per week",""),"Change workouts per week",ready?()->a.ask("Workouts per week",now(d.days),new String[]{"1 day","2 days","3 days","4 days","5 days","6 days","7 days"},
                i->change("workoutsPerWeek",i+1)):null);
        spot(g,k++,"Workout duration",d.duration,"Change workout duration",ready?()->a.ask("Workout duration","How long a workout may take, with the breaks.\n"+now(d.duration),new String[]{"15 to 30 min","30 to 45 min","45 to 60 min"},i->{
            try {save(AccountForm.span(i),null,null,null);} catch(JSONException never){throw new IllegalStateException(never);}
        }):null);
        int y=1022+k*LOW;
        if(!d.description.isEmpty())y=Rows.foot(a,page,d.description.replace("\n"," ").replace("Sub Goals:","Also:"),y+12,3);
        y+=60;
        if(!ready || d.calibration.isEmpty())return y;
        Look.heading(a,page,"Calibration targets",y,null);
        int n=Math.min(4,d.calibration.size());
        g=Rows.group(page,y+62,LOW*n);
        for(int i=0;i<n;i++)Rows.row(a,g,i,LOW,Rows.INSET,d.calibration.get(i).name,java.text.NumberFormat.getIntegerInstance(Locale.US).format(d.calibration.get(i).pounds)+" lb","",null);
        return y+62+LOW*n;
    }
    private static String gender(String letter){return letter.equals("M")?"Male":letter.equals("F")?"Female":letter.equals("NB")?"Non-binary":letter;}
    private static String level(String s){return s.isEmpty()?s:s.substring(0,1).toUpperCase(Locale.US)+s.substring(1).toLowerCase(Locale.US);}
    private static String now(String value){return value.isEmpty()?"Nothing is chosen yet":"Now "+value.toLowerCase(Locale.US);}
    private void change(String key,Object value) {
        try {save(new JSONObject().put(key,value),null,null,null);} catch(JSONException never){throw new IllegalStateException(never);}
    }
    /** One value of this person. With r it can be changed. */
    private void row(FrameLayout g,int i,String name,String value,String label,Runnable r){row(g,i,ROW,name,value,label,r);}
    private void spot(FrameLayout g,int i,String name,String value,String label,Runnable r){row(g,i,LOW,name,value,label,r);}
    private void row(FrameLayout g,int i,int high,String name,String value,String label,Runnable r) {
        Rows.row(a,g,i,high,Rows.INSET,name,value.isEmpty()?"—":value,label,r==null?null:()->{if(!busy && over==null)r.run();});
    }
    private TextView chip(FrameLayout p,String name,int x,int y,int w,boolean on,Runnable r) {
        TextView v=Look.middle(p,name,x,y,w,76,25,Look.medium(a),on?Look.GROUND:Look.LABEL);
        v.setBackground(Look.shape(on?Look.LABEL:Look.FILL,38));
        v.setSelected(on);
        Look.tap(a,v,name+(on?", chosen":""),38,r);
        return v;
    }
    /** Returns where the words end. */
    private int lines(FrameLayout p,String s,int y,int px){return y+Look.tall(Look.lines(p,s,Look.SIDE,y,Look.WIDE,4,px,Look.regular(a),Look.SECOND));}

    // ---------------------------------------------------------------- saving

    private interface Told {void failed(String why);}
    private void save(JSONObject changes,JSONArray goals,String color,Told told) {
        if(busy)return;
        busy=true;
        FrameLayout wait=Look.box(page,0,0,1080,1920,0xb8000000,0);
        LiftSheet.shield(wait);
        Look.middle(wait,"Saving…",390,900,300,120,30,Look.semi(a),Look.LABEL).setBackground(Look.shape(Look.FILL,60));
        String name=called;
        IO.execute(()->{
            AccountData now=null;String why="";
            try {now=AccountSave.save(who.profileId,who.uid,name,changes,goals,color);}
            catch(AccountSave.Failed e){why=e.getMessage();now=e.now;}
            AccountData result=now;String words=why;
            a.runOnUiThread(()->{
                busy=false;
                if(result!=null)HouseholdLoader.invalidate();
                if(!page.isAttachedToWindow() || a.isFinishing() || a.isDestroyed())return;
                page.removeView(wait);
                if(result==null){if(told!=null)told.failed(words);else a.ask("Your account",words,new String[0],i->{});return;}
                saved(result,color);
                if(!words.isEmpty())a.ask("Your account",words,new String[0],i->{});
            });
        });
    }
    private void saved(AccountData now,String color) {
        called=now.row.optString("firstName");
        if(color!=null)chosen=0xff000000|Integer.parseInt(color.substring(1),16);
        int inches=now.row.optInt("heightInches");
        if(inches>=AccountForm.SHORT && inches<=AccountForm.TALL)a.prefs.edit().putInt("inches."+who.uid,inches).apply();
        Burn.learn(a.prefs,who.uid,now.row);                    // the next workout without a watch counts with it
        close();
        page.changed(now);
        a.accountChanged();
    }

    // ---------------------------------------------------------------- typing

    private FrameLayout open(String title,int until) {
        over=Look.box(page,0,0,1080,1920,Look.GROUND,0);
        behind(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        LiftSheet.shield(over);
        Rows.head(a,over,title,"Back without saving",until,this::close);
        return over;
    }
    /** Grey until there is something that can be saved. */
    private void ready(TextView go,boolean yes) {
        int fill=yes?a.accent():Look.RAISED;
        go.setBackground(Look.shape(fill,go.getLayoutParams().height/2));
        go.setTextColor(yes?GymScreen.ink(fill):Look.THIRD);
    }
    private void type(AccountForm.Field f,AccountData d) {
        FrameLayout p=open(f.title,1040);
        StringBuilder typed=new StringBuilder(f.letters?AccountForm.typed(f,d.row):"");
        String now=AccountForm.typed(f,d.row);
        FrameLayout box=Look.box(p,Look.SIDE,330,Look.WIDE,116,Look.FILL,32);
        TextView field=Look.words(box,"",Rows.INSET,0,936,116,38,Look.medium(a),Look.LABEL);
        if(!f.letters && !now.isEmpty())Look.words(p,"Now "+AccountForm.shown(f,now),Look.SIDE+Rows.INSET,264,900,50,25,Look.regular(a),Look.SECOND);
        TextView hint=Look.lines(p,"",Look.SIDE+Rows.INSET,484,620,4,25,Look.regular(a),Look.SECOND);
        TextView go=Look.button(a,p,"Save",820,468,220,76,Look.RAISED,()->{});
        go.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,26);
        List<String> others=new ArrayList<>();
        for(Household.Member m:a.people.members)if(!m.uid.equals(who.uid))others.add(m.name);
        String[] failed={""};
        Runnable fresh=()->{
            String s=typed.toString(),why=AccountForm.wrong(f,s,others,Calendar.getInstance());
            field.setText(s.isEmpty() && f.letters?f.title:AccountForm.shown(f,s));
            field.setTextColor(s.isEmpty()?Look.SECOND:Look.LABEL);
            hint.setText(failed[0].isEmpty()?why:failed[0]);
            hint.setTextColor(failed[0].isEmpty()?Look.SECOND:Look.WARN);
            ready(go,why.isEmpty());
            failed[0]="";
        };
        KeyPad.Press press=new KeyPad.Press() {
            @Override public void key(char c) {
                if(typed.length()>=f.room() || !f.letters && (c<'0' || c>'9'))return;
                if(f==AccountForm.Field.HEIGHT && typed.length()==0 && c=='0')return;
                typed.append(f.letters && typed.length()==0?Character.toUpperCase(c):c);
                fresh.run();
            }
            @Override public void erase(){if(typed.length()>0)typed.setLength(typed.length()-1);fresh.run();}
            @Override public void clear(){typed.setLength(0);fresh.run();}
        };
        if(f.letters)GymScreen.place(p,new KeyPad(a,press),44,960,KeyPad.W,KeyPad.H);
        else digits(p,press);
        Look.tap(a,go,"Save "+f.title.toLowerCase(Locale.US),38,()->{
            String s=typed.toString();
            if(!AccountForm.wrong(f,s,others,Calendar.getInstance()).isEmpty())return;
            try {save(AccountForm.body(f,s),null,null,why->{failed[0]=why;fresh.run();});}
            catch(JSONException never){throw new IllegalStateException(never);}
        });
        fresh.run();
    }
    /** Ten digits and Delete. Numbers need no letters beside them. */
    private void digits(FrameLayout p,KeyPad.Press press) {
        String[] keys={"1","2","3","4","5","6","7","8","9","","0","Delete"};
        for(int i=0;i<keys.length;i++) {
            String k=keys[i];
            if(k.isEmpty())continue;
            boolean word=k.length()>1;
            TextView v=Look.middle(p,k,234+218*(i%3),920+194*(i/3),176,176,word?27:58,word?Look.medium(a):Look.regular(a),Look.LABEL);
            if(!word)v.setBackground(Look.shape(Look.RAISED,88));
            Look.tap(a,v,k,88,word?press::erase:()->press.key(k.charAt(0)));
        }
    }

    // ---------------------------------------------------------------- goals

    private void goals(AccountData d) {
        try {goals(new AccountForm.Goals(d.row,d.effects),"");}
        catch(JSONException odd){a.ask("Goals","The home server sent no list of goals.",new String[0],i->{});}
    }
    private void goals(AccountForm.Goals g,String problem) {
        if(over!=null)page.removeView(over);
        FrameLayout p=open("Goals",840);
        TextView go=Look.button(a,p,"Save",860,74,180,64,Look.RAISED,()->{});
        ready(go,g.ready());
        Look.tap(a,go,"Save goals",32,()->{
            if(!g.ready())return;
            try {save(new JSONObject().put("goalId",g.lead),g.rows(),null,why->goals(g,why));}
            catch(JSONException never){throw new IllegalStateException(never);}
        });
        int y=190;
        if(!problem.isEmpty())y+=Look.tall(Look.lines(p,problem,Look.SIDE,y,Look.WIDE,3,25,Look.medium(a),Look.WARN))+30;
        y=chips(p,"What you train for most",y,g.leads,g,id->g.lead.equals(id),g::lead);
        y=lines(p,g.about(g.lead),y+6,24)+60;
        y=chips(p,"Second goal, if you like",y,g.seconds(),g,id->g.second.equals(id),g::second)+44;
        chips(p,"Also, up to two",y,g.mores(),g,id->g.more.contains(id),id->{
            if(!g.more(id))android.widget.Toast.makeText(a,"Two are chosen. Tap one of them to free a place.",android.widget.Toast.LENGTH_LONG).show();
        });
    }
    private interface Is {boolean on(String id);}
    private interface Pick {void tap(String id);}
    private int chips(FrameLayout p,String title,int y,List<String> ids,AccountForm.Goals g,Is is,Pick pick) {
        if(ids.isEmpty())return y;
        Look.words(p,title,Look.SIDE,y,Look.WIDE,48,30,Look.title(a),Look.LABEL);
        for(int i=0;i<ids.size();i++) {
            String id=ids.get(i);
            chip(p,g.name(id),Look.SIDE+510*(i%2),y+68+92*(i/2),490,is.on(id),()->{pick.tap(id);goals(g,"");});
        }
        return y+68+92*((ids.size()+1)/2);
    }
}
