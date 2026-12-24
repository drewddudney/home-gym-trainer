package app.homegym;

import android.widget.FrameLayout;
import android.widget.Toast;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import app.homegym.Model.Plan;
import app.homegym.Model.Record;

/** Custom workouts made on the trainer: the buttons on the Custom page and on the page of a workout, and what they do. */
final class CustomPage {
    private static final String NO_LIST="Your movements come from your home server, and it has not answered yet. Check that it is on, then try again.",
            OPEN="This workout is open right now. Finish it first, then change it.",
            UNSENT="A finished workout made from it still has to reach your home server. Try again when that is done.",
            BEHIND="This workout was changed here in the meantime. Save once more to put this one in its place.",
            FULL="It could not be stored on this trainer.";
    private CustomPage(){}

    /** Somebody of the house. A guest makes and changes nothing. */
    private static boolean mine(MainActivity a){return a.household() && a.primary!=null && !CustomStore.guest(a.primary.uid);}

    // ---------------------------------------------------------------- the buttons

    /** In the first row of the Custom page: x is the place of the round one. */
    static void buttons(MainActivity a,FrameLayout body,int x) {
        if(!mine(a))return;
        Look.round(a,body,Look.Mark.ADD,x,74,64,"Create workout",()->create(a));
        List<CustomDraft> drafts=CustomStore.drafts(a.primary.uid);
        if(drafts.isEmpty())return;
        Look.button(a,body,drafts.size()==1?"Open Draft":drafts.size()+" Drafts",x-196,74,180,64,Look.FILL,()->{
            if(drafts.size()==1){open(a,drafts.get(0));return;}
            String[] names=new String[Math.min(12,drafts.size())];
            for(int i=0;i<names.length;i++)names[i]=name(drafts.get(i));
            a.ask("Drafts","They are not saved as workouts yet.",names,i->open(a,drafts.get(i)));
        });
    }
    private static String name(CustomDraft d){int n=d.movements();return d.title.trim().isEmpty()?"No name, "+n+(n==1?" movement":" movements"):d.title.trim();}

    /** On the page of a workout: is it one of this person's own, and what can be done with it. */
    static final String[] CHANGES={"Edit","Rename","Duplicate","Delete workout"};
    static boolean own(MainActivity a,Plan plan){return mine(a) && "custom".equals(plan.kind) && !plan.id.isEmpty();}
    static void change(MainActivity a,Plan plan,int i){if(i==0)edit(a,plan);else if(i==1)rename(a,plan);else if(i==2)duplicate(a,plan);else delete(a,plan);}

    // ---------------------------------------------------------------- what they do

    static void create(MainActivity a){open(a,new CustomDraft());}
    /** The draft in the builder. */
    static void open(MainActivity a,CustomDraft d) {
        if(!mine(a))return;
        Household.Member who=a.primary;
        off(a,()->{
            Map<String,JSONObject> all=Recipes.movements(a);
            return ()->{
                if(all.isEmpty())say(a,NO_LIST);
                else if(a.primary==who)CustomBuilder.show(a,who,d,all);
            };
        });
    }
    private static void edit(MainActivity a,Plan plan) {
        CustomDraft begun=CustomStore.find(a.primary.uid,plan.id);
        if(begun!=null){open(a,begun);return;}
        stored(a,plan,true,(detail,all)->{CustomDraft d=CustomDraft.of(detail);return ()->CustomBuilder.show(a,a.primary,d,all);});
    }
    private static void rename(MainActivity a,Plan plan) {
        Household.Member who=a.primary;
        CustomName.show(a,plan.name,name->{
            if(!name.equals(plan.name))stored(a,plan,true,(detail,all)->{CustomStore.rename(who.uid,who.profileId,detail,name,all);return ()->show(a,plan.id);});
        });
    }
    private static void duplicate(MainActivity a,Plan plan) {
        String title=plan.name.length()>CustomDraft.NAME-5?plan.name.substring(0,CustomDraft.NAME-5).trim():plan.name;
        Household.Member who=a.primary;
        stored(a,plan,false,(detail,all)->{
            JSONObject twin=CustomDraft.twin(detail,title+" copy",who.uid);
            CustomStore.add(who.uid,who.profileId,twin.getString("id"),CustomStore.Op.MAKE,twin,"",all);
            return ()->show(a,twin.optString("id"));
        });
    }
    private static void delete(MainActivity a,Plan plan) {
        a.ask("Delete workout","“"+plan.name+"” goes away here and on your phone. Finished workouts stay in your history.",new String[]{"Delete it"},i->{
            Household.Member who=a.primary;
            if(a.lift.plays(plan.id)){say(a,OPEN);return;}
            off(a,()->{
                String no=busy(a,plan.id);
                if(no.isEmpty())try {
                    CustomDraft begun=CustomStore.find(who.uid,plan.id);
                    CustomStore.add(who.uid,who.profileId,plan.id,CustomStore.Op.DELETE,null,"",null);
                    if(begun!=null){begun.anew();CustomStore.keep(who.uid,begun);CustomStore.drop(who.uid,plan.id);}    // what was begun is not deleted with it
                } catch(IOException | JSONException full){no=FULL;}
                String why=no;
                return ()->{
                    if(!why.isEmpty()){say(a,why);return;}
                    a.customs();a.custom();sent(a,"Deleted.");
                };
            });
        });
    }

