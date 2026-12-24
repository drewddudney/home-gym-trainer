package app.homegym;

import app.homegym.Figures.Move;

/** The person of the moving drawings: a small skeleton with fixed bone lengths, and the picture of it as one mesh of
 *  coloured points. Metres and degrees; x is forward for the person, y is up, z is the person's right, the near side.
 *  No Android in here, so that the desktop preview and the tests run the same thing. One instance per thread. */
final class FigureBody {
    // ---- bones
    static final float SPINE=.51f,ARMPIT=.452f,SHOULDER=.172f,HIP=.088f,UPPER=.29f,FORE=.26f,GRIP=.07f,THIGH=.43f,SHIN=.42f,
            BALL=.125f,ANKLE=.08f;
    static final int NEAR=0,FAR=1;

    /** Where everything is, after set(). For one side: [NEAR] or [FAR]. */
    final float[] hip=new float[3],neck=new float[3],head=new float[3],pf=new float[3],pu=new float[3],pr=new float[3],
            cf=new float[3],cu=new float[3],cr=new float[3],hu=new float[3],hf=new float[3];
    final float[][] shoulder=new float[2][3],elbow=new float[2][3],wrist=new float[2][3],grip=new float[2][3],palm=new float[2][3],
            socket=new float[2][3],knee=new float[2][3],ankle=new float[2][3],ball=new float[2][3],toes=new float[2][3],
            armFront=new float[2][3],legFront=new float[2][3],sole=new float[2][3];
    private final boolean[] level=new boolean[2];          // toes flat on the floor under a lifted heel
    /** How far the farthest target was out of reach. The tests want none. */
    float missed;
    private final float[] v=new float[Figures.SIZE],a=new float[3],b=new float[3],c=new float[3],d=new float[3];
    private Move move;
    private float breath=1;                                // how wide the ribs are

    // ---------------------------------------------------------------- pose

    /** The person at this moment of the loop, in seconds. */
    void set(Move m,float seconds) {
        move=m;
        breath=m.at(seconds,v);
        missed=0;
        torso();
        if(m.pin!=0) {                                     // a knee or the back stays where it is, and the hips follow
            pinned(a);
            for(int i=0;i<3;i++)v[i]+=(i==0?m.pinX:i==1?m.pinY:a[2])-a[i];
            torso();
        }
        for(int s=0;s<2;s++){arm(s);leg(s);}
    }
    private void pinned(float[] out) {
        if(move.pin==Figures.KNEES){leg(move.pinSide);copy(knee[move.pinSide],out);}
        else spine(move.pinAt,out,null,null,null);
    }
    private void torso() {
        frame(v[Figures.TURN],v[Figures.LEAN],v[Figures.ROLL],pf,pu,pr);
        // the chest turns and bends on top of the hips
        float t=rad(v[Figures.TWIST]),n=rad(v[Figures.BEND]),q=rad(v[Figures.SIDE]);
        for(int i=0;i<3;i++) {
            float f=pf[i]*cos(t)+pr[i]*sin(t),r=pr[i]*cos(t)-pf[i]*sin(t);
            float f2=f*cos(n)-pu[i]*sin(n),u2=pu[i]*cos(n)+f*sin(n);
            cf[i]=f2;cu[i]=u2*cos(q)+r*sin(q);cr[i]=r*cos(q)-u2*sin(q);
        }
        hip[0]=v[0];hip[1]=v[1];hip[2]=v[2];
        spine(SPINE,neck,null,null,null);
        float h=rad(v[Figures.HEAD]);
        for(int i=0;i<3;i++) {
            hu[i]=cu[i]*cos(h)+cf[i]*sin(h);hf[i]=cf[i]*cos(h)-cu[i]*sin(h);
            head[i]=neck[i]+.034f*cu[i]+.112f*hu[i]+.014f*hf[i];
        }
        spine(ARMPIT,a,null,null,null);
        for(int s=0;s<2;s++) {
            float side=s==NEAR?1:-1,up=v[Figures.SHRUG+s],on=v[Figures.REACH+s];
            for(int i=0;i<3;i++) {
                shoulder[s][i]=a[i]+side*cr[i]*(SHOULDER-Math.abs(up)*.2f)+cu[i]*up+cf[i]*on;
                socket[s][i]=hip[i]+side*pr[i]*HIP-pu[i]*.01f;
            }
        }
    }
    /** A point on the back, so far from the hips, and which way the body faces there. */
    void spine(float at,float[] out,float[] f,float[] u,float[] r) {
        int steps=at<=0?0:8;
        float x=hip[0],y=hip[1],z=hip[2],s=0;
        if(at<=0){x+=pu[0]*at;y+=pu[1]*at;z+=pu[2]*at;}
        else for(int k=0;k<steps;k++) {
            float w=bent((k+.5f)/steps*at/SPINE);
            float ux=pu[0]+(cu[0]-pu[0])*w,uy=pu[1]+(cu[1]-pu[1])*w,uz=pu[2]+(cu[2]-pu[2])*w,l=at/steps/len(ux,uy,uz);
            x+=ux*l;y+=uy*l;z+=uz*l;
        }
        out[0]=x;out[1]=y;out[2]=z;
        if(f==null)return;
        float w=at<=0?0:bent(Math.min(1,at/SPINE));
        mix(pf,cf,w,f);mix(pu,cu,w,u);mix(pr,cr,w,r);
    }
    /** The belly bends more than the hips and the ribs. */
    private static float bent(float s){s=Math.max(0,Math.min(1,(s-.1f)/.75f));return s*s*(3-2*s);}

