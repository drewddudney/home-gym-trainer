package app.homegym;

/** From a suggested weight to a complete setting, and back. Pounds per arm in, tenths per arm out.
 *  The board adds weight on top of the base, so the base goes down until the whole set is as hard as suggested. */
final class WeightRule {
    private WeightRule(){}
    /** The timed rows of a plan count as this many reps. */
    static int repsFor(int goal,int seconds){return goal>0?goal:(int)Math.round(seconds/3.5);}

    /** How much of the added weight counts. Eccentric starts at rep 2, chains and flex at rep 3. reps 0 = open set: nothing counts. */
    private static double down(int reps){return reps<1?0:.25*(reps-1)/reps;}
    private static double range(int reps){return reps<1?0:.35*Math.max(reps-2,0)/reps;}

    /** The effective weight in pounds per arm. Of a spring its level, here and in everything below: the dial counts levels then. */
    static double total(LoadSpec s,int reps){return s.isSpring()?s.level:s.base/10.0+down(reps)*s.ecc/10+range(reps)*s.rom/10;}

    /** totalLb <= 0 means no history: 5 lb. Never above cap (tenths per arm, everything added). */
    static LoadSpec spec(double totalLb,int reps,Modes m,boolean bar,int cap) {
        if(m.spring>0)return Springs.spec(totalLb,m,cap);
        double top=top(cap),unit=bar?.5:1,rom=m.chains+m.flex,all=1+rom+m.ecc;
        double want=totalLb>0 && !Double.isInfinite(totalLb)?totalLb:5;
        double base=Math.max(want/(1+down(reps)*m.ecc+range(reps)*rom),5);
        double most=Math.max(Math.min(Math.rint(top/all/unit),Math.floor(top/unit))*unit,5);
        base=Math.min(Math.max(Math.rint(Math.min(base,top/all)/unit)*unit,5),most);
        LoadSpec best=null;
        double miss=0;
        for(int i=-1;i<=1;i++) {
            double b=base+i*unit;
            if(b<5 || b>most)continue;
            LoadSpec s=at((int)Math.round(b*10),m,bar,cap);
            double d=Math.abs(total(s,reps)-want);
            if(best==null || d<miss-1e-9){best=s;miss=d;}
        }
        return best;
    }

    /** One click on the dial is one pound per arm, or half a pound per arm for the bar. The shares stay as planned. */
    static LoadSpec step(LoadSpec s,Modes m,boolean bar,int steps,int cap){return at(s.dial()+steps*(bar?5:10),m,bar,cap);}

    /** The setting with this base and the planned shares on top, trimmed to the cap. */
    static LoadSpec at(int base,Modes m,boolean bar,int cap) {
        if(m.spring>0)return Springs.spec(base/10.,m,cap);
        int unit=bar?5:10,top=(int)Math.round(top(cap)*10)/unit*unit;
        int b=Math.min(Math.max((int)Math.rint(base/(double)unit)*unit,LoadSpec.MIN),top);
        double share=m.chains+m.flex,room=top-b;
        double fit=b*(share+m.ecc)>room?room/(b*(share+m.ecc)):1;
        int rom=added(b*share*fit,unit),ecc=added(b*m.ecc*fit,unit);
        int over=(int)Math.max(rom+ecc-room,0);
        if(over>0) {                                    // the smaller part gives way first
            if(ecc<=rom){int cut=Math.min(over,ecc);ecc-=cut;rom-=over-cut;}
            else {int cut=Math.min(over,rom);rom-=cut;ecc-=over-cut;}
        }
        return new LoadSpec(b,ecc,rom,rom>0 && m.flex>0?m.curve:0,m.spotter);
    }
    /** Half up, and never nothing where something was asked. */
    private static int added(double tenths,int unit) {
        return tenths<=0?0:Math.max((int)Math.floor(tenths/unit+.5+1e-9),1)*unit;
    }
    private static double top(int cap){return Math.min(Math.max(cap,LoadSpec.MIN),LoadSpec.MAX)/10.0;}
}
