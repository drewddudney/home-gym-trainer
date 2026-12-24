package app.homegym;

import android.content.Context;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;

import java.io.File;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.UUID;

/**
 * Outstanding simulator engagement, independent of the workout save. One
 * instance per connection. First observation fixes which marker that connection
 * can resolve. Never reuse a connection's evidence on a later engagement.
 */
final class PendingUnload {
    // The app runs its writers in one process. Serialize the disk
    // comparison and removal with creation, including across Activity changes.
    private static final Object LOCK=new Object();
    private static final String PREFIX="simulator-pending-unload-";
    private final Context app;
    private final DirectorySync sync;
    private File directory, owned;
    private boolean observed, blocked;

    PendingUnload(Context app) {
        this.app=app;
        sync=PendingUnload::syncDirectory;
        blocked=!BoardLink.lab() || app==null;
    }

    interface DirectorySync {void force(File directory) throws IOException;}
    PendingUnload(File directory,DirectorySync sync) {
        app=null;
        this.directory=directory;
        this.sync=sync;
        blocked=directory==null || sync==null;
    }

    private static void syncDirectory(File directory) throws IOException {
        try {
            FileDescriptor fd=Os.open(directory.getPath(),OsConstants.O_RDONLY|OsConstants.O_NOFOLLOW,0);
            try {Os.fsync(fd);} finally {Os.close(fd);}
        } catch(ErrnoException e) {throw new IOException(e);}
    }

    // The immutable name is the entire record. A half-completed creation is
    // still pending. Failure to enumerate is never treated as an empty store.
    private File current() throws IOException {
        if(directory==null)directory=app.getNoBackupFilesDir();
        String[] names=directory.list();
        if(names==null)throw new IOException();
        File found=null;
        for(String name:names) {
            if(!name.startsWith(PREFIX))continue;
            String generation=name.substring(PREFIX.length());
            if(found!=null || !UUID.fromString(generation).toString().equals(generation))
                throw new IOException();
            found=new File(directory,name);
            if(!found.isFile() || found.length()!=0)throw new IOException();
        }
        return found;
    }

    /** Read once on connection before recovery. Subsequent reads are status only. */
    boolean pending() {
        synchronized(LOCK) {
            if(blocked)return true;
            try {
                File marker=current();
                if(!observed){observed=true;owned=marker;}
                return marker!=null;
            } catch(IOException|RuntimeException e) {blocked=true;return true;}
        }
    }

    /** The writer must complete this synchronously before sending ENGAGE. */
    boolean mark() {
        synchronized(LOCK) {
            if(blocked || owned!=null)return false;
            try {
                observed=true;
                if(current()!=null)return false;
                File marker=new File(directory,PREFIX+UUID.randomUUID());
                if(!marker.createNewFile())throw new IOException();
                try(FileOutputStream file=new FileOutputStream(marker)) {file.getFD().sync();}
                sync.force(directory);
                owned=marker;
                return true;
            } catch(IOException|RuntimeException e) {blocked=true;return false;}
        }
    }

    /** Only the exclusive writer, after consuming a new Proof for this stop. */
    boolean clearAfterRecovery() {
        synchronized(LOCK) {
            if(blocked || owned==null)return false;
            try {
                if(!owned.equals(current()))return false;
                if(!owned.delete())throw new IOException();
                try {sync.force(directory);}
                catch(IOException|RuntimeException e) {
                    // Keep recovery visible to the next connection if the
                    // filesystem could not confirm the deletion.
                    owned.createNewFile();
                    throw e;
                }
                owned=null;
                return true;
            } catch(IOException|RuntimeException e) {blocked=true;return false;}
        }
    }

    /**
     * For signed simulator motor callbacks only. BoardLink checks the source
     * and pc_test flag. This pattern has no meaning for physical resistance.
     * A successful observation consumes the proof until the next reset.
     */
    static final class Proof {
        private static final long MIN_MS=200;
        private long requested=-1, lastCheck=-1, firstReceipt, firstStamp;
        private LiveSensors.Snapshot previous;
        private int count;

        void reset(long requestMs) {
            requested=requestMs>=lastCheck?requestMs:-1;
            previous=null;
            count=0;
        }

        boolean accept(LiveSensors.Snapshot s,long now) {
            if(requested<0)return false;
            if(now<lastCheck || now<requested){requested=-1;return false;}
            lastCheck=now;
            if(s==null || !s.fresh || s.receivedMs<=requested || now<s.receivedMs
                    || now-s.receivedMs>=LiveSensors.GAP_MS || s.active || !s.racked
                    || !s.grounded || !s.linked || s.cartUnlocked || s.mode!=10
                    || s.leftIn!=0 || s.rightIn!=0 || s.motorIn!=0 || s.speedIps!=0
                    || s.totalLb!=5 || s.tensionLb!=0) {
                previous=null;
                count=0;
                return false;
            }
            if(previous!=null && (s.timestampMs<=previous.timestampMs || s.receivedMs<=previous.receivedMs
                    || s.samples<=previous.samples)) {
                count=0;
                return false;
            }
            if(count==0 || s.samples!=previous.samples+1 || s.baseLb!=previous.baseLb
                    || s.timestampMs-previous.timestampMs>=LiveSensors.GAP_MS
                    || s.receivedMs-previous.receivedMs>=LiveSensors.GAP_MS) {
                count=0;
                firstReceipt=s.receivedMs;
                firstStamp=s.timestampMs;
            }
            previous=s;
            if(++count<3 || s.receivedMs-firstReceipt<MIN_MS || s.timestampMs-firstStamp<MIN_MS)
                return false;
            requested=-1;
            return true;
        }
    }
}
