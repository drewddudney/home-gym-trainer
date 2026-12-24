package app.homegym;

import android.graphics.Bitmap;
import android.graphics.Canvas;

/** Pulse, Disco, Flight and Edge: lights that go with the sound itself.
 *  Beats move colour and depth. Never switch the panel on and off. */
final class StageLight extends LightMesh {
    private float drift,turn,ball,way;                     // turns of the colours, of the mirror ball, and the way flown
    private long last;

    StageLight(LightColors colors){super(colors);}

    /** open: nothing but black behind. Over the video its middle stays free. */
    void paint(Canvas c,LightScene.Mode mode,LightScene.Motion m,long now,float light,boolean open,float height) {
        float dt=last==0?0:Math.min(.07f,(now-last)/1000f);
        last=now;
        size(height);
        float rep=sin(m.rep*.5f);
        // A beat pushes the colours on, softly: the light stays, only its colour goes.
        turn+=dt*(.018f+.03f*m.body+.42f*m.beat+.10f*rep);
        drift+=dt*(.55f+.8f*m.body);
        if(mode==LightScene.Mode.EDGE)edge(c,m,light,rep);
        else if(mode==LightScene.Mode.PULSE)pulse(c,m,light,rep,open);
        else if(mode==LightScene.Mode.DISCO) {
            ball+=dt*(.016f+.035f*m.beat+.05f*rep);
            disco(c,m,light,rep,open);
        } else {
            way+=dt*(.05f+.05f*m.bass+.17f*m.beat+.42f*rep);
            flight(c,m,light,rep,open);
        }
    }

    // ---- Edge: one band of light along the rounded border of the screen

    private static final int TOP=12,LONG=22,BEND=6,ROWS=2*(TOP+LONG+2*BEND),ACROSS=5;
    /** From the border to the end of the glow: where, how bright, and how much white is in it. */
    private static final float[] IN={0,.045f,.15f,.36f,.66f,1},LIT={1,.80f,.47f,.19f,.05f,0},PALE={.62f,.30f,.05f,0,0,0};
    private final float[] edge=new float[(ROWS+1)*(ACROSS+1)*2];
    private final int[] edgeInk=new int[(ROWS+1)*(ACROSS+1)];
    private final float[] ex=new float[ROWS+1],ey=new float[ROWS+1],nx=new float[ROWS+1],ny=new float[ROWS+1],at=new float[ROWS+1];
    {
        // Once round from the middle of the bottom: a place between the corners, and the way out from there.
        int row=0;
        float[][] corner={{0,1},{0,0},{1,0},{1,1}};
        for(int k=0;k<4;k++) {
            int steps=(k&1)==0?LONG:TOP;
            for(int i=0;i<=BEND;i++) {
                double a=Math.PI/2*(1+k+i/(double)BEND);
                ex[row]=corner[k][0];ey[row]=corner[k][1];
                nx[row]=(float)Math.cos(a);ny[row++]=(float)Math.sin(a);
            }
            for(int i=1;i<steps && row<=ROWS;i++) {
                float f=i/(float)steps;
                float[] b=corner[(k+1)&3];
                ex[row]=corner[k][0]+(b[0]-corner[k][0])*f;ey[row]=corner[k][1]+(b[1]-corner[k][1])*f;
                nx[row]=nx[row-1];ny[row]=ny[row-1];row++;
            }
        }
        ex[ROWS]=ex[0];ey[ROWS]=ey[0];nx[ROWS]=nx[0];ny[ROWS]=ny[0];
        float whole=0;
        for(int i=1;i<=ROWS;i++) {
            float x=(ex[i]-ex[i-1])*950+(nx[i]-nx[i-1])*65,y=(ey[i]-ey[i-1])*1790+(ny[i]-ny[i-1])*65;
            at[i]=whole+=(float)Math.sqrt(x*x+y*y);
        }
        for(int i=1;i<=ROWS;i++)at[i]/=whole;
    }

