package app.homegym;

import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** The poses of the moving drawings, worked out from the descriptions of the movements. A pose says where the hips are,
 *  how the back leans and bends, and for each arm and leg either where the hand or the foot is or how the bones point.
 *  FigureBody finds the rest with fixed bone lengths. Metres and degrees, x forward, y up, z out to the side. */
final class Figures {
    private Figures(){}

    // ---- one pose is a row of numbers
    static final int LEAN=3,BEND=4,HEAD=5,ROLL=6,TURN=7,TWIST=8,SHRUG=9,REACH=11,SIDE=13,ARM=14,LEG=26,SIZE=38;
    /** How an arm or a leg is given: a target, or the angles of its two bones; seen from the room or from the chest. */
    static final int PLACE=0,ANGLES=1,CHEST=2,FLAT=4,OPEN=8;
    static final int NONE=0,HANDLES=1,BAR=2,ROPE=3,STRAPS=4;
    static final int FRONT=1,BACK=2,LEFT=3,RIGHT=4;        // where the trainer stands, for the person
    static final int KNEES=1,SPOT=2;                       // what stays where it is
    static final int BOTH=3,ONE=1,MIDDLE=4;          // which cables
    static final int BACKM=0,FOREARMS=1,SHOULDERS=2,TRICEPS=3,CHEST_=4,BICEPS=5,ABS=6,OBLIQUES=7,QUADS=8,GLUTES=9,HAMSTRINGS=10,CALVES=11;
    static final float BENCH=.45f;
    static final int UPPERARM=0,FOREARM=2,THIGH=4,SHIN=6;  // of the near side; one more is the far side
    private static final int N=1,F=2,B=3;                  // near, far, both

    static final class Pose {
        final float[] v=new float[SIZE];
        Pose but(){Pose p=new Pose();System.arraycopy(v,0,p.v,0,SIZE);return p;}
        Pose hip(float x,float y){v[0]=x;v[1]=y;return this;}
        Pose hip(float x,float y,float z){v[0]=x;v[1]=y;v[2]=z;return this;}
        Pose lean(float a){v[LEAN]=a;return this;}
        Pose lean(float a,float bend){v[LEAN]=a;v[BEND]=bend;return this;}
        Pose head(float a){v[HEAD]=a;return this;}
        Pose roll(float a){v[ROLL]=a;return this;}
        Pose side(float a){v[SIDE]=a;return this;}
        Pose turn(float hips,float chest){v[TURN]=hips;v[TWIST]=chest;return this;}
        Pose shrug(float a){v[SHRUG]=v[SHRUG+1]=a;return this;}
        Pose reach(float n,float f){v[REACH]=n;v[REACH+1]=f;return this;}
        private Pose put(int who,int at,float... x) {
            for(int s=0;s<2;s++)if((who>>s&1)!=0)System.arraycopy(x,0,v,at+6*s,x.length);
            return this;
        }
        /** Where the grip is. */
        Pose hand(int who,float x,float y,float z){return put(who,ARM,x,y,z);}
        /** Both hands at one place, z towards the near side. */
        Pose hands(float x,float y,float z){return put(N,ARM,x,y,z+.035f).put(F,ARM,x,y,.035f-z);}
        /** Where the elbow points. */
        Pose elbow(int who,float x,float y,float z){return put(who,ARM+3,x,y,z);}
        /** Upper arm and forearm: forward from hanging, and out. */
        Pose arm(int who,float a,float out,float b,float outB){return put(who,ARM,a,out,b,outB);}
        /** The ball of a foot on the floor, toes out, knee out over the toes by flare more. */
        Pose foot(int who,float x,float z,float out){return put(who,LEG,x,0,z,0,out,0);}
        Pose foot(int who,float x,float y,float z,float heel,float out){return put(who,LEG,x,y,z,heel,out,0);}
        Pose flare(int who,float a){return put(who,LEG+5,a);}
        /** Thigh, shin and the way the toes point. */
        Pose leg(int who,float a,float out,float b,float outB,float toes){return put(who,LEG,a,out,b,outB,toes);}
    }
    static final class Move {
        final String name;
        float yaw=25,pitch=9,away=1.15f,mount,slope,long_=.42f,spread=.27f,shift,gripX,gripY,gripZ=1,barHalf,benchX,benchHalf=.55f,mat0,mat1,pinX,pinY,pinAt,breathes;
        int behind,trainer,gear,cables=BOTH,pin,pinSide=1,still=1;
        boolean bench,benchAlong=true,matAlong=true,crossed,oneSide,highBack;
        final int[] arm={ANGLES,ANGLES},leg={PLACE,PLACE};
        final float[] tint=new float[12];
        volatile FigureBody.Frame frame;
        float[][] poses;
        int[] order={0,1},via={-1,-1};
        float[] go={1.25f,1.45f},stay={.30f,.25f};
        Move(String name){this.name=name;}
        Move copy(String name) {
            Move m=new Move(name);
            m.yaw=yaw;m.pitch=pitch;m.away=away;m.mount=mount;m.slope=slope;m.long_=long_;m.spread=spread;m.shift=shift;m.gripX=gripX;m.gripY=gripY;m.gripZ=gripZ;
            m.barHalf=barHalf;m.benchX=benchX;m.benchHalf=benchHalf;m.mat0=mat0;m.mat1=mat1;m.pinX=pinX;m.pinY=pinY;m.pinAt=pinAt;m.breathes=breathes;
            m.trainer=trainer;m.gear=gear;m.cables=cables;m.pin=pin;m.still=still;m.bench=bench;m.benchAlong=benchAlong;m.matAlong=matAlong;m.crossed=crossed;m.oneSide=oneSide;m.behind=behind;m.highBack=highBack;m.pinSide=pinSide;
            for(int i=0;i<2;i++){m.arm[i]=arm[i];m.leg[i]=leg[i];}
            System.arraycopy(tint,0,m.tint,0,12);
            m.poses=poses;m.order=order;m.via=via;m.go=go;m.stay=stay;
            return m;
        }
        Move view(float yaw,float pitch){this.yaw=yaw;this.pitch=pitch;return this;}
        Move trainer(int where,float away,float mount,float slope){trainer=where;this.away=away;this.mount=mount;this.slope=slope;return this;}
        Move gear(int what,int cables){gear=what;this.cables=cables;return this;}
        Move spread(float a){spread=a;return this;}
        Move shift(float a){shift=a;return this;}
        Move grip(float x,float y,float z){gripX=x;gripY=y;gripZ=z;return this;}
        Move bench(float x,float half,boolean along){bench=true;benchX=x;benchHalf=half;benchAlong=along;return this;}
        Move mat(float from,float to){mat0=from;mat1=to;return this;}
        Move arms(int near,int far){arm[0]=near;arm[1]=far;return this;}
        Move legs(int near,int far){leg[0]=near;leg[1]=far;return this;}
        Move pin(int what,float at,float x,float y){pin=what;pinAt=at;pinX=x;pinY=y;return this;}
        Move breathes(float a){breathes=a;return this;}
        Move still(int pose){still=pose;return this;}
        /** The muscles that work most, and those that help. */
        Move main(int... m){for(int i:m)tint[i]=1;return this;}
        Move help(int... m){for(int i:m)tint[i]=.42f;return this;}
        Move tintOff(int... m){for(int i:m)tint[i]=0;return this;}
        /** Only the near arm and leg work. */
        Move oneSide(){oneSide=true;return this;}
        Move highBack(){highBack=true;return this;}
        Move bar(float half){barHalf=half;return this;}
        /** How far the arm of the trainer comes out. */
        Move reaches(float a){long_=a;return this;}
        /** These parts are always behind the trunk. The others are where they are most of the time. */
        Move behind(int... part){for(int p:part)behind|=1<<p;return this;}
        Move away(float a){away=a;return this;}
        /** The left handle on the right cable and the other way round. */
        Move cross(){crossed=true;return this;}
        Move pinNear(float x,float y){pin=KNEES;pinSide=0;pinX=x;pinY=y;return this;}
        Move acrossMat(float from,float to){matAlong=false;return mat(from,to);}
        Move poses(Pose... p){poses=new float[p.length][];for(int i=0;i<p.length;i++)poses[i]=p[i].v;return this;}
        /** Seconds there, wait, back, wait. */
        Move pace(float go,float wait,float back,float rest){this.go=new float[]{go,back};stay=new float[]{wait,rest};return this;}
        /** The way from each pose to the next passes through these. */
        Move through(int... poses){via=poses;return this;}
        /** One side, then the other: 0 1 0 2. */
        Move sides(float go,float wait,float back,float rest) {
            order=new int[]{0,1,0,2};via=new int[]{-1,-1,-1,-1};
            this.go=new float[]{go,back,go,back};stay=new float[]{wait,rest,wait,rest};
            return this;
        }
        /** Straight from one side to the other and back. */
        Move swap(float go,float wait){this.go=new float[]{go,go};stay=new float[]{wait,wait};return this;}

