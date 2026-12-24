package app.homegym;

import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.SystemClock;
import android.view.View;
import android.view.MotionEvent;
import android.widget.Button;
import android.widget.FrameLayout;

import java.util.Locale;

import app.homegym.Model.Entry;
import app.homegym.Model.Move;
import app.homegym.Model.Record;

/** The picture of a set done by hand, like LiftHud and Ghost. All measurements
 * are mapped from the 360 x 640 reference. Inputs are local session snapshots. */
final class Player extends FrameLayout {
    private static final int TEXT = 0xffffffff, SOFT = 0xffbbc2cc, TRACK = 0x30ffffff;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final MainActivity host;
    private final Record record;
    private final Move move;
    private final Entry prior;
    private final String[] previousRow;
    private final String[] currentRow=new String[4];
    private final String owner, ghostKey;
    private final int accent, weight, goal;
    private final Shader progressGlow;
    private final String planMinutes;
    private int reps;
    private boolean live, hit;
    private final boolean finalTurn, monitored;
    private final MotionTrace trace;
    private LiveSensors.Snapshot reading;
    private View endButton, boardButton, stopButton, stockButton;
    private String boardText;
    private BoardLink.Action displayed,gesture;
    private boolean canEnd;
    private final boolean timed, running;
    private final int secondsElapsed, setIndex, setCount;
    private long openedAt = SystemClock.uptimeMillis();
    private boolean muted;
    private View ghostButton;
    private final Shader deck = new LinearGradient(0, 419, 0, 640,
            new int[]{0x000a0c0f, 0xa60a0c0f, 0xd90a0c0f}, new float[]{0, .34f, 1}, Shader.TileMode.CLAMP);

    static View create(MainActivity a) { return new Player(a,false); }

    // Workout recipes interleave one-set rows. Match by id and exact name
    // because the two sides of an exercise can share the same movement id.
    static boolean sameMovement(Move a, Move b) {
        return a.movementId.equals(b.movementId) && a.name.equals(b.name)
                && (a.target==0)==(b.target==0);
    }
    static int setNumber(Record record,Entry completed) {
        int number=completed.round+1;
        Move move=record.plan.moves[completed.move];
        for(int i=0;i<completed.move;i++) {
            Move other=record.plan.moves[i];
            if(sameMovement(move,other))number+=other.sets;
        }
        return number;
    }

    private final boolean rest;
    static void restDial(MainActivity a,FrameLayout parent) {
        GymScreen.place(parent,new Player(a,true),0,0,1080,1920);
    }
    private Player(MainActivity a,boolean rest) {
        super(a);
        this.rest=rest;
        host = a;
        record = a.session.snapshot();
        owner = record.owners[record.owner()];
        accent = a.color(owner);
        int tint=accent & 0x00ffffff;
        progressGlow=new RadialGradient(180,531,91,
                new int[]{tint,0x6b000000|tint,tint},new float[]{.79f,.84f,1f},Shader.TileMode.CLAMP);
        planMinutes=record.plan.durationSeconds>0?Math.max(1,Math.round(record.plan.durationSeconds/60f))+" MIN":"";
        int step=record.move();
        move = record.plan.moves[step];
        // The backend sends A,B,A,B as four one-set rows. Use each
        // movement's occurrence for the set counter and Ghost lookup.
        int count=move.sets, index=record.round();
        if (record.plan.moves.length>1) {
            for (int i=0; i<record.plan.moves.length; i++) {
                Move other=record.plan.moves[i];
                if (i==step || !sameMovement(move,other)) continue;
                count+=other.sets;
                if (i<step) index+=other.sets;
            }
        }
        setIndex=index;
        setCount=count;
        timed = move.seconds > 0 && move.target == 0;
        running = timed && a.timerRunning();
        secondsElapsed = timed ? record.reps : 0;
        // In this snapshot a timed set stores elapsed seconds in the progress
        // field. They must never contribute to displayed reps or volume.
        weight = move.unweighted ? 0 : record.weights[record.owner()][step];
        reps = timed ? 0 : record.reps;
        goal = move.repGoal();
        live = timed ? secondsElapsed > 0 : reps > 0;
        hit = timed ? secondsElapsed >= move.timedGoal() : reps >= goal;
        finalTurn = record.entries.size() + 1 == record.plan.sets() * record.owners.length;
        prior = timed || rest ? null : a.lastSet(owner, move.name, setIndex);
        previousRow=prior==null ? null : new String[]{!move.unweighted && prior.weight>0?Integer.toString(prior.weight):"–",
                Integer.toString(prior.reps), move.unweighted || prior.volume<0?"–":Integer.toString(prior.volume),"–"};
        reading=timed || rest ? null : host.sensors();
        monitored=reading!=null;
        trace=monitored ? new MotionTrace() : null;
        ghostKey = "ghost.muted." + owner;
        muted = a.prefs.getBoolean(ghostKey, false);
        setWillNotDraw(false);
        if(rest)return;
        if(a.diagnostic()) {
            setContentDescription("Controller monitor, read only");
            if(!BoardLink.lab()){
                button("Check controller link with device info",98,35,164,41,a::checkLink);
                stockButton=button("Close cached stock app",97,396,166,36,a::cleanStock);
                stockButton.setVisibility(GONE);
            }
            return;
        }
        button("Pause", 300, 3, 58, 32, a::pauseWorkout);
        if (timed) {
            if (!running && !hit)
                button(move.betweenSides(secondsElapsed)?"Start second side":live ? "Resume timer" : "Start timer", 129, 388, 102, 42, a::startTimer);
        } else repControls(a);
        button("Movement list, " + move.name, 11, 594, 119, 28, a::movementList);
        if (live || monitored) {
            endButton=button(finalTurn ? "Finish workout" : "End set", 253, 591, 98, 31, ()->{
                if(!monitored || observedEndAllowed(host.sensors()))a.endSet();
            });
            if(monitored)endButton.setEnabled(false);
        }
        if(monitored) {
            setContentDescription(owner+", "+move.name+", "+host.sensorLabel());
            return;
        }
        String progress = timed ? secondsElapsed + " of " + move.timedGoal() + " seconds"
                : reps + " of " + goal + " reps" + (move.unweighted ? "" : " at " + weight + " lb");
        setContentDescription(owner + ", " + move.name + ", set " + (setIndex+1) + " of "
                + setCount + ", " + progress + (record.recording?", manual log":", simulation"));
    }