    private void edge(Canvas c,LightScene.Motion m,float light,float rep) {
        float front=(1-m.rep)*1.2f;
        for(int i=0,v=0;i<=ROWS;i++) {
            float s=i==ROWS?0:at[i];
            float wave=.5f*sin(s*2+drift*.11f)+.3f*sin(s*3-drift*.17f)+.2f*sin(s*5+drift*.23f);
            // A finished rep runs up both sides, from the floor to the top.
            float far=Math.abs(s-FLOOR);
            far=2*Math.min(far,1-far)-front;
            float crest=rep<=0?0:rep*(float)Math.exp(-far*far*52);
            float deep=share*(128+92*m.bass+58*m.beat+wave*(46+70*m.body)+150*crest);
            float glow=light*Math.min(1,.74f+.20f*wave+.22f*m.beat+.5f*crest);
            int ink=colors.at(turn+s+.05f*wave),inner=colors.deep(turn+s+.05f*wave);
            for(int k=0;k<=ACROSS;k++,v++) {
                float in=IN[k]*deep,r=share*52+in*.8f;
                edge[2*v]=in+r+(WIDE-2*(in+r))*ex[i]+r*nx[i];
                edge[2*v+1]=in+r+(high-2*(in+r))*ey[i]+r*ny[i];
                edgeInk[v]=tone(k<2?ink:inner,PALE[k]+.35f*crest*LIT[k],glow*LIT[k]);
            }
        }
        c.drawBitmapMesh(plain,ACROSS,ROWS,edge,0,edgeInk,0,over);
    }
    private static final float FLOOR=.919f;                 // the middle of the lower border, on the way round

    // ---- Pulse: curtains of light that cross each other, each with its own part of the sound

    private static final int CURTAINS=5,FOLDS=38;
    private static final float[] HANG={-.10f,-.03f,0,.34f,1},HANG_LIT={0,.40f,1,.30f,0};
    private final Strips silk=new Strips(CURTAINS*(FOLDS+3),5);

    private void pulse(Canvas c,LightScene.Motion m,float light,float rep,boolean open) {
        float t=drift*.075f,cy=high*.415f-share*90*rep;
        mist(c,540,cy,760,share*(470+190*m.bass+90*m.beat),turn,t,light*(open?.36f:.2f)*(1+.5f*m.beat+.5f*rep));
        silk.clear();
        float front=(1-m.beat)*1.15f,crest=(1-m.rep)*1.25f;
        for(int k=0;k<CURTAINS;k++) {
            float loud=k<2?m.bass:k<4?m.body:Math.min(1,m.air*1.5f);
            float swing=share*(64+215*loud),fine=share*(16+70*m.air);
            float down=(k&1)==0?1:-1,go=(k&1)==0?t:-t;
            for(int i=0;i<=FOLDS;i++) {
                float u=i/(float)FOLDS,side=(float)Math.sqrt((2*u-1)*(2*u-1)+.03f);          // round in the middle, no kink
                float taper=.30f+.70f*sin(u*.5f);
                // The beat runs from the middle to both sides. So does a finished rep, slower and higher.
                float beat=m.beat*hill((side-front)*3.2f),up=rep*hill((side-crest)*2.4f);
                float y=cy+share*46*(k-2)*(.4f+taper)
                        +taper*(swing*(1+.5f*beat)*sin(u*(.62f+.13f*k)+go*(1+.2f*k)+k*.21f)
                        +fine*sin(u*(1.7f+.3f*k)-go*2.1f+k*.37f))-share*130*up;
                float hang=share*(150+120*loud+90*beat+130*up)*(.72f+.28f*sin(u*1.3f+go*1.4f+k*.3f));
                int rgb=colors.at(turn+u*.30f+k*.085f);
                silk.row(1140*u-30,y,0,down,hang,HANG,HANG_LIT,rgb,light*(k==0 || k==3?.82f:.52f)*(.55f+.45f*taper+.5f*beat+.5f*up),.62f+.3f*beat);
            }
            silk.next();
        }
        silk.draw(c,plain,add);
    }

