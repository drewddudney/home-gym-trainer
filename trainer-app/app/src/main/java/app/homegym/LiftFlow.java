package app.homegym;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.Toast;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** The powered workout on the screen. Owns its own layer over the app, gives LiftSession the clock, sound and weights
 *  from the home server, and hands every wish to it. Holds no rule about weight: those live in LiftSession and MotorLink.
 *  Main thread only; files and network on "work". */
final class LiftFlow implements LiftHost,LiftControl.Listener,LiftHud.Owner,LiftMenu.Owner,WatchLink.Owner {
    private static final String TAG="HomeGymLift";
    static final long PULSE_MS=5000;                   // an older heart rate is not shown
    private static final long TICK_MS=100,LINGER_MS=60000,DARK_MS=600000,ALARM_MS=2000,CHEER_MS=8000;
    private static final ExecutorService work=Executors.newSingleThreadExecutor();

    /** Answers of start(): shown by the caller, who also knows the other ways to record a workout. */
    interface Refused {void because(String sentence);}

    private final MainActivity a;
    private final Drawer.Layer layer;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final LiftControl motor;
    private final Sounds sounds;
    private final WatchLink watches;
    private LiftSession session;
    private Workout workout;
    private LiftView view;
    private Map<String,JSONObject> movements=Collections.emptyMap();
    /** Last weights the home server gave for this plan, by lifter and set, for a start without network. */
    private Map<String,Double> remembered=new HashMap<>();
    private LiftGhost ghosts;
    private final int[] beats=new int[4];              // newest heart rate by lifter, and when it came
    private final long[] beatAt=new long[4];
    private LiftHud hud;
    private LiftPause pause;
    private LiftMenu menu;                             // over the running workout, see menu()
    private int finishAfterRack;                      // FINISH on the menu while lifting
    private LiftSheet.ModesPage modes;
    private View sheet,cheer;                          // cheer: records of the last set, for a few seconds
    private int cheered;
    private FrameLayout last,badge;
    private View shy;                              // hidden while RESUME WORKOUT is there
    private boolean told,front,loading,stuck,drawing,kept,discarded;
    private String logged="",said="";
    private String notice="";                          // why the app was started again, until it was read
    private int life;                                  // goes up when a workout ends; late answers are dropped
    private long drawn,pausedAt;
    private int drawnKey,modesOf,followed;             // the sets the open pages were made for
    private Follow follow;

    LiftFlow(MainActivity a,Sounds sounds) {
        this.a=a;this.sounds=sounds;
        layer=new Drawer.Layer(a);
        motor=MotorLink.here(a);
        watches=WatchLink.get(a);
        watches.owner(this);
        CueBook.open(a);
    }

    // ---------------------------------------------------------------- may we?

    /** Why weight control is not available here, in a sentence for the lifter; "" = it is. */
    static String blocker(android.content.Context c) {
        MotorEndpoint here=MotorEndpoint.here(c);
        String locked=Commissioning.locked(c);
        return !locked.isEmpty()?locked:blocker(here,here.level(),here==MotorEndpoint.NONE?"":HouseholdOut.blocker(c));
    }
    static String blocker(MotorEndpoint here,Arming.Level level,String household) {
        if(here==MotorEndpoint.NONE)return "This device has no trainer. Weight control works only on the trainer itself.";
        if(level!=Arming.Level.FULL)return "The app may only read this trainer. It cannot turn weight on.";
        return household==null || household.isEmpty()?"":household+", so this app gives no weight.";
    }
    /** Something of a workout is open: shown, or put aside with "Save & exit". */
    boolean active(){return session!=null || loading;}
    boolean shown(){return hud!=null || last!=null || loading;}
    /** This very workout is open, or may be. */
    boolean plays(String plan){return loading || workout!=null && session!=null && plan.equals(workout.detail.optString("id"));}

    // ---------------------------------------------------------------- start and reopen