    private void repControls(MainActivity a) {
        ghostButton = button("", 0, 0, 68, 26, () -> {
            muted = !muted;
            a.prefs.edit().putBoolean(ghostKey, muted).apply();
            positionGhostSwitch();
            invalidate();
        });
        positionGhostSwitch();
        if(monitored) {
            if("SIMULATED BOARD".equals(host.sensorLabel())) {
                boardButton=button("Virtual board",121,388,118,42,()->host.dispatch(displayed));
                boardButton.setOnTouchListener((view,event)->{
                    int what=event.getActionMasked();
                    if(what==MotionEvent.ACTION_DOWN)gesture=displayed;
                    boolean inside=event.getX()>=0 && event.getX()<view.getWidth()
                            && event.getY()>=0 && event.getY()<view.getHeight();
                    if(!inside || what==MotionEvent.ACTION_CANCEL || what==MotionEvent.ACTION_POINTER_DOWN)
                        gesture=null;
                    if(what==MotionEvent.ACTION_UP){
                        boolean accept=gesture!=null && gesture==displayed;
                        gesture=null;
                        if(accept)view.performClick();
                    }
                    view.setPressed(gesture!=null);
                    return true;
                });
                boardButton.setEnabled(false);
                stopButton=button("Emergency stop",248,388,100,42,()->{
                    // A second finger can stop a turn while the ordinary weight
                    // pill is held. Its eventual release must never toggle load.
                    gesture=null;
                    boardButton.setPressed(false);
                    host.emergencyStop();
                });
                MainActivity.stopOnPress(stopButton);
                stopButton.setVisibility(INVISIBLE);
                if(!live)button("Edit simulated weight",132,492,96,68,a::enterWeight);
            }
            return;
        }
        if (!hit) button(move.betweenSides(reps)?"Add first rep on second side":"Add rep", 129, 388, 102, 42, a::rep);
        if (!live && !move.unweighted) {
            if (weight > Session.MIN_WEIGHT) button("Decrease weight", 123, 560, 35, 37, () -> a.adjust(-1));
            if (weight < Session.MAX_WEIGHT) button("Increase weight", 202, 560, 35, 37, () -> a.adjust(1));
            button("Edit weight, " + weight + " pounds", 132, 492, 96, 68, a::enterWeight);
            button(record.recording?"Edit logged weight":"Edit simulated weight", 158, 561, 44, 35, a::enterWeight);
        }
    }

    private View button(String label, int x, int y, int width, int height, Runnable action) {
        View target = new Button(host);
        target.setStateListAnimator(null);
        target.setElevation(0);
        GradientDrawable mask = new GradientDrawable();
        mask.setColor(TEXT);
        mask.setCornerRadius(60);
        target.setBackground(new RippleDrawable(ColorStateList.valueOf(0x48ffffff), null, mask));
        target.setContentDescription(label);
        target.setOnClickListener(v -> {
            // A queued click from a replaced player must never affect the next turn.
            if (isAttachedToWindow() && host.session != null && !host.session.snapshot().paused) action.run();
        });
        LayoutParams box = new LayoutParams(width * 3, height * 3);
        box.leftMargin = x * 3;
        box.topMargin = y * 3;
        addView(target, box);
        return target;
    }

    private void fill(int color) {
        p.setColor(color);
        p.setStyle(Paint.Style.FILL);
    }

    private void stroke(int color, float width) {
        p.setColor(color);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(width);
    }

    private void text(Canvas c, String s, float x, float y, float size, int color, Typeface face, float max) {
        fill(color);
        p.setTypeface(face);
        p.setTextAlign(Paint.Align.CENTER);
        p.setTextSize(size);
        float measured = p.measureText(s);
        if (measured > max) p.setTextSize(size * max / measured);
        c.drawText(s, x, y, p);
    }

    private void cap(Canvas c, String s, float x, float y, float size, int color, float max) {
        p.setLetterSpacing(.11f);
        text(c, s, x, y, size, color, host.bold, max);
        p.setLetterSpacing(0);
    }

