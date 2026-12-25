package app.homegym;

import android.graphics.Canvas;
import java.util.Random;

/** The light of a new best. Strength lands and cracks the ground, power is charged and strikes, volume rises over the old mark,
 *  and several at once end in fireworks. What it looks like follows only from the time, so nothing is kept from picture to picture. */
final class RecordLight extends LightMesh {
    enum Kind {STRENGTH,POWER,VOLUME}
    /** Seconds: when one new best lands, and when it is over. */
    static final float HIT=1.15f,END=4.1f;
    static final float FIRST=.45f,EACH=.45f,FINALE=.35f,FADE=.35f;
    static final int GOLD=0xffc83d;
    /** Main colour, deep, pale. */
    static final int[][] INK={{0xffa01c,0xff3d0e,0xffe9b8},{0x4cbcff,0x6a3cff,0xdcf3ff},{0x14dccb,0x0a55ff,0xc9fff7}};
    static final float CX=540,CY=880,MARK=1150;            // the number, and where the old best is on the way up

    private static final float TAU=(float)(2*Math.PI);
    private static final int DICE=2048;
    private static final float[] dice=new float[DICE];
    static {Random r=new Random(23);for(int i=0;i<DICE;i++)dice[i]=r.nextFloat();}
    /** 0 to 1, always the same for the same i. */
    private static float die(int i){return dice[(i*661+97)&DICE-1];}
    private static float both(int i){return 2*die(i)-1;}

    private final Strips soft=new Strips(820,5),thin=new Strips(2600,3);

    RecordLight(){super(new LightColors(0));}

    static float ramp(float t,float from,float to) {
        float x=(t-from)/(to-from);
        return x<=0?0:x>=1?1:x*x*(3-2*x);
    }
    /** Quick, then slower and slower. */
    static float out(float x){x=x<=0?0:x>=1?1:x;float d=1-x;return 1-d*d*d;}
    private static float exp(float x){return x<-20?0:(float)Math.exp(x);}
    private static float cos(float a){return (float)Math.cos(a);}
    private static float sinus(float a){return (float)Math.sin(a);}

    /** When everything is over: kinds of records in one set. */
    static float end(int kinds){return kinds<2?END:FIRST+EACH*(kinds-1)+FINALE+2.7f;}
    static float lands(int kinds,int k){return kinds<2?HIT:FIRST+EACH*k;}
    /** How far the ground jumps, in pixels, because something heavy lands. */
    static float shake(float t,Kind[] kinds) {
        float all=0;
        for(int k=0;k<kinds.length;k++) {
            float h=t-lands(kinds.length,k),hard=kinds.length>1?15:kinds[k]==Kind.STRENGTH?34:kinds[k]==Kind.POWER?17:9;
            if(h>=0)all+=hard*exp(-h*7.5f);
            else if(kinds.length==1 && kinds[k]==Kind.STRENGTH)all+=6*ramp(t,.35f,.95f)*(1-ramp(t,HIT-.2f,HIT-.12f));     // it's heavy
        }
        return all;
    }

    /** row: where the numbers stand when there are several. */
    void paint(Canvas c,float t,Kind[] kinds,float[] row) {
        float light=1-ramp(t,end(kinds.length)-FADE,end(kinds.length));
        if(light<=0)return;
        lay();
        if(kinds.length>1)many(c,t,kinds,row,light);
        else if(kinds[0]==Kind.STRENGTH)strength(c,t,light);
        else if(kinds[0]==Kind.POWER)power(c,t,light);
        else volume(c,t,light);
    }
    private void begin(){soft.clear();thin.clear();}
    private void send(Canvas c){soft.draw(c,plain,add);thin.draw(c,plain,add);}

    // ---- pieces