    private void arm(int s) {
        int o=Figures.ARM+6*s,mode=move.arm[s];
        float side=s==NEAR?1:-1;
        float[] at=shoulder[s];
        boolean own=(mode&Figures.CHEST)!=0;
        if((mode&Figures.ANGLES)!=0) {
            way(v[o],v[o+1],side,own,a);
            way(v[o+2],v[o+3],side,own,b);
            for(int i=0;i<3;i++){elbow[s][i]=at[i]+UPPER*a[i];wrist[s][i]=elbow[s][i]+FORE*b[i];}
        } else {
            boolean flat=(mode&Figures.FLAT)!=0;
            if(own){spine(ARMPIT,d,null,null,null);for(int i=0;i<3;i++)a[i]=d[i]+cf[i]*v[o]+cu[i]*v[o+1]+cr[i]*side*v[o+2];}
            else{a[0]=v[o];a[1]=v[o+1];a[2]=side*v[o+2];}
            for(int i=0;i<3;i++)b[i]=own?cf[i]*v[o+3]+cu[i]*v[o+4]+cr[i]*side*v[o+5]:i==2?side*v[o+5]:v[o+3+i];
            bones(at,a,UPPER,flat?FORE:FORE+GRIP,b,elbow[s]);
            for(int i=0;i<3;i++)b[i]=a[i]-elbow[s][i];
            unit(b);
            for(int i=0;i<3;i++)wrist[s][i]=elbow[s][i]+FORE*b[i];
        }
        for(int i=0;i<3;i++)palm[s][i]=(mode&Figures.FLAT)!=0?(i==0?1:0):b[i];
        for(int i=0;i<3;i++)grip[s][i]=wrist[s][i]+GRIP*palm[s][i];
        for(int i=0;i<3;i++)a[i]=(elbow[s][i]-at[i])/UPPER;
        front(a,b,cf,cu,1,armFront[s]);
    }
    private void leg(int s) {
        int o=Figures.LEG+6*s,mode=move.leg[s];
        float side=s==NEAR?1:-1;
        float[] at=socket[s];
        if((mode&Figures.ANGLES)!=0) {
            way(v[o],v[o+1],side,false,a);
            way(v[o+2],v[o+3],side,false,b);
            way(v[o+4],v[o+3],side,false,c);
            for(int i=0;i<3;i++) {
                knee[s][i]=at[i]+THIGH*a[i];ankle[s][i]=knee[s][i]+SHIN*b[i];
            }
            // the sole is a quarter turn behind the way the toes point
            way(v[o+4]-90,v[o+3]*.5f,side,false,d);
            for(int i=0;i<3;i++){ball[s][i]=ankle[s][i]+BALL*c[i]+ANKLE*d[i];toes[s][i]=c[i];sole[s][i]=-d[i];}
            level[s]=false;
        } else {
            float p=rad(v[o+3]),q=rad(v[o+4]),k=rad(v[o+4]+v[o+5]);
            float fx=cos(q),fz=side*sin(q);
            ball[s][0]=v[o];ball[s][1]=v[o+1];ball[s][2]=side*v[o+2];
            float back=-BALL*cos(p)+ANKLE*sin(p),up=BALL*sin(p)+ANKLE*cos(p);
            a[0]=ball[s][0]+fx*back;a[1]=ball[s][1]+up;a[2]=ball[s][2]+fz*back;
            for(int i=0;i<3;i++)b[i]=pf[i]*cos(k)+pr[i]*side*sin(k)+pu[i]*.3f;
            bones(at,a,THIGH,SHIN,b,knee[s]);
            copy(a,ankle[s]);
            boolean down=level[s]=v[o+1]<.03f && v[o+3]>0;
            toes[s][0]=fx*(down?1:cos(p));toes[s][1]=down?0:-sin(p);toes[s][2]=fz*(down?1:cos(p));
            sole[s][0]=fx*sin(p);sole[s][1]=cos(p);sole[s][2]=fz*sin(p);
        }
        for(int i=0;i<3;i++){a[i]=(knee[s][i]-at[i])/THIGH;b[i]=(ankle[s][i]-knee[s][i])/SHIN;}
        front(a,b,pf,pu,-1,legFront[s]);
    }
    /** The side of an arm or a leg that is in front when it hangs. A bent elbow or knee shows it best. */
    private void front(float[] upper,float[] lower,float[] f,float[] u,int sign,float[] out) {
        // turn "hanging down" into the direction of the bone on the shortest way and take the front along
        float along=-dot(u,upper),k=dot(f,upper)/(1.02f+along);
        for(int i=0;i<3;i++)out[i]=f[i]-k*(upper[i]-u[i]);
        float bend=dot(upper,lower);
        for(int i=0;i<3;i++)d[i]=(lower[i]-bend*upper[i])*sign;
        float much=len(d[0],d[1],d[2]);
        for(int i=0;i<3;i++)out[i]=out[i]*Math.max(0,1-3*much)+d[i]*3;
        float on=dot(out,upper);
        for(int i=0;i<3;i++)out[i]-=on*upper[i];
        unit(out);
    }
    /** Two bones from one joint to a target; the middle joint gives way to where pole points. The target moves when out of reach. */
    private void bones(float[] from,float[] to,float l1,float l2,float[] pole,float[] mid) {
        float x=to[0]-from[0],y=to[1]-from[1],z=to[2]-from[2],far=len(x,y,z),most=(l1+l2)*.9995f,least=Math.abs(l1-l2)+.02f;
        float use=Math.max(least,Math.min(most,far));
        missed=Math.max(missed,Math.abs(use-far));
        x/=far;y/=far;z/=far;
        to[0]=from[0]+x*use;to[1]=from[1]+y*use;to[2]=from[2]+z*use;
        float on=(l1*l1-l2*l2+use*use)/(2*use),off=(float)Math.sqrt(Math.max(0,l1*l1-on*on)),p=pole[0]*x+pole[1]*y+pole[2]*z;
        float px=pole[0]-p*x,py=pole[1]-p*y,pz=pole[2]-p*z,l=Math.max(1e-5f,len(px,py,pz));
        mid[0]=from[0]+x*on+px/l*off;mid[1]=from[1]+y*on+py/l*off;mid[2]=from[2]+z*on+pz/l*off;
    }
    /** 0 hangs down, 90 is straight in front, 180 is up; out is away from the middle. */
    private void way(float angle,float out,float side,boolean own,float[] to) {
        float x=sin(rad(angle))*cos(rad(out)),y=-cos(rad(angle))*cos(rad(out)),z=side*sin(rad(out));
        for(int i=0;i<3;i++)to[i]=own?cf[i]*x+cu[i]*y+cr[i]*z:i==0?x:i==1?y:z;
    }
    private static void frame(float turn,float lean,float roll,float[] f,float[] u,float[] r) {
        float t=rad(turn),l=rad(lean),o=rad(roll);
        // forward, up and right of somebody who leans, then turns
        float fx=cos(l),fy=-sin(l),ux=sin(l),uy=cos(l);
        f[0]=fx*cos(t);f[1]=fy;f[2]=fx*sin(t);
        float vx=ux*cos(t),vy=uy,vz=ux*sin(t),wx=-sin(t),wz=cos(t);
        u[0]=vx*cos(o)+wx*sin(o);u[1]=vy*cos(o);u[2]=vz*cos(o)+wz*sin(o);
        r[0]=wx*cos(o)-vx*sin(o);r[1]=-vy*sin(o);r[2]=wz*cos(o)-vz*sin(o);
    }

    // ---------------------------------------------------------------- picture

    /** Points across a strip. The outermost have no colour: that is the smooth rim. */
    static final int ACROSS=9;
    private static final float[] OFF={-1,-1,-.76f,-.4f,0,.4f,.76f,1,1};
    static final int MOST=1600;
    final float[] xy=new float[MOST*ACROSS*2];
    final int[] ink=new int[MOST*ACROSS];
    int rows;

    private static final int SKIN=0xe3e5ec,LOCKS=0x5b5f6b,SHOE=0x8f929c,TINT=0xff6a3d,STEEL=0xc4c7d0,GRAPHITE=0x6d7079,PAD=0x4a4c55,PADSIDE=0x2d2f35,
            PANEL=0x26272c,PANELSIDE=0x45474f,ARM=0x5c5f68,ROPE=0xa9a296,CABLE=0xb9bcc6;
    private static final float[] LIGHT={-.40f,.74f,.54f};
    private static final int NONE=0,TRUNK=1,UPPERARM=2,FOREARM=3,THIGHS=4,SHINS=5,HAIR=6,YOKES=7;

    private final float[] cam=new float[3],right=new float[3],up=new float[3];
    private float scale=1,left,top,rim,middle;             // of the picture; middle is how deep the person stands
    private boolean fresh;
    private float x0,y0;
    private final int[] tone=new int[ACROSS];
    private Frame frame;
    private boolean measuring;

    /** The mesh of this moment for a picture of this size. Nothing is allocated. */
    void draw(Move m,float seconds,float w,float h) {
        look(m);
        frame=frame(m);
        float[] box=frame.box;
        float bw=box[2]-box[0],bh=box[3]-box[1],from=box[0],to=box[2];
        scale=Math.min(w*.90f/bw,h*.88f/bh);
        if(m.trainer!=0 && w*.90f/bw<h*.88f/bh) {
            // in a narrow picture part of the panel may be outside, for a bigger person
            float in=Math.min(bw*.17f,box[2]-frame.right),on=Math.min(bw*.17f,frame.left-box[0]);
            if(in>on)to-=in;else from+=on;
            scale=Math.min(w*.92f/(to-from),h*.88f/bh);
        }
        left=w/2-scale*(from+to)/2;
        top=h/2-scale*(box[1]+box[3])/2;
        rim=.75f/scale;
        pictureWide=w;pictureHigh=h;
        set(m,seconds);
        rows=0;fresh=true;
        paint();
    }
    private void look(Move m) {
        float y=rad(m.yaw),p=rad(m.pitch);
        cam[0]=sin(y)*cos(p);cam[1]=sin(p);cam[2]=cos(y)*cos(p);
        right[0]=cos(y);right[1]=0;right[2]=-sin(y);
        up[0]=-sin(y)*sin(p);up[1]=cos(p);up[2]=-cos(y)*sin(p);
    }
    /** What is the same for every picture of one drawing, worked out once. */
    static final class Frame {
        final float[] box={99,99,-99,-99};                 // left, top, right, bottom of the whole loop, in metres
        float left,right,panel;                            // left and right without the panel, and how high the panel is
        final int[] layer=new int[LIMBS];                  // is a limb behind the trunk or in front of it
    }
    private Frame frame(Move m) {
        Frame f=m.frame;
        if(f!=null)return f;
        f=new Frame();
        frame=f;
        scale=1;left=top=0;rim=0;measuring=true;
        java.util.Arrays.fill(votes,0);
        float all=m.length();
        for(int k=0;k<16;k++){set(m,all*k/16);rows=0;fresh=true;paint();}
        f.left=f.box[0]-.04f;f.right=f.box[2]+.04f;
        // no taller than the movement needs, so that somebody on the floor is not small under a high panel
        boolean side=m.trainer>=Figures.LEFT;
        float s=m.trainer==Figures.FRONT || m.trainer==Figures.RIGHT?m.away:-m.away;
        f.panel=Math.min(1.98f,(.12f-f.box[1]-(side?up[0]*m.shift+up[2]*s:up[0]*s))/up[1]);
        if(f.panel>1.80f)f.panel=1.98f;
        float crown=f.box[1]-.06f;
        rows=0;fresh=true;
        trainer();
        for(int id=0;id<LIMBS;id++) {
            int best=0;
            for(int l=1;l<4;l++)if(votes[id*4+l]>votes[id*4+best])best=l;
            f.layer[id]=(m.behind>>id&1)!=0?1:best;
        }
        if(f.panel<1.98f)f.box[1]=crown;
        measuring=false;
        return m.frame=f;
    }
    private float px(float[] p){return left+scale*dot(p,right);}
    private float py(float[] p){return top-scale*dot(p,up);}

