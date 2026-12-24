package app.homegym;

import android.graphics.Bitmap;

/** Four colours of the song, out of its cover. A grey cover, or none, gets four that go together.
 *  One turn runs through all four and back, so there is no seam and no jump. */
final class LightColors {
    static final int[][] SETS={
        {0x4075ff,0x9043ff,0xff4097,0xff965f},
        {0x0adcca,0x1596ff,0x722eff,0xed4eff},
        {0x7d40ff,0xff247a,0xff6221,0xffc855},
        {0x13b7ff,0x6241ff,0xf14fff,0xff7272}
    };
    private final int[] ramp=new int[256],deep=new int[256];
    private int[] from,to;
    private float mixed=1;

    LightColors(int set){from=to=SETS[set&3];mix();}

    /** The cover comes a moment after the song: change over within a second. */
    void turnTo(int[] four) {
        if(java.util.Arrays.equals(four,to))return;
        int[] now=new int[4];
        for(int i=0;i<4;i++)now[i]=between(from[i],to[i],mixed);
        from=now;to=four;mixed=0;
    }
    void step(float dt) {
        if(mixed>=1)return;
        mixed=Math.min(1,mixed+dt);
        mix();
    }
    int at(float turns){return ramp[(int)(turns*256+262144)&255];}
    /** For a dim surface: orange goes to rose there, as a dim orange is brown. */
    int deep(float turns){return deep[(int)(turns*256+262144)&255];}

    private void mix() {
        for(int i=0;i<256;i++) {
            float place=i<128?i*3/128f:(256-i)*3/128f;                    // there and back
            int k=Math.min(2,(int)place);
            int a=between(from[k],to[k],mixed),b=between(from[k+1],to[k+1],mixed);
            ramp[i]=bright(between(a,b,place-k));
        }
        for(int i=0;i<256;i++) {                                          // from orange over yellow to green dim() jumps: smooth
            int r=0,g=0,b=0;
            for(int k=-7;k<8;k++){int c=dim(ramp[i+k&255]);r+=c>>16;g+=c>>8&255;b+=c&255;}
            deep[i]=r/15<<16|g/15<<8|b/15;
        }
    }
    private static int between(int a,int b,float f) {
        int color=0;
        for(int s=0;s<=16;s+=8){int x=a>>s&255,y=b>>s&255;color|=Math.round(x+(y-x)*f)<<s;}
        return color;
    }
    /** Half way between two far colours is mud. As bright as they are, it is a pale light. */
    private static int bright(int rgb) {
        int most=Math.max(rgb>>16&255,Math.max(rgb>>8&255,rgb&255));
        if(most==0)return 0;
        return (rgb>>16&255)*255/most<<16|(rgb>>8&255)*255/most<<8|(rgb&255)*255/most;
    }

    static int dim(int rgb) {
        int r=rgb>>16&255,g=rgb>>8&255,b=rgb&255;
        int yellow=Math.min(r,g)-b;                                       // that part becomes blue: orange goes to rose
        if(yellow>0) {
            if(r>=g)g-=yellow;else r-=yellow;
            b+=yellow*9/10;
        }
        int pale=Math.min(r,Math.min(g,b))*3/4;                           // and white in it is only grey
        return 255*(r-pale)/(255-pale)<<16|255*(g-pale)/(255-pale)<<8|255*(b-pale)/(255-pale);
    }

    static int[] of(Bitmap cover,int set) {
        if(cover==null || cover.isRecycled())return SETS[set&3];
        Bitmap small=Bitmap.createScaledBitmap(cover,24,24,true);
        int[] dots=new int[24*24];
        small.getPixels(dots,0,24,0,0,24,24);
        if(small!=cover)small.recycle();
        int[] found=pick(dots);
        return found==null?SETS[set&3]:found;
    }

    /** The strongest hues, at least 36 degrees from each other, made vivid and put in the order of the colour circle. */
    static int[] pick(int[] dots) {
        float[] much=new float[36];
        float all=0;
        for(int dot:dots) {
            int r=dot>>16&255,g=dot>>8&255,b=dot&255,most=Math.max(r,Math.max(g,b)),least=Math.min(r,Math.min(g,b));
            float s=most==0?0:(most-least)/(float)most,v=most/255f;
            if(s<.28f || v<.22f)continue;
            much[(int)(hue(r,g,b)/10)%36]+=s*v;all+=s*v;
        }
        if(all<dots.length*.03f)return null;
        float[] smooth=new float[36];
        for(int i=0;i<36;i++)smooth[i]=much[i]+.5f*(much[(i+1)%36]+much[(i+35)%36]);
        int[] hues=new int[4];
        int n=0;
        float first=0;
        while(n<4) {
            int best=-1;
            for(int i=0;i<36;i++) {
                boolean near=false;
                for(int k=0;k<n;k++)near|=apart(hues[k],i*10+5)<36;
                if(!near && (best<0 || smooth[i]>smooth[best]))best=i;
            }
            if(best<0 || smooth[best]<=0 || n>0 && smooth[best]<first*.14f)break;
            if(n==0)first=smooth[best];
            hues[n++]=best*10+5;
        }
        // A cover of one or two colours: their neighbours on the circle.
        for(int i=0,known=n;n<4;i++)hues[n++]=(hues[i%known]+(i/known%2==0?28:332)+i/known/2*28)%360;
        java.util.Arrays.sort(hues);
        int start=0,gap=-1;                                               // the widest gap is where the row of colours ends
        for(int i=0;i<4;i++) {
            int d=(hues[(i+1)&3]-hues[i]+360)%360;
            if(d>gap){gap=d;start=(i+1)&3;}
        }
        int[] out=new int[4];
        for(int i=0;i<4;i++)out[i]=vivid(hues[(start+i)&3]);
        return out;
    }
    private static int apart(int a,int b){int d=Math.abs(a-b)%360;return Math.min(d,360-d);}
    static float hue(int r,int g,int b) {
        int most=Math.max(r,Math.max(g,b)),least=Math.min(r,Math.min(g,b));
        float d=most-least;
        if(d==0)return 0;
        float h=most==r?(g-b)/d:most==g?2+(b-r)/d:4+(r-g)/d;
        return (h*60+360)%360;
    }
    /** Full light. Yellow and green a little paler: at full strength they look poisonous beside the rest. */
    private static int vivid(int hue) {
        float s=hue>48 && hue<165?.68f:.82f;
        int color=0;
        for(int i=0;i<3;i++) {
            float k=(i==0?5:i==1?3:1)+hue/60f;
            k%=6;
            float x=1-s*Math.max(0,Math.min(1,Math.min(k,4-k)));
            color|=Math.round(255*x)<<(16-8*i);
        }
        return color;
    }
}
