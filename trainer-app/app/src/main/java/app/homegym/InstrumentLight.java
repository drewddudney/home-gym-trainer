package app.homegym;

import android.graphics.Canvas;
import app.homegym.LightScene.Mode;

/** Band, Keys, Strings and Drums: every note that is heard in the song wakes its own light, many at a time.
 *  Between the notes they breathe with the sound. There is no song list and no score in here. */
final class InstrumentLight extends LightMesh {
    private static final int SIZE=40;
    private final int[] notes=new int[SIZE];
    private final long[] times=new long[SIZE];
    private int head;
    private long last,lastDrum;
    private float drift,turn;
    private final Strips lines=new Strips(620,5),fine=new Strips(700,3),keys=new Strips(330,2);

    InstrumentLight(LightColors colors){super(colors);}

    void strike(int note,long now) {
        if(note>>>16==MusicCues.DRUM) {
            if(lastDrum!=0 && now-lastDrum<80)return;
            lastDrum=now;
        }
        notes[head]=note;times[head]=now;head=(head+1)%SIZE;
    }
    /** The j-th latest note; its age in seconds, or -1. */
    private int at(int j){return (head-1-j+2*SIZE)%SIZE;}
    private float age(int i,long now){return notes[i]==0 || now<times[i]?-1:(now-times[i])*.001f;}
    private static float force(int note){return .42f+.58f*(note&255)/255f;}
    private static boolean string(int note){int kind=note>>>16;return kind!=MusicCues.DRUM && kind!=MusicCues.KEYS;}

    void paint(Canvas c,Mode mode,LightScene.Motion m,long now,float light,boolean open,float height) {
        float dt=last==0?0:Math.min(.07f,(now-last)/1000f);
        last=now;
        size(height);
        float rep=sin(m.rep*.5f);
        drift+=dt*(.55f+.8f*m.body);
        turn+=dt*(.016f+.02f*m.body+.12f*m.beat+.08f*rep);
        // The beat of the sound itself, when no drum was told for it.
        if((mode==Mode.DRUMS || mode==Mode.BAND) && m.beat>.97f && now-lastDrum>150)strike(MusicCues.DRUM<<16|(int)(120+110*m.bass),now);
        lines.clear();fine.clear();keys.clear();
        if(mode==Mode.KEYS)keyboard(c,m,now,light,rep,open);
        else if(mode==Mode.STRINGS)strings(c,m,now,light,rep,open);
        else if(mode==Mode.DRUMS)drums(c,m,now,light,rep,open);
        else band(c,m,now,light,rep,open);
    }

    // ---- Strings: six of them, seen along the neck. A plucked one swings, and light runs to both its ends

    private static final int WIRES=6,BITS=40;
    private static final int[] OPEN={40,45,50,55,59,64};
    private static final float[] WIRE_LIT={0,1,1,1,0};
    private final float[] wireOff=new float[5],wireLit=new float[5];

    private void strings(Canvas c,LightScene.Motion m,long now,float light,float rep,boolean open) {
        mist(c,430,high*.37f,720,share*620,turn,drift*.05f,light*(open?.27f:.15f)*(1+.5f*m.bass+.4f*m.beat));
        for(int wire=0;wire<WIRES;wire++) {
            // The latest note on this string swings it.
            float a=0,age=0,from=.5f;
            boolean bow=false;
            for(int j=0;j<SIZE;j++) {
                int i=at(j),n=notes[i];
                float old=age(i,now);
                if(old<0 || old>2.6f)break;
                if(!string(n))continue;
                int k=n>>8&255;
                while(k<40)k+=12;
                int lane=5;
                while(lane>0 && OPEN[lane]>k)lane--;
                if(lane!=5-wire)continue;
                bow=n>>>16==MusicCues.BOW;age=old;
                a=force(n)*(float)Math.exp(-old*(bow?1.1f:1.9f));
                from=.10f+.80f*(1-(float)Math.pow(.5,(k-OPEN[lane]+1)/12f));
                break;
            }
            float hum=.05f+.10f*m.body*(.5f+.5f*sin(drift*.4f+wire*.19f));
            float sweep=rep*hill((wire-5+(1-m.rep)*7)*.6f);        // a finished rep lights them one after the other, upwards
            float phase=age*(bow?5f:7.5f);
            float swing=share*(bow?26:44)*a*sin(phase+.25f),wide=share*(bow?30:48)*(a+hum*.45f+.5f*sweep);
            float left=high*(.145f+.083f*wire),right=high*(.265f+.037f*wire);
            float run=age*1.5f;
            for(int i=0;i<=BITS;i++) {
                float u=i/(float)BITS,near=1-.55f*u,belly=sin(u*.5f);
                float body=wide*belly*near+share*1.4f,rim=share*(20+16*near)+body;
                wireOff[0]=-1;wireOff[1]=-body/rim;wireOff[2]=0;wireOff[3]=body/rim;wireOff[4]=1;
                float pulse=a<=0?0:a*hill((Math.abs(u-from)-run)*5.5f);
                float core=.40f+.9f*a+.35f*m.beat+.8f*pulse+sweep,fill=(.11f+.20f*a+.10f*sweep)/core;
                wireLit[1]=wireLit[3]=Math.min(1,fill);wireLit[2]=1;
                float fade=Math.min(1,Math.min(u,1-u)*9+.15f);
                lines.row(-20+1120*u,left+(right-left)*u+swing*belly*near,0,1,rim,wireOff,wireLit,
                        colors.at(turn+wire*.085f+u*.10f),light*fade*core,.55f+.4f*a+.4f*pulse);
            }
            lines.next();
            if(a>.04f) {
                float u=from,y=left+(right-left)*u,r=share*(56+80*a);
                lines.blob(-20+1120*u,y,r,r,colors.at(turn+wire*.085f+u*.10f),light*a*.75f,.35f);
            }
        }
        lines.draw(c,plain,add);
    }

