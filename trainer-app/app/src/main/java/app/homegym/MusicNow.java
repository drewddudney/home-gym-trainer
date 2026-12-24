package app.homegym;

import android.graphics.Bitmap;
import org.json.JSONObject;

/** What the music card and the watches show. Immutable. */
final class MusicNow {
    /** reachable: the AirPlay service answers. phone: a phone is connected. */
    final boolean reachable,phone,playing;
    final String title,artist,album;
    final long lengthMs;                       // 0 = unknown
    private final long positionMs,atMs;        // atMs: System.nanoTime()/1e6
    final Bitmap cover;
    static final MusicNow NOTHING=new MusicNow(false,false,false,"","","",0,0,0,null);

    private MusicNow(boolean reachable,boolean phone,boolean playing,String title,String artist,String album,
                     long positionMs,long lengthMs,long atMs,Bitmap cover) {
        this.reachable=reachable;this.phone=phone;this.playing=playing;this.title=title;this.artist=artist;this.album=album;
        this.positionMs=positionMs;this.lengthMs=lengthMs;this.atMs=atMs;this.cover=cover;
    }
    static MusicNow of(JSONObject state,boolean playing,JSONObject extras,long extrasAt,Bitmap cover) {
        if(state==null)return NOTHING;
        boolean phone=state.optBoolean("hasMedia") && state.optBoolean("live");
        if(!phone)return new MusicNow(true,false,false,"","","",0,0,0,null);
        long length=extras==null?0:Math.max(0,extras.optLong("durationMs"));
        return new MusicNow(true,true,playing,state.optString("title"),state.optString("artist"),state.optString("album"),
                extras==null?0:Math.max(0,extras.optLong("positionMs")),length,extrasAt,cover);
    }
    long positionMs(long now) {
        long at=positionMs+(playing && atMs>0?Math.max(0,now-atMs):0);
        return lengthMs>0?Math.min(at,lengthMs):at;
    }
    String headline() {
        return !reachable?"Music is unavailable":!phone?"Ready for AirPlay":title.isEmpty()?"AirPlay":title;
    }
    String detail() {
        if(!reachable)return "The AirPlay service does not answer";
        if(!phone)return "Choose this trainer on your phone";
        return artist.isEmpty() || album.isEmpty() || album.equals(artist)?artist+(artist.isEmpty()?album:""):artist+"  ·  "+album;
    }
    static String clock(long ms) {
        long s=Math.max(0,ms/1000);
        return s/60+(s%60<10?":0":":")+s%60;
    }
}
