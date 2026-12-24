package app.homegym;

import java.io.IOException;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** One change of an account, and the look whether the home server really has it. The server of the trainer steps in when the
 *  home server is away; a change taken there would be gone the next day, so it is only called saved after reading it back. */
final class AccountSave {
    private AccountSave(){}
    static final String AWAY="Not saved. The home server does not answer. Everything stays as it was.",
            UNSURE="The home server went away while saving. Look again later whether the change is there.",
            REFUSED="Not saved. The home server did not accept this.",
            HALF="Your first goal is saved. The other goals are not: the home server did not accept them.";
    /** Something went wrong; the message is for the page. now: what the server has when a part of it is saved, else null. */
    static final class Failed extends Exception {
        final AccountData now;
        Failed(String words,AccountData now){super(words);this.now=now;}
    }
    interface Part {void send() throws IOException,JSONException;}
    static boolean refused(PiClient.HttpError no){return no.status>=400 && no.status<500;}
    /** null = not part of this save. The goals go last: when the account is refused, no new goals stay behind.
     *  Returns HALF when the server took the account (the first goal) and then refused the goals, "" when it took all. */
    static String send(Part account,Part color,Part goals) throws IOException,JSONException {
        if(account!=null)account.send();
        if(color!=null)color.send();
        if(goals!=null)try {goals.send();}
        catch(PiClient.HttpError no) {
            if(account==null || !refused(no))throw no;
            return HALF;
        }
        return "";
    }

    /** changes, goals, color: null = stays. called: the first name the server knows this person by. Off the main thread. */
    static AccountData save(String profileId,String uid,String called,JSONObject changes,JSONArray goals,String color) throws Failed {
        PiClient client=null;
        boolean sent=false;
        try {
            try(HouseholdRoute.Snapshot home=new HouseholdRoute.Snapshot(true)) {
                client=new PiClient(profileId,called);
                if(!uid.equals(client.uid))throw new IOException("Account changed");
                home.requireIntact();
            }
            sent=true;
            PiClient to=client;
            String half=send(changes==null?null:()->to.account(changes),color==null?null:()->to.color(color),goals==null?null:()->to.goals(goals));
            try(HouseholdRoute.Snapshot home=new HouseholdRoute.Snapshot(true)) {
                AccountData now=AccountData.read(client);
                JSONObject colors=color==null?null:PiClient.colors();
                home.requireIntact();
                if(changes!=null && !AccountForm.holds(now.row,changes)
                        || goals!=null && half.isEmpty() && !AccountForm.Goals.key(goals).equals(AccountForm.Goals.key(now.row.optJSONArray("goals")))
                        || color!=null && !color.equalsIgnoreCase(colors.getJSONObject("colors").optString(uid)))throw new IOException("Not confirmed");
                if(!half.isEmpty())throw new Failed(half,now);
                return now;
            }
        } catch(Failed half) {
            throw half;
        } catch(PiClient.HttpError no) {
            android.util.Log.w("GymLink","account "+no.status);
            throw new Failed(sent && refused(no)?REFUSED:sent?UNSURE:AWAY,null);
        } catch(Exception away) {
            android.util.Log.w("GymLink","account "+away.getClass().getSimpleName());
            throw new Failed(sent?UNSURE:AWAY,null);
        } finally {if(client!=null)client.close();}
    }
}