    // ---- Keys: a keyboard of light. A key that is played throws a beam up and lets its note fly

    private static final float[] QUAD={-1,1},QUAD_LIT={1,1};
    private static final int LOW=36,MANY=48;
    private final float[] glow=new float[MANY];
    private static boolean black(int k){k%=12;return k==1 || k==3 || k==6 || k==8 || k==10;}
    private static int key(int midi){int k=midi-LOW;while(k<0)k+=12;while(k>=MANY)k-=12;return k;}
    private static float x(int k) {
        int w=k/12*7;
        for(int i=0;i<k%12;i++)if(!black(i))w++;
        return 57+(w+(black(k)?0:.5f))*34.5f;
    }

    private void keyboard(Canvas c,LightScene.Motion m,long now,float light,float rep,boolean open) {
        float top=high*.485f,white=share*150,sink=share*96;
        mist(c,540,top,780,share*(330+170*m.bass+140*rep),turn,drift*.05f,light*(open?.36f:.2f)*(1+.4f*m.beat+.5f*rep));
        float front=(1-m.rep)*1.3f;
        for(int k=0;k<MANY;k++) {
            float u=k/(float)MANY,part=u<.34f?m.bass:u<.7f?m.body:m.air;      // at rest it breathes with its part of the sound
            float side=Math.abs(u-.5f)*2;
            glow[k]=.10f+.26f*part*(.6f+.4f*sin(drift*.5f+k*.13f))+.9f*rep*hill((side-front)*3);
        }
        // The bar of light the keys hang on.
        for(int i=0;i<=12;i++) {
            float u=i/12f;
            lines.row(30+1020*u,top,0,1,share*(24+16*m.bass),LINE,LINE_LIT,colors.at(turn+u*.7f),light*Math.min(1,sin(u*.5f)*2.4f)*(.62f+.35f*m.beat),.6f);
        }
        lines.next();
        for(int j=0;j<SIZE;j++) {
            int i=at(j),n=notes[i];
            float age=age(i,now);
            if(age<0 || age>2.2f)break;
            if(n>>>16!=MusicCues.KEYS)continue;
            int k=key(n>>8&255);
            float f=force(n),a=f*(float)Math.exp(-age*2.1f),x=x(k);
            glow[k]=Math.max(glow[k],.25f+a*1.1f);
            int rgb=colors.at(turn+k*.0145f);
            float rise=1-(float)Math.exp(-age*5.5f),tall=share*(190+430*f)*rise;
            lines.next();
            for(int s=0;s<=6;s++) {
                float v=s/6f;
                lines.row(x,top-tall*v,1,0,share*(74+50*v)*(1+.4f*a),LINE,LINE_LIT,rgb,light*Math.min(1.3f,a*1.7f)*(1-v)*(1-v*.35f),.8f*(1-v));
            }
            lines.next();
            lines.blob(x,top,share*(66+60*a),share*(40+34*a),rgb,light*a*.8f,.4f);
            float fly=1-age/1.9f;
            if(fly>0)lines.blob(x+share*14*sin(age*.35f+k*.17f),top-share*(60+390*age*(.55f+.45f*f)),share*13,share*(20+22*f),rgb,light*Math.min(1,f*1.3f)*fly,.6f);
        }
        for(int k=0;k<MANY;k++)if(!black(k))key(k,top,white,15.6f,0,.05f+.10f*glow[k],.14f+.86f*glow[k],sink,light);
        keys.draw(c,plain,over);
        keys.clear();
        for(int k=0;k<MANY;k++)if(black(k)) {
            keys.next();
            float x=x(k),w=10.4f;
            int rgb=tone(colors.at(turn+k*.0145f),.2f,1);
            float g=Math.min(1,Math.max(0,glow[k]-.22f)*1.2f);
            keys.row(x,top,1,0,w,QUAD,QUAD_LIT,shade(rgb,.05f+.25f*g),light,0);
            keys.row(x,top+white*.6f,1,0,w,QUAD,QUAD_LIT,shade(rgb,.10f+.9f*g),light,0);
        }
        keys.draw(c,plain,over);
        lines.draw(c,plain,add);
    }
    /** One white key, bright at its lower end, and its image on the floor. */
    private void key(int k,float top,float tall,float w,float white,float up,float low,float sink,float light) {
        float x=x(k),end=top+tall;
        int rgb=colors.at(turn+k*.0145f);
        keys.next();
        keys.row(x,top,1,0,w,QUAD,QUAD_LIT,rgb,light*Math.min(1,up+.3f*low),.35f);
        keys.row(x,end,1,0,w,QUAD,QUAD_LIT,rgb,light*Math.min(1,low),.45f);
        keys.next();
        keys.row(x,end+share*7,1,0,w,QUAD,QUAD_LIT,rgb,light*low*.34f,.2f);
        keys.row(x,end+share*7+sink,1,0,w,QUAD,QUAD_LIT,rgb,0,0);
    }
    private static int shade(int rgb,float f) {
        return (int)((rgb>>16&255)*f)<<16|(int)((rgb>>8&255)*f)<<8|(int)((rgb&255)*f);
    }

