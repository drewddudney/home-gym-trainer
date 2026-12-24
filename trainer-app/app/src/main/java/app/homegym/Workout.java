package app.homegym;

import org.json.JSONObject;

/** Who, what and when. Fixed at the start; a joiner makes a new one with one more lifter. */
final class Workout {
    final String sessionId;                    // workoutSessionId, shared by partners
    final String[] uids,profileIds,names,activityIds;
    final JSONObject detail;                   // recipe as loaded, id/title/type/level/assetId/sets...
    final String kind;                         // Plan.kind: custom, daily, program, explore, free
    final long beganWallMs;
    final boolean simulated;                   // true on the emulator; never sent to pi-v1
    Workout(String sessionId,String[] uids,String[] profileIds,String[] names,String[] activityIds,
            JSONObject detail,String kind,long beganWallMs,boolean simulated) {
        this.sessionId=sessionId;this.uids=uids;this.profileIds=profileIds;this.names=names;this.activityIds=activityIds;
        this.detail=detail;this.kind=kind;this.beganWallMs=beganWallMs;this.simulated=simulated;
    }
}
