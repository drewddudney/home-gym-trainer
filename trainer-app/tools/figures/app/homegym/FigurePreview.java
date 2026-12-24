package app.homegym;

import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

/** Contact sheets of the moving drawings on the desktop, with the very mesh the app draws.
 *  FigurePreview OUT.png WIDTH HEIGHT COLUMNS MOMENTS [figure...]     MOMENTS: how many pictures of each loop */
public final class FigurePreview {
    public static void main(String[] a) throws Exception {
        int w=Integer.parseInt(a[1]),h=Integer.parseInt(a[2]),columns=Integer.parseInt(a[3]),moments=Integer.parseInt(a[4]);
        List<String> keys=new ArrayList<>();
        for(int i=5;i<a.length;i++)keys.add(a[i]);
        if(keys.isEmpty())keys.addAll(new TreeSet<>(Figures.keys()));
        int label=22,cw=w*moments+8,ch=h+label+8,lines=(keys.size()+columns-1)/columns;
        BufferedImage out=new BufferedImage(columns*cw,lines*ch,BufferedImage.TYPE_INT_RGB);
        Graphics2D g=out.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setColor(new Color(0x303034));g.fillRect(0,0,out.getWidth(),out.getHeight());
        g.setFont(new Font("SansSerif",Font.PLAIN,14));
        FigureBody body=new FigureBody();
        int most=0;
        for(int i=0;i<keys.size();i++) {
            Figures.Move m=Figures.get(keys.get(i));
            if(m==null){System.err.println("no figure "+keys.get(i));continue;}
            int x=i%columns*cw,y=i/columns*ch;
            float worst=0;
            for(int k=0;k<48;k++){body.set(m,m.length()*k/48);worst=Math.max(worst,body.missed);}
            for(int k=0;k<moments;k++) {
                // the poses themselves and what is between them
                float t=moments==1?m.stillAt():moment(m,k,moments);
                body.draw(m,t,w,h);
                most=Math.max(most,body.rows);
                g.drawImage(paint(body,w,h),x+k*w,y+label,null);
            }
            g.setColor(worst>.012f?new Color(0xff7060):Color.WHITE);
            g.drawString(keys.get(i)+(worst>.012f?"  out of reach "+Math.round(worst*100)+" cm":""),x+6,y+16);
        }
        javax.imageio.ImageIO.write(out,"png",new File(a[0]));
        System.out.println(keys.size()+" figures, at most "+most+" rows");
    }
    private static float moment(Figures.Move m,int k,int moments) {
        if(moments==3 && m.order.length==2)return k==0?0:k==1?m.go[0]*.5f:m.go[0]+m.stay[0]*.5f;
        if(moments==3)return k==0?0:k==1?m.go[0]+m.stay[0]*.5f:m.go[0]+m.stay[0]+m.go[1]+m.stay[1]+m.go[2]+m.stay[2]*.5f;
        return m.length()*k/moments;
    }
    /** Two triangles for each cell, colours blended between the corners, four samples in each pixel. */
    static BufferedImage paint(FigureBody b,int w,int h) {
        int S=2,W=w*S,H=h*S,A=FigureBody.ACROSS;
        float[] r=new float[W*H],g=new float[W*H],bl=new float[W*H];
        for(int j=0;j+1<b.rows;j++)for(int i=0;i+1<A;i++) {
            int p=j*A+i;
            tri(b,p,p+1,p+A,S,W,H,r,g,bl);tri(b,p+1,p+A+1,p+A,S,W,H,r,g,bl);
        }
        BufferedImage out=new BufferedImage(w,h,BufferedImage.TYPE_INT_RGB);
        for(int y=0;y<h;y++)for(int x=0;x<w;x++) {
            float R=0,G=0,B=0;
            for(int k=0;k<S*S;k++){int q=(y*S+k/S)*W+x*S+k%S;R+=r[q];G+=g[q];B+=bl[q];}
            out.setRGB(x,y,c(R/S/S)<<16|c(G/S/S)<<8|c(B/S/S));
        }
        return out;
    }
    private static int c(float v){return Math.max(0,Math.min(255,Math.round(v)));}
    private static void tri(FigureBody b,int i0,int i1,int i2,int S,int W,int H,float[] r,float[] g,float[] bl) {
        int c0=b.ink[i0],c1=b.ink[i1],c2=b.ink[i2];
        if((c0>>>24|c1>>>24|c2>>>24)==0)return;
        float x0=b.xy[2*i0]*S,y0=b.xy[2*i0+1]*S,x1=b.xy[2*i1]*S,y1=b.xy[2*i1+1]*S,x2=b.xy[2*i2]*S,y2=b.xy[2*i2+1]*S;
        float area=(x1-x0)*(y2-y0)-(x2-x0)*(y1-y0);
        if(Math.abs(area)<1e-6f)return;
        int l=(int)Math.max(0,Math.floor(Math.min(x0,Math.min(x1,x2)))),q=(int)Math.min(W-1,Math.ceil(Math.max(x0,Math.max(x1,x2))));
        int t=(int)Math.max(0,Math.floor(Math.min(y0,Math.min(y1,y2)))),o=(int)Math.min(H-1,Math.ceil(Math.max(y0,Math.max(y1,y2))));
        for(int y=t;y<=o;y++)for(int x=l;x<=q;x++) {
            float X=x+.5f,Y=y+.5f;
            float w1=((X-x0)*(y2-y0)-(x2-x0)*(Y-y0))/area,w2=((x1-x0)*(Y-y0)-(X-x0)*(y1-y0))/area,w0=1-w1-w2;
            if(w0<0 || w1<0 || w2<0)continue;
            float a0=(c0>>>24)/255f*w0,a1=(c1>>>24)/255f*w1,a2=(c2>>>24)/255f*w2,al=a0+a1+a2;
            int n=y*W+x;
            r[n]=r[n]*(1-al)+a0*(c0>>16&255)+a1*(c1>>16&255)+a2*(c2>>16&255);
            g[n]=g[n]*(1-al)+a0*(c0>>8&255)+a1*(c1>>8&255)+a2*(c2>>8&255);
            bl[n]=bl[n]*(1-al)+a0*(c0&255)+a1*(c1&255)+a2*(c2&255);
        }
    }
}