    @Override protected void onDraw(Canvas c) {
        super.onDraw(c);
        int checkpoint = c.save();
        c.scale(3, 3);
        p.setShader(deck);
        fill(TEXT);
        c.drawRect(0, 419, 360, 640, p);
        p.setShader(null);
        if(rest) { dial(c); footing(c); c.restoreToCount(checkpoint); return; }
        fill(0x48000000);
        c.drawRect(0, 0, 360, 640, p);
        if(monitored)readFrame();
        if(host.diagnostic()){
            monitor(c);
            c.restoreToCount(checkpoint);
            return;
        }
        if (!live && !timed && !monitored) {
            armGuide(c);
            c.save();
            c.translate(360, 0);
            c.scale(-1, 1);
            armGuide(c);
            c.restore();
        }
        header(c);
        if (!timed) comparison(c);
        if(monitored) drawReadings(c); else controls(c);
        dial(c);
        footing(c);
        c.restoreToCount(checkpoint);
    }

    // The activity owns the sensor lifecycle and invalidation rate. This view
    // only observes the current turn, never infers a load state or counts reps.
    private boolean currentReading() {
        return monitored && reading!=null && reading.fresh;
    }

    private boolean observedEndAllowed(LiveSensors.Snapshot s) {
        return s!=null && s.fresh && s.racked && s.grounded && host.canEndObserved();
    }

    private static String decimal(float value) {
        if(Float.isNaN(value)||Float.isInfinite(value))return "–";
        int tenths=Math.round(value*10f);
        return tenths%10==0 ? Integer.toString(tenths/10) : Float.toString(tenths/10f);
    }

    private void readFrame() {
        reading=host.sensors();
        if(currentReading()) {
            int n=host.readTrace(trace.batch);
            for(int i=0;i<n;i++)trace.add(trace.batch[i]);
            int count=host.priorSensorReps()+Math.max(0,reading.reps);
            if(count!=reps) {
                openedAt=SystemClock.uptimeMillis();
                reps=count;
                setContentDescription(owner+", "+move.name+", "+host.sensorLabel()+", "+count+" reps");
            }
        } else {
            trace.disconnect();
            if(reps>0)setContentDescription(owner+", "+move.name+", sensor reading unavailable");
            reps=0;
        }
        live=reps>0;
        hit=reps>=goal;
        canEnd=observedEndAllowed(reading);
        if(endButton!=null && endButton.isEnabled()!=canEnd)endButton.setEnabled(canEnd);
        if(boardButton!=null) {
            // Emergency stop follows the turn, even when telemetry is stale
            // and the ordinary weight button has no available action.
            int visibility=host.canEmergencyStop()?VISIBLE:INVISIBLE;
            if(stopButton.getVisibility()!=visibility)stopButton.setVisibility(visibility);
            BoardLink.Action next=host.boardAction();
            if(displayed!=next){gesture=null;boardButton.setPressed(false);displayed=next;}
            String caption=next==null?null:next.label;
            boolean enabled=next!=null;
            if(enabled && !caption.equals(boardText))boardButton.setContentDescription(caption);
            if(boardButton.isEnabled()!=enabled)boardButton.setEnabled(enabled);
            boardText=enabled?caption:null;
        }
    }

    private void monitor(Canvas c) {
        if(!BoardLink.lab()){
            fill(host.dockConsistent()?0xff2a394e:0xff171a20);
            c.drawRoundRect(98,39,262,72,16,16,p);
            cap(c,host.checkLabel(),180,59,9,TEXT,150);
        }
        cap(c,BoardLink.lab()?"EMULATOR  /  READ ONLY":"TRAINER  /  READ ONLY",180,91,8,GymScreen.GOLD,314);
        text(c,"SENSOR MONITOR",180,136,33,TEXT,host.tall,316);
        drawReadings(c);
        boolean fresh=currentReading();
        String[] keys={"BASE WEIGHT","APPLIED WEIGHT","CABLE SPEED","FAN COMMAND / SPEED","MOTOR TEMP"};
        String[] values={fresh?decimal(reading.baseLb)+" lb":"–",fresh?decimal(reading.totalLb)+" lb":"–",
            fresh?decimal(reading.speedIps)+" in/s":"–",
            fresh&&reading.thermalFresh?decimal(reading.fanPct)+"% / "+decimal(reading.fanRpm)+" rpm":"–",
            fresh&&reading.thermalFresh?decimal(reading.motorC)+" °C":"–"};
        for(int i=0;i<keys.length;i++) {
            int y=449+i*30;
            stroke(TRACK,.5f);c.drawLine(44,y-16,316,y-16,p);
            cap(c,keys[i],106,y,7,SOFT,125);
            text(c,values[i],256,y,11,TEXT,host.semi,102);
        }
        boolean clean=host.canClean();
        if(stockButton!=null)stockButton.setVisibility(clean?VISIBLE:GONE);
        if(clean){
            fill(0xff2a394e);
            c.drawRoundRect(97,398,263,428,15,15,p);
            cap(c,"CLOSE THE ORIGINAL APP",180,417,7,TEXT,150);
        }else{
            int count=host.clientCount();
            String bindings=count<0?"":("   •   "+count+(count==1?" BINDING":" BINDINGS"));
            cap(c,"STOCKGUARD"+bindings,180,404,6.5f,SOFT,285);
            cap(c,host.guardLabel(),180,419,8,GymScreen.GOLD,285);
        }
        if(!BoardLink.lab()){
            cap(c,"RESERVATION CHECK",106,594,7,SOFT,125);
            cap(c,host.accessLabel(),256,594,7,GymScreen.GOLD,125);
            cap(c,fresh && host.dockConsistent()?"STABLE DOCK "+host.dockSeconds()+"s   •   READBACK "+host.sampleLabel():"DOCK READINGS UNVERIFIED",
                    180,156,6,SOFT,260);
        }
        cap(c,"OBSERVATION ONLY  •  RESISTANCE DISABLED",180,616,6,SOFT,314);
    }