    private interface Work {Runnable with(JSONObject detail,Map<String,JSONObject> movements) throws Exception;}
    /** The workout as it is stored here, or asked for. change: not while somebody has it open. */
    private static void stored(MainActivity a,Plan plan,boolean change,Work work) {
        Household.Member who=a.primary;
        if(change && a.lift.plays(plan.id)){say(a,OPEN);return;}
        off(a,()->{
            String no=change?busy(a,plan.id):"";
            Map<String,JSONObject> all=Recipes.movements(a);
            JSONObject detail=Recipes.get(a,plan.id);
            if(detail==null && no.isEmpty())try(PiClient client=new PiClient(who.profileId,who.name)){detail=(JSONObject)client.get("/v6/api/workouts/"+PiClient.identifier(plan.id));}
            catch(Exception away){no="Your home server does not answer, and this workout was never opened on this trainer. Try again when the server is on.";}
            if(no.isEmpty() && all.isEmpty())no=NO_LIST;
            if(no.isEmpty())try{return work.with(detail,all);}
            catch(IOException full){no=FULL;}
            catch(Exception odd){android.util.Log.w("GymLink","custom workout",odd);no="This workout could not be opened.";}
            String why=no;
            return ()->say(a,why);
        });
    }
    /** A workout by hand is compared with its plan when it is sent, so that plan has to wait. One with weight keeps its own copy. */
    private static String busy(MainActivity a,String id) {
        for(Record r:Store.activeHouseholds(a.getApplicationContext()))if(id.equals(r.plan.id))return OPEN;
        for(Record r:Store.pending(a.getApplicationContext()))if(id.equals(r.plan.id))return UNSENT;
        return "";
    }

    interface Failed {void because(String sentence);}
    /** Stored on this trainer at once and then on its way to the home server. Shows the page of the workout. */
    static void save(MainActivity a,Household.Member who,CustomDraft d,Map<String,JSONObject> all,Failed failed) {
        boolean fresh=d.base.isEmpty();
        if(!fresh && a.lift.plays(d.id)){failed.because(OPEN);return;}
        off(a,()->{
            String no=d.problem(who.uid,all);
            if(no.isEmpty() && !fresh)no=busy(a,d.id);
            if(no.isEmpty())try {
                JSONObject body=d.body(who.uid,all);
                if(!CustomDraft.print(body).equals(d.base))
                    CustomStore.add(who.uid,who.profileId,d.id,fresh?CustomStore.Op.MAKE:CustomStore.Op.CHANGE,body,d.base,all);
                CustomStore.drop(who.uid,d.id);
            } catch(CustomStore.Behind newer){d.base=newer.base;CustomStore.keep(who.uid,d);no=BEHIND;}
            catch(IOException | JSONException full){no=FULL+" Your draft is kept.";}
            String why=no;
            return ()->{
                if(!why.isEmpty()){failed.because(why);return;}
                show(a,d.id);
            };
        });
    }
    /** It is stored: its page. */
    private static void show(MainActivity a,String id) {
        a.customs();
        for(int i=0;i<a.PLANS.length;i++)if(a.PLANS[i].id.equals(id)){a.selectPlan(i);a.details();break;}
        sent(a,"Saved.");
    }
    private static void sent(MainActivity a,String done) {
        RecordingQueue.saved(a.getApplication());
        Toast.makeText(a,a.people.offline?done+" Your home server gets it as soon as it answers.":done,Toast.LENGTH_LONG).show();
    }

    private interface Job {Runnable run();}
    /** Files are read and written off the screen thread; meanwhile nothing can be tapped. */
    private static void off(MainActivity a,Job job) {
        FrameLayout wait=a.tile(a.stage,0,0,1080,1920,0,0);
        LiftSheet.shield(wait);
        Runnable prior=a.back;
        a.back=()->{};
        Recipes.later(()->{
            Runnable done;
            try {done=job.run();}
            catch(RuntimeException odd) {                  // a store that cannot be read, for example
                android.util.Log.w("GymLink","custom workout",odd);
                done=()->say(a,"That did not work, and nothing was changed. Try it again.");
            }
            Runnable then=done;
            a.runOnUiThread(()->{
                boolean here=wait.getParent()==a.stage;    // otherwise somebody went to another page
                a.stage.removeView(wait);
                if(!here || a.isFinishing() || a.isDestroyed()){RecordingQueue.saved(a.getApplication());return;}
                a.back=prior;
                then.run();
            });
        });
    }
    static void say(MainActivity a,String sentence){a.ask("Custom workout",sentence,new String[0],i->{});}
}
