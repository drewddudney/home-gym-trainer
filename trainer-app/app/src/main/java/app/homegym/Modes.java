package app.homegym;

/** What is added to the plain weight, before rounding. Shares of base, as the plan or the person asked. Immutable. */
final class Modes {
    final double ecc,chains,flex;  // 0 or .25 from a plan
    final int curve;               // catalogue romWeightMode, used only with flex
    final int spotter;             // LoadSpec.SPOT_OFF, BURNOUT, SPOTTER, DROP
    final int spring;              // 0 = weight. A spring, with nothing on top: 1 = each cable for itself, 2 = both pulled together
    Modes(double ecc,double chains,double flex,int curve,int spotter) {
        if(ecc<0 || ecc>.6 || chains<0 || chains>1 || flex<0 || flex>.6 || (flex>0 && (chains>0 || ecc>0)))
            throw new IllegalArgumentException("Modes");
        this.ecc=ecc;this.chains=chains;this.flex=flex;this.curve=curve;this.spotter=spotter;spring=0;
    }
    private Modes(int spring){ecc=chains=flex=curve=0;spotter=LoadSpec.SPOT_OFF;this.spring=spring;}
    static Modes spring(boolean together){return new Modes(together?2:1);}
}
