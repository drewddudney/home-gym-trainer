package app.homegym;

import android.os.SystemClock;

import org.json.JSONObject;
import org.json.JSONTokener;
import org.json.JSONException;

import java.io.*;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URL;
import java.util.Locale;

/** Fixed local router. No external hosts, redirects, arbitrary writes or persisted credentials. */
final class PiClient implements AutoCloseable {
    private static final String BASE=HouseholdEndpoint.BASE;
    private static final int MAX_JSON=16*1024*1024;
    final String uid, name, profileId, device;
    private String access, refresh;
    private static volatile long ahead=Long.MIN_VALUE;
    /** The time of the home server, from its last answer and what has passed since. 0 = not known. */
    static long serverNow(){return ahead==Long.MIN_VALUE?0:SystemClock.elapsedRealtime()+ahead;}
    int total=-1;
    boolean groupedWorkouts; // per authenticated client, only when advertised on this shelf

    // Only the one-owner catalogue pass has a long sequence of GETs. Do not
    // retain an oversized response, or pool buffers across profiles or sessions.
    private CatalogueBuffer catalogue;
    void beginCatalogue(){catalogue=new CatalogueBuffer();}

    static final class CatalogueBuffer extends ByteArrayOutputStream {
        private final byte[] block=new byte[32768];
        CatalogueBuffer(){super(32768);}
        synchronized String read(HttpURLConnection connection) throws IOException {
            reset();
            try {
                copy(connection,this,MAX_JSON,block);
                return toString("UTF-8");
            } finally {
                reset();
                if(buf.length>1024*1024)buf=new byte[32768];
            }
        }
    }

    static final class HttpError extends IOException {
        final int status;
        HttpError(int code) {super("HTTP "+code);status=code;}
    }
    static String identifier(String value) throws IOException {
        if(!Model.Roster.identifier(value))throw new IOException("Invalid local identifier");
        return value;
    }

    static JSONObject directory() throws IOException {
        return (JSONObject)json("/local/profiles",null,null,null,0,0,null);
    }

    // Only from the explicit Add Profile dialog. This is never retried by
    // the recording worker. A lost reply reuses this dialog's creation ID.
    static void addProfile(String id,String name,String color) throws Exception {
        requireRecording();
        if(!id.matches("profile-hg-[a-f0-9-]{36}") || !color.matches("#[0-9A-F]{6}")
                || name.isEmpty() || name.length()>64 || !name.equals(name.trim()))throw new IOException("Invalid profile");
        JSONObject request=new JSONObject().put("profileId",id).put("displayName",name)
                .put("color",color).put("device",HouseholdEndpoint.identity());
        JSONObject reply=object(json("/local/profiles",request,null,null,0,0,null,"POST",201,null));
        JSONObject result=reply.getJSONObject("profile");
        if(!id.equals(result.opt("id")) || !name.equals(result.opt("displayName")))
            throw new IOException("Profile response mismatch");
        verifyCreatedProfile(directory(),id,name);
    }

    static void verifyCreatedProfile(JSONObject directory,String id,String name) throws Exception {
        org.json.JSONArray users=directory.getJSONArray("profiles");
        int count=0;
        for(int i=0;i<users.length();i++) {
            JSONObject user=users.getJSONObject(i);
            boolean sameId=id.equals(user.opt("id"));
            boolean sameName=name.equalsIgnoreCase(user.getString("displayName").trim());
            if(sameId || sameName) {
                if(!sameId || !name.equals(user.opt("displayName")))throw new IOException("Profile identity changed");
                count++;
            }
        }
        if(count!=1)throw new IOException("Profile not confirmed");
    }

    PiClient(String profileId,String name) throws Exception {
        this(profileId,name,null);
    }

    static PiClient forRecording(String profileId,String expectedUid) throws Exception {
        requireRecording();
        try {return new PiClient(profileId,null,identifier(expectedUid));}
        catch(HttpError failure) {
            // A refused selection alone is not evidence of a changed household.
            // Check the same store's roster before stopping automatic retries.
            if((failure.status==401 || failure.status==404) && profileAbsent(directory(),profileId))
                throw new RecordingSync.Conflict(true);
            throw failure;
        }
    }
    static boolean profileAbsent(JSONObject directory,String wanted) throws Exception {
        org.json.JSONArray profiles=directory.getJSONArray("profiles");
        if(profiles.length()==0 || profiles.length()>32)return false;
        java.util.Set<String> ids=new java.util.HashSet<>();
        for(int i=0;i<profiles.length();i++) {
            String id=identifier(profiles.getJSONObject(i).getString("id"));
            if(!ids.add(id))return false;
        }
        return !ids.contains(identifier(wanted));
    }