    private void drawReadings(Canvas c) {
        boolean fresh=currentReading();
        fill(0xd810141b);
        c.drawRoundRect(20,183,340,262,11,11,p);
        cap(c,"POWER • EST W",97,197,6.5f,SOFT,134);
        cap(c,"CABLE POSITION • IN",262,197,6.5f,SOFT,142);
        stroke(TRACK,.7f);
        c.drawLine(180,194,180,251,p);
        c.drawLine(31,236,164,236,p);
        c.drawLine(196,236,329,236,p);
        if(fresh) {
            trace.plot(c,p,accent);
            text(c,decimal(reading.powerW),97,254,15,TEXT,host.tall,115);
            text(c,"L  "+decimal(reading.leftIn),228,252,10,accent,host.bold,62);
            text(c,"R  "+decimal(reading.rightIn),295,252,10,TEXT,host.bold,62);
        } else {
            text(c,"–",97,230,18,SOFT,host.tall,100);
            text(c,"–",262,230,18,SOFT,host.tall,100);
        }

        fill(0xee10141b);
        c.drawRoundRect(45,273,315,316,8,8,p);
        text(c,fresh?decimal(reading.tensionLb):"–",90,298,21,TEXT,host.tall,80);
        text(c,fresh?decimal(Math.max(record.turnPeakW,reading.peakW)):"–",180,298,21,TEXT,host.tall,80);
        text(c,fresh?decimal(Math.max(record.turnPeakRomIn,reading.peakRomIn)):"–",270,298,21,TEXT,host.tall,80);
        cap(c,"TENSION LB",90,309,5.6f,SOFT,82);
        cap(c,"PEAK W • EST",180,309,5.6f,SOFT,82);
        cap(c,"PEAK ROM IN",270,309,5.6f,SOFT,82);
        if(fresh && reading.thermalFresh && !host.diagnostic()) {
            fill(0xe010141b);
            c.drawRoundRect(84,322,276,341,9,9,p);
            cap(c,"MOTOR "+decimal(reading.motorC)+" °C   •   FAN "+Math.round(reading.fanRpm)+" RPM",
                    180,334.5f,6.5f,SOFT,180);
        }
        String state;
        if(host.preparing())state="VERIFYING "+weight+" LB";
        else if(!fresh) {
            state=host.boardError()!=null?host.boardError().toUpperCase(Locale.US):reading!=null && reading.fault ? "CONTROLLER FAULT" :
                    reading!=null && reading.gap ? "SIGNAL INTERRUPTED" : "WAITING FOR SENSORS";
        } else {
            state=host.diagnostic()?(reading.racked?"RACKED":"UNRACKED")+(reading.grounded?"  •  GROUNDED":"  •  EXTENDED"):
                    boardButton!=null && reading.racked && !reading.grounded?"WAITING FOR DOCK":
                    boardButton!=null && reading.racked && canEnd?(boardText!=null?"RESUME OR END SET":"SET COMPLETE"):
                    hit ? "GOAL HIT" : live ? reps+" OF "+goal+" REPS" :
                    boardButton!=null && host.canEmergencyStop()?(reading.racked?"VERIFYING WEIGHT":"WEIGHT ON"):
                    reading.active ? "TRACKING MOVEMENT" : "READY TO OBSERVE";
        }
        text(c,state,180,379,19.5f,fresh?TEXT:GymScreen.GOLD,host.tall,246);
        if(boardText!=null) {
            fill(accent);
            c.drawRoundRect(123,394,237,422,14,14,p);
            cap(c,boardText,180,411,8.8f,0xff0c1015,106);
        } else if(fresh && !host.diagnostic()) {
            cap(c,boardButton==null?"CONTROLLER MONITOR • READ ONLY":"SIMULATED BOARD",180,410,7,SOFT,186);
        }
        if(stopButton!=null && stopButton.getVisibility()==VISIBLE){
            fill(MainActivity.STOP_RED);
            c.drawRoundRect(250,391,346,425,17,17,p);
            fill(TEXT);
            c.drawRoundRect(267,403,277,413,2,2,p);
            cap(c,"STOP",307,412,11,TEXT,48);
        }
    }

    // Small, fixed-size display history. Use receipt time to keep presentation
    // spacing independent of UI redraws. Never bridge gaps or replay duplicates.
    private static final class MotionTrace {
        private static final int SIZE=96, WINDOW=6000;
        final LiveSensors.Snapshot[] batch=new LiveSensors.Snapshot[32];
        private final long[] times=new long[SIZE];
        private final float[] power=new float[SIZE], range=new float[SIZE], left=new float[SIZE], right=new float[SIZE];
        private final float[] segments=new float[4*(SIZE-1)];
        private int head,count;
        void disconnect(){head=0;count=0;}

        void add(LiveSensors.Snapshot sample) {
            long time=sample.receivedMs;
            if(count>0) {
                long age=time-times[(head+SIZE-1)%SIZE];
                if(age==0)return;
                if(age<0 || age>=LiveSensors.GAP_MS || sample.gap)disconnect();
                else if(age<64)return;
            }
            times[head]=time;
            power[head]=sample.powerW;
            range[head]=sample.romIn;
            left[head]=sample.leftIn;
            right[head]=sample.rightIn;
            head=(head+1)%SIZE;
            if(count<SIZE)count++;
        }

