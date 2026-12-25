package app.homegym;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** The file of a new version: fetched from the home server and checked here, before anybody is asked to install it. Android and the
 *  helper check the signature once more. Not on the main thread. */
final class UpdateFile {
    static final String FILE="update.apk";
    static final String ANOTHER="Nothing was changed. The file is not the one that was announced. Try again.",
            ROOM="Nothing was changed. There is not enough room on the trainer.",
            BROKEN="Nothing was changed. The file cannot be read.",
            SIGNATURE="Nothing was changed. The file is not signed by the people who made the version you have. If you built this app yourself, build the new one too.",
            OLDER="Nothing was changed. The file is not newer than the version you have.";
    /** Why it cannot be installed: a sentence for the page. */
    static final class Refused extends Exception {Refused(String why){super(why);}}
    /** false: stop. */
    interface Go {boolean on(int percent);}
    static final class Stopped extends IOException {}
    private UpdateFile(){}

    static void clear(Context c){for(String f:new String[]{FILE,FILE+".part"})new File(c.getFilesDir(),f).delete();}

    static void fetch(Context c,UpdateNews.Offer o,Go go) throws IOException,Refused {
        clear(c);
        File folder=c.getFilesDir();
        if(folder.getUsableSpace()<200L*1024*1024+5L*o.size)throw new Refused(ROOM);      // Android and the helper keep copies
        HttpURLConnection from=PiClient.updateApp();
        try {
            if(from.getResponseCode()!=200)throw new Refused(ANOTHER);
            try(InputStream in=from.getInputStream()){copy(in,new File(folder,FILE),o,go);}
        } finally{from.disconnect();}
    }
    /** Under its name only when it is whole and the one that was announced. */
    static void copy(InputStream in,File to,UpdateNews.Offer o,Go go) throws IOException,Refused {
        File part=new File(to.getPath()+".part");
        try {
            MessageDigest sha=sha();
            int got=0;
            try(FileOutputStream out=new FileOutputStream(part)) {
                byte[] block=new byte[65536];
                for(int n;(n=in.read(block))!=-1;) {
                    got+=n;
                    if(got>o.size)throw new Refused(ANOTHER);
                    sha.update(block,0,n);
                    try{out.write(block,0,n);}catch(IOException full){throw new Refused(ROOM);}
                    if(!go.on((int)(100L*got/o.size)))throw new Stopped();
                }
                try{out.getFD().sync();}catch(IOException full){throw new Refused(ROOM);}
            }
            if(got!=o.size || !o.sha256.equals(hex(sha.digest())))throw new Refused(ANOTHER);
            if(!part.renameTo(to))throw new Refused(ROOM);
        } finally{part.delete();}
    }
    /** What is in the file, as Android reads it. */
    static void check(Context c,UpdateNews.Offer o) throws Refused {
        PackageManager pm=c.getPackageManager();
        PackageInfo file,here;
        try {
            file=pm.getPackageArchiveInfo(new File(c.getFilesDir(),FILE).getPath(),PackageManager.GET_SIGNATURES);
            here=pm.getPackageInfo(c.getPackageName(),PackageManager.GET_SIGNATURES);
        } catch(PackageManager.NameNotFoundException | RuntimeException unreadable){throw new Refused(BROKEN);}
        String why=file==null?BROKEN:problem(file.packageName.equals(here.packageName),file.versionCode,o.code,here.versionCode,same(file.signatures,here.signatures));
        if(!why.isEmpty())throw new Refused(why);
    }
    static String problem(boolean app,int code,int announced,int here,boolean signature) {
        return !app || code!=announced?ANOTHER:code<=here?OLDER:!signature?SIGNATURE:"";
    }
    /** Exactly one signature on both, and the same. */
    static boolean same(Signature[] file,Signature[] here) {
        return file!=null && here!=null && file.length==1 && here.length==1 && file[0].equals(here[0]);
    }
    private static MessageDigest sha() throws Refused {
        try{return MessageDigest.getInstance("SHA-256");}catch(NoSuchAlgorithmException impossible){throw new Refused(BROKEN);}
    }
    static String hex(byte[] data) {
        StringBuilder s=new StringBuilder(data.length*2);
        for(byte b:data)s.append(Integer.toHexString(256+(b&255)).substring(1));
        return s.toString();
    }
}