    private PiClient(String profileId,String name,String expectedUid) throws Exception {
        if(Guest.is(profileId))throw new IOException("A guest is not at home here");
        this.name=name;
        this.profileId=identifier(profileId);
        device=HouseholdEndpoint.device();
        JSONObject credentials=(JSONObject)json("/local/profiles/select",new JSONObject()
                .put("profileId",profileId).put("device",HouseholdEndpoint.identity()),null,null,0,0,null);
        refresh=credentials.getString("refresh_token");
        try {
            access=credentials.getString("access_token");
            JSONObject me=(JSONObject)json("/v6/api/users/userinfo",null,access,null,0,0,null);
            uid=identifier(me.getString("id"));
            if(expectedUid!=null) {
                if(!expectedUid.equals(uid))throw new RecordingSync.Conflict(true);
                color=0;
                return;
            }
            JSONObject colors=(JSONObject)json("/local/profiles/colors",null,null,null,0,0,null);
            if(!name.equals(colors.getJSONObject("names").optString(uid)))
                throw new IOException("Profile identity changed");
            String hex=colors.getJSONObject("colors").optString(uid,"");
            color=hex.matches("#[0-9A-Fa-f]{6}")?0xff000000|Integer.parseInt(hex.substring(1),16):0;
        } catch(Exception failed) {
            close();
            throw failed;
        }
    }
    final int color;

    Object get(String path) throws IOException {return get(path,0,0);}
    Object get(String path,int limit,int offset) throws IOException {
        if(access==null)throw new IOException("Closed profile session");
        if(!path.startsWith("/v6/")&&!path.equals("/local/home/dashboard/"+uid))
            throw new IOException("Unexpected route");
        return json(path,null,access,uid,limit,offset,this);
    }

    /** For CustomSync: this person, whatever the profile is called now. */
    static PiClient owner(String profileId,String expectedUid) throws Exception {return new PiClient(profileId,null,identifier(expectedUid));}
    /** 201 = new, 200 = this very workout is there already. */
    void makeCustom(JSONObject workout) throws IOException {
        try {json("/local/companion/users/"+uid+"/custom-workouts",workout,access,uid,0,0,this,"POST",201,null);}
        catch(HttpError known){if(known.status!=200)throw known;}
    }
    void changeCustom(String id,JSONObject workout) throws IOException {json("/v6/user-workouts/"+identifier(id),workout,access,uid,0,0,this,"PUT",200,null);}
    void deleteCustom(String id) throws IOException {json("/v6/user-workouts/"+identifier(id),null,access,uid,0,0,this,"DELETE",204,null);}

    Object suggestions(JSONObject body) throws IOException {
        if(access==null)throw new IOException("Closed profile session");
        return json("/v6/api/users/"+uid+"/workout-suggested-weights",body,access,uid,0,0,this);
    }

    JSONObject timeline(JSONObject source,String partnerUid) throws IOException {
        requireRecording();
        String action=partnerUid==null?"generate?":"tandem-generate?userIds="+uid+
                "&userIds="+identifier(partnerUid)+"&";
        return object(json("/v6/api/workout-timelines/"+action+"initialTimeline=true",
                source,access,uid,0,0,this,"POST",200,null));
    }

    // Only ProgramDesk, which makes sure before each that the home server itself answers.
    private String programs() {return "/v6/api/users/"+uid+"/program-subscriptions";}
    void startProgram(String id) throws IOException,JSONException {
        json(programs(),new JSONObject().put("programId",identifier(id)),access,uid,0,0,this,"POST",200,null);
    }
    void leaveProgram(String enrollment) throws IOException {
        json(programs()+"/"+identifier(enrollment),null,access,uid,0,0,this,"DELETE",204,null);
    }

    private String activities() {return "/v6/users/"+uid+"/workout-activities";}

    private static void requireRecording() throws IOException {
        if(!HouseholdRoute.scoped())throw new IOException("Recording requires verified storage");
    }

    void createActivity(JSONObject skeleton) throws IOException {
        requireRecording();
        if(!uid.equals(skeleton.opt("userId")) || !device.equals(skeleton.opt("deviceId")))
            throw new IOException("Activity identity changed");
        json(activities(),skeleton,access,uid,0,0,this,"POST",204,null);
    }

    void saveSet(String activityId,JSONObject set) throws IOException {
        requireRecording();
        json(activities()+"/"+identifier(activityId)+"/set-activities/"+identifier(set.optString("id","")),
                set,access,uid,0,0,this,"PUT",204,null);
    }

    void finishActivity(String activityId,JSONObject completion) throws IOException {
        requireRecording();
        json(activities()+"/"+identifier(activityId)+"/complete",completion,access,uid,0,0,this,"PUT",204,null);
    }