        void plot(Canvas c,Paint paint,int accent) {
            if(count==0)return;
            float watts=5, low=0, high=5;
            long now=times[(head+SIZE-1)%SIZE];
            for(int i=0;i<count;i++) {
                int pos=(head+SIZE-1-i)%SIZE;
                if(now-times[pos]>WINDOW)break;
                watts=Math.max(watts,power[pos]);
                low=Math.min(low,Math.min(left[pos],right[pos]));
                high=Math.max(high,Math.max(left[pos],right[pos]));
            }
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(1.3f);
            series(c,paint,now,power,31,236,0,watts,accent);
            series(c,paint,now,right,196,236,low,high,TEXT);
            series(c,paint,now,left,196,236,low,high,accent);
        }

        // The two small traces in Ghost reuse the same accepted samples and
        // six-second clock as the full chart. Never plot invented manual data.
        void ghost(Canvas c,Paint paint,int accent) {
            if(count==0)return;
            float watts=5, inches=5;
            long now=times[(head+SIZE-1)%SIZE];
            for(int i=0;i<count;i++) {
                int pos=(head+SIZE-1-i)%SIZE;
                if(now-times[pos]>WINDOW)break;
                watts=Math.max(watts,power[pos]);
                inches=Math.max(inches,range[pos]);
            }
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(2.6f);
            series(c,paint,now,power,98,191,0,watts,accent);
            series(c,paint,now,range,350,191,0,inches,accent);
        }

        private void series(Canvas c,Paint paint,long now,float[] values,int x,int bottom,float low,float high,int color) {
            paint.setColor(color);
            int used=0;
            float lastX=0,lastY=0;
            for(int i=0;i<count;i++) {
                int pos=(head+SIZE-1-i)%SIZE;
                long age=now-times[pos];
                if(age>WINDOW)break;
                float px=x+133f*(1f-age/(float)WINDOW);
                float py=bottom-31f*(values[pos]-low)/(high-low);
                if(i==0)c.drawCircle(px,py,1.35f,paint);
                else {
                    segments[used++]=lastX; segments[used++]=lastY;
                    segments[used++]=px; segments[used++]=py;
                }
                lastX=px;lastY=py;
            }
            if(used>0)c.drawLines(segments,0,used,paint);
        }
    }

    // No arm-geometry source. Unobserved settings stay unselected.
    private void armGuide(Canvas c) {
        fill(0x301c2028);
        c.drawRoundRect(-4, 102, 55, 437, 4, 4, p);
        fill(0x49ffffff);
        for (int i=0; i<5; i++) {
            double a = i * Math.PI / 8d;
            c.drawCircle(43 - 31 * (float)Math.cos(a), 141 + 31 * (float)Math.sin(a), 2.2f, p);
        }
        for (int i=0; i<5; i++) c.drawCircle(13 + 5 * (float)Math.sin(i*Math.PI/4), 219+i*11.5f, 2.2f, p);
        for (int i=0; i<9; i++) c.drawCircle(13, 310+i*14.2f, 2.2f, p);
    }

    private void header(Canvas c) {
        if (!live && !timed && !monitored) {
            for (int x : new int[]{21, 339}) {
                text(c,"ROTATION",x,118,5.3f,SOFT,host.medium,38);
                text(c,"ANGLE",x,202,5.3f,SOFT,host.medium,38);
                text(c,"HEIGHT",x,293,5.3f,SOFT,host.medium,38);
            }
        }
        for (int i = 0; i < record.owners.length; i++) {
            String name = record.owners[i];
            int x = 24 + i * 48, color = host.color(name);
            if (i == record.owner()) {
                fill(0x30000000 | color & 0xffffff);
                c.drawRoundRect(x-21, 26, x+21, 64, 4, 4, p);
                stroke(color, .6f);
                c.drawRoundRect(x-21, 26, x+21, 64, 4, 4, p);
            }
            fill(color);
            c.drawCircle(x, 39, 10.5f, p);
            text(c,host.initials(name),
                    x,42,8,TEXT,host.medium,16);
            cap(c,name.toUpperCase(Locale.ROOT),x,57,5.3f,i == record.owner() ? TEXT : SOFT,38);
        }
        cap(c,monitored?host.sensorLabel():record.recording?"MANUAL LOG":"SIMULATOR",180,27,5.8f,SOFT,110);
        fill(0xba10141b);
        c.drawRoundRect(306, 6, 355, 26, 10, 10, p);
        cap(c,"Ⅱ  PAUSE",330,18.5f,6.7f,TEXT,41);
        if (live && !move.unweighted && !monitored) {
            text(c,String.valueOf(record.volume(record.owner())+weight*reps),24,17,13,TEXT,host.tall,45);
            cap(c,"LBS VOLUME",24,23,4.4f,SOFT,43);
        }
    }

    private void controls(Canvas c) {
        p.setLetterSpacing(.045f);
        String state = timed ? (hit ? "TIME UP" : running ? "TIMER RUNNING" :
                live ? "TIMER PAUSED" : "START WHEN READY")
                : hit ? "GOAL HIT" : live ? reps + " OF " + goal + " REPS" : "START WHEN READY";
        int count=timed?secondsElapsed:reps;
        boolean switching=move.betweenSides(count) && !running;
        if(move.perSide && !hit){
            if(switching)state="SWITCH SIDES";
            else if(timed)state=(count<move.seconds?"SIDE 1":"SIDE 2")+"   •   "+state;
            else state=(count<move.target?"SIDE 1":"SIDE 2")+"   •   "+(count%move.target)+" OF "+move.target+" REPS";
        }
        text(c,state,180,379,19.5f,TEXT,host.tall,230);
        p.setLetterSpacing(0);
        if (!hit && !running) {
            fill(accent);
            c.drawRoundRect(140,394,220,422,14,14,p);
            cap(c,timed ? (switching?"START SIDE 2":live ? "RESUME TIMER" : "START TIMER") : "+  ADD REP",180,411,8.8f,0xff0c1015,69);
        }
    }

