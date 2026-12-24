package app.homegym;

import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.text.NumberFormat;
import java.util.Calendar;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static app.homegym.GymScreen.place;

/** A person: how much was lifted, and what the home server knows about him. Everything that changes something is in AccountEditor. */
final class AccountScreen extends FrameLayout {
    private static final ExecutorService loader=Executors.newSingleThreadExecutor();
    private final MainActivity a;
    private final Household.Member member;
    private final Runnable done;
    private int accent;
    private final AccountEditor editor;
    private final NumberFormat number=NumberFormat.getIntegerInstance(Locale.US);
    private final long savedVolume,savedWorkouts;
    private AccountData data=new AccountData();
    private Future<?> request;
    private boolean about,edit,unavailable;

    static void open(MainActivity a,Runnable done) {
        if(!a.household() || a.primary==null){done.run();return;}
        AccountScreen screen=new AccountScreen(a,done);
        a.reset(screen::close);
        place(a.stage,screen,0,0,1080,1920);
        screen.load();
        screen.render();
        a.clock();
    }

    private AccountScreen(MainActivity a,Runnable done) {
        super(a);
        this.a=a;
        member=a.primary;
        this.done=done;
        accent=a.accent();
        editor=new AccountEditor(a,this,member);
        setBackgroundColor(Look.GROUND);
        org.json.JSONObject summary=member.dashboard.optJSONObject("summary");
        if(!member.hasLocalResults() && summary!=null && summary.optLong("totalVolume",-1)>=0
                && summary.optLong("totalWorkouts",-1)>=0) {
            savedVolume=summary.optLong("totalVolume");
            savedWorkouts=summary.optLong("totalWorkouts");
        } else {
            DashboardStats stats=new DashboardStats(member.records,member.name,Calendar.getInstance(),
                    member.dashboard,member.hasLocalResults());
            savedVolume=stats.total;
            savedWorkouts=stats.workouts;
        }
        data.goal=member.dashboard.optString("homeGoal","");
    }

    private void load() {
        request=loader.submit(()->{
            try {
                AccountData details=AccountData.read(member);
                a.runOnUiThread(()->finishLoading(details));
            } catch(Exception offline) {
                a.runOnUiThread(()->finishLoading(null));
            }
        });
    }
    private void finishLoading(AccountData result) {
        if(!isAttachedToWindow() || a.primary!=member || a.isFinishing() || a.isDestroyed())return;
        request=null;
        unavailable=result==null;
        if(result!=null) {
            if(result.goal.isEmpty())result.goal=data.goal;
            data=result;
        }
        render();
    }
    @Override protected void onDetachedFromWindow() {
        if(request!=null)request.cancel(true);
        request=null;
        data=null;
        super.onDetachedFromWindow();
    }
    /** Saved: data as the home server has it now. */
    void changed(AccountData now){data=now;if(editor.color()!=0)accent=editor.color();render();}
    private void close() {
        if(editor.close())return;
        if(edit){edit=false;render();}
        else done.run();
    }

    void render() {
        removeAllViews();
        boolean ready=request==null && !unavailable;
        int y;                                             // where the page says that it waits
        if(edit) {
            Rows.head(a,this,"Your Account","Back to profile",800,this::close);
            Look.button(a,this,"Local Settings",820,74,220,64,Look.FILL,a::householdSettings);
            y=editor.account(data,ready);
        } else {
            Look.round(a,this,Look.Mark.BACK,Look.SIDE,74,64,"Close profile",this::close);
            Look.button(a,this,"Edit Account",840,74,200,64,Look.FILL,()->{edit=true;render();});
            String name=(data.first+" "+data.last).trim(),two=editor.initials(data);
            Look.middle(this,two.isEmpty()?a.initials(member.name):two,470,92,140,140,54,Look.title(a),GymScreen.ink(accent)).setBackground(Look.shape(accent,70));
            Look.fit(Look.middle(this,name.isEmpty()?member.name:name,Look.SIDE,250,Look.WIDE,68,52,Look.heavy(a),Look.LABEL),Look.WIDE,52,.6f);
            Look.segments(a,this,new String[]{"Your Stats","About You"},about?1:0,300,346,480,64,i->{if(about!=(i==1)){about=i==1;render();}});
            y=about?editor.about(data,ready):stats();
        }
        if(request!=null)Look.words(this,"Loading account details…",Look.SIDE,y,Look.WIDE,60,25,Look.regular(a),Look.SECOND);
        else if(unavailable) {
            Look.words(this,"Your home server does not answer, so your details are not here.",Look.SIDE,y,780,64,25,Look.regular(a),Look.SECOND);
            Look.button(a,this,"Try Again",860,y,180,64,Look.FILL,()->{unavailable=false;load();render();});
        }
    }
    private int stats() {
        boolean local=member.hasLocalResults();
        stat(0,"Volume",local || data.volume<0?savedVolume:data.volume,"lb");
        stat(1,"Workouts",local || data.workouts<0?savedWorkouts:data.workouts,"");
        stat(2,"Movements",data.movements,data.movements>=0 && data.catalog>0?"of "+number.format(data.catalog):"");
        stat(3,"Programs completed",data.programs,"");
        return 1010;
    }
    /** The number large, what it counts small and grey beside it. */
    private void stat(int row,String title,long value,String unit) {
        int y=460+row*132,end=Look.SIDE+Look.WIDE;
        if(row>0)Look.line(this,Look.SIDE,y,Look.WIDE);
        Look.words(this,title,Look.SIDE,y,460,132,28,Look.medium(a),Look.LABEL);
        if(!unit.isEmpty()) {
            TextView small=Look.right(this,unit,end-160,y+12,160,120,26,Look.medium(a),Look.SECOND);
            end-=Look.wide(small)+12;
        }
        Look.right(this,value<0?"—":number.format(value),end-420,y,420,132,54,Look.heavy(a),value<0?Look.SECOND:Look.LABEL);
    }
}