    // Workouts lifted with weight, only through HouseholdRoute.powered.
    private String activity(String id) throws IOException {return activities()+"/"+identifier(id);}
    void saveInfo(String activityId,JSONObject info) throws IOException {
        requireRecording();
        json(activity(activityId)+"/set-activities",info,access,uid,0,0,this,"POST",204,null);
    }
    void deleteSet(String activityId,String setId) throws IOException {
        requireRecording();
        json(activity(activityId)+"/set-activities/"+identifier(setId),null,access,uid,0,0,this,"DELETE",204,null);
    }
    JSONObject readSet(String activityId,String setId) throws IOException {
        requireRecording();
        return object(json(activity(activityId)+"/set-activities/"+identifier(setId),null,access,uid,0,0,this,"GET",200,null));
    }
    /** calories, heart-rates or heart-rate-values. The last one is a list. */
    void watched(String activityId,String what,Object body) throws IOException {
        requireRecording();
        json(activity(activityId)+"/"+identifier(what),body,access,uid,0,0,this,"POST",204,null);
    }
    /** Somebody joins this running workout. After that timeline() for both makes the server keep the rest as his recipe. */
    void join(JSONObject request) throws IOException {
        requireRecording();
        json("/local/partner-join",request,access,uid,0,0,this,"POST",200,null);
    }

    JSONObject readActivity(String activityId) throws IOException {
        requireRecording();
        return object(json(activities()+"/"+identifier(activityId),null,access,uid,0,0,this,
                "GET",200,"native-local-recording"));
    }

    JSONObject priorActivity(String activityId) throws IOException {
        try {return readActivity(activityId);}
        catch(HttpError missing) {
            // Unknown UUIDs reach the backend's archival lookup, which can report unavailable.
            // Only an idempotent create with the same original UUID can proceed from here.
            if(missing.status==404 || missing.status==501)return null;
            throw missing;
        }
    }

    JSONObject readSummary(String activityId) throws IOException {
        requireRecording();
        return object(json("/v6/api/formatted/users/"+uid+"/workout-summaries/"+identifier(activityId),
                null,access,uid,0,0,this,"GET",200,"native-saved-local-recording"));
    }

    private static JSONObject object(Object value) throws IOException {
        if(!(value instanceof JSONObject))throw new IOException("Expected local recording response");
        return (JSONObject)value;
    }

    @Override public void close() {
        try {
            if(refresh!=null)json("/oauth/revoke",new JSONObject().put("token",refresh),null,null,0,0,null);
        } catch(Exception unavailable) { /* Only our ephemeral session. Never retry with another identity. */ }
        finally {access=null; refresh=null; catalogue=null;}
    }

    // Only for AccountSave, which looks afterwards whether the home server has it.
    void account(JSONObject changes) throws IOException {json("/v6/api/users/"+uid,changes,access,uid,0,0,this,"PATCH",200,null);}
    void goals(org.json.JSONArray rows) throws IOException {json("/v6/api/users/"+uid+"/goals",rows,access,uid,0,0,this,"PUT",204,null);}
    void color(String hex) throws IOException,JSONException {
        json("/local/profiles/color",new JSONObject().put("nativeUserId",uid).put("color",hex),null,null,0,0,null,"POST",200,null);
    }
    static JSONObject colors() throws IOException {return object(json("/local/profiles/colors",null,null,null,0,0,null));}

    // Only for UpdateDesk: a new version of this app that the home server has fetched. code: the one that runs here.
    static JSONObject update(int code) throws IOException {return object(json("/local/update?code="+code,null,null,null,0,0,null));}
    static void lookForUpdate() throws IOException {json("/local/update/check",null,null,null,0,0,null,"POST",200,null);}
    static HttpURLConnection updateApp() throws IOException {
        HttpURLConnection c=connection("/local/update/app");
        c.setRequestProperty("Accept-Encoding","identity");
        return c;
    }

