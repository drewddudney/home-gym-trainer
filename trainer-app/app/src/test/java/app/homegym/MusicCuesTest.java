package app.homegym;

import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public class MusicCuesTest {
    // A known 16-frame window with bytes 0..63. Also exercises signed 64-bit JSON transport.
    private static final String MARK="'-6203081553210056672'";
    private static MusicCues read(String notes) throws Exception {
        return MusicCues.read(new JSONObject("{queueMs:2250,workoutLights:{song:['Test','Example'],notes:["
                +notes+"],lyrics:[[1.5,'First'],[2,''],[4,'Last']]}}"));
    }
    @Test public void splitWindowFiresAtTheAudibleFrameAndNeverTwice() throws Exception {
        String chord="["+MARK+",'strings',37,243],["+MARK+",'drums',0,200],["+MARK+",'drums',0,202],"
                +"["+MARK+",'flute',127,109],["+MARK+",'piano',60,233],["+MARK+",'piano',64,202]";
        MusicCues score=read(chord);
        byte[] bytes=new byte[64];
        for(int i=0;i<64;i++)bytes[i]=(byte)i;
        MusicCues.Strikes queue=new MusicCues.Strikes();
        queue.scan(score,bytes,20,4399,44100,1000);
        queue.scan(score,java.util.Arrays.copyOfRange(bytes,20,64),44,4410,44100,1000);
        assertEquals(0,queue.poll(1089));
        int[] count=new int[6];
        int n;
        while((n=queue.poll(1090))!=0)count[n>>>16]++;
        assertArrayEquals(new int[]{0,2,0,1,1,1},count);
        assertEquals(0,queue.poll(1091));
        bytes[7]++;
        queue.scan(score,bytes,64,4410,44100,2000);
        assertEquals("no cue on a different sample",0,queue.poll(2090));
        bytes[7]--;
        queue.scan(score,bytes,64,4410,44100,3000);
        assertEquals("late frames do not burst onto screen",0,queue.poll(3300));
    }
    @Test public void wordsRespectQueueSilenceSeekPauseAndSongIdentity() throws Exception {
        MusicCues sheet=read("");
        JSONObject song=new JSONObject("{title:'Test',artist:'Example',live:true,hasMedia:true}");
        JSONObject more=new JSONObject("{durationMs:48000,positionMs:4250}");
        MusicNow now=MusicNow.of(song,true,more,4000,null);
        assertEquals("First",sheet.lyric(now,4000));
        assertEquals("",sheet.lyric(now,4500));
        assertEquals("Last",sheet.lyric(now,6500));
        assertEquals("",sheet.lyric(now,16000));
        assertEquals("",sheet.lyric(MusicNow.of(song,false,more,4000,null),4000));
        more.put("positionMs",0);
        assertEquals("",sheet.lyric(MusicNow.of(song,true,more,4000,null),4000));
        song.put("artist","Other");
        assertEquals("",sheet.lyric(MusicNow.of(song,true,more,4000,null),8500));
        song.put("artist","EXAMPLE & Friends").put("title","Test (Album Version)");
        assertEquals("the phone names a song twice, not always alike","First",sheet.lyric(MusicNow.of(song,true,more,4000,null),8500));
        assertTrue(MusicCues.same("Viva La Vida","Viva la Vida (Live)"));assertFalse(MusicCues.same("","Clocks"));assertFalse(MusicCues.same("Yellow","Clocks"));
    }
}
