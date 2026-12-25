package app.homegym;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import java.io.File;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONException;

/** New versions of this app, one per process: asks the home server (never the internet), and after a tap on Install fetches, checks and
 *  asks the trainer's helper. Nothing begins by itself, and nothing goes on without its page. Main thread only; files and network on "work". */
final class UpdateDesk {
    interface Page {void show(UpdateNews n);}
    private static UpdateDesk one;
    static UpdateDesk get(Context c){if(one==null)one=new UpdateDesk(c.getApplicationContext());return one;}

    private static final int LOOK_MS=20,POLL_MS=1000,FRESH_MS=20000,WATCH_MS=250,LATEST_MS=240000;
    /** Of the version we asked for last: its number, and what ran before. */
    private static final String TO="to",FROM="from";
    private static final String GONE="Nothing was changed. Your home server stopped answering.",OPEN="Nothing was changed: a workout is open. Finish it first.",
            NOTHING="The trainer did not finish it. Restart it: then it installs the new version, or keeps this one.";

    private final Context app;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final ExecutorService work=Executors.newSingleThreadExecutor(r->{Thread t=new Thread(r,"update");t.setDaemon(true);return t;});
    private final SharedPreferences prefs;
    private UpdateNews news;
    private Page page;
    private long askedAt=-FRESH_MS;
    private int question;                                  // answers to an older one are dropped
    private volatile int job;                              // goes up when an installation is given up
    private UpdateRequest request;

    private UpdateDesk(Context app) {
        this.app=app;
        prefs=app.getSharedPreferences("update",Context.MODE_PRIVATE);
        String said=UpdateRequest.said(app);
        if(prefs.getInt(TO,0)==BuildConfig.VERSION_CODE)news=UpdateNews.of(UpdateNews.Step.INSTALLED).to(UpdateNews.Step.INSTALLED,prefs.getString(FROM,""));
        else news=said==null?UpdateNews.of(UpdateNews.Step.ASKING):UpdateNews.of(UpdateNews.Step.NOT_INSTALLED).to(UpdateNews.Step.NOT_INSTALLED,UpdateRequest.sentence(said));
        work.execute(()->UpdateFile.clear(app));
    }
    UpdateNews news(){return news;}
    private void show(UpdateNews n) {
        if(n.step!=news.step)Log.i("HomeGymUpdate",n.step+(n.offer==null?"":" "+n.offer.version)+(n.why.isEmpty()?"":": "+n.why));
        news=n;
        if(page!=null)page.show(n);
    }

    // ---------------------------------------------------------------- what the home server knows

    /** When somebody opens the controls. The answer of a moment ago is good enough, and how the last installation ended stays until it was read. */
    void refresh() {
        if(news.busy() || told() || SystemClock.elapsedRealtime()-askedAt<FRESH_MS)return;
        ask(false);
    }
    private boolean told(){return news.step==UpdateNews.Step.INSTALLED || news.step==UpdateNews.Step.NOT_INSTALLED || news.step==UpdateNews.Step.NO_HELPER;}
    /** Look now: the home server asks GitHub. After an installation that did not work, the version it has is still there. */
    void look() {
        if(news.busy())return;
        boolean github=!told() && news.step!=UpdateNews.Step.NO_SERVER;
        read();
        show(github?news.to(UpdateNews.Step.LOOKING,""):UpdateNews.of(UpdateNews.Step.ASKING));
        ask(github);
    }
    /** What there was to say about the last installation is said. */
    private void read() {
        if(!told())return;
        prefs.edit().remove(TO).remove(FROM).apply();
        if(!UpdateRequest.WORKING.equals(UpdateRequest.said(app)))UpdateRequest.forget(app);      // else the helper still needs it
        show(UpdateNews.of(UpdateNews.Step.ASKING));
    }
    private void ask(boolean look) {
        int mine=++question;
        askedAt=SystemClock.elapsedRealtime();
        work.execute(()->{
            UpdateNews n;
            try {
                if(look)PiClient.lookForUpdate();
                n=UpdateNews.read(PiClient.update(BuildConfig.VERSION_CODE),BuildConfig.VERSION_CODE);
            } catch(PiClient.HttpError e){n=UpdateNews.of(e.status==404?UpdateNews.Step.SERVER_BEFORE:UpdateNews.Step.NO_SERVER);}
            catch(IOException | JSONException | RuntimeException e){n=UpdateNews.of(UpdateNews.Step.NO_SERVER);}
            UpdateNews found=n;
            main.post(()->{
                if(mine!=question || news.busy() || told())return;
                show(found);
                if(found.step==UpdateNews.Step.LOOKING && page!=null)main.postDelayed(()->{if(mine==question && page!=null)ask(false);},POLL_MS);
            });
        });
    }