    // ---- strips

    private void next(){if(!fresh)point(x0,y0);fresh=true;}
    private void point(float x,float y) {
        for(int k=0,n=rows*ACROSS;k<ACROSS;k++,n++){xy[2*n]=x;xy[2*n+1]=y;ink[n]=0;}
        rows++;
    }
    /** One cross-section with the colours in tone. nx, ny point to the last column. */
    private void row(float x,float y,float nx,float ny,float w,float alpha) {
        if(rows+3>MOST)return;
        if(fresh)point(x,y);
        fresh=false;x0=x;y0=y;
        float edge=rim*scale;
        int full=(int)(255*alpha)<<24;
        for(int k=0,n=rows*ACROSS;k<ACROSS;k++,n++) {
            float o=OFF[k]*w;
            if(k==0)o-=edge*.5f;else if(k==ACROSS-1)o+=edge*.5f;
            else if(k==1)o=Math.min(0,o+edge*.5f);else if(k==ACROSS-2)o=Math.max(0,o-edge*.5f);
            xy[2*n]=x+nx*o;xy[2*n+1]=y+ny*o;
            ink[n]=(k==0 || k==ACROSS-1?0:full)|tone[k]&0xffffff;
        }
        rows++;
        if(measuring && alpha>0) {
            float[] box=frame.box;
            box[0]=Math.min(box[0],x-Math.abs(nx*w));box[2]=Math.max(box[2],x+Math.abs(nx*w));
            box[1]=Math.min(box[1],y-Math.abs(ny*w));box[3]=Math.max(box[3],y+Math.abs(ny*w));
        }
    }

    // ---- light

    private float near;                                    // how bright, by how near it is
    private final float[] axisF=new float[3],axisR=new float[3],lit=new float[ACROSS],toF=new float[ACROSS],toR=new float[ACROSS];
    /** Where the points of a cross-section look. n is across, t along the part on the picture; c is 1 on the long
     *  part and gets to 0 at the tip of a round end, which looks along t by q. Light from the upper left. */
    private void look(float nx,float ny,float tx,float ty,float c,float q,boolean muscles) {
        if(measuring)return;
        for(int k=0;k<ACROSS;k++) {
            float u=OFF[k]*c*.985f,p=c==1?q*(float)Math.sqrt(1-u*u):q,z=(float)Math.sqrt(Math.max(0,1-u*u-p*p)),x=u*nx+p*tx,y=-u*ny-p*ty;
            float l=.5f+.5f*(x*LIGHT[0]+y*LIGHT[1]+z*LIGHT[2]),edge=1-z;
            lit[k]=.27f+.80f*l*l*(.88f+.12f*z)+.20f*edge*edge*edge*Math.max(0,x*.8f+.35f);
            if(muscles) {
                float f=0,r=0;
                for(int i=0;i<3;i++){float d=x*right[i]+y*up[i]+z*cam[i];f+=d*axisF[i];r+=d*axisR[i];}
                toF[k]=f;toR[k]=r;
            }
        }
    }
    /** The colours of a cross-section at this place of the part. */
    private void shade(int rgb,int kind,float at,float light) {
        if(measuring)return;
        for(int k=0;k<ACROSS;k++) {
            float shine=lit[k];
            int color=rgb;
            if(kind==HAIR) {
                float line=.022f+.046f*toF[k];
                color=blend(rgb,LOCKS,step(line-.026f,line+.026f,at));
            } else if(kind!=NONE) {
                float much=share*muscle(kind,at,toF[k],toR[k]);
                if(much>0){color=blend(rgb,TINT,Math.min(1,much));shine+=(1-shine)*.34f*Math.min(1,much);}
            }
            tone[k]=times(color,shine*light);
        }
    }
    private float share=1;                                 // 0 for the side that rests
    private void side(int s){share=s==FAR && move.oneSide?0:1;}
    private float muscle(int kind,float at,float f,float r) {
        float[] t=move.tint;
        float wide=Math.abs(r);
        switch(kind) {
            case TRUNK: {
                float m=t[Figures.CHEST_]*step(.285f,.33f,at)*step(.47f,.43f,at)*step(-.10f,.36f,f);
                m=Math.max(m,t[Figures.ABS]*step(-.02f,.03f,at)*step(.31f,.27f,at)*step(.40f,.72f,f));
                m=Math.max(m,t[Figures.OBLIQUES]*step(.02f,.07f,at)*step(.31f,.25f,at)*step(.45f,.75f,wide)*step(-.75f,-.4f,f));
                m=Math.max(m,t[Figures.BACKM]*(move.highBack?step(.27f,.40f,at):step(.12f,.20f,at))*step(.54f,.49f,at)*step(.0f,.45f,-f));
                m=Math.max(m,t[Figures.GLUTES]*step(.10f,.05f,at)*step(.05f,.42f,-f));
                return Math.max(m,t[Figures.SHOULDERS]*.9f*step(.40f,.44f,at)*step(.49f,.455f,at)*step(.70f,.95f,move.oneSide?r:wide));
            }
            case UPPERARM: {
                float m=t[Figures.SHOULDERS]*step(.42f,.26f,at);
                m=Math.max(m,t[Figures.BICEPS]*step(.26f,.40f,at)*step(.98f,.84f,at)*step(-.10f,.35f,f));
                return Math.max(m,t[Figures.TRICEPS]*step(.18f,.34f,at)*step(1f,.86f,at)*step(-.10f,.35f,-f));
            }
            case FOREARM: return t[Figures.FOREARMS]*step(.02f,.15f,at)*step(.90f,.62f,at);
            case THIGHS: {
                float m=t[Figures.QUADS]*step(.10f,.26f,at)*step(1f,.86f,at)*step(-.08f,.38f,f);
                m=Math.max(m,t[Figures.HAMSTRINGS]*step(.16f,.30f,at)*step(1f,.86f,at)*step(-.05f,.38f,-f));
                return Math.max(m,t[Figures.GLUTES]*step(.32f,.14f,at)*step(-.05f,.35f,-f));
            }
            case SHINS: return t[Figures.CALVES]*step(.02f,.14f,at)*step(.66f,.46f,at)*step(-.15f,.30f,-f);
            case YOKES: return move.highBack?t[Figures.BACKM]*step(.0f,.45f,-f):0;
            default: return 0;
        }
    }
    private void flat(int rgb,float from,float to) {
        if(measuring)return;
        for(int k=0;k<ACROSS;k++)tone[k]=times(rgb,from+(to-from)*(OFF[k]+1)/2);
    }

    // ---- parts