    private static float ease(float t) {
        float remaining = Math.max(0f, 1f - t);
        return 1f - remaining * remaining * remaining;
    }

    private static int flash(int color, float amount) {
        return android.graphics.Color.rgb(
                Math.round(255 - (255 - android.graphics.Color.red(color))*amount),
                Math.round(255 - (255 - android.graphics.Color.green(color))*amount),
                Math.round(255 - (255 - android.graphics.Color.blue(color))*amount));
    }

    private void timerDial(Canvas c) {
        int current=move.perSide && secondsElapsed>=move.seconds?secondsElapsed-move.seconds:secondsElapsed;
        int left = Math.max(0, move.seconds - current);
        String time = String.format(Locale.US,"%d:%02d",left/60,left%60);
        fill(0xf8101216);
        c.drawCircle(180,531,76,p);
        stroke(TRACK,5);
        c.drawArc(96,447,264,615,135,270,false,p);
        stroke(accent,5);
        c.drawArc(96,447,264,615,135,270f*(move.seconds-left)/move.seconds,false,p);
        cap(c,rest ? "NEXT" : hit ? "COMPLETE" : "TIME LEFT",180,496,6.7f,SOFT,85);
        text(c,time,180,550,56,hit ? accent : TEXT,host.tall,110);
        cap(c,"TIMED SET",180,569,6.5f,SOFT,82);
        cap(c,"GOAL (SEC)",47,483,6.8f,SOFT,82);
        text(c,String.valueOf(move.seconds),47,566,101,SOFT,host.tall,82);
        if(!rest)sets(c);
    }

    private void repSegments(Canvas c, boolean last, int hot, long elapsed, float bump) {
        // LiftHud uses 270° segmented progress, one segment per rep.
        float gap = goal <= 12 ? 3.2f : goal <= 20 ? 2.4f : 1.6f;
        float sweep = (270f - gap * (goal - 1)) / goal;
        for (int i = 0; i < goal; i++) {
            int ink = i < reps ? accent : last ? hot : TRACK;
            if (hit && elapsed < 700) ink = flash(accent, ease(elapsed/700f));
            float width = 5f;
            if (i == reps-1 && bump > 0) {
                ink = flash(ink, 1f-bump);
                width *= 1f + .7f*bump;
            }
            stroke(ink, width);
            c.drawArc(96,447,264,615,135+i*(sweep+gap),sweep,false,p);
        }
    }

    private void dial(Canvas c) {
        // Highlight progress for this lifter. The ring conveys no controller state.
        if(!rest && live && (!monitored || currentReading())) {
            fill(TEXT);
            p.setShader(progressGlow);
            c.drawCircle(180,531,91,p);
            p.setShader(null);
        }
        if (timed) { timerDial(c); return; }
        long elapsed = SystemClock.uptimeMillis() - openedAt;
        int left = goal - reps;
        boolean last = live && goal >= 5 && left > 0 && left <= 3;
        int hot = 0xffff5a3c;
        float bump = live ? 1f - ease(elapsed/340f) : 0;
        if (live && elapsed < (hit ? 700 : last ? 520 : 340)) postInvalidateDelayed(66);
        if (last && elapsed < 520) {
            int opacity = Math.round(255f * (1f - .38f*(float)Math.sin(Math.PI * elapsed / 520.0)));
            hot = (opacity << 24) | (hot & 0xffffff);
        }
        if (goal > 100) {
            // So many reps have no room for one arc each.
            stroke(TRACK,5);
            c.drawArc(96,447,264,615,135,270,false,p);
            stroke(accent,5);
            c.drawArc(96,447,264,615,135,270f*Math.min(reps,goal)/goal,false,p);
        } else repSegments(c,last,hot,elapsed,bump);
        fill(0xf8101216);
        c.drawCircle(180,531,76,p);
        stroke(live ? accent : 0x3affffff, 1);
        c.drawCircle(180,531,76,p);
        if(move.unweighted) {
            cap(c,"REPS ONLY",180,504,6f,SOFT,78);
            text(c,live?String.valueOf(reps):String.valueOf(goal),180,541,37,accent,host.tall,88);
            cap(c,live?"COMPLETED":"TARGET",180,558,5.5f,SOFT,75);
        } else loadDial(c);
        drawRepCount(c,bump,last,left,hot);
    }

