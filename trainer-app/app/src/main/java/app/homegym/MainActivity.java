package app.homegym;

import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.CountDownTimer;
import android.text.InputFilter;
import android.view.*;
import android.widget.*;

import java.text.DateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Calendar;

import app.homegym.Model.Entry;
import app.homegym.Model.Move;
import app.homegym.Model.Plan;
import app.homegym.Model.Record;

public final class MainActivity extends GymScreen {
    // Practice mode: samples that need no server.
    private static final Plan[] SAMPLES = {
        new Plan("Push and Pull",new Move("Bench Press",4,10,20),new Move("Bar Bench Press",4,10,25),
                new Move("Standing Chest Press",4,10,20),new Move("Seated Row",4,10,25)),
        new Plan("Press and Curl",new Move("Bench Press",4,8,20),new Move("Triceps Pressdown",4,10,15),
                new Move("Seated Row",4,10,20),new Move("Biceps Curl",4,8,12)),
        new Plan("Upper Body",new Move("Bench Press",2,8,20),new Move("Seated Row",2,8,25),new Move("Biceps Curl",1,10,12)),
        new Plan("Lower Body",new Move("Goblet Squat",2,8,30),new Move("Bar Deadlift",2,6,40),new Move("Calf Raise",2,10,20)),
        new Plan("Three Minutes",new Move("Bench Press",1,3,20),new Move("Biceps Curl",1,3,12))
    };
    private static final int[] MINUTES={27,48,12,15,3};
    private Store store;
    private BoardLink link;
    private boolean boardMode,observing,diagnostic,endingTurn;
    private enum StopState { CLEAR, STOPPING, UNCONFIRMED, CHECKING }
    private StopState pausedStop=StopState.CLEAR;
    private boolean checkingStop,stopVerified;
    int priorSensorReps(){return diagnostic?0:resumedReps;}
    private int resumedReps,observedReps;
    private String linkFailure;
    boolean diagnostic(){return diagnostic;}
    boolean boardSelected(){return boardMode;}
    String sensorLabel(){return BoardLink.lab()&&!diagnostic?"SIMULATED BOARD":"MONITOR";}
    LiveSensors.Snapshot sensors(){return observing && link!=null?link.read():null;}
    int readTrace(LiveSensors.Snapshot[] out){return observing && link!=null?link.drain(out):0;}
    boolean preparing(){
        if(diagnostic || !observing || link==null || link.error()!=null)return false;
        BoardTurn.Phase p=link.phase();
        return p==null || p==BoardTurn.Phase.WAITING || p==BoardTurn.Phase.PROFILE;
    }
    @Override public void onWindowFocusChanged(boolean focused){
        super.onWindowFocusChanged(focused);
        if(!focused)trackingHome=false;
        if(link!=null)link.focus(focused);
    }
    String guardLabel(){return link==null?"DISCONNECTED":link.guardLabel();}
    int clientCount(){return link==null?-1:link.clientCount();}
    boolean canClean(){return diagnostic && link!=null && !overlay && link.canClean();}
    void cleanStock(){if(canClean())link.cleanStock();}
    String checkLabel(){return link==null?"DISCONNECTED":link.checkLabel();}
    String sampleLabel(){return link==null?"UNKNOWN":link.sampleLabel();}
    long dockSeconds(){return link==null?0:link.dockSeconds();}
    void checkLink(){if(diagnostic && link!=null && !BoardLink.lab() && !overlay)link.checkLink();}
    String accessLabel(){return link==null?"DISCONNECTED":link.accessLabel();}
    boolean dockConsistent(){return link!=null && link.dockConsistent();}
    String boardError(){return link==null?null:link.error();}
    boolean canEndObserved(){
        LiveSensors.Snapshot s=sensors();
        return !diagnostic && boardMode && BoardLink.lab() && link!=null && link.error()==null
                && s!=null && s.fresh && s.racked && s.grounded
                && ((link.phase()==BoardTurn.Phase.ENDED && s.reps>0)
                    || (link.phase()==BoardTurn.Phase.READY && resumedReps>0)) && s.totalLb==5 && s.tensionLb==0 && s.speedIps==0;
    }
    BoardLink.Action boardAction(){
        return !diagnostic && boardMode && observing && link!=null && !overlay && BoardLink.lab()
                ?link.action():null;
    }
    boolean canChangeLoad(){
        return boardMode && observing && !diagnostic && !endingTurn && !overlay && BoardLink.lab()
                && link!=null && resumedReps==0 && observedReps==0
                && link.phase()==BoardTurn.Phase.READY && link.error()==null && link.read().fresh;
    }
    void dispatch(BoardLink.Action intent){
        if(!endingTurn && intent!=null && boardAction()==intent)link.press(intent);
    }
    boolean canEmergencyStop(){
        return boardMode && !diagnostic && BoardLink.lab() && link!=null
                && !checkingStop && link.canEmergencyStop();
    }
    void emergencyStop(){
        if(canEmergencyStop())link.emergencyStop();
    }
    static final int STOP_RED=0xffbd2639;
    static void stopOnPress(View button){
        // Stop on first contact. Consume the release even if the screen has
        // changed underneath the finger. performClick also supports accessibility.
        button.setOnTouchListener((view,event)->{
            if(event.getActionMasked()==MotionEvent.ACTION_DOWN)view.performClick();
            return true;
        });
    }
    // The simulator records an unresolved load before starting. Pausing, losing
    // the listener or restarting the activity must never clear that obligation.
    private StopState stopState(){
        if(!boardMode || diagnostic || !BoardLink.lab())return StopState.CLEAR;
        if(checkingStop)return StopState.CHECKING;
        if(canEmergencyStop())return StopState.STOPPING;
        boolean pending=link!=null?link.pendingUnload():new PendingUnload(getApplicationContext()).pending();
        return pending?StopState.UNCONFIRMED:StopState.CLEAR;
    }
    private void checkStop(){
        if(!foreground || !hasWindowFocus() || session==null || !session.snapshot().paused
                || stopState()!=StopState.UNCONFIRMED)return;
        disconnectBoard();
        checkingStop=true;
        stopVerified=false;
        linkFailure=null;
        link=new BoardLink(this,this::boardUpdate);
        link.verifyStopped();
        link.focus(hasWindowFocus());
        paused();
    }
    private void disconnectBoard(){
        observing=false;endingTurn=false;checkingStop=false;stopVerified=false;
        if(link!=null)link.close();
        link=null;
    }
    void equipment(Runnable changed){
        if(BoardLink.lab()) {
            actions("Equipment","Android emulator only • No physical resistance",
                    new String[]{"Simulated controller","Manual reps","Sensor monitor"},i->{
                if(i==2){monitor();return;}
                boardMode=i==0;
                changed.run();
            });
        } else {
            actions("Equipment","Only open the monitor with the trainer idle.",
                    new String[]{"Sensor monitor • read only"},i->monitor());
        }
    }
    // A separate, nonrecording view for validating callbacks without a workout.
    private Runnable monitorBack;
    private void monitor(){openMonitor(this::details);}
    private void openMonitor(Runnable closed){
        if(session!=null || !foreground || !hasWindowFocus())return;
        if(!BoardLink.lab()) {
            try {
                if(!Store.activeHouseholds(this).isEmpty()) {
                    Toast.makeText(this,"Finish the saved workout before using the monitor.",Toast.LENGTH_LONG).show();
                    return;
                }
            } catch(RuntimeException unavailable) {
                Toast.makeText(this,"Couldn’t verify saved workouts.",Toast.LENGTH_LONG).show();
                return;
            }
        }
        // The monitor has no workout, user or network dependency. This neutral
        // presentation model is never checkpointed or passed to a writer.
        Move selected=new Move("Cable status",1,1,5);
        monitorBack=closed;
        reset(this::exitMonitor);
        diagnostic=true;
        session=Session.start(new Plan("Monitor",selected),new String[]{names[0]},
                new int[][]{{Session.MIN_WEIGHT}},System.currentTimeMillis());
        observing=true;
        link=new BoardLink(this,this::boardUpdate);
        drawHud();
        pill(stage,"CLOSE",898,15,172,68,CARD,this::exitMonitor);

        clock();
    }
    private void exitMonitor(){
        if(!diagnostic)return;
        Runnable closed=monitorBack;
        monitorBack=null;
        disconnectBoard();diagnostic=false;session=null;
        closed.run();
    }
    private void boardUpdate(){
        if(link==null || session==null)return;
        if(!diagnostic && link.error()!=null) {
            boolean observingBeforeFault=observing;
            linkFailure=link.error();
            stopVerified=false;
            if(sheet!=null)sheet.dismiss();
            disconnectBoard();
            if(observingBeforeFault)pauseWorkout();
            else if(session.snapshot().paused && (restRemaining<0 || pausedStop!=StopState.CLEAR))paused();
            return;
        }
        if(checkingStop){
            if(link.recovering())return;
            checkingStop=false;
            stopVerified=!link.pendingUnload();
            if(session.snapshot().paused)paused();
            return;
        }
        if(!observing && boardMode && !diagnostic && overlay){
            // Do not read the durable marker on every sensor frame. Only a
            // transition into or out of a live stop changes the paused panel.
            if((pausedStop==StopState.STOPPING)!=canEmergencyStop() && session.snapshot().paused)paused();
            return;
        }
        if(!observing || overlay)return;
        if(hud!=null)hud.postInvalidateOnAnimation();
        if(diagnostic)return;
        BoardTurn.Phase phase=link.phase();
        if(phase!=BoardTurn.Phase.ACTIVE && phase!=BoardTurn.Phase.STOPPING && phase!=BoardTurn.Phase.ENDED)return;
        LiveSensors.Snapshot s=link.read();
        if(s.fresh && s.reps>observedReps){
            observedReps=s.reps;
            session.observeReps(resumedReps+observedReps,s.peakW,s.peakRomIn);
            checkpoint();
        }
    }

    private AlertDialog sheet;
    private View video;
    private View hud;
    private CountDownTimer timer;
    private Plan standalone;
    private StartWeights starting;                         // weights set by hand live only for this plan page
    private int tab;
    private boolean overlay, firstLaunch=true;
    private String picking;
    private static final int PICK_DEMO=84;
    SharedPreferences prefs;
    Session session;
    List<Record> previous;
    final String[] names=new String[2];
    int planIndex;
    boolean paired,recovery;