    /** A cloud of light, brightest in its middle. */
    private void glow(Canvas c,float cx,float cy,float rx,float ry,int rgb,float alpha,float white) {
        if(alpha<.01f)return;
        for(int v=0;v<fieldInk.length;v++) {
            float x=(field[2*v]-cx)/rx,y=(field[2*v+1]-cy)/ry,d=x*x+y*y,lit=d>9?0:alpha*exp(-d*1.5f);
            fieldInk[v]=lit<.006f?0:tone(rgb,white*lit,Math.min(.95f,lit));
        }
        c.drawBitmapMesh(plain,GX,GY,field,0,fieldInk,0,add);
    }
    private void ring(float cx,float cy,float r,float w,int rgb,float alpha,float white) {
        if(alpha<.01f)return;
        soft.next();
        for(int i=0;i<=56;i++) {
            float a=TAU*i/56,x=cos(a),y=sinus(a);
            soft.row(cx+x*r,cy+y*r,x,y,w,LINE,LINE_LIT,rgb,alpha,white);
        }
        soft.next();
    }
    /** From a dark tail to a bright head. */
    private void streak(float x0,float y0,float x1,float y1,float w,int rgb,float alpha,float white) {
        float dx=x1-x0,dy=y1-y0,far=(float)Math.sqrt(dx*dx+dy*dy);
        if(alpha<.01f || far<.5f)return;
        dx/=far;dy/=far;
        thin.next();
        thin.row(x0,y0,-dy,dx,w*.4f,THIN,THIN_LIT,rgb,0,0);
        thin.row(x1,y1,-dy,dx,w,THIN,THIN_LIT,rgb,alpha,white);
        thin.row(x1+dx*w,y1+dy*w,-dy,dx,w*.3f,THIN,THIN_LIT,rgb,0,0);
        thin.next();
    }
    /** Something thrown: it slows down in the air and falls. */
    private void thrown(float x,float y,float a,float v,float h,float drag,float fall,float life,float w,int rgb,float alpha,float white) {
        if(h<=0 || h>=life)return;
        float e=exp(-drag*h),way=v*(1-e)/drag,vx=v*cos(a)*e,vy=v*sinus(a)*e+fall*h;
        float px=x+cos(a)*way,py=y+sinus(a)*way+fall*h*h/2;
        float speed=(float)Math.sqrt(vx*vx+vy*vy),tail=Math.min(Math.max(8,Math.min(120,speed*.055f)),4+.8f*Math.abs(way))/Math.max(1,speed),old=h/life;
        streak(px-vx*tail,py-vy*tail,px,py,w*(1-.5f*old),rgb,alpha*(1-old*old),white*(1-old));
    }
    /** Small sparks that go up slowly. */
    private void embers(float t,int rgb,int pale,float alpha) {
        if(alpha<.02f)return;
        for(int i=0;i<44;i++) {
            float u=die(i)+t*(.10f+.12f*die(i+50)),p=u-(int)u;
            float x=CX+both(i+100)*560+26*sin(t*.35f+die(i+150)),y=1880-1500*p,flicker=.6f+.4f*sin(t*(1.4f+die(i+200))+die(i));
            streak(x,y+10+16*die(i+250),x+both(i+300)*4,y,2.2f+3.4f*die(i+350),i%3==0?pale:rgb,alpha*flicker*sin(p*.5f),.5f);
        }
    }

    // ---- Strength: it lands so hard that the ground breaks

