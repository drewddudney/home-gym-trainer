package app.homegym;

/** What the rep counter must know about one turn. Immutable. */
final class RepRules {
    static final RepRules REST=new RepRules(true,false,false,false,false,false,0);
    /** repStartsOnMin; trainerArmsPulledAtSameTime; isAlternating; countReps; a very short way (calf raise, shrug); StraightBar. */
    final boolean startsLow,together,alternating,counts,smallRange,bar;
    /** Planned reps. 0 for timed, drop-set and open turns. */
    final int goal;
    /** Who listens to the way of the cables for the coaching cues, or null. */
    final CueMotion motion;
    /** For a spring, null = weight. */
    final Springs.Rules spring;
    RepRules(boolean startsLow,boolean together,boolean alternating,boolean counts,boolean smallRange,boolean bar,int goal) {
        this(startsLow,together,alternating,counts,smallRange,bar,goal,null,null);
    }
    private RepRules(boolean startsLow,boolean together,boolean alternating,boolean counts,boolean smallRange,boolean bar,int goal,CueMotion motion,Springs.Rules spring) {
        if(goal<0 || goal>1000)throw new IllegalArgumentException("Goal");
        this.startsLow=startsLow;this.together=together;this.alternating=alternating;this.counts=counts;
        this.smallRange=smallRange;this.bar=bar;this.goal=goal;this.motion=motion;this.spring=spring;
    }
    RepRules with(CueMotion m){return new RepRules(startsLow,together,alternating,counts,smallRange,bar,goal,m,spring);}
    RepRules with(Springs.Rules s){return new RepRules(startsLow,together,alternating,counts,smallRange,bar,goal,motion,s);}
    /** Volume factor k: 2 when both arms pull together. Not the same thing as the bar's x2 on screen. */
    int arms(){return together?2:1;}
}