    /** By lifter and plan step, 0 = none. totals: the effective pounds per arm behind the numbers on the workout page (StartWeights).
     *  edits: weights set there by hand, tenths per arm. */
    void start(Model.Plan plan,Model.Plan source,Household.Member[] people,double[][] totals,int[][] edits,boolean recovery,Refused no) {
        if(active()){resumeAside();return;}
        String why=blocker(a);
        if(!why.isEmpty()){no.because(why);return;}
        loading=true;
        int mine=++life;
        View wait=busy();
        work.execute(()->{
            Workout ready=null;
            List<LiftTurn> turns=null;
            Map<String,JSONObject> all=null;
            String problem=null;
            int cap=motor.cap()==0?LoadSpec.MAX:motor.cap();
            try {
                JSONObject detail=Recipes.get(a,source.id,people);
                all=Recipes.forStart();
                if(detail==null || all==null || all.isEmpty())throw new LiftPlan.Refused("This workout was never opened on this trainer, and your home server does not answer. Try again when the server is on.");
                if(!source.recipeDigest.isEmpty() && !source.recipeDigest.equals(PiPlans.recipeDigest(detail,source.kind)))
                    throw new LiftPlan.Refused("This workout was changed since this page was opened. Go back and open it again.");
                ready=workout(plan,people,detail);
                Records.recall(ready);
                ModeLock.read(a);
                turns=LiftPlan.read(detail,all,ready);
                turns=swapped(turns,source,plan,all,ready.simulated);
                asShown(turns,plan,totals,edits,recovery,cap);
            } catch(LiftPlan.Refused refused) {
                problem=refused.getMessage();
            } catch(Exception e) {
                Log.w(TAG,"start",e);
                problem="This workout could not be opened.";
            }
            Workout made=ready;
            List<LiftTurn> list=turns;
            Map<String,JSONObject> known=all;
            String sentence=problem;
            main.post(()->{
                loading=false;
                layer.stage.removeView(wait);
                if(mine!=life || a.isFinishing() || !front)return;
                if(sentence!=null){no.because(sentence);return;}
                movements=known;
                remembered=remember(list,plan,totals);
                List<String> notes=notes(list);
                String limit=WeightLimit.before(a,list,cap);
                if(!limit.isEmpty())notes.add(0,limit);
                if(notes.isEmpty()){begin(made,list);return;}
                ask("Before you start",android.text.TextUtils.join("\n\n",notes),new String[]{"Start workout"},i->begin(made,list));
            });
        });
    }
    private Workout workout(Model.Plan plan,Household.Member[] people,JSONObject detail) {
        int n=people.length;
        String[] uids=new String[n],profiles=new String[n],names=new String[n],ids=new String[n];
        for(int i=0;i<n;i++) {
            uids[i]=people[i].uid;profiles[i]=people[i].profileId;names[i]=people[i].name;ids[i]=UUID.randomUUID().toString();
        }
        return new Workout(UUID.randomUUID().toString(),uids,profiles,names,ids,detail,plan.kind,wall(),MotorEndpoint.here(a)==MotorEndpoint.SIMULATOR);
    }
    /** One sentence for all movements that are played differently from the plan in the same way: there may be more than twenty. */
    static List<String> notes(List<LiftTurn> turns) {
        LinkedHashMap<String,java.util.Set<String>> found=new LinkedHashMap<>();
        for(LiftTurn t:turns) {
            String note=LiftPlan.note(t);
            if(note.isEmpty())continue;
            if(!found.containsKey(note))found.put(note,new java.util.LinkedHashSet<>());
            found.get(note).add(t.name);
        }
        List<String> all=new ArrayList<>();
        for(Map.Entry<String,java.util.Set<String>> e:found.entrySet()) {
            int n=e.getValue().size();
            all.add(n==1?e.getValue().iterator().next()+": "+e.getKey()+"."
                    :e.getKey().equals(LiftPlan.CURVE)?"Smart Flex is not ready for "+n+" movements. You get plain weight there."
                    :n+" movements use springs, which are not in this app. They run by the clock: do them by hand or skip them.");
        }
        return all;
    }
    /** Set ids in the order of the plan's steps: every recipe row that is not a rest. */
    static List<String> steps(List<LiftTurn> turns) {
        List<String> ids=new ArrayList<>();
        for(LiftTurn t:turns)if(t.kind!=LiftTurn.Kind.REST && !ids.contains(t.setId))ids.add(t.setId);
        return ids;
    }
    /** Movements exchanged on the workout page. Only the rows that were changed there, not every set of the same movement. */
    static List<LiftTurn> swapped(List<LiftTurn> turns,Model.Plan source,Model.Plan plan,Map<String,JSONObject> all,boolean simulated) throws LiftPlan.Refused {
        if(plan==source)return turns;
        List<String> ids=steps(turns);
        if(plan.moves.length!=source.moves.length || ids.size()!=plan.moves.length)
            throw new LiftPlan.Refused("The changed movements do not fit this workout. Put the original ones back.");
        Map<String,List<LiftTurn>> replaced=new HashMap<>();
        int id=1;
        for(LiftTurn t:turns)id=Math.max(id,t.id+1);
        for(int i=0;i<ids.size();i++) {
            String to=plan.moves[i].movementId;
            if(to.equals(source.moves[i].movementId))continue;
            JSONObject movement=all.get(to);
            if(movement==null)throw new LiftPlan.Refused(plan.moves[i].name+" is new to this trainer, and your home server does not answer. Try again when the server is on.");
            List<LiftTurn> group=new ArrayList<>();
            for(LiftTurn t:turns)if(t.setId.equals(ids.get(i)))group.add(t);
            LiftPlan.Swap s=new LiftPlan.Swap();
            s.fromTurn=group.get(0).id;s.movementId=to;s.movement=movement;
            group=LiftPlan.swap(group,s,simulated,id,new boolean[0],all::get);
            for(LiftTurn t:group)id=Math.max(id,t.id+1);
            replaced.put(ids.get(i),group);
        }
        List<LiftTurn> now=new ArrayList<>();
        for(LiftTurn t:turns) {
            if(!replaced.containsKey(t.setId))now.add(t);
            else if(replaced.get(t.setId)!=null){now.addAll(replaced.get(t.setId));replaced.put(t.setId,null);}
        }
        return now;
    }
    /** The dial begins with the numbers of the workout page. Weights set there by hand stay as they are, like a turn of the dial. */
    static void asShown(List<LiftTurn> turns,Model.Plan plan,double[][] totals,int[][] edits,boolean easier,int cap) {
        for(LiftTurn t:turns)if(t.onMachine())t.light(easier);
        List<String> ids=steps(turns);
        if(ids.size()!=plan.moves.length)return;
        for(LiftTurn t:turns) {
            int step=ids.indexOf(t.setId);
            if(!t.onMachine() || t.lifter<0 || step<0 || !t.movementId.equals(plan.moves[step].movementId))continue;
            StartWeights.Shape shape=new StartWeights.Shape(t);
            if(totals[t.lifter][step]>0) {
                t.suggested=totals[t.lifter][step]*easier(t);
                t.spec=shape.of(totals[t.lifter][step],easier,cap);
            }
            if(edits[t.lifter][step]>0){t.spec=shape.set(edits[t.lifter][step],easier,cap);t.changedByHand=true;}
        }
    }
    /** The weights the workout page showed, by lifter, set and movement: a set whose movement is exchanged later has none. */
    static Map<String,Double> remember(List<LiftTurn> turns,Model.Plan plan,double[][] totals) {
        Map<String,Double> all=new HashMap<>();
        List<String> ids=steps(turns);
        if(ids.size()!=plan.moves.length)return all;
        for(LiftTurn t:turns) {
            int step=ids.indexOf(t.setId);
            if(t.onMachine() && t.lifter>=0 && t.movementId.equals(plan.moves[step].movementId) && totals[t.lifter][step]>0)
                all.put(place(t),totals[t.lifter][step]);
        }
        return all;
    }
    static String place(LiftTurn t){return t.lifter+"/"+t.setId+"/"+t.movementId;}

