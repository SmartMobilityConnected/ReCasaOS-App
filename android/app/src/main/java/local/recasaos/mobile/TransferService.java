package local.recasaos.mobile;

import android.app.*;
import android.content.*;
import android.os.*;
import android.text.format.Formatter;
import android.widget.*;
import java.util.*;
import java.io.IOException;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;

/** Serial, process-local jobs. No credentials, names or paths in intents or notifications. */
public final class TransferService extends Service {
    private static final String CHANNEL="recasa.files";
    private static final int NOTICE=530;
    private static final Handler main=new Handler(Looper.getMainLooper());
    private static final List<Job> queue=new ArrayList<>();
    private static final Deque<String> history=new ArrayDeque<>();
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private Job running;
    private int lastId;
    private boolean closing;

    static final class Job {
        final String label;
        final Transfer transfer;
        final List<String> paths;
        final String destination;
        final boolean move;
        Consumer<Boolean> onFinish;
        volatile String detail="Wartet";
        volatile int percent=-1;
        long tick;
        Job(String label, Transfer.Volume source, List<String> paths, Transfer.Volume target,
            String destination,boolean move, Consumer<Boolean> finish) {
            this.label=label;
            this.paths=new ArrayList<>(paths);
            this.destination=destination;
            this.move=move;
            this.onFinish=finish;
            transfer=new Transfer(source,target,this::progress);
        }
        void progress(String phase,int files,long bytes,long total) {
            long now=SystemClock.elapsedRealtime();
            if (now-tick<350 && detail.startsWith(phase)) return;
            tick=now;
            percent=total<=0?-1:(int)Math.min(100,100d*bytes/total);
            detail=phase+" · "+files+" geprüft · "+(percent<0?bytes/1024+" KB":percent+" %");
        }
        String status() {return transfer.stopped()?"Wird abgebrochen …":transfer.paused()?"Pausiert":detail;}
    }

    static boolean busy(){ return !queue.isEmpty(); }
    static boolean submit(Activity host,Job job) {
        queue.add(job);
        try {
            if(host.startForegroundService(new Intent(host,TransferService.class))!=null)return true;
        } catch(RuntimeException ignored) {}
        queue.remove(job);
        Toast.makeText(host,"Übertragung konnte nicht starten.",Toast.LENGTH_LONG).show();
        return false;
    }

    static void show(Activity host) {
        LinearLayout rows=new LinearLayout(host);
        rows.setOrientation(LinearLayout.VERTICAL);
        int p=NativeUi.dp(host,18);
        rows.setPadding(p,p,p,0);
        ScrollView scroll=new ScrollView(host);
        scroll.addView(rows);
        AlertDialog.Builder manager=new AlertDialog.Builder(host).setTitle("Übertragungen").setView(scroll)
                .setPositiveButton("Schließen",null);
        if(Build.VERSION.SDK_INT>=33 && host.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                !=android.content.pm.PackageManager.PERMISSION_GRANTED)
            manager.setNeutralButton("Fortschritt melden",(d,w)->host.requestPermissions(
                    new String[]{android.Manifest.permission.POST_NOTIFICATIONS},530));
        AlertDialog dialog=((DashboardActivity)host).dialog(manager);
        Runnable paint=new Runnable() {
            String previous="";
            public void run() {
                if(!dialog.isShowing() || host.isDestroyed())return;
                String state=queue.toString()+history;
                if(!previous.equals(state)) {
                    rows.removeAllViews();
                    previous=state;
                    for(Job job:queue){
                        TextView text=new TextView(host);
                        text.setTextSize(16);
                        rows.addView(text);
                        ProgressBar bar=new ProgressBar(host,null,android.R.attr.progressBarStyleHorizontal);
                        rows.addView(bar);
                        LinearLayout actions=new LinearLayout(host);
                        Button pause=new Button(host);
                        pause.setOnClickListener(v->job.transfer.pause(!job.transfer.paused()));
                        actions.addView(pause);
                        Button cancel=new Button(host);
                        cancel.setText(R.string.cancel_transfer);
                        cancel.setOnClickListener(v->job.transfer.cancel());
                        actions.addView(cancel);
                        rows.addView(actions);
                        text.setTag(job);
                    }
                    TextView summary=new TextView(host);
                    summary.setText(history.isEmpty()?(queue.isEmpty()?"Keine Übertragungen":""):
                            "Zuletzt\n\n"+String.join("\n\n",history));
                    rows.addView(summary);
                }
                int i=0;
                for(Job job:queue){
                    TextView text=(TextView)rows.getChildAt(i++);
                    text.setText(host.getString(R.string.transfer_progress,job.label,job.status()));
                    ProgressBar bar=(ProgressBar)rows.getChildAt(i++);
                    bar.setIndeterminate(job.percent<0);
                    if(job.percent>=0)bar.setProgress(job.percent);
                    LinearLayout actions=(LinearLayout)rows.getChildAt(i++);
                    ((Button)actions.getChildAt(0)).setText(job.transfer.paused()?"Fortsetzen":"Pause");
                }
                main.postDelayed(this,450);
            }
        };
        dialog.setOnDismissListener(d->main.removeCallbacks(paint));
        paint.run();
    }

