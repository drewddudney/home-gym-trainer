package app.homegym;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** What the Wi-Fi page lists, and its words. Knows no Android. */
final class WifiList {
    private WifiList(){}
    /** One line. saved -1: Android does not know this network. bars -1: not in reach, or nobody may look. ours: can be forgotten here. */
    static final class Row {
        final String name;final int lock,bars,saved;final boolean ours,away;
        Row(String name,int lock,int bars,int saved,boolean ours,boolean away){this.name=name;this.lock=lock;this.bars=bars;this.saved=saved;this.ours=ours;this.away=away;}
        String words() {
            if(lock==WifiPort.OTHER)return "This kind of lock does not work here";
            if(away)return "Saved, not in reach";
            return saved>=0?"Saved":lock==WifiPort.OPEN?"Open, no password":"Password needed";
        }
        @Override public String toString(){return name+"/"+lock+"/"+bars+"/"+saved+(ours?"/ours":"");}
    }
    /** Every name once, its strongest station; known ones first, then by strength, then ours that are not in reach, to be forgotten.
     *  Without the one in use. blind: only what is known. */
    static List<Row> rows(WifiPort.Now now,List<WifiPort.Seen> seen,List<WifiPort.Saved> saved,boolean blind) {
        Map<String,WifiPort.Seen> best=new LinkedHashMap<>();
        for(WifiPort.Seen s:seen) {
            String key=s.lock+s.name;
            if(s.name.isEmpty() || now.joined() && s.name.equals(now.name))continue;
            WifiPort.Seen b=best.get(key);
            if(b==null || s.level>b.level)best.put(key,s);
        }
        List<WifiPort.Seen> order=new ArrayList<>(best.values());
        // By steps and name, not by dBm: the lines must not change places under a finger with every look.
        Collections.sort(order,(a,b)->bars(a.level)!=bars(b.level)?bars(b.level)-bars(a.level):a.name.compareToIgnoreCase(b.name));
        List<Row> known=new ArrayList<>(),others=new ArrayList<>();
        for(WifiPort.Seen s:order) {
            WifiPort.Saved have=null;
            for(WifiPort.Saved k:saved)if(k.name.equals(s.name) && k.lock==s.lock)have=k;
            (have!=null?known:others).add(new Row(s.name,s.lock,bars(s.level),have==null?-1:have.id,have!=null && have.ours,false));
        }
        known.addAll(others);
        for(WifiPort.Saved k:saved) {
            if(now.joined() && k.name.equals(now.name) || !blind && (!k.ours || best.containsKey(k.lock+k.name)))continue;
            known.add(new Row(k.name,k.lock,-1,k.id,k.ours,!blind));
        }
        return known;
    }
    /** 0 to 4, as Android counts them. */
    static int bars(int dbm){return dbm<=-100?0:dbm>=-55?4:(dbm+100)*4/45;}
    static String strength(int dbm){int b=bars(dbm);return b==4?"Strong signal":b==3?"Good signal":b==2?"Weak signal":"Very weak signal";}
    static String band(int mhz){return mhz>=4900?"5 GHz":mhz>=2400?"2.4 GHz":"";}
    /** From the words of a scan result, "[WPA2-PSK-CCMP][ESS]". Android 6 cannot do WPA3, and this page neither WEP nor company sign-ins. */
    static int lock(String capabilities) {
        String c=capabilities==null?"":capabilities;
        if(c.contains("PSK"))return WifiPort.WPA;
        return c.contains("WEP") || c.contains("EAP") || c.contains("SAE") || c.contains("OWE")?WifiPort.OTHER:WifiPort.OPEN;
    }
    /** Why this cannot be the password, "" = it can. */
    static String wrong(String password) {
        int n=password.length();
        if(n<8)return "At least 8 characters";
        if(n>63 && !password.matches("[0-9a-fA-F]{64}"))return "At most 63 characters";
        return "";
    }
    /** Under the name of the network in use. server null: not known yet. */
    static String state(boolean internet,Boolean server) {
        if(server==null)return "Connected";
        if(server)return "Connected, your home server answers";
        return internet?"Connected, but your home server does not answer":"Connected, but no internet and no home server";
    }
    static String details(WifiPort.Now n) {
        String band=band(n.mhz);
        return strength(n.level)+(band.isEmpty()?"":"  ·  "+band)+"  ·  "+n.address;
    }
}