        float length(){float s=0;for(int i=0;i<go.length;i++)s+=go[i]+stay[i];return s;}
        /** Until the pose for a list is reached. */
        float stillAt() {
            float s=0;
            for(int i=0;i<order.length;i++){if(order[i]==still)return s-stay[(i+order.length-1)%order.length]*.5f+(s==0?length():0);s+=go[i]+stay[i];}
            return 0;
        }
        /** The numbers of this moment. Gives back how far the ribs are open. */
        float at(float seconds,float[] v) {
            float all=length(),t=seconds%all;
            if(t<0)t+=all;
            int i=0;
            while(i<go.length-1 && t>=go[i]+stay[i]){t-=go[i]+stay[i];i++;}
            float e=Math.min(1,t/go[i]);
            e=.5f-.5f*(float)Math.cos(Math.PI*e);
            float[] a=poses[order[i]],b=poses[order[(i+1)%order.length]];
            if(via[i]<0)for(int k=0;k<SIZE;k++)v[k]=a[k]+(b[k]-a[k])*e;
            else {
                float[] c=poses[via[i]];
                float wa=2*(e-.5f)*(e-1),wc=4*e*(1-e),wb=2*e*(e-.5f);
                for(int k=0;k<SIZE;k++)v[k]=a[k]*wa+c[k]*wc+b[k]*wb;
            }
            return 1+breathes*(float)Math.sin(4*Math.PI*seconds/all);
        }
    }

    private static final Map<String,Move> ALL=new HashMap<>(),OWN=new HashMap<>();
    static Move get(String key){return key==null?null:ALL.get(key);}
    /** The drawing with this name, with the things in the hands that belong to this movement. */
    static Move get(String figure,String movementId) {
        Move own=OWN.get(movementId);
        return own!=null && own==ALL.get(figure+"/"+own.name)?own:get(figure);
    }
    static java.util.Set<String> keys(){return ALL.keySet();}
    private static Move add(String name){Move m=new Move(name);ALL.put(name,m);return m;}
    /** The same drawing with other things in the hands or another stance, for one movement only. */
    private static Move like(String figure,String movement) {
        Move m=ALL.get(figure).copy(movement);
        ALL.put(figure+"/"+movement,m);
        OWN.put(id(movement),m);
        return m;
    }

    /** The id of a movement, made from its key the way starter/build.py does it. */
    static String id(String movement) {
        try {
            MessageDigest sum=MessageDigest.getInstance("SHA-1");
            UUID space=UUID.fromString("6f1c3c52-5f0e-4f0b-9a35-1d2a6f3b7c10");
            sum.update(ByteBuffer.allocate(16).putLong(space.getMostSignificantBits()).putLong(space.getLeastSignificantBits()).array());
            ByteBuffer b=ByteBuffer.wrap(sum.digest(("movement/"+movement).getBytes("UTF-8")));
            long high=b.getLong(),low=b.getLong();
            return new UUID(high&~0xf000L|0x5000L,low&~(3L<<62)|1L<<63).toString();
        } catch(java.security.GeneralSecurityException|java.io.UnsupportedEncodingException e){throw new IllegalStateException(e);}
    }