    // ---- Drums: a wide land of lines. Every hit sends a ring through it

    private static final int RIDGES=15,STEPS=38,HITS=4;
    private final float[] hitAge=new float[HITS],hitForce=new float[HITS];

    private int hits(long now,float longest) {
        int n=0;
        for(int j=0;j<SIZE && n<HITS;j++) {
            int i=at(j);
            float age=age(i,now);
            if(age<0 || age>longest)break;
            if(notes[i]>>>16!=MusicCues.DRUM)continue;
            hitAge[n]=age;hitForce[n++]=force(notes[i]);
        }
        return n;
    }

    private void drums(Canvas c,LightScene.Motion m,long now,float light,float rep,boolean open) {
        int n=hits(now,1.7f);
        float far=high*.20f,deep=high*.40f,glow=n==0?0:hitForce[0]*(float)Math.exp(-hitAge[0]*4.5f);
        mist(c,540,far+deep*.42f,620+200*glow,share*(330+150*glow),turn,drift*.05f,light*(open?.34f:.2f)*(1+.5f*m.bass+.9f*glow+.5f*rep));
        for(int j=0;j<RIDGES;j++) {
            float s=j/(RIDGES-1f),near=s/(s+(1-s)*2.7f),scale=.36f+.94f*near;
            float base=far+deep*near,z=(s-.52f)*1.55f;
            for(int i=0;i<=STEPS;i++) {
                float u=i/(float)STEPS,x=(u-.5f)*2.1f/scale,d=(float)Math.sqrt(x*x+z*z+.035f);
                float lift=.10f*sin(x*.24f+drift*.11f)*sin(z*.4f-drift*.08f+.2f)+.34f*m.bass*hill(d*1.15f),lit=0;
                for(int k=0;k<n;k++) {
                    float ring=(d-hitAge[k]*1.75f)*3.1f;
                    if(ring>-2.2f && ring<1) {
                        float left=hitForce[k]*(1-hitAge[k]/1.7f)/(1+.35f*d);
                        float wave=hill(ring);
                        lift+=left*(wave-.42f*hill((ring+1.1f)*1.05f));lit+=left*wave;
                    }
                }
                if(rep>0){float wave=rep*hill((d-(1-m.rep)*2.4f)*2.2f);lift+=.8f*wave;lit+=wave;}
                float fade=Math.min(1,Math.min(u,1-u)*6)*(.25f+.75f*Math.min(1,s*5));
                fine.row(WIDE*u*1.04f-22,base-share*150*scale*lift,0,1,share*(4.5f+7.5f*near)*(1+.8f*Math.min(1,lit)),THIN,THIN_LIT,
                        colors.at(turn+.26f*d-.05f*s),light*fade*(.20f+.24f*near+.95f*lit+.16f*m.beat),.25f+.55f*lit);
            }
            fine.next();
        }
        fine.draw(c,plain,add);
        if(glow>.03f) {
            lines.blob(540,far+deep*.40f,share*(210+240*glow),share*(80+110*glow),colors.at(turn+.05f),light*glow*.5f,.35f);
            lines.draw(c,plain,add);
        }
    }

