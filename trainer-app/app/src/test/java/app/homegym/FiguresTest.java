package app.homegym;

import static org.junit.Assert.*;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

/** The moving drawings: one for every movement, with a body that keeps its shape and stays on the floor. */
public class FiguresTest {
    /** In the order of the numbers in Figures. */
    private static final List<String> MUSCLES=Arrays.asList("Back","Forearms","Shoulders","Triceps","Chest","Biceps","Abs","Obliques","Quads","Glutes","Hamstrings","Calves");
    private static final int STEPS=90;

    private static JSONArray movements() throws Exception {
        for(File at=new File("").getAbsoluteFile();at!=null;at=at.getParentFile()) {
            File list=new File(at,"starter/movements.json");
            if(list.isFile())return new JSONObject(new String(Files.readAllBytes(list.toPath()),StandardCharsets.UTF_8)).getJSONArray("movements");
        }
        throw new AssertionError("starter/movements.json is not above "+new File("").getAbsolutePath());
    }
    private static Figures.Move of(JSONObject m) throws Exception {return Figures.get(m.getString("figure"),m.getString("id"));}

    @Test public void everyMovementHasItsDrawing() throws Exception {
        JSONArray all=movements();
        Set<Figures.Move> used=new HashSet<>();
        for(int i=0;i<all.length();i++) {
            JSONObject m=all.getJSONObject(i);
            String key=m.getString("key");
            assertEquals(key,m.getString("id"),Figures.id(key));
            assertNotNull(key,of(m));
            used.add(of(m));
        }
        for(String key:Figures.keys())assertTrue(key+" belongs to no movement",used.contains(Figures.get(key)));
    }
    @Test public void unknownOnesHaveNone() {
        assertNull(Figures.get("no-such-figure","no-such-id"));
        assertNull(Figures.get(null,Figures.id("sumo-squat")));
        // another figure for a movement wins over the special one it had
        assertSame(Figures.get("squat"),Figures.get("squat",Figures.id("sumo-squat")));
    }
    @Test public void theHandsHoldWhatTheListSays() throws Exception {
        List<String> gear=Arrays.asList("","Handles","StraightBar","Rope","AnkleStraps");
        JSONArray all=movements();
        for(int i=0;i<all.length();i++) {
            JSONObject m=all.getJSONObject(i);
            String key=m.getString("key"),name=m.optString("accessory");
            assertEquals(key,name,gear.get(of(m).gear));
            assertEquals(key+": a trainer without a cable",of(m).gear!=0,of(m).trainer!=0);
        }
    }
    @Test public void theMusclesThatWorkMostAreLit() throws Exception {
        JSONArray all=movements();
        for(int i=0;i<all.length();i++) {
            JSONObject m=all.getJSONObject(i),share=m.getJSONObject("muscles");
            float[] tint=of(m).tint;
            int most=0;
            for(String muscle:MUSCLES)most=Math.max(most,share.optInt(muscle));
            for(int k=0;k<tint.length;k++) {
                String muscle=MUSCLES.get(k);
                int much=share.optInt(muscle);
                if(much==most && most>2)assertEquals(m.getString("key")+" "+muscle,1,tint[k],0);
                if(tint[k]>0)assertTrue(m.getString("key")+" lights "+muscle,much>0);
            }
        }
    }

    private interface Check{void at(String name,Figures.Move m,FigureBody b,float seconds);}
    private static void always(Check c) {
        FigureBody b=new FigureBody();
        for(String key:Figures.keys()) {
            Figures.Move m=Figures.get(key);
            for(int k=0;k<STEPS;k++){float t=m.length()*k/STEPS;b.set(m,t);c.at(key+" at "+t,m,b,t);}
        }
    }
    private static float far(float[] a,float[] b){return (float)Math.sqrt((a[0]-b[0])*(a[0]-b[0])+(a[1]-b[1])*(a[1]-b[1])+(a[2]-b[2])*(a[2]-b[2]));}

