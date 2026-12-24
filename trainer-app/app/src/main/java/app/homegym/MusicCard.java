package app.homegym;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Outline;
import android.graphics.Paint;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

/** Cover, song, progress and three buttons on glass. 1000 × 250 on the stage; it follows the music while it is on screen. */
final class MusicCard extends FrameLayout {
    static final int W=1000,H=250;
    private static final int TICK_MS=500;
    private final GymScreen a;
    private final MusicControls music;
    private final MusicControls.Listener listener=this::show;
    private final ImageView cover;
    private final DrawerIcon note,toggle;
    private final TextView title,detail,at,length;
    private final FrameLayout previous,play,next;
    private final View bar;
    private float part;
    private boolean alone;
    private final Runnable tick=new Runnable(){public void run(){music.look();progress(music.now());postDelayed(this,TICK_MS);}};

    MusicCard(GymScreen a,MusicControls music) {
        super(a);
        this.a=a;this.music=music;
        setBackground(Look.glass(44));
        FrameLayout art=Look.box(this,24,24,202,202,Look.RAISED,24);
        round(art,24);
        note=GymScreen.place(art,new DrawerIcon(a,DrawerIcon.Kind.NOTE,68,Look.SECOND),0,0,202,202);
        cover=GymScreen.place(art,new ImageView(a),0,0,202,202);
        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        title=Look.words(this,"",256,40,440,44,32,Look.semi(a),Look.LABEL);
        detail=Look.words(this,"",256,86,440,34,23,Look.medium(a),Look.SECOND);
        bar=GymScreen.place(this,new View(a) {
            private final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
            protected void onDraw(Canvas c) {
                p.setColor(Look.THUMB);c.drawRoundRect(0,0,getWidth(),6,3,3,p);
                p.setColor(Look.LABEL);if(part>0)c.drawRoundRect(0,0,Math.max(6,getWidth()*part),6,3,3,p);
            }
        },256,168,720,6);
        at=Look.words(this,"",256,184,120,30,20,Look.medium(a),Look.SECOND);
        length=Look.right(this,"",856,184,120,30,20,Look.medium(a),Look.SECOND);
        previous=Look.box(this,712,32,80,96,0,0);
        GymScreen.place(previous,new DrawerIcon(a,DrawerIcon.Kind.PREVIOUS,34,Look.LABEL),0,0,80,96);
        Look.tap(a,previous,"Previous song",40,music::previous);
        play=Look.box(this,798,32,96,96,Look.RAISED,48);
        toggle=GymScreen.place(play,new DrawerIcon(a,DrawerIcon.Kind.PLAY,36,Look.LABEL),0,0,96,96);
        Look.tap(a,play,"Play",48,music::toggle);
        next=Look.box(this,900,32,80,96,0,0);
        GymScreen.place(next,new DrawerIcon(a,DrawerIcon.Kind.NEXT,34,Look.LABEL),0,0,80,96);
        Look.tap(a,next,"Next song",40,music::next);
        show(music.now());
    }
    static void round(View v,int radius) {
        v.setOutlineProvider(new ViewOutlineProvider() {
            public void getOutline(View view,Outline o){o.setRoundRect(0,0,view.getWidth(),view.getHeight(),radius);}
        });
        v.setClipToOutline(true);
    }
    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        music.listen(listener);
        show(music.now());
        tick.run();
    }
    @Override protected void onDetachedFromWindow() {
        music.unlisten(listener);
        removeCallbacks(tick);
        super.onDetachedFromWindow();
    }
    private void show(MusicNow now) {
        Drawer.put(title,now.headline());
        Drawer.put(detail,now.detail().replace("  ·  "," · "));
        Bitmap art=now.cover;
        cover.setImageBitmap(art);
        note.setVisibility(art==null?VISIBLE:INVISIBLE);
        toggle.show(now.playing?DrawerIcon.Kind.PAUSE:DrawerIcon.Kind.PLAY,Look.LABEL);
        play.setContentDescription(now.playing?"Pause":"Play");
        for(View v:new View[]{previous,play,next}){v.setEnabled(now.phone);v.setAlpha(now.phone?1:.35f);}
        progress(now);
    }
    private void progress(MusicNow now) {
        boolean known=now.phone && now.lengthMs>0;
        long position=now.positionMs(System.nanoTime()/1000000);
        bar.setVisibility(known?VISIBLE:INVISIBLE);
        if(alone==known) {                                  // without a time to show the rest stands in the middle
            alone=!known;
            for(View v:new View[]{title,detail,previous,play,next})v.setTranslationY(known?0:45);
        }
        Drawer.put(at,known?MusicNow.clock(position):"");
        Drawer.put(length,known?MusicNow.clock(now.lengthMs):"");
        float want=known?position/(float)now.lengthMs:0;
        if(want!=part){part=want;bar.invalidate();}
    }
}
