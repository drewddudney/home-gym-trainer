package app.homegym;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URL;
import java.util.List;
import java.util.Map;

/** Keep an entire save, including the last read, on one kind of store.
 * A preflight alone cannot fence the router changing halfway through a save. */
final class HouseholdRoute {
    private static final String PREFIX="/local/homegym/v1";
    private static final String COMBINED="/local/homegym/v2";
    private static final String POWERED="/local/homegym/v3";
    private static final String STORE=HouseholdEndpoint.STORE;
    static final class Unavailable extends IOException {
        Unavailable(){super("Household recording service unavailable");}
    }
    private static final ThreadLocal<String> recording=new ThreadLocal<>();

    private static final ThreadLocal<Snapshot> current=new ThreadLocal<>();

    // Optional reads may tolerate missing data. A response from the fallback anywhere
    // in the sequence must still invalidate the entire replacement of the disk copy.
    static final class Snapshot implements AutoCloseable {
        private boolean mixed,incomplete,tracking;
        void trackCatalogue(){tracking=primary;}
        private String catalogue;
        String stamp(){return primary && !mixed && !incomplete?catalogue:null;}
        private final boolean primary;
        Snapshot(boolean primary){
            this.primary=primary;
            if(current.get()!=null || scoped())throw new IllegalStateException();
            current.set(this);
        }
        void requireIntact() throws IOException {
            if(mixed)throw new IOException("Household route changed during refresh");
        }
        @Override public void close(){current.remove();}
    }
    static void identify(HttpURLConnection c){
        Snapshot s=current.get();
        if(s!=null) {
            c.setRequestProperty("X-HomeGym-Snapshot","v1");
            if(s.tracking)c.setRequestProperty(CATALOGUE,"v1");
        }
    }

    private static final String CATALOGUE="X-HomeGym-Catalogue";
    // Only authenticated identity reads can vouch for the catalogue. Missing or
    // contradictory headers disable reuse without breaking an older server.
    static void response(String path,HttpURLConnection c) {
        Snapshot s=current.get();
        if(s==null || !s.tracking)return;
        String value=c.getHeaderField(CATALOGUE);
        if(!"/v6/api/users/userinfo".equals(path)) {
            if(value!=null)s.incomplete=true;
        } else if(value==null || !Household.DIGEST.matcher(value).matches() || !single(c.getHeaderFields(),CATALOGUE,value)
                || s.catalogue!=null && !value.equals(s.catalogue))s.incomplete=true;
        else s.catalogue=value;
    }
    static void incomplete() {
        Snapshot s=current.get();
        if(s!=null)s.incomplete=true;
    }

    static boolean authoritative() throws IOException {
        URL url=new URL(HouseholdEndpoint.BASE+(scoped()?recording.get():PREFIX)+"/generate_204");
        HttpURLConnection c=(HttpURLConnection)url.openConnection(Proxy.NO_PROXY);
        try {
            c.setConnectTimeout(1800);
            c.setReadTimeout(3000);
            c.setUseCaches(false);
            c.setInstanceFollowRedirects(false);
            return c.getResponseCode()==204 && matches(c.getHeaderFields(),STORE);
        } finally { c.disconnect(); }
    }

    static boolean matches(Map<String,List<String>> headers,String expected) {
        return single(headers,"X-HomeGym-Store",expected);
    }
    private static boolean single(Map<String,List<String>> headers,String name,String expected) {
        int count=0;
        for(Map.Entry<String,List<String>> field:headers.entrySet()) {
            if(!name.equalsIgnoreCase(field.getKey()))continue;
            if(field.getValue()==null || field.getValue().size()!=1 ||
                    !expected.equals(field.getValue().get(0)))return false;
            count++;
        }
        return count==1;
    }

    static boolean scoped(){return recording.get()!=null;}

    static String version(Model.Record r) {
        // Freeze the entire transaction (including both partners) to the capabilities
        // required by the recorded sets. A v1 server must never see a combined upload.
        for(Model.Entry e:r.entries)if(r.plan.moves[e.move].perSide)return COMBINED;
        return PREFIX;
    }

    static String path(String path) {
        return scoped()?recording.get()+path:path;
    }

    static void validate(HttpURLConnection c) throws IOException {
        Snapshot snapshot=current.get();
        if(snapshot!=null && (snapshot.primary?!matches(c.getHeaderFields(),STORE):
                c.getHeaderField("X-HomeGym-Store")!=null)){
            snapshot.mixed=true;
            snapshot.requireIntact();
        }
        if(scoped() && !matches(c.getHeaderFields(),STORE))
            throw new Unavailable();
    }

    static void addProfile(String id,String name,String color) throws Exception {
        if(recording.get()!=null || current.get()!=null)throw new IllegalStateException("Overlapping request");
        recording.set(PREFIX);
        try {
            if(!authoritative())throw new Unavailable();
            PiClient.addProfile(id,name,color);
        } finally {recording.remove();}
    }

    interface Work {void run() throws Exception;}
    /** Sets measured with weight. Only a server that knows them answers here; every other one leaves them in our queue. */
    static void powered(Work work) throws Exception {
        if(recording.get()!=null || current.get()!=null)throw new IllegalStateException("Overlapping recording");
        recording.set(POWERED);
        try {work.run();} finally { recording.remove(); }
    }

    static void write(Model.Record r) throws Exception {
        if(recording.get()!=null || current.get()!=null)throw new IllegalStateException("Overlapping recording");
        recording.set(version(r));
        try {
            RecordingSync.upload(r);
        } finally { recording.remove(); }
    }
}
