package app.homegym;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Test tablet only: it has no Bluetooth, so a program on the computer plays the air and the watches in it, over a local
 *  socket. Everything behind the radio is the real app. Used only while files/watch-bench exists. A provider, because those
 *  are made before anything else in the app.
 *  In:  link A | drop A | read A REQUEST DIGIT OFFSET | write A REQUEST DIGIT HEX | listen A REQUEST DIGIT HEX
 *  Out: advert on|off | hold A | answer REQUEST STATUS HEX | tell A DIGIT HEX */
public final class WatchBench extends ContentProvider implements WatchRadio {
    private static final String NAME="homegym-watches";
    private final ExecutorService out=Executors.newSingleThreadExecutor();
    private final Set<String> links=new HashSet<>();
    private Handler own;
    private Ear ear;
    private PrintWriter to;

    @Override public boolean onCreate() {
        if(MotorEndpoint.here(getContext())==MotorEndpoint.SIMULATOR && new File(getContext().getFilesDir(),"watch-bench").exists())WatchLink.standIn=this;
        return true;
    }
    @Override public void open(Ear e) {
        ear=e;own=new Handler(Looper.myLooper());
        Thread t=new Thread(this::serve,"watch-bench");
        t.setDaemon(true);
        t.start();
        own.post(ear::ready);
    }
    @Override public void close(){ear=null;links.clear();say("closed");}
    private void serve() {
        try(LocalServerSocket door=new LocalServerSocket(NAME)) {
            while(true)try(LocalSocket s=door.accept();BufferedReader in=new BufferedReader(new InputStreamReader(s.getInputStream(),"UTF-8"))) {
                PrintWriter p=new PrintWriter(s.getOutputStream(),true);
                out.execute(()->to=p);
                for(String l;(l=in.readLine())!=null;){String line=l;own.post(()->heard(line.split(" ")));}
                own.post(()->{for(String a:new HashSet<>(links))drop(a);});     // the client went away and its watches with it
            } catch(IOException gone){Log.i("WatchBench","client gone");}
        } catch(IOException e){Log.w("WatchBench",e);}
    }
    private void drop(String a){if(links.remove(a) && ear!=null)ear.disconnected(a,8);}
    private void heard(String[] w) {
        if(ear==null)return;
        String a=w[1];
        if(w[0].equals("link")){links.add(a);ear.connected(a,0);return;}
        if(w[0].equals("drop")){drop(a);return;}
        if(!links.contains(a))return;
        int request=Integer.parseInt(w[2]),digit=Integer.parseInt(w[3]);
        String last=w.length>4?w[4]:"";
        switch(w[0]) {
            case "read":ear.read(a,request,digit,Integer.parseInt(last));break;
            case "write":ear.write(a,request,digit,bytes(last),true,android.os.SystemClock.elapsedRealtime());break;
            case "listen":ear.subscribed(a,request,digit,bytes(last),true);break;
            default:
        }
    }
    private void say(String line){out.execute(()->{if(to!=null)to.println(line);});}
    private static byte[] bytes(String hex){byte[] b=new byte[hex.length()/2];for(int i=0;i<b.length;i++)b[i]=(byte)Integer.parseInt(hex.substring(2*i,2*i+2),16);return b;}
    private static String hex(byte[] b){StringBuilder s=new StringBuilder();if(b!=null)for(byte x:b)s.append(Character.forDigit(x>>4&15,16)).append(Character.forDigit(x&15,16));return s.toString();}

    @Override public void advertise(boolean quick){say("advert on");own.postDelayed(()->{if(ear!=null)ear.advertising(0);},30);}
    @Override public void silence(){say("advert off");}
    @Override public boolean quiet(){return true;}
    @Override public void hangUp(String a){say("hang up "+a);own.post(()->drop(a));}
    @Override public boolean hold(String a){say("hold "+a);return links.contains(a);}
    @Override public void patience(String a,Request request){request.done("");}
    @Override public boolean tell(String a,int digit,byte[] v) {
        if(!links.contains(a))return false;
        say("tell "+a+" "+digit+" "+hex(v));
        own.postDelayed(()->{if(ear!=null)ear.sent();},10);
        return true;
    }
    @Override public void answer(String a,int request,int status,int offset,byte[] v){say("answer "+request+" "+status+" "+hex(v));}

    @Override public android.os.Bundle call(String method,String arg,android.os.Bundle extras) {
        android.os.Bundle b=new android.os.Bundle();
        if(method.equals("advert"))b.putString("said",AdvertBench.run());
        return b;
    }
    @Override public Cursor query(Uri u,String[] p,String s,String[] a,String o){return null;}
    @Override public String getType(Uri u){return null;}
    @Override public Uri insert(Uri u,ContentValues v){return null;}
    @Override public int delete(Uri u,String s,String[] a){return 0;}
    @Override public int update(Uri u,ContentValues v,String s,String[] a){return 0;}
}