    private static final int CRACKS=13,BITS=9;
    private final float[] crackX=new float[CRACKS*BITS],crackY=new float[CRACKS*BITS],crackLong=new float[CRACKS];
    {
        for(int k=0;k<CRACKS;k++) {
            float a=TAU*(k+.36f*both(k+700))/CRACKS,far=520+560*die(k+720);
            crackLong[k]=far;
            for(int j=0;j<BITS;j++) {
                float r=70+(far-70)*j/(BITS-1),b=a+(j==0?0:both(k*BITS+j+740)*.15f*(1-.62f*j/BITS));
                crackX[k*BITS+j]=cos(b)*r;crackY[k*BITS+j]=sinus(b)*r;
            }
        }
    }
    private void cracks(float cx,float cy,float grown,float hot,float glowing) {
        for(int k=0;k<CRACKS;k++) {
            float seen=grown*(BITS-1);
            for(int layer=0;layer<2;layer++) {
                Strips s=layer==0?soft:thin;
                s.next();
                for(int j=0;j<BITS;j++) {
                    int at=k*BITS+j,to=j<BITS-1?at+1:at,from=j>0?at-1:at;
                    float x=crackX[at],y=crackY[at],nx=-(crackY[to]-crackY[from]),ny=crackX[to]-crackX[from],n=(float)Math.sqrt(nx*nx+ny*ny);
                    float thick=1-(float)j/(BITS-1),lit=j>seen+1?0:Math.min(1,Math.max(0,seen+1-j));
                    if(layer==0)s.row(cx+x,cy+y,nx/n,ny/n,22+40*thick,LINE,LINE_LIT,INK[0][1],glowing*.55f*lit*(.35f+.65f*thick),0);
                    else s.row(cx+x,cy+y,nx/n,ny/n,1.5f+(5.5f+5*hot)*thick*(.7f+.3f*die(at)),THIN,THIN_LIT,INK[0][hot>.25f?2:0],glowing*lit*(.5f+.5f*thick),.25f+.75f*hot);
                }
                s.next();
            }
        }
    }
    private void strength(Canvas c,float t,float light) {
        float h=t-HIT;
        begin();
        if(h<0) {
            float heat=ramp(t,.05f,HIT-.25f)*(1-ramp(t,HIT-.22f,HIT-.06f));                  // dark for a moment, then it lands
            glow(c,CX,CY+30,300+190*heat,220+120*heat,INK[0][1],.62f*heat,0);
            embers(t,INK[0][0],INK[0][2],.75f*heat);
            // The ground gives way under it already.
            cracks(CX,CY+10,.10f+.27f*ramp(t,.4f,HIT-.25f),.2f,heat*ramp(t,.4f,.7f)*(.50f+.22f*sin(t*5.3f)*sin(t*3.1f)));
            float close=ramp(t,HIT-.16f,HIT);
            if(close>0)ring(CX,CY,900-560*close,60,INK[0][0],.28f*close,.2f);
        } else {
            float flash=exp(-h*8);
            glow(c,CX,CY+20,620+380*flash,440+420*flash,INK[0][1],light*(.52f+.07f*sin(h*.6f)+.45f*flash),0);
            if(flash>.03f)glow(c,CX,CY,760,520,INK[0][2],.75f*flash,1);
            cracks(CX,CY+10,out(h/.16f),exp(-h*4.5f),light*(.42f+.62f*exp(-h*1.5f)+.07f*sin(h*.6f)));
            ring(CX,CY,260+1150*out(h/.75f),90*(1-.6f*out(h/.75f)),INK[0][0],1.1f*light*(1-ramp(h,.05f,.7f)),.7f*flash);
            ring(CX,CY,200+900*out((h-.09f)/.9f),40,INK[0][1],h<.09f?0:.6f*light*(1-ramp(h,.1f,.9f)),0);
            for(int i=0;i<96;i++) {
                float a=-TAU/4+both(i+400)*(i%4==0?2.9f:1.45f);
                thrown(CX+both(i+500)*330,CY+80*both(i+600),a,600+1900*die(i+410)*die(i+420),h-.02f*die(i),1.5f,1250,.8f+1.3f*die(i+430),3+5*die(i+440),
                        INK[0][i%5==0?2:i%2],light,.9f*exp(-h*3));
            }
            embers(t,INK[0][0],INK[0][2],.8f*light*ramp(h,.1f,.9f));
        }
        send(c);
    }

    // ---- Power: it gathers, and strikes