    private static HttpURLConnection connection(String path) throws IOException {
        if(!path.matches("/[a-zA-Z0-9_?&=/%.,:+~-]+")||path.contains("..")||path.startsWith("//"))
            throw new IOException("Invalid local route");
        HttpURLConnection c=(HttpURLConnection)new URL(BASE+HouseholdRoute.path(path)).openConnection(Proxy.NO_PROXY);
        c.setInstanceFollowRedirects(false);
        c.setUseCaches(false);
        c.setConnectTimeout(2200);
        c.setReadTimeout(12000);
        return c;
    }
    private static Object json(String path,Object body,String bearer,String tag,int limit,int offset,
                               PiClient client) throws IOException {
        return json(path,body,bearer,tag,limit,offset,client,body==null?"GET":"POST",0,null);
    }
    private static Object json(String path,Object body,String bearer,String tag,int limit,int offset,
                               PiClient client,String method,int expected,String source) throws IOException {
        if(client!=null && bearer==null)throw new IOException("Closed profile session");
        HttpURLConnection c=connection(path);
        try {
            HouseholdRoute.identify(c);
            c.setRequestProperty("Accept","application/json");
            if(bearer!=null)c.setRequestProperty("Authorization","Bearer "+bearer);
            if(tag!=null)c.setRequestProperty("Request-Tag",tag);
            if(limit>0) {
                c.setRequestProperty("Pg-Limit",String.valueOf(limit));
                c.setRequestProperty("Pg-Offset",String.valueOf(offset));
            }
            c.setRequestMethod(method);
            if(body!=null) {
                byte[] bytes=body.toString().getBytes("UTF-8");
                if(expected!=0 && bytes.length>2*1024*1024)throw new IOException("Recording too large");
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type","application/json");
                c.setFixedLengthStreamingMode(bytes.length);
                try(OutputStream out=c.getOutputStream()){out.write(bytes);}
            }
            int code=c.getResponseCode();
            HouseholdRoute.validate(c);
            HouseholdRoute.response(path,c);
            long now=c.getHeaderFieldDate("Date",0);
            if(now>0)ahead=now+500-SystemClock.elapsedRealtime();      // it says whole seconds
            if(expected!=0 && code!=expected)throw new HttpError(code);
            if(source!=null && !source.equals(c.getHeaderField("X-Local-Data-Source")))
                throw new IOException("Unverified recording source");
            if(code==204)return JSONObject.NULL;
            if(code!=200 && !(code==201 && expected==201))throw new HttpError(code);
            if(client!=null && path.equals("/v6/api/explore/custom-workouts"))
                client.groupedWorkouts="v1".equals(c.getHeaderField("X-HomeGym-Details"));
            if(client!=null)client.total=c.getHeaderFieldInt("Pg-Total",-1);
            CatalogueBuffer reuse=client==null?null:client.catalogue;
            if(reuse!=null && method.equals("GET"))return new JSONTokener(reuse.read(c)).nextValue();
            ByteArrayOutputStream bytes=new ByteArrayOutputStream();
            copy(c,bytes,MAX_JSON);
            return new JSONTokener(bytes.toString("UTF-8")).nextValue();
        } catch(HttpError refused) {
            // The server answers 501 for a workout it has no details of, even when it is well.
            if(refused.status!=501 || !(path.startsWith("/v6/api/workouts/") || path.startsWith("/v6/api/program-workouts/")))
                HouseholdRoute.incomplete();
            throw refused;
        } catch(IOException | JSONException failed) {
            HouseholdRoute.incomplete();
            if(failed instanceof IOException)throw (IOException)failed;
            throw new IOException("Invalid local response");
        }
        finally {c.disconnect();}
    }

    static void download(String path,File tmp,int maxBytes) throws IOException {
        boolean demo=path.matches("/local/demos/[a-zA-Z0-9_-]{1,128}");
        boolean voice=path.matches("/local/coaching-cue-audio/[0-9a-f-]{36}[.]mp3");
        if(!demo && !voice && !path.matches("/v6/api/assets/[a-zA-Z0-9_-]{1,128}[?]width=660&height=400"))
            throw new IOException("Unknown media route");
        HttpURLConnection c=connection(path);
        try {
            c.setRequestProperty("Accept-Encoding","identity");
            int status=c.getResponseCode();
            if(status!=200)throw new HttpError(status);
            String mime=String.valueOf(c.getContentType()).toLowerCase(Locale.US).split(";")[0].trim();
            if(!(demo?"video/mp4".equals(mime):voice?"audio/mpeg".equals(mime):mime.matches("image/(png|gif|jpeg|webp)")))
                throw new IOException("Unexpected media format");
            try(OutputStream out=new BufferedOutputStream(new FileOutputStream(tmp))) {
                copy(c,out,maxBytes);
            }
        } finally {c.disconnect();}
    }
    private static void copy(HttpURLConnection c,OutputStream out,int maxBytes) throws IOException {
        copy(c,out,maxBytes,new byte[32768]);
    }
    private static void copy(HttpURLConnection c,OutputStream out,int maxBytes,byte[] buffer) throws IOException {
        int length=c.getContentLength();
        if(length>maxBytes)throw new IOException("Response too large");
        int count=0;
        try(InputStream input=c.getInputStream()) {
            for(int n;(n=input.read(buffer))!=-1;) {
                count+=n;
                if(count>maxBytes)throw new IOException("Response exceeds budget");
                out.write(buffer,0,n);
            }
        }
        if(count==0 || (length>=0 && length!=count))throw new IOException("Incomplete local response");
    }
}