    private void loadDial(Canvas c) {
        stroke(TRACK, 2.6f);
        c.drawArc(124,475,236,587,147,246,false,p);
        boolean preparing=monitored && host.preparing();
        float shown=monitored && !preparing ? (currentReading()?reading.baseLb:Float.NaN) : weight;
        float arc=246f*Math.max(0f,Math.min(1f,(shown-Session.MIN_WEIGHT)/(Session.MAX_WEIGHT-Session.MIN_WEIGHT)));
        int ink = live ? accent : 0xffb9c0c8;
        stroke(ink, 2.6f);
        if(!Float.isNaN(arc))c.drawArc(124,475,236,587,147,arc,false,p);
        if (!live && !monitored) {
            double angle = Math.toRadians(147+arc);
            fill(TEXT);
            c.drawCircle(180+56*(float)Math.cos(angle),531+56*(float)Math.sin(angle),4.5f,p);
        }
        String tag=preparing?"TARGET":monitored && host.canChangeLoad()?"TAP TO EDIT":monitored?(currentReading()?"OBSERVED":"NO DATA"):rest?"NEXT":live?"LOCKED":move.weightPercentage!=100
                ? move.weightPercentage+"% TARGET" : "SET WEIGHT";
        fill(0x22ffffff);
        c.drawRoundRect(151,497,209,509,6,6,p);
        cap(c,tag,180,505,5.6f,SOFT,51);
        text(c,monitored?decimal(shown):weight==Session.NEEDS_WEIGHT?"—":String.valueOf(weight),180,536,30,ink,host.tall,85);
        cap(c,monitored && !preparing?"BASE LB":record.recording?"MANUAL LB":"WEIGHT (LB)",180,550,5.3f,SOFT,60);
        cap(c,monitored && boardButton==null?"READ ONLY":record.recording?"LOG ONLY":"SIMULATED",180,557,4.6f,SOFT,60);
        if(!rest && !monitored) for (int i=0; i<2; i++) {
            int x = 142+i*76;
            boolean enabled = !live && (i == 0 ? weight > Session.MIN_WEIGHT : weight < Session.MAX_WEIGHT);
            fill(0x19ffffff);
            c.drawCircle(x,579.5f,12,p);
            stroke(enabled ? 0x99ffffff : TRACK,.7f);
            c.drawCircle(x,579.5f,12,p);
            stroke(enabled ? TEXT : TRACK,1);
            c.drawLine(x-4,579.5f,x+4,579.5f,p);
            if (i==1) c.drawLine(x,575.5f,x,583.5f,p);
        }
        if(!rest && !monitored) {
            if (!live) {
                stroke(0x88ffffff,.7f);
                c.drawRoundRect(160,570,200,589,10,10,p);
            }
            cap(c,live?"BASIC":"EDIT LB",180,581.5f,5f,live?SOFT:TEXT,34);
        }

    }

    private void drawRepCount(Canvas c,float bump,boolean last,int left,int hot) {
        cap(c,live ? "REPS" : "REP GOAL",47,483,6.8f,SOFT,82);
        c.save();
        c.scale(1f+.14f*bump, 1f+.14f*bump, 47,528);
        text(c,String.valueOf(live ? reps : goal),47,566,101,
                hit ? accent : live ? flash(accent,bump) : SOFT,host.tall,82);
        c.restore();
        if (live) {
            String detail = hit ? "GOAL HIT" : last ? (left == 1 ? "LAST REP" : left + " TO GO") : "OF " + goal;
            text(c,detail,47,587,16,hit ? accent : last ? hot : SOFT,host.tall,84);
        }
        if(!rest)sets(c);
    }

    // Adapted from our LiftHud.sets at the portrait reference density.
    private void sets(Canvas c) {
        int count = setCount, current = setIndex+1;
        cap(c,"SET",313,510,6.8f,SOFT,70);
        String now = String.valueOf(current), of = "/" + count;
        p.setTypeface(host.tall);
        p.setTextSize(42.6f);
        float a = p.measureText(now);
        p.setTextSize(24.8f);
        float b = p.measureText(of);
        text(c,now,312-b/2,548,42.6f,TEXT,host.tall,37);
        text(c,of,314+a/2,548,24.8f,SOFT,host.tall,37);
        if (count < 2 || count > 12) return;
        float gap = 2.66f, pip = Math.min(11.55f, (70 - gap * (count - 1)) / count);
        float start = 313 - (pip * count + gap * (count - 1))/2f;
        for (int i = 0; i < count; i++) {
            fill(i < current-1 ? accent : i == current-1 ? TEXT : TRACK);
            float x = start + i*(pip + gap);
            c.drawRoundRect(x,558,x+pip,561,1.5f,1.5f,p);
        }
    }

    private void footing(Canvas c) {
        p.setTypeface(host.medium);
        p.setTextSize(8.8f);
        float w = Math.min(115f, p.measureText(move.name)+32);
        fill(0xf211141a);
        c.drawRoundRect(14,598,14+w,617,10,10,p);
        stroke(accent,.7f);
        c.drawRoundRect(14,598,14+w,617,10,10,p);
        for (int i = 0; i < 3; i++) {
            float y = 605+i*2.5f;
            c.drawLine(24,y,29,y,p);
            c.drawCircle(22,y,.4f,p);
        }
        text(c,move.name,18+w/2,610.6f,8.8f,TEXT,host.medium,w-30);
        text(c,"›",7+w,610.6f,10,TEXT,host.medium,7);
        if(endButton!=null) {
            boolean enabled=monitored?canEnd:live;
            fill(hit && enabled ? accent : 0xf211141a);
            c.drawRoundRect(262,595,346,618,12,12,p);
            stroke(enabled ? accent : TRACK,.7f);
            c.drawRoundRect(262,595,346,618,12,12,p);
            cap(c,finalTurn ? "FINISH WORKOUT" : "END SET",304,609.5f,7.6f,
                    !enabled ? 0xff87909d : hit ? 0xff10141b : TEXT,72);
        }
        int total = record.plan.sets()*record.owners.length;
        float length=planMinutes.isEmpty()?334:304;
        if(!planMinutes.isEmpty())cap(c,planMinutes,338,627,4.8f,SOFT,30);
        // Long household plans can exceed the horizontal pixel budget.
        if (total > 100) {
            fill(TRACK);
            c.drawRoundRect(14,624,14+length,627,1.5f,1.5f,p);
            fill(accent);
            c.drawRoundRect(14,624,14+length*record.entries.size()/total,627,1.5f,1.5f,p);
            return;
        }
        float step = length / total;
        float gap = Math.min(2f, step*.25f);
        for (int i=0; i<total; i++) {
            fill(i < record.entries.size() ? accent : TRACK);
            float x = 14 + step*i;
            c.drawRoundRect(x,624,x+step-gap,627,1.5f,1.5f,p);
        }
    }