    // ---------------------------------------------------------------- poses

    private static Pose stand() {
        return new Pose().hip(0,.925f).lean(1).foot(B,.11f,.11f,8).arm(B,4,7,12,4);
    }
    private static Pose split() {
        return new Pose().hip(.03f,.86f).lean(4).foot(F,.36f,.10f,4).foot(N,-.27f,0,.11f,32,6).arm(B,4,7,12,4);
    }
    private static Pose lying(float hipX,float y) {        // on the back, head to the left
        return new Pose().hip(hipX,y+.10f).lean(-90).head(4);
    }
    private static Pose kneeling() {
        return new Pose().lean(3).leg(B,4,4,-87,2,-60);
    }

    static {
        press();
        pull();
        legs();
        core();
    }

    private static void press() {
        Pose p=lying(.30f,BENCH).foot(B,.80f,.24f,10).elbow(B,.45f,-1,.55f);
        Move m=add("lying-press").behind(UPPERARM+1).view(32,13).trainer(BACK,1.05f,.30f,0).gear(HANDLES,BOTH).spread(.36f).bench(-.09f,.56f,true)
                .arms(PLACE,PLACE).main(CHEST_).help(TRICEPS,SHOULDERS)
                .poses(p.but().hand(B,-.05f,.70f,.29f),p.but().hand(B,-.13f,1.145f,.17f));
        like("lying-press","bar-bench-press").gear(BAR,BOTH)
                .poses(p.but().hand(B,-.05f,.71f,.27f),p.but().hand(B,-.13f,1.13f,.27f));

        p=lying(.30f,BENCH).foot(B,.80f,.24f,10);
        add("lying-fly").view(58,24).trainer(BACK,1.05f,.30f,0).gear(HANDLES,BOTH).spread(.36f).bench(-.09f,.56f,true).grip(1,0,0)
                .main(CHEST_).help(SHOULDERS)
                .poses(p.but().arm(B,178,82,180,58),p.but().arm(B,178,10,180,-12));

        p=split().lean(8).elbow(B,-.5f,-.6f,.9f);
        m=add("standing-press").view(40,9).trainer(BACK,1.0f,1.15f,0).gear(HANDLES,BOTH).arms(PLACE,PLACE)
                .main(CHEST_).help(TRICEPS,SHOULDERS,ABS)
                .poses(p.but().hand(B,.22f,1.20f,.27f),p.but().hand(B,.66f,1.27f,.13f));
        like("standing-press","one-arm-press").gear(HANDLES,ONE).tintOff(SHOULDERS,ABS).help(OBLIQUES).oneSide()
                .poses(p.but().hand(B,.22f,1.20f,.27f),p.but().hand(N,.68f,1.27f,.10f).hand(F,.20f,1.20f,.27f).turn(0,-6));

        p=split().lean(8);
        add("standing-fly").view(52,10).trainer(BACK,1.0f,1.25f,0).gear(HANDLES,BOTH).grip(0,1,0).main(CHEST_).help(SHOULDERS)
                .poses(p.but().arm(B,84,74,84,52),p.but().arm(B,82,3,84,-22));

        p=stand().lean(1).elbow(B,.15f,-1,.35f);
        m=add("overhead-press").view(36,9).trainer(BACK,.95f,.30f,0).gear(HANDLES,BOTH).arms(PLACE,PLACE).main(SHOULDERS).help(TRICEPS,ABS)
                .poses(p.but().hand(B,.13f,1.44f,.27f),p.but().hand(B,.03f,1.965f,.17f).head(3));
        like("overhead-press","bar-overhead-press").gear(BAR,BOTH)
                .poses(p.but().hand(B,.17f,1.42f,.24f).elbow(B,.5f,-1,.3f),p.but().hand(B,.03f,1.95f,.24f).elbow(B,.5f,-1,.3f).head(8),
                        p.but().hand(B,.15f,1.68f,.24f).elbow(B,.5f,-1,.3f).head(-6)).through(2,2);
        Pose s=new Pose().hip(0,BENCH+.108f).lean(1).foot(B,.50f,.17f,10).elbow(B,.15f,-1,.35f);
        like("overhead-press","seated-press").tintOff(ABS).bench(0,.42f,false)
                .poses(s.but().hand(B,.13f,1.09f,.27f),s.but().hand(B,.03f,1.61f,.17f).head(3));

        p=stand().foot(B,.10f,.12f,8);
        add("lateral-raise").view(74,8).trainer(LEFT,1.0f,.30f,0).gear(HANDLES,ONE).spread(0).shift(.10f).grip(1,0,0).main(SHOULDERS).oneSide()
                .poses(p.but().arm(N,14,10,20,4).arm(F,2,9,8,5),p.but().arm(N,12,88,22,84).arm(F,2,9,8,5)).still(1);

        p=stand().arm(B,4,7,10,5);
        add("front-raise").behind(UPPERARM+1).view(24,8).trainer(BACK,.95f,.30f,0).gear(HANDLES,BOTH).main(SHOULDERS).help(CHEST_)
                .poses(p.but().lean(4),p.but().lean(2).arm(N,88,2,94,-2),p.but().lean(2).arm(F,88,2,94,-2)).sides(1.05f,.2f,1.1f,.12f);

        p=stand().lean(12).head(6);
        add("pressdown").behind(FOREARM+1).view(-22,8).trainer(FRONT,.95f,1.82f,-20).gear(ROPE,MIDDLE).main(TRICEPS)
                .poses(p.but().arm(B,2,8,108,-14),p.but().arm(B,-2,8,10,5));

        p=split().lean(14).head(4);
        add("overhead-extension").view(20,8).trainer(BACK,.95f,.32f,0).gear(ROPE,MIDDLE).main(TRICEPS).help(ABS)
                .poses(p.but().arm(B,168,8,292,-14),p.but().arm(B,166,8,172,2));

        p=lying(.30f,BENCH).foot(B,.80f,.24f,10);
        add("lying-extension").view(24,11).trainer(BACK,1.12f,.30f,0).gear(BAR,BOTH).spread(.36f).bench(-.09f,.56f,true).main(TRICEPS)
                .poses(p.but().arm(B,188,2,186,2),p.but().arm(B,192,2,302,2)).still(1).pace(1.3f,.2f,1.25f,.3f);

        add("push-up").view(18,10).mat(-1.12f,.72f).arms(FLAT|OPEN,FLAT|OPEN).main(CHEST_).help(TRICEPS,ABS)
                .poses(plank(.57f,-1.02f).hand(B,.20f,.028f,.22f).elbow(B,-1,.35f,.75f),plank(.225f,-1.02f).hand(B,.20f,.028f,.22f).elbow(B,-1,.35f,.75f));
    }
    /** Toes on the floor at ballX and one straight line up to shoulders at this height. */
    private static Pose plank(float shoulderY,float ballX) {
        double heel=Math.toRadians(74),ax=ballX-.125*Math.cos(heel)+.08*Math.sin(heel),ay=.125*Math.sin(heel)+.08*Math.cos(heel);
        double tilt=Math.asin((shoulderY-ay)/(.8592+.452));
        return new Pose().hip((float)(ax+.8592*Math.cos(tilt)),(float)(ay+.8592*Math.sin(tilt))).lean((float)(90-Math.toDegrees(tilt))).head(-14)
                .foot(B,ballX,0,.09f,74,0);
    }