    @Test public void bonesKeepTheirLength() {
        always((name,m,b,t)->{
            for(int s=0;s<2;s++) {
                assertEquals(name,FigureBody.UPPER,far(b.shoulder[s],b.elbow[s]),.002f);
                assertEquals(name,FigureBody.FORE,far(b.elbow[s],b.wrist[s]),.002f);
                assertEquals(name,FigureBody.THIGH,far(b.socket[s],b.knee[s]),.002f);
                assertEquals(name,FigureBody.SHIN,far(b.knee[s],b.ankle[s]),.002f);
                assertEquals(name,FigureBody.HIP,far(b.hip,b.socket[s]),.012f);
            }
            float back=0;                                  // along its curve
            float[] at=b.hip.clone(),to=new float[3];
            for(int k=1;k<=16;k++){b.spine(FigureBody.SPINE*k/16,to,null,null,null);back+=far(at,to);System.arraycopy(to,0,at,0,3);}
            assertEquals(name,FigureBody.SPINE,back,.012f);
            assertEquals(name,0,far(at,b.neck),.001f);
        });
    }
    @Test public void handsAndFeetGetWhereTheyShould() {
        always((name,m,b,t)->assertTrue(name+" misses by "+b.missed,b.missed<.005f));
    }
    @Test public void nobodySinksIntoTheFloor() {
        always((name,m,b,t)->{
            // half the thickness of each part, a little less where it is soft
            assertTrue(name+": hips "+b.hip[1],b.hip[1]>.075f);
            assertTrue(name+": neck",b.neck[1]>.03f);
            assertTrue(name+": head "+b.head[1],b.head[1]>.06f);
            for(int s=0;s<2;s++) {
                assertTrue(name+": elbow "+b.elbow[s][1],b.elbow[s][1]>.025f);
                assertTrue(name+": hand "+b.grip[s][1],b.grip[s][1]>.015f);
                assertTrue(name+": knee "+b.knee[s][1],b.knee[s][1]>.045f);
                assertTrue(name+": ankle "+b.ankle[s][1],b.ankle[s][1]>.029f);
                assertTrue(name+": foot "+b.ball[s][1],b.ball[s][1]>-.001f);
            }
        });
    }
    @Test public void nobodySinksIntoTheBench() {
        always((name,m,b,t)->{
            if(m.bench && Math.abs(b.hip[0]-m.benchX)<(m.benchAlong?m.benchHalf:.145f))
                assertTrue(name+": hips "+b.hip[1],b.hip[1]>Figures.BENCH+.07f);
        });
    }
    @Test public void whatStandsStays() {
        for(String key:Figures.keys()) {
            Figures.Move m=Figures.get(key);
            FigureBody b=new FigureBody();
            b.set(m,0);
            float[][] foot={b.ball[0].clone(),b.ball[1].clone()};
            float[] knee=b.knee[m.pinSide].clone();
            for(int s=0;s<2;s++) {
                boolean planted=m.leg[s]==Figures.PLACE;
                for(float[] p:m.poses)for(int i=0;i<3;i++)planted&=p[Figures.LEG+6*s+i]==m.poses[0][Figures.LEG+6*s+i];
                if(planted)for(int k=0;k<STEPS;k++){b.set(m,m.length()*k/STEPS);assertEquals(key+" slides",0,far(foot[s],b.ball[s]),.001f);}
            }
            if(m.pin==Figures.KNEES)for(int k=0;k<STEPS;k++){b.set(m,m.length()*k/STEPS);assertEquals(key+" slides on the knee",0,far(knee,b.knee[m.pinSide]),.002f);}
        }
    }
    @Test public void nothingJumps() {
        FigureBody b=new FigureBody(),was=new FigureBody();
        for(String key:Figures.keys()) {
            Figures.Move m=Figures.get(key);
            for(float t=0;t<m.length();t+=1/30f) {
                was.set(m,t);b.set(m,t+1/30f);
                for(int s=0;s<2;s++) {
                    float most=Math.max(Math.max(far(was.elbow[s],b.elbow[s]),far(was.grip[s],b.grip[s])),Math.max(far(was.knee[s],b.knee[s]),far(was.ankle[s],b.ankle[s])));
                    assertTrue(key+" at "+t+" jumps "+most,most<.16f);
                }
            }
            assertTrue(key+": a repetition of "+m.length()+" s",m.length()>1.2f && m.length()<8);
        }
    }
    @Test public void theBodyIsInThePictureAtEverySize() {
        int[][] sizes={{108,192},{192,108},{300,300},{1080,1200},{900,240}};
        FigureBody b=new FigureBody();
        for(String key:Figures.keys())for(int[] size:sizes) {
            Figures.Move m=Figures.get(key);
            for(int k=0;k<24;k++) {
                b.draw(m,m.length()*k/24,size[0],size[1]);
                String name=key+" in "+size[0]+"x"+size[1];
                assertTrue(name+" is empty",b.rows>100);
                assertTrue(name+" has "+b.rows+" rows",b.rows<FigureBody.MOST-20);
                for(int n=0;n<b.rows*FigureBody.ACROSS;n++) {
                    float x=b.xy[2*n],y=b.xy[2*n+1];
                    assertFalse(name,Float.isNaN(x) || Float.isNaN(y) || Float.isInfinite(x) || Float.isInfinite(y));
                    if(b.ink[n]>>>24<255)continue;         // soft shadows may leave it
                    assertTrue(name+": y "+y,y>=0 && y<=size[1]);
                    // only some of the panel may be outside, and the panel is dark
                    if((b.ink[n]&255)>120)assertTrue(name+": x "+x,x>=0 && x<=size[0]);
                }
            }
        }
    }
    @Test public void readsTheListOfTheApp() throws Exception {
        assertEquals("curl",MoveFigure.read("{\"version\":1,\"figures\":{\"a\":\"curl\",\"b\":\"squat\"}}").get("a"));
        assertNull(MoveFigure.read("{\"version\":1,\"figures\":{}}").get("a"));
    }
}
