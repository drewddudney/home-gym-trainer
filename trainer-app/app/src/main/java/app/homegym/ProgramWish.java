package app.homegym;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** Somebody starts, restarts or leaves a program. Written down at the tap and carried out until the home server really is there, however
 *  often the connection or this app ends in between.
 *  The server takes a start beside a running program and would come back to the old one when the new one is left. So a change is always:
 *  start the new one, then end the others, so that there is no moment without a program. (Only the same program from before has to end
 *  first, or the server would go on with it.) Each step may be repeated: a start that is there already changes nothing, and an ended
 *  one stays ended. */
final class ProgramWish {
    enum Kind {START,AGAIN,LEAVE}
    /** The home server says no, for good. */
    static final class Refused extends Exception {
        final int status;
        Refused(int status){super("Program "+status);this.status=status;}
    }
    /** Every call goes to the home server itself or fails. */
    interface Server {
        JSONArray list() throws Exception;
        JSONObject current() throws Exception;             // null = no program
        void start(String program) throws Exception;
        void end(String enrollment) throws Exception;
    }
    interface Keep {void now() throws IOException;}

    final String uid,profile,program,name;
    Kind kind;
    private final List<String> before=new ArrayList<>(),after=new ArrayList<>();       // enrollments to end, before and after the start
    private boolean start;
    private volatile boolean begun,cancelled;
    private boolean planned;
    int waits;                                             // how often a finished workout was let through first

    ProgramWish(String uid,String profile,Kind kind,String program,String name) {
        this.uid=uid;this.profile=profile;this.kind=kind;this.program=program;this.name=name;
    }

    /** From here on the server may know. */
    boolean sent(){return begun;}
    /** False = too late, it is on its way. */
    synchronized boolean cancel() {
        if(begun)return false;
        return cancelled=true;
    }
    boolean cancelled(){return cancelled;}

    void carry(Server server,Keep keep) throws Exception {
        if(!planned) {
            JSONArray all=server.list();
            JSONObject now=server.current();
            synchronized(this) {
                if(cancelled)return;
                plan(all,now==null?"":now.optString("programId"));
                planned=begun=true;
            }
            keep.now();
        }
        for(String id:before)server.end(id);
        if(start)server.start(program);
        for(String id:after)server.end(id);
        if(there(server))return;
        // Somebody changed the program in another place meanwhile. Look again and go on from there.
        synchronized(this){planned=false;if(kind==Kind.AGAIN)kind=Kind.START;}
        keep.now();
        throw new IOException("The program is not there yet");
    }
    private void plan(JSONArray all,String now) {
        before.clear();after.clear();
        List<String> same=running(all,true),others=running(all,false);
        if(kind==Kind.LEAVE) {
            start=false;
            after.addAll(same);
            if(now.equals(program))after.addAll(others);   // an older one that never ended would take its place
            return;
        }
        // It runs already, perhaps started in another place: a start changes nothing about it.
        start=kind==Kind.AGAIN || !now.equals(program);
        if(start)before.addAll(same);
        after.addAll(others);
    }
    private List<String> running(JSONArray all,boolean same) {
        List<String> out=new ArrayList<>();
        for(int i=0;i<all.length();i++) {
            JSONObject o=all.optJSONObject(i);
            if(o!=null && "STARTED".equals(o.optString("status")) && program.equals(o.optString("programId"))==same)out.add(o.optString("id"));
        }
        return out;
    }
    private boolean there(Server server) throws Exception {
        JSONArray all=server.list();
        for(int i=0;i<all.length();i++) {
            JSONObject o=all.optJSONObject(i);
            if(o!=null && "STARTED".equals(o.optString("status")) && (before.contains(o.optString("id")) || after.contains(o.optString("id"))))return false;
        }
        if(kind==Kind.LEAVE)return true;
        JSONObject now=server.current();
        return now!=null && program.equals(now.optString("programId"));
    }

    String says(boolean stuck) {
        if(kind==Kind.LEAVE)return stuck?"You leave "+name+" as soon as your home server answers.":"Leaving "+name+"…";
        return stuck?name+" starts as soon as your home server answers.":"Starting "+name+"…";
    }

    // ---------------------------------------------------------------- on paper

    JSONObject json() throws JSONException {
        return new JSONObject().put("uid",uid).put("profile",profile).put("program",program).put("name",name).put("kind",kind.name())
                .put("start",start).put("planned",planned).put("begun",begun).put("before",new JSONArray(before)).put("after",new JSONArray(after));
    }
    static ProgramWish of(JSONObject o) throws JSONException {
        Kind kind;
        try {kind=Kind.valueOf(o.getString("kind"));}
        catch(IllegalArgumentException odd){throw new JSONException("kind");}
        ProgramWish w=new ProgramWish(o.getString("uid"),o.getString("profile"),kind,o.getString("program"),o.optString("name"));
        w.start=o.optBoolean("start");
        w.planned=o.optBoolean("planned");
        w.begun=o.optBoolean("begun");
        JSONArray a=o.getJSONArray("before"),b=o.getJSONArray("after");
        for(int i=0;i<a.length();i++)w.before.add(a.getString(i));
        for(int i=0;i<b.length();i++)w.after.add(b.getString(i));
        return w;
    }
}