    private static void pull() {
        Pose p=new Pose().hip(-.02f,.108f).lean(2).foot(B,.84f,.165f,.13f,-72,6).elbow(B,-.7f,-1,.25f);
        add("seated-row").behind(UPPERARM+1,FOREARM+1).view(-32,12).trainer(FRONT,1.35f,.34f,0).gear(HANDLES,BOTH).grip(0,1,0).arms(PLACE,PLACE).main(BACKM).help(BICEPS).mat(-.35f,.92f)
                .poses(p.but().lean(8,6).hand(B,.60f,.52f,.14f).reach(.03f,.03f),p.but().lean(-3,-4).hand(B,.16f,.36f,.19f).reach(-.03f,-.03f));

        p=new Pose().hip(-.20f,.80f).lean(56,2).head(-22).foot(B,.10f,.12f,6).elbow(B,-.6f,.8f,.35f);
        Move m=add("bent-row").behind(UPPERARM+1,FOREARM+1).view(-24,9).trainer(FRONT,1.15f,.26f,0).gear(BAR,BOTH).arms(PLACE,PLACE).main(BACKM).help(BICEPS,HAMSTRINGS)
                .poses(p.but().hand(B,.26f,.46f,.23f).reach(.02f,.02f),p.but().hand(B,.08f,.80f,.23f).reach(-.03f,-.03f));
        p=new Pose().hip(-.10f,.80f).lean(46,2).head(-18).foot(F,.30f,.11f,4).foot(N,-.36f,0,.12f,30,6).hand(F,.28f,.555f,.09f).elbow(F,-.6f,-.6f,.8f).elbow(N,-.6f,.8f,.1f);
        like("bent-row","one-arm-row").tintOff(HAMSTRINGS).help(OBLIQUES).oneSide().gear(HANDLES,ONE).grip(0,1,0).arms(PLACE,PLACE|OPEN)
                .poses(p.but().hand(N,.46f,.58f,.12f).reach(.03f,0),p.but().hand(N,.03f,.84f,.19f).reach(-.03f,0));

        p=stand().hip(-.03f,.885f).elbow(B,-.7f,-1,.3f);
        add("standing-row").behind(UPPERARM+1,FOREARM+1).view(-34,9).trainer(FRONT,1.15f,1.15f,0).gear(HANDLES,BOTH).grip(0,1,0).arms(PLACE,PLACE).main(BACKM).help(BICEPS)
                .poses(p.but().lean(5).hand(B,.56f,1.18f,.14f).reach(.03f,.03f),p.but().lean(0).hand(B,.15f,1.13f,.20f).reach(-.03f,-.03f));

        p=kneeling().elbow(B,-.15f,-1,.55f);
        m=add("pulldown").behind(UPPERARM+1,FOREARM+1).view(-30,9).trainer(FRONT,1.10f,1.92f,-12).gear(BAR,BOTH).arms(PLACE,PLACE).main(BACKM).help(BICEPS).mat(-.62f,.30f)
                .legs(ANGLES,ANGLES).pin(KNEES,0,.03f,.052f)
                .poses(p.but().lean(4).hand(B,.24f,1.49f,.27f).shrug(.03f),p.but().lean(-5,-4).hand(B,.17f,1.00f,.27f).elbow(B,-.4f,-1,.45f));
        p=kneeling().lean(2).hand(B,.24f,1.49f,.20f).elbow(B,-.15f,-1,.55f).shrug(.02f);
        like("pulldown","alt-pulldown").gear(HANDLES,BOTH).help(ABS)
                .poses(p,p.but().hand(N,.13f,1.00f,.24f),p.but().hand(F,.13f,1.00f,.24f)).sides(1.05f,.2f,1.1f,.12f);

        p=stand().hip(-.10f,.89f).head(-4);
        add("straight-arm").view(-26,9).trainer(FRONT,1.12f,1.86f,-14).gear(BAR,BOTH).main(BACKM).help(TRICEPS,ABS)
                .poses(p.but().lean(26).arm(B,122,5,128,3),p.but().lean(16).arm(B,16,5,24,3));

        p=stand().hip(-.05f,.905f).elbow(B,-.25f,.15f,1);
        add("face-pull").behind(UPPERARM+1,FOREARM+1).view(-44,9).trainer(FRONT,1.15f,1.72f,0).gear(ROPE,MIDDLE).arms(PLACE,PLACE).main(SHOULDERS).help(BACKM)
                .poses(p.but().lean(4).hand(B,.52f,1.53f,.05f).elbow(B,-.2f,-.4f,1),p.but().lean(-3).hand(B,.17f,1.56f,.20f));

        p=stand().hip(-.03f,.905f).lean(3);
        add("reverse-fly").behind(UPPERARM+1,FOREARM+1).view(-50,10).trainer(FRONT,1.15f,1.30f,0).gear(HANDLES,BOTH).grip(0,1,0).main(SHOULDERS).help(BACKM).cross()
                .poses(p.but().arm(N,86,-4,88,-16).arm(F,80,-4,82,-16),p.but().arm(B,84,80,86,70));

        p=stand().elbow(B,-.1f,.6f,1);
        add("upright-row").view(38,8).trainer(FRONT,1.10f,.26f,0).gear(BAR,BOTH).arms(PLACE,PLACE).main(SHOULDERS).help(BACKM,BICEPS)
                .poses(p.but().hand(B,.15f,.79f,.15f).elbow(B,-.4f,.3f,1),p.but().hand(B,.15f,1.24f,.15f).shrug(.02f));

        p=stand().lean(3);
        add("shrug").view(-38,8).trainer(FRONT,1.10f,.26f,0).gear(BAR,BOTH).main(BACKM).help(FOREARMS).highBack()
                .poses(p.but().arm(B,10,8,14,6).shrug(-.012f),p.but().arm(B,10,8,14,6).shrug(.075f)).pace(.9f,.55f,1.1f,.35f);

        p=stand();
        m=add("curl").view(28,8).trainer(FRONT,1.10f,.26f,0).gear(HANDLES,BOTH).main(BICEPS).help(FOREARMS)
                .poses(p.but().arm(B,2,7,10,8),p.but().arm(B,8,7,142,6));
        like("curl","bar-curl").gear(BAR,BOTH).poses(p.but().arm(B,4,7,12,7),p.but().arm(B,10,7,140,7));
        like("curl","hammer-curl").gear(ROPE,MIDDLE).poses(p.but().arm(B,4,7,16,-8),p.but().arm(B,8,7,138,-10));
        like("curl","alt-curl").poses(p.but().arm(B,2,7,10,8),p.but().arm(B,2,7,10,8).arm(N,8,7,142,6),p.but().arm(B,2,7,10,8).arm(F,8,7,142,6)).sides(1.05f,.2f,1.1f,.12f);
    }

