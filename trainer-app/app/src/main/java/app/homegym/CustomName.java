package app.homegym;

import android.text.TextUtils;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;

import static app.homegym.GymScreen.place;

/** The name of a workout, typed on our own keyboard. Lies over the page it was opened from. */
final class CustomName extends FrameLayout {
    interface Done {void name(String name);}
    private final MainActivity a;
    private final StringBuilder name;
    private final TextView field,left,ok;
    private final View caret;

    static void show(MainActivity a,String now,Done done) {
        Runnable prior=a.back;
        View[] page=new View[1];
        a.back=()->{a.stage.removeView(page[0]);CustomBuilder.alone(a.stage,null,false);a.back=prior;};
        page[0]=place(a.stage,new CustomName(a,now,done,a.back),0,0,1080,1920);
        CustomBuilder.alone(a.stage,page[0],true);
    }
    private CustomName(MainActivity a,String now,Done done,Runnable close) {
        super(a);
        this.a=a;name=new StringBuilder(now);
        setBackgroundColor(Look.GROUND);
        LiftSheet.shield(this);
        Look.round(a,this,Look.Mark.BACK,Look.SIDE,74,64,"Back",close);
        Look.words(this,"Name",124,66,800,80,52,Look.heavy(a),Look.LABEL);
        FrameLayout box=Look.box(this,Look.SIDE,560,Look.WIDE,140,Look.FILL,36);
        field=Look.words(box,"",40,0,912,140,46,Look.semi(a),Look.LABEL);
        field.setEllipsize(TextUtils.TruncateAt.START);        // the end is what is being typed
        caret=Look.box(box,40,42,4,56,a.accent(),2);
        left=Look.words(this,"",Look.SIDE+40,716,900,40,22,Look.medium(a),Look.SECOND);
        ok=Look.button(a,this,"Done",290,1020,500,88,Look.FILL,()->{String s=name.toString().trim();if(!s.isEmpty()){close.run();done.name(s);}});
        KeyPad keys=new KeyPad(a,new KeyPad.Press() {
            @Override public void key(char c){if(name.length()<CustomDraft.NAME && (c!=' ' || name.length()>0))name.append(c);fresh();}
            @Override public void erase(){if(name.length()>0)name.setLength(name.offsetByCodePoints(name.length(),-1));fresh();}
            @Override public void clear(){name.setLength(0);fresh();}
        });
        place(this,name.length()==0?keys.capital():keys,40,1160,KeyPad.W,KeyPad.H);
        fresh();
    }
    private void fresh() {
        boolean any=!name.toString().trim().isEmpty();
        field.setText(name.length()==0?"Push day, for example":name);
        field.setTextColor(name.length()==0?Look.THIRD:Look.LABEL);
        field.setContentDescription("Name, "+(name.length()==0?"empty":name));
        LayoutParams at=(LayoutParams)caret.getLayoutParams();
        // A space at the end counts too.
        at.leftMargin=name.length()==0?30:Math.min(954,42+(int)Math.ceil(field.getPaint().measureText(name.toString())));
        caret.setLayoutParams(at);
        left.setText(name.length()>=CustomDraft.NAME?"That is as long as a name can be.":name.length()==0?"":"Hold Delete to clear it");
        ok.setBackground(Look.shape(any?a.accent():Look.FILL,44));
        ok.setTextColor(any?GymScreen.ink(a.accent()):Look.THIRD);
    }
}
