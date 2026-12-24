package app.homegym;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

final class Model {
    static final class Move {
        final String name;
        final int sets, target, suggested, seconds, restSeconds, weightPercentage;
        final String movementId, assetId;
        // Timers and off-machine reps have no load to suggest, edit or upload.
        final boolean unweighted, perSide;
        final int repeatBlock;
        Move(String name, int sets, int target, int suggested) {
            this(name,sets,target,suggested,"","",0,45);
        }
        Move(String name,int sets,int target,int suggested,String movementId,String assetId) {
            this(name,sets,target,suggested,movementId,assetId,0,45);
        }
        Move(String name,int sets,int target,int suggested,String movementId,String assetId,int seconds,int restSeconds) {
            this(name,sets,target,suggested,movementId,assetId,seconds,restSeconds,100);
        }
        Move(String name,int sets,int target,int suggested,String movementId,String assetId,int seconds,int restSeconds,int weightPercentage) {
            this(name,sets,target,suggested,movementId,assetId,seconds,restSeconds,weightPercentage,target==0);
        }
        Move(String name,int sets,int target,int suggested,String movementId,String assetId,
                int seconds,int restSeconds,int weightPercentage,boolean unweighted) {
            this(name,sets,target,suggested,movementId,assetId,seconds,restSeconds,weightPercentage,unweighted,false);
        }
        Move(String name,int sets,int target,int suggested,String movementId,String assetId,
                int seconds,int restSeconds,int weightPercentage,boolean unweighted,boolean perSide) {
            this(name,sets,target,suggested,movementId,assetId,seconds,restSeconds,weightPercentage,unweighted,perSide,0);
        }
        Move(String name,int sets,int target,int suggested,String movementId,String assetId,
                int seconds,int restSeconds,int weightPercentage,boolean unweighted,boolean perSide,int repeatBlock) {
            this.repeatBlock=repeatBlock;
            this.perSide=perSide;
            if(perSide && (target>500 || seconds>3600))throw new IllegalArgumentException("Unsupported per-side target");
            this.unweighted=unweighted || target==0;
            this.weightPercentage=weightPercentage;
            this.movementId=movementId==null?"":movementId;
            this.assetId=assetId==null?"":assetId;
            this.seconds=seconds;
            this.restSeconds=restSeconds;
            this.name = name;
            this.sets = sets;
            this.target = target;
            this.suggested = suggested;
        }
        // A two-sided source row is one set. Progress counts only completed reps/seconds,
        // while the original prescription stays per side for suggestions and source checks.
        int repGoal(){return perSide?2*target:target;}
        int timedGoal(){return perSide?2*seconds:seconds;}
        int timerStop(int elapsed){return perSide && elapsed<seconds ? seconds : timedGoal();}
        boolean betweenSides(int done){return perSide && done==(target==0?seconds:target);}
        boolean sharesStart(Move other){
            return repeatBlock>0 && repeatBlock==other.repeatBlock && !unweighted && !other.unweighted
                    && movementId.equals(other.movementId) && name.equals(other.name) && target==other.target
                    && weightPercentage==other.weightPercentage && perSide==other.perSide;
        }
        String prescription(){
            return (target==0?seconds+" sec":target+" reps"+(seconds>0?" in "+seconds+" sec":""))+(perSide?" per side":"");
        }
    }

    static final class Plan {
        final String name;
        final Move[] moves;
        final String id, assetId, targetArea, kind, recipeDigest;
        final int durationSeconds;
        Plan(String name, Move... moves) {
            this(name,"","",moves);
        }
        Plan(String name,String id,String assetId,Move... moves) {
            this(name,id,assetId,0,"",moves);
        }
        Plan(String name,String id,String assetId,int durationSeconds,String targetArea,Move... moves) {
            this(name,id,assetId,durationSeconds,targetArea,"local",moves);
        }
        Plan(String name,String id,String assetId,int durationSeconds,String targetArea,String kind,Move... moves) {
            this(name,id,assetId,durationSeconds,targetArea,kind,"",moves);
        }
        Plan(String name,String id,String assetId,int durationSeconds,String targetArea,String kind,String recipeDigest,Move... moves) {
            this.recipeDigest=recipeDigest==null?"":recipeDigest;
            this.id=id==null?"":id;
            this.assetId=assetId==null?"":assetId;
            this.durationSeconds=durationSeconds;
            this.targetArea=targetArea==null?"":targetArea;
            this.kind=kind;
            this.name = name;
            this.moves = moves.clone();
        }
        int sets() {
            int total = 0;
            for (Move move : moves) total += move.sets;
            return total;
        }
    }