    private static void legs() {
        Pose p=new Pose().foot(B,.10f,.17f,18).flare(B,6).elbow(B,.1f,-1,.35f);
        add("goblet-squat").behind(THIGH+1).view(42,9).trainer(FRONT,1.10f,.26f,0).gear(ROPE,MIDDLE).arms(CHEST,CHEST).main(QUADS).help(GLUTES,ABS)
                .poses(p.but().hip(0,.905f).lean(3).hand(B,.23f,-.12f,.06f),p.but().hip(-.20f,.43f).lean(30,-4).head(-14).hand(B,.23f,-.12f,.06f)).pace(1.45f,.25f,1.25f,.3f);
        p=new Pose().foot(B,.06f,.42f,42).flare(B,6).arm(B,14,2,18,-9);
        like("goblet-squat","sumo-squat").view(50,10).trainer(FRONT,1.32f,.26f,0).tintOff(QUADS,ABS).main(GLUTES).help(QUADS,HAMSTRINGS).arms(ANGLES,ANGLES)
                .poses(p.but().hip(-.02f,.83f).lean(4),p.but().hip(-.09f,.52f).lean(17).head(-8).arm(B,20,2,24,-9)).pace(1.45f,.25f,1.25f,.3f);

        p=new Pose().foot(B,.10f,.15f,14).flare(B,4).hand(B,.115f,.055f,-.035f).elbow(B,1,.1f,.25f);
        add("front-squat").behind(THIGH+1).bar(.40f).view(36,9).trainer(FRONT,1.12f,.26f,0).gear(BAR,BOTH).arms(CHEST,CHEST).main(QUADS).help(GLUTES,ABS)
                .poses(p.but().hip(0,.905f).lean(2),p.but().hip(-.21f,.43f).lean(27,-5).head(-12)).pace(1.45f,.25f,1.25f,.3f);

        p=new Pose().foot(F,.40f,.10f,4).foot(N,-.42f,0,.10f,42,2).arm(B,2,8,8,5);
        add("split-squat").view(18,9).trainer(FRONT,1.25f,.26f,0).gear(HANDLES,BOTH).grip(1,0,0).main(QUADS).help(GLUTES)
                .poses(p.but().hip(-.02f,.80f).lean(6),p.but().hip(-.04f,.515f).lean(8).foot(N,-.42f,0,.10f,58,2)).pace(1.4f,.2f,1.25f,.25f);
        p=stand().lean(3).foot(B,.12f,.10f,4).arm(B,4,8,8,5);
        like("split-squat","reverse-lunge").main(QUADS,GLUTES).help(HAMSTRINGS).away(1.15f)
                .poses(p.but().foot(B,.12f,0,.10f,.01f,4),p.but().hip(-.26f,.525f).lean(10).foot(F,.12f,0,.10f,.01f,4).foot(N,-.67f,0,.10f,58,2),
                        p.but().hip(-.26f,.525f).lean(10).foot(N,.12f,0,.10f,.01f,4).foot(F,-.67f,0,.10f,58,2),
                        p.but().hip(-.09f,.79f).lean(6).foot(F,.12f,0,.10f,.01f,4).foot(N,-.27f,.07f,.10f,36,3),
                        p.but().hip(-.09f,.79f).lean(6).foot(N,.12f,0,.10f,.01f,4).foot(F,-.27f,.07f,.10f,36,3)).sides(1.25f,.15f,1.15f,.15f).through(3,3,4,4);

        p=new Pose().foot(F,.10f,.32f,8);
        add("side-lunge").behind(FOREARM+1).view(-62,10).oneSide().trainer(LEFT,1.35f,.26f,0).gear(HANDLES,ONE).spread(0).shift(.12f).grip(1,0,0).main(GLUTES).help(QUADS)
                .poses(p.but().hip(0,.88f,.05f).lean(4).foot(N,.10f,.32f,10).arm(B,6,8,10,4),
                        p.but().hip(-.17f,.50f,.27f).lean(34).roll(6).head(-14).foot(N,.10f,.42f,14).arm(B,8,6,24,-6)).still(1).pace(1.35f,.25f,1.25f,.3f);

        p=new Pose().foot(B,.10f,.13f,8);
        add("deadlift").view(24,9).trainer(FRONT,1.12f,.22f,0).gear(BAR,BOTH).arms(PLACE,PLACE).main(HAMSTRINGS,GLUTES).help(BACKM)
                .poses(p.but().hip(-.28f,.56f).lean(56,-2).head(-22).hand(B,.17f,.30f,.24f).elbow(B,-.5f,0,1),p.but().hip(0,.915f).lean(0).hand(B,.145f,.775f,.24f).elbow(B,-1,0,.6f),
                        p.but().hip(-.22f,.76f).lean(46,-2).head(-16).hand(B,.16f,.53f,.24f).elbow(B,-1,0,.6f)).through(2,2).still(0);

        p=new Pose().foot(B,.10f,.12f,6);
        add("hinge").view(20,9).trainer(FRONT,1.12f,.22f,0).gear(BAR,BOTH).arms(PLACE,PLACE).main(HAMSTRINGS).help(GLUTES,BACKM)
                .poses(p.but().hip(0,.912f).lean(1).hand(B,.145f,.775f,.22f).elbow(B,-1,0,.6f),p.but().hip(-.26f,.835f).lean(72,-2).head(-24).hand(B,.17f,.47f,.22f).elbow(B,-1,0,.6f),
                        p.but().hip(-.15f,.895f).lean(40,-1).head(-14).hand(B,.17f,.65f,.22f).elbow(B,-1,0,.6f)).through(2,2).pace(1.4f,.2f,1.25f,.3f);
        p=new Pose().foot(B,.10f,.19f,12);
        like("hinge","pull-through").trainer(BACK,1.12f,.22f,0).gear(ROPE,MIDDLE).tintOff(HAMSTRINGS,BACKM).main(GLUTES).help(HAMSTRINGS).view(28,9)
                .poses(p.but().hip(-.24f,.79f).lean(66,-2).head(-22).hand(B,-.02f,.50f,.05f).elbow(B,.2f,0,1),p.but().hip(.02f,.905f).lean(0).hand(B,.17f,.81f,.05f).elbow(B,-.6f,0,1),
                        p.but().hip(-.13f,.87f).lean(34,-2).head(-12).hand(B,.11f,.66f,.05f).elbow(B,-.2f,0,1)).through(2,2).still(0);

        p=new Pose().foot(F,.10f,.05f,2);
        add("single-leg-hinge").view(14,9).trainer(FRONT,1.25f,.22f,0).gear(HANDLES,ONE).legs(ANGLES,PLACE).spread(.2f).grip(1,0,0).main(HAMSTRINGS,GLUTES).help(ABS)
                .poses(p.but().hip(.0f,.91f,-.04f).lean(2).leg(N,6,3,-37,2,70).arm(B,4,7,10,4),p.but().hip(-.10f,.875f,-.04f).lean(74,-2).head(-22).leg(N,-78,3,-86,2,-20).arm(N,10,4,8,2).arm(F,-60,14,-52,10))
                .pace(1.45f,.25f,1.35f,.3f);

        // the shoulder blades stay on the edge of the bench
        p=new Pose().foot(B,.60f,.15f,0).elbow(B,-.2f,-.3f,1);
        add("hip-thrust").behind(UPPERARM+1,FOREARM+1).view(20,10).trainer(FRONT,1.35f,.22f,0).gear(BAR,BOTH).arms(PLACE,PLACE).bench(-.44f,.52f,false).main(GLUTES).help(HAMSTRINGS)
                .pin(SPOT,.36f,-.36f,BENCH+.095f)
                .poses(p.but().lean(-48,6).head(20).hand(B,.02f,.425f,.24f),p.but().lean(-91,2).head(34).hand(B,.03f,.683f,.24f)).pace(1.15f,.4f,1.35f,.3f);

        p=new Pose().foot(B,.56f,.14f,0).elbow(B,-.2f,-.3f,1);
        add("bridge").view(20,12).trainer(FRONT,1.30f,.22f,0).gear(BAR,BOTH).arms(PLACE,PLACE).main(GLUTES).help(HAMSTRINGS).mat(-.85f,.42f)
                .pin(SPOT,.42f,-.36f,.105f)
                .poses(p.but().lean(-90).head(4).hand(B,.07f,.26f,.24f),p.but().lean(-122,12).head(22).hand(B,.075f,.475f,.24f)).pace(1.15f,.4f,1.35f,.3f);

        p=stand().lean(1).arm(B,10,8,14,6);
        add("calf-raise").view(-30,8).trainer(FRONT,1.05f,.22f,0).gear(BAR,BOTH).main(CALVES)
                .poses(p.but().hip(.01f,.918f).foot(B,.10f,0,.11f,.01f,4),p.but().hip(.065f,1.005f).foot(B,.10f,0,.11f,44,4)).pace(.95f,.5f,1.15f,.35f);

        p=new Pose().hip(0,.115f).lean(90).head(-8).arm(B,40,40,75,-52).hand(B,.70f,.045f,.10f).elbow(B,0,0,1);
        add("leg-curl").view(-20,14).trainer(BACK,1.45f,.20f,0).gear(STRAPS,BOTH).spread(.16f).arms(PLACE|OPEN,PLACE|OPEN).legs(ANGLES,ANGLES).main(HAMSTRINGS).help(CALVES).mat(-.95f,.85f)
                .poses(p.but().leg(B,-87,3,-89,0,-62),p.but().leg(B,-90,3,-196,0,-150)).pace(1.15f,.25f,1.35f,.3f);

        p=new Pose().hip(0,BENCH+.108f).lean(-6).hand(B,-.17f,.50f,.21f).elbow(B,-1,0,.4f);
        add("leg-extension").view(26,10).trainer(BACK,.90f,.22f,0).gear(STRAPS,BOTH).arms(PLACE|OPEN,PLACE|OPEN).legs(ANGLES,ANGLES).bench(0,.42f,false).main(QUADS)
                .poses(p.but().leg(B,88,6,-8,4,78),p.but().leg(B,92,6,84,4,152));

        p=stand().hip(-.02f,.905f).foot(F,.08f,.06f,2).hand(B,.655f,1.14f,.20f).elbow(B,-.3f,-1,.4f);
        add("kickback").oneSide().view(-22,9).trainer(FRONT,.70f,.22f,0).reaches(.20f).gear(STRAPS,ONE).spread(.12f).arms(PLACE,PLACE).legs(ANGLES,PLACE).main(GLUTES).help(HAMSTRINGS)
                .poses(p.but().lean(12).leg(N,21,3,-29,2,72),p.but().lean(20).leg(N,-34,3,-44,2,22),p.but().lean(16).leg(N,-2,3,-46,2,42)).through(2,2);

        p=stand().hip(0,.915f,-.05f).foot(F,.10f,.07f,6);
        add("leg-out").view(-62,9).oneSide().trainer(LEFT,1.0f,.22f,0).gear(STRAPS,ONE).spread(0).shift(.30f).legs(ANGLES,PLACE).main(GLUTES)
                .poses(p.but().leg(N,16,0,-26,0,82).arm(N,8,24,58,-30).arm(F,4,9,14,2),p.but().roll(-5).hip(0,.915f,-.06f).leg(N,2,36,-4,38,82).arm(N,8,30,58,-30).arm(F,4,16,14,8)).still(1);

        p=new Pose().foot(B,.10f,.17f,14).flare(B,5).arm(B,10,6,16,2);
        add("squat").behind(THIGH+1).view(40,9).main(QUADS).help(GLUTES).arms(ANGLES|OPEN,ANGLES|OPEN)
                .poses(p.but().hip(0,.905f).lean(2),p.but().hip(-.21f,.42f).lean(33,-4).head(-16).arm(B,88,4,94,-3)).pace(1.45f,.25f,1.25f,.3f);

        p=stand();
        add("jumping-jack").view(82,8).legs(PLACE,PLACE).arms(ANGLES|OPEN,ANGLES|OPEN).help(CALVES,SHOULDERS)
                .poses(p.but().hip(0,.90f).foot(B,.10f,0,.08f,2,6).arm(B,4,10,14,4),p.but().hip(0,.86f).foot(B,.10f,0,.36f,2,16).arm(B,6,158,8,170),
                        p.but().hip(0,.96f).foot(B,.10f,.06f,.21f,24,10).arm(B,6,92,8,96)).through(2,2).pace(.60f,.08f,.60f,.10f);

        // a long half kneeling stance; the back knee stays on the floor
        p=new Pose().foot(F,.52f,.10f,2).hand(B,.40f,.62f,.02f).elbow(B,-1,0,.6f);
        add("hip-stretch").oneSide().view(20,9).legs(ANGLES,PLACE).arms(PLACE|OPEN,PLACE|OPEN).mat(-.62f,.72f).help(QUADS,GLUTES).pinNear(-.10f,.052f)
                .poses(p.but().lean(2).hand(B,.42f,.62f,.05f).leg(N,-4,2,-89,0,-60),p.but().lean(-7,-3).hand(B,.47f,.63f,.05f).leg(N,-36,2,-89,0,-60)).pace(1.7f,1.1f,1.5f,.4f);
    }

