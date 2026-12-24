package app.homegym;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.*;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;
import app.homegym.LightScene.Mode;

/** The song and its words over the workout, and under every other word the colours that follow the sound (glow).
 *  On from the start of a workout to its end while the phone plays. Read only: nothing here can be touched. */
@android.annotation.SuppressLint("ViewConstructor")
final class MusicLights extends View {
    private static final String KEY="workoutLights",WORDS="workoutLyrics",SHUFFLE="workoutLightShuffle";
    private final TextPaint words=new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private StaticLayout lyric;
    private String sung="";
    private long since;
    private boolean showWords;
    private final MusicControls music;
    private final SharedPreferences prefs;
    private final boolean motion;
    private final Paint ink=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
    private final TextPaint title=new TextPaint(Paint.ANTI_ALIAS_FLAG),artist=new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final RectF cover=new RectF();
    private final Path corners=new Path();
    private MusicOutput source;
    private MusicEnergy meter;
    private MusicNow track=MusicNow.NOTHING;
    private LightScene scene;
    private Mode mode=Mode.OFF;
    private int palette=-1,token,reps,people;
    private float textX;
    private boolean rest,free;
    private int lyricX=78,lyricY=1154,lyricWide=924;
    /** Large soft surfaces, drawn at half size: the whole screen many times over is too much for the trainer's graphics. */
    final View glow;
    private final class Glow extends View {
        private static final float SHARE=.5f;
        Glow(Context c) {
            super(c);
            setPivotX(0);setPivotY(0);setScaleX(1/SHARE);setScaleY(1/SHARE);
            setLayerType(LAYER_TYPE_HARDWARE,null);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            setVisibility(INVISIBLE);
        }
        @Override protected void onDraw(Canvas c) {
            if(scene==null || meter==null)return;
            long now=System.nanoTime()/1000000,uptime=SystemClock.uptimeMillis();
            int strike;
            while((strike=meter.strikes.poll(now))!=0)scene.strike(strike,uptime);
            c.scale(SHARE,SHARE);
            scene.draw(c,mode,uptime,meter.heard(now),token,reps,rest,people>1);
            postInvalidateDelayed(mode==Mode.FLIGHT?24:33);                // 30 or 20 pictures a second
        }
    }
    private String line1="",line2="";
    private final LinearGradient shade=new LinearGradient(0,81,0,261,
            new int[]{0,0x99000000,0x99000000,0},new float[]{0,.29f,.58f,1},Shader.TileMode.CLAMP);

    MusicLights(GymScreen a,FrameLayout under) {
        super(a);
        glow=GymScreen.place(under,new Glow(a),0,0,Math.round(1080*Glow.SHARE),Math.round(1920*Glow.SHARE));
        music=MusicControls.get(a);
        prefs=preferences(a);
        motion=Settings.Global.getFloat(a.getContentResolver(),Settings.Global.ANIMATOR_DURATION_SCALE,1)>0;
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        setVisibility(INVISIBLE);
        words.setColor(Color.WHITE);words.setTypeface(Look.heavy(a));words.setShadowLayer(12,0,3,0xff000000);
        title.setColor(Color.WHITE);title.setTypeface(Look.title(a));title.setTextSize(31);
        artist.setColor(Look.SECOND);artist.setTypeface(Look.medium(a));artist.setTextSize(22);
    }

    /** All through the workout. Only trouble with the trainer has the screen to itself. */
    static boolean allowed(LiftView v) {
        if(v==null || v.turn==null || v.stage==null || v.unread)return false;
        if(v.lift!=null && (v.lift.phase==LiftState.Phase.LOST || v.lift.phase==LiftState.Phase.FAULT))return false;
        return v.stage!=LiftView.Stage.TROUBLE && v.stage!=LiftView.Stage.PAUSED && v.stage!=LiftView.Stage.FINISHED;
    }

    /** room: nothing else stands where the words of the song go. beside: the small video stands there, at the left.
     *  video: the big one is behind the lights. */
    void follow(LiftView v,boolean room,boolean beside,boolean video) {
        boolean random=motion && prefs.getBoolean(SHUFFLE,false);
        Mode choice=motion?selected(prefs):Mode.OFF;
        boolean lyrics=prefs.getBoolean(WORDS,false);
        MusicNow song=music.now();
        MusicOutput next=music.output();
        if((!random && choice==Mode.OFF && !lyrics) || !allowed(v) || !song.playing || !song.phone
                || next==null || !isAttachedToWindow() || getWindowVisibility()!=VISIBLE) {
            stop();
            return;
        }
        if(source!=next)stop();
        source=next;
        if(random)choice=music.shuffle.follow(song,v,music.cues());
        MusicEnergy tap=source.meter(choice!=Mode.OFF);
        if(!source.audible()){stop();return;}
        if(tap!=null)tap.score=music.cues();
        music.look();     // uses the same throttled, asynchronous artwork request as the music drawer
        boolean page=v.stage==LiftView.Stage.REST || v.stage==LiftView.Stage.GAP || v.stage==LiftView.Stage.HANDOVER;
        showWords=lyrics && room && !(page && v.tips!=null && !v.tips.isEmpty());
        if(page)place(78,905,924);                                        // between the last set and the next one
        else if(v.stage==LiftView.Stage.READY)place(190,985,700);         // between the arm guides, over the big line
        else if(beside)place(290,1154,712);
        else place(78,1154,924);
        display(choice,song,tap,v);
        scene.open=!video;
        scene.numbers=page || people>1 && v.stage==LiftView.Stage.LIFTING;
        layoutLyric(System.nanoTime()/1000000,SystemClock.uptimeMillis());
    }
    private void place(int x,int y,int wide) {
        if(x==lyricX && y==lyricY && wide==lyricWide)return;
        lyricX=x;lyricY=y;lyricWide=wide;
        sung="";lyric=null;invalidate();
    }