    static final class Entry {
        final String id;
        final long startedMs,finishedMs,activeMs;
        // Display-only history fields. No rep count or volume is inferred from a timer.
        final int measuredSeconds,goalSeconds;
        final int owner, move, round, weight, reps; // all indices including round are zero-based
        final int volume;
        final float peakW,peakRomIn;
        Entry(int owner, int move, int round, int weight, int reps) {
            this(owner,move,round,weight,reps,weight*reps);
        }
        Entry(int owner, int move, int round, int weight, int reps,int volume) {
            this(owner,move,round,weight,reps,volume,-1,-1);
        }
        Entry(int owner,int move,int round,int weight,int reps,int volume,float peakW,float peakRomIn) {
            this(owner,move,round,weight,reps,volume,peakW,peakRomIn,"",0,0,0);
        }
        Entry(int owner,int move,int round,int weight,int reps,int volume,float peakW,float peakRomIn,
              String id,long startedMs,long finishedMs,long activeMs) {
            this(owner,move,round,weight,reps,volume,peakW,peakRomIn,id,startedMs,finishedMs,activeMs,-1,-1);
        }
        static Entry history(int move,int round,int weight,int reps,int volume,int measured,int goal) {
            if(measured < -1 || goal < -1)throw new IllegalArgumentException("Invalid set time");
            return new Entry(0,move,round,weight,reps,volume,-1,-1,"",0,0,0,measured,goal);
        }
        private Entry(int owner,int move,int round,int weight,int reps,int volume,float peakW,float peakRomIn,
              String id,long startedMs,long finishedMs,long activeMs,int measured,int goal) {
            this.measuredSeconds=measured;
            this.goalSeconds=goal;
            this.id=id;
            this.startedMs=startedMs;
            this.finishedMs=finishedMs;
            this.activeMs=activeMs;
            this.peakW=peakW;this.peakRomIn=peakRomIn;
            this.volume=volume;
            this.owner = owner;
            this.move = move;
            this.round = round;
            this.weight = weight;
            this.reps = reps;
        }
    }

    // Stable identity belongs to a workout, independent of display names and picker order.
    static final class Roster {
        private final String[] uids,profiles,activities;
        private final boolean recording;

        Roster(String[] uids,String[] profiles,String[] activities,boolean recording) {
            this.uids=uids.clone();
            this.profiles=profiles.clone();
            this.activities=activities.clone();
            this.recording=recording;
            if(uids.length<1 || uids.length>2 || profiles.length!=uids.length || activities.length!=uids.length)
                throw new IllegalArgumentException("Missing household identities");
            for(int i=0;i<uids.length;i++) {
                if(!identifier(uids[i]) || !identifier(profiles[i]) || !uuid(activities[i])
                        || (i>0 && (uids[0].equals(uids[i]) || profiles[0].equals(profiles[i])
                        || activities[0].equals(activities[i]))))
                    throw new IllegalArgumentException("Ambiguous household identity");
            }
        }
        static boolean identifier(String id) {
            // The same local IDs occur thousands of times in a cached household.
            if(id==null || id.isEmpty() || id.length()>128)return false;
            for(int i=0;i<id.length();i++) {
                char c=id.charAt(i);
                if(c!='-' && c!='_' && !(c>='0' && c<='9') && !(c>='A' && c<='Z') && !(c>='a' && c<='z'))return false;
            }
            return true;
        }
        static boolean uuid(String id) {
            try { return id!=null && java.util.UUID.fromString(id).toString().equals(id); }
            catch(IllegalArgumentException bad) { return false; }
        }
    }