    /** A smooth curve through a few values, with more points. */
    private static float[] fine(float... v){return curve(DENSE,v);}
    private static float[] curve(int more,float... v) {
        float[] out=new float[(v.length-1)*more+1];
        for(int i=0;i<out.length;i++) {
            int k=Math.min(v.length-2,i/more);
            float s=(i-k*more)/(float)more,p0=v[Math.max(0,k-1)],p1=v[k],p2=v[k+1],p3=v[Math.min(v.length-1,k+2)];
            out[i]=.5f*(2*p1+(p2-p0)*s+(2*p0-5*p1+4*p2-p3)*s*s+(3*p1-p0-3*p2+p3)*s*s*s);
        }
        return out;
    }
    private static final int DENSE=2;
    /** Half the widths of the parts, from the upper joint to the lower one. Two bones have the same width where they meet. */
    private static final float[] UPPER_AT=fine(0,.12f,.26f,.42f,.60f,.80f,1),UPPER_W=fine(.058f,.062f,.060f,.053f,.050f,.044f,.039f),
            FORE_AT=fine(0,.12f,.28f,.50f,.75f,1),FORE_W=fine(.039f,.044f,.044f,.038f,.030f,.026f),
            THIGH_AT=fine(0,.12f,.28f,.45f,.62f,.80f,1),THIGH_W=fine(.092f,.093f,.088f,.080f,.070f,.059f,.051f),
            SHIN_AT=fine(0,.12f,.26f,.42f,.60f,.80f,1),SHIN_W=fine(.051f,.052f,.057f,.054f,.044f,.035f,.032f),
            SHIN_BACK=fine(0,.004f,.012f,.012f,.006f,0,0),THIGH_BACK=fine(0,-.002f,-.006f,-.008f,-.006f,-.002f,0),
            TRUNK_AT=fine(-.110f,-.102f,-.080f,-.050f,0,.05f,.10f,.15f,.20f,.25f,.30f,.35f,.395f,.43f,.46f,.485f,.505f,.52f),
            TRUNK_W=fine(0,.055f,.100f,.134f,.156f,.155f,.144f,.133f,.131f,.140f,.153f,.164f,.166f,.156f,.132f,.100f,.070f,.052f),
            TRUNK_D=fine(0,.048f,.080f,.102f,.114f,.108f,.097f,.089f,.090f,.099f,.111f,.118f,.115f,.103f,.086f,.068f,.055f,.048f),
            TRUNK_F=fine(-.012f,-.013f,-.016f,-.020f,-.024f,-.018f,-.006f,.003f,.007f,.009f,.011f,.013f,.010f,.003f,-.006f,-.010f,-.010f,-.008f),
            HEAD_AT=curve(4,-.120f,-.116f,-.103f,-.080f,-.050f,-.015f,.025f,.060f,.088f,.108f,.117f),
            HEAD_W=curve(4,0,.022f,.042f,.055f,.063f,.069f,.074f,.071f,.056f,.031f,0),
            HEAD_D=curve(4,0,.022f,.044f,.063f,.078f,.089f,.096f,.092f,.074f,.042f,0),
            HEAD_F=curve(4,.050f,.049f,.041f,.026f,.012f,.003f,-.004f,-.008f,-.010f,-.011f,-.011f),
            ROUND={1,1},ENDS={0,1};
    private static final int CAPS=6,BALL_ROWS=5;
    private static final float[] CAP=new float[CAPS],ON=new float[CAPS],BALL_CAP=new float[BALL_ROWS],BALL_ON=new float[BALL_ROWS];
    static {for(int k=0;k<CAPS;k++){double a=Math.PI/2*k/CAPS;CAP[k]=(float)Math.sin(a);ON[k]=(float)Math.cos(a);}
        for(int k=0;k<BALL_ROWS;k++){double a=Math.PI/2*k/(BALL_ROWS-1);BALL_CAP[k]=(float)Math.sin(a);BALL_ON[k]=(float)Math.cos(a);}}

