package app.homegym;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.IntSupplier;
import java.util.function.LongUnaryOperator;

/** A fictional watch with representative search, retry and recovery intervals. */
final class WatchModel {
    enum Status {IDLE,SEARCHING,CONNECTING,CONNECTED}
    static final int AGAIN_MS=500,ALTERNATIVE_MS=1500,FIRST_MS=4000,RETRY_MS=10000,SERVICE_MS=8000,HELD_MS=10000,
            RESTART_MS=20000,REBUILD_MS=45000,FIRST_REPEAT_MS=60000,LONGEST_REPEAT_MS=300000,
            NOTICED_MS=150;                       // the trainer hears of a lost link so much later than the watch
    final WatchHubTest.Air air;
    final WatchHubTest.World w;
    final String name;
    final int wearer;
    boolean at=true;                              // near the trainer
    LongUnaryOperator dies=now->-1;               // for a new link: how long it lives, -1 = for good
    IntSupplier find=()->200,connect=()->500,service=()->900;
    BooleanSupplier deaf=()->false;               // this attempt gets no answer, as one of seven did through a used advertisement
    long away,longest,awaySince;                  // without a link that can be used
    int links,cuts,tries,timeouts,rescues;

    private Status status=Status.IDLE;
    private final List<Integer> failed=new ArrayList<>();
    private final Set<Integer> seen=new HashSet<>();
    private int radio=-1,fallback=-1,taken,scan;
    private boolean scanning,restarting,linked;
    private long readyAt=-1,downSince=-1,lastStep;
    private Runnable selection,attempt,pending,end;

    WatchModel(WatchHubTest.Air air,String name,int wearer) {
        this.air=air;w=air.w;this.name=name;this.wearer=wearer;awaySince=w.now;
        air.watches.add(this);
        scan();
        tend();
    }
    boolean ready(){return status==Status.CONNECTED;}
    long awayNow(){return away+(awaySince<0?0:w.now-awaySince);}

    // ---- looking for the trainer
    private void missed(int id,long connectedFor) {
        if(connectedFor>=HELD_MS)failed.clear();
        failed.remove((Object)id);
        failed.add(id);
        if(failed.size()>3)failed.remove(0);
    }
    private int priority(int id){return failed.indexOf(id)+1;}

    // ---- the link
    private Runnable after(long ms,Runnable r){w.later(r,ms);return r;}
    private void clearSelection(){if(selection!=null)w.cancel(selection);selection=null;fallback=-1;}
    private void clearAttempt(){if(attempt!=null)w.cancel(attempt);attempt=null;if(pending!=null)w.cancel(pending);pending=null;}
    private void scan() {
        clearSelection();
        status=Status.SEARCHING;scanning=true;scan++;seen.clear();
        look();
    }
    /** An advertisement is heard once in a scan. Called when a scan begins, when one goes on air, and now and then. */
    void look() {
        int id=air.address,mine=scan;
        if(!scanning || !at || !air.onAir() || !seen.add(id))return;
        w.later(()->{if(scanning && mine==scan && at && air.onAir() && air.address==id)discovered(id);else seen.remove(id);},find.getAsInt());
    }
    private void discovered(int id) {
        if(status!=Status.SEARCHING || restarting || radio>=0)return;
        int rank=priority(id);
        if(rank==0){open(id);return;}
        if(fallback>=0 && priority(fallback)<=rank)return;
        fallback=id;
        if(selection==null)selection=after(ALTERNATIVE_MS,()->{selection=null;if(status==Status.SEARCHING && !restarting && fallback>=0)open(fallback);});
    }
    private void open(int id) {
        clearSelection();clearAttempt();
        scanning=false;radio=id;status=Status.CONNECTING;tries++;
        boolean none=deaf.getAsBoolean();
        attempt=after(failed.contains(id)?RETRY_MS:FIRST_MS,()->{timeouts++;missed(id,0);cancelAndScan();});
        if(!none)request(id,connect.getAsInt());
    }
    private void request(int id,long ms) {
        pending=after(ms,()->{
            if(!at || !air.onAir() || air.address!=id){request(id,200);return;}
            clearAttempt();
            links++;linked=true;
            long life=dies.applyAsLong(w.now);
            air.link(name);
            air.ended.put(name,()->ended(id));
            if(!linked)return;
            if(life>=0)end=after(life,()->{air.ended.remove(name);w.later(()->air.drop(name,8),NOTICED_MS);ended(id);});
            attempt=after(SERVICE_MS,()->{timeouts++;missed(id,0);cancelAndScan();});
            pending=after(service.getAsInt(),()->{
                clearAttempt();
                status=Status.CONNECTED;readyAt=w.now;
                if(awaySince>=0){away+=w.now-awaySince;longest=Math.max(longest,w.now-awaySince);awaySince=-1;}
                air.greet(name,wearer);
                beat();
            });
        });
    }
    private void beat(){long mine=readyAt;air.write(name,WatchPackets.HEART_IN,1,wearer,100+wearer);w.later(()->{if(ready() && readyAt==mine && air.up.containsKey(name))beat();},1000);}
    private void ended(int id) {
        if(end!=null)w.cancel(end);
        end=null;linked=false;
        if(status==Status.CONNECTED){cuts++;awaySince=w.now;}
        lost(id);
    }
    private void lost(int id) {
        clearAttempt();
        if(!restarting)missed(id,readyAt<0?0:w.now-readyAt);
        radio=-1;readyAt=-1;status=Status.IDLE;
        if(restarting){restarting=false;scan();return;}
        w.later(()->{if(radio<0 && !restarting && !scanning)scan();},AGAIN_MS);
    }
    private void cancelAndScan() {
        clearSelection();clearAttempt();
        scanning=false;
        if(radio<0){scan();return;}
        int id=radio;
        restarting=true;status=Status.SEARCHING;
        if(linked)air.drop(name,19);else w.later(()->{if(restarting)lost(id);},60);
    }
    private void rebuild() {
        clearSelection();clearAttempt();
        scanning=restarting=false;radio=-1;status=Status.IDLE;
        if(end!=null)w.cancel(end);
        end=null;                                 // the old manager's callbacks are not heard any more
        if(linked){air.ended.remove(name);linked=false;air.drop(name,19);}
        w.later(()->{if(radio<0 && !scanning)scan();},100);
    }

    // ---- LinkRescue, once a second during a lift
    private void tend() {
        w.later(this::tend,1000);
        look();
        if(ready()){downSince=-1;taken=0;return;}
        if(downSince<0){downSince=w.now;return;}
        long down=w.now-downSince,wait=taken<2?0:Math.min(LONGEST_REPEAT_MS,(long)FIRST_REPEAT_MS<<Math.min(taken-2,4));
        if(taken==0?down<RESTART_MS:taken==1?down<REBUILD_MS:w.now-lastStep<wait)return;
        lastStep=w.now;rescues++;
        if(taken++==0) {
            if(restarting)return;
            if(radio>=0)missed(radio,0);
            cancelAndScan();
        } else rebuild();
    }
}