    private Notification notice(){
        Intent open=new Intent(this,DashboardActivity.class).setAction("recasa.manager")
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP|Intent.FLAG_ACTIVITY_CLEAR_TOP);
        Notification.Builder n=new Notification.Builder(this,CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_upload)
                .setContentTitle("ReCasaOS · Übertragungen ("+queue.size()+")")
                .setContentText(running==null?"Wird vorbereitet":running.status())
                .setOnlyAlertOnce(true).setOngoing(true).setVisibility(Notification.VISIBILITY_SECRET)
                .setContentIntent(PendingIntent.getActivity(this,530,open,PendingIntent.FLAG_IMMUTABLE));
        if(running!=null)n.setProgress(100,Math.max(0,running.percent),running.percent<0);
        return n.build();
    }
    private final Runnable refresh=new Runnable(){
        public void run(){
            if(running!=null && !closing){
                getSystemService(NotificationManager.class).notify(NOTICE,notice());
                main.postDelayed(this,1200);
            }
        }
    };
    @Override public int onStartCommand(Intent intent,int flags,int id){
        lastId=id;
        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel(CHANNEL,"Dateiübertragungen",NotificationManager.IMPORTANCE_LOW));
        startForeground(NOTICE,notice());
        next();
        return START_NOT_STICKY;
    }
    private void next(){
        if(closing || running!=null)return;
        if(queue.isEmpty()){stopSelf(lastId);return;}
        Job current=queue.get(0);
        running=current;
        refresh.run();
        worker.execute(()->{
            boolean ok=false;
            String message;
            try {
                Transfer.Result result=current.transfer.run(current.paths,current.destination,current.move);
                message=(current.move?"Verschoben":"Kopiert")+" · "+result.files()+" Dateien · "+result.folders()+" Ordner";
                if(result.renamed()>0)message+=" · Beide Versionen behalten";
                ok=true;
            } catch(IOException | RuntimeException e){
                message=current.transfer.stopped()?"Abgebrochen":e instanceof Transfer.Failure?e.getMessage():
                        "Unvollständig. Verbindung und Speicher prüfen.";
            }
            String label=message;
            boolean success=ok;
            main.post(()->complete(current,success,label));
        });
    }
    private void complete(Job job,boolean ok,String message) {
        if(!queue.remove(job))return;
        running=null;
        main.removeCallbacks(refresh);
        history.addFirst(job.label+"\n"+message);
        while(history.size()>10)history.removeLast();
        if(job.onFinish!=null)job.onFinish.accept(ok);
        Toast.makeText(this,message,Toast.LENGTH_SHORT).show();
        next();
    }
    @Override public void onTimeout(int startId,int type){stopSelf();}
    @Override public void onDestroy(){
        closing=true;
        main.removeCallbacks(refresh);
        for(Job job:new ArrayList<>(queue)){
            job.transfer.cancel();
            complete(job,false,"Android hat die Übertragung beendet.");
        }
        worker.shutdownNow();
        super.onDestroy();
    }
    @Override public IBinder onBind(Intent intent){return null;}
}
