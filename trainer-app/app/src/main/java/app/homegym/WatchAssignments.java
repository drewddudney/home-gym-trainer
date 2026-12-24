package app.homegym;

import org.json.JSONObject;
import java.io.IOException;
import java.util.List;

/** A verified household snapshot. A Watch slot identifies a profile AND its native user.
 * A display name is only a label. An absent slot never resolves to slot zero. */
final class WatchAssignments {
    static final int SIZE = 2;
    static final int NONE = -1;
    static final WatchAssignments EMPTY = new WatchAssignments();
    private final String[] profiles = new String[SIZE], users = new String[SIZE], names = new String[SIZE];

    private WatchAssignments() {}

    static int read(JSONObject directory, JSONObject person, String uid) throws IOException {
        if (!Integer.valueOf(1).equals(directory.opt("watchAssignments"))) return NONE;
        if (!person.has("tonalSlot")) return NONE;
        Object value = person.opt("tonalSlot");
        if (!uid.equals(person.opt("nativeUserId")) || !(value instanceof Integer)
                || (Integer)value < 0 || (Integer)value >= SIZE)
            throw new IOException("Invalid Watch assignment");
        return (Integer)value;
    }

    static WatchAssignments of(List<Household.Member> members) {
        WatchAssignments result = new WatchAssignments();
        for (Household.Member person : members) {
            int slot = person.watchSlot;
            if (slot == NONE) continue;
            if (slot < 0 || slot >= SIZE || result.profiles[slot] != null || Guest.is(person.uid) ||
                    Guest.is(person.profileId) || !Model.Roster.identifier(person.profileId) ||
                    !Model.Roster.identifier(person.uid)) return EMPTY;
            for (int i=0; i<SIZE; i++)
                if (person.profileId.equals(result.profiles[i]) || person.uid.equals(result.users[i])) return EMPTY;
            result.profiles[slot] = person.profileId;
            result.users[slot] = person.uid;
            result.names[slot] = person.name;
        }
        return result;
    }

    int slot(Workout workout, int lifter) {
        if (lifter < 0 || lifter >= workout.uids.length || lifter >= workout.profileIds.length) return NONE;
        for (int i=0; i<SIZE; i++) {
            if (profiles[i] != null && profiles[i].equals(workout.profileIds[lifter]) &&
                    users[i].equals(workout.uids[lifter])) return i;
        }
        return NONE;
    }

    String name(int slot) { return names[slot]; }
}