    /** How far a flash of lightning is beside its straight way. */
    private static float jag(int seed,float i,float wide) {
        float a=lerp(seed,i/5),b=lerp(seed+300,i/2),d=both(seed+600+(int)i);
        return wide*(.62f*a+.30f*b+.13f*d);
    }
    private static float lerp(int seed,float x){int k=(int)x;float f=x-k;return both(seed+k)*(1-f)+both(seed+k+1)*f;}
    private void bolt(float x0,float y0,float x1,float y1,int bits,int seed,float wide,float w,float alpha,float white) {
        if(alpha<.02f)return;
        float dx=x1-x0,dy=y1-y0,far=(float)Math.sqrt(dx*dx+dy*dy);
        if(far<1)return;
        float nx=-dy/far,ny=dx/far;
        for(int layer=0;layer<2;layer++) {
            Strips s=layer==0?soft:thin;
            s.next();
            for(int i=0;i<=bits;i++) {
                float u=(float)i/bits,off=jag(seed,i,wide)*Math.min(1,5*Math.min(u,1-u)+.05f),end=.35f+.65f*Math.min(1,8*(1-u));
                float x=x0+dx*u+nx*off,y=y0+dy*u+ny*off;
                if(layer==0)s.row(x,y,nx,ny,w*7,LINE,LINE_LIT,INK[1][1],alpha*.6f*end,0);
                else s.row(x,y,nx,ny,w*end,THIN,THIN_LIT,INK[1][0],alpha,white);
            }
            s.next();
        }
    }
    /** A ring of electricity. */
    private void coil(float r,int seed,float wide,float w,float alpha,float white) {
        if(alpha<.02f || r<8)return;
        for(int layer=0;layer<2;layer++) {
            Strips s=layer==0?soft:thin;
            s.next();
            for(int i=0;i<=64;i++) {
                int k=i&63;
                float a=TAU*i/64,seam=Math.min(1,Math.min(k,64-k)/5f),q=r+jag(seed,k,wide)*seam,x=cos(a),y=sinus(a);
                float part=.45f+.55f*Math.abs(lerp(seed+900,k/6f))*seam+.2f*(1-seam);
                if(layer==0)s.row(CX+x*q*1.35f,CY+y*q,x,y,w*7,LINE,LINE_LIT,INK[1][1],alpha*.5f*part,0);
                else s.row(CX+x*q*1.35f,CY+y*q,x,y,w,THIN,THIN_LIT,INK[1][0],alpha*part,white);
            }
            s.next();
        }
    }
    private void power(Canvas c,float t,float light) {
        float h=t-HIT;
        int step=(int)(t*16);                              // a new way 16 times a second: more is only noise
        begin();
        if(h<0) {
            float charge=ramp(t,.05f,HIT-.2f),shut=ramp(t,HIT-.2f,HIT-.03f);
            glow(c,CX,CY,(260+230*charge)*(1-.6f*shut),(180+190*charge)*(1-.6f*shut),INK[1][1],.7f*charge*(1-.5f*shut),0);
            for(int i=0;i<110;i++) {
                float u=die(i+20)+t*(.75f+.5f*die(i+140))+.5f*charge*charge,p=u-(int)u,a=TAU*(i+die(i+260))/110;
                float r=300+980*(1-p)*(1-p*.4f),tail=40+190*p*charge;
                streak(CX+cos(a)*(r+tail)*1.1f,CY+sinus(a)*(r+tail),CX+cos(a)*r*1.1f,CY+sinus(a)*r,2+3.5f*die(i+380),INK[1][i%3],
                        charge*(1-shut)*4*p*(1-p),.3f+.5f*p);
            }
            float r=(290+18*sin(t*2))*(1-.93f*shut);
            coil(r,step*37,(26+70*charge)*(1-shut*.7f),2.5f+3.5f*charge,charge,.5f+.4f*charge);
            coil(r*1.12f,step*53+400,(20+90*charge)*(1-shut*.7f),1.6f+2*charge,.6f*charge*(1-shut),.3f);
        } else {
            float flash=exp(-h*9),beam=h<.06f?1:h<.12f?.45f:h<.3f?.95f*(1-(h-.12f)/.18f)+.05f:0;
            glow(c,CX,CY,560+500*flash,420+700*flash,INK[1][1],light*(.54f+.07f*sin(h*.6f)+.35f*flash),0);
            if(flash>.03f)glow(c,CX,CY,560,900,INK[1][2],.7f*flash,1);
            int way=(int)(h/.06f)*71;
            bolt(CX+130,-40,CX+10,CY-110,20,way,170,11,beam,1);
            bolt(CX-20,CY+120,CX-110,1960,20,way+31,190,10,beam,1);
            bolt(CX+70,CY-420,CX+640,CY-60,12,way+77,110,5,beam*.8f,.8f);
            bolt(CX-60,CY+330,CX-660,CY+520,12,way+93,120,5,beam*.8f,.8f);
            bolt(CX+30,CY-600,CX-560,CY-330,12,way+121,120,4,beam*.7f,.8f);
            ring(CX,CY,240+1150*out(h/.6f),60,INK[1][0],.8f*light*(1-ramp(h,.05f,.55f)),.4f);
            for(int i=0;i<130;i++) {
                float a=TAU*(i+die(i+520))/130,k=2.3f,e=exp(-k*h),v=700+2900*die(i+640)*die(i+650),r=250+v*(1-e)/k,tail=v*e*.075f;
                streak(CX+cos(a)*Math.max(200,r-tail),CY+sinus(a)*Math.max(200,r-tail),CX+cos(a)*r,CY+sinus(a)*r,2.2f+4.2f*die(i+660),INK[1][i%3],
                        light*(.25f+.75f*die(i+670))*exp(-h*1.05f)*Math.min(1,h*20),.8f*exp(-h*2));
            }
            // What is left of it plays round the number.
            float slot=h/.19f;
            for(int k=0;k<4;k++) {
                float s=slot+k*.27f;
                int n=(int)s*4+k;
                float f=s-(int)s,a=TAU*die(n*7+31),far=330+330*die(n*7+33);
                float x0=CX+cos(a)*430,y0=CY+sinus(a)*215;
                if(h>.18f)bolt(x0,y0,x0+cos(a+both(n*7+35)*.7f)*far,y0+sinus(a+both(n*7+35)*.7f)*far,10,n*19,90,4.4f,light*(1-f)*(1-f*.6f)*exp(-h*.22f),.85f);
            }
            float calm=light*ramp(h,.2f,.6f)*exp(-h*.16f);
            coil(335+26*sin(h*.8f),step*37,64,3.2f,.85f*calm,.75f);
            coil(372+20*sin(h*.6f+.4f),step*53+400,80,2,.45f*calm,.3f);
        }
        send(c);
    }

