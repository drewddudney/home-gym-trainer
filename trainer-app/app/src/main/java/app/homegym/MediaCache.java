package app.homegym;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;

/** Only completed files are visible to readers. A cache probe never waits for
 * an in-flight transfer, even for the same key. */
final class MediaCache {
    interface Download { void copy(String path,File tmp,int limit) throws IOException; }
    private static final int MB=1024*1024;
    private final File dir;
    private final Download download;
    private final HashMap<String,FutureTask<File>> pending=new HashMap<>();

    MediaCache(File dir,Download download) {
        this.dir=dir;
        this.download=download;
    }

    static List<Model.Move> opening(Model.Plan plan) {
        return window(plan,-1);
    }
    static List<Model.Move> upcoming(Model.Plan plan,int index) {
        if(index<0)return java.util.Collections.emptyList();
        return window(plan,index);
    }
    private static List<Model.Move> window(Model.Plan plan,int index) {
        List<Model.Move> result=new ArrayList<>(2);
        if(plan==null||index>=plan.moves.length)return result;
        String current=index<0?"":plan.moves[index].movementId;
        for(int i=index+1;i<plan.moves.length&&result.size()<2;i++) {
            Model.Move move=plan.moves[i];
            String id=move.movementId;
            if(!Model.Roster.identifier(id)||current.equals(id))continue;
            if(result.isEmpty()||!result.get(0).movementId.equals(id))result.add(move);
        }
        return result;
    }

    static String key(String id,boolean movie) {
        return (movie?"demo-":"660x400-")+id+(movie?".mp4":".img");
    }

    File get(String id,boolean movie,boolean allowDownload) {
        if(!Model.Roster.identifier(id))return null;
        String key=key(id,movie);
        File local=new File(dir,key);
        int limit=movie?8*MB:4*MB;
        if(hit(local,limit))return local;
        if(!allowDownload)return null;
        FutureTask<File> task;
        boolean owner;
        synchronized(pending) {
            task=pending.get(key);
            owner=task==null;
            if(owner) {
                task=new FutureTask<>(()->fetch(local,id,movie,limit));
                pending.put(key,task);
            }
        }
        try {
            if(owner)task.run();
            return task.get();
        } catch(InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch(ExecutionException e) {
            return null;
        } finally {
            if(owner)synchronized(pending){pending.remove(key);}
        }
    }

    private boolean hit(File local,int limit) {
        long bytes=local.length();
        if(bytes<1||bytes>limit||!local.isFile())return false;
        local.setLastModified(System.currentTimeMillis());
        return true;
    }

    private File fetch(File local,String id,boolean movie,int limit) {
        File tmp=null;
        try {
            if(hit(local,limit))return local; // Another writer finished before registration.
            if(!dir.isDirectory()&&!dir.mkdirs()&&!dir.isDirectory())return null;
            if(dir.getUsableSpace()<512L*MB+limit)return null;
            tmp=File.createTempFile("incoming-",".part",dir);
            String path=movie?"/local/demos/"+id:"/v6/api/assets/"+id+"?width=660&height=400";
            download.copy(path,tmp,limit);
            if(tmp.length()<1||tmp.length()>limit||!tmp.renameTo(local))return null;
            trim();
            return local;
        } catch(IOException|RuntimeException unavailable) {
            return null;
        } finally {
            if(tmp!=null)tmp.delete();
        }
    }

    private synchronized void trim() {
        File[] media=dir.listFiles((parent,name)->name.endsWith(".mp4")||name.endsWith(".img"));
        if(media==null)return;
        long bytes=0;
        for(File file:media)bytes+=file.length();
        if(bytes<320L*MB)return;
        Arrays.sort(media,(a,b)->Long.compare(a.lastModified(),b.lastModified()));
        for(File file:media) {
            long length=file.length();
            if(file.delete())bytes-=length;
            if(bytes<288L*MB)break;
        }
    }
}
