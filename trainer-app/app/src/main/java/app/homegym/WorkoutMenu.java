package app.homegym;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.ListView;
import android.widget.TextView;
import app.homegym.Model.Move;
import app.homegym.Model.Record;
import java.util.Locale;
import static app.homegym.GymScreen.*;

/** Paused transport and a non-destructive look at the workout order. */
final class WorkoutMenu {
    private WorkoutMenu(){}
    private enum Mark { PREVIOUS, REWIND, PLAY, FORWARD, NEXT }

    private static final class Icon extends View {
        private final Mark mark;
        private final MainActivity host;
        private final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        Icon(MainActivity host,Mark mark) {
            super(host);this.host=host;this.mark=mark;
        }
        @Override protected void onDraw(Canvas c) {
            c.translate(getWidth()/2f,getHeight()/2f);
            p.setStyle(Paint.Style.FILL);p.setColor(WHITE);
            if(mark==Mark.PLAY) {
                p.setColor(0xdd282828);
                c.drawCircle(0,0,100,p);
                p.setColor(WHITE);
                c.drawPath(Shapes.closed(-23,-36,30,0,-23,36),p);
            } else if(mark==Mark.REWIND || mark==Mark.FORWARD) {
                int level=c.save();
                if(mark==Mark.FORWARD)c.scale(-1,1);
                p.setStrokeWidth(5);p.setStyle(Paint.Style.STROKE);p.setStrokeCap(Paint.Cap.ROUND);
                c.drawArc(-24,-24,24,24,227,302,false,p);
                c.drawPath(Shapes.open(-20,-25,-20,-13,-8,-13),p);
                c.restoreToCount(level);
                p.setStyle(Paint.Style.FILL);p.setTextAlign(Paint.Align.CENTER);
                p.setTypeface(host.bold);p.setTextSize(18);c.drawText("10",0,7,p);
            } else {
                if(mark==Mark.PREVIOUS)c.scale(-1,1);
                c.drawPath(Shapes.closed(-30,-22,8,0,-30,22),p);
                c.drawPath(Shapes.closed(-18,-22,20,0,-18,22,-9,22,30,0,-9,-22),p);
            }
        }
    }

    static void transport(MainActivity a, FrameLayout v, Record r, Runnable resume,
                          Runnable rewind, Runnable forward) {
        a.tap(place(v,new Icon(a,Mark.PLAY),438,719,204,204),"Resume workout",resume);
        if(rewind!=null && forward!=null) {
            a.tap(place(v,new Icon(a,Mark.REWIND),264,762,124,120),"Add ten seconds of rest",rewind);
            a.tap(place(v,new Icon(a,Mark.FORWARD),692,762,124,120),"Remove ten seconds of rest",forward);
        }
        for(int direction:new int[]{-1,1}) {
            int index=r.move()+direction;
            if(index<0 || index>=r.plan.moves.length)continue;
            int x=direction<0?167:913;
            String name=r.plan.moves[index].name;
            FrameLayout button=a.tile(v,x-103,763,206,157,0,0);
            place(button,new Icon(a,direction<0?Mark.PREVIOUS:Mark.NEXT),37,2,132,112);
            a.center(button,name.toUpperCase(Locale.US),1,103,204,39,13,a.bold,WHITE);
            a.tap(button,"Preview "+name,()->browse(a,index));
        }
    }

    static void browse(MainActivity a,int index) {
        if(a.session==null)return;
        Record r=a.session.snapshot();
        if(!r.paused || r.complete() || index<0 || index>=r.plan.moves.length)return;
        int color=a.color(r.owners[r.owner()]);
        FrameLayout shade=a.tile(a.stage,0,0,1080,1920,0xba000000,0);
        Runnable back=a.back;
        Runnable close=()->{a.stage.removeView(shade);a.back=back;};
        a.back=close;
        shade.setOnClickListener(v->close.run());shade.setContentDescription("Close");
        int h=Math.min(1520,370+154*r.plan.moves.length);
        FrameLayout sheet=a.tile(shade,85,(1920-h)/2,910,h,CARD,38);
        LiftSheet.shield(sheet);
        sheet.setBackground(shape(CARD,38,EDGE));
        a.tile(sheet,414,14,82,5,color,3);
        a.center(sheet,"MOVEMENTS",28,62,854,71,57,a.tall,WHITE);
        a.center(sheet,r.plan.name+"   •   "+r.owners[r.owner()],34,147,842,54,26,a.medium,0xffc9d0d8);
        ListView rows=place(sheet,new ListView(a),30,240,850,h-370);
        rows.setDivider(null);
        rows.setAdapter(new BaseAdapter(){
            public int getCount(){return r.plan.moves.length;}
            public Move getItem(int i){return r.plan.moves[i];}
            public long getItemId(int i){return i;}
            public boolean isEnabled(int pos){return false;}
            public boolean areAllItemsEnabled(){return false;}
            public View getView(int pos,View cached,ViewGroup parent) {
                Move m=getItem(pos);
                FrameLayout item=cached==null?new FrameLayout(a):(FrameLayout)cached;
                item.removeAllViews();
                item.setLayoutParams(new AbsListView.LayoutParams(850,154));
                boolean now=pos==r.move();
                FrameLayout card=a.tile(item,0,2,850,142,pos==index?0xff262e38:0xff12151a,16);
                if(now)a.tile(card,0,9,6,124,color,3);
                if(a.household()) {
                    View art=place(card,PiMedia.cover(a,m),18,12,119,118);
                    art.setClipToOutline(true);
                } else a.center(card,Integer.toString(pos+1),18,12,119,118,49,a.tall,WHITE);
                a.text(card,m.name,167,16,509,56,31,a.semi,WHITE);
                a.text(card,(m.sets>1?m.sets+" × ":"")+m.prescription()
                        +(m.restSeconds>0?"    •    "+m.restSeconds+" sec rest":""),167,76,510,41,22,a.medium,0xffb8c0ca);
                if(now)a.center(card,"CURRENT",668,4,169,46,15,a.bold,color);
                if(!m.unweighted)a.center(card,r.weights[r.owner()][pos]==Session.NEEDS_WEIGHT?"—":r.weights[r.owner()][pos]+" lb",668,now?41:26,169,86,42,a.tall,WHITE);
                return item;
            }
        });
        rows.setSelectionFromTop(index,0);
        a.pill(sheet,"DONE",338,h-98,234,63,DOCK,close);
    }
}