    private final float[] p2=new float[3];
    /** A soft long round part from one joint to the next. */
    private void limb(float[] from,float[] to,float[] at,float[] wide,float[] back,float grow,float[] front,int kind,int rgb) {
        float ax=px(from),ay=py(from),bx=px(to),by=py(to),dx=bx-ax,dy=by-ay,l=(float)Math.sqrt(dx*dx+dy*dy);
        if(l<1e-4f*scale){dx=0;dy=1;l=1e-4f*scale;}
        float tx=dx/l,ty=dy/l,nx=-ty,ny=tx;
        float x=to[0]-from[0],y=to[1]-from[1],z=to[2]-from[2];
        if(kind!=NONE) {
            copy(front,axisF);
            float q=1/len(x,y,z);
            axisR[0]=(y*axisF[2]-z*axisF[1])*q;axisR[1]=(z*axisF[0]-x*axisF[2])*q;axisR[2]=(x*axisF[1]-y*axisF[0])*q;
        }
        float n0=deep(from),n1=deep(to),fx=0,fy=0;
        if(back!=null){fx=-dot(front,right)*scale;fy=dot(front,up)*scale;}
        next();
        int n=at.length,jump=n>8 && scale<170?DENSE:1;     // small pictures need fewer points
        float w0=wide[0]*grow*scale,w1=wide[n-1]*grow*scale;
        // first the end that is farther away, and over it the round nearer end: a part may point at us or away from us
        int caps=CAPS/jump,tube=(n+jump-1)/jump,count=2*caps+BALL_ROWS+tube;
        float tilt=-(x*cam[0]+y*cam[1]+z*cam[2])/len(x,y,z);
        boolean away=tilt>0;
        float steep=step(.45f,.85f,Math.abs(tilt));
        for(int j=0;j<count;j++) {
            boolean start,melts=true;                      // which end; the round cap or, before that, the part of the ball towards the other end
            float on,wide1;
            if(j>=caps && j<caps+tube) {
                int k=(away?tube-1-(j-caps):j-caps)*jump;
                look(nx,ny,tx,ty,1,tilt*.5f*step(0,.4f,at[k])*step(1,.6f,at[k]),kind!=NONE);
                shade(rgb,kind,at[k],n0+(n1-n0)*at[k]);
                float o=back==null?0:back[k];
                row(ax+dx*at[k]+fx*o,ay+dy*at[k]+fy*o,nx,ny,wide[k]*grow*scale,1);
                continue;
            }
            float bright=.5f;
            if(j<caps){int k=j*jump;start=!away;on=-ON[k];wide1=CAP[k];}
            else if(j<caps+tube+BALL_ROWS){int k=j-caps-tube;start=away;melts=false;on=BALL_ON[k]*Math.abs(tilt);wide1=BALL_CAP[k];bright*=steep;}
            else{int k=(count-1-j)*jump;start=away;on=-ON[k];wide1=CAP[k];}
            float w=start?w0:w1,along=start?on:-on,alpha=!melts?1:start?meltFrom?1+melting*on:1:meltTo?1+on:1;
            look(nx,ny,tx,ty,Math.min(.9999f,wide1),along*bright,kind!=NONE);
            shade(rgb,kind,start?0:1,start?n0:n1);
            row((start?ax:bx)+tx*along*w,(start?ay:by)+ty*along*w,nx,ny,w*wide1,alpha);
        }
        next();
        meltFrom=meltTo=false;melting=1;
    }
    /** The next limb's round end fades into what it is joined to, so that no edge shows at the joint. */
    private boolean meltFrom,meltTo;
    private float melting=1;
    private int done;                                      // which parts are drawn already, by id
    private boolean drawn(int id){return (done>>id&1)!=0;}
    /** Parts farther away are darker. */
    private float deep(float[] p) {
        float z=dot(p,cam)-middle;
        return Math.max(.46f,Math.min(1.06f,.92f+z*1.10f));
    }
    /** A dark soft rim on what lies behind a limb, so that the limb stands out. None at the joints. */
    private void halo(float[] from,float[] to,float w0,float w1,boolean start,boolean end) {
        float ax=px(from),ay=py(from),dx=px(to)-ax,dy=py(to)-ay,l=(float)Math.sqrt(dx*dx+dy*dy);
        if(measuring || l<.06f*scale)return;
        float nx=-dy/l,ny=dx/l;
        next();
        for(int j=0;j<=6;j++) {
            float s=j/6f,fade=(start?step(0,.45f,s):step(0,.01f,s+.01f))*(end?step(1,.55f,s):1);
            soft(ax+dx*s,ay+dy*s,nx,ny,(w0+(w1-w0)*s+.026f)*scale,.62f*fade);
        }
        next();
    }
    private static final float[] VEIL={0,.42f,.85f,1,1,1,.85f,.42f,0};
    private static final float[] VEIL_AT={-1,-.86f,-.70f,-.4f,0,.4f,.70f,.86f,1};
    private void soft(float x,float y,float nx,float ny,float w,float alpha){soft(x,y,nx,ny,w,alpha,0,VEIL_AT,VEIL);}
    private void soft(float x,float y,float nx,float ny,float w,float alpha,int rgb,float[] at,float[] lit) {
        if(rows+3>MOST)return;
        if(fresh)point(x,y);
        fresh=false;x0=x;y0=y;
        for(int k=0,n=rows*ACROSS;k<ACROSS;k++,n++) {
            xy[2*n]=x+nx*w*at[k];xy[2*n+1]=y+ny*w*at[k];
            ink[n]=(int)(255*alpha*lit[k])<<24|rgb;
        }
        rows++;
    }
    private static final float[] MIST={0,.08f,.30f,.72f,1,.72f,.30f,.08f,0},MIST_AT={-1,-.80f,-.58f,-.28f,0,.28f,.58f,.80f,1};
    /** A round spot on the floor, seen from the side. */
    private void spot(float x,float z,float r,float deep,int rgb,float alpha) {
        p2[0]=x;p2[1]=0;p2[2]=z;
        float cx=px(p2),cy=py(p2),high=Math.max(.16f,sin(rad(move.pitch)))*r*deep*scale;
        next();
        for(int j=0;j<ACROSS;j++) {
            float v=MIST_AT[j];
            soft(cx,cy+high*v,1,0,r*scale*(float)Math.sqrt(Math.max(0,1-v*v)),alpha*MIST[j],rgb,MIST_AT,MIST);
        }
        next();
    }
    /** The light the person stands in, never cut off by the edge of the picture. */
    private void pool() {
        p2[0]=p2[1]=p2[2]=0;
        float cy=py(p2),r=Math.min(pictureWide*.5f,scale*(frame.box[2]-frame.box[0])*.60f),high=Math.min(pictureHigh-cy,Math.max(.17f,sin(rad(move.pitch))*1.15f)*r);
        if(high<=0)return;
        next();
        for(int j=0;j<ACROSS;j++) {
            float v=MIST_AT[j];
            soft(pictureWide*.5f,cy+high*v,1,0,r*(float)Math.sqrt(Math.max(0,1-v*v)),.32f*MIST[j],0xa4acc4,MIST_AT,MIST);
        }
        next();
    }
    private float pictureWide,pictureHigh;
    private final float[] q0=new float[3],q1=new float[3],q2=new float[3],q3=new float[3],at0=new float[3];
    /** A part with a cross-section that is not round, such as the trunk and the head. */
    private void trunk() {
        for(int s=0;s<2;s++)knob(socket[s],THIGH_W[0],SKIN,deep(socket[s]));
        for(int s=0;s<2;s++)if(!drawn(s))yoke(s);
        next();
        float lastX=0,lastY=1,light=deep(neck),low=deep(hip);
        for(int k=0;k<TRUNK_AT.length;k++) {
            spine(TRUNK_AT[k],at0,axisF,q1,axisR);
            for(int i=0;i<3;i++)at0[i]+=axisF[i]*TRUNK_F[k];
            float tx=dot(q1,right),ty=-dot(q1,up),l=(float)Math.sqrt(tx*tx+ty*ty);
            if(l<.05f){tx=lastX;ty=lastY;}else{tx/=l;ty/=l;}
            lastX=tx;lastY=ty;
            float w=oval(-ty,tx,TRUNK_D[k],TRUNK_W[k])*(TRUNK_AT[k]>.05f && TRUNK_AT[k]<.45f?breath:1),end=Math.max(0,1-k/6f);
            look(-ty,tx,tx,ty,(float)Math.sqrt(1-end*end*.98f),-end*.99f,true);
            shade(SKIN,TRUNK,TRUNK_AT[k],low+(light-low)*Math.max(0,TRUNK_AT[k]/SPINE));
            row(px(at0),py(at0),-ty,tx,w*scale,1);
        }
        next();
    }
    /** From the neck to the shoulder. The arm goes over its end. */
    private void yoke(int s) {
        for(int i=0;i<3;i++){q0[i]=neck[i]-cu[i]*.055f;q1[i]=shoulder[s][i]-cu[i]*.004f;}
        limb(q0,q1,ENDS,YOKE,null,1,cf,YOKES,SKIN);
    }
    private static final float[] YOKE={.058f,.056f};
    /** Half the width of the axes f and r with these lengths, across the picture along n. */
    private float oval(float nx,float ny,float f,float r) {
        f*=dot(axisF,right)*nx-dot(axisF,up)*ny;r*=dot(axisR,right)*nx-dot(axisR,up)*ny;
        return (float)Math.sqrt(f*f+r*r);
    }
    private void heads() {
        for(int i=0;i<3;i++){q0[i]=neck[i]-.012f*cu[i]-.004f*cf[i];q1[i]=head[i]-.045f*hu[i]-.016f*hf[i];}
        meltFrom=true;
        limb(q0,q1,ENDS,ROUND,null,.056f,cf,NONE,SKIN);
        copy(hf,axisF);copy(cr,axisR);
        float tx=dot(hu,right),ty=-dot(hu,up),l=(float)Math.sqrt(tx*tx+ty*ty);
        if(l<.05f){tx=0;ty=1;}else{tx/=l;ty/=l;}
        float light=deep(head)*1.02f,fat=(float)Math.sqrt(1-l*l)*.09f;
        next();
        for(int k=0;k<HEAD_AT.length;k++) {
            float a=(HEAD_AT[k]+.002f)/.120f,q=Math.max(-1,Math.min(1,a)),along=HEAD_AT[k]*(l+(1-l)*fat/.12f);
            float cx=px(head)+(dot(hf,right)*HEAD_F[k])*scale+tx*along*scale,cy=py(head)-(dot(hf,up)*HEAD_F[k])*scale+ty*along*scale;
            look(-ty,tx,tx,ty,(float)Math.sqrt(1-q*q),q*.9f,true);
            shade(SKIN,HAIR,HEAD_AT[k],light);
            row(cx,cy,-ty,tx,oval(-ty,tx,HEAD_D[k],HEAD_W[k])*scale,1);
        }
        next();
    }
    /** An egg with its three axes and half its sizes along them. */
    private void egg(float[] at,float[] a,float[] b,float[] c,float ra,float rb,float rc,int rgb,float light) {
        float xx=0,xy=0,yy=0;
        for(int i=0;i<3;i++) {
            float[] v=i==0?a:i==1?b:c;
            float q=i==0?ra:i==1?rb:rc,x=dot(v,right)*q,y=-dot(v,up)*q;
            xx+=x*x;xy+=x*y;yy+=y*y;
        }
        float high=(float)Math.sqrt(yy),slant=xy/high,wide=(float)Math.sqrt(Math.max(0,xx-slant*slant));
        float cx=px(at),cy=py(at);
        next();
        for(int k=0;k<=8;k++) {
            float g=(float)Math.PI*k/8,q=-cos(g),w=sin(g);
            look(1,0,0,1,w,q*.8f,false);
            shade(rgb,NONE,0,light);
            row(cx+slant*q*scale,cy+high*q*scale,1,0,wide*w*scale,1);
        }
        next();
    }
    /** A round knob. */
    private void knob(float[] at,float r,int rgb,float light) {
        float cx=px(at),cy=py(at);
        next();
        for(int k=0;k<=8;k++) {
            float g=(float)Math.PI*k/8,q=-cos(g),c=sin(g);
            look(1,0,0,1,c,q,false);
            shade(rgb,NONE,0,light);
            row(cx,cy+r*scale*q,1,0,r*scale*c,1);
        }
        next();
    }
    private void upperArm(int s) {
        if(!drawn(30))yoke(s);
        side(s);
        halo(shoulder[s],elbow[s],.056f,.036f,true,true);
        meltFrom=true;melting=.35f;meltTo=drawn(2+s);
        limb(shoulder[s],elbow[s],UPPER_AT,UPPER_W,null,1,armFront[s],UPPERARM,SKIN);
    }
    private void foreArm(int s) {
        side(s);
        halo(elbow[s],grip[s],.040f,.030f,true,false);
        meltFrom=drawn(s);
        limb(elbow[s],wrist[s],FORE_AT,FORE_W,null,1,armFront[s],FOREARM,SKIN);
        for(int i=0;i<3;i++) {
            boolean fist=(move.arm[s]&Figures.OPEN)==0;
            q0[i]=wrist[s][i]+palm[s][i]*(fist?.045f:.015f);q1[i]=wrist[s][i]+palm[s][i]*(fist?.082f:.135f);
        }
        meltFrom=(move.arm[s]&(Figures.OPEN|Figures.FLAT))==Figures.OPEN;
        if((move.arm[s]&Figures.OPEN)==0)limb(q0,q1,ENDS,ROUND,null,.039f,armFront[s],NONE,SKIN);
        else limb(q0,q1,ENDS,HAND,null,1,armFront[s],NONE,SKIN);
    }
    private static final float[] HAND={.028f,.018f};
    private void thigh(int s) {
        side(s);
        halo(socket[s],knee[s],.088f,.050f,true,true);
        meltFrom=drawn(30);meltTo=drawn(6+s);
        limb(socket[s],knee[s],THIGH_AT,THIGH_W,THIGH_BACK,1,legFront[s],THIGHS,SKIN);
    }
    private void shin(int s) {
        side(s);
        halo(knee[s],ankle[s],.050f,.031f,true,false);
        meltFrom=drawn(4+s);
        limb(knee[s],ankle[s],SHIN_AT,SHIN_W,SHIN_BACK,1,legFront[s],SHINS,SKIN);
        foot(s);
        if(move.gear==Figures.STRAPS && (move.cables&(s==NEAR?1:2))!=0) {
            for(int i=0;i<3;i++){q0[i]=ankle[s][i]+(knee[s][i]-ankle[s][i])*.13f;q1[i]=ankle[s][i]+(knee[s][i]-ankle[s][i])*.24f;}
            band(q0,q1,.039f,GRAPHITE);
        }
    }
    private void band(float[] from,float[] to,float w,int rgb) {
        float ax=px(from),ay=py(from),dx=px(to)-ax,dy=py(to)-ay,l=Math.max(1e-3f,(float)Math.sqrt(dx*dx+dy*dy)),nx=-dy/l,ny=dx/l;
        look(nx,ny,0,0,1,0,false);
        shade(rgb,NONE,0,deep(to));
        next();
        for(int k=0;k<4;k++) {
            float s=k<2?0:1,o=k==0?-.004f*scale:k==3?.004f*scale:0;
            row(ax+dx*s+dx/l*o,ay+dy*s+dy/l*o,nx,ny,(k==0 || k==3?w*.86f:w)*scale,1);
        }
        next();
    }
    private static final float[] SHOE_AT=fine(-.068f,-.064f,-.050f,-.025f,.005f,.040f,.080f,.120f,.155f,.180f,.188f),
            SHOE_H=fine(0,.022f,.038f,.049f,.051f,.044f,.034f,.028f,.024f,.015f,0),SHOE_UP=fine(.026f,.018f,.007f,.001f,0,0,0,0,.003f,.009f,.014f),SHOE_W=fine(0,.020f,.033f,.038f,.038f,.040f,.045f,.047f,.043f,.026f,0);
    /** A shoe: flat below, bent at the ball. The ankle is over its back part. */
    private void foot(int s) {
        float[] h=sole[s],t=toes[s];
        // from heel to ball, then along the toes
        for(int i=0;i<3;i++)q2[i]=ball[s][i]-(ankle[s][i]-ANKLE*h[i]);
        unit(q2);
        float light=deep(ball[s]);
        q3[0]=q2[1]*h[2]-q2[2]*h[1];q3[1]=q2[2]*h[0]-q2[0]*h[2];q3[2]=q2[0]*h[1]-q2[1]*h[0];
        // seen from the front a foot is hardly longer than high: two balls give it its shape
        for(int i=0;i<3;i++)at0[i]=ankle[s][i]-ANKLE*h[i]+q2[i]*.002f+h[i]*.046f;
        egg(at0,q2,h,q3,.062f,.044f,.038f,SHOE,light);
        for(int i=0;i<3;i++)at0[i]=ankle[s][i]-ANKLE*h[i]+q2[i]*.122f+h[i]*.029f;
        if(!level[s])egg(at0,q2,h,q3,.060f,.027f,.047f,SHOE,light);
        next();
        for(int k=0;k<SHOE_AT.length;k++) {
            float o=SHOE_AT[k],over=Math.max(0,o-BALL),on=Math.min(o,BALL);
            float hx=h[0],hy=h[1],hz=h[2];
            if(over>0 && level[s]){float m=Math.min(1,over/.03f);hx=h[0]*(1-m);hy=h[1]*(1-m)+m;hz=h[2]*(1-m);}
            at0[0]=ankle[s][0]-ANKLE*h[0]+q2[0]*on+t[0]*over+hx*(SHOE_H[k]+SHOE_UP[k]);
            at0[1]=ankle[s][1]-ANKLE*h[1]+q2[1]*on+t[1]*over+hy*(SHOE_H[k]+SHOE_UP[k]);
            at0[2]=ankle[s][2]-ANKLE*h[2]+q2[2]*on+t[2]*over+hz*(SHOE_H[k]+SHOE_UP[k]);
            float tx=dot(over>0?t:q2,right),ty=-dot(over>0?t:q2,up),l=(float)Math.sqrt(tx*tx+ty*ty);
            if(l<.12f){tx=1;ty=0;l=1;}
            float nx=-ty/l,ny=tx/l;
            float a1=((hx*right[0]+hy*right[1]+hz*right[2])*nx-(hx*up[0]+hy*up[1]+hz*up[2])*ny)*SHOE_H[k],
                    a2=(dot(q3,right)*nx-dot(q3,up)*ny)*SHOE_W[k];
            look(nx,ny,0,0,1,0,false);
            shade(SHOE,NONE,0,light);
            row(px(at0),py(at0),nx,ny,(float)Math.sqrt(a1*a1+a2*a2)*scale,1);
        }
        next();
    }
    // ---- things