    private static void core() {
        Pose p=stand().foot(B,.08f,.15f,8).hip(-.02f,.89f).lean(3).elbow(B,-.4f,-1,.8f);
        add("pallof").view(48,9).trainer(LEFT,1.10f,1.15f,0).gear(HANDLES,MIDDLE).spread(0).shift(.15f).grip(0,1,0).arms(PLACE,PLACE).main(OBLIQUES).help(ABS)
                .poses(p.but().hands(.20f,1.17f,0),p.but().hands(.58f,1.20f,0));

        p=stand().foot(B,.08f,.20f,10).elbow(B,.2f,-1,.3f);
        add("chop-down").view(70,9).trainer(LEFT,1.15f,1.86f,-16).gear(HANDLES,MIDDLE).spread(0).shift(.18f).arms(PLACE,PLACE).main(OBLIQUES).help(ABS,SHOULDERS)
                .poses(p.but().hip(-.02f,.88f,-.04f).lean(2).turn(-18,-26).hands(.36f,1.58f,-.32f),
                        p.but().hip(-.05f,.80f,.06f).lean(16,8).turn(16,24).hands(.36f,.76f,.27f).foot(F,.08f,0,.20f,30,-14),
                        p.but().hip(-.04f,.85f,.01f).lean(8,4).turn(0,0).hands(.50f,1.20f,.01f).foot(F,.08f,0,.20f,12,0)).through(2,2).still(1);
        add("chop-up").view(70,9).trainer(LEFT,1.15f,.26f,0).gear(HANDLES,MIDDLE).spread(0).shift(.18f).arms(PLACE,PLACE).main(OBLIQUES).help(ABS,SHOULDERS)
                .poses(p.but().hip(-.07f,.78f,-.06f).lean(22,8).turn(-16,-24).hands(.355f,.71f,-.275f),
                        p.but().hip(-.01f,.89f,.05f).lean(0,-3).turn(20,28).hands(.34f,1.62f,.30f).foot(F,.08f,0,.20f,30,-14),
                        p.but().hip(-.04f,.86f,0).lean(10,2).turn(0,0).hands(.50f,1.18f,0).foot(F,.08f,0,.20f,12,0)).through(2,2).still(1);

        p=stand().foot(B,.08f,.18f,10).hip(-.02f,.885f).lean(3).elbow(B,0,-1,.5f).hands(.545f,-.03f,0);
        add("rotation").view(78,14).trainer(LEFT,1.20f,1.25f,0).gear(HANDLES,MIDDLE).spread(0).shift(.20f).grip(0,1,0).arms(CHEST,CHEST).main(OBLIQUES).help(ABS)
                .poses(p.but().turn(-10,-34),p.but().turn(14,42).foot(F,.08f,0,.18f,22,-6)).still(1);

        p=kneeling().hand(B,.15f,.20f,.10f).elbow(B,.7f,-.8f,.45f);
        add("kneeling-crunch").behind(UPPERARM+1).view(-16,9).trainer(FRONT,1.10f,1.86f,-14).gear(ROPE,MIDDLE).arms(CHEST,CHEST).legs(ANGLES,ANGLES).main(ABS).mat(-.60f,.55f).pin(KNEES,0,.02f,.052f).view(20,9)
                .poses(p.but().lean(10,6).head(8).leg(B,2,4,-87,2,-60),p.but().lean(26,70).head(24).leg(B,-6,4,-87,2,-60));

        p=new Pose().foot(B,-1.02f,0,.09f,74,0);
        Pose low=plank(.335f,-1.02f);
        add("plank").view(18,10).mat(-1.12f,.80f).arms(FLATDOWN,FLATDOWN).main(ABS).help(SHOULDERS).breathes(.035f)
                .poses(low.but().elbow(B,-1,-1,.1f).hand(B,.60f,.045f,.13f),raised(low).elbow(B,-1,-1,.1f).hand(B,.60f,.045f,.13f)).pace(1.5f,.2f,1.5f,.2f);

        // on the right forearm, chest to the viewer
        p=new Pose().hand(N,.325f,.045f,.44f).elbow(N,-.7f,-1,0).arm(F,6,9,14,2);
        add("side-plank").view(88,11).legs(ANGLES,ANGLES).arms(PLACE,ANGLES|CHEST|OPEN).main(OBLIQUES).help(ABS).acrossMat(-1.12f,.80f)
                .poses(p.but().hip(0,.27f,-.045f).roll(60).leg(N,0,-81.9f,0,-81.9f,88).leg(F,3,75.3f,3,75.3f,92),
                        p.but().hip(0,.359f,-.05f).roll(72).leg(N,0,-76.3f,0,-76.3f,88).leg(F,3,68,3,68,92)).pace(1.3f,1.2f,1.4f,.3f);

        p=lying(0,0).head(2);
        add("dead-bug").behind(UPPERARM+1).view(20,13).legs(ANGLES,ANGLES).arms(ANGLES|OPEN,ANGLES|OPEN).mat(-.95f,.95f).main(ABS)
                .poses(p.but().leg(B,176,3,92,3,170).arm(B,180,3,182,2),p.but().leg(B,176,3,92,3,170).arm(B,180,3,182,2).leg(F,102,3,98,3,176).arm(N,254,4,260,3),
                        p.but().leg(B,176,3,92,3,170).arm(B,180,3,182,2).leg(N,102,3,98,3,176).arm(F,254,4,260,3)).sides(1.15f,.25f,1.05f,.15f);

        p=new Pose().hip(-.24f,.49f).lean(82).head(-10).leg(B,0,2,-88,0,-60).hand(B,.20f,.028f,.18f).elbow(B,-1,.1f,.3f);
        add("bird-dog").behind(UPPERARM+1).view(20,11).legs(ANGLES,ANGLES).arms(FLAT|OPEN,FLAT|OPEN).mat(-.85f,.60f).main(ABS,BACKM).help(GLUTES)
                .poses(p,p.but().hand(N,.74f,.60f,.17f).leg(F,-88,2,-92,2,-50),p.but().hand(F,.74f,.60f,.17f).leg(N,-88,2,-92,2,-50)).sides(1.05f,.6f,1.05f,.15f);

        p=lying(0,0).foot(B,.52f,.13f,4).hand(B,.02f,.17f,.10f).elbow(B,.15f,.15f,1);
        add("crunch").behind(UPPERARM+1,FOREARM+1).view(20,12).mat(-.80f,.72f).arms(CHEST|OPEN,CHEST|OPEN).main(ABS)
                .poses(p.but().head(6),p.but().lean(-88,44).head(12)).pace(1.05f,.35f,1.2f,.25f);

        p=lying(0,0).lean(-88,40).head(12).hand(B,.0f,.18f,.10f).elbow(B,-.1f,.15f,1);
        add("bicycle").behind(UPPERARM+1,FOREARM+1).view(24,13).mat(-.80f,1.0f).legs(ANGLES,ANGLES).arms(CHEST|OPEN,CHEST|OPEN).main(ABS).help(OBLIQUES)
                .poses(p.but().turn(0,-34).leg(F,196,2,84,2,160).leg(N,112,3,106,3,176),p.but().turn(0,34).leg(N,196,2,84,2,160).leg(F,112,3,106,3,176)).swap(1.0f,.18f).still(0);

        p=plank(.57f,-1.02f).hand(B,.20f,.028f,.19f).elbow(B,-1,.2f,.4f);
        add("mountain-climber").view(18,10).mat(-1.12f,.72f).arms(FLAT|OPEN,FLAT|OPEN).main(ABS).help(SHOULDERS,QUADS)
                .poses(p.but().foot(N,-.24f,.10f,.09f,58,0),p.but().foot(F,-.24f,.10f,.09f,58,0),p.but().hip(p.v[0]-.045f,p.v[1]+.063f).lean(p.v[LEAN]+7.5f).foot(B,-.60f,.14f,.09f,62,0)).swap(.62f,.10f).through(2,2).still(0);

        p=new Pose().leg(B,0,3,-88,0,-60).hand(B,.24f,.028f,.18f).elbow(B,-1,.1f,.3f);
        add("cat-cow").behind(UPPERARM+1).view(16,10).legs(ANGLES,ANGLES).arms(FLAT|OPEN,FLAT|OPEN).mat(-.85f,.60f).help(BACKM,ABS)
                .poses(p.but().hip(-.26f,.485f).lean(100,-38).head(-30),p.but().hip(-.23f,.487f).lean(48,78).head(42)).still(1).pace(1.6f,.35f,1.6f,.35f);
    }
    private static final int FLATDOWN=PLACE|OPEN;
    private static Pose raised(Pose p){Pose q=p.but();q.v[1]+=.008f;return q;}
}