    /** The keyboard brings the system's bars, and Android 6 takes them away again only when it is asked once the keyboard is gone. */
    private final Runnable bars=new Runnable(){@Override public void run() {
        View window=getWindow().getDecorView();
        android.graphics.Rect free=new android.graphics.Rect();
        window.getWindowVisibleDisplayFrame(free);
        window.removeCallbacks(this);
        if(isFinishing() || !hasWindowFocus())return;          // onWindowFocusChanged asks
        if(free.bottom<window.getHeight()*3/4)window.postDelayed(this,500);
        else window.setSystemUiVisibility(5894);
    }};

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        Commissioning.begin(this);
        store=new Store(this);
        prefs=getSharedPreferences("setup",MODE_PRIVATE);
        loadLocalSetup();
        if(state!=null)picking=state.getString("picking");
        boolean samples=prefs.getBoolean("localMode",false);
        if(!samples) {
            try {samples=store.active()!=null;}
            catch(RuntimeException unavailable) {
                // Keep simulator data for recovery without locking out the household.
                logFailure("local practice",unavailable);
                Toast.makeText(this,"Couldn’t open local practice. Your data is still here.",Toast.LENGTH_LONG).show();
            }
        }
        View window=getWindow().getDecorView();
        window.setOnSystemUiVisibilityChangeListener(seen->{if((seen&View.SYSTEM_UI_FLAG_FULLSCREEN)==0)window.postDelayed(bars,300);});
        lift=new LiftFlow(this,sounds=new Sounds(this));
        if(samples)open();else connect();
        lift.reopen();
        // Last, so that its handle stays above every page, the workout too.
        drawer=new Drawer(this,new Drawer.Host() {
            @Override public LiftControl motor(){return LiftFlow.blocker(MainActivity.this).isEmpty()?MotorLink.here(MainActivity.this):null;}
            @Override public ArmState arms(){return motor()==null?null:MotorLink.arms(MainActivity.this);}
            @Override public int color(String name){return MainActivity.this.color(name);}
            @Override public void dim(){dark();}
            @Override public void hold(){lift.hold();}
            @Override public boolean lifting(){Record r=session==null?null:session.snapshot();return r!=null && !r.paused && !r.complete();}
        },sounds);
        ProgramDesk.open(this,programs);
        restarted(getIntent());
    }
    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        restarted(i);
    }
    private void restarted(Intent i) {
        String why=i==null?null:i.getStringExtra(GuardService.NOTICE);
        if(why==null || why.isEmpty())return;
        i.removeExtra(GuardService.NOTICE);
        lift.notice(why);
    }

    // ---- the powered workout. Everything it needs from this page is here

    /** Preference: record reps by hand even where weight control works. */
    static final String BY_HAND="logByHand";
    LiftFlow lift;
    private Sounds sounds;
    private Drawer drawer;
    int colorOf(String uid,String name,int index) {
        if(household())for(Household.Member m:people.members)if(m.uid.equals(uid))return color(m.name);
        if(Guest.is(uid))return Guest.COLOR;
        return index==0?0xff50a5ff:0xff9878ff;
    }
    /** One weight on both arms. */
    boolean bar(Move m) {
        org.json.JSONObject all=household()?dashboard.optJSONObject("movementPicker"):null;
        org.json.JSONObject row=all==null?null:all.optJSONObject(m.movementId);
        return row!=null && "StraightBar".equals(row.optString("accessory"));
    }
    /** Music, volume and sleep live in the drawer. */
    void controls(){drawer.open();}
    /** A workout lifted with weight, for Home and the history before the next refresh. */
    void saved(String uid,Record row) {
        for(Household h:new Household[]{people,waiting})if(h!=null)for(Household.Member m:h.members)if(m.uid.equals(uid))m.add(row);
    }
    /** Custom workouts were made, changed or deleted here. */
    void customs() {
        for(Household h:new Household[]{people,waiting})if(h!=null)CustomStore.overlay(h,false);
        if(household()){PLANS=primary.plans;planIndex=Math.max(0,Math.min(planIndex,PLANS.length-1));libraryState=null;}
    }
    /** After the last page of a workout. */
    void lifted(boolean guest) {
        if(session!=null)return;
        if(!household()){connect();return;}
        if(guest)leaveGuest();else home();
        HouseholdLoader.invalidate();                      // an answer from before the workout does not count
        lastVerification=RecordingQueue.verificationGeneration();
        refreshQuietly();
    }
    private final ProgramDesk.House programs=new ProgramDesk.House() {
        @Override public Household.Member somebody(String uid) {
            for(Household h:new Household[]{waiting,people})if(h!=null)for(Household.Member m:h.members)if(m.uid.equals(uid))return m;
            return null;
        }
        @Override public boolean lifting(){return lift.shown();}
        @Override public void follow(String uid,List<Plan> plans,org.json.JSONObject dash) {
            if(!household() || resumeOnly)return;
            if(plans!=null)waiting=(waiting==null?people:waiting).with(uid,plans,dash);
            if(plans!=null && atHome() && stage.findViewWithTag("profileMenu")==null)home();
            HouseholdLoader.invalidate();
            if(!lift.shown())refreshQuietly();             // else lifted() does it
        }
    };
    /** The page of a workout that is on no shelf here. Its way back leads to the page that opened it. */
    void details(Plan plan,org.json.JSONObject display,Runnable from) {
        int at=0;
        while(at<PLANS.length && !PLANS[at].id.equals(plan.id))at++;
        if(at==PLANS.length || PLANS[at].moves.length==0)try {
            PLANS=Arrays.copyOf(PLANS,Math.max(PLANS.length,at+1));
            PLANS[at]=plan;
            org.json.JSONObject all=dashboard.optJSONObject("workoutDisplay");
            all=all==null?new org.json.JSONObject():ProgramDesk.copy(all);
            all.put(plan.id,display.opt(plan.id));
            dashboard=ProgramDesk.copy(dashboard).put("workoutDisplay",all);
        } catch(org.json.JSONException impossible){return;}
        selectPlan(at);
        origin=from;
        details();
    }
    private Runnable origin;
    /** The saved workout belongs in the history and on Home; the page in front stays until the answer is here. */
    private void refreshQuietly() {
        int attempt=connection;
        refreshing=true;
        HouseholdLoader.refresh(this,new HouseholdLoader.Listener() {
            @Override public void cached(Household copy,List<Record> active){}
            @Override public void refreshed(Household data,Exception error) {
                if(isFinishing() || isDestroyed() || attempt!=connection)return;
                refreshing=false;
                if(error!=null)logFailure("refresh",error);
                receiveRefresh(data);
            }
        });
    }
    /** Every few seconds while the page is there: is it time to ask the server again? Not beside a workout, lifted() asks after its last page. */
    private final Runnable renew=new Runnable(){@Override public void run() {
        stage.removeCallbacks(this);stage.postDelayed(this,3000);
        if(!household() || guestHere() || resumeOnly || session!=null || lift.shown())return;
        // The local date can change even when the server is offline or sends identical data.
        if(!touched && atHome() && stage.findViewWithTag("profileMenu")==null
                && !((Dashboard)stage.getChildAt(0)).currentDay())home();
        if(refreshing || !HouseholdLoader.due())return;
        int attempt=connection;
        refreshing=true;
        Household checked=waiting==null?people:waiting;
        HouseholdLoader.renew(MainActivity.this,checked,new HouseholdLoader.Listener() {
            @Override public void cached(Household copy,List<Record> active){}
            @Override public void refreshed(Household data,Exception error) {
                if(isFinishing() || isDestroyed() || attempt!=connection)return;
                refreshing=false;
                if(error!=null)logFailure("renew",error);
                Household now=waiting==null?people:waiting;
                boolean there=data!=null && !data.offline,same=there && data.same(now);
                android.util.Log.i("HomeGymFresh",there?same?"same":"new":"no server");
                if(data==checked && data!=null) {
                    if(data==now)now.updated=System.currentTimeMillis();
                } else if(same) {
                    now.updated=data.updated;
                    now.stamp=data.stamp;
                    now.revision=data.revision;
                } else if(there)receiveRefresh(data);
            }
        });
    }};
    private long left;
    /** Somebody changed his name, color or numbers: everybody's pages follow with the next answer. */
    void accountChanged(){refreshQuietly();}
    private void startLift() {
        Household.Member[] who=paired && partner!=null?new Household.Member[]{primary,partner}:new Household.Member[]{primary};
        StartWeights page=weights();
        lift.start(plan(),page.source,who,page.totals(),page.edits(),recovery,this::byHand);
    }
    /** Lifting without a plan. Where this app gives no weight it is the simulated page of before. */
    void freeLift(String movementId,int lb,boolean modes) {
        if(household() && primary!=null)freeLift(new Household.Member[]{primary},movementId,lb,modes);
    }
    private void freeLift(Household.Member[] who,String movementId,int lb,boolean modes) {
        lift.free(who,movementId,lb,modes,why->ask("Free lift",why,new String[0],i->{}));
    }
    boolean mayLift(){return household() && LiftFlow.blocker(this).isEmpty();}
    /** The start page itself is in front, with nothing open over it. */
    boolean atHome(){return tab==0 && canLeaveByGesture() && stage.getChildCount()>0 && stage.getChildAt(0) instanceof Dashboard;}
    /** Everybody of the household but these. */
    List<Household.Member> others(String[] uids) {
        java.util.ArrayList<Household.Member> all=new java.util.ArrayList<>();
        if(household())for(Household.Member m:people.members)if(!Arrays.asList(uids).contains(m.uid))all.add(m);
        return all;
    }
    /** With the history if the household is known here, else only who it is. */
    Household.Member member(String uid,String profileId,String name) {
        if(household())for(Household.Member m:people.members)if(m.uid.equals(uid))return m;
        return new Household.Member(profileId,uid,name,0,new org.json.JSONObject(),java.util.Collections.<Plan>emptyList(),java.util.Collections.<Record>emptyList());
    }
    @Override public void onBackPressed() {
        if(drawer!=null && drawer.isOpen()){drawer.close();return;}
        if(lift!=null && lift.back())return;
        if(LiftSummary.back(stage))return;
        super.onBackPressed();
    }
    // Black until a touch, also right after waking: the key that wakes a sleeping screen lands here.
    private View dark;
    private float brightness;
    private void dark() {
        if(dark!=null)return;
        WindowManager.LayoutParams lp=getWindow().getAttributes();
        brightness=lp.screenBrightness;
        lp.screenBrightness=.01f;
        getWindow().setAttributes(lp);
        dark=new View(this);
        dark.setBackgroundColor(BLACK);
        dark.setContentDescription("Tap to wake");
        dark.setOnClickListener(v->light());
        addContentView(dark,new FrameLayout.LayoutParams(-1,-1));
    }
    /** A whole page or the dark screen hides the workout. wake: the dark screen lights up, as with a touch. */
    boolean covered(boolean wake) {
        if(drawer!=null && drawer.covers())return true;
        if(wake)light();
        return dark!=null;
    }
    private void light() {
        if(dark==null)return;
        WindowManager.LayoutParams lp=getWindow().getAttributes();
        lp.screenBrightness=brightness;
        getWindow().setAttributes(lp);
        ((android.view.ViewGroup)dark.getParent()).removeView(dark);
        dark=null;
    }

    // Only these presentation objects switch between the private snapshot and local samples.
    Plan[] PLANS=SAMPLES;
    Library.State libraryState;
    Household people;
    private Household waiting;
    private boolean refreshing;
    private int connection;
    private boolean foreground,resumeOnly;
    private final RecordingQueue.Listener onSync=this::syncFinished;
    private long lastVerification=RecordingQueue.verificationGeneration();
    private Record visibleSummary;
    // Detail reads must never queue in front of starting weights. A canceled HTTP read
    // may finish later, so the request identity also fences every UI update.
    private static final java.util.concurrent.ExecutorService historyReads=
            java.util.concurrent.Executors.newFixedThreadPool(2);
    private java.util.concurrent.Future<?> historyFetch;
    Household.Member primary,partner;
    org.json.JSONObject dashboard;
    private int generation;
    private boolean running;
    private int restRemaining=-1;
    private boolean resumeTimer;
    private long intro;
    private boolean touched;
    private boolean trackingHome,swallowedSwipe;
    private float startX,startY;
    private long swipeBegan;
    private int swipeScreen;
    private Runnable pendingPartner;

    private boolean canLeaveByGesture() {
        return foreground && hasWindowFocus() && session==null && !running && !diagnostic
                && link==null && !observing && !overlay && !resumeOnly && !weightRequest
                && sheet==null && stage.findViewWithTag("actions")==null
                && !lift.shown() && !drawer.isOpen() && dark==null;
    }
    @Override public boolean dispatchTouchEvent(MotionEvent e) {
        int action=e.getActionMasked();
        int height=getWindow().getDecorView().getHeight();
        if(action==MotionEvent.ACTION_DOWN) {
            touched=true;
            swallowedSwipe=false;
            startX=e.getX();startY=e.getY();
            swipeBegan=e.getEventTime();
            swipeScreen=generation;
            trackingHome=height>0 && height-startY<=40*getResources().getDisplayMetrics().density
                    && canLeaveByGesture();
        } else if(swallowedSwipe)return true;
        else if(trackingHome) {
            long elapsed=e.getEventTime()-swipeBegan;
            float rise=startY-e.getY();
            if(action==MotionEvent.ACTION_CANCEL || e.getPointerCount()!=1 || generation!=swipeScreen
                    || elapsed<0 || elapsed>1200 || !canLeaveByGesture())trackingHome=false;
            else if(rise>=height*.2f && Math.abs(startX-e.getX())<rise) {
                trackingHome=false;
                swallowedSwipe=true;
                MotionEvent cancel=MotionEvent.obtain(e);
                cancel.setAction(MotionEvent.ACTION_CANCEL);
                try {super.dispatchTouchEvent(cancel);} finally {cancel.recycle();}
                if(canLeaveByGesture() && generation==swipeScreen) {
                    try {
                        startActivity(new android.content.Intent(android.content.Intent.ACTION_MAIN)
                                .addCategory(android.content.Intent.CATEGORY_HOME)
                                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK));
                    } catch(android.content.ActivityNotFoundException | SecurityException unavailable) {
                        Toast.makeText(this,"Android Home is unavailable.",Toast.LENGTH_SHORT).show();
                    }
                }
                return true;
            }
            if(action==MotionEvent.ACTION_UP)trackingHome=false;
        }
        return super.dispatchTouchEvent(e);
    }
    long introStart() {
        if(intro==0)intro=android.os.SystemClock.uptimeMillis();
        return intro;
    }
    private static final java.util.concurrent.ExecutorService io=java.util.concurrent.Executors.newSingleThreadExecutor();

    boolean household() {return people!=null;}
    boolean hasPartner() {return !household() || partner!=null;}
    boolean timerRunning(){return running;}

    private void loadLocalSetup() {
        connection++; resumeOnly=false; waiting=null; refreshing=false; libraryState=null;
        people=null; primary=null; partner=null;dashboard=null; PLANS=SAMPLES;
        WatchLink.get(this).assignments(null);
        names[0]=prefs.getString("first","Alex");
        names[1]=prefs.getString("second","Sam");
        paired=prefs.getBoolean("paired",false);
        planIndex=prefs.getInt("selected",prefs.contains("plan")?prefs.getInt("plan",0)+2:0);
        if(planIndex<0||planIndex>=PLANS.length)planIndex=0;
    }
    void local() {
        prefs.edit().putBoolean("localMode",true).apply();
        store.close();store=new Store(this);
        loadLocalSetup();firstLaunch=true;
        open();
    }
    String connectionLabel() {
        String when=DateFormat.getDateTimeInstance(DateFormat.SHORT,DateFormat.SHORT).format(new Date(people.updated));
        return (refreshing?"Refreshing":people.offline?"Offline copy":"Household")+"   •   "+when;
    }

    void connect() {
        reset(this::local);
        int attempt=++connection;
        waiting=null;
        refreshing=true;
        resumeOnly=false;
        Welcome.today(this,stage);
        Look.middle(stage,"Home Gym",0,800,1080,70,46,Look.title(this),WHITE);
        Look.middle(stage,"Getting everybody’s workouts…",0,880,1080,44,26,Look.medium(this),Look.SECOND);
        Look.button(this,stage,"Practice Mode",340,1040,400,76,Look.FILL,this::local);
        HouseholdLoader.load(this,new HouseholdLoader.Listener() {
            private boolean shown;
            private boolean valid(){return !isFinishing()&&!isDestroyed()&&attempt==connection;}
            @Override public void cached(Household copy,List<Record> active) {
                if(!valid())return;
                if(copy!=null) {
                    shown=true;
                    showHousehold(copy);
                }
                if(!active.isEmpty()) {
                    for(Record row:active)if(copy==null || !known(copy,row)) {
                        shown=true;
                        recoveryPicker(active);
                        break;
                    }
                }
            }
            @Override public void refreshed(Household result,Exception error) {
                if(!valid())return;
                if(error!=null)logFailure("refresh",error);
                refreshing=false;
                if(shown) {
                    receiveRefresh(result);
                } else if(result!=null)showHousehold(result);
                else {
                    reset(MainActivity.this::local);
                    MainActivity a=MainActivity.this;
                    Welcome.today(a,stage);
                    Look.middle(stage,"Can’t reach your home server",0,800,1080,70,46,Look.title(a),WHITE);
                    Look.middle(stage,"Nothing is saved on this trainer yet. Check that the server is on.",0,880,1080,44,26,Look.medium(a),Look.SECOND);
                    Look.button(a,stage,"Try Again",340,1010,400,80,0xff0a84ff,a::connect);
                    Look.button(a,stage,"Practice Mode",340,1106,400,80,Look.FILL,a::local);
                    if(OldApp.offered(a))Look.button(a,stage,"Original App",340,1202,400,80,Look.FILL,a::oldApp);
                    Welcome.notice(a,stage,1350);
                }
            }
        });
    }

    private void receiveRefresh(Household result) {
        if(result!=null && (!result.offline || people==null || result.updated>people.updated))waiting=result;
        // A workout, summary, profile sheet or touched screen keeps its exact plan
        // and roster. A newer snapshot can be adopted on the next trip home.
        boolean idle=session==null && !resumeOnly && !touched && !weightRequest && sheet==null
                && stage.findViewWithTag("profileMenu")==null;
        if(idle && stage.getChildAt(0) instanceof Welcome) {
            // The same people: the page stays. A tap in the moment before a new one is laid out would meet nothing.
            Welcome page=(Welcome)stage.getChildAt(0);
            if(page.shows(this,waiting==null?people:waiting)) {
                if(waiting!=null)adopt(waiting);
                page.state(this);
            } else if(waiting!=null)showHousehold(waiting);
            else welcome();
        } else if(idle && stage.getChildAt(0) instanceof Dashboard) {
            if(waiting!=null && !applyLatest())return;
            home();
        } else {
            TextView status=stage.findViewWithTag("refreshState");
            if(status!=null)status.setText(waiting==null?"Offline copy":"Update ready");
        }
    }

    private static boolean known(Household data,Record row) {
        for(int i=0;i<row.ownerUids.length;i++) {
            boolean found=false;
            for(Household.Member m:data.members)
                if(m.uid.equals(row.ownerUids[i]) && m.profileId.equals(row.profileIds[i]))found=true;
            if(!found)return false;
        }
        return true;
    }

    // A profile cache is replaceable. An unfinished workout has its own private roster and plan.
    private void recoveryPicker(List<Record> active){
        reset(this::finish);
        Look.middle(stage,"Saved Workouts",0,330,1080,90,64,Look.heavy(this),WHITE);
        Look.middle(stage,"Reopen a workout saved on this trainer.",32,430,1016,50,28,Look.medium(this),Look.SECOND);
        LinearLayout items=new LinearLayout(this);
        items.setOrientation(LinearLayout.VERTICAL);
        ScrollView scroll=place(stage,new ScrollView(this),95,560,890,850);
        scroll.addView(items);
        for(Record row:active) {
            FrameLayout cell=new FrameLayout(this);
            items.addView(cell,new LinearLayout.LayoutParams(890,148));
            FrameLayout card=Look.box(cell,0,0,890,132,Look.FILL,32);
            Look.words(card,row.plan.name,36,24,820,46,32,Look.semi(this),WHITE);
            Look.words(card,android.text.TextUtils.join(" + ",row.owners),36,72,820,36,24,Look.medium(this),Look.SECOND);
            tap(card,"Reopen workout",()->{
                Household saved=new Household();
                saved.updated=row.startedMs; saved.offline=true;
                for(int i=0;i<row.owners.length;i++)saved.members.add(new Household.Member(
                        row.profileIds[i],row.ownerUids[i],row.owners[i],0,new org.json.JSONObject(),
                        java.util.Collections.singletonList(row.plan),new java.util.ArrayList<>()));
                people=saved;
                resumeOnly=true;
                selectOwners(0,saved.members.size()>1?1:-1);
                open();
            });
        }
        Look.button(this,stage,"Household",276,1470,528,84,Look.RAISED,()->{
            if(waiting!=null)showHousehold(waiting);
            else if(people!=null && !resumeOnly)welcome();
            else connect();
        });
        Look.button(this,stage,"Practice Mode",276,1572,528,84,Look.FILL,this::local);
    }
    private void showHousehold(Household data) {adopt(data);welcome();}
    private void adopt(Household data) {
        prefs.edit().putBoolean("localMode",false).apply();
        people=data;waiting=null;resumeOnly=false;
        selectOwners(0,data.members.size()>1?1:-1);
    }
    private boolean applyLatest() {
        if(waiting==null || primary==null || session!=null || resumeOnly)return true;
        int first=-1, second=-1;
        for(int i=0;i<waiting.members.size();i++) {
            Household.Member member=waiting.members.get(i);
            if(member.uid.equals(primary.uid) && member.profileId.equals(primary.profileId))first=i;
            if(partner!=null && member.uid.equals(partner.uid) && member.profileId.equals(partner.profileId))second=i;
        }
        if(first<0 || (partner!=null && second<0)){
            showHousehold(waiting);
            return false;
        }
        people=waiting;waiting=null;
        selectOwners(first,second);
        return true;
    }
    private boolean current(int request) {return !isFinishing()&&!isDestroyed()&&generation==request;}
    private void logFailure(String operation,Exception error) {
        StackTraceElement[] trace=error.getStackTrace();
        String origin="";
        for(StackTraceElement it:trace)if(it.getClassName().startsWith("app.homegym.")){
            origin=it.getFileName()+":"+it.getLineNumber();break;
        }
        android.util.Log.w("GymLink",operation+" "+error.getClass().getSimpleName()+" "+origin
                +(error instanceof PiClient.HttpError?" "+((PiClient.HttpError)error).status:""));
    }

    private void selectOwners(int first,int second) {
        WatchLink.get(this).assignments(people);
        libraryState=null;
        primary=people.members.get(first);
        partner=second<0?null:people.members.get(second);
        names[0]=primary.name; names[1]=partner==null?"":partner.name;
        previous=primary.records;
        PLANS=primary.plans;dashboard=primary.dashboard;
        planIndex=0;paired=false;starting=null;standalone=null;recovery=false;
    }
    // ---- a guest: see Guest
    void guest() {
        if(!household() || session!=null || people.members.isEmpty())return;
        Guest.tidy(prefs);
        ask(Guest.NAME,Guest.ALONE,new String[]{"Pick a workout","Free lift"},i->{
            Household.Member guest=Guest.alone(people.members);
            if(i==1){lift.free(new Household.Member[]{guest},null,0,false,why->ask("Free lift",why,new String[0],n->{}));return;}
            selectOwners(0,-1);
            primary=guest;names[0]=guest.name;previous=guest.records;PLANS=guest.plans;dashboard=guest.dashboard;
            firstLaunch=false;
            showTab(1);
        });
    }
    /** Back to "Who's lifting?". Nobody of the house is signed in by it. */
    private void leaveGuest(){selectOwners(0,people.members.size()>1?1:-1);welcome();}
    boolean guestHere(){return household() && primary!=null && Guest.is(primary.uid);}
    /** A guest who was the partner has gone with that workout page. */
    private void dropGuest() {
        if(!household() || partner==null || !Guest.is(partner.uid))return;
        Library.State place=libraryState;
        int first=people.members.indexOf(primary);
        if(first<0){partner=null;names[1]="";}
        else selectOwners(first,people.members.size()>1?first==0?1:0:-1);
        libraryState=place;
    }
    private void enterHousehold(boolean swap) {
        if(swap && partner!=null)selectOwners(people.members.indexOf(partner),people.members.indexOf(primary));
        if(!applyLatest())return;
        firstLaunch=false;
        drawer.person(primary.uid);
        open();
    }

    void resetLoads(){if(starting!=null)starting.clear();}
    private boolean weightRequest;
    private Runnable weightAction;
    private View weightMask;

    boolean awaitWeights(Runnable action) {
        if(!weightRequest)return false;
        if(weightAction!=null)return true;
        weightAction=action;
        FrameLayout mask=tile(stage,0,0,1080,1920,0,0);
        weightMask=mask;
        LiftSheet.shield(mask);
        mask.postDelayed(()->{
            if(mask!=weightMask)return;
            mask.setBackgroundColor(0xaa000000);
            FrameLayout panel=Look.box(mask,150,800,780,300,Look.FILL,48);
            Look.middle(panel,"Loading starting weights…",0,50,780,70,36,Look.heavy(this),WHITE);
            Look.button(this,panel,"Use Local Estimates",150,164,480,84,Look.RAISED,this::weightsReady);
        },300);
        return true;
    }
    private void weightsReady() {
        weightRequest=false;
        if(weightMask!=null)stage.removeView(weightMask);
        weightMask=null;
        Runnable action=weightAction;
        weightAction=null;
        if(foreground && action!=null)action.run();
        showAddedPartner();
    }

    /** What the server and the stored plan say about these weights. Until then the page has those of the last time. */
    private void prepareWeights() {
        if(!household() || plan().moves.length==0 || (standalone!=null && !editedPractice()) || weights().known)return;
        StartWeights page=weights();
        Household.Member[] members={primary,partner};
        boolean ask=!people.offline || refreshing || waiting!=null,simulated=MotorEndpoint.here(this)==MotorEndpoint.SIMULATOR;
        int request=generation;
        weightRequest=true;
        io.execute(()->{
            StartWeights.Found found=StartWeights.find(this,page.plan,page.source,members,simulated,ask,e->logFailure("weights",e));
            if(page.plan==page.source)for(int i=0;i<2;i++)WeightMemory.store(prefs,members[i],page.plan,found.totals[i]);
            runOnUiThread(()->{
                if(!current(request) || !weightRequest || page!=starting)return;
                page.learn(found);
                weightsReady();
            });
        });
    }

    private void open() {
        try {
            if(!household())previous=store.history();
            else {
                Store selected=Store.forOwner(this,primary.uid);
                store.close();
                store=selected;
            }
            Record saved=store.active();
            restRemaining=store.savedRest();
            boardMode=store.savedBoard() && BoardLink.lab();
            stopVerified=false;
            resumeTimer=false;
            if(saved==null) {
                if(resumeOnly){connect();return;}
                if(firstLaunch) welcome(); else home();
            }
            else {
                if(saved.roster!=null && !known(people,saved)){
                    recoveryPicker(java.util.Collections.singletonList(saved));
                    return;
                }
                session=Session.restore(saved);
                paused();
            }
            firstLaunch=false;
        } catch(RuntimeException e) { storageError(e); }
    }

    private void storageError(RuntimeException e) {
        android.util.Log.e("HomeGym","Local storage",e);
        disconnectBoard();session=null;restMark=-1;
        reset(this::finish);
        Look.middle(stage,"Couldn’t open workout data",0,730,1080,110,54,Look.heavy(this),WHITE);
        Look.middle(stage,"Check free space and reload the last saved set.",0,850,1080,70,28,Look.medium(this),Look.SECOND);
        Look.button(this,stage,"Try Again",340,1030,400,84,accent(),this::open);
    }

    @Override protected void onResume() {
        super.onResume();
        foreground=true;
        light();
        lift.resume();
        drawer.resume();
        if(session!=null && boardMode && session.snapshot().paused && pausedStop!=stopState())paused();
        showAddedPartner();
        RecordingQueue.observe(getApplication(),onSync);
        // Whoever touched the page before the screen went dark is not in the middle of something any more.
        if(left>0 && android.os.SystemClock.elapsedRealtime()-left>=Freshness.WOKEN_MS)touched=false;
        HouseholdLoader.woken();
        stage.post(renew);
    }
    @Override protected void onPause() {
        foreground=false;
        lift.pause();                                  // first of all: weight off
        left=android.os.SystemClock.elapsedRealtime();
        stage.removeCallbacks(renew);
        drawer.pause();
        RecordingQueue.detach(onSync);
        // A delayed weight recommendation can never start a workout behind a lock screen.
        weightAction=null;
        weightsReady();
        if(sheet!=null)sheet.dismiss();
        if(diagnostic)exitMonitor();
        if(session!=null) {
            if(session.snapshot().complete()) {
                Record completed=session.snapshot();
                session=null;
                summary(completed,this::open);
            } else {
                endingTurn=false;
                if(stopVerified){
                    stopVerified=false;
                    linkFailure="Connection lost";
                }
                pauseWorkout(); // checkpoint the last validated sensor sample before closing
            }
        }
        disconnectBoard();
        super.onPause();
    }
    @Override protected void onDestroy() {
        ProgramDesk.close(programs);
        lift.destroy();
        sounds.close();
        cancelHistoryFetch();
        stopTimer();
        PiMedia.stop(video);
        store.close();
        disconnectBoard();
        super.onDestroy();
    }

    int color(String owner) {
        if(household())for(Household.Member m:people.members)
            if(m.name.equals(owner))return m.color!=0?m.color:(m==primary?0xff50a5ff:0xff9878ff);
        if(household() && Guest.NAME.equals(owner))return Guest.COLOR;
        return prefs.getInt("accent."+owner,names[1].equals(owner)?0xff9878ff:0xff50a5ff);
    }
    String goal() {return household()?dashboard.optString("homeGoal","Household"):"Build Muscle";}
    int accent() { return color(names[0]); }
    String initials(String name) {
        if(household())for(Household.Member member:people.members)if(name.equals(member.name)) {
            String initials=DashboardStats.initials(member.dashboard);
            if(!initials.isEmpty())return initials;
        }
        String[] parts=name.trim().split(" +");
        String s=parts[0].substring(0,parts[0].offsetByCodePoints(0,1));
        if(parts.length>1) {
            String end=parts[parts.length-1];
            s+=end.substring(0,end.offsetByCodePoints(0,1));
        }
        return s.toUpperCase(Locale.US);
    }
    Plan plan() { return standalone==null?PLANS[planIndex]:standalone; }
    boolean editedPractice() {return standalone!=null && !standalone.id.isEmpty() && household()
            && planIndex>=0 && planIndex<PLANS.length && standalone.id.equals(PLANS[planIndex].id);}
    Move originalStep(int index) {return (editedPractice()?PLANS[planIndex]:plan()).moves[index];}
    boolean canReplace(int index) {
        if(!household() || session!=null || (standalone!=null && !editedPractice()) ||
                index<0 || index>=plan().moves.length)return false;
        org.json.JSONObject choices=dashboard.optJSONObject("movementPicker");
        Move current=originalStep(index);
        return choices!=null && choices.has(current.movementId) && current.sets==1
                && !current.name.endsWith("(Left)") && !current.name.endsWith("(Right)");
    }
    List<Move> alternatives(int index,boolean all) {
        if(!canReplace(index))return java.util.Collections.singletonList(plan().moves[index]);
        return PracticeMoves.choices(dashboard.optJSONObject("movementPicker"),PLANS,
                originalStep(index),plan().moves[index],all);
    }
    void replaceForPractice(int index,int stride,int count,Move choice) {
        if(!foreground || !canReplace(index) || weightRequest || choice==null)return;
        Plan source=PLANS[planIndex];
        Move checked=null;
        for(Move offered:alternatives(index,true))if(offered.movementId.equals(choice.movementId))checked=offered;
        if(checked==null)return;
        Plan updated=PracticeMoves.swap(source,plan(),index,stride,count,checked);
        StartWeights before=weights();
        standalone=updated==source?null:updated;
        starting=null;
        starting=weights().keep(before);
        // No rewritten or substituted exercise may be recorded against the original template.
        details();
    }
    int minutes(int i) {
        if(standalone!=null && !editedPractice() && i==planIndex)return 2;
        return household()?Math.round(PLANS[i].durationSeconds/60f):MINUTES[i];
    }
    String area(int i) {return household()?PLANS[i].targetArea:(i==3?"Lower":"Upper");}
    private String bookmarkKey(int i) {return household()?"pi.saved."+primary.uid+"."+PLANS[i].id:"saved."+PLANS[i].name;}
    boolean bookmarked(int i) {
        org.json.JSONObject ids=household()?dashboard.optJSONObject("savedIds"):null;
        boolean saved=ids!=null?ids.optBoolean(PLANS[i].id):"saved".equals(PLANS[i].kind);
        return prefs.getBoolean(bookmarkKey(i),saved);
    }
    void bookmark(int i,boolean value) {prefs.edit().putBoolean(bookmarkKey(i),value).apply();}
    View cover(String name) {return Demo.cover(this,name);}
    void selectPlan(int index) {
        if(household())paired=false;
        planIndex=index; standalone=null; starting=null; recovery=false;
        if(!household())prefs.edit().putInt("selected",index).apply();
    }
    void setPaired(boolean value) {
        paired=value && hasPartner();
        if(!household())prefs.edit().putBoolean("paired",paired).apply();
    }
    /** The weights on this plan page. With weight control they follow the dial, else whole pounds are written down. */
    StartWeights weights() {
        Move[] steps=plan().moves;
        if(starting==null || starting.plan!=plan()) {
            Household.Member[] members={household()?primary:null,household()?partner:null};
            starting=new StartWeights(plan(),editedPractice()?PLANS[planIndex]:plan(),
                    new String[]{members[0]==null?"":members[0].uid,members[1]==null?"":members[1].uid});
            int[][] local=household()?null:store.defaults(plan(),names);
            for(int i=0;i<2;i++) {
                double[] saved=WeightMemory.read(prefs,members[i],starting.source);
                for(int j=0;j<steps.length;j++) {
                    boolean same=steps[j]==starting.source.moves[j];
                    if(local!=null)starting.total(i,j,standalone!=null && standalone.name.equals("Free lift")?steps[j].suggested:local[i][j],StartWeights.LAST);
                    else if(same && saved!=null && saved[j]>0)starting.total(i,j,saved[j],StartWeights.SAVED);
                    else if(members[i]!=null && members[i].last(steps[j])!=null)starting.total(i,j,StartWeights.last(members[i],steps[j]),StartWeights.LAST);
                    else if(members[i]==null || !Guest.is(members[i].uid))starting.total(i,j,steps[j].suggested*steps[j].weightPercentage/100.0,StartWeights.NONE);
                }
            }
            for(int j=0;j<steps.length;j++)if(bar(steps[j]))starting.bar(j);
        }
        return starting.mode(mayLift() && !prefs.getBoolean(BY_HAND,false),MotorEndpoint.here(this).cap(this));
    }
    private void stopTimer() { running=false; if(timer!=null)timer.cancel(); timer=null; }
    private void cancelHistoryFetch() {
        if(historyFetch!=null)historyFetch.cancel(true);
        historyFetch=null;
    }
    void reset(Runnable onBack) {
        cancelHistoryFetch();
        pendingPartner=null;
        generation++;
        touched=false;
        weightRequest=false;weightAction=null;weightMask=null;
        stopTimer();
        PiMedia.stop(video);
        video=null;hud=null;overlay=false;
        visibleSummary=null;
        stage.removeAllViews(); back=onBack;
    }
    void home() { disconnectBoard();session=null;showTab(0); }
    void choosePlan() { showTab(1); }
    void custom() { showTab(2); }
    private void showTab(int index) {
        dropGuest();
        if(index==0 && guestHere()){leaveGuest();return;}
        if(index==0 && !applyLatest())return;
        boardMode=false;linkFailure=null;stopVerified=false;
        tab=index;origin=null;
        if(household()){PLANS=primary.plans;dashboard=primary.dashboard;if(planIndex>=PLANS.length)planIndex=0;}
        if(household())paired=false;
        standalone=null; starting=null; recovery=false;
        reset(tab==0?this::finish:this::home);
        if(tab==0) place(stage,Dashboard.create(this),0,0,1080,1920);
        else {
            place(stage,Library.create(this,tab==2),0,0,1080,1920);
        }
        dock(tab,this::home,this::choosePlan,this::custom);
        clock();
        if(household() && people.offline)
            Look.middle(stage,refreshing?"Refreshing":waiting==null?"Offline copy":"Update ready",404,46,272,28,20,Look.semi(this),Look.WARN).setTag("refreshState");
    }
    void single(Move m) {
        if(household())paired=false;
        standalone=new Plan(m.name,new Move(m.name,1,m.target,m.suggested,m.movementId,m.assetId,
                m.seconds,m.restSeconds,m.weightPercentage,m.unweighted,m.perSide));
        starting=null;recovery=false;
        details();
    }
    void details() {
        View screen=Details.create(this);
        reset(()->{ if(!Details.closeSheet(screen)) {if(origin==null)showTab(tab);else origin.run();} });
        place(stage,screen,0,0,1080,1920);
        if(household())PiMedia.prepareOpening(this,plan());
        prepareWeights();
        clock();
    }

    void profile() {
        if(guestHere()){ask(Guest.NAME,Guest.ALONE,new String[]{"Choose who lifts"},i->leaveGuest());return;}
        Runnable prior=back;
        FrameLayout dim=tile(stage,0,0,1080,1920,0x66000000,0);
        dim.setTag("profileMenu");
        Runnable close=()->{stage.removeView(dim);back=prior;};
        back=close;
        tap(dim,"Close menu",close);
        dim.setForeground(null);
        FrameLayout card=tile(dim,620,152,420,404,Look.RAISED,30);
        LiftSheet.shield(card);
        Look.middle(card,initials(names[0]),32,32,72,72,26,Look.semi(this),ink(accent())).setBackground(shape(accent(),36,0));
        Look.words(card,names[0],124,34,276,38,28,Look.semi(this),WHITE);
        Look.words(card,goal(),124,72,276,30,21,Look.medium(this),Look.SECOND);
        menuRow(card,"Your Activity","Your Activity",136,this::history);
        menuRow(card,"Profile & Account","Profile & Account",222,()->{
            close.run();
            if(household())AccountScreen.open(this,this::home);else editProfile(0);
        });
        menuRow(card,"Switch Person","Choose another local profile",308,()->{if(household())selectOwners(0,people.members.size()>1?1:-1);welcome();});
    }
    private void menuRow(FrameLayout card,String name,String say,int y,Runnable go) {
        Look.line(card,28,y-1,364);
        FrameLayout row=Look.box(card,8,y,404,84,0,0);
        Look.words(row,name,24,0,320,84,26,Look.medium(this),WHITE);
        Look.tap(this,row,say,24,go);
    }

    void enterMember(int index) {
        if(!household() || index<0 || index>=people.members.size())return;
        int second=index==0?1:0;
        selectOwners(index,people.members.size()>1?second:-1);
        enterHousehold(false);
    }

    private List<Household.Member> otherLifters() {
        java.util.ArrayList<Household.Member> result=new java.util.ArrayList<>();
        if(partner!=null)result.add(partner);
        if(household())for(Household.Member m:people.members)if(m!=primary && m!=partner)result.add(m);
        if(household() && !guestHere() && (partner==null || !Guest.is(partner.uid)))result.add(Guest.partner());
        return result;
    }
    String[] partnerOptions() {
        if(!household())return new String[]{names[1]};
        List<Household.Member> choices=otherLifters();
        String[] labels=new String[choices.size()];
        for(int i=0;i<labels.length;i++)labels[i]=choices.get(i).name;
        return labels;
    }
    void pickPartner(int optionIndex) {
        if(!household() || session!=null)return;
        List<Household.Member> choices=otherLifters();
        if(optionIndex<0 || optionIndex>=choices.size())throw new IllegalArgumentException("Unknown partner");
        Household.Member choice=choices.get(optionIndex);
        if(choice==partner)return;
        // Weights set by hand belong to a person: the new partner gets none of the one before.
        StartWeights before=starting;
        partner=choice;
        names[1]=partner.name;
        starting=null;
        weightRequest=false;
        if(before!=null && before.plan==plan())starting=weights().keep(before);
        prepareWeights();
    }

    void addProfile() {
        if(!household() || session!=null || sheet!=null)return;
        View source=stage.getChildAt(0);
        sheet=ProfileCreator.show(this,id->directoryChanged(id,source),()->{sheet=null;showAddedPartner();});
    }
    private void showAddedPartner() {
        if(pendingPartner==null || weightRequest || !foreground || sheet!=null)return;
        Runnable reveal=pendingPartner;
        pendingPartner=null;
        reveal.run();
    }
    private void directoryChanged(String id,View source) {
        if(!household() || isFinishing() || isDestroyed())return;
        int attempt=connection;
        if(session==null && stage.getChildAt(0) instanceof Welcome)touched=false;
        refreshing=true;
        HouseholdLoader.refresh(this,new HouseholdLoader.Listener() {
            public void cached(Household copy,List<Record> active) {}
            public void refreshed(Household data,Exception error) {
                if(isFinishing() || isDestroyed() || attempt!=connection)return;
                refreshing=false;
                if(error!=null)logFailure("directory",error);
                // A stray second tap on the dismissal animation must not hide
                // the confirmed profile until the next cold launch.
                if(data!=null && !data.offline && session==null && !resumeOnly
                        && stage.getChildAt(0)==source) {
                    for(Household.Member added:data.members)if(id.equals(added.profileId)){
                        if(source instanceof Welcome){
                            showHousehold(data);
                            return;
                        }
                        if(source instanceof Details && !people.members.contains(added)){
                            // Retain this plan, all edits and the selected primary.
                            // Adopt the complete fresh snapshot on return to Home.
                            for(Household.Member m:people.members)
                                if(m.profileId.equals(id)||m.uid.equals(added.uid)
                                        ||m.name.equalsIgnoreCase(added.name)){receiveRefresh(data);return;}
                            people.members.add(added);
                            waiting=data;
                            int surface=generation;
                            pendingPartner=()->{
                                if(!current(surface) || session!=null || stage.getChildAt(0)!=source
                                        || waiting!=data || stage.findViewWithTag("actions")!=null)return;
                                for(Household.Member m:people.members)
                                    if(id.equals(m.profileId) && added.uid.equals(m.uid)){
                                        ((Details)source).addedPartner(m.name);
                                        break;
                                    }
                            };
                            showAddedPartner();
                            return;
                        }
                        break;
                    }
                }
                receiveRefresh(data);
            }
        });
    }
    private void oldApp() {
        ask("Use original app",OldApp.TEXT,new String[]{"Use original app"},k->{
            Toast.makeText(this,"Switching to the original app…",Toast.LENGTH_LONG).show();
            OldApp.ask(this,LiftFlow.blocker(this).isEmpty()?MotorLink.here(this):null,why->{
                if(!isFinishing() && !isDestroyed())ask("Use original app",why,new String[0],n->{});
            });
        });
    }
    void householdSettings() {
        if(!household() || session!=null)return;
        boolean byHand=prefs.getBoolean(BY_HAND,false);
        String limit=WeightLimit.again(this);
        java.util.List<String> items=new java.util.ArrayList<>(Arrays.asList("Refresh household",byHand?"Lift with weight again":"Log by hand","Sensor monitor","Practice mode"));
        if(!lift.active() && OldApp.offered(this))items.add("Use original app");
        if(!lift.active() && WeightLimit.offered(this))items.add(WeightLimit.ROW+WeightLimit.now(this)+(limit.isEmpty()?"":" again"));
        actions("Household settings",connectionLabel(),items.toArray(new String[0]),i->{
            if(i==0)connect();
            else if(i==1) {
                String why=LiftFlow.blocker(this);
                ask(byHand?"Lift with weight":"Log by hand",byHand?"START WORKOUT turns to weight control again."+(why.isEmpty()?"":"\n\n"+why)
                                :"START WORKOUT then asks you to type in every rep. The app gives no weight until you change this back.",
                        new String[]{byHand?"Lift with weight":"Log by hand"},k->prefs.edit().putBoolean(BY_HAND,!byHand).apply());
            }
            else if(i==2)actions("Sensor monitor","Read only. Open with the trainer idle and weight off.",
                    new String[]{"Open monitor"},k->openMonitor(this::welcome));
            else if(i==3)local();
            else if(items.get(i).startsWith(WeightLimit.ROW))
                actions("Weight limit",(limit.isEmpty()?"":limit+"\n\n")+WeightLimit.TEXT,WeightLimit.CHOICES,k->{
                    WeightLimit.set(this,k);
                    if(stage.getChildAt(0) instanceof Welcome)((Welcome)stage.getChildAt(0)).state(this);
                });
            else oldApp();
        });
    }
    private void welcome() {
        if(drawer!=null)drawer.person("");
        if(!(stage.getChildAt(0) instanceof Welcome))intro=0;
        if(waiting!=null){showHousehold(waiting);return;}
        reset(this::finish);
        View picker=household()?Welcome.create(this,()->enterHousehold(false),()->enterHousehold(true),
                this::connect,()->drawer.sleep()):Welcome.create(this,this::home,()->{
            int first=color(names[0]),second=color(names[1]);
            String other=names[1];names[1]=names[0];names[0]=other;
            prefs.edit().putString("first",names[0]).putString("second",names[1])
                    .putInt("accent."+names[0],second).putInt("accent."+names[1],first).apply();
            home();
        },()->editProfile(0),()->drawer.sleep());
        place(stage,picker,0,0,1080,1920);
        grip(stage);
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putString("picking",picking);
        super.onSaveInstanceState(state);
    }

    void pickDemo(String movement) {
        android.content.Intent intent=new android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(android.content.Intent.CATEGORY_OPENABLE)
            .putExtra(android.content.Intent.EXTRA_LOCAL_ONLY,true).setType("video/mp4")
            .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                    |android.content.Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        picking=movement;
        try {startActivityForResult(intent,PICK_DEMO);}
        catch(android.content.ActivityNotFoundException unavailable) {
            picking=null;
            Toast.makeText(this,"This device has no local file picker.",Toast.LENGTH_LONG).show();
        }
    }
    @Override protected void onActivityResult(int request,int result,android.content.Intent data) {
        super.onActivityResult(request,result,data);
        if(request!=PICK_DEMO)return;
        String movement=picking; picking=null;
        if(result!=RESULT_OK||movement==null||data==null||data.getData()==null)return;
        android.net.Uri uri=data.getData();
        try {
            if(!"content".equals(uri.getScheme())) throw new SecurityException();
            getContentResolver().takePersistableUriPermission(uri,android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION);
            String key="demo."+movement;
            String old=prefs.getString(key,null);
            prefs.edit().putString(key,uri.toString()).apply();
            if(old!=null && !prefs.getAll().containsValue(old)) {
                try { getContentResolver().releasePersistableUriPermission(android.net.Uri.parse(old),
                        android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION); }
                catch(SecurityException ignored) { /* Previous grant was already revoked. */ }
            }
            Toast.makeText(this,"Demo linked to "+movement,Toast.LENGTH_SHORT).show();
        } catch(SecurityException e) {
            Toast.makeText(this,"Choose a local MP4 that allows access.",Toast.LENGTH_LONG).show();
        }
    }

    private void editProfile(int slot) {
        if(household() || session!=null)return;
        LinearLayout col=new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(33,25,33,0);
        TextView label=new TextView(this);
        label.setText(slot==0?R.string.edit_lifter:R.string.edit_partner);
        label.setTypeface(semi);label.setTextSize(0,27);label.setTextColor(WHITE);
        col.addView(label,-1,52);
        EditText input=new EditText(this);
        input.setSingleLine();input.setText(names[slot]);
        input.setTextSize(0,24);input.setTypeface(regular);input.setTextColor(WHITE);
        input.setSelectAllOnFocus(true);
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        input.setContentDescription("Name");
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(16)});
        col.addView(input,-1,78);
        int[] colors={0xff50a5ff,0xff9878ff,0xffffbf32,0xff35bba4,0xffe57394};
        int[] chosen={color(names[slot])};
        LinearLayout swatches=new LinearLayout(this);
        swatches.setGravity(Gravity.CENTER);
        String[] shades={"Blue","Violet","Gold","Teal","Coral"};
        for(int n=0;n<colors.length;n++) {
            int value=colors[n];
            View v=new View(this);
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(54,54);lp.setMargins(8,0,8,0);
            swatches.addView(v,lp);
            v.setSelected(value==chosen[0]);
            v.setBackground(shape(value,27,v.isSelected()?WHITE:0));
            tap(v,shades[n],()->{
                chosen[0]=value;
                for(int i=0;i<colors.length;i++){
                    swatches.getChildAt(i).setSelected(colors[i]==value);
                    swatches.getChildAt(i).setBackground(shape(colors[i],27,colors[i]==value?WHITE:0));
                }
            });
        }
        col.addView(swatches,-1,86);
        TextView note=new TextView(this);
        note.setText(R.string.practice_history_name);
        note.setTextColor(SOFT);note.setTypeface(regular);note.setTextSize(0,21);
        note.setGravity(Gravity.CENTER);
        col.addView(note,-1,54);
        AlertDialog dialog=show(new AlertDialog.Builder(this).setView(col)
                .setNeutralButton(slot==0?"Edit partner":"Edit profile",(d,i)->editProfile(1-slot))
                .setNegativeButton("Cancel",null).setPositiveButton("Save",null));
        input.requestFocus();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            String name=input.getText().toString().trim();
            if(name.isEmpty()||name.equalsIgnoreCase(names[1-slot])) {input.setError("Enter a distinct name");return;}
            names[slot]=name;
            prefs.edit().putString("first",names[0]).putString("second",names[1])
                    .putInt("accent."+name,chosen[0]).apply();
            dialog.dismiss();home();
        });
    }
    private AlertDialog show(AlertDialog.Builder b) {
        AlertDialog d=b.create();
        Window window=d.getWindow();
        window.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
        d.show();
        window.getDecorView().setSystemUiVisibility(5894);
        window.clearFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
        sheet=d;
        window.setBackgroundDrawable(shape(CARD,22,EDGE));
        window.setDimAmount(.7f);
        window.setLayout(Math.min(734,getResources().getDisplayMetrics().widthPixels-52),-2);
        window.setGravity(Gravity.TOP|Gravity.CENTER_HORIZONTAL);
        WindowManager.LayoutParams layout=window.getAttributes();
        layout.y=(int)(getResources().getDisplayMetrics().heightPixels*.29f);
        window.setAttributes(layout);
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE
                |WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING);
        for(int id:new int[]{-1,-2,-3}) {
            Button button=d.getButton(id);
            if(button!=null) { button.setTypeface(Look.semi(this));button.setTextColor(id==-1?accent():WHITE); }
        }
        d.setOnDismissListener(x->{if(sheet==x)sheet=null;});
        return d;
    }

    private boolean synced(Record row){return RecordingQueue.state(row)==RecordingQueue.State.VERIFIED;}
    private void recordingSaved(Record row) {
        RecordingQueue.saved(getApplication());
        HouseholdLoader.invalidate();
        if(people!=null)people.include(row);
        if(waiting!=null)waiting.include(row);
        libraryState=null;
    }

    private void syncFinished() {
        long verified=RecordingQueue.verificationGeneration();
        // Loading everybody's plans costs much memory: not beside a set. lifted() does it after the last page.
        if(lastVerification!=verified && !lift.shown()) {
            lastVerification=verified;
            HouseholdLoader.invalidate();
            if(household() && !refreshing && !resumeOnly) {
                int attempt=connection;
                refreshing=true;
                HouseholdLoader.refresh(this,new HouseholdLoader.Listener() {
                    @Override public void cached(Household copy,List<Record> active) {}
                    @Override public void refreshed(Household result,Exception error) {
                        if(isFinishing() || isDestroyed() || connection!=attempt)return;
                        refreshing=false;
                        if(error!=null)logFailure("verified refresh",error);
                        if(result!=null && !result.offline)receiveRefresh(result);
                    }
                });
            }
        }
        if(visibleSummary!=null && visibleSummary.recording)showSync(visibleSummary);
        ListView list=stage.findViewWithTag("workoutHistory");
        if(list!=null)list.invalidateViews();
        if(RecordingQueue.unreadable()>0 && !reportedReadError) {
            reportedReadError=true;
            Toast.makeText(this,"A saved workout couldn’t be read. The original is still on this device.",Toast.LENGTH_LONG).show();
        }
    }
    private boolean reportedReadError;
    private void showSync(Record row) {
        TextView status=stage.findViewWithTag("recordingStatus");
        if(status==null)return;
        RecordingQueue.State state=RecordingQueue.state(row);
        boolean done=synced(row);
        String detail;
        switch(state) {
            case VERIFIED:detail="SAVED ON YOUR SERVER";break;
            case CHECK_PLAN:detail="SAVED HERE  •  PLAN CHANGED";break;
            case CHECK_PROFILE:detail="SAVED HERE  •  CHECK PROFILE";break;
            case OFFLINE:detail="SAVED HERE  •  OFFLINE";break;
            case UNCONFIRMED:detail="SAVED HERE  •  RETRY SYNC";break;
            default:detail="SAVED HERE  •  SYNCING";
        }
        status.setText(detail);
        status.setTextColor(done?SOFT:GOLD);
        if(!done)tap(status,"Check saved workout",()->{
            String reason;
            if(state==RecordingQueue.State.CHECK_PLAN)reason="The original plan must match before this can sync.";
            else if(state==RecordingQueue.State.CHECK_PROFILE)reason=row.owners.length>1?
                    "Both original profiles must match before this can sync.":"Check the original profile before syncing.";
            else reason="Your workout is on this device. It will retry automatically.";
            actions("Saved on trainer",reason,new String[]{"Check again"},index->{
                RecordingQueue.flush();
                Toast.makeText(this,"Checking saved workouts…",Toast.LENGTH_SHORT).show();
            });
        });
        else {status.setOnClickListener(null);status.setClickable(false);}
    }
    private int rowOwner(Record row) {
        if(household() && row.roster!=null)return HistoryProjection.owner(primary,row);
        return Arrays.asList(row.owners).indexOf(names[0]);
    }
    /** The strength score of the person at Home. */
    void strength() {
        reset(this::home);
        place(stage,new StrengthPage(this,primary,this::home),0,0,1080,1920);
    }
    void history() {history(false);}
    private void history(boolean practice) {
        if(guestHere())return;
        reset(this::home);
        Look.round(this,stage,Look.Mark.BACK,Look.SIDE,74,64,"Close activity",this::home);
        Look.words(stage,practice?"Practice on this device":"Your Activity",124,66,690,80,52,Look.heavy(this),WHITE);
        if(household())Look.button(this,stage,practice?"Household":"Practice",850,74,190,64,Look.FILL,()->history(!practice));
        java.util.ArrayList<Record> rows=new java.util.ArrayList<>();
        java.util.Set<String> present=new java.util.HashSet<>();
        try {
            Store.Rows localRows=household()?Store.historyFor(this,primary.uid,!practice):null;
            if(localRows!=null && localRows.unreadable>0)
                Look.words(stage,"Unavailable entries were kept on this trainer.",124,138,900,36,22,Look.medium(this),Look.WARN);
            if(localRows!=null)for(Record r:localRows) {
                int index=rowOwner(r);
                if(!HistoryProjection.participated(r,index))continue;
                if(r.recording) {
                    present.add("pi:"+primary.uid+":"+r.activityIds[index]);
                }
                rows.add(r);
            }
            if(!practice)for(Record r:previous)
                if(!present.contains(r.id) && HistoryProjection.participated(r,rowOwner(r)))rows.add(r);
        } catch(RuntimeException invalid) {storageError(invalid);return;}
        java.util.Collections.sort(rows,(a,b)->Long.compare(b.finishedMs,a.finishedMs));
        Runnable done=()->history(practice);
        ActivityPage.place(this,stage,rows,new ActivityPage.Words() {
            public int owner(Record r){return rowOwner(r);}
            public String more(Record r) {
                if(r.recording)return BoardLink.lab()?"Lab":synced(r)?"":"Pending";
                return practice || !household()?HistoryProjection.participants(r):ActivityPage.kept(r);
            }
            public void open(Record r) {
                if(household() && !practice && !r.recording) {
                    reset(done);
                    LiftSummary.saved(MainActivity.this,stage,primary,r,done);
                } else summary(r,done);
            }
        });
        Look.fade(stage,1760,160,false,Look.GROUND);
        if(rows.isEmpty()) {
            Look.middle(stage,"No workouts yet",60,820,960,64,44,Look.heavy(this),WHITE);
            Look.middle(stage,practice?"What you practice shows up here.":"Every workout you finish shows up here.",60,890,960,40,26,Look.medium(this),Look.SECOND);
        }
        clock();
    }

    private void requestHistory(Record row,Results screen,TextView status) {
        if(visibleSummary!=row || historyFetch!=null || primary==null)return;
        Household.Member member=primary;
        int request=generation;
        Runnable retry=()->{
            status.setText(R.string.retry_sets);
            status.setTextColor(GOLD);
            tap(status,"Retry loading set details",()->requestHistory(row,screen,status));
        };
        status.setText(R.string.loading_sets);
        status.setTextColor(SOFT);
        tap(status,"Cancel loading set details",()->{cancelHistoryFetch();retry.run();});
        java.util.concurrent.FutureTask<Record> task=new java.util.concurrent.FutureTask<Record>(
                ()->member.detail(row)) {
            @Override protected void done() {
                if(isCancelled())return;
                runOnUiThread(()->{
                    if(historyFetch!=this || !current(request) || visibleSummary!=row || primary!=member)return;
                    historyFetch=null;
                    int index=member.records.indexOf(row);
                    Record result;
                    try {result=get();}
                    catch(Exception error){
                        logFailure("detail",error.getCause() instanceof Exception?(Exception)error.getCause():error);
                        retry.run();return;
                    }
                    if(index<0 || !row.id.equals(result.id) || result.startedMs!=row.startedMs) {
                        retry.run();return;
                    }
                    member.records.set(index,result);
                    visibleSummary=result;
                    stage.removeView(status);
                    screen.showDetails(result);
                });
            }
        };
        historyFetch=task;
        historyReads.execute(task);
    }

    // A refresh leaves the open page alone, but its cached recipe may outlive the workout.
    private boolean removedCustom() {
        if(waiting==null || waiting.offline || primary==null || guestHere() || !"custom".equals(plan().kind))return false;
        for(Household.Member m:waiting.members)if(m.uid.equals(primary.uid) && m.profileId.equals(primary.profileId))
            for(Plan p:m.plans)if(p.id.equals(plan().id))return false;
        return true;
    }
    void start() {
        if(!foreground || session!=null || !hasWindowFocus())return;
        if(plan().moves.length==0){details();return;}
        if(lift.active()){lift.resumeAside();return;}
        if(removedCustom()) {
            ask("Workout no longer available","This workout is no longer in your custom workouts.",new String[]{"Back to Home"},i->home());
            return;
        }
        if(alone() && !boardMode && !prefs.getBoolean(BY_HAND,false)){lone();return;}
        // With weight control this is the way: no question, no wait. The other ways follow when it is not there or not wanted.
        if(household() && !boardMode && !prefs.getBoolean(BY_HAND,false)){startLift();return;}
        byHand("");
    }

    /** One movement from the list, without a workout around it. */
    boolean alone(){return household() && standalone!=null && !editedPractice();}
    /** It is lifted as a free lift: as many sets as somebody likes. */
    private void lone() {
        Move m=plan().moves[0];
        org.json.JSONObject all=dashboard.optJSONObject("movementPicker"),about=all==null?null:all.optJSONObject(m.movementId);
        if(about!=null && !about.optBoolean("cables")) {
            ask(m.name,"This movement needs no weight. In a workout of your own you do it by the clock or count the reps yourself.",new String[]{"Build a Workout"},i->CustomPage.create(this));
            return;
        }
        int[][] own=weights().edits();
        freeLift(paired && partner!=null?new Household.Member[]{primary,partner}:new Household.Member[]{primary},m.movementId,own[0][0]/10,false);
    }

    /** Reps typed in by the lifter, as before weight control. why = the sentence that stops the powered start, or "". */
    private void byHand(String why) {
        if(!foreground || session!=null)return;
        if(guestHere() || paired && partner!=null && Guest.is(partner.uid)) {
            ask(Guest.NAME,why.isEmpty()?Guest.NO_HAND:why+"\n\n"+Guest.NO_HAND,new String[0],i->{});return;
        }
        prepareWeights();
        if(awaitWeights(()->byHand(why)))return;
        if(!household() || boardMode){begin(false);return;}
        final boolean canRecord=!recovery && !editedPractice() && !plan().recipeDigest.isEmpty();
        String blurb=canRecord
                ?(BoardLink.lab()?"Type in your reps. Isolated test, no resistance.":"Type in your reps. The trainer gives no weight.")
                :editedPractice()?"With changed movements it is practice on this device only."
                :recovery?"Recovery practice at 80 %. It is not saved."
                :"Practice only. Your home server does not know this workout.";
        ask(why.isEmpty()?paired?"Partner workout":"Workout":"No weight control",why.isEmpty()?blurb:why+"\n\n"+blurb,
                canRecord?new String[]{"Log by hand","Practice on device"}:new String[]{"Practice on device"},option->begin(canRecord && option==0));
    }
    void ask(String title,String text,String[] items,LiftSheet.Choice choice) {
        Runnable prior=back;
        View[] open=new View[1];
        back=()->{stage.removeView(open[0]);back=prior;};
        open[0]=Look.ask(this,stage,title,text,items,choice,back);
    }

    private void begin(boolean recording) {
        if(!foreground || session!=null || !hasWindowFocus() || (recording && (!household() || boardMode || recovery || editedPractice())))return;
        String[] roster=paired?names.clone():new String[]{names[0]};
        try {
            int[][] weights=new int[roster.length][];
            for(int i=0;i<weights.length;i++)weights[i]=weights().pounds(i,recovery);
            restRemaining=-1;resumeTimer=false;
            if(household()) {
                for(Record prior:Store.activeHouseholds(this)) {
                    if(prior.ownerIndex(primary.uid)>=0 || (paired && prior.ownerIndex(partner.uid)>=0)) {
                        if(prior.ownerIndex(primary.uid)>=0)open();
                        else actions("Workout paused","Finish "+partner.name+"’s saved workout before starting together.",
                                new String[]{"Choose lifter"},i->welcome());
                        return;
                    }
                }
                Household.Member[] people=paired?new Household.Member[]{primary,partner}:new Household.Member[]{primary};
                session=Session.startHousehold(plan(),people,weights,System.currentTimeMillis(),recording);
            } else session=Session.start(plan(),roster,weights,System.currentTimeMillis());
        } catch(RuntimeException e) {storageError(e);return;}
        if(checkpoint()) workout();
    }

    private boolean checkpoint() {
        try {
            Record row=session.snapshot();
            store.save(row,restRemaining,boardMode);
            if(row.complete() && row.recording)recordingSaved(row);
            return true;
        }
        catch(RuntimeException e) { storageError(e);return false; }
    }

    Entry lastSet(String name,String move,int round) {
        Record current=session.snapshot();
        Household.Member source=null;
        if(household()) {
            if(current.roster==null)return null;
            for(Household.Member m:people.members)if(current.ownerIndex(m.uid)==current.owner())source=m;
            if(source==null)return null;
        }
        List<Record> records=source==null?previous:source.records;
        Move step=current.plan.moves[current.move()];
        for(Record r:records) for(Entry e:r.entries) {
            Move old=r.plan.moves[e.move];
            boolean same=source==null?move.equals(old.name):!step.movementId.isEmpty()&&step.movementId.equals(old.movementId);
            if(source!=null && e.owner!=0)continue;
            if(source!=null && !"history".equals(r.plan.kind))same=Player.sameMovement(step,old);
            if((source!=null || name.equals(r.owners[e.owner]))&&same&&e.round==round&&e.reps>0&&e.weight>0&&old.seconds==0)return e;
        }
        return null;
    }
    private void background(Record r) {
        Move m=r.plan.moves[r.move()];
        video=place(stage,household()?PiMedia.demo(this,m):new Demo(this,m.name),0,0,1080,1920);
        if(household())PiMedia.prepare(this,r.plan,r.move());
    }
    void startTimer() {
        if(overlay||session==null||running)return;
        Record r=session.snapshot();
        Move step=r.plan.moves[r.move()];
        if(step.target!=0||step.timedGoal()<=r.reps)return;
        int duration=step.timerStop(r.reps);
        running=true;
        drawHud();
        timer=new CountDownTimer(1000L*(duration-r.reps),200){
            @Override public void onTick(long ms) {
                int elapsed=duration-(int)((ms+999)/1000);
                if(elapsed<=session.snapshot().reps)return;
                session.elapsed(elapsed);
                if(checkpoint())drawHud();
            }
            @Override public void onFinish(){
                running=false;
                session.elapsed(duration);
                if(checkpoint())drawHud();
            }
        }.start();
    }
    private void workout() {
        stopVerified=false;
        if(stopState()!=StopState.CLEAR){pauseWorkout();return;}
        reset(this::pauseWorkout);
        Record r=session.snapshot();
        background(r);
        observing=boardMode && BoardLink.lab() && !r.plan.moves[r.move()].unweighted;
        if(!observing && r.weights[r.owner()][r.move()]==Session.NEEDS_WEIGHT) {
            weightPad(r,Session.MIN_WEIGHT,true,weight->{
                session.adjust(weight-Session.NEEDS_WEIGHT);
                if(checkpoint())workout();
            });
            return;
        }
        if(observing) {
            resumedReps=r.reps;observedReps=0;
            if(link!=null && link.error()!=null)linkFailure=link.error();
            if(linkFailure!=null){disconnectBoard();pauseWorkout();return;}
            if(r.weights[r.owner()][r.move()]<5){
                // Resolve only this turn. Never borrow the other lifter’s load.
                observing=false;
                weightPad(r,5,true,weight->{
                    session.adjust(weight-r.weights[r.owner()][r.move()]);
                    if(checkpoint())workout();
                });
                return;
            }
            if(link==null)link=new BoardLink(this,this::boardUpdate);
            beginBoardTurn(r);
        }
        clock();
        drawHud();
    }
    private void beginBoardTurn(Record r){
        link.begin(r.owners[r.owner()],r.id+"/"+r.entries.size()+"/"+r.move()+"/"+r.round(),
                r.weights[r.owner()][r.move()],r.reps>0);
    }
    private void drawHud() {
        if(hud!=null)stage.removeView(hud);
        hud=place(stage,Player.create(this),0,0,1080,1920);
    }
    void adjust(int by) {
        if(session==null||overlay||observing)return;
        session.adjust(by);
        if(checkpoint())drawHud();
    }
    void rep() {
        if(session==null||overlay||observing)return;
        session.rep();
        if(checkpoint())drawHud();
    }
    void enterWeight() {
        if(observing && !canChangeLoad())return;
        boolean board=observing;
        Record r=session.snapshot();
        int old=r.weights[r.owner()][r.move()];
        weightPad(r,board?5:1,false,weight->{
            if(board){
                if(!canChangeLoad() || weight==old)return;
                session.adjust(weight-old);
                if(checkpoint()){beginBoardTurn(session.snapshot());drawHud();}
            }else adjust(weight-old);
        });
    }
    private void weightPad(Record r,int minimum,boolean required,Choice apply){
        if(required)session.awaitRequiredWeight();
        int old=r.weights[r.owner()][r.move()];
        String owner=r.owners[r.owner()];
        int tint=color(owner);
        Runnable prior=back;
        FrameLayout dim=tile(stage,0,0,1080,1920,0xcf000000,0);
        Runnable close=()->{stage.removeView(dim);back=prior;};
        back=()->{close.run();if(required)pauseWorkout();};
        dim.setOnClickListener(v->back.run());dim.setContentDescription("Close");
        FrameLayout panel=tile(dim,145,427,790,1066,CARD,38);
        LiftSheet.shield(panel);
        panel.setBackground(shape(CARD,38,EDGE));
        tile(panel,352,19,86,5,tint,3);
        center(panel,owner.toUpperCase(Locale.US)+(r.recording?"   •   LOGGED WEIGHT":"   •   SIMULATED WEIGHT"),24,56,742,42,23,bold,tint);
        center(panel,r.plan.moves[r.move()].name,24,104,742,70,43,semi,WHITE);
        TextView value=center(panel,required?"–":String.valueOf(old),50,173,690,149,120,tall,WHITE);
        boolean repeats=false;
        if(old==Session.NEEDS_WEIGHT)for(int j=r.move()+1;j<r.plan.moves.length;j++)
            if(r.weights[r.owner()][j]==Session.NEEDS_WEIGHT && r.plan.moves[r.move()].sharesStart(r.plan.moves[j])){repeats=true;break;}
        String cue=repeats?"   •   APPLIES TO MATCHING BLANK SETS":"";
        TextView hint=center(panel,"ENTER "+minimum+"–100 LB"+cue,25,326,740,42,repeats?18:22,bold,SOFT);
        StringBuilder digits=new StringBuilder();
        for(int i=0;i<12;i++){
            String key=i==9?"CLEAR":i==10?"0":i==11?"⌫":String.valueOf(i+1);
            TextView pad=center(panel,key,66+223*(i%3),391+126*(i/3),211,111,
                    i==9?22:42,bold,WHITE);
            pad.setBackground(shape(0xff252a32,23,EDGE));
            tap(pad,key.equals("⌫")?"Delete digit":key,()->{
                if("CLEAR".equals(key))digits.setLength(0);
                else if("⌫".equals(key)){if(digits.length()>0)digits.setLength(digits.length()-1);}
                else if(digits.length()<3 && (digits.length()>0 || !"0".equals(key)))digits.append(key);
                value.setText(digits.length()==0?"–":digits.toString());
                hint.setTextColor(SOFT);
            });
        }
        pill(panel,required?"PAUSE":"CANCEL",66,927,252,86,DOCK,back);
        pill(panel,"APPLY",335,927,388,86,tint,()->{
            if(digits.length()==0 && !required && !"–".contentEquals(value.getText())){close.run();return;}
            int pounds=digits.length()==0?0:Integer.parseInt(digits.toString());
            if(pounds<minimum || pounds>100){hint.setTextColor(GOLD);return;}
            close.run();
            apply.select(pounds);
        });
    }
    void movementList() {
        if(session==null || endingTurn || diagnostic)return;
        if(!overlay || restMark>=0)pauseWorkout();
        if(overlay && session!=null && stopState()==StopState.CLEAR)
            WorkoutMenu.browse(this,session.snapshot().move());
    }

    private Trophy.Bests practiceBests;
    void endSet() {
        if(session==null||overlay)return;
        if(observing) {
            if(endingTurn||!canEndObserved())return;
            endingTurn=true;
            link.finishTurn(()->{
                endingTurn=false;
                boardUpdate();
                if(overlay||session==null||!canEndObserved())return;
                LiveSensors.Snapshot last=link.read();
                if(!last.fresh || !last.racked || !last.grounded)return;
                observing=false;
                commitSet(last);
            });
            return;
        }
        commitSet(null);
    }

    private void commitSet(LiveSensors.Snapshot sample) {
        Record before=session.snapshot();
        if(before.reps==0||before.paused)return;
        stopTimer();
        if(sample==null)session.endSet(System.currentTimeMillis());
        else session.endSet(System.currentTimeMillis(),sample.peakW,sample.peakRomIn);
        Record after=session.snapshot();
        if(after.complete())disconnectBoard();
        if(!after.complete()) {
            session.pause();
            restRemaining=before.plan.moves[before.move()].restSeconds;
        }
        if(!checkpoint())return;
        overlay=true;
        Runnable next=()->{
            if(after.complete()) {
                session=null;
                summary(after,this::open);
            } else rest();
        };
        Entry e=after.entries.get(after.entries.size()-1);
        if(before.plan.moves[e.move].unweighted){next.run();return;}
        if(practiceBests==null || !before.id.equals(practiceBests.sessionId)) {
            try {
                List<Record> comparison=previous;
                if(household()) {
                    comparison=new java.util.ArrayList<>();
                    java.util.Set<String> seen=new java.util.HashSet<>();
                    for(String uid:before.ownerUids)for(Record past:Store.historyFor(this,uid,before.recording))
                        if(past.roster!=null && seen.add(past.id))comparison.add(past);
                }
                practiceBests=new Trophy.Bests(before,comparison);
            } catch(RuntimeException unavailable) {
                // The workout was already checkpointed. A missing practice
                // comparison must not interrupt handoff or claim a record.
                logFailure("practice history",unavailable);
                next.run();
                return;
            }
        }
        if(practiceBests.update(after,e)) {
            back=next;
            if(hud!=null){stage.removeView(hud);hud=null;}
            place(stage,Trophy.create(this,e.volume,after.owners[e.owner],next),0,0,1080,1920);
        } else next.run();
    }

    private Results summary(Record record,Runnable done) {
        reset(done);
        visibleSummary=record;
        Results result=place(stage,Results.create(this,record,done),0,0,1080,1920);
        if(record.recording) {
            center(stage,"",307,64,456,64,21,bold,GOLD).setTag("recordingStatus");
            showSync(record);
        }
        clock();
        return result;
    }

    private long restMark=-1,restLimit;

    private void trackRest(boolean leave) {
        if(restMark<0)return;
        long now=Math.min(restLimit,android.os.SystemClock.elapsedRealtime());
        if(session!=null && now>restMark)session.addRest(now-restMark);
        restMark=leave?-1:now;
    }

    private void resumeWorkout() {
        if(session==null||session.snapshot().complete())return;
        if(stopState()!=StopState.CLEAR){paused();return;}
        trackRest(true);
        restRemaining=-1;
        session.resume();
        if(checkpoint()) {
            workout();
            if(resumeTimer){resumeTimer=false;startTimer();}
        }
    }

    private void rest() {
        if(stopState()!=StopState.CLEAR){paused();return;}
        Record r=session.snapshot();
        reset(this::pauseWorkout);
        background(r);
        overlay=true;
        FrameLayout v=tile(stage,0,0,1080,1920,0x88000000,0);
        Entry finished=r.entries.get(r.entries.size()-1);
        String owner=r.owners[finished.owner], next=r.owners[r.owner()];
        int volume=r.volume(0)+(r.owners.length>1?r.volume(1):0);
        Move previous=r.plan.moves[finished.move], upcoming=r.plan.moves[r.move()];
        int actualReps=0;
        for(Entry e:r.entries)if(e.owner==finished.owner && r.plan.moves[e.move].target>0)actualReps+=e.reps;
        String[] stats={Integer.toString(r.volume(finished.owner)),Integer.toString(actualReps),
                duration((int)((r.activeMs+r.restMs)/1000))};
        String[] labels={"LBS  VOLUME","REPS","SESSION"};
        for(int i=0;i<3;i++){
            int x=i==0?7:i==1?140:242, width=i==1?99:132;
            center(v,stats[i],x,16,width,63,48,tall,WHITE);
            center(v,labels[i],x,80,width,25,13,bold,SOFT);
        }
        if(r.owners.length>1) {
            center(v,Integer.toString(volume),859,18,194,61,45,tall,WHITE);
            center(v,"LBS  TOGETHER",859,79,194,26,14,bold,SOFT);
            for(int i=0;i<2;i++) {
                int x=12+i*142;
                if(r.owner()==i)tile(v,x,108,128,150,0,16)
                        .setBackground(shape((color(r.owners[i])&0xffffff)|0x44000000,16,color(r.owners[i])));
                center(v,initials(r.owners[i]),x+25,125,78,78,25,medium,ink(color(r.owners[i])))
                        .setBackground(shape(color(r.owners[i]),39,0));
                center(v,r.owners[i].toUpperCase(Locale.US),x,212,128,35,16,bold,WHITE);
            }
        }
        text(v,r.plan.moves[finished.move].name.toUpperCase(Locale.US),64,316,850,78,48,tall,WHITE);
        text(v,"POWER OUTPUT",66,403,367,48,19,semi,SOFT);
        text(v,"RANGE OF MOTION",654,403,361,48,19,semi,SOFT);
        tile(v,66,466,355,2,SOFT,0);tile(v,654,466,355,2,SOFT,0);
        if(finished.peakW>=0) {
            center(v,String.format(Locale.US,"%.1f W  peak",finished.peakW),66,476,355,79,35,semi,color(owner));
            center(v,String.format(Locale.US,"%.1f in  peak",finished.peakRomIn),654,476,355,79,35,semi,color(owner));
            center(v,"SIMULATED BOARD   •   ESTIMATED POWER",40,565,1000,56,17,bold,WHITE);
        } else center(v,r.recording?"MANUAL LOG   •   NO SENSOR DATA":"SIMULATOR   •   NO SENSOR DATA",40,484,1000,67,19,medium,0xffc6cbd2);
        FrameLayout card=tile(v,130,650,820,126,0xee171a20,24);
        boolean timed=previous.target==0;
        String[] metrics={previous.unweighted?"—":Integer.toString(finished.volume),
                Integer.toString(Player.setNumber(r,finished)),duration((int)(finished.activeMs/1000))};
        String[] units={"SET VOLUME  (LB)","SET COMPLETE","ACTIVE TIME"};
        for(int i=0;i<3;i++) {
            center(card,metrics[i],i*273,4,273,81,64,tall,WHITE);
            center(card,units[i],i*273,84,273,33,16,semi,SOFT);
        }
        FrameLayout measured=tile(v,213,813,654,170,0xee171a20,22);
        int goal=timed?previous.timedGoal():previous.repGoal();
        center(measured,finished.reps+" / "+goal,0,12,327,87,68,tall,WHITE);
        center(measured,timed?"SECONDS":"REPS",0,105,327,35,16,semi,SOFT);
        center(measured,previous.unweighted?"—":finished.weight+" lb",327,12,327,87,68,tall,WHITE);
        center(measured,owner.toUpperCase(Locale.US)+"   •   WEIGHT",327,105,327,35,16,semi,SOFT);
        center(v,next,0,1002,1080,66,41,bold,color(next));
        center(v,"Start when ready",0,1080,1080,80,41,regular,WHITE);
        TextView seconds=center(v,duration(restRemaining),0,1186,1080,78,65,tall,WHITE);
        center(v,"REST",0,1270,1080,44,17,semi,WHITE);
        Player.restDial(this,v);
        FrameLayout preview=tile(v,813,1443,248,318,0,0);
        if(household()){
            FrameLayout mask=tile(preview,40,7,168,173,0xff12151a,20);
            mask.setClipToOutline(true);
            place(mask,PiMedia.cover(this,upcoming),0,0,168,173);
        }else if(Demo.available(this,upcoming.name))
            place(preview,cover(upcoming.name),40,7,168,173);
        center(preview,"NEXT MOVE",0,191,248,30,14,bold,SOFT);
        TextView name=center(preview,upcoming.name,0,220,248,65,24,semi,WHITE);
        name.setSingleLine(false);name.setMaxLines(2);
        center(preview,upcoming.prescription(),0,284,248,30,16,medium,SOFT);
        tap(preview,"Review "+upcoming.name,this::movementList);
        tap(place(v,new View(this),26,1772,379,93),"Movements",this::movementList);
        pill(v,"START NEXT SET",414,1778,254,68,color(next),this::resumeWorkout);
        tap(place(v,new View(this),327,1380,426,371),"Start next set",this::resumeWorkout);
        pill(v,"Ⅱ   PAUSE",845,147,195,65,CARD,this::pauseWorkout);
        clock();
        restMark=android.os.SystemClock.elapsedRealtime();
        restLimit=restMark+1000L*Math.max(0,restRemaining);
        timer=new CountDownTimer(1000L*Math.max(0,restRemaining),250) {
            public void onTick(long ms){
                int remaining=(int)((ms+999)/1000);
                if(remaining!=restRemaining){trackRest(false);restRemaining=remaining;if(!checkpoint())return;}
                seconds.setText(duration(remaining));
            }
            public void onFinish(){trackRest(true);restRemaining=0;if(checkpoint())seconds.setText("0:00");}
        }.start();
    }

    void pauseWorkout() {
        if(diagnostic){exitMonitor();return;}
        if(session==null||session.snapshot().complete()||endingTurn)return;
        if(observing && link!=null){
            boardUpdate();
            if(session==null || !observing)return;
            link.hold();
            observing=false;
        }
        trackRest(true);
        if(running)resumeTimer=true;
        session.pause();
        if(checkpoint()) paused();
    }

    private static String duration(int seconds) {
        return String.format(Locale.US,"%d:%02d",seconds/60,seconds%60);
    }

    private void adjustRest(int change) {
        if(session==null || !overlay || restRemaining<0)return;
        restRemaining=Math.max(0,Math.min(3600,restRemaining+change));
        if(checkpoint())paused();
    }

    private void paused() {
        reset(this::finish);
        overlay=true;
        Record r=session.snapshot();
        Move step=r.plan.moves[r.move()];
        boolean resting=restRemaining>=0;
        if(household())place(stage,PiMedia.cover(this,step),0,0,1080,1920);
        else if(Demo.available(this,step.name))place(stage,cover(step.name),0,0,1080,1920);
        Player.restDial(this,stage);
        FrameLayout v=tile(stage,0,0,1080,1920,0xe0000000,0);
        LiftSheet.shield(v);
        String progress=resting?String.format(Locale.US,"%02d:%02d",restRemaining/60,restRemaining%60):step.target==0?
                duration(step.timedGoal()-r.reps):r.reps+" / "+step.repGoal();
        center(v,progress,0,267,1080,170,110,tall,WHITE);
        center(v,resting?"REST":"WORKOUT PAUSED",0,444,1080,65,21,bold,WHITE);
        center(v,r.owners[r.owner()]+"    •    "+step.name+
                (step.unweighted?"":r.weights[r.owner()][r.move()]==Session.NEEDS_WEIGHT?"    •    Set weight":
                        "    •    "+r.weights[r.owner()][r.move()]+(r.weights[r.owner()][r.move()]==1?" lb":" lbs")),24,577,1032,72,33,medium,WHITE);
        pausedStop=stopState();
        if(pausedStop!=StopState.CLEAR){
            boolean stopping=pausedStop==StopState.STOPPING, checking=pausedStop==StopState.CHECKING;
            String status=stopping?"TURNING WEIGHT OFF":checking?"CHECKING STOP":"WEIGHT OFF UNCONFIRMED";
            center(v,status,20,736,1040,90,56,tall,GOLD);
            String detail=stopping || checking?"Waiting for the answer that weight is off.":
                    "Connect again and check the stop before you go on.";
            center(v,detail,20,826,1040,58,25,medium,SOFT);
            if(!checking){
                // Separate from Play, End and manual reps, even on a double tap.
                TextView action=pill(v,stopping?"STOP":"CHECK STOP",378,945,324,96,
                        stopping?STOP_RED:CARD,stopping?this::emergencyStop:this::checkStop);
                action.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,26);
                if(stopping)stopOnPress(action);
            }
            if(linkFailure!=null)center(v,linkFailure,20,1057,1040,58,24,bold,GOLD);
            pill(v,"SAVE & EXIT",420,1164,240,68,CARD,this::finish);
            clock();
            return;
        }
        WorkoutMenu.transport(this,v,r,resting?this::rest:()->{
            if(link!=null && link.phase()==BoardTurn.Phase.STOPPING)return;
            linkFailure=null;resumeWorkout();
        },resting?()->adjustRest(10):null,resting?()->adjustRest(-10):null);
        if(stopVerified){
            center(v,"STOP VERIFIED",20,936,1040,57,26,bold,0xff76e2a6);
            center(v,"Simulated weight is off. Tap play to resume.",20,995,1040,54,23,medium,SOFT);
        } else if(linkFailure!=null){
            center(v,linkFailure,20,936,1040,57,26,bold,GOLD);
            center(v,"Connect again before you go on",20,995,1040,54,23,medium,SOFT);
        }
        if(boardMode)pill(v,"USE MANUAL REPS",378,1360,324,68,CARD,()->{
            if(stopState()!=StopState.CLEAR){paused();return;}
            disconnectBoard();boardMode=false;linkFailure=null;stopVerified=false;
            if(checkpoint())paused();
        });
        pill(v,"END WORKOUT",440,1080,200,64,0xff292929,this::endMenu);
        TextView save=center(v,"SAVE & EXIT",440,1164,200,64,17,bold,WHITE);
        save.setBackground(shape(0xff292929,6,0));
        tap(save,"Save and exit",this::finish);
        tap(center(v,"MOVEMENTS",414,1246,252,66,17,bold,0xffc7cbd1),"Workout movements",this::movementList);
        clock();
    }

    private interface Choice { void select(int index); }
    private void actions(String title,String subtitle,String[] items,Choice choice) {
        Runnable prior=back;
        FrameLayout[] open=new FrameLayout[1];
        Runnable close=()->{
            stage.removeView(open[0]);
            back=prior;
            if(stage.getChildAt(0) instanceof Welcome && waiting!=null)showHousehold(waiting);
        };
        back=close;
        open[0]=Look.ask(this,stage,title,subtitle,items,choice::select,close);
    }

    private void endMenu() {
        if(stopState()!=StopState.CLEAR){paused();return;}
        Record record=session.snapshot();
        boolean logged=!record.entries.isEmpty() || record.reps>0;
        String save=record.recording?(BoardLink.lab()?"Save practice":"Save"):"Save to practice history";
        String[] options=logged?new String[]{save,"Discard workout"}:new String[]{"Discard workout"};
        String caption=record.recording?"Only the sets you logged will be saved.":"Save this practice on this device.";
        actions("End workout?",logged?caption:"No sets or reps logged yet.",options,index->{
            if(!logged || index>0){discard();return;}
            Record ended=session.finishPractice(System.currentTimeMillis());
            try {store.save(ended,-1,boardMode);if(ended.recording)recordingSaved(ended);}
            catch(RuntimeException e){storageError(e);return;}
            disconnectBoard();session=null;
            restRemaining=-1;resumeTimer=false;
            summary(ended,this::open);
        });
    }

    private void discard() {
        actions("Discard workout?","Only this unfinished workout will be removed.",new String[]{"Discard workout"},i->{
            try {store.discard(session.snapshot().id);disconnectBoard();session=null;open();}
            catch(RuntimeException e){storageError(e);}
        });
    }
}
