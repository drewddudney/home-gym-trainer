package app.homegym;

import org.junit.Test;
import java.util.ArrayList;
import java.util.List;
import static org.junit.Assert.*;

public class ArmingTest {
    /** Every message at every level and cap against the table of the plan. */
    @Test public void everyMessageAtEveryLevel() {
        List<MotorMessages.Message> info=new ArrayList<>(),quiet=new ArrayList<>(),loads=new ArrayList<>();
        for(int c=3;c<=9;c++)info.add(MotorMessages.info(c));
        for(int f=1;f<=13;f++)info.add(MotorMessages.feature(f));
        quiet.add(MotorMessages.RACK);quiet.add(MotorMessages.END_SET);quiet.add(MotorMessages.tilt(true));quiet.add(MotorMessages.tilt(false));
        quiet.add(MotorMessages.TIMED_OFF_DISABLED);
        quiet.add(MotorMessages.search(true,true,false,false));quiet.add(MotorMessages.search(false,false,true,false));quiet.add(MotorMessages.SEARCH_END);
        quiet.add(MotorMessages.unlink(4711,300,3));
        for(int bits=0;bits<32;bits++)
            quiet.add(MotorMessages.reps(new RepRules((bits&1)!=0,(bits&2)!=0,(bits&4)!=0,(bits&8)!=0,(bits&16)!=0,false,0)));
        quiet.add(MotorMessages.reps(RepRules.REST));
        int[] spotters={LoadSpec.SPOT_OFF,LoadSpec.BURNOUT,LoadSpec.SPOTTER,LoadSpec.DROP};
        for(int base=50;base<=1000;base+=5)for(int spotter:spotters) {
            loads.add(MotorMessages.profile(new LoadSpec(base,0,0,0,spotter)));
            if(base<=700)for(int mode=0;mode<=4;mode++)loads.add(MotorMessages.profile(new LoadSpec(base,0,base/20*5,mode,spotter)));
            if(base<=700)loads.add(MotorMessages.profile(new LoadSpec(base,base/20*5,0,0,spotter)));
        }
        int checked=0;
        for(Arming.Level level:Arming.Level.values())for(int cap:new int[]{0,50,55,100,300,1000}) {
            boolean watch=level==Arming.Level.WATCH,full=level==Arming.Level.FULL;
            for(MotorMessages.Message m:info){assertTrue(Arming.permits(level,cap,m));checked++;}
            for(MotorMessages.Message m:quiet){assertEquals(m.json,!watch,Arming.permits(level,cap,m));checked++;}
            assertEquals(full && cap>=50,Arming.permits(level,cap,MotorMessages.ENGAGE));checked++;
            for(MotorMessages.Message m:loads) {
                boolean five=m.spec.base==50 && m.spec.ecc==0 && m.spec.rom==0;
                boolean may=!watch && (five || (full && m.spec.peak()<=cap));
                assertEquals(level+" "+cap+" "+m.json,may,Arming.permits(level,cap,m));checked++;
            }
        }
        assertTrue(checked>50000);
    }
}