    // ---------------------------------------------------------------- the page

    void open(Page p){page=p;p.show(news);refresh();}
    /** Closed, by hand or because weight came on: what was not handed over yet is taken back. */
    void close() {
        page=null;
        cancel();
        read();
    }
    /** The controls were closed again. That it is installed is no news the next time. */
    void seen(){if(page==null && news.step==UpdateNews.Step.INSTALLED)read();}
    /** The trainer's helper has it: no way back, and the page stays. */
    boolean handedOver(){return news.step==UpdateNews.Step.INSTALLING;}

    // ---------------------------------------------------------------- Install

    void cancel() {
        if(!news.busy() || handedOver() || request!=null && !request.back())return;
        job++;request=null;
        work.execute(()->UpdateFile.clear(app));
        show(news.to(UpdateNews.Step.READY,""));
    }
    void install(LiftControl motor) {
        if(news.step!=UpdateNews.Step.READY)return;
        int mine=++job;
        question++;
        UpdateNews.Offer o=news.offer;
        show(news.to(UpdateNews.Step.FETCHING,""));
        work.execute(()->{
            String no="";
            try {
                if(open())throw new UpdateFile.Refused(OPEN);
                int[] last={0};
                UpdateFile.fetch(app,o,percent->{
                    if(percent!=last[0]){last[0]=percent;main.post(()->{if(job==mine && news.step==UpdateNews.Step.FETCHING)show(news.at(percent));});}
                    return job==mine;
                });
                main.post(()->{if(job==mine)show(news.to(UpdateNews.Step.CHECKING,""));});
                UpdateFile.check(app,o);
                if(open())throw new UpdateFile.Refused(OPEN);
            } catch(UpdateFile.Refused e){no=e.getMessage();}
            catch(IOException | RuntimeException e){Log.w("HomeGymUpdate","fetch",e);no=GONE;}
            if(!no.isEmpty())UpdateFile.clear(app);
            String why=no;
            main.post(()->{
                if(job!=mine)return;
                if(why.isEmpty())ask(mine,o,motor);else show(news.to(UpdateNews.Step.NOT_INSTALLED,why));
            });
        });
    }
    /** Any workout: with weight, or written down by hand. */
    private boolean open(){return UpdateRequest.workout(app) || !Store.activeHouseholds(app).isEmpty();}
    @android.annotation.SuppressLint("ApplySharedPref")        // it must be on the disk before this process ends
    private void ask(int mine,UpdateNews.Offer o,LiftControl motor) {
        show(news.to(UpdateNews.Step.WAITING,""));
        UpdateRequest.forget(app);
        prefs.edit().putInt(TO,o.code).putString(FROM,BuildConfig.VERSION_NAME).commit();
        UpdateRequest r=request=new UpdateRequest(new File(app.getFilesDir(),UpdateRequest.FILE),motor,()->UpdateRequest.workout(app),SystemClock.elapsedRealtime());
        new Runnable() {
            @Override public void run() {
                if(job!=mine)return;
                if(r.step(SystemClock.elapsedRealtime())){main.postDelayed(this,LOOK_MS);return;}
                Log.i("HomeGymUpdate",r.log);
                request=null;
                if(r.why.isEmpty()){show(news.to(UpdateNews.Step.INSTALLING,""));watch(mine,motor,SystemClock.elapsedRealtime());}
                else show(r.why.equals(UpdateRequest.HELPER)?news.to(UpdateNews.Step.NO_HELPER,""):news.to(UpdateNews.Step.NOT_INSTALLED,r.why));
            }
        }.run();
    }
    /** Android ends this process when it is done. Until then no weight comes on, and the helper may say that it did not work. */
    private void watch(int mine,LiftControl motor,long since) {
        LiftState s=motor==null?null:motor.state();
        if(s!=null && !SleepRequest.off(s))motor.off(LiftState.Who.APP);
        String word=UpdateRequest.said(app);
        boolean late=SystemClock.elapsedRealtime()-since>LATEST_MS;
        if(word!=null && !word.equals(UpdateRequest.WORKING) && !word.matches("[0-9]*") || late)
            show(news.to(UpdateNews.Step.NOT_INSTALLED,late?NOTHING:UpdateRequest.sentence(word)));
        else main.postDelayed(()->watch(mine,motor,since),WATCH_MS);
    }
}
