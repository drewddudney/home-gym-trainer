package app.homegym;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/** What is known about a new version of this app, and how the page says it. Immutable, and knows no Android. */
final class UpdateNews {
    enum Step {ASKING,OFF,NONE,LOOKING,READY,FAILED,SERVER_OLD,SERVER_BEFORE,NO_SERVER,        // what the home server says
        FETCHING,CHECKING,WAITING,INSTALLING,NO_HELPER,NOT_INSTALLED,INSTALLED}                // after a tap on Install
    static final int MOST_BYTES=60*1024*1024;
    /** A version that the home server has for us. */
    static final class Offer {
        final String version,sha256,server;final int code,size,motorRevision;final List<String> notes;
        Offer(String version,int code,int size,String sha256,int motorRevision,String server,List<String> notes) {
            this.version=version;this.code=code;this.size=size;this.sha256=sha256;this.motorRevision=motorRevision;this.server=server;this.notes=notes;
        }
    }
    final Step step;
    final Offer offer;                                     // null = none
    final String why;                                      // a sentence, or ""
    final long checkedAt;                                  // when the server last got an answer. 0 = never
    final int percent;
    private UpdateNews(Step step,Offer offer,String why,long checkedAt,int percent) {
        this.step=step;this.offer=offer;this.why=why;this.checkedAt=checkedAt;this.percent=percent;
    }
    static UpdateNews of(Step step){return new UpdateNews(step,null,"",0,0);}
    UpdateNews to(Step next,String why){return new UpdateNews(next,offer,why,checkedAt,0);}
    UpdateNews at(int percent){return new UpdateNews(step,offer,why,checkedAt,percent);}

    /** The answer of the home server. code: the version that runs here. */
    static UpdateNews read(JSONObject o,int code) throws JSONException {
        String state=o.getString("state"),why=o.isNull("why")?"":o.optString("why");
        if(state.equals("off"))return of(Step.OFF);
        long at=o.isNull("checkedAt")?0:time(o.getString("checkedAt"));
        if(o.optBoolean("checking"))return new UpdateNews(Step.LOOKING,null,"",at,0);
        switch(state) {
            case "none": return new UpdateNews(Step.NONE,null,"",at,0);
            case "failed": return new UpdateNews(Step.FAILED,null,why,at,0);
            case "ready": case "server-too-old": {
                List<String> notes=new ArrayList<>();
                JSONArray rows=o.getJSONArray("notes");
                for(int i=0;i<rows.length() && i<20;i++)notes.add(rows.getString(i));
                Offer f=new Offer(o.getString("version"),o.getInt("code"),o.getInt("size"),o.getString("sha256"),o.getInt("motorRevision"),o.getString("server"),notes);
                if(!f.version.matches("[0-9.]{1,30}") || !f.server.matches("[0-9.]{1,30}") || f.size<=0 || f.size>MOST_BYTES || !f.sha256.matches("[0-9a-f]{64}"))
                    throw new JSONException("offer");
                if(f.code<=code)return new UpdateNews(Step.NONE,null,"",at,0);
                return new UpdateNews(state.equals("ready")?Step.READY:Step.SERVER_OLD,f,why,at,0);
            }
            default: throw new JSONException("state");
        }
    }
    private static long time(String iso) throws JSONException {
        SimpleDateFormat f=new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        try{return f.parse(iso).getTime();}catch(java.text.ParseException e){throw new JSONException("time");}
    }

    // ---------------------------------------------------------------- the words

