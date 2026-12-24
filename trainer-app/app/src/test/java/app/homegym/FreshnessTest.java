package app.homegym;

import org.junit.Test;
import static org.junit.Assert.*;

public class FreshnessTest {
    private final Freshness f=new Freshness();

    @Test public void nothingIsAskedBesideTheFirstQuestion() {
        assertFalse(f.due(0));assertFalse(f.due(9999999));
        f.woken(9999999);assertFalse(f.due(9999999));
    }
    @Test public void aStartWithoutNetworkAsksAgainAfterFiveSecondsThenLessOften() {
        long now=20000;
        f.answer(now,false);
        for(long wait:new long[]{5000,10000,20000,40000,60000,60000,60000}) {
            assertFalse(f.due(now+wait-1));assertTrue(f.due(now+wait));
            f.answer(now+=wait,false);
        }
        f.answer(now,true);
        assertFalse(f.due(now+Freshness.KEEP_MS-1));assertTrue(f.due(now+Freshness.KEEP_MS));
    }
    @Test public void aWakeAsksAtOnceWhenTheAnswerIsOlderThanAMinute() {
        f.answer(1000,true);
        f.woken(1000+Freshness.WOKEN_MS-1);assertFalse(f.due(1000+Freshness.WOKEN_MS-1));
        f.woken(1000+Freshness.WOKEN_MS);assertTrue(f.due(1000+Freshness.WOKEN_MS));
        f.answer(70000,true);assertFalse(f.due(70000));
    }
    @Test public void aWakeInWhichTheNetworkIsNotThereYetTriesAgainSoon() {
        f.answer(1000,true);
        long night=9*3600000L;
        f.woken(night);assertTrue(f.due(night));
        f.answer(night+2000,false);
        assertFalse(f.due(night+6999));assertTrue(f.due(night+7000));
        for(int i=0;i<9;i++)f.answer(night+7000,false);
        f.woken(2*night);assertTrue(f.due(2*night));
        f.answer(2*night,false);assertTrue(f.due(2*night+10000));
    }
}