    // ---- Disco: colours that pour through each other, and the spots of a mirror ball

    private static final int BELTS=9,FACETS=17,SPOTS=60,DOT=12;
    private final float[] spots=new float[SPOTS*4*2*2];
    private final int[] spotInk=new int[SPOTS*4*2];
    private Bitmap discs;                                  // one soft disc in every fourth field, for one mesh of them all

    private static Bitmap discs() {
        int fields=SPOTS*4-1;
        int[] dots=new int[DOT*DOT*fields];
        for(int n=0;n<SPOTS;n++)for(int y=0;y<DOT;y++)for(int x=0;x<DOT;x++) {
            double dx=(x+.5)/DOT*2-1,dy=(y+.5)/DOT*2-1,r=Math.sqrt(dx*dx+dy*dy);
            double lit=Math.max(0,Math.min(1,(.93-r)/.5));
            dots[((4*n+1)*DOT+y)*DOT+x]=(int)(255*lit*lit*(3-2*lit))<<24|0xffffff;
        }
        return Bitmap.createBitmap(dots,DOT,DOT*fields,Bitmap.Config.ARGB_8888);
    }

    private void disco(Canvas c,LightScene.Motion m,float light,float rep,boolean open) {
        lay();
        float t=drift*.045f;
        for(int j=0,v=0;j<=GY;j++) {
            float y=j/(float)GY*1.78f;
            for(int i=0;i<=GX;i++,v++) {
                float x=i/(float)GX;
                float a=sin(x*.55f+t+.17f*sin(y*.62f-t*1.3f));
                float b=sin(y*.52f-t*.8f+.20f*sin(x*.66f+t*1.1f)+.3f);
                float d=sin((x+y)*.41f+t*.6f+.6f);
                float lit=.45f+.18f*a*b+.14f*d+.12f*m.bass+.10f*rep;
                if(!open) {                                              // the person in the video stays to be seen
                    float ox=(x-.5f)*1.9f,oy=(y-.82f)*1.15f;
                    lit*=Math.min(1,.34f+.62f*(ox*ox+oy*oy));
                }
                fieldInk[v]=tone(colors.deep(turn+.17f*a+.14f*b+.07f*d),0,light*Math.max(.05f,Math.min(.66f,lit)));
            }
        }
        c.drawBitmapMesh(plain,GX,GY,field,0,fieldInk,0,over);
        float cy=high*.34f,wall=high*.32f;
        int n=0;
        for(int belt=0;belt<BELTS;belt++) {
            float tan=-1.05f+belt*.40f+.025f*belt*belt;                   // where this belt of mirrors shines on the wall
            for(int k=0;k<FACETS && n<SPOTS;k++) {
                float s=(k+.37f*belt+.12f*sin(k*.31f+belt*.17f))/FACETS+ball;
                s-=(float)Math.floor(s);
                if(s>.215f && s<.785f)continue;                          // shines behind you
                float cos=sin(s+.25f),x=540+(high<1000?540:wall)*sin(s)/cos,y=cy+wall*tan/cos;
                if(x<-90 || x>1170 || y<-90 || y>high+90)continue;
                float r=share*(25+7*sin(k*.27f+belt*.4f)+8*m.beat)/(.35f+.65f*cos);
                float lit=light*(cos-.2f)*(.40f+.26f*m.beat+.20f*m.air+.18f*sin(drift*.31f+k*.43f+belt*.29f));
                if(!open)lit*=.6f;
                spot(n++,x,y,r*(1.1f-.1f*cos),r,tone(colors.at(turn+.35f+.13f*belt+.07f*k),.5f,lit));
            }
        }
        if(n==0)return;
        while(n<SPOTS)spot(n++,0,0,0,0,0);                              // the mesh is as long as the picture of the discs
        if(discs==null)discs=discs();
        c.drawBitmapMesh(discs,1,SPOTS*4-1,spots,0,spotInk,0,add);
    }
    /** Two rows of a disc between two points, so the way to the next one has no width. */
    private void spot(int n,float x,float y,float w,float h,int ink) {
        int v=n*8;
        for(int j=0;j<4;j++)for(int k=-1;k<=1;k+=2,v++) {
            spots[2*v]=j==0 || j==3?x:x+w*k;spots[2*v+1]=j<2?y-h:y+h;
            spotInk[v]=ink;
        }
    }

