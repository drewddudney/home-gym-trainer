package app.homegym;

import android.app.Activity;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import app.homegym.MovementPage.Card;
import static app.homegym.GymScreen.place;

/** "All Movements": search, filters, pictures by family. Picks one, changes nothing itself. */
final class MovementList extends MovementGrid {
    interface Choice {void pick(Card c);}

    /** The filters: title, then value and label. */
    static final String[][] FILTERS={
        {"EQUIPMENT","off","Off Trainer","on","On Trainer"},
        {"ACCESSORY","Handles","Handles","StraightBar","Bar","Rope","Rope","AnkleStraps","Ankle Straps","Bench","Bench","Mat","Mat","Roller","Roller"},
        {"BODY REGION","UpperBody","Upper Body","LowerBody","Lower Body","Core","Core"},
        {"MUSCLE GROUP","Abs","Abs","Back","Back","Biceps","Biceps","Calves","Calves","Chest","Chest","Forearms","Forearms","Glutes","Glutes",
            "Hamstrings","Hamstrings","Obliques","Obliques","Quads","Quads","Shoulders","Shoulders","Triceps","Triceps"},
        {"PUSH / PULL","Push","Push","Pull","Pull"},
        {"SKILL LEVEL","1","Beginner","2","Intermediate","3","Advanced"}};

    private final String now;
    private final Choice choice;
    private final EditText search;
    private final TextView select;
    private String picked;

    MovementList(MainActivity a,List<Card> all,String now,Choice choice,Runnable back) {
        super(a,all,"All Movements","Back to the movement",back);
        this.choice=choice;this.now=picked=now;
        search=place(field(),new EditText(a),70,0,900,72);
        search.setHint("Search");search.setHintTextColor(Look.SECOND);search.setTextColor(Look.LABEL);search.setTypeface(Look.medium(a));
        search.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,26);search.setSingleLine();search.setBackground(null);search.setPadding(0,0,0,0);
        search.setImeOptions(EditorInfo.IME_ACTION_SEARCH|EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        search.setOnEditorActionListener((v,id,e)->{keyboard(false);return true;});
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s,int x,int y,int z){}
            @Override public void onTextChanged(CharSequence s,int x,int y,int z){}
            @Override public void afterTextChanged(Editable s){sift();}
        });
        onScroll(()->keyboard(false));
        select=Look.button(a,this,"Select Movement",290,MovementPage.FOOT,500,88,Look.FILL,()->{});
        ready();
        button();
    }
    @Override String search(){return search.getText().toString();}
    @Override String badge(Card c){return c.id.equals(picked)?"✓":"";}
    @Override void tap(Card c) {
        picked=c.id.equals(picked)?now:c.id;
        keyboard(false);
        adapter.notifyDataSetChanged();
        button();
    }
    @Override void touched(){keyboard(false);}

    private void button() {
        Card c=null;
        for(Card x:all)if(x.id.equals(picked))c=x;
        boolean on=c!=null && !picked.equals(now);
        Card one=c;
        select.setBackground(Look.shape(on?a.accent():Look.FILL,44));
        select.setTextColor(on?GymScreen.ink(a.accent()):Look.THIRD);
        Look.tap(a,select,"Select movement"+(on?", "+one.name:""),44,()->{if(on){keyboard(false);choice.pick(one);}});
        select.setEnabled(on);
    }

    /** Every word of the search, and one value of every filter that is used. */
    static boolean fits(Card c,String words,List<Set<String>> chosen) {
        String name=c.name.toLowerCase(Locale.US).replace('-',' ');
        for(String w:words.toLowerCase(Locale.US).replace('-',' ').trim().split("\\s+"))if(!name.contains(w))return false;
        for(int f=0;f<chosen.size();f++) {
            if(chosen.get(f).isEmpty())continue;
            boolean one=false;
            for(String v:values(c.about,f))one|=chosen.get(f).contains(v);
            if(!one)return false;
        }
        return true;
    }
    private static List<String> values(JSONObject m,int filter) {
        List<String> all=new ArrayList<>();
        if(m==null)return all;
        switch(filter) {
            case 0:all.add(m.optBoolean("onMachine")?"on":"off");break;
            case 1:all.add(MovementPage.accessory(m));add(all,m.optJSONArray("offMachineAccessories"));break;
            case 2:all.add(m.optString("bodyRegion"));break;
            case 3:add(all,m.optJSONArray("muscleGroups"));break;
            case 4:all.add(m.optString("pushPull"));break;
            default:all.add(""+m.optInt("skillLevel"));
        }
        return all;
    }
    private static void add(List<String> to,JSONArray more){for(int i=0;more!=null && i<more.length();i++)to.add(more.optString(i));}

    private void keyboard(boolean on) {
        InputMethodManager m=(InputMethodManager)a.getSystemService(Activity.INPUT_METHOD_SERVICE);
        if(!on && m!=null){m.hideSoftInputFromWindow(getWindowToken(),0);search.clearFocus();}
    }
    @Override protected void onDetachedFromWindow(){keyboard(false);super.onDetachedFromWindow();}
}