    private final float[] su=new float[3],sv=new float[3],st=new float[3],sc=new float[3];
    /** A flat box with round corners: middle of its first face, half its length and width, and the way to the last face. */
    private void slab(float[] mid,float[] u,float hu,float[] w,float hv,float round,float[] deep,int face,int side,float lit) {
        sheet(mid,u,hu,w,hv,round,face,lit*.9f);
        float dx=dot(deep,right)*scale,dy=-dot(deep,up)*scale,l=(float)Math.sqrt(dx*dx+dy*dy);
        if(l>.5f && !measuring) {                          // the sides that can be seen, once round the edge
            next();
            for(int j=0;j<=4*CORNERS;j++) {
                float z=facing(j,u,w);
                if(z<=0 && facing(j-1,u,w)<=0 && facing(j+1,u,w)<=0){next();continue;}
                float c=corner(j,0),s=corner(j,1);
                edge(mid,deep,u,w,c,s,(c<0?-1:1)*(hu-round)+round*c,(s<0?-1:1)*(hv-round)+round*s,dx,dy,l,side,z);
                // the panel fades out along its long sides
                if(fade>0 && j%CORNERS==CORNERS-1 && Math.abs(c)<.01f && facing(j+1,u,w)>0)for(int k=1;k<5;k++)
                    edge(mid,deep,u,w,c,s,(hu-round)*(s>0?1-k*.4f:k*.4f-1),s*hv,dx,dy,l,side,z);
            }
            next();
        }
        for(int i=0;i<3;i++)sc[i]=mid[i]+deep[i];
        sheet(sc,u,hu,w,hv,round,face,lit);
    }
    private static final int CORNERS=6;
    private static final float[] ROUND_COS=new float[4*CORNERS],ROUND_SIN=new float[4*CORNERS];
    static {
        for(int j=0;j<4*CORNERS;j++) {                     // a quarter turn for each corner, both its ends included
            double g=Math.PI/2*(j/CORNERS+(j%CORNERS)/(CORNERS-1.));
            ROUND_COS[j]=(float)(Math.cos(g)+1e-4*Math.cos(Math.PI/2*(j/CORNERS+.5)));
            ROUND_SIN[j]=(float)(Math.sin(g)+1e-4*Math.sin(Math.PI/2*(j/CORNERS+.5)));
        }
    }
    private static float corner(int j,int sine){int k=(j+4*CORNERS)%(4*CORNERS);return sine==0?ROUND_COS[k]:ROUND_SIN[k];}
    /** Does the side of a box look at the viewer at this place of its edge? */
    private float facing(int j,float[] u,float[] w){return corner(j,0)*dot(u,cam)+corner(j,1)*dot(w,cam);}
    private void edge(float[] mid,float[] deep,float[] u,float[] w,float c,float s,float along,float across,float dx,float dy,float l,int rgb,float z) {
        for(int i=0;i<3;i++)q3[i]=mid[i]+deep[i]*.5f+u[i]*along+w[i]*across;
        float x=c*dot(u,right)+s*dot(w,right),y=c*dot(u,up)+s*dot(w,up),lit=.5f+.5f*(x*LIGHT[0]+y*LIGHT[1]+z*LIGHT[2]);
        lit=.42f+.66f*lit;
        flat(rgb,lit,lit);
        row(px(q3),py(q3),dx/l,dy/l,l/2,fade>0?step(fade,fade-.55f,q3[1]):1);
    }
    private void sheet(float[] mid,float[] u,float hu,float[] w,float hv,float round,int rgb,float lit) {
        float ux=dot(u,right)*scale,uy=-dot(u,up)*scale,vx=dot(w,right)*scale,vy=-dot(w,up)*scale,l=Math.max(1e-3f,(float)Math.sqrt(vx*vx+vy*vy));
        float cx=px(mid),cy=py(mid),edge=rim*scale/Math.max(1e-3f,(float)Math.sqrt(ux*ux+uy*uy));
        next();
        for(int k=-11;k<=11;k++) {
            int n=Math.abs(k);
            if(n<5 && n>0 && fade<=0)continue;             // the long part needs more rows only where it fades
            float s=Math.signum(k)*(n<=5?(hu-round)*n/5:hu-round+round*CORNER[n-5]);
            float in=Math.max(0,Math.abs(s)-(hu-round)),half=hv-round+(float)Math.sqrt(Math.max(0,round*round-Math.min(round,in)*Math.min(round,in)));
            if(n==11)s+=Math.signum(k)*edge;
            float g=lit*(1.10f-.20f*(k+11)/22f),strong=n==11?0:fade>0?step(fade,fade-.55f,mid[1]+u[1]*s):1;
            flat(rgb,g*1.05f,g*.95f);
            row(cx+ux*s,cy+uy*s,vx/l,vy/l,half*l,strong);
        }
        next();
    }
    private static final float[] CORNER={0,.31f,.59f,.81f,.95f,1,1};
    private float fade;                                    // where the panel ends in the dark, 0: it does not
    private static final float[] X={1,0,0},Y={0,1,0},Z={0,0,1};
    private final float[][] tip=new float[2][3],root=new float[2][3],hold=new float[2][3];
    private final float[] knot=new float[3];