    void stop() {
        if(source!=null)source.meter(false);
        source=null;meter=null;track=MusicNow.NOTHING;
        scene=null;mode=Mode.OFF;sung="";lyric=null;
        if(getVisibility()!=INVISIBLE)setVisibility(INVISIBLE);
        if(glow.getVisibility()!=INVISIBLE)glow.setVisibility(INVISIBLE);
    }
    @Override protected void onDetachedFromWindow(){stop();super.onDetachedFromWindow();}

    void display(Mode choice,MusicNow song,MusicEnergy tap,LiftView view) {
        int partners=LiftHud.here(view);
        boolean open=view.workout!=null && FreeLift.is(view.workout) && partners<2;
        if(!song.title.equals(track.title) || !song.artist.equals(track.artist) || song.cover!=track.cover
                || people!=partners || open!=free || scene==null) {
            people=partners;free=open;
            track=song;
            header();
            invalidate();
        }
        int color=(song.title.hashCode()*31+song.artist.hashCode())&3;
        if(scene==null || meter!=tap || palette!=color) {
            palette=color;scene=new LightScene(color);tinted=null;
        }
        if(tinted==null || art!=song.cover) {
            art=song.cover;
            scene.tint(tinted=LightColors.of(art,color));
        }
        mode=choice;meter=tap;token=view.token;reps=view.reps;
        rest=view.stage==LiftView.Stage.REST || view.stage==LiftView.Stage.GAP || view.stage==LiftView.Stage.HANDOVER;
        boolean quiet=!view.notice.isEmpty();                             // the news of the trainer stands where the song does
        if(quiet!=silent){silent=quiet;invalidate();}
        if(getVisibility()!=VISIBLE)setVisibility(VISIBLE);
        int lit=mode==Mode.OFF || meter==null?INVISIBLE:VISIBLE;
        if(glow.getVisibility()!=lit){glow.setVisibility(lit);glow.invalidate();}
    }
    private boolean silent;
    private Bitmap art;
    private int[] tinted;

    private void layoutLyric(long now,long uptime) {
        String current=showWords?music.cues().lyric(music.now(),now):"";
        if(current.equals(sung))return;
        sung=current;since=uptime;lyric=null;
        if(!current.isEmpty()) {
            for(int size=58;size>=34;size-=4) {
                words.setTextSize(size);
                lyric=StaticLayout.Builder.obtain(current,0,current.length(),words,lyricWide)
                        .setAlignment(Layout.Alignment.ALIGN_CENTER).setIncludePad(false)
                        .setEllipsize(TextUtils.TruncateAt.END).setMaxLines(2).build();
                if(lyric.getEllipsisCount(lyric.getLineCount()-1)==0)break;
            }
        }
        invalidate();
    }

    private void header() {
        float left=free?245:people>1?people*144+24:48,right=free?742:956;
        float room=Math.min(690,right-left-100);
        line1=TextUtils.ellipsize(track.headline(),title,room,TextUtils.TruncateAt.END).toString();
        line2=TextUtils.ellipsize(track.artist,artist,room,TextUtils.TruncateAt.END).toString();
        float w=Math.max(title.measureText(line1),artist.measureText(line2))+97;
        float x=Math.max(left,Math.min(right-w,540-w/2));
        textX=x+97;
        cover.set(x,119,x+78,197);
        corners.rewind();corners.addRoundRect(cover,14,14,Path.Direction.CW);
    }

    /** Only when the song, a line of it or the place changes. */
    @Override protected void onDraw(Canvas c) {
        if(scene==null)return;
        if(lyric!=null) {
            float f=motion?Math.min(1,(SystemClock.uptimeMillis()-since)/220f):1;
            c.save();c.translate(lyricX,lyricY-lyric.getHeight()*.5f+13*(1-f));
            words.setAlpha((int)(255*f));lyric.draw(c);c.restore();
            if(f<1)postInvalidateOnAnimation();
        }
        if(silent)return;
        ink.setShader(shade);c.drawRect(0,81,1080,261,ink);ink.setShader(null);
        if(track.cover!=null && !track.cover.isRecycled()) {
            c.save();c.clipPath(corners);c.drawBitmap(track.cover,null,cover,ink);c.restore();
        } else {
            // No art from the phone. The four bars are a static music mark.
            ink.setColor(0x24ffffff);c.drawRoundRect(cover,14,14,ink);
            ink.setColor(Color.WHITE);
            for(int i=0;i<4;i++) {
                float x=cover.left+19+12*i,h=i==1?21:i==2?14:8;
                c.drawRoundRect(x,158-h,x+5,158+h,3,3,ink);
            }
        }
        c.drawText(line1,textX,line2.isEmpty()?169:153,title);
        if(!line2.isEmpty())c.drawText(line2,textX,182,artist);
    }