    // ---- Volume: it rises to the old mark, pushes, and runs over it

    private static final int WAVES=30,DEEP=7;
    private static final float[] DOWN={-46,-5,0,26,170,560,1},DOWN_LIT={0,.55f,1,.93f,.84f,.80f,.86f},FOAM={0,.9f,.75f,.16f,0,0,0},DARK={0,0,0,.02f,.30f,.62f,.84f};
    private final float[] sea=new float[(WAVES+1)*DEEP*2];
    private final int[] seaInk=new int[(WAVES+1)*DEEP];
    static float level(float t) {
        float h=t-HIT;
        if(h<0)return 1990-(1990-MARK-16)*(1-(float)Math.pow(1-ramp(t,.05f,HIT-.22f),1.6f));
        return 470+(MARK+16-470)*exp(-3.3f*h)*(cos(4.6f*h)+.4f*sinus(4.6f*h));
    }
    private static float wave(float x,float t,float rough,float turn) {
        float u=x/1080;
        return rough*(24*sin(u*.8f+t*.42f+turn)+13*sin(u*1.9f-t*.71f+turn*2)+6*sin(u*4.1f+t*1.15f));
    }
    private float surface(float x,float t,float turn) {
        float h=t-HIT,rough=h<0?.75f:.8f+2.6f*exp(-2.1f*h);
        float y=level(t)+wave(x,t,rough,turn);
        if(h<0)y+=26*ramp(t,HIT-.35f,HIT)*(1-1.9f*hill((x-CX)/560));                         // it presses against the mark
        else {
            float far=Math.abs(x-CX)/540-2.1f*h;                                              // and breaks through in the middle
            y-=250*exp(-2.4f*h)*exp(-far*far*5);
        }
        return y;
    }
    private void sea(Canvas c,float t,float light,float turn,float lower,float strong,int rgb,int deep) {
        for(int i=0,v=0;i<=WAVES;i++) {
            float x=1080f*i/WAVES,y=surface(x,t,turn)+lower,shine=.72f+.28f*sin(x/1080*1.3f-t*.35f+turn);
            for(int k=0;k<DEEP;k++,v++) {
                sea[2*v]=x;sea[2*v+1]=k==DEEP-1?Math.max(1960,y+700):y+DOWN[k];
                int ink=k<3?rgb:k==3?mix(rgb,deep,.25f):mix(deep,0x01030c,DARK[k]);
                seaInk[v]=tone(ink,FOAM[k]*shine,light*strong*DOWN_LIT[k]);
            }
        }
        c.drawBitmapMesh(plain,DEEP-1,WAVES,sea,0,seaInk,0,over);
    }
    private static int mix(int a,int b,float f) {
        int all=0;
        for(int s=0;s<=16;s+=8){int x=a>>s&255,y=b>>s&255;all|=(int)(x+(y-x)*f)<<s;}
        return all;
    }
    /** The mark of the old best at x, seen from the text above it. */
    static float mark(float t,float x){return MARK-(t>=HIT?0:30*ramp(t,HIT-.3f,HIT)*hill((x-CX)/520));}

