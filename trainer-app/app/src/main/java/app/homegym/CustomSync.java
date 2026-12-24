package app.homegym;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;

/** Takes the custom workouts made here to the home server, before the lifts made from them. Only a new one can be asked for under the server's label;
 *  after a change or a deletion the workout is read again under it. So the trainer's own stand-in for the server never counts, and a lost
 *  answer never makes a second workout: its id is fixed when it is saved. */
final class CustomSync {
    static final class Round {boolean left,done;String trouble="";}
    private static final String GONE="It was deleted on another device. Save it to make it anew.",OTHER="It was changed on another device in the meantime. Save it to put this one in its place.",
            NO="Your home server did not take it. Change something and save it again.",UNKNOWN="Your home server does not know one of its movements.",PERSON="This profile is not on your home server any more.";
    private CustomSync(){}

    /** The home server, or a test in its place. */
    interface Home {
        boolean there() throws IOException;
        /** true = it will never take this one. */
        boolean refuses(CustomStore.Entry e,CustomStore.Op op) throws Exception;
    }
    /** The worker of RecordingQueue. */
    static Round send(Context c) {
        CustomStore.open(c);
        Recipes.open(c);
        Round round=send(new Home() {
            @Override public boolean there() throws IOException {return HouseholdRoute.authoritative();}
            @Override public boolean refuses(CustomStore.Entry e,CustomStore.Op op) throws Exception {return refused(e,op);}
        });
        if(!round.trouble.isEmpty())Log.w("GymLink","Custom workouts wait:"+round.trouble);
        return round;
    }
    /** Only a missing home server ends the round. Trouble with one workout keeps nobody else's waiting. */
    static Round send(Home home) {
        Round round=new Round();
        try {
            for(CustomStore.Entry e:CustomStore.waiting()) {
                if(CustomStore.guest(e.uid)){CustomStore.forget(e.id);continue;}
                if(!home.there())throw new HouseholdRoute.Unavailable();
                try {
                    for(CustomStore.Op op;(op=CustomStore.next(e.id))!=null;) {
                        boolean over=home.refuses(e,op);
                        round.done=true;
                        if(over)break;
                    }
                } catch(Exception later) {
                    round.left=true;
                    round.trouble+=" "+(later instanceof PiClient.HttpError?later.getMessage():later.getClass().getSimpleName());
                }
            }
        } catch(Exception away) {
            round.left=true;
            round.trouble+=" "+away.getClass().getSimpleName();
        }
        return round;
    }
    /** Sends one request. true = this workout is done with for now, because the server will never take it. */
    private static boolean refused(CustomStore.Entry e,CustomStore.Op op) throws Exception {
        String path="/v6/api/workouts/"+PiClient.identifier(e.id);
        boolean make=CustomStore.Op.MAKE.equals(op.kind),delete=CustomStore.Op.DELETE.equals(op.kind);
        JSONObject now=null;                               // what the server has
        PiClient p=null;
        try {
            try(HouseholdRoute.Snapshot route=new HouseholdRoute.Snapshot(true)) {
                p=PiClient.owner(e.profile,e.uid);
                if(make)p.makeCustom(op.body);
                else if(!delete)now=(JSONObject)p.get(path);
                route.requireIntact();
            }
            if(delete) {
                boolean never=false;
                try {p.deleteCustom(e.id);}
                catch(PiClient.HttpError none){if(none.status!=404 && !(never=none.status==403))throw none;}      // not there or not ours: the list, read under the label, says so
                try(HouseholdRoute.Snapshot route=new HouseholdRoute.Snapshot(true)) {
                    boolean there=listed(p.get("/v6/api/explore/custom-workouts"),e.id);
                    route.requireIntact();
                    if(there && !never)throw new IOException("Not deleted");
                }
            } else if(!make && !CustomDraft.print(op.body).equals(CustomDraft.print(now))) {
                if(!op.base.equals(CustomDraft.print(now)))return no(e,OTHER,now);
                p.changeCustom(e.id,op.body);
                try(HouseholdRoute.Snapshot route=new HouseholdRoute.Snapshot(true)) {
                    boolean same=CustomDraft.print(op.body).equals(CustomDraft.print((JSONObject)p.get(path)));
                    route.requireIntact();
                    if(!same)throw new IOException("Not changed");
                }
            }
            CustomStore.sent(e.id);
            return false;
        } catch(RecordingSync.Conflict gone){return no(e,PERSON,now);}
        catch(PiClient.HttpError no) {
            if(p==null || delete)throw no;                 // signing in may work later
            if(!HouseholdRoute.authoritative())throw no;   // the trainer's stand-in may have said it
            if(!make && (no.status==404 || no.status==501 && now==null))return no(e,GONE,null);        // 501: it never knew this workout
            if(no.status==501)return no(e,UNKNOWN,now);
            if(no.status==400 || no.status==403 || no.status==409)return no(e,NO,now);
            throw no;
        } finally {if(p!=null)p.close();}
    }
    private static boolean no(CustomStore.Entry e,String why,JSONObject now) throws IOException {CustomStore.refused(e.id,why,now);return true;}
    static boolean listed(Object groups,String id) {
        JSONArray all=groups instanceof JSONArray?(JSONArray)groups:new JSONArray();
        for(int i=0;i<all.length();i++) {
            JSONArray tiles=all.optJSONObject(i)==null?null:all.optJSONObject(i).optJSONArray("tiles");
            for(int k=0;tiles!=null && k<tiles.length();k++)if(tiles.optJSONObject(k)!=null && id.equals(tiles.optJSONObject(k).optString("workoutId")))return true;
        }
        return false;
    }
}
