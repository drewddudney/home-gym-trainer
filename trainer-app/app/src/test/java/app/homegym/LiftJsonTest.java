package app.homegym;

import static org.junit.Assert.*;
import org.json.JSONObject;
import org.junit.Test;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Random;

public class LiftJsonTest {
    /** Fills every field by reflection, so a field added later and forgotten in the codec fails here. */
    static <T> T fill(T o,Random r) throws Exception {
        for(Field f:o.getClass().getDeclaredFields()) {
            if(java.lang.reflect.Modifier.isStatic(f.getModifiers()))continue;
            Class<?> c=f.getType();
            f.setAccessible(true);
            if(c==int.class)f.setInt(o,1+r.nextInt(90));
            else if(c==long.class)f.setLong(o,1+r.nextInt(1000000));
            else if(c==double.class)f.setDouble(o,(1+r.nextInt(8000))/8.0);
            else if(c==boolean.class)f.setBoolean(o,true);
            else if(c==String.class)f.set(o,"s"+r.nextInt(99));
            else if(c==float[].class)f.set(o,new float[]{1.5f,2f,-3.1f});
            else if(c.isEnum())f.set(o,c.getEnumConstants()[1]);
        }
        return o;
    }
    static void same(Object a,Object b) throws Exception {
        for(Field f:a.getClass().getDeclaredFields()) {
            if(java.lang.reflect.Modifier.isStatic(f.getModifiers()))continue;
            f.setAccessible(true);
            Object x=f.get(a),y=f.get(b);
            if(x instanceof float[])assertArrayEquals(f.getName(),(float[])x,(float[])y,.001f);
            else if(x instanceof String[])assertArrayEquals(f.getName(),(String[])x,(String[])y);
            else if(x instanceof JSONObject)assertEquals(f.getName(),x.toString(),y.toString());
            else if(x instanceof Modes || x instanceof RepRules)same(x,y);
            else if(x instanceof java.util.List) {
                assertEquals(f.getName(),((java.util.List<?>)x).size(),((java.util.List<?>)y).size());
            } else assertEquals(f.getName(),x,y);
        }
    }
    static LiftTurn turn() throws Exception {
        LiftTurn t=fill(new LiftTurn(),new Random(3));
        t.rows=new String[]{"a",null};t.recipe=new JSONObject("{\"id\":\"x\",\"n\":2}");
        t.rules=new RepRules(true,true,false,true,false,true,12);
        t.planned=new Modes(.25,0,0,0,LoadSpec.BURNOUT);t.modes=new Modes(0,0,.25,3,LoadSpec.SPOTTER);
        t.spec=new LoadSpec(605,150,0,0,LoadSpec.SPOTTER);
        SetResult p=fill(new SetResult(),new Random(4));
        p.spec=t.spec;p.reps=new ArrayList<>(Collections.singletonList(fill(new RepResult(),new Random(5))));
        t.parts.add(p);
        return t;
    }
    @Test public void turnsPartsAndRepsKeepEveryField() throws Exception {
        LiftTurn t=turn();
        JSONObject saved=new JSONObject(LiftJson.turn(t).toString());
        LiftTurn back=LiftJson.turn(saved);
        same(t,back);
        same(t,LiftJson.copy(t));
        SetResult p=t.parts.get(0),q=back.parts.get(0);
        assertEquals(1,saved.getJSONArray("parts").getJSONObject(0).getInt("count"));
        assertTrue("reps are stored on their own",q.reps.isEmpty());
        q.reps=p.reps;same(p,q);
        same(p.reps.get(0),LiftJson.rep(new JSONObject(LiftJson.rep(p.reps.get(0)).toString())));
    }
    @Test public void emptyTurnAndWorkout() throws Exception {
        LiftTurn t=new LiftTurn();t.id=7;t.kind=LiftTurn.Kind.REST;t.lifter=LiftTurn.EVERYONE;t.rows=new String[]{"r"};
        same(t,LiftJson.turn(new JSONObject(LiftJson.turn(t).toString())));
        Workout w=new Workout("s",new String[]{"u","v"},new String[]{"p","q"},new String[]{"A","B"},new String[]{"1","2"},
                new JSONObject("{\"id\":\"w\"}"),"daily",123L,true);
        same(w,LiftJson.workout(new JSONObject(LiftJson.workout(w).toString())));
        assertEquals(1,LiftJson.turns(LiftJson.turns(Arrays.asList(t))).size());
    }
    @Test public void brokenReadingsDoNotLoseTheSet() throws Exception {
        RepResult r=new RepResult();r.maxPower=Double.NaN;r.work=Double.POSITIVE_INFINITY;r.tension=new float[]{Float.NaN};
        RepResult back=LiftJson.rep(new JSONObject(LiftJson.rep(r).toString()));
        assertEquals(0,back.maxPower,0);assertEquals(0,back.work,0);assertEquals(0,back.tension[0],0);
    }
}