    private static SharedPreferences preferences(Context c) {
        return c.getSharedPreferences("airplay",Context.MODE_PRIVATE);
    }
    private static Mode selected(SharedPreferences prefs) {
        String saved=prefs.getString(KEY,"");
        for(Mode mode:OPTIONS)if(mode.name().equals(saved))return mode;
        return Mode.EDGE;
    }
    private static final Mode[] OPTIONS=Mode.values();

    /** Choices live inside the existing drawer, never on the weight dial. */
    static Runnable picker(GymScreen a,FrameLayout page) {
        SharedPreferences prefs=preferences(a);
        MusicControls music=MusicControls.get(a);
        LightShuffle order=music.shuffle;
        TextView shuffle=chip(a,page,"Shuffle",366,145);
        TextView next=chip(a,page,"Next look",522,150);
        TextView off=chip(a,page,"Lights off",683,142);
        TextView lyrics=chip(a,page,"Lyrics off",836,164);
        FrameLayout[] options=new FrameLayout[OPTIONS.length];
        Runnable paint=()->{
            boolean random=prefs.getBoolean(SHUFFLE,false);
            Mode chosen=random?order.current():selected(prefs);
            boolean read=prefs.getBoolean(WORDS,false);
            mark(shuffle,random);
            mark(off,!random && chosen==Mode.OFF);
            mark(lyrics,read);
            lyrics.setText(read?"Lyrics on":"Lyrics off");
            lyrics.setContentDescription(lyrics.getText());
            for(int i=1;i<OPTIONS.length;i++) {
                boolean on=OPTIONS[i]==chosen;
                options[i].setSelected(on);
                options[i].setBackground(GymScreen.shape(on?Look.RAISED:Look.FILL,24,on?Look.LABEL:0));
            }
        };
        Look.tap(a,shuffle,"Shuffle",32,()->{
            if(prefs.getBoolean(SHUFFLE,false)) {
                Mode keep=order.current()==Mode.OFF?Mode.EDGE:order.current();
                choose(prefs,order,keep);
            } else {
                order.manual(selected(prefs));order.next(music.cues());
                prefs.edit().putBoolean(SHUFFLE,true).apply();
            }
            paint.run();
        });
        Look.tap(a,next,"Next look",32,()->{
            if(!prefs.getBoolean(SHUFFLE,false))order.manual(selected(prefs));
            order.next(music.cues());
            if(!prefs.getBoolean(SHUFFLE,false))choose(prefs,order,order.current());
            paint.run();
        });
        Look.tap(a,off,"Lights off",32,()->{choose(prefs,order,Mode.OFF);paint.run();});
        Look.tap(a,lyrics,"Lyrics",32,()->{prefs.edit().putBoolean(WORDS,!prefs.getBoolean(WORDS,false)).apply();paint.run();});
        for(int i=1;i<OPTIONS.length;i++) {
            Mode option=OPTIONS[i];
            FrameLayout tile=options[i]=Look.box(page,((i-1)%4)*254,87+((i-1)/4)*162,238,148,Look.FILL,24);
            View art=GymScreen.place(tile,new View(a) {
                final LightScene sample=new LightScene(0);
                @Override protected void onDraw(Canvas c) {
                    c.save();
                    c.scale(214/1080f,214/1080f);
                    sample.thumbnail(c,option);
                    c.restore();
                }
            },12,10,214,87);
            art.setLayerType(View.LAYER_TYPE_HARDWARE,null);         // drawn once, and nothing leaves its box
            Look.middle(tile,option.title,0,98,238,41,23,Look.semi(a),Look.LABEL).setHorizontallyScrolling(false);
            Look.tap(a,tile,option.title,24,()->{choose(prefs,order,option);paint.run();});
        }
        paint.run();
        // The open drawer follows the player too. Only repaint on a change.
        return ()->{
            Mode current=order.current();
            if(shuffle.isSelected() && current!=Mode.OFF && !options[current.ordinal()].isSelected())paint.run();
        };
    }

    private static TextView chip(GymScreen a,FrameLayout p,String text,int x,int width) {
        TextView t=Look.middle(p,text,x,0,width,64,23,Look.semi(a),Look.LABEL);
        t.setHorizontallyScrolling(false);
        mark(t,false);
        return t;
    }
    private static void mark(TextView chip,boolean on) {
        chip.setSelected(on);
        chip.setBackground(Look.shape(on?Color.WHITE:Look.FILL,32));
        chip.setTextColor(on?Color.BLACK:Look.LABEL);
    }
    private static void choose(SharedPreferences prefs,LightShuffle order,Mode mode) {
        order.manual(mode);
        prefs.edit().putString(KEY,mode.name()).putBoolean(SHUFFLE,false).apply();
    }
}
