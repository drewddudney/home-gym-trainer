package app.homegym;

/** Which watches are linked right now, for the drawer and the heart rate in the workout. Immutable, read anywhere. */
final class WatchCount {
    static final int FRESH_MS=5000;
    static final class Watch {
        final String name;                         // as the watch calls itself, "" = it did not say
        final long since,beatAt;                   // elapsedRealtime
        final int bpm,drops;                       // drops: since the app was started
        final boolean linked;                      // false = away for a moment, it is expected back
        Watch(String name,long since,int bpm,long beatAt,int drops,boolean linked) {
            this.name=name;this.since=since;this.bpm=bpm;this.beatAt=beatAt;this.drops=drops;this.linked=linked;
        }
        /** 0 = none in the last seconds. */
        int bpm(long now){return beatAt>0 && now-beatAt<=FRESH_MS?bpm:0;}
    }
    static final WatchCount NONE=new WatchCount(false,"",new Watch[WatchAssignments.SIZE],0);
    final boolean onAir;
    final String why;                              // why watches cannot find us, a sentence, else ""
    final Watch[] by;                              // by wearer, null = not here
    final int others;                              // links that never said whose they are: the phones
    WatchCount(boolean onAir,String why,Watch[] by,int others){this.onAir=onAir;this.why=why;this.by=by;this.others=others;}
    int watches(){int n=0;for(Watch w:by)if(w!=null)n++;return n;}
}