    // Household Ghost's actual columns and switch geometry. Power and range
    // are deliberately absent from a manually entered set.
    private static final int[] CENTRES = {132,224,330,442};
    private static final int[] WIDTHS = {74,76,108,88};
    private static final String[] TITLES = {"LB","REPS","VOLUME","PEAK W"};
    private static final int DIM=0xff98a6b6, RULE=0x30ffffff;
    private static final float GHOST_SCALE = 213f/480;
    private float buttonLeft() { return muted ? 176 : prior == null ? 106 : 0; }

    private void positionGhostSwitch() {
        LayoutParams lp = (LayoutParams)ghostButton.getLayoutParams();
        lp.leftMargin = Math.round(540 + (buttonLeft()-252)*3*GHOST_SCALE);
        lp.topMargin = 228;
        ghostButton.setLayoutParams(lp);
        ghostButton.setContentDescription(muted ? "Turn on Ghost Mode" : "Turn off Ghost Mode");
    }

    private String caption() {
        if(monitored && (!currentReading() || host.preparing()))return "LAST WORKOUT";
        // A household value may reflect two cables or assistance. Keep the
        // actual result visible but compare only like-for-like volume.
        if (move.unweighted || reps == 0 || prior.weight <= 0 || prior.reps <= 0
                || prior.volume != (long)prior.weight*prior.reps) return "LAST WORKOUT";
        int gap = prior.volume - weight*reps;
        if (gap == 0) return "VOLUME MATCHED";
        if (gap > 0 && gap <= weight)
            return gap == weight ? "ONE MORE REP TO MATCH" : "ONE MORE REP TO LEAD";
        return gap > 0 ? gap + " LB TO MATCH" : -gap + " LB AHEAD";
    }

    private void comparison(Canvas c) {
        int level = c.save();
        c.translate(180-252*GHOST_SCALE,78.5f);
        c.scale(GHOST_SCALE,GHOST_SCALE);
        float left = buttonLeft();
        boolean both = !muted && prior != null;
        fill(0xee10141b);
        c.drawRoundRect(left,0,504-left,both ? 206 : 48,22,22,p);
        fill(muted ? DIM : accent);
        c.drawRoundRect(left+12,8,left+144,40,16,16,p);
        fill(0xff10141b);
        c.drawCircle(left+30,24,9,p);
        fill(muted ? DIM : accent);
        c.drawCircle(left+(muted ? 27 : 33),24,4,p);
        text(c,muted ? "GHOST OFF" : "GHOST ON",left+88,30,16,0xff10141b,host.bold,94);
        if (both) {
            text(c,caption(),324,31,19,TEXT,host.bold,312);
            fill(RULE);
            c.drawRect(16,47,488,48,p);
            c.drawRect(16,151,488,152,p);
            text(c,"LAST",46,102,16,SOFT,host.bold,68);
            text(c,"NOW",46,139,16,accent,host.bold,68);
            currentRow[0]=move.unweighted||weight==Session.NEEDS_WEIGHT?"–":!monitored ? Integer.toString(weight) : currentReading() && !host.preparing()?decimal(reading.baseLb):"–";
            currentRow[1]=!monitored || currentReading()?Integer.toString(reps):"–";
            currentRow[2]=move.unweighted || monitored && (!currentReading() || host.preparing())?"–":Integer.toString(weight*reps);
            currentRow[3]=currentReading()?decimal(Math.max(record.turnPeakW,reading.peakW)):"–";
            for (int i=0;i<4;i++) {
                text(c,monitored && i==3?"EST W":TITLES[i],CENTRES[i],68,15,DIM,host.bold,WIDTHS[i]);
                text(c,previousRow[i],CENTRES[i],105,36,SOFT,host.tall,WIDTHS[i]);
                text(c,currentRow[i],CENTRES[i],143,38,TEXT,host.tall,WIDTHS[i]);
            }
            boolean fresh=currentReading();
            fill(RULE);
            c.drawRect(91,191,235,192,p);
            c.drawRect(343,191,487,192,p);
            text(c,"POWER",46,fresh?172:181,14,SOFT,host.bold,72);
            text(c,"RANGE",296,fresh?172:181,14,SOFT,host.bold,72);
            if(fresh) {
                text(c,decimal(reading.powerW)+" W est.",46,191,13,DIM,host.bold,82);
                text(c,decimal(reading.romIn)+" in",296,191,13,DIM,host.bold,82);
                trace.ghost(c,p,accent);
            } else {
                text(c,"–",163,181,16,DIM,host.bold,130);
                text(c,"–",415,181,16,DIM,host.bold,130);
            }
        } else if (!muted) text(c,"NO MATCH",left+216,30,15,SOFT,host.bold,122);
        c.restoreToCount(level);
    }
}