    private void trainer() {
        if(move.trainer==0)return;
        boolean side=move.trainer==Figures.LEFT || move.trainer==Figures.RIGHT;
        float s=move.trainer==Figures.FRONT || move.trainer==Figures.RIGHT?1:-1;
        // out: from the wall to the person, along: the width of the panel
        float[] along=side?X:Z;
        boolean seen=cam[side?2:0]*-s>0;                   // its front or its back
        if(!seen)beams(side,s);                            // the panel stands in front of its own arms
        for(int i=0;i<3;i++)st[i]=0;
        st[side?2:0]=seen?-s*.07f:s*.07f;
        su[side?2:0]=s*(move.away+(seen?.07f:0));su[side?0:2]=move.shift;
        float high=Math.max(.1f,(frame.panel-.02f)/2);
        su[1]=.02f+high;
        fade=frame.panel<1.9f?frame.panel:0;
        if(frame.panel>0)slab(su,Y,high,along,.27f,.07f,st,PANEL,PANELSIDE,1f);
        if(seen && !measuring) {                           // the dark glass in it
            su[side?2:0]=s*move.away;su[1]=.48f+(frame.panel-.58f)/2;
            sheet(su,Y,(frame.panel-.58f)/2,along,.215f,.04f,0x17181b,1.05f);
        }
        fade=0;
        if(seen)beams(side,s);
    }
    private void beams(boolean side,float s) {
        for(int n=0;n<2;n++) {
            if((move.cables&(1<<n))==0 && move.cables!=4)continue;
            if(move.cables==4 && n==1)continue;
            float o=move.cables==4?0:n==NEAR==!move.crossed?1:-1;
            float[] r=root[n],t=tip[n];
            r[side?2:0]=s*(move.away-.02f);r[side?0:2]=move.shift+o*.25f;r[1]=move.mount;
            t[side?2:0]=s*(move.away-move.long_*cos(rad(move.slope)));t[side?0:2]=move.shift+o*move.spread;t[1]=move.mount+move.long_*sin(rad(move.slope));
            limb(r,t,ENDS,BEAM,null,1,cf,NONE,ARM);
            knob(t,.036f,GRAPHITE,1);
        }
    }
    private static final float[] BEAM={.036f,.026f};

    private void bench() {
        if(!move.bench)return;
        boolean along=move.benchAlong;
        float[] u=along?X:Z,w=along?Z:X;
        for(int e=-1;e<=1;e+=2) {
            for(int i=0;i<3;i++)q0[i]=u[i]*e*(move.benchHalf-.16f);
            q0[0]+=move.benchX;q0[1]=.38f;
            for(int i=0;i<3;i++)q1[i]=q0[i];
            q1[1]=.03f;
            limb(q0,q1,ENDS,ROUND,null,.022f,cf,NONE,GRAPHITE);
            for(int i=0;i<3;i++){q0[i]=q1[i]+w[i]*.17f;q2[i]=q1[i]-w[i]*.17f;}
            limb(q0,q2,ENDS,ROUND,null,.022f,cf,NONE,GRAPHITE);
        }
        su[0]=move.benchX;su[1]=Figures.BENCH-.075f;su[2]=0;
        st[0]=0;st[1]=.075f;st[2]=0;
        slab(su,u,move.benchHalf,w,.145f,.05f,st,PAD,PADSIDE,1.12f);
    }
    private void mat() {
        if(move.mat1<=move.mat0)return;
        su[0]=(move.mat0+move.mat1)/2;su[1]=-.022f;su[2]=0;st[0]=st[2]=0;st[1]=.02f;
        boolean along=move.matAlong;
        if(!along){su[0]=0;su[2]=(move.mat0+move.mat1)/2;}
        slab(su,along?X:Z,(move.mat1-move.mat0)/2,along?Z:X,.31f,.04f,st,0x33353d,0x212227,1f);
    }
    /** What the hands or feet hold, and where the cable is fixed to it. */
    private void hooks() {
        for(int n=0;n<2;n++) {
            float[] g=move.gear==Figures.STRAPS?q0:grip[n];
            if(move.gear==Figures.STRAPS)for(int i=0;i<3;i++)q0[i]=ankle[n][i]+(knee[n][i]-ankle[n][i])*.18f;
            copy(g,hold[n]);
        }
        if(move.gear==Figures.BAR)for(int n=0;n<2;n++){bars(n);for(int i=0;i<3;i++)hold[n][i]=q0[i]+(q1[i]-q0[i])*.90f;}
        if(move.gear==Figures.ROPE || move.cables==4) {
            float[] t=tip[0];
            for(int i=0;i<3;i++){q1[i]=(grip[0][i]+grip[1][i])/2;q0[i]=t[i]-q1[i];}
            unit(q0);
            float down=move.gear==Figures.ROPE?.15f:.10f;
            for(int i=0;i<3;i++)knot[i]=q1[i]+q0[i]*down;
        } else for(int n=0;n<2;n++) if(move.gear==Figures.HANDLES) {
            for(int i=0;i<3;i++)q0[i]=tip[n][i]-grip[n][i];
            unit(q0);
            for(int i=0;i<3;i++)hold[n][i]=grip[n][i]+q0[i]*.115f;
        }
    }
    /** From the middle of the bar, q0, to one end, q1: a little past the hands, or as long as it is said to be. */
    private void bars(int n) {
        float l=0;
        for(int i=0;i<3;i++) {
            q0[i]=(grip[0][i]+grip[1][i])/2;
            q1[i]=move.barHalf>0?(n==NEAR?cr[i]:-cr[i]):grip[n][i]-q0[i];
            l+=q1[i]*q1[i];
        }
        l=(float)Math.sqrt(l);
        for(int i=0;i<3;i++)q1[i]=q0[i]+q1[i]*(move.barHalf>0?move.barHalf:l+.13f)/l;
    }
    private void thin(float[] from,float[] to,float w,int rgb,float lit) {
        float ax=px(from),ay=py(from),dx=px(to)-ax,dy=py(to)-ay,l=(float)Math.sqrt(dx*dx+dy*dy);
        if(l<.5f)return;
        float wide=Math.max(.55f/(measuring?400:1),w*scale);
        next();
        flat(rgb,lit,lit*.9f);
        row(ax,ay,-dy/l,dx/l,wide,1);
        row(ax+dx,ay+dy,-dy/l,dx/l,wide,1);
        next();
    }
    /** A handle: a short bar in the fist and its strap. */
    private void handle(int s) {
        float g=0;
        for(int i=0;i<3;i++){q0[i]=grip[s][i]-wrist[s][i];q1[i]=i==0?move.gripX:i==1?move.gripY:move.gripZ;}
        unit(q0);
        g=dot(q0,q1);
        for(int i=0;i<3;i++)q1[i]-=g*q0[i];
        unit(q1);
        for(int i=0;i<3;i++){q2[i]=grip[s][i]+q1[i]*.070f;q3[i]=grip[s][i]-q1[i]*.070f;}
        float[] end=move.cables==4?knot:hold[s];
        thin(q2,end,.0045f,CABLE,.75f*deep(end));
        thin(q3,end,.0045f,CABLE,.75f*deep(end));
        limb(q2,q3,ENDS,ROUND,null,.017f,cf,NONE,GRAPHITE);
    }
    private void bar(int s) {
        bars(s);
        limb(q0,q1,ENDS,ROUND,null,.0135f,cf,NONE,STEEL);
        for(int i=0;i<3;i++)q2[i]=q1[i]+(q0[i]-q1[i])*.15f;
        limb(q2,q1,ENDS,ROUND,null,.019f,cf,NONE,GRAPHITE);
    }
    private void rope(int s) {
        for(int i=0;i<3;i++)q0[i]=grip[s][i]+(grip[s][i]-knot[i])*.32f;
        limb(knot,q0,ENDS,ROUND,null,.0125f,cf,NONE,ROPE);
        for(int i=0;i<3;i++)q1[i]=q0[i]+(grip[s][i]-knot[i])*.05f;
        limb(q0,q1,ENDS,ROUND,null,.023f,cf,NONE,GRAPHITE);
    }
    private void cable(int k) {
        int n=k/PIECES,part=k%PIECES;
        boolean one=move.gear==Figures.ROPE || move.cables==4;
        float[] t=tip[n],h=one?knot:hold[n];
        for(int i=0;i<3;i++){q0[i]=t[i]+(h[i]-t[i])*part/(float)PIECES;q1[i]=t[i]+(h[i]-t[i])*(part+1)/PIECES;}
        thin(q0,q1,.0045f,CABLE,.62f+.22f*(part+1)/PIECES);
    }

