package app.homegym;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import app.homegym.Model.Entry;
import app.homegym.Model.Move;
import app.homegym.Model.Record;

/** Display-only manual results in the same owner/ID space as PiHistory. */
final class HistoryProjection {
    // A workout of one person can arrive as a single verified summary before any set details.
    // A local partner, in contrast, needs at least one actual entry to receive credit.
    static boolean participated(Record r,int owner) {
        if(owner<0 || owner>=r.owners.length)return false;
        if(r.owners.length==1)return true;
        for(Entry entry:r.entries)if(entry.owner==owner)return true;
        return false;
    }

    static int resultOwner(Record r,int preferred) {
        if(participated(r,preferred))return preferred;
        for(int i=0;i<r.owners.length;i++)if(participated(r,i))return i;
        return 0;
    }

    static String participants(Record r) {
        StringBuilder labels=new StringBuilder();
        for(int i=0;i<r.owners.length;i++)if(participated(r,i)) {
            if(labels.length()!=0)labels.append(" + ");
            labels.append(r.owners[i]);
        }
        return labels.toString();
    }

    static int duration(Record r, Entry e) {
        if(e.measuredSeconds>=0)return e.measuredSeconds;
        if(r.totalVolume>=0)return -1;
        return r.plan.moves[e.move].target==0?e.reps:-1;
    }

    static long elapsed(Record r) {
        return r.roster!=null ? RecordingSync.duration(r) : Math.max(0,r.finishedMs-r.startedMs)/1000;
    }

    static int owner(Household.Member member,Record saved) {
        if(saved.roster==null || !saved.identitiesIntact())return -1;
        int index=saved.ownerIndex(member.uid);
        return index>=0 && member.profileId.equals(saved.profileIds[index])?index:-1;
    }

    static Record forMember(Household.Member member,Record saved) {
        if(!saved.recording || !saved.complete())return null;
        int owner=owner(member,saved);
        if(owner<0)return null;
        List<Entry> entries=new ArrayList<>();
        Map<String,Integer> occurrences=new HashMap<>();
        for(Entry set:saved.entries)if(set.owner==owner) {
            Move m=saved.plan.moves[set.move];
            boolean timed=m.target==0;
            // Templates can contain A,B,A,B as separate single-set rows. Ghost
            // lookup uses the occurrence within the movement, not the template index.
            String key=m.movementId+"\n"+m.name+"\n"+timed;
            Integer prior=occurrences.get(key);
            int round=prior==null?0:prior;
            occurrences.put(key,round+1);
            entries.add(Entry.history(set.move,round,timed?0:set.weight,timed?0:set.reps,set.volume,
                    timed?set.reps:-1,timed?m.timedGoal():-1));
        }
        if(entries.isEmpty())return null;
        // No roster, set UUIDs, or recording flag. The display cannot become an outbox entry.
        return new Record("pi:"+member.uid+":"+saved.activityIds[owner],saved.plan,
                new String[]{member.name},new int[][]{saved.weights[owner]},saved.startedMs,
                saved.finishedMs,entries,0,false,saved.volume(owner));
    }
}