    // ---- Flight: stars that come out of one point, longer the faster it goes, over a thin cloud

    private static final int STARS=170;
    private final float[] stars=new float[STARS*9*2];
    private final int[] starInk=new int[STARS*9];
    private final float[] angle=new float[STARS],begin=new float[STARS],near=new float[STARS],size=new float[STARS];
    {
        java.util.Random dice=new java.util.Random(7);
        for(int i=0;i<STARS;i++) {
            angle[i]=(i+dice.nextFloat())/STARS;           // all round, in no order that shows
            begin[i]=dice.nextFloat();near[i]=26+300*dice.nextFloat()*dice.nextFloat();size[i]=dice.nextFloat();
        }
    }

    private void flight(Canvas c,LightScene.Motion m,float light,float rep,boolean open) {
        float cx=540+86*sin(drift*.021f),cy=high*.40f+share*70*sin(drift*.016f+.2f);
        float reach=share*(1+.22f*m.bass+.16f*m.beat+.2f*rep);
        mist(c,cx,cy,620*reach,760*reach,turn*.6f,drift*.035f,light*(open?1:.6f)*(.20f+.13f*m.bass+.08f*m.beat));
        float stretch=.022f+.05f*m.beat+.02f*m.air+.18f*rep,spin=drift*.006f;
        float edge=(float)Math.hypot(600,Math.max(cy,high-cy));
        for(int i=0;i<STARS;i++) {
            float u=begin[i]+way;
            u-=(int)u;
            float a=angle[i]+spin,dx=sin(a+.25f),dy=sin(a);
            // How far this star goes before it leaves the screen: so nearly every one is always to be seen.
            float out=Math.min(edge,Math.min(600/Math.max(.02f,Math.abs(dx)),(dy>0?high-cy+60:cy+60)/Math.max(.02f,Math.abs(dy))));
            float from=share*near[i];
            if(from>out*.8f)from=out*.8f;
            float z=1-u*(1-from/out),r=from/z;
            float back=Math.max(from/(z+stretch*(.4f+u)),r*.45f);
            float w=share*Math.min(11,(2.3f+1.5f*size[i])*(.8f+.30f/z));
            float lit=light*Math.min(1,u*7)*Math.min(1,(1-u)*9)*(.5f+.5f*u);
            int ink=tone(colors.at(i*.23f+turn*.3f),i%3==0?.86f:.45f,lit);
            star(i,cx+dx*back,cy+dy*back,cx+dx*r,cy+dy*r,dx,dy,w,ink);
        }
        c.drawBitmapMesh(plain,2,STARS*3-1,stars,0,starInk,0,add);
    }
    /** Tail, head and tip. Both ends are points, so the way to the next star has no width. */
    private void star(int i,float tx,float ty,float x,float y,float dx,float dy,float w,int ink) {
        int v=i*9,rgb=ink&0xffffff;
        for(int k=-1;k<=1;k++,v++) {
            stars[2*v]=tx-dx*w;stars[2*v+1]=ty-dy*w;
            stars[2*v+6]=x-dy*w*k;stars[2*v+7]=y+dx*w*k;
            stars[2*v+12]=x+dx*w;stars[2*v+13]=y+dy*w;
            starInk[v]=starInk[v+6]=rgb;
            starInk[v+3]=k==0?ink:rgb;
        }
    }
}