    // ---- what is in front of what

    private static final int PIECES=10,PARTS=12+2*PIECES;
    private final int[] order=new int[PARTS+4];
    private final float[] key=new float[PARTS+4];
    private final int[] layer=new int[PARTS+4];
    private int items;

    /** Seen from this point: is there the bench, the trunk or the head between it and the eye? */
    private int behind(float[] p) {
        if(move.bench)for(int k=1;k<=16;k++) {
            float t=k*.05f,x=p[0]+cam[0]*t-move.benchX,y=p[1]+cam[1]*t,z=p[2]+cam[2]*t;
            float l=move.benchAlong?x:z,w=move.benchAlong?z:x;
            if(y<Figures.BENCH-.01f && y>Figures.BENCH-.09f && Math.abs(l)<move.benchHalf && Math.abs(w)<.145f)return 0;
        }
        if(hits(p,hip,neck,.095f) || hits(p,head,head,.085f))return 1;
        return 3;
    }
    /** An arm or a leg stays on one side of the trunk during the whole loop: where it is most of the time. */
    private int covered(int id,float[] p) {
        if(!measuring)return frame.layer[id];
        int l=behind(p);
        votes[id*4+l]++;
        return l;
    }
    private static final int LIMBS=8;
    private final int[] votes=new int[LIMBS*4];
    /** Does the way from p to the eye pass closer than r to this bone, with the bone in front? */
    private boolean hits(float[] p,float[] from,float[] to,float r) {
        for(int k=0;k<=6;k++) {
            float s=k/6f,x=from[0]+(to[0]-from[0])*s-p[0],y=from[1]+(to[1]-from[1])*s-p[1],z=from[2]+(to[2]-from[2])*s-p[2];
            float t=x*cam[0]+y*cam[1]+z*cam[2];
            if(t>.01f && len(x-t*cam[0],y-t*cam[1],z-t*cam[2])<r)return true;
        }
        return false;
    }
    private void item(int id,float[] a,float[] b,float s,float bias) {
        for(int i=0;i<3;i++)p2[i]=a[i]+(b[i]-a[i])*s;
        layer[items]=id<LIMBS?covered(id,p2):id<12?frame.layer[id-6]:behind(p2);   // what a hand holds goes with the forearm
        if(s<.7f)for(int i=0;i<3;i++)p2[i]=(a[i]+b[i])/2;   // of a forearm the hand counts
        key[items]=p2[0]*cam[0]+p2[2]*cam[2]+bias+(id<12 && (id&1)==NEAR?.015f:0);         // heights do not count: what covers what stands at one height on the picture
        order[items]=id;
        items++;
    }
    private void paint() {
        for(int i=0;i<3;i++)q0[i]=(hip[i]+neck[i])/2;
        middle=dot(q0,cam);
        if(!measuring)pool();
        trainer();
        mat();
        shadows();
        if(move.gear!=0)hooks();
        items=0;
        for(int s=0;s<2;s++) {
            item(s,shoulder[s],elbow[s],.55f,0);
            item(2+s,elbow[s],grip[s],.75f,.02f);
            item(4+s,socket[s],knee[s],.12f,0);
            item(6+s,knee[s],ankle[s],.6f,0);
            boolean on=(move.cables&(1<<s))!=0 || move.cables==4;
            // what a hand holds is drawn just before the hand, which closes round it
            if(move.gear==Figures.HANDLES && on || move.gear==Figures.BAR || move.gear==Figures.ROPE)item(8+s,elbow[s],grip[s],.75f,.019f);
        }
        int limbs=items;
        if(move.gear!=0)for(int k=0;k<2*PIECES;k++) {
            if(k<PIECES?(move.cables&5)==0:(move.cables&2)==0)continue;
            float[] t=tip[k/PIECES],h=move.gear==Figures.ROPE || move.cables==4?knot:hold[k/PIECES];
            for(int i=0;i<3;i++)q3[i]=t[i]+(h[i]-t[i])*(k%PIECES+.5f)/PIECES;
            item(12+k,q3,q3,0,0);
            // farther away than a limb that is behind the trunk: then it is behind too
            for(int j=0;j<limbs && layer[items-1]==3;j++)if(layer[j]==1 && key[j]>key[items-1])layer[items-1]=1;
        }
        for(int i=1;i<items;i++) {                         // few and nearly sorted
            int o=order[i],l=layer[i];float k=key[i];
            int j=i-1;
            while(j>=0 && (layer[j]>l || layer[j]==l && key[j]>k)){order[j+1]=order[j];layer[j+1]=layer[j];key[j+1]=key[j];j--;}
            order[j+1]=o;layer[j+1]=l;key[j+1]=k;
        }
        boolean trunk=false,bench=false;
        done=0;
        for(int i=0;i<=items;i++) {
            int l=i<items?layer[i]:9;
            if(l>0 && !bench){bench();bench=true;}
            if(l>1 && !trunk){body();trunk=true;done|=1<<30;}
            if(i==items)break;
            int id=order[i],s=id&1;
            if(id<12)done|=1<<id;
            if(id>=12)cable(id-12);
            else switch(id>>1) {
                case 0:upperArm(s);break;
                case 1:foreArm(s);break;
                case 2:thigh(s);break;
                case 3:shin(s);break;
                default:if(move.gear==Figures.BAR)bar(s);else if(move.gear==Figures.ROPE)rope(s);else handle(s);
            }
        }
    }
    private void body(){share=1;trunk();heads();}
    private void shadows() {
        if(measuring)return;
        shadow(hip,.30f);shadow(neck,.26f);
        for(int s=0;s<2;s++){shadow(knee[s],.17f);shadow(ball[s],.17f);shadow(ankle[s],.13f);shadow(elbow[s],.12f);shadow(grip[s],.10f);}
    }
    /** Softer and paler, the higher the part is. */
    private void shadow(float[] p,float r) {
        float high=Math.max(0,p[1]);
        float alpha=.62f*Math.max(0,1-high/1.1f);
        if(alpha>.02f)spot(p[0],p[2],r*(1+.7f*high),1.3f,0,alpha);
    }

    // ---- small sums

    private static int times(int rgb,float k) {
        int r=(int)((rgb>>16&255)*k),g=(int)((rgb>>8&255)*k),b=(int)((rgb&255)*k);
        return (r>255?255:r)<<16|(g>255?255:g)<<8|(b>255?255:b);
    }
    private static int blend(int a,int b,float k) {
        int w=(int)(256*k),v=256-w;
        return ((a>>16&255)*v+(b>>16&255)*w>>8)<<16|((a>>8&255)*v+(b>>8&255)*w>>8)<<8|(a&255)*v+(b&255)*w>>8;
    }
    /** From 0 at a to 1 at b, soft at both ends. */
    private static float step(float a,float b,float x){x=(x-a)/(b-a);if(x<=0)return 0;if(x>=1)return 1;return x*x*(3-2*x);}
    private static float dot(float[] a,float[] b){return a[0]*b[0]+a[1]*b[1]+a[2]*b[2];}
    private static float len(float x,float y,float z){return (float)Math.sqrt(x*x+y*y+z*z);}
    private static void unit(float[] v){float l=Math.max(1e-6f,len(v[0],v[1],v[2]));v[0]/=l;v[1]/=l;v[2]/=l;}
    private static void copy(float[] a,float[] b){b[0]=a[0];b[1]=a[1];b[2]=a[2];}
    private static void mix(float[] a,float[] b,float w,float[] out){for(int i=0;i<3;i++)out[i]=a[i]+(b[i]-a[i])*w;unit(out);}
    private static float rad(float d){return d*.017453293f;}
    private static float sin(float a){return (float)Math.sin(a);}
    private static float cos(float a){return (float)Math.cos(a);}
}
