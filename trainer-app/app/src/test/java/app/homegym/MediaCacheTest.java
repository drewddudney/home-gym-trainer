package app.homegym;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class MediaCacheTest {
    @Rule public final TemporaryFolder folder=new TemporaryFolder();

    private static Model.Move move(String id) {
        return new Model.Move("Duplicate display name",2,8,10,id,"poster");
    }

    @Test public void lookAheadSkipsRepeatsMissingAndInvalidIdsAndStopsAtTwo() {
        Model.Move a=move("aa"), b=move("bb"), c=move("cc"), d=move("dd");
        Model.Plan plan=new Model.Plan("Test",a,move(""),move("../bad"),move("aa"),b,move("bb"),c,d);
        assertEquals(Arrays.asList(a,b),MediaCache.opening(plan));
        assertTrue(MediaCache.opening(new Model.Plan("No exercises")).isEmpty());
        assertEquals(Arrays.asList(b,c),MediaCache.upcoming(plan,0));
        assertEquals(Collections.singletonList(d),MediaCache.upcoming(plan,6));
        assertTrue(MediaCache.upcoming(plan,7).isEmpty());
        assertTrue(MediaCache.upcoming(plan,-1).isEmpty());
        assertTrue(MediaCache.upcoming(plan,8).isEmpty());
    }

    @Test public void stalledTransferNeverHidesLocalMediaOrExposesPartialBytes() throws Exception {
        File clip=folder.newFile("demo-BB.mp4");
        File poster=folder.newFile("660x400-BB.img");
        Files.write(clip.toPath(),new byte[]{1,2});
        Files.write(poster.toPath(),new byte[]{3,4});
        AtomicInteger transfers=new AtomicInteger();
        CountDownLatch writing=new CountDownLatch(1),finish=new CountDownLatch(1);
        MediaCache media=new MediaCache(folder.getRoot(),(path,tmp,limit)->{
            transfers.incrementAndGet();
            Files.write(tmp.toPath(),new byte[]{5});
            writing.countDown();
            try {
                if(!finish.await(10,TimeUnit.SECONDS))throw new IOException("transfer timed out");
            } catch(InterruptedException e){throw new IOException(e);}
            Files.write(tmp.toPath(),new byte[]{5,6});
        });
        ExecutorService pool=Executors.newFixedThreadPool(3);
        try {
            // Aa and BB have the same Java hash and previously shared a lock.
            Future<File> warm=pool.submit(()->media.get("Aa",true,true));
            assertTrue(writing.await(3,TimeUnit.SECONDS));
            Future<File> play=pool.submit(()->media.get("Aa",true,true));
            assertNull(pool.submit(()->media.get("Aa",true,false)).get(2,TimeUnit.SECONDS));
            assertEquals(clip,pool.submit(()->media.get("BB",true,false)).get(2,TimeUnit.SECONDS));
            assertEquals(poster,pool.submit(()->media.get("BB",false,false)).get(2,TimeUnit.SECONDS));
            finish.countDown();
            File done=warm.get(3,TimeUnit.SECONDS);
            assertNotNull(done);
            assertEquals(done,play.get(3,TimeUnit.SECONDS));
            assertArrayEquals(new byte[]{5,6},Files.readAllBytes(done.toPath()));
            assertEquals(1,transfers.get());
        } finally {
            finish.countDown();
            pool.shutdownNow();
        }
    }

    @Test public void failedWritesAreRemovedAndLaterRequestsCanRecover() throws Exception {
        AtomicInteger transfers=new AtomicInteger();
        MediaCache media=new MediaCache(folder.getRoot(),(path,tmp,limit)->{
            Files.write(tmp.toPath(),new byte[]{1});
            if(transfers.incrementAndGet()==1)throw new IOException("offline");
        });
        assertNull(media.get("../bad",true,true));
        assertNull(media.get("remote/path",false,true));
        assertNull(media.get("row",true,false));
        assertEquals(0,transfers.get());
        assertNull(media.get("row",true,true));
        assertEquals(0,folder.getRoot().list().length);
        assertNotNull(media.get("row",true,true));
        assertNotNull(media.get("row",true,true));
        assertNull(media.get("row",false,false));
        assertEquals(2,transfers.get());
    }
}
