package app.homegym;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** What the headphones page lists, and its words. Knows no Android. */
final class HeadsetList {
    enum Kind {
        HEADPHONES("Headphones"),SPEAKER("Speaker"),CAR("Car");
        final String word;
        Kind(String word){this.word=word;}
    }
    private static final int AUDIO=0x400,COMPUTER=0x100,PHONE=0x200;      // the big groups of Bluetooth's own list
    private HeadsetList(){}
    /** What a device says it is. null = nothing to listen with: watches, phones, computers, handles, TVs, microphones.
     *  player: it also says that it plays sound; a phone and a computer say that too. */
    static Kind kind(int device,boolean player) {
        switch(device) {
            case 0x404: case 0x408: case 0x418: return Kind.HEADPHONES;    // headset, hands-free, headphones
            case 0x414: case 0x41c: case 0x428: return Kind.SPEAKER;       // loudspeaker, portable, hi-fi
            case 0x420: return Kind.CAR;
            default:
        }
        int group=device&0x1f00;
        return player && group!=COMPUTER && group!=PHONE && (group!=AUDIO || device==AUDIO)?Kind.SPEAKER:null;
    }
    /** One line. */
    static final class Row {
        final HeadsetPort.Device device;
        Row(HeadsetPort.Device d){device=d;}
        boolean paired(){return device.bond==HeadsetPort.Bond.PAIRED;}
        boolean linked(){return device.link==HeadsetPort.Link.LINKED;}
        String name(){return HeadsetList.name(device);}
        String words(){return device.kind.word+(linked()?"  ·  Connected":paired()?"  ·  Paired":"  ·  New");}
        @Override public String toString(){return name()+"/"+device.kind+"/"+device.bond+"/"+device.link;}
    }
    static String name(HeadsetPort.Device d){return d.name.isEmpty()?d.kind.word+" without a name":d.name;}
    /** The connected one first, then the paired ones by name, then the new ones as they were found, those without a name last: no line
     *  that somebody may want to tap changes its place during a search. */
    static List<Row> rows(List<HeadsetPort.Device> all) {
        List<Row> rows=new ArrayList<>();
        for(HeadsetPort.Device d:all)rows.add(new Row(d));
        Collections.sort(rows,(a,b)->{
            int x=place(a)-place(b);
            return x!=0 || !a.paired()?x:a.name().compareToIgnoreCase(b.name());
        });
        return rows;
    }
    private static int place(Row r){return r.linked()?0:r.paired()?1:r.device.name.isEmpty()?3:2;}
    static HeadsetPort.Device find(List<HeadsetPort.Device> all,String address) {
        for(HeadsetPort.Device d:all)if(d.address.equals(address))return d;
        return null;
    }
    static HeadsetPort.Device linked(List<HeadsetPort.Device> all) {
        for(HeadsetPort.Device d:all)if(d.link==HeadsetPort.Link.LINKED)return d;
        return null;
    }
}
