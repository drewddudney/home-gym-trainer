package app.homegym;

import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import app.homegym.MovementPage.Card;
import static app.homegym.GymScreen.place;

/** Movements for a workout, several at once: the search, filters and families of "All Movements", with our own keyboard. Only what this trainer
 *  can do is in it. */
final class CustomPicker extends MovementGrid {
    interface Choice {void pick(List<JSONObject> picked,boolean together);}
    private final List<Card> picked=new ArrayList<>();
    private final int block,most;                          // block 0 = new blocks
    private final Choice choice;
    private final StringBuilder words=new StringBuilder();
    private final TextView search;
    private final View wipe;
    private final FrameLayout foot;
    private View keys;

    CustomPicker(MainActivity a,Map<String,JSONObject> movements,int block,int most,Choice choice,Runnable back) {
        super(a,cards(movements),block>0?"Add to Block "+block:"Add Movements","Back to the workout",back);
        this.block=block;this.most=most;this.choice=choice;
        FrameLayout box=field();
        search=Look.words(box,"",70,0,850,72,26,Look.medium(a),Look.LABEL);
        Look.tap(a,box,"Search",36,()->keyboard(keys==null));
        wipe=place(box,new CustomBuilder.Sign(a,CustomBuilder.Sign.CROSS,Look.SECOND,.9f),922,4,64,64);
        Look.tap(a,wipe,"Clear the search",32,()->{words.setLength(0);sift();});
        foot=place(this,new FrameLayout(a),0,MovementPage.FOOT,1080,88);
        ready();picks();
    }
    private static List<Card> cards(Map<String,JSONObject> movements) {
        List<Card> all=new ArrayList<>();
        for(Matches.Pick m:Matches.all(movements))all.add(new Card(m.movementId,m.name,m.assetId,m.movement,null));
        return all;
    }
    @Override String search(){return words.toString();}
    /** Its number says in which order they are added. */
    @Override String badge(Card c){int at=picked.indexOf(c);return at<0?"":""+(at+1);}
    @Override void tap(Card c) {
        if(!picked.remove(c)) {
            if(picked.size()>=most){a.ask("Enough for one block","A block holds "+CustomDraft.TOGETHER+" movements at most.",new String[0],i->{});return;}
            picked.add(c);
        }
        adapter.notifyDataSetChanged();picks();
    }

    private void picks() {
        int n=picked.size();
        foot.removeAllViews();
        if(n==0)Look.middle(foot,"Add",290,0,500,88,28,Look.semi(a),Look.THIRD).setBackground(Look.shape(Look.FILL,44));
        else if(block>0 || n==1)main("Add",n==1?"Add":"Add "+n,290,500,false);
        else {
            Look.button(a,foot,"Each on Its Own",Look.SIDE,0,490,88,Look.RAISED,()->done(false)).setContentDescription("Each on its own");
            main(n==2?"As a superset":"As a circuit",n==2?"As a Superset":"As a Circuit of "+n,550,490,true);
        }
    }
    private void main(String label,String name,int x,int w,boolean together) {
        Look.button(a,foot,name,x,0,w,88,a.accent(),()->done(together)).setContentDescription(label);
    }
    private void done(boolean together) {
        List<JSONObject> out=new ArrayList<>();
        for(Card c:picked)out.add(c.about);
        choice.pick(out,together);
    }

    /** true = the keyboard was open and is closed now. */
    boolean stepBack(){if(keys==null)return false;keyboard(false);return true;}
    private void keyboard(boolean on) {
        if(!on){removeView(keys);keys=null;sift();return;}
        FrameLayout board=Look.box(this,0,1080,1080,840,0,0);
        board.setBackgroundColor(Look.GROUND);
        LiftSheet.shield(board);
        Look.line(board,0,0,1080);
        place(board,new KeyPad(a,new KeyPad.Press() {
            @Override public void key(char c){if(words.length()<40)words.append(c);sift();}
            @Override public void erase(){if(words.length()>0)words.setLength(words.length()-1);sift();}
            @Override public void clear(){words.setLength(0);sift();}
        }),40,108,KeyPad.W,KeyPad.H);
        Look.button(a,board,"Done",840,22,200,64,a.accent(),()->keyboard(false)).setContentDescription("Hide the keyboard");
        keys=board;
        sift();
    }
    @Override void sift() {
        search.setText(words.length()==0?"Search":words+(keys==null?"":"|"));
        search.setTextColor(words.length()==0?Look.SECOND:Look.LABEL);
        wipe.setVisibility(words.length()==0?GONE:VISIBLE);
        super.sift();
    }
}