    // ---- Band: one halo for all of them. Drums push it and send rings, strings ripple it, keys throw rays

    private static final int ROUND=84;

    private void band(Canvas c,LightScene.Motion m,long now,float light,float rep,boolean open) {
        int n=hits(now,1.1f);
        float punch=n==0?0:hitForce[0]*(float)Math.exp(-hitAge[0]*6);
        float cx=540,cy=high*.385f,round=share*(262+34*m.bass+44*punch+60*rep);
        mist(c,cx,cy,round*1.5f,round*1.55f,turn,drift*.05f,light*(open?.40f:.2f)*(.7f+.6f*m.bass+.9f*punch+.6f*rep));
        for(int k=0;k<n;k++) {                                               // the rings
            float age=hitAge[k],a=hitForce[k]*(1-age/1.1f);
            ring(cx,cy,round+share*(24+560*age),share*(30+70*age),44,.18f*age,light*a*a*.62f,.2f);
        }
        if(rep>0)ring(cx,cy,round+share*640*(1-m.rep),share*70,44,.4f,light*rep*.7f,.4f);
        // The strings that still sound: how often each one goes round the halo, and how far it swings.
        int waves=0;
        for(int j=0;j<SIZE && waves<WAVES;j++) {
            int i=at(j),note=notes[i];
            float age=age(i,now);
            if(age<0 || age>1.6f)break;
            if(!string(note))continue;
            wave[waves]=4+(note>>8&255)%7;
            reach[waves++]=share*30*force(note)*(float)Math.exp(-age*2.2f)*sin(age*6.5f+.25f);
        }
        for(int i=0;i<=ROUND;i++) {
            float u=i==ROUND?0:i/(float)ROUND,dx=sin(u+.25f),dy=sin(u);
            float r=round+share*(5+9*m.body)*sin(u*3+drift*.16f)+share*8*m.air*sin(u*8-drift*.3f);
            for(int k=0;k<waves;k++)r+=reach[k]*sin(u*wave[k]+k*.2f);
            float lit=.80f+.2f*sin(u*2-drift*.2f)+.5f*punch;
            lines.row(cx+dx*r,cy+dy*r,dx,dy,share*(46+40*m.body+34*punch),LINE,LINE_LIT,colors.at(turn+u),light*lit,.75f);
        }
        lines.next();
        for(int j=0,rays=0;j<SIZE && rays<14;j++) {                          // the keys, low ones at the left, high ones at the right
            int i=at(j),note=notes[i];
            float age=age(i,now);
            if(age<0 || age>1.7f)break;
            if(note>>>16!=MusicCues.KEYS)continue;
            rays++;
            float f=force(note),a=f*(float)Math.exp(-age*2.3f),u=.40f+.70f*key(note>>8&255)/MANY;
            float dx=sin(u+.25f),dy=sin(u),from=round+share*16,far=share*(110+290*f)*(1-(float)Math.exp(-age*6));
            int rgb=colors.at(turn+u);
            lines.next();
            for(int s=0;s<=4;s++) {
                float v=s/4f,r=from+far*v;
                lines.row(cx+dx*r,cy+dy*r,-dy,dx,share*(20+12*v),LINE,LINE_LIT,rgb,light*a*1.2f*(1-v),.8f*(1-v));
            }
            lines.next();
            float fly=1-age/1.6f,r=from+share*(40+430*age);
            lines.blob(cx+dx*r,cy+dy*r,share*10,share*10,rgb,light*f*fly*fly,.6f);
        }
        lines.draw(c,plain,add);
    }
    private static final int WAVES=3;
    private final float[] wave=new float[WAVES],reach=new float[WAVES];
    private void ring(float cx,float cy,float r,float w,int steps,float hue,float alpha,float white) {
        if(alpha<.01f)return;
        lines.next();
        for(int i=0;i<=steps;i++) {
            float u=i==steps?0:i/(float)steps,dx=sin(u+.25f),dy=sin(u);
            lines.row(cx+dx*r,cy+dy*r,dx,dy,w,LINE,LINE_LIT,colors.at(turn+u+hue),alpha,white);
        }
        lines.next();
    }
}