    private void volume(Canvas c,float t,float light) {
        float h=t-HIT,flash=h<0?0:exp(-h*6);
        begin();
        glow(c,CX,level(t)-40,900,420,INK[2][1],light*(.30f+.45f*flash),0);
        sea(c,t,light*ramp(t,0,.15f),.37f,-38,.55f,INK[2][1],0x0838c8);
        sea(c,t,light*ramp(t,0,.15f),0,0,1,INK[2][0],INK[2][1]);
        // What shines through from below.
        for(int i=0;i<34;i++) {
            float u=die(i+800)+t*(.16f+.22f*die(i+840)),p=u-(int)u,x=CX+both(i+880)*520+18*sin(t*.5f+die(i)),y=1930-(1930-level(t)-70)*p;
            soft.blob(x,y,5+11*die(i+920),5+11*die(i+920),INK[2][2],light*.38f*sin(p*.5f)*ramp(t,.2f,.6f),.4f);
        }
        if(h<0) {
            float seen=ramp(t,.1f,.35f),strain=ramp(t,HIT-.35f,HIT-.05f);
            for(int k=0;k<2;k++) {
                thin.next();
                for(int i=0;i<=24;i++) {
                    float x=50+980f*i/24;
                    thin.row(x,mark(t,x)+(k==0?0:.5f),0,1,k==0?3.2f+2*strain:11,THIN,THIN_LIT,k==0?0xffffff:GOLD,seen*(k==0?.95f:.35f*strain),1);
                }
                thin.next();
            }
        } else {
            float gone=1-ramp(h,0,.34f);
            for(int side=-1;side<=1;side+=2) {                                               // it snaps: both ends fly off
                float from=CX+side*(40+900*out(h/.4f)),far=CX+side*(490+500*out(h/.4f));
                streak(far,MARK-90*h,from,MARK-side*30*h-190*h,5,GOLD,gone,.8f);
            }
            if(flash>.03f)glow(c,CX,MARK-60,700,330,INK[2][2],.8f*flash,1);
            ring(CX,MARK-60,120+1100*out(h/.7f),70,INK[2][0],.7f*(1-ramp(h,.05f,.6f)),.5f);
            for(int i=0;i<74;i++) {
                float a=-TAU/4+both(i+1000)*1.05f,v=900+1700*die(i+1080)*(1-.35f*Math.abs(both(i+1000)));
                thrown(CX+both(i+1160)*300,MARK-90-60*die(i+1200),a,v,h-.12f*die(i+1240),.75f,1900,1.2f+.8f*die(i+1320),4+8*die(i+1400),INK[2][i%4==0?2:0],light*.95f,.65f);
            }
        }
        send(c);
    }

