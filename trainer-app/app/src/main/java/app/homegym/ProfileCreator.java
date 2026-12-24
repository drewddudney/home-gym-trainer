package app.homegym;

import android.app.AlertDialog;
import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.InputFilter;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static app.homegym.GymScreen.*;

final class ProfileCreator {
    private static final ExecutorService IO=Executors.newSingleThreadExecutor();
    static final int[] COLORS={0xffdcff31,0xff38ef97,0xff50a5ff,0xff9878ff,
            0xfffe8498,0xffffa416,0xffff4d49,0xffffd449};
    static final String[] SWATCHES={"Lime","Mint","Blue","Violet","Pink","Orange","Red","Gold"};
    private final MainActivity a;
    private final EditText name;
    private final FrameLayout palette;
    private final TextView face,cancel,create;
    private AlertDialog dialog;
    interface Created { void confirmed(String id); }
    private final Created success;
    private int selected;
    private boolean saving;

    /**
     * Only the explicit Create button calls this, on the serial IO executor.
     * One private file per exact request survives a lost reply, another dialog
     * or a process restart. No name, device identifier or credentials on disk.
     */
    static final class Pending {
        private final File file;
        final String id;
        private Pending(File file,String id){this.file=file;this.id=id;}

        static Pending open(File directory,String store,String device,String name,String color)
                throws IOException {
            if(directory==null || !directory.isDirectory())throw new IOException("Storage unavailable");
            ByteArrayOutputStream fields=new ByteArrayOutputStream();
            try(DataOutputStream body=new DataOutputStream(fields)) {
                body.writeUTF(store);body.writeUTF(device);body.writeUTF(name);body.writeUTF(color);
            }
            byte[] hash;
            try {hash=MessageDigest.getInstance("SHA-256").digest(fields.toByteArray());}
            catch(NoSuchAlgorithmException missing){throw new IOException(missing);}
            StringBuilder key=new StringBuilder("profile-create-v1-");
            for(byte b:hash)key.append(String.format(Locale.ROOT,"%02x",b&255));
            File file=new File(directory,key.toString());
            if(!file.exists()) {
                File temporary=File.createTempFile("profile-create-",".tmp",directory);
                try {
                    try(FileOutputStream stream=new FileOutputStream(temporary);
                        DataOutputStream output=new DataOutputStream(stream)) {
                        output.writeUTF("profile-hg-"+UUID.randomUUID());
                        output.flush();
                        stream.getFD().sync();
                    }
                    if(!temporary.renameTo(file))throw new IOException("Could not save request");
                } finally {if(temporary.exists())temporary.delete();}
            }
            // A damaged retry marker must not silently turn into a second request.
            try(DataInputStream in=new DataInputStream(new FileInputStream(file))) {
                String id=in.readUTF();
                if(!id.matches("profile-hg-[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}") || in.read()!=-1)
                    throw new IOException("Invalid saved request");
                return new Pending(file,id);
            }
        }

        // A failed cleanup only retains the same idempotent request.
        void confirmed(){file.delete();}
    }

