package local.locallift.pc.mcb.simulator;

import java.util.ArrayList;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** What a lifter's hands do: one row per reading. Inches of cable, inches a second. */
final class Motion {
    static final int DT=20;
    static final class Row {
        long t; double left,right,speed; boolean docked; int rep;
    }
    final ArrayList<Row> rows=new ArrayList<>();
    /** Rows of a given motion are sent only at their own times, with a flat weight, exactly as written. */
    boolean stream;
    /** ms from the start: the lifter presses the button, -1 never. */
    long offAt=-1;
    double spotAt[]={},spotLb[]={};          // from the lift of rep n on: pounds taken off by the board
    int reps;
    long length(){return rows.isEmpty()?0:rows.get(rows.size()-1).t;}

    /** Same curve as in trainer-app/tools/make_test_data.py, so "5 reps, 12 to 56 in" is its first motion. */
    private double at;                       // motor position = left + right
    private int rep;
    private void move(double seconds,double to,int side) {
        int n=Math.max(1,(int)Math.rint(seconds*1000/DT));
        double from=at;
        for(int i=1;i<=n;i++) {
            double u=i/(double)n,q=from+(to-from)*(1-Math.cos(Math.PI*u))/2;
            Row r=new Row();
            r.t=length()+DT;r.speed=round((to-from)*Math.PI/2*Math.sin(Math.PI*u)/seconds);
            q=round(q);
            r.left=side==1?0:side==0?q:q/2;r.right=q-r.left;r.docked=q==0;r.rep=rep;
            rows.add(r);
        }
        at=to;
    }
    static double round(double v){return Math.rint(v*100)/100+0.0;}

    static double num(JSONObject o,String k,double d,double min,double max) {
        double v=o.optDouble(k,d);
        if(Double.isNaN(v) || v<min || v>max)throw new IllegalArgumentException(k);
        return v;
    }
    /** n reps. low/range in motor inches (both cables together). side both|left|right|alt. start low|high.
     *  half: this share of the last lift is done, then the hands stop. then stay|button|dock. from: where the cables are now. */
    static Motion reps(JSONObject o,double from) {
        Motion m=new Motion();
        int n=(int)num(o,"n",8,0,100);
        double up=num(o,"up",1,.1,20),hold=num(o,"hold",.2,0,60),down=num(o,"down",1.6,.1,20),rest=num(o,"rest",.3,0,60);
        double low=num(o,"low",12,0,100),high=low+num(o,"range",44,.5,150),lift=num(o,"lift",1,.1,10);
        double half=num(o,"half",0,0,1);
        String side=o.optString("side","both");
        boolean alt="alt".equals(side),top="high".equals(o.optString("start","low"));
        int s="left".equals(side)?0:"right".equals(side)?1:2;
        String[] partial=o.optString("partial","").split(",");
        double[] share=new double[n+1];
        java.util.Arrays.fill(share,1);
        for(String p:partial)if(p.contains(":")){String[] v=p.split(":");share[Integer.parseInt(v[0])]=Double.parseDouble(v[1]);}
        m.at=from;m.reps=n;
        double begin=top?high:low;
        m.move(lift*(top?1.2:1),begin,s);m.move(.5,begin,s);
        for(int i=1;i<=n;i++) {
            m.rep=i;
            double far=top?high-(high-low)*share[i]:low+(high-low)*share[i];
            if(alt) {m.pullOne(i%2,low,far,up,hold,down,rest);continue;}
            m.move(top?down:up,far,s);
            if(hold>0)m.move(hold,far,s);
            m.move(top?up:down,begin,s);
            if(rest>0)m.move(rest,begin,s);
        }
        if(half>0){m.rep=n+1;m.move((top?down:up)*half,top?high-(high-low)*half:low+(high-low)*half,s);}
        String then=o.optString("then","stay");
        double wait=num(o,"wait",0,0,600);
        if(wait>0)m.move(wait,m.at,s);
        if("button".equals(then))m.offAt=m.length()+DT;
        else if("dock".equals(then)){m.move(1,0,s);m.move(num(o,"docked",0,0,600)+.02,0,s);}
        else if(!"stay".equals(then))throw new IllegalArgumentException("then");
        String[] cut=o.optString("cut","").split(",");
        m.cuts(cut);
        return m;
    }
    /** One side pulls while the other stays where it is. */
    private void pullOne(int side,double low,double far,double up,double hold,double down,double rest) {
        int first=rows.size();
        double from=at;
        move(up,far,2);if(hold>0)move(hold,far,2);move(down,from,2);if(rest>0)move(rest,from,2);
        for(int i=first;i<rows.size();i++) {
            Row r=rows.get(i);
            double q=r.left+r.right;
            r.left=side==1?q-low/2:low/2;r.right=q-r.left;
        }
    }
    private void cuts(String[] list) {
        ArrayList<double[]> all=new ArrayList<>();
        for(String c:list)if(c.contains(":")){String[] v=c.split(":");all.add(new double[]{Double.parseDouble(v[0]),Double.parseDouble(v[1])});}
        spotAt=new double[all.size()];spotLb=new double[all.size()];
        for(int i=0;i<all.size();i++){spotAt[i]=all.get(i)[0];spotLb[i]=all.get(i)[1];}
    }
    /** Hands go straight to one place. */
    static Motion move(double from,double to,double seconds,int side) {
        Motion m=new Motion();m.at=from;m.move(seconds,to,side);return m;
    }
    /** {"rows":[[t,position,speed(,docked)],...],"left":share,"rackAt":ms,"spot":[[ms,lb],...]}: a motion row by row. */
    static Motion stream(JSONObject o) throws JSONException {
        Motion m=new Motion();m.stream=true;
        JSONArray a=o.getJSONArray("rows");
        double share=o.optDouble("left",.5);
        for(int i=0;i<a.length();i++) {
            JSONArray x=a.getJSONArray(i);
            Row r=new Row();
            r.t=x.getLong(0);
            double q=x.getDouble(1);
            r.left=share==1?q:q*share;r.right=q-r.left;r.speed=x.getDouble(2);
            r.docked=x.length()>3?x.optInt(3,x.optBoolean(3)?1:0)==1:q==0;
            if(r.t<0 || r.t%DT!=0 || (i>0 && r.t<=m.rows.get(i-1).t))throw new IllegalArgumentException("row time");
            m.rows.add(r);
        }
        if(m.rows.isEmpty() || m.rows.size()>60000)throw new IllegalArgumentException("rows");
        m.offAt=o.optLong("rackAt",-1);
        JSONArray s=o.optJSONArray("spot");
        if(s!=null){m.spotAt=new double[s.length()];m.spotLb=new double[s.length()];
            for(int i=0;i<s.length();i++){m.spotAt[i]=s.getJSONArray(i).getDouble(0);m.spotLb[i]=s.getJSONArray(i).getDouble(1);}}
        return m;
    }
}
