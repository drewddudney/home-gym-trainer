package app.homegym;

import android.graphics.Canvas;

/** The colours over the workout, on a surface of 1080 x 1920: what the sound does now, and who draws it. */
final class LightScene {
    enum Mode {
        OFF("Off"), PULSE("Pulse"), DISCO("Disco"), FLIGHT("Flight"), EDGE("Edge"),
        BAND("Band"), KEYS("Keys"), STRINGS("Strings"), DRUMS("Drums");
        final String title;
        Mode(String title){this.title=title;}
    }
    private static final float TAU=(float)(2*Math.PI);
    private final Motion motion=new Motion();
    private final LightColors colors;
    private final StageLight stage;
    private final InstrumentLight players;
    private long last;
    /** Nothing but black behind the lights: no video. */
    boolean open=true;
    /** Numbers stand in the upper half: only a glimmer behind them. */
    boolean numbers;

    /** set: the colours until the cover of the song is there. */
    LightScene(int set) {
        colors=new LightColors(set);
        stage=new StageLight(colors);players=new InstrumentLight(colors);
    }
    /** The four colours of this song. */
    void tint(int[] four){colors.turnTo(four);}

    void strike(int note,long now) {
        players.strike(note,now);
        motion.hit=Math.max(motion.hit,(note&255)/255f);
    }

    static final class Motion {
        float strength,bass,body,air,attack,phase,rep,hit,beat;
        private long lastBeat;
        private long last;
        private int turn=-1,reps;
        void update(long now,int reading,int token,int count) {
            float dt=last==0?.033f:Math.min(.08f,Math.max(0,now-last)*.001f);
            if(last!=0 && now-last>500)strength=bass=body=air=attack=rep=0;
            last=now;
            float low=(reading&255)/255f,mid=(reading>>>8&255)/255f,high=(reading>>>16&255)/255f;
            float transientLevel=(reading>>>24)/255f;
            bass=approach(bass,low,dt,.065f,.30f);
            body=approach(body,mid,dt,.085f,.32f);
            air=approach(air,high,dt,.055f,.27f);
            attack=approach(attack,transientLevel,dt,.035f,.18f);
            hit*=Math.exp(-dt/.21f);
            if(now-lastBeat>265 && (hit>.46f || transientLevel>.36f && transientLevel>attack+.04f)) {
                beat=1;lastBeat=now;
            } else beat*=Math.exp(-dt/.31f);
            strength=approach(strength,Math.min(1,.38f+(low+mid+high)*8),dt,.2f,.6f);     // a quiet passage is dim, not dark
            if(turn!=token)rep=0;
            else if(count>reps && strength>.1f)rep=1;
            else rep=Math.max(0,rep-dt/1.16f);
            turn=token;reps=count;
            phase=(phase+dt*(.67f+.75f*body+attack*.68f))%(100*TAU);
        }
        private static float approach(float value,float goal,float dt,float rise,float fall) {
            return value+(goal-value)*(1-(float)Math.exp(-dt/(goal>value?rise:fall)));
        }
    }

    /** One still picture for the picker, in a box of 1080 x 439. */
    void thumbnail(Canvas c,Mode mode) {
        motion.strength=1;motion.bass=.52f;motion.air=.38f;motion.body=.56f;
        int[] keys={43,50,55,59,62,67,74,79},plucks={42,48,52,57,61,66};
        if(mode==Mode.KEYS || mode==Mode.BAND)for(int i=0;i<keys.length;i++)strike(MusicCues.KEYS<<16|keys[i]<<8|(150+i*37%100),500-60-i*47%260);
        if(mode==Mode.STRINGS || mode==Mode.BAND)for(int i=0;i<plucks.length;i++)strike(MusicCues.PLUCK<<16|plucks[i]<<8|(140+i*53%110),500-90-i*61%240);
        if(mode==Mode.DRUMS || mode==Mode.BAND)strike(MusicCues.DRUM<<16|230,190);
        draw(c,mode,500,0x94618f85,0,0,false,false,439);
    }

    void draw(Canvas c,Mode mode,long ms,int energy,int token,int reps,boolean resting,boolean crowded) {
        draw(c,mode,ms,energy,token,reps,resting,crowded,1920);
    }
    private void draw(Canvas c,Mode mode,long ms,int energy,int token,int reps,boolean resting,boolean crowded,float height) {
        colors.step(last==0?0:Math.min(.07f,(ms-last)*.001f));
        last=ms;
        motion.update(ms,energy,token,reps);
        float light=motion.strength*(resting?.6f:crowded?.7f:1f);
        if(light<.006f || mode==Mode.OFF)return;
        stage.quiet=players.quiet=numbers?860:0;
        if(mode==Mode.PULSE || mode==Mode.DISCO || mode==Mode.FLIGHT || mode==Mode.EDGE)stage.paint(c,mode,motion,ms,light,open,height);
        else players.paint(c,mode,motion,ms,light,open,height);
    }
}