    // ---- several at once

    /** Fireworks: where, after how many hundredths of a second, and how large in percent. */
    private static final int[][] SHOTS={{540,330,0,115},{205,520,22,85},{890,640,40,95},{300,1560,58,90},{800,1640,76,105},{170,1080,98,75},{905,250,116,90},{540,1500,138,80}};
    private void many(Canvas c,float t,Kind[] kinds,float[] row,float light) {
        int n=kinds.length;
        float all=t-lands(n,n-1)-FINALE;
        begin();
        for(int k=0;k<n;k++) {
            float h=t-lands(n,k);
            if(h<-.12f)continue;
            int[] ink=INK[kinds[k].ordinal()];
            float flash=h<0?0:exp(-h*8);
            glow(c,CX,row[k]-50,430+400*flash,150+170*flash,ink[1],h<0?0:light*(.44f+.55f*flash),0);
            if(h<0)continue;
            ring(CX,row[k]-50,150+850*out(h/.6f),50,ink[0],light*.9f*(1-ramp(h,.04f,.55f)),.6f*flash);
            for(int i=0;i<44;i++) {
                int side=(i&1)*2-1;
                float a=(side>0?0:TAU/2)+both(i+k*50+1500)*.75f;
                thrown(CX+side*(150+170*die(i+1600)),row[k]-50+50*both(i+1650),a,400+1900*die(i+k*50+1700)*die(i+1800),h,1.8f,900,.6f+.8f*die(i+1750),3+5*die(i+1850),
                        ink[i%3],light,.8f*exp(-h*3));
            }
        }
        if(all>0) {
            if(all<.5f)glow(c,CX,CY,1000,1000,GOLD,.42f*exp(-all*7),.5f);
            for(int b=0;b<SHOTS.length;b++) {
                float h=all-SHOTS[b][2]/100f;
                if(h<=0 || h>1.7f)continue;
                float x=SHOTS[b][0],y=SHOTS[b][1],large=SHOTS[b][3]/100f;
                int[] ink=INK[kinds[b%n].ordinal()];
                soft.blob(x,y,300*large*out(h/.1f),300*large*out(h/.1f),ink[1],light*.8f*exp(-h*5),.3f);
                for(int i=0;i<48;i++) {
                    float a=TAU*(i+.6f*die(i+b*50+60))/48,v=(i%3==0?800:1500)+420*die(i+b*50+90);
                    thrown(x,y,a,large*v,h,2.7f,300,1.1f+.6f*die(i+b*50+120),4.5f+4*die(i),i%4==0?GOLD:ink[i&1],light*1.1f,.9f*exp(-h*1.8f));
                }
            }
            for(int i=0;i<70;i++) {                                                          // gold comes down
                float h=all-.1f-1.1f*die(i+10),y=-30+h*(330+300*die(i+210)),x=1080*die(i+410)+40*sin(h*.6f+die(i));
                if(h>0 && y<1950)streak(x,y-20-14*die(i+610),x+3*both(i),y,2.5f+4*die(i+810),i%4==0?0xffffff:GOLD,light*(.45f+.55f*Math.abs(sin(h*1.7f+die(i+90)))),.35f);
            }
        }
        send(c);
    }
}
