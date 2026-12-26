package app.homegym;

import org.json.JSONObject;
import org.junit.Test;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import static org.junit.Assert.*;

public class VerseTest {
    private static List<String> split(String s,int room){return Verse.split(s,String::length,room);}
    @Test public void aLineThatFitsStaysWhole() {
        assertEquals(Collections.singletonList("Hold on, we are going home"),split(" Hold on,  we are going home ",30));
        assertTrue(split("  ",30).isEmpty());
    }
    @Test public void aLongLineBreaksInEvenPartsAndRatherAfterAComma() {
        assertEquals(Arrays.asList("I have been waiting,","waiting here for so long"),split("I have been waiting, waiting here for so long",30));
        List<String> three=split("one two three four five six seven eight nine ten eleven twelve thirteen",30);
        assertEquals(3,three.size());
        for(String s:three)assertTrue(s,s.length()<=30 && s.length()>=18);
        assertEquals("one two three four five six seven eight nine ten eleven twelve thirteen",String.join(" ",three));
    }
    @Test public void writingWithoutSpacesBreaksToo() {
        String s="夜の道を走るあなたと二人でどこまでも行こう";
        List<String> parts=split(s,8);
        assertEquals(s,String.join("",parts));
        for(String x:parts)assertTrue(x.length()<=8);
    }
    @Test public void thePartsFollowTheWordsNotTheSilenceAfterThem() {
        List<String> parts=Arrays.asList("I have been waiting,","waiting here for so long");
        assertEquals(0,Verse.part(parts,0,8500));
        assertEquals(0,Verse.part(parts,1700,8500));
        assertEquals(1,Verse.part(parts,2100,8500));                      // 46 letters are sung in about four seconds
        assertEquals(1,Verse.part(parts,8400,8500));
        assertEquals(1,Verse.part(parts,1000,2000));                      // the next line comes soon: faster
        assertEquals(0,Verse.part(Collections.singletonList("La"),5000,8500));
    }
    @Test public void theTintIsNearlyWhite() {
        assertEquals(0xffffffff,Verse.pale(0xffffff));
        int c=Verse.pale(0x7a2bd6);
        for(int s=0;s<24;s+=8)assertTrue((c>>s&255)>=178);
    }
    @Test public void aLineKnowsItsPlaceAndComesEarly() throws Exception {
        MusicCues sheet=MusicCues.read(new JSONObject("{queueMs:0,workoutLights:{song:['Test','Example'],lyrics:[[1,'First'],[3,'♪'],[5,'Last']]}}"));
        JSONObject song=new JSONObject("{title:'Test',artist:'Example',live:true,hasMedia:true}");
        MusicNow now=MusicNow.of(song,true,new JSONObject("{durationMs:48000,positionMs:0}"),1,null);
        long zero=1+MusicOutput.CUSHION_MS;                               // here the song begins to sound
        assertNull(sheet.line(now,zero+900,0));
        MusicCues.Line line=sheet.line(now,zero+900,260);
        assertEquals("First",line.text);
        assertEquals(160,line.gone());
        assertEquals(2000,line.length);
        assertNull("music without words",sheet.line(now,zero+3500,0));
        assertEquals(8500,sheet.line(now,zero+5100,0).length);
        assertNull(sheet.line(now,zero+13600,0));
    }
}