    /** The weight limit will be 5 lb again. Said before anything is installed. */
    boolean limitFalls(){return offer!=null && offer.motorRevision!=MotorCode.REVISION;}
    static final String LIMIT="Changes how weight is controlled. Your weight limit goes back to 5 lb until you raise it.";
    private String version(){return offer==null?"The new version":offer.version;}
    String title() {
        switch(step) {
            case ASKING: return "One moment…";
            case OFF: return "Updates are off";
            case NONE: return checkedAt==0?"Not looked yet":"Nothing new";
            case LOOKING: return "Looking…";
            case READY: return version()+" is ready";
            case FAILED: return "That did not work";
            case SERVER_OLD: case SERVER_BEFORE: return "Update your home server first";
            case NO_SERVER: return "Your home server does not answer";
            case FETCHING: return "Getting "+version()+"…";
            case CHECKING: return "Checking the file…";
            case WAITING: return "Waiting for the helper…";
            case INSTALLING: return "Installing "+version()+"…";
            case NO_HELPER: return "The helper did not do it";
            case NOT_INSTALLED: return "Not installed";
            default: return "Installed";
        }
    }
    /** own: the version that runs here. */
    String text(String own) {
        switch(step) {
            case ASKING: return "Asking your home server.";
            case OFF: return "Nobody looks for new versions, and nothing here contacts the internet. To have your home server look on GitHub once a day, type this on the computer with the server:";
            case NONE: return checkedAt==0?"Your home server looks on GitHub once a day.":"You have the newest version.";
            case LOOKING: return "Your home server asks GitHub. If there is a new version, it downloads it. That can take a few minutes.";
            case READY: return "Nobody may be lifting. It takes about a minute: Home Gym closes and opens again by itself. Your workouts and settings stay.";
            case FAILED: return why;
            case SERVER_OLD: return "Version "+version()+" needs server "+offer.server+" or newer. How to update it is in docs/HOUSEHOLD.md under “Updating”.";
            case SERVER_BEFORE: return "It does not know about updates yet. How to update it is in docs/HOUSEHOLD.md under “Updating”.";
            case NO_SERVER: return "New versions come from there. Workouts go on without it.";
            case FETCHING: return "From your home server. "+percent+"%";
            case CHECKING: return "Is it whole, newer, and signed by the same people as this one?";
            case WAITING: return "The weight goes off, and the trainer’s helper looks for itself whether it is. Then it begins.";
            case INSTALLING: return "Home Gym closes in a moment and opens again by itself. Leave the trainer plugged in.";
            case NO_HELPER: return "Nothing was changed. The helper on this trainer does not answer, or could not prove that the weight is off. You can also install it from the computer:";
            case NOT_INSTALLED: return why;
            default: return "This is "+own+" now"+(why.isEmpty()?".":". Before it was "+why+".");
        }
    }
    /** To type on the computer. "" = nothing. */
    String command() {
        return step==Step.OFF?"python3 server/manage_gym.py --data YOUR_FOLDER updates on":step==Step.NO_HELPER?"python3 trainer-app/tools/commission.py update --owner-approved":"";
    }
    /** The one button, "" = none. */
    String button() {
        switch(step) {
            case READY: return "Install";
            case NONE: return "Look now";
            case FAILED: case NO_SERVER: case SERVER_OLD: case SERVER_BEFORE: case NO_HELPER: case NOT_INSTALLED: return "Try again";
            case FETCHING: case CHECKING: case WAITING: return "Cancel";
            default: return "";
        }
    }
    /** For the row in the controls. */
    String line(String own) {
        switch(step) {
            case READY: return version()+" is ready";
            case INSTALLED: return own+" is installed";
            case NOT_INSTALLED: return "The last one was not installed";
            default: return "Version "+own;
        }
    }
    /** Something is under way that a second tap must not start again. */
    boolean busy(){return step==Step.FETCHING || step==Step.CHECKING || step==Step.WAITING || step==Step.INSTALLING;}

    /** When, in the time zone of the trainer. */
    String looked(long now) {
        if(checkedAt==0)return "Never";
        SimpleDateFormat day=new SimpleDateFormat("yyyyMMdd",Locale.US);
        boolean today=day.format(new Date(checkedAt)).equals(day.format(new Date(now)));
        return (today?"Today, ":"")+new SimpleDateFormat(today?"h:mm a":"MMM d, h:mm a",Locale.US).format(new Date(checkedAt));
    }
}
