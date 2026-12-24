package app.homegym;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.SurfaceTexture;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaMetadataRetriever;
import android.media.MediaPlayer;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;

import java.io.File;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Silent loops live in private local storage, never inside the APK. */
final class Demo extends FrameLayout implements TextureView.SurfaceTextureListener {
    private static final ExecutorService thumbnails=Executors.newSingleThreadExecutor();
    private final File clip;
    private final android.net.Uri linked;
    static android.net.Uri uri(Context c,String name) {
        String value=c.getSharedPreferences("setup",Context.MODE_PRIVATE).getString("demo."+name,null);
        return value==null ? null : android.net.Uri.parse(value);
    }
    static boolean available(Context c,String name) { return file(c,name).isFile()||uri(c,name)!=null; }
    private MediaPlayer player;
    private Surface surface;
    private final TextureView texture;
    private final View poster;

    static File file(Context c,String name) {
        return new File(new File(c.getFilesDir(),"demos"),name.replaceAll("[^a-zA-Z0-9 _-]","_")+".mp4");
    }

    interface OnFrame { void accept(Bitmap frame); }

    static void loadFrame(Context c,String name,OnFrame ready) {
        File local=file(c,name);
        android.net.Uri linked=uri(c,name);
        if(!local.isFile() && linked==null) return;
        Context app=c.getApplicationContext();
        thumbnails.execute(()->{
            MediaMetadataRetriever video=new MediaMetadataRetriever();
            try {
                if(linked==null)video.setDataSource(local.getPath());
                else video.setDataSource(app,linked);
                Bitmap frame=video.getFrameAtTime(0);
                if(frame!=null)ready.accept(frame);
            } catch(Exception unavailable) { /* Retain the gradient for missing media. */ }
            finally { try { video.release(); } catch(Exception ignored) {} }
        });
    }

    static View cover(Context c,String name) {
        ImageView image=new ImageView(c);
        image.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{0xff384866,0xff1c2430,0xff0e1013}));
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        loadFrame(c,name,frame->{
            int height=Math.round(180f * frame.getHeight()/frame.getWidth());
            Bitmap thumb=Bitmap.createScaledBitmap(frame,180,Math.max(1,Math.min(640,height)),true);
            image.post(()->image.setImageBitmap(thumb));
        });
        return image;
    }

    Demo(Context context,String movement) {
        this(context,file(context,movement),uri(context,movement));
    }

    // Household playback takes an already-cached exact-ID file. Never look up
    // a personal override by the display name of a different movement.
    Demo(Context context,File file,android.net.Uri override) {
        this(context,file,override,null);
    }

    Demo(Context context,File file,android.net.Uri override,View poster) {
        super(context);
        clip=file;
        linked=override;
        this.poster=poster;
        setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xff211b39,0xff482d6a,0xff191628,0xff050609}));
        texture=new TextureView(context);
        if(poster==null)texture.setAlpha(0f);
        texture.setSurfaceTextureListener(this);
        addView(texture,-1,-1);
    }

    @Override public void onSurfaceTextureAvailable(SurfaceTexture st,int w,int h) {
        if(!clip.isFile() && linked==null) return;
        surface=new Surface(st);
        player=new MediaPlayer();
        try {
            player.setSurface(surface);
            player.setVolume(0,0);
            player.setLooping(true);
            if(linked==null)player.setDataSource(clip.getPath());
            else player.setDataSource(getContext(),linked);
            player.setOnPreparedListener(mp->{
                if(player!=mp)return;
                int width=mp.getVideoWidth(),height=mp.getVideoHeight();
                if(width<=0||height<=0) {stopVideo();return;}
                float ratio=(float)width/height*1920f/1080f;
                android.graphics.Matrix crop=new android.graphics.Matrix();
                crop.setScale(Math.max(1f,ratio),Math.max(1f,1f/ratio),texture.getWidth()/2f,texture.getHeight()/2f);
                texture.setTransform(crop);
                mp.start();
            });
            player.setOnInfoListener((mp,what,extra)->{
                if(poster==null && mp==player && what==MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) texture.setAlpha(1f);
                return false;
            });
            player.setOnErrorListener((mp,what,extra)->{ if(mp==player) stopVideo(); return true; });
            player.prepareAsync();
        } catch(Exception unavailable) { stopVideo(); }
    }

    void stopVideo() {
        if(poster==null)texture.setAlpha(0f);
        else poster.setVisibility(VISIBLE);
        if(player!=null) {
            MediaPlayer old=player;
            player=null;
            old.setOnPreparedListener(null);
            old.setOnErrorListener(null);
            old.setOnInfoListener(null);
            old.release();
        }
        if(surface!=null) { surface.release(); surface=null; }
    }
    @Override protected void onDetachedFromWindow(){ stopVideo(); super.onDetachedFromWindow(); }
    @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture s){ stopVideo();return true; }
    @Override public void onSurfaceTextureSizeChanged(SurfaceTexture s,int w,int h){}
    @Override public void onSurfaceTextureUpdated(SurfaceTexture s){
        // Rendering-start can precede the first latched buffer. Keep the
        // matching poster above the live texture until it has really drawn.
        if(poster!=null&&poster.getVisibility()==VISIBLE&&player!=null&&s==texture.getSurfaceTexture())
            poster.setVisibility(INVISIBLE);
    }
}
