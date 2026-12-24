package app.homegym;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaMetadataRetriever;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.view.View;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;
import android.widget.ImageView;

import java.io.File;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Private cache for the single household loopback service. Neither names nor
 * remote URLs are media identifiers. User-supplied files live separately. */
final class PiMedia {
    // Never put a local file lookup behind a socket read. Bound queues when a
    // shelf scrolls rapidly or an unavailable server leaves old requests running.
    private static final ExecutorService covers=pool(2,64), remoteCovers=pool(2,64);
    private static final ExecutorService clips=pool(1,4), remoteClips=pool(1,4);
    private static final ExecutorService warm=pool(1,1);
    private static final Handler ui=new Handler(Looper.getMainLooper());
    private static final LruCache<String,Bitmap> frames=new LruCache<String,Bitmap>(6*1024*1024) {
        @Override protected int sizeOf(String key,Bitmap value){return value.getAllocationByteCount();}
    };
    private static MediaCache files;
    private static volatile int window;

    private PiMedia() {}

    private static ExecutorService pool(int workers,int queue) {
        ThreadPoolExecutor pool=new ThreadPoolExecutor(workers,workers,30,TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(queue),new ThreadPoolExecutor.DiscardOldestPolicy());
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    private static synchronized MediaCache cache(Context app) {
        if(files==null)files=new MediaCache(new File(app.getCacheDir(),"household-media-"+BuildConfig.SERVER_PORT+"-v1"),PiClient::download);
        return files;
    }

    // index is the move currently on screen. Prewarming owns no views or
    // players, and only the latest window may start another transfer.
    static void prepare(Context c,Model.Plan plan,int index) {
        prefetch(c,MediaCache.upcoming(plan,index));
    }
    static void prepareOpening(Context c,Model.Plan plan) {
        prefetch(c,MediaCache.opening(plan));
    }
    private static void prefetch(Context c,List<Model.Move> next) {
        int ticket=++window;
        if(next.isEmpty())return;
        Context app=c.getApplicationContext();
        warm.execute(()->{
            MediaCache media=cache(app);
            for(Model.Move move:next) {
                if(window!=ticket)return;
                File clip=media.get(move.movementId,true,true);
                if(window!=ticket)return;
                if(frame(clip,false)==null && window==ticket)artwork(media.get(move.assetId,false,true),false);
            }
        });
    }

    static View cover(Context c,Model.Plan plan) {
        return new Cover(c,plan.assetId,first(plan));
    }
    static View cover(Context c,Model.Move move) {
        return new Cover(c,null,move);
    }
    static View demo(Context c,Model.Move move) {return demo(c,move,0,-1);}
    /** top, high: where on a page 1920 high a drawing has room, a clip fills it all. */
    static View demo(Context c,Model.Move move,int top,int high) {return new Playback(c,move,top,high);}
    static void stop(View v) {
        if(v instanceof Playback) {
            window++;
            ((Playback)v).close();
        }
        else if(v instanceof Demo)((Demo)v).stopVideo();
    }
    private static Model.Move first(Model.Plan p) {
        return p.moves.length==0?null:p.moves[0];
    }

    // Recycler-free shelves can contain many off-screen tiles. Only request a
    // thumbnail when its tile actually enters the visible part of the shelf.
    private static final class Cover extends ImageView implements ViewTreeObserver.OnScrollChangedListener {
        private final String asset;
        private final Model.Move move;
        private volatile int generation;
        private boolean requested,bindingFixedSize,moving;      // moving: the drawing itself comes in a moment
        private final Rect visible=new Rect();
        Cover(Context c,String asset,Model.Move move) {
            super(c);
            this.asset=asset;
            this.move=move;
            setScaleType(ScaleType.CENTER_CROP);
            setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                    new int[]{0xff384866,0xff1c2430,0xff0e1013}));
        }
        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            getViewTreeObserver().addOnScrollChangedListener(this);
            post(this::onScrollChanged);
        }
        // ImageView asks the entire shelf to lay out again when a thumbnail's
        // intrinsic size arrives. Fixed boxes already have their final bounds.
        @Override public void setImageBitmap(Bitmap image) {
            android.view.ViewGroup.LayoutParams size=getLayoutParams();
            bindingFixedSize=size!=null && size.width>0 && size.height>0 && isLaidOut();
            try {super.setImageBitmap(image);}
            finally {bindingFixedSize=false;}
        }
        @Override public void requestLayout() {
            if(!bindingFixedSize)super.requestLayout();
        }
        @Override public void onScrollChanged() {
            if(!isAttachedToWindow()||requested||!getGlobalVisibleRect(visible)) return;
            getViewTreeObserver().removeOnScrollChangedListener(this);
            if(getDrawable()!=null) return;
            requested=true;
            int ticket=++generation;
            WeakReference<Cover> target=new WeakReference<>(this);
            load(getContext().getApplicationContext(),asset,move,getWidth(),getHeight(),moving,()->{
                        Cover view=target.get();
                        return view!=null&&ticket==view.generation;
                    },
                    image->ui.post(()->{
                        Cover view=target.get();
                        if(view!=null&&ticket==view.generation&&view.isAttachedToWindow())view.setImageBitmap(image);
                    }));
        }
        @Override protected void onDetachedFromWindow() {
            getViewTreeObserver().removeOnScrollChangedListener(this);
            generation++;
            requested=false;
            super.onDetachedFromWindow();
        }
    }

    // Never hold up rep or weight controls for a movie. A delayed download may
    // populate the cache, but it cannot play over a later lifter or movement.
    private static final class Playback extends FrameLayout {
        private final String id;
        private final int top,high;
        private final Cover poster;
        private Demo player;
        private View figure;                    // moves while there is no clip
        private volatile int generation;
        Playback(Context context,Model.Move move,int top,int high) {
            super(context);
            id=move.movementId;
            this.top=top;this.high=high;
            setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[]{0xff1d2026,0xff14161a,0xff08090b,0xff000000}));
            poster=new Cover(context,null,move);
            poster.moving=true;
            Bitmap cached=frames.get(MediaCache.key(id,true));
            if(cached==null)cached=frames.get(MediaCache.key(move.assetId,false));
            if(cached!=null)poster.setImageBitmap(cached);
            addView(poster,-1,-1);
        }
        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            final int ticket=++generation;
            Context app=getContext().getApplicationContext();
            clips.execute(()->{
                if(generation!=ticket)return;
                MediaCache media=cache(app);
                File local=media.get(id,true,false);
                if(local!=null){play(ticket,local);return;}
                MoveFigure drawing=MoveFigure.of(app,id);
                if(drawing!=null)ui.post(()->draw(ticket,drawing));
                if(generation==ticket)download(new WeakReference<>(this),ticket,media,id);
            });
        }
        private static void download(WeakReference<Playback> target,int ticket,MediaCache media,String id) {
            remoteClips.execute(()->{
                Playback view=target.get();
                if(view==null||view.generation!=ticket)return;
                view=null;
                File clip=media.get(id,true,true);
                view=target.get();
                if(view!=null)view.play(ticket,clip);
            });
        }
        private void draw(int ticket,MoveFigure drawing) {
            if(generation!=ticket || !isAttachedToWindow() || player!=null || figure!=null)return;
            LayoutParams place=new LayoutParams(-1,high);
            place.topMargin=top;
            addView(figure=drawing.view(getContext()),0,place);
            poster.setVisibility(INVISIBLE);
        }
        private void still() {
            if(figure!=null)removeView(figure);
            figure=null;
            poster.setVisibility(VISIBLE);
        }
        private void play(int ticket,File clip) {
            if(clip==null||generation!=ticket)return;
            ui.post(()->{
                if(generation!=ticket||!isAttachedToWindow())return;
                still();
                player=new Demo(getContext(),clip,null,poster);
                addView(player,0,new LayoutParams(-1,-1));
            });
        }
        void close() {
            generation++;
            still();
            if(player!=null) {
                player.stopVideo();
                removeView(player);
                player=null;
            }
        }
        @Override protected void onDetachedFromWindow() {
            close();
            super.onDetachedFromWindow();
        }
    }

    private interface Current { boolean valid(); }
    private static void load(Context app,String asset,Model.Move move,int wide,int high,boolean moving,Current current,Demo.OnFrame ready) {
        // A list page shows two dozen cards, and a small memory cannot hold that many pictures in full size.
        boolean small=Math.max(wide,high)<=200;
        covers.execute(()->{
            if(!current.valid())return;
            MediaCache media=cache(app);
            Bitmap local=thumbnail(media,asset,move,small,false,current);
            if(!current.valid())return;
            if(local!=null)ready.accept(local);
            else {
                Bitmap drawn=drawn(app,move,wide,high,moving);
                if(drawn!=null && current.valid())ready.accept(drawn);
            }
            // A cached fallback can appear immediately while the canonical
            // plan artwork is still missing. Never replace it with a blank.
            if(local!=null&&(asset==null||asset.isEmpty()||media.get(asset,false,false)!=null))return;
            remoteCovers.execute(()->{
                if(!current.valid())return;
                Bitmap result=thumbnail(media,asset,move,small,true,current);
                if(result!=null&&current.valid())ready.accept(result);
            });
        });
    }

    /** Our own picture of a movement: the lifter, or else the muscles it is for. null = it is not even clear which. */
    private static Bitmap drawn(Context app,Model.Move move,int wide,int high,boolean moving) {
        if(move==null || move.movementId.isEmpty() || wide<1 || high<1)return null;
        int w=Math.min(540,wide),h=Math.max(1,Math.round((float)w*high/wide));
        String key="drawn "+move.movementId+" "+w+"x"+h;
        Bitmap known=frames.get(key);
        if(known!=null)return known;
        MoveFigure figure=MoveFigure.of(app,move.movementId);
        if(figure!=null && moving)return null;
        double[] muscles=figure==null?Muscles.of(app,move.movementId):null;
        Bitmap made=figure!=null?figure.still(w,h):BodyArt.still(muscles==null?new double[Muscles.GROUPS.length]:muscles,w,h);
        frames.put(key,made);
        return made;
    }

    private static Bitmap thumbnail(MediaCache media,String asset,Model.Move move,boolean small,boolean remote,Current current) {
        Bitmap result=artwork(media.get(asset,false,remote),small);
        if(result!=null||move==null||!current.valid())return result;
        if(asset==null||!asset.equals(move.assetId)) result=artwork(media.get(move.assetId,false,remote),small);
        if(result!=null||!current.valid())return result;
        return frame(media.get(move.movementId,true,remote),small);
    }
    private static Bitmap frame(File clip,boolean small) {
        if(clip==null)return null;
        String key=clip.getName()+(small?" small":"");
        int wide=small?180:360;
        Bitmap cached=frames.get(key);
        if(cached!=null)return cached;
        MediaMetadataRetriever reader=new MediaMetadataRetriever();
        try {
            reader.setDataSource(clip.getPath());
            Bitmap frame=reader.getFrameAtTime(0);
            if(frame==null)return null;
            Bitmap scaled=Bitmap.createScaledBitmap(frame,wide,Math.max(1,Math.min(2*wide,
                    (int)((float)wide*frame.getHeight()/frame.getWidth()))),true);
            if(frame!=scaled)frame.recycle();
            frames.put(key,scaled);
            return scaled;
        } catch(RuntimeException e) { return null; }
        finally { try { reader.release(); } catch(Exception ignored) {} }
    }
    // The household service can return a valid dark placeholder with HTTP 200.
    // Only fall back to a movement image for that exact image, never by size alone.
    private static boolean placeholder(File file) {
        if(file.length()!=24100)return false;
        try(java.io.InputStream in=new java.io.FileInputStream(file)) {
            java.security.MessageDigest digest=java.security.MessageDigest.getInstance("SHA-256");
            byte[] bytes=new byte[8192];
            for(int n;(n=in.read(bytes))!=-1;)digest.update(bytes,0,n);
            return new java.math.BigInteger(1,digest.digest()).toString(16).equals(
                    "d6f623d43ad39013aac35e8c2bc7f537184bfb25983f94d1f38d1b426417e08b");
        } catch(IOException | java.security.NoSuchAlgorithmException unavailable){return false;}
    }
    private static Bitmap artwork(File file,boolean small) {
        if(file==null)return null;
        String key=file.getName()+(small?" small":"");
        int most=small?240:720;
        Bitmap cached=frames.get(key);
        if(cached!=null)return cached;
        if(placeholder(file))return null;
        BitmapFactory.Options opts=new BitmapFactory.Options();
        opts.inJustDecodeBounds=true;
        BitmapFactory.decodeFile(file.getPath(),opts);
        if(opts.outWidth<=0||opts.outHeight<=0||opts.outWidth>4096||opts.outHeight>4096)return null;
        opts.inJustDecodeBounds=false;
        opts.inSampleSize=1;
        while(opts.outWidth/opts.inSampleSize>most||opts.outHeight/opts.inSampleSize>most)
            opts.inSampleSize*=2;
        Bitmap image=BitmapFactory.decodeFile(file.getPath(),opts);
        if(image!=null)frames.put(key,image);
        return image;
    }
}
