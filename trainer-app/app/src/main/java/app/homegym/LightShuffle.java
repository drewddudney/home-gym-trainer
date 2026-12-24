package app.homegym;

import app.homegym.LightScene.Mode;
import java.util.Random;

/** One shuffle bag per player, independent of the workout and audio controls.
 * Only a new song, a new active set or an explicit tap advances it. */
final class LightShuffle {
    private final Random random;
    private static final Mode[] MODES=Mode.values();
    private int used,token;
    private boolean active,hadSet;
    private String title="",artist="";
    private Mode current=Mode.OFF;

    LightShuffle(){this(new Random());}
    LightShuffle(Random random){this.random=random;}
    Mode current(){return current;}

    void manual(Mode choice) {
        active=hadSet=false;
        used=0;
        title=artist="";
        current=choice;
    }

    Mode follow(MusicNow song,LiftView view,MusicCues cues) {
        // Ignore a late title or credit, and keep a pause, a tip or an
        // incoming cover from changing the look in the middle of a set.
        boolean change=!active;
        if(!song.title.isEmpty()) {
            change|=!title.isEmpty() && (!title.equals(song.title) ||
                    !artist.isEmpty() && !song.artist.isEmpty() && !artist.equals(song.artist));
            title=song.title;artist=song.artist;
        }
        if(view.stage==LiftView.Stage.LIFTING || view.stage==LiftView.Stage.CLOCK) {
            change|=hadSet && token!=view.token;
            hadSet=true;token=view.token;
        }
        if(change)next(cues);
        return current;
    }

    void next(MusicCues cues) {
        int eligible=bit(Mode.PULSE)|bit(Mode.DISCO)|bit(Mode.FLIGHT)|bit(Mode.EDGE);
        if(cues.has(MusicCues.KEYS))eligible|=bit(Mode.KEYS);
        if(cues.has(MusicCues.BOW)||cues.has(MusicCues.PLUCK)||cues.has(MusicCues.WIND))eligible|=bit(Mode.STRINGS);
        if(cues.has(MusicCues.DRUM))eligible|=bit(Mode.DRUMS);
        if(cues.hasNotes())eligible|=bit(Mode.BAND);
        int possible=eligible & ~used & ~bit(current);
        if(possible==0){used=0;possible=eligible & ~bit(current);}
        int pick=random.nextInt(Integer.bitCount(possible));
        while(pick-->0)possible&=possible-1;
        current=MODES[Integer.numberOfTrailingZeros(possible)];
        used|=bit(current);
        active=true;
    }
    private static int bit(Mode mode){return 1<<mode.ordinal();}
}