    static final class Record {
        final String id;
        final Plan plan;
        final String[] owners;
        final int[][] weights; // owner, move
        final long startedMs, finishedMs; // wall clock, finishedMs == 0 until complete
        final List<Entry> entries;
        final int reps; // current turn, resets after endSet
        final boolean paused;
        final int totalVolume,work,tension,calories;
        final float turnPeakW,turnPeakRomIn;
        final Roster roster;
        final String[] ownerUids,profileIds,activityIds;
        final boolean recording,verified;
        final long turnStartedMs,turnActiveMs,activeMs,restMs;
        Record(String id, Plan plan, String[] owners, int[][] weights, long startedMs,
               long finishedMs, List<Entry> entries, int reps, boolean paused) {
            this(id,plan,owners,weights,startedMs,finishedMs,entries,reps,paused,-1);
        }
        Record(String id, Plan plan, String[] owners, int[][] weights, long startedMs,
               long finishedMs, List<Entry> entries, int reps, boolean paused,int totalVolume) {
            this(id,plan,owners,weights,startedMs,finishedMs,entries,reps,paused,totalVolume,-1,-1,-1);
        }
        Record(String id, Plan plan, String[] owners, int[][] weights, long startedMs,
               long finishedMs, List<Entry> entries, int reps, boolean paused,int totalVolume,
               int work,int tension,int calories) {
            this(id,plan,owners,weights,startedMs,finishedMs,entries,reps,paused,totalVolume,work,tension,calories,-1,-1);
        }
        Record(String id, Plan plan, String[] owners, int[][] weights, long startedMs,
               long finishedMs, List<Entry> entries, int reps, boolean paused,int totalVolume,
               int work,int tension,int calories,float turnPeakW,float turnPeakRomIn) {
            this(id,plan,owners,weights,startedMs,finishedMs,entries,reps,paused,totalVolume,work,tension,
                    calories,turnPeakW,turnPeakRomIn,null,false,0,0);
        }
        Record(String id, Plan plan, String[] owners, int[][] weights, long startedMs,
               long finishedMs, List<Entry> entries, int reps, boolean paused,int totalVolume,
               int work,int tension,int calories,float turnPeakW,float turnPeakRomIn,
               Roster roster,boolean verified,long turnStartedMs,long turnActiveMs) {
            this(id,plan,owners,weights,startedMs,finishedMs,entries,reps,paused,totalVolume,work,tension,
                    calories,turnPeakW,turnPeakRomIn,roster,verified,turnStartedMs,turnActiveMs,0);
        }
        Record(String id, Plan plan, String[] owners, int[][] weights, long startedMs,
               long finishedMs, List<Entry> entries, int reps, boolean paused,int totalVolume,
               int work,int tension,int calories,float turnPeakW,float turnPeakRomIn,
               Roster roster,boolean verified,long turnStartedMs,long turnActiveMs,long restMs) {
            if(roster!=null && roster.uids.length!=owners.length)
                throw new IllegalArgumentException("Incomplete roster");
            if(restMs<0 || restMs>Integer.MAX_VALUE*1000L || (restMs!=0 && entries.isEmpty()))
                throw new IllegalArgumentException("Invalid elapsed rest");
            this.restMs=restMs;
            this.roster=roster;
            this.ownerUids=roster==null?new String[0]:roster.uids.clone();
            this.profileIds=roster==null?new String[0]:roster.profiles.clone();
            this.activityIds=roster==null?new String[0]:roster.activities.clone();
            this.recording=roster!=null && roster.recording;
            this.verified=verified;
            this.turnStartedMs=turnStartedMs;
            this.turnActiveMs=turnActiveMs;
            long elapsed=turnActiveMs;
            for(Entry e:entries)elapsed+=e.activeMs;
            this.activeMs=elapsed;
            this.turnPeakW=turnPeakW;this.turnPeakRomIn=turnPeakRomIn;
            this.work=work; this.tension=tension; this.calories=calories;
            this.totalVolume=totalVolume;
            this.id = id;
            this.plan = new Plan(plan.name,plan.id,plan.assetId,plan.durationSeconds,plan.targetArea,plan.kind,plan.recipeDigest,plan.moves);
            this.owners = owners.clone();
            this.weights = new int[weights.length][];
            for (int i = 0; i < weights.length; i++) this.weights[i] = weights[i].clone();
            this.startedMs = startedMs;
            this.finishedMs = finishedMs;
            this.entries = Collections.unmodifiableList(new ArrayList<>(entries));
            this.reps = reps;
            this.paused = paused;
        }
        boolean complete() { return finishedMs != 0; }
        int ownerIndex(String uid) {
            if(roster!=null)for(int i=0;i<roster.uids.length;i++)if(roster.uids[i].equals(uid))return i;
            return -1;
        }
        boolean identitiesIntact() {
            return roster==null || (java.util.Arrays.equals(ownerUids,roster.uids)
                    && java.util.Arrays.equals(profileIds,roster.profiles)
                    && java.util.Arrays.equals(activityIds,roster.activities));
        }
        int owner() { return entries.size() % owners.length; }
        int move() {
            int offset = entries.size() / owners.length;
            for (int i = 0; i < plan.moves.length; i++) {
                if (offset < plan.moves[i].sets) return i;
                offset -= plan.moves[i].sets;
            }
            return plan.moves.length;
        }
        int round() {
            int offset = entries.size() / owners.length;
            for (Move m : plan.moves) {
                if (offset < m.sets) return offset;
                offset -= m.sets;
            }
            return 0;
        }
        int volume(int ownerIndex) {
            if(totalVolume>=0 && owners.length==1 && ownerIndex==0)return totalVolume;
            int total = 0;
            for (Entry e : entries) if (e.owner == ownerIndex) total += Math.max(0,e.volume);
            return total;
        }
    }
}