    private ProfileCreator(MainActivity a,Created success,Runnable closed) {
        this.a=a;
        this.success=success;
        FrameLayout layout=new FrameLayout(a);
        face=Look.middle(layout,"",310,44,160,160,64,Look.title(a),WHITE);
        name=place(layout,new EditText(a),110,236,560,84);
        name.setBackground(shape(Look.RAISED,24,0));
        name.setPadding(28,0,28,0);
        name.setGravity(Gravity.CENTER);
        name.setTextSize(0,30);
        name.setTextColor(WHITE);
        name.setHint("Name");
        name.setHintTextColor(Look.SECOND);
        name.setSingleLine();
        name.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        name.setTypeface(Look.medium(a));
        name.setFilters(new InputFilter[]{new InputFilter.LengthFilter(64)});
        palette=new FrameLayout(a);
        place(layout,palette,110,352,560,56);
        for(int i=0;i<COLORS.length;i++) {
            View dot=place(palette,new View(a),i*72,0,56,56);
            final int choice=i;
            dot.setContentDescription(SWATCHES[i]);
            dot.setOnClickListener(v->{if(!saving)choose(choice);});
        }
        cancel=Look.button(a,layout,"Cancel",110,452,270,80,Look.RAISED,this::cancel);
        create=Look.button(a,layout,"Create",400,452,270,80,Look.RAISED,this::submit);
        Look.space(layout,532,44);
        choose(0);
        dialog=new AlertDialog.Builder(a).setView(layout).create();
        dialog.setOnDismissListener(d->closed.run());
        Window w=dialog.getWindow();
        w.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
        dialog.show();
        w.setBackgroundDrawable(shape(Look.FILL,48,0));
        w.getDecorView().setSystemUiVisibility(5894);
        w.clearFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
        w.setDimAmount(.7f);
        w.setLayout(780,576);
        // Position in the visible space above the keyboard, which covers the lower
        // part of the immersive viewport on the trainer's Android release.
        WindowManager.LayoutParams params=w.getAttributes();
        params.gravity=Gravity.TOP|Gravity.CENTER_HORIZONTAL;
        params.y=(int)(a.getResources().getDisplayMetrics().heightPixels*.2f);
        w.setAttributes(params);
        w.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE
                |WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING);
        name.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence x,int at,int count,int after){}
            public void onTextChanged(CharSequence x,int at,int before,int count){}
            public void afterTextChanged(Editable text){update();}
        });
        name.requestFocus();
        update();
    }
    static AlertDialog show(MainActivity a,Created success,Runnable closed) {
        return new ProfileCreator(a,success,closed).dialog;
    }
    private void choose(int index) {
        selected=index;
        for(int i=0;i<COLORS.length;i++) {
            GradientDrawable dot=shape(COLORS[i],28,0);
            if(index==i)dot.setStroke(5,WHITE);
            palette.getChildAt(i).setBackground(dot);
            palette.getChildAt(i).setSelected(i==index);
        }
        face.setBackground(shape(COLORS[index],80,0));
        face.setTextColor(ink(COLORS[index]));
        if(dialog!=null)update();
    }
    private void update() {
        dialog.setCancelable(!saving);
        name.setEnabled(!saving);
        String display=name.getText().toString().trim();
        face.setText(display.isEmpty()?"":display.substring(0,display.offsetByCodePoints(0,1)).toUpperCase(Locale.US));
        boolean ready=!saving && !display.isEmpty();
        create.setText(saving?"Creating…":"Create");
        create.setEnabled(ready);
        create.setBackground(shape(ready?COLORS[selected]:Look.RAISED,40,0));
        create.setTextColor(ready?ink(COLORS[selected]):Look.THIRD);
        cancel.setEnabled(!saving);
    }
    private void cancel(){if(!saving)dialog.dismiss();}
    private void submit() {
        final String display=name.getText().toString().trim();
        if(saving || display.isEmpty())return;
        for(Household.Member m:a.people.members)if(m.name.trim().equalsIgnoreCase(display)) {
            name.setError("This name is already in use.");
            return;
        }
        final String color=String.format(Locale.ROOT,"#%06X",COLORS[selected]&0xffffff);
        saving=true;update();
        IO.execute(()->{
            String error=null,confirmed=null;
            try {
                Pending request=Pending.open(a.getNoBackupFilesDir(),HouseholdEndpoint.STORE,
                        HouseholdEndpoint.identity(),display,color);
                HouseholdRoute.addProfile(request.id,display,color);
                // PiClient confirms the same ID and name in a fresh directory read.
                confirmed=request.id;
                request.confirmed();
            }
            catch(PiClient.HttpError e) {
                error=e.status==409?"Check the name and household profile limit.":"Couldn’t create this profile. Refresh and try again.";
            } catch(Exception e) {
                error="Couldn’t confirm the profile. Reconnect and try again.";
            }
            final String reason=error,profileId=confirmed;
            a.runOnUiThread(()->{
                if(reason==null)HouseholdLoader.invalidate();
                if(a.isDestroyed()||a.isFinishing())return;
                if(reason==null) {
                    if(dialog.isShowing()){
                        dialog.dismiss();
                        Toast.makeText(a,"Profile added. Refreshing the household.",Toast.LENGTH_SHORT).show();
                    }
                    success.confirmed(profileId);
                } else if(dialog.isShowing()) {
                    saving=false;update();
                    name.setError(reason);
                }
            });
        });
    }
}
