package app.homegym;

import android.content.Context;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.IOException;

/** Installing a new version. An app may not do that, so it goes the way of Restart: weight off, proven, then a request file for the
 *  trainer's root helper (tools/device/helper.sh), with the seconds since the trainer started. The helper copies both versions, looks
 *  at the weight for itself and takes the file; from then on Android installs. Until then it's taken back when weight comes on, when a
 *  workout is opened, or on Cancel. */
final class UpdateRequest {
    static final String FILE="install-request",SAID="update-failed",WORKING="working";
    static final String WEIGHT="Nothing was changed: the weight is not proven off.",
            WORKOUT="Nothing was changed: a workout is open. Finish it first.",
            HELPER="no helper";                            // not a sentence: the page has its own for it
    static final int TAKEN_MS=45000;                       // the helper takes none that is older than 60 s
    interface Workout {boolean open();}

    private final File file;
    private final Workout workout;
    private final SleepRequest request;
    private boolean asked,refused;
    /** After step() said false: "" = the helper has taken it, else why not. */
    String why="";
    String log="";

    UpdateRequest(File file,LiftControl motor,Workout workout,long now) {
        this.file=file;this.workout=workout;
        request=new SleepRequest(file,motor,new SleepRequest.Answer() {
            @Override public void allowed(){asked=true;}
            @Override public void refused(String why){refused=true;}
        });
        request.text=String.valueOf(now/1000);
        request.takenMs=TAKEN_MS-3000;                     // up to 3 s go into the proof
    }
    /** One look, every 20 ms. false = finished. */
    boolean step(long now) {
        if(workout.open() && back()){why=WORKOUT;log="WORKOUT";return false;}
        if(request.step(now))return true;
        log=request.log;
        why=refused?WEIGHT:log.startsWith("TAKEN ")?"":HELPER;
        return false;
    }
    /** false: too late, the helper has it already. */
    boolean back(){return !asked || file.delete();}

    /** What a process that died has left. Call at start. */
    static void clear(Context c){new File(c.getFilesDir(),FILE).delete();}
    /** There while a workout with weight is open, also a paused one. */
    static boolean workout(Context c){return new File(c.getFilesDir(),LiftStore.MARKER).exists();}
    /** The helper's word about the last installation, null = none. It takes it away when the new version has answered. */
    static String said(Context c) {
        try(BufferedReader in=new BufferedReader(new FileReader(new File(c.getFilesDir(),SAID)))) {
            String s=in.readLine();
            return s==null?"":s.trim();
        } catch(IOException none){return null;}
    }
    static void forget(Context c){new File(c.getFilesDir(),SAID).delete();}
    static String sentence(String word) {
        String here=" This version is still the one from before.";
        switch(word) {
            case "space": return "There is not enough room on the trainer."+here;
            case "key": return "Android refused it: it is signed by other people than the version you have."+here;
            case "damaged": return "Android could not read the file."+here;
            case "older": return "Android refused it: it is older than the version you have."+here;
            case "stage": return "Nothing was changed. This trainer is not at its last stage yet. Finish docs/TRAINER.md on the computer first.";
            case "computer": return "Nothing was changed. The computer is installing a version, or was cut off while it did. Run commission.py update there once more.";
            case "restarted": return "The trainer was restarted in the middle."+here;
            case "silent": return "The new version did not start properly, so the trainer has put the one from before back. Your workouts are still here.";
            case "stuck": return "The new version did not start properly, and the one from before could not be put back. Restart the trainer: it tries once more.";
            case WORKING: return "The last installation has not ended. Restart the trainer: it finishes it, or goes back.";
            default: return "Android refused it."+here;
        }
    }
}