    private void begin(Workout w,List<LiftTurn> turns) {
        if(session!=null || !front)return;
        workout=w;
        session=new LiftSession(w,turns,motor,new LiftStore(a.getApplicationContext(),this::trouble),this);
        build();
        session.start();
        learnHeights(w);
    }

    /** A lift without a plan, from the dial of a list page or a press of a handle at Home. Weight stays off until the next tap.
     *  lb per arm, 0 = what this movement had last. modes: with the page of the weight modes open. */
    void free(Household.Member[] people,String movementId,int lb,boolean modes,Refused no) {
        if(active()){resumeAside();return;}
        String why=blocker(a);
        if(!why.isEmpty()){no.because(why);return;}
        loading=true;
        int mine=++life;
        View wait=busy();
        boolean simulated=MotorEndpoint.here(a)==MotorEndpoint.SIMULATOR;
        long wall=wall();
        work.execute(()->{
            FreeLift.Ready ready=null;
            String problem=null;
            try {ready=FreeLift.open(a,people,movementId,wall,simulated);}
            catch(LiftPlan.Refused refused){problem=refused.getMessage()+".";}
            catch(RuntimeException e){Log.w(TAG,"free lift",e);problem="Free lift could not be opened.";}
            FreeLift.Ready r=ready;
            String sentence=problem;
            main.post(()->{
                loading=false;
                layer.stage.removeView(wait);
                if(mine!=life || a.isFinishing() || !front)return;
                if(sentence!=null){no.because(sentence);return;}
                movements=r.movements;remembered=new HashMap<>();
                begin(r.workout,r.turns);
                if(lb>0)act(LiftIntent.screen(LiftIntent.Kind.SET_WEIGHT,lb*10));
                if(modes)modes();
            });
        });
    }

    /** After a kill or a restart: the same workout, paused. Does nothing when there is none. */
    void reopen() {
        if(active())return;
        loading=true;
        int mine=++life;
        work.execute(()->{
            LiftStore.Open found=null;
            Map<String,JSONObject> all=null;
            try {
                found=LiftStore.unfinished(a.getApplicationContext());
                if(found!=null)all=Recipes.movements(a);
            } catch(RuntimeException e){Log.w(TAG,"reopen",e);}
            LiftStore.Open open=found;
            Map<String,JSONObject> known=all;
            main.post(()->{
                loading=false;
                if(mine!=life || session!=null || a.isFinishing())return;
                if(open==null){tell();return;}
                movements=known==null?Collections.emptyMap():known;
                workout=open.workout;remembered=new HashMap<>();
                build();
                try {session=LiftSession.restore(open.session,motor,new LiftStore(a.getApplicationContext(),this::trouble),this);}
                catch(IllegalArgumentException damaged) {      // the reps are stored one by one: they are kept, the place in the plan is lost
                    Log.w(TAG,"reopen",damaged);
                    work.execute(()->LiftStore.endOpen(a.getApplicationContext()));
                    workout=null;view=null;watches.show(null);
                    clear();keep(false);
                    ask("Workout ended","The last workout could not be continued. Its sets are saved.",new String[0],i->{});
                    return;
                }
                changed(session.view());
                if(!front)linger();
                tell();
            });
        });
    }
    /** The guard restarted the app after a crash. Said once, above the workout that comes back. */
    void notice(String text){notice=text;tell();}
    private void tell() {
        if(notice.isEmpty() || loading || last!=null)return;
        String text=notice;
        notice="";
        ask("The app was restarted",text,new String[0],i->{});
    }

    // ---------------------------------------------------------------- the layer

