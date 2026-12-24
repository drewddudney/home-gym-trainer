package app.homegym;

import android.content.Context;
import java.io.File;
import java.io.FileInputStream;

/** Springs and the Smart Flex curves 1 and 4 have never been lifted on the real trainer with this app. There each of them stays shut until
 *  it was tried once with somebody watching: then the word for it goes into the file, one per line. The app never writes that file. A
 *  missing file, or one with anything else in it, opens nothing. On the simulator all three are open. Any thread. */
final class ModeLock {
    static final int SPRING=1,FLEX1=2,FLEX4=4;
    static final String FILE="open-modes";
    private static final String[] WORDS={"spring","flex1","flex4"};
    static final String SHUT="Not tried on this trainer yet. Skip this set",OVER="The first spring is above your weight limit. Skip this set";
    private static volatile int opened;
    private ModeLock(){}

    /** A small file, read where a workout is planned and where the motor is opened: a new word counts from the next workout on. */
    static void read(Context c) {
        if(MotorEndpoint.here(c)==MotorEndpoint.SIMULATOR){use(SPRING|FLEX1|FLEX4);return;}
        byte[] b=new byte[65];
        int n=0;
        try(FileInputStream in=new FileInputStream(new File(c.getFilesDir(),FILE))) {
            for(int more;n<b.length && (more=in.read(b,n,b.length-n))>0;)n+=more;
            use(n==b.length?0:parse(new String(b,0,n,"UTF-8")));
        } catch(Exception none){use(0);}
    }
    static int parse(String text) {
        int all=0;
        for(String line:text.split("\n")) {
            String word=line.trim();
            int bit=0;
            for(int i=0;i<WORDS.length;i++)if(WORDS[i].equals(word))bit=1<<i;
            if(bit==0 && !word.isEmpty())return 0;
            all|=bit;
        }
        return all;
    }
    static void use(int all){opened=all;}

    static boolean open(int what,boolean simulated){return simulated || (opened&what)!=0;}
    /** 2 and 3 have been lifted. */
    static boolean curve(int n,boolean simulated) {
        return n==2 || n==3 || n==1 && open(FLEX1,simulated) || n==4 && open(FLEX4,simulated);
    }
    static boolean allows(LoadSpec s,boolean simulated) {
        return s==null || (!s.isSpring() || open(SPRING,simulated)) && (s.romMode==0 || curve(s.romMode,simulated));
    }
}