    private void build() {
        clear();
        if(ghosts==null)ghosts=new LiftGhost(a);
        hud=GymScreen.place(layer.stage,new LiftHud(a,this),0,0,1080,1920);
        pause=new LiftPause(a,layer.stage,this);
        a.stage.setVisibility(View.INVISIBLE);         // nothing below is drawn or animated during a set
        keep(true);
        main.removeCallbacks(tick);
        main.post(tick);
    }
    private void clear() {
        main.removeCallbacks(draw);drawing=false;
        finishAfterRack=0;
        watches.cover(this,false);
        if(hud!=null)hud.close();
        layer.stage.removeAllViews();
        hud=null;pause=null;menu=null;modes=null;sheet=null;cheer=null;last=null;badge=null;red(false);
        if(shy!=null)shy.setVisibility(View.VISIBLE);
        a.stage.setVisibility(View.VISIBLE);
    }
    private View busy() {
        FrameLayout wait=a.tile(layer.stage,0,0,1080,1920,0xaa000000,0);
        LiftSheet.shield(wait);
        Look.middle(wait,"Opening workout…",145,900,790,120,40,Look.heavy(a),GymScreen.WHITE);
        return wait;
    }
    private void keep(boolean on) {
        if(kept==on)return;
        kept=on;
        if(on)a.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else a.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private final Runnable tick=new Runnable(){@Override public void run() {
        if(session==null)return;
        main.postDelayed(this,TICK_MS);
        session.tick();
        if(session==null || hud==null)return;
        hud.refresh();
        if(menu!=null && menu.over())closeMenu();
        boolean red=motor.state().stillOn();
        if(red!=stuck)draw.run();
        // A forgotten pause may let the screen go dark. Weight is off and the turn is stored.
        boolean paused=view!=null && view.stage==LiftView.Stage.PAUSED;
        if(!paused)pausedAt=0;else if(pausedAt==0)pausedAt=now();
        keep(!paused || now()-pausedAt<DARK_MS);
    }};

    // ---------------------------------------------------------------- LiftHost

    @Override public long now(){return SystemClock.elapsedRealtime();}
    @Override public long wall(){return WorkoutClock.now();}
    /** Fifty a second while weight is on: numbers follow at twenty, everything that matters at once. */
    @Override public void changed(LiftView v) {
        view=v;workout=v.workout;                      // a partner may have joined
        watches.show(v);
        String place="stage "+v.stage+" turn "+v.token,words=v.notice==null?"":v.notice;
        if(!place.equals(logged)){logged=place;Log.i(TAG,place);}
        if(!words.equals(said)){said=words;if(!words.isEmpty())Log.i(TAG,"says "+words);}
        if(hud==null)lift(v.lift);                     // put aside: the session listens to the motor, not this class
        if(hud==null || drawing)return;
        int key=((v.stage.ordinal()*31+v.token)*31+v.reps)*8+(v.weightOn?1:0)+(v.mayTurnOn?2:0)+(v.mayChangeWeight?4:0);
        long wait=key==drawnKey?LiftHud.FRAME_MS-(now()-drawn):0;
        drawnKey=key;
        if(wait<=0)draw.run();
        else {drawing=true;main.postDelayed(draw,wait);}
    }
    private final Runnable draw=new Runnable(){@Override public void run() {
        main.removeCallbacks(this);drawing=false;
        LiftView v=view;
        if(v==null || hud==null)return;
        drawn=now();
        red(motor.state().stillOn());
        if(summary(v,stuck)) {
            if(pause.page()==LiftPause.Page.RED)pause.show(v,false);
            finished(v);return;
        }
        // Weight came on by a handle button: whatever is open must not hide the set.
        if(dismiss(v,stuck,pause.page())){closeSheets();calm();}
        if(stuck) {
            closeMenu();
            if(pause.page()!=LiftPause.Page.RED){pause.show(v,true);pause.bringToFront();cover();}
            return;
        }
        ghosts.follow(v);
        LiftTurn load=LiftHud.Face.aim(v);
        // A page about one set does not outlive it: the next one may be another movement, with other rules and another weight.
        if(modes!=null && (load==null || load.id!=modesOf || v.stage==LiftView.Stage.PAUSED))closeSheets();
        else if(modes!=null)modes.show(load.modes);
        if(follow!=null && v.token!=followed){followed=v.token;follow.turn(v);}
        hud.arms(MotorLink.arms(a));
        hud.show(v);
        pause.show(v,stuck);
        // These pages have the word, and pause has its own buttons.
        if(pause.page()!=LiftPause.Page.NONE){closeMenu();calm();}
        else if(menu!=null)menu.show(v,color(Math.max(0,v.lifter)));
        if(finishAfterRack!=0) {
            if(v.token!=finishAfterRack || pause.page()!=LiftPause.Page.PAUSED || sheet!=null)finishAfterRack=0;
            else if(!v.weightOn && v.lift!=null && v.lift.racked){finishAfterRack=0;end();}
        }
        celebrate(v);
        cover();
    }};
    static boolean summary(LiftView v,boolean stuck){return !stuck && v.stage==LiftView.Stage.FINISHED;}
    static boolean dismiss(LiftView v,boolean stuck,LiftPause.Page shown) {
        // Clear older sheets on entry. End and Discard on the trouble page need to survive readings.
        return stuck || (v.stage==LiftView.Stage.TROUBLE?shown!=LiftPause.Page.TROUBLE:v.weightOn);
    }
    /** Records of the set that was just saved, over the whole screen, a few seconds each. The next weight takes them away, or a tap. */
    private void celebrate(LiftView v) {
        LiftTurn t=v.weightOn || pause.page()!=LiftPause.Page.NONE || menu!=null || sheet!=null || modes!=null?null:LiftHud.lastDone(v);
        if(t==null || t.id==cheered || t.records==null || t.records.isEmpty())return;
        cheered=t.id;
        if(wall()-t.endedWallMs>CHEER_MS)return;       // an older set, seen again after a pause or a restart
        calm();
        cheer=GymScreen.place(layer.stage,Trophy.create(a,records(v,t),LiftHud.here(v)>1?v.workout.names[t.lifter]:"",this::calm).over(hud),0,0,1080,1920);
        hud.hush(true);
    }
    private void calm(){if(cheer!=null){layer.stage.removeView(cheer);cheer=null;if(hud!=null)hud.hush(false);}}
    /** Every record of a set, with what it has beaten. */
    static Trophy.Card[] records(LiftView v,LiftTurn t) {
        Records.Standing old=Records.standing(v.workout,v.turns,t);
        Records.Done now=Records.done(v.workout,t,Collections.<RepResult>emptyList());
        List<Trophy.Card> all=new ArrayList<>();
        for(String what:t.records) {
            if(what.equals(Records.STRENGTH))all.add(new Trophy.Card(RecordLight.Kind.STRENGTH,"One-rep max",(long)Math.floor(now.strength),old==null?0:(long)Math.floor(old.strength),"lb"));
            else if(what.equals(Records.POWER))all.add(new Trophy.Card(RecordLight.Kind.POWER,"Power",Math.round(now.power*LiftHud.METRIC),old==null?0:Math.round(old.power*LiftHud.METRIC),"W"));
            else {
                double sum=now.volume;                 // the whole block counts
                for(LiftTurn o:v.turns)if(o!=t && o.lifter==t.lifter && o.block==t.block && o.status==LiftTurn.Status.DONE && o.movementId.equals(t.movementId) && o.endedWallMs<=t.endedWallMs)
                    sum+=Records.done(v.workout,o,Collections.<RepResult>emptyList()).volume;
                all.add(new Trophy.Card(RecordLight.Kind.VOLUME,"Block volume",(long)Math.floor(sum),old==null?0:(long)Math.floor(old.volume),"lb"));
            }
        }
        return all.toArray(new Trophy.Card[0]);
    }
    /** TalkBack reads the page on top only, not the dial and buttons that lie dark behind it. */
    private void cover() {
        watches.cover(this,sheet!=null);
        int dark=View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS,seen=View.IMPORTANT_FOR_ACCESSIBILITY_YES;
        if(pause!=null)pause.setImportantForAccessibility(sheet!=null?dark:seen);
        if(hud!=null)hud.setImportantForAccessibility(sheet!=null || pause.page()!=LiftPause.Page.NONE?dark:seen);
    }
    @Override public void cue(Cue cue,LiftTurn turn){sounds.play(cue);watches.cue(cue,turn);}
    @Override public List<CueRules.Rule> tips(){return CueBook.all();}
    /** The tone belongs to the workout sounds; the voice has a volume of its own, of the one who lifts. */
    @Override public void tip(CueRules.Tip tip,LiftTurn turn) {
        String uid=workout.uids[turn.lifter];
        boolean voice=tip.aloud && CueBook.percent(a,uid)>0;
        Log.i(TAG,"tip rep "+tip.rep+(voice?" aloud":" chime"));
        sounds.play(Cue.TIP);
        if(voice)CueBook.say(a,tip.rule,uid);
    }

    /** The weights the workout page showed at once, so that nobody who starts quickly lifts 5 lb; then one request per lifter for the newest. */
    @Override public void refreshWeights(Workout w,List<LiftTurn> all,List<LiftTurn> open) {
        int mine=life;
        for(int l=0;l<w.uids.length;l++) {
            int lifter=l;
            List<LiftTurn> own=new ArrayList<>();
            for(LiftTurn t:open)if(t.lifter==l && t.onMachine())own.add(t);
            if(own.isEmpty())continue;
            if(Guest.is(w.uids[l])) {                  // 5 lb until the guest sets a weight
                main.post(()->{if(session!=null && mine==life)for(LiftTurn t:own)session.unknown(t.id);});
                continue;
            }
            main.post(()->suggest(mine,own,false));
            work.execute(()->{
                Map<Integer,Double> answer;
                try {answer=LiftWeights.fetch(w,lifter,all);}
                catch(Exception offline) {
                    Log.w(TAG,"weights "+offline.getClass().getSimpleName());
                    main.post(()->{if(session!=null && mine==life)for(LiftTurn t:own)session.offline(t.id);});
                    return;
                }
                main.post(()->{
                    List<LiftTurn> fresh=new ArrayList<>();
                    if(session!=null && mine==life)for(LiftTurn t:own) {
                        if(answer.get(t.id)!=null){remembered.put(place(t),answer.get(t.id));fresh.add(t);}
                        else {remembered.remove(place(t));session.unknown(t.id);}
                    }
                    suggest(mine,fresh,true);
                });
            });
        }
    }
    /** fresh: the server said so just now. Everything else is asked again after the next set. */
    private void suggest(int mine,List<LiftTurn> own,boolean fresh) {
        if(session==null || mine!=life)return;
        for(LiftTurn t:own) {
            Double full=remembered.get(place(t));
            if(full==null)continue;
            double lb=full*easier(t);
            if(fresh)session.suggested(t.id,lb);else session.guessed(t.id,lb);
        }
    }
    /** Some movements ask for an arm position that depends on how tall the lifter is. Asked once per workout, kept for the next. */
    private void learnHeights(Workout w) {
        for(int i=0;i<w.uids.length;i++) {
            int lifter=i;
            if(Guest.is(w.uids[i]))continue;
            work.execute(()->{
                try(PiClient client=new PiClient(w.profileIds[lifter],w.names[lifter])) {
                    if(!w.uids[lifter].equals(client.uid))return;
                    JSONObject account=(JSONObject)client.get("/v6/api/users/userinfo");
                    Burn.learn(a.prefs,client.uid,account);
                    int inches=account.optInt("heightInches");
                    if(inches>=48 && inches<=90)a.prefs.edit().putInt("inches."+client.uid,inches).apply();
                } catch(Exception offline){/* the last known height stays */}
            });
        }
    }
    /** Recovery takes 80 % of the full weight; a warm-up that is lighter already stays. */
    static double easier(int percent){return percent<=80?1:80.0/percent;}
    private static double easier(LiftTurn t){return t.light?easier(LiftPlan.percent(t.recipe)):1;}

    private void trouble(String message){Log.i(TAG,"says "+message);Toast.makeText(a,message,Toast.LENGTH_LONG).show();}

    // ---------------------------------------------------------------- the link without a workout

    /** At Home, also with a workout put aside, the weight is held at 5 lb and any press of a handle is undone. */
    @Override public void lift(LiftState s) {
        if(s==null || hud!=null)return;
        undone(s);
        if(s.stillOn()==stuck)return;
        red(s.stillOn());
        if(stuck && pause==null)pause=new LiftPause(a,layer.stage,this);
        if(pause!=null)pause.show(null,stuck);
    }
    /** A handle was pressed where no set is shown: say why the weight went off again. */
    private void undone(LiftState s) {
        boolean now=s!=null && s.note.equals(LoadTurn.NOT_YET);
        if(now && !told) {
            if(session==null && a.atHome())a.freeLift(null,0,false);     // the next press gives the weight that the dial shows then
            else if(!TrainerPage.inFront)trouble("Weight comes on during a set");      // that page asks for the press and shows it
        }
        told=now;
    }
    /** Weight does not go off although asked for: the page and a sound, again every two seconds until it is off. */
    private void red(boolean on) {
        if(on==stuck)return;
        stuck=on;
        main.removeCallbacks(alarm);
        if(on)alarm.run();
    }
    private final Runnable alarm=new Runnable(){@Override public void run() {
        sounds.play(Cue.ALARM);
        main.postDelayed(this,ALARM_MS);
    }};
    @Override public void rep(int token,RepResult rep){}
    @Override public void stretch(int token,SetResult result){}
    private void openLink() {
        MotorEndpoint here=MotorEndpoint.here(a);
        if(session!=null)motor.open(session);
        // An app that may only read leaves the trainer alone until somebody opens the monitor.
        else if(here!=MotorEndpoint.NONE && here.level()!=Arming.Level.WATCH)motor.open(this);
    }

    // ---------------------------------------------------------------- the activity's life

    /** The screen that uses the link now. One that dies late must not cut off the next one. */
    @android.annotation.SuppressLint("StaticFieldLeak") private static LiftFlow holder;
    void resume() {
        front=true;holder=this;
        main.removeCallbacks(leave);
        openLink();
        watches.open();
    }
    void pause() {
        front=false;
        if(session!=null && view!=null && view.stage!=LiftView.Stage.FINISHED)
            session.act(new LiftIntent(LiftIntent.Kind.PAUSE,LiftState.Who.APP,-1,0,0,null));
        linger();
    }
    /** Weight is off at once; the connection stays a minute, for a look at another app. */
    private void linger(){main.removeCallbacks(leave);main.postDelayed(leave,LINGER_MS);}
    private final Runnable leave=new Runnable(){@Override public void run(){if(!front)motor.close();}};
    void destroy() {
        main.removeCallbacksAndMessages(null);
        life++;
        if(hud!=null)hud.close();
        session=null;
        watches.leave(this);
        if(holder==this){holder=null;motor.close();}   // also when only the page goes and the process stays: nobody would close it later
    }

    // ---------------------------------------------------------------- the watches

    /** From a wrist. Weight off, pause and end always work. For the rest somebody must be able to see this screen, and the workout on it:
     *  behind a page or the dark screen nobody would see that the next press of a handle brings the weight of the set. */
    @Override public boolean wish(LiftIntent i) {
        boolean off=i.kind==LiftIntent.Kind.OFF,resume=i.kind==LiftIntent.Kind.RESUME,end=i.kind==LiftIntent.Kind.LEAVE;
        if(session==null)return false;
        if(!off && !end && i.kind!=LiftIntent.Kind.PAUSE && (!front || hud==null && !resume || a.covered(resume)))return false;
        if(resume || end){resumeAside();closeSheets();}       // as a tap on Resume would find it: nothing in front of the workout
        session.act(i);
        return true;
    }
    /** Every value is saved, the newest one is shown. */
    @Override public void heart(int lifter,long wallMs,int bpm) {
        if(session==null || lifter<0 || lifter>=beats.length || bpm<30 || bpm>240)return;
        beats[lifter]=bpm;beatAt[lifter]=now();
        session.heart(lifter,bpm);
    }
    @Override public void energy(int lifter,double kcal){if(session!=null)session.energy(lifter,kcal);}
    @Override public void say(String text){trouble(text);}

    // ---------------------------------------------------------------- wishes

    @Override public void act(LiftIntent i){
        if(session==null)return;
        if(sheet!=null && i.kind==LiftIntent.Kind.ON)return;
        session.act(i);
        // A redundant OFF may leave the view unchanged. Retire its pre-stop challenges too.
        if(i.kind==LiftIntent.Kind.OFF || i.kind==LiftIntent.Kind.PAUSE)watches.stop();
    }
    @Override public void hold(){act(LiftIntent.screen(LiftIntent.Kind.PAUSE));}
    @Override public int color(int lifter) {
        if(workout==null || lifter<0 || lifter>=workout.uids.length)return a.accent();
        return a.colorOf(workout.uids[lifter],workout.names[lifter],lifter);
    }
    @Override public String initials(int lifter){return a.initials(workout.names[lifter]);}
    @Override public JSONObject movement(String id){return id==null?null:movements.get(id);}
    @Override public LiftGhost ghosts(){return ghosts;}
    @Override public boolean option(String what,int lifter){return workout!=null && lifter<workout.uids.length && a.prefs.getBoolean(what+"."+workout.uids[lifter],false);}
    @Override public void option(String what,int lifter,boolean on){a.prefs.edit().putBoolean(what+"."+workout.uids[lifter],on).apply();}
    @Override public boolean recovery(LiftTurn t){return t.light;}
    @Override public int heart(int lifter){return lifter<beats.length && beatAt[lifter]>0 && now()-beatAt[lifter]<PULSE_MS?beats[lifter]:0;}
    @Override public double height(int lifter){return a.prefs.getInt("inches."+workout.uids[lifter],0);}

    /** The hardware back key and the back gesture. true = used here. */
    boolean back() {
        if(stuck)return true;
        if(last!=null)return LiftSummary.back(layer.stage);
        if(sheet instanceof MovementPage && ((MovementPage)sheet).stepBack())return true;
        if(modes!=null || sheet!=null){closeSheets();return true;}
        if(menu!=null){closeMenu();return true;}
        if(hud==null)return false;
        if(pause.page()==LiftPause.Page.NONE)hold();
        return true;                                   // no way out by accident; the pause page has the doors
    }
    /** A tap beside the controls: the menu comes, or goes. The workout runs on and the weight stays as it is; only its buttons do something. */
    @Override public void menu() {
        if(menu!=null){closeMenu();return;}
        if(view==null || view.turn==null || hud==null || last!=null || sheet!=null || modes!=null || pause.page()!=LiftPause.Page.NONE)return;
        calm();
        menu=new LiftMenu(a,layer.stage,this,view,color(Math.max(0,view.lifter)));
    }
    @Override public LiftView currentTurn(){return view;}
    private void closeMenu(){if(menu!=null){layer.stage.removeView(menu);menu=null;}}
    private void closeSheets() {
        if(modes!=null){layer.stage.removeView(modes);modes=null;hud.modes(false);}
        if(sheet!=null){layer.stage.removeView(sheet);sheet=null;cover();}
        follow=null;
    }
    /** What the open sheet does when another turn comes. Questions about the whole workout do nothing. */
    private interface Follow {void turn(LiftView v);}
    private void follow(Follow f){follow=f;followed=view.token;}
    @Override public void modes() {
        LiftTurn load=view==null?null:LiftHud.Face.aim(view);
        if(modes!=null || load==null || load.spring() || view.weightOn || hud==null)return;
        if(view.stage==LiftView.Stage.PAUSED)return;
        closeSheets();closeMenu();calm();
        hud.modes(true);
        int of=modesOf=load.id;                            // the wish says which set it was made for
        modes=new LiftSheet.ModesPage(a,layer.stage,load.modes,load.planned.spotter==LoadSpec.DROP,movement(load.movementId),color(Math.max(0,view.lifter)),
                m->act(new LiftIntent(LiftIntent.Kind.MODES,LiftState.Who.SCREEN,-1,of,0,m)),assistance->{
                    closeSheets();
                    sheet=LiftSheet.ask(a,layer.stage,assistance?"Assistance":"Weight modes",assistance?LiftSheet.ABOUT_HELP:LiftSheet.ABOUT_MODES,
                            new String[0],i->{},()->{closeSheets();modes();});
                    follow(v->{LiftTurn now=LiftHud.Face.aim(v);if(now==null || now.id!=of)closeSheets();});
                    cover();
                },this::closeSheets);
    }
    @Override public void moves() {
        if(view==null || view.weightOn || hud==null)return;
        closeSheets();closeMenu();calm();
        if(FreeLift.is(view.workout)){movement(view.turn);return;}
        list(-1);
    }
    /** The list of the whole workout, scrolled to there, -1 = to the current movement. With the next turn it is made again. */
    private void list(int scroll) {
        closeSheets();
        sheet=LiftSheet.moves(a,layer.stage,view,color(Math.max(0,view.lifter)),scroll,this::movement,this::closeSheets);
        follow(v->list(LiftSheet.scrolled(sheet)));
        cover();
    }
    /** The page of one movement: replace it, take it easier, its history, go to it. */
    private void movement(LiftTurn t) {
        if(view==null || view.weightOn || session==null)return;
        closeSheets();
        Workout w=view.workout;
        int who=t.lifter<0?Math.max(0,view.lifter):t.lifter,mine=life;
        LiftSwap page=GymScreen.place(layer.stage,new LiftSwap(a,a.member(w.uids[who],w.profileIds[who],w.names[who]),t,FreeLift.is(w),current(view,t),movements,new LiftSwap.Owner() {
            @Override public void swap(LiftTurn from,Matches.Pick to) {
                closeSheets();
                act(new LiftIntent(LiftIntent.Kind.SWAP,LiftState.Who.SCREEN,-1,0,0,to.from(from.id)));
            }
            @Override public Boolean light(LiftTurn x){return FreeLift.is(view.workout) || !x.onMachine() || x.spring() || !changeable(x)?null:recovery(x);}
            @Override public void light(LiftTurn x,boolean on){lighter(x,on);}
            @Override public void go(LiftTurn x) {
                boolean resume=view!=null && view.stage==LiftView.Stage.PAUSED;
                closeSheets();
                act(LiftIntent.screen(LiftIntent.Kind.JUMP,x.id));
                if(resume)act(LiftIntent.screen(LiftIntent.Kind.RESUME));
            }
            @Override public void about(String title,String text) {
                View open=sheet;
                View[] box=new View[1];
                box[0]=LiftSheet.ask(a,layer.stage,title,text,new String[0],i->{},()->layer.stage.removeView(box[0]));
                open.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                    @Override public void onViewAttachedToWindow(View v){}
                    @Override public void onViewDetachedFromWindow(View v){layer.stage.post(()->layer.stage.removeView(box[0]));}
                });
            }
            @Override public void close(){closeSheets();}
        }),0,0,1080,1920);
        sheet=page;
        if(t.status!=LiftTurn.Status.DONE)follow(v->{
            LiftTurn still=still(v,t);
            if(still==null)closeSheets();else page.follow(still,current(v,still));
        });
        cover();
        work.execute(()->{
            List<Matches.Pick> found=Matches.best(w,who,t,movements);
            main.post(()->{if(mine==life && sheet==page)page.found(found);});
        });
    }
    private static boolean current(LiftView v,LiftTurn t){return v.turn!=null && t.movementId.equals(v.turn.movementId) && t.block==v.turn.block;}
    /** The set that a page about this movement is for now: the same one or the next open one in its block, of the same person first. null = nothing is left to change. */
    static LiftTurn still(LiftView v,LiftTurn t) {
        LiftTurn any=null;
        for(LiftTurn o:v.turns)if(o.status!=LiftTurn.Status.DONE && o.block==t.block && t.movementId.equals(o.movementId) && (v.gone==null || !LiftPlan.away(v.gone,o.lifter))) {
            if(o==t)return o;
            if(any==null || o.lifter==t.lifter && any.lifter!=t.lifter)any=o;
        }
        return any;
    }
    /** Somebody has done a set of it already: from there on the app carries the weight that was lifted. */
    private boolean changeable(LiftTurn t) {
        for(LiftTurn o:view.turns)if(o.movementId!=null && o.movementId.equals(t.movementId) && o.onMachine() && !o.parts.isEmpty())return false;
        return true;
    }
    private void lighter(LiftTurn t,boolean on) {
        if(session==null)return;
        List<LiftTurn> all=new ArrayList<>();
        for(LiftTurn o:view.turns)if(o.onMachine() && t.movementId.equals(o.movementId) && o.status==LiftTurn.Status.OPEN)all.add(o);
        session.light(t.movementId,on);
        suggest(life,all,false);
        changed(session.view());
    }

    /** ADD PARTNER, or FINISH ONE PARTNER when two are here. */
    @Override public void partner() {
        if(view==null || view.weightOn || session==null)return;
        Workout w=view.workout;
        if(LiftHud.here(view)>1) {
            ask("Who’s finishing?","",w.names.clone(),i->ask("Finish for "+w.names[i]+"?",(Guest.is(w.uids[i])?"The guest’s sets stay on this trainer. ":"This saves "+w.names[i]+"’s sets to the history. ")+w.names[1-i]+" goes on alone.",
                    new String[]{"Save and continue"},k->act(new LiftIntent(LiftIntent.Kind.LEAVE,LiftState.Who.SCREEN,i,0,0,null))));
            return;
        }
        List<Household.Member> others=a.others(w.uids);
        boolean guest=!Guest.among(w.uids);
        if(guest)others.add(Guest.partner());
        if(others.isEmpty()){ask("Add partner","There is no other person in this household yet. Add a profile on the start page first.",new String[0],i->{});return;}
        String[] names=new String[others.size()];
        for(int i=0;i<names.length;i++)names[i]=others.get(i).name;
        ask("Who’s joining?",guest?Guest.SHARED:"",names,i->{
            act(new LiftIntent(LiftIntent.Kind.JOIN,LiftState.Who.SCREEN,-1,0,0,others.get(i)));
            if(session!=null)learnHeights(session.view().workout);
        });
    }
    private void ask(String title,String text,String[] options,LiftSheet.Choice choice) {
        closeSheets();closeMenu();
        sheet=LiftSheet.ask(a,layer.stage,title,text,options,choice,this::closeSheets);
        cover();
    }
    @Override public void end() {
        if(view==null)return;
        // Let the usual pause rack the weight and collect the last reps before offering to save.
        if(menu!=null && view.weightOn){finishAfterRack=view.token;hold();return;}
        boolean any=session!=null && session.kept();
        for(LiftTurn t:view.turns)any|=t.kind!=LiftTurn.Kind.REST && !t.parts.isEmpty();
        LiftTurn now=view.turn;                        // the clock of a floor set has run: its time counts, too
        any|=now!=null && now.kind==LiftTurn.Kind.FLOOR && now.beganWallMs>0;
        String[] options=any?new String[]{"Finish and save","Discard workout"}:new String[]{"Discard workout"};
        boolean saves=any;
        ask("End workout?",any?Guest.is(view.workout.uids[0]) && view.workout.uids.length<2?Guest.KEPT+".":"The sets you did are kept in your history.":"Nothing was lifted yet.",options,i->{
            if(saves && i==0){discarded=false;act(LiftIntent.screen(LiftIntent.Kind.FINISH));return;}
            ask("Discard workout?","The sets of this workout will not appear in your history.",new String[]{"Discard workout"},k->{
                discarded=true;act(LiftIntent.screen(LiftIntent.Kind.DISCARD));
            });
        });
    }

    /** Save & exit: the workout is stored already. A button on every page leads back to it. */
    @Override public void leave() {
        if(session==null)return;
        hold();                                        // also cancel a Resume waiting for the rack
        main.removeCallbacks(tick);
        clear();
        keep(false);
        badge=Look.box(layer.stage,290,1690,500,88,a.accent(),44);
        Look.middle(badge,"Resume Workout",0,0,500,88,28,Look.semi(a),GymScreen.ink(a.accent()));
        a.tap(badge,"Resume the paused workout",this::resumeAside);
        if(shy!=null)shy.setVisibility(View.INVISIBLE);
        RecordingQueue.flush();                        // news for Home that waited while the workout was in front
    }
    /** This view has the place of Resume Workout and is of no use as long as a workout waits: the dial for a free lift. */
    void giveWay(View v){shy=v;v.setVisibility(badge==null?View.VISIBLE:View.INVISIBLE);}
    void resumeAside() {
        if(session==null || hud!=null)return;
        build();
        changed(session.view());
    }

    private void finished(LiftView v) {
        if(last!=null){undone(v.lift);return;}
        closeSheets();closeMenu();
        main.removeCallbacks(tick);
        keep(false);
        boolean any=false;
        for(int i=0;i<v.workout.uids.length;i++)any|=LiftSheet.sets(v.turns,i)>0;
        if(discarded)Toast.makeText(a,"Workout discarded",Toast.LENGTH_SHORT).show();
        if(!any || discarded){done();return;}
        last=LiftSummary.finished(a,layer.stage,v.workout,this::done);
    }
    private void done() {
        life++;
        boolean guest=workout!=null && Guest.is(workout.uids[0]);
        if(view!=null && view.lift!=null)told=view.lift.note.equals(LoadTurn.NOT_YET);     // that press belonged to the workout, not to Home
        session=null;workout=null;view=null;discarded=false;ghosts=null;cheered=0;
        java.util.Arrays.fill(beatAt,0);
        watches.show(null);
        clear();
        if(front)openLink();
        a.lifted(guest);
    }
}
