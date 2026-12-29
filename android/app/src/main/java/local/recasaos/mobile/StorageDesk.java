package local.recasaos.mobile;

import static local.recasaos.mobile.NativeUi.*;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.format.Formatter;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.webkit.WebMessage;
import android.webkit.WebMessagePort;
import android.webkit.WebView;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** The clipboard and all local path selection live here, outside the WebView.
 * A request from a dashboard can open a chooser or a confirmation, never read
 * the phone or approve its own upload. A clipboard belongs to exactly one tab. */
final class StorageDesk implements StorageView.Commands {
    private final Activity host;
    private final FrameLayout root;
    private final Devices devices;
    private final Runnable changed;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final BroadcastReceiver mounts = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (closed) return;
            changed.run();
            if (screen != null && job == null && active) refreshDrives();
        }
    };
    private WebView page;
    private WebMessagePort port;
    private StorageView screen;
    private Devices.Drive drive;
    private Transfer.Volume place;
    private String current = "/", server;
    private int revision;
    private boolean closed, active, light, fullAccess;
    private AlertDialog popup;
    private LinearLayout progressBar;
    private TextView progressText;
    private volatile Transfer job;
    private long lastUpdate;
    private String lastPhase, pendingMessage;
    private Clip clip;
    private record Clip(Transfer.Volume origin, String title, List<String> paths, boolean moving, boolean owner) {
        boolean remote() { return origin instanceof NasDisk; }
    }

    StorageDesk(Activity host, FrameLayout root, Runnable changed) {
        this.host = host;
        this.root = root;
        this.changed = changed;
        devices = new Devices(host);
        fullAccess = Devices.full();
        IntentFilter filter = new IntentFilter();
        filter.addDataScheme("file");
        filter.addAction(Intent.ACTION_MEDIA_MOUNTED);
        filter.addAction(Intent.ACTION_MEDIA_UNMOUNTED);
        filter.addAction(Intent.ACTION_MEDIA_REMOVED);
        filter.addAction(Intent.ACTION_MEDIA_EJECT);
        if (Build.VERSION.SDK_INT >= 33) host.registerReceiver(mounts,filter,Context.RECEIVER_NOT_EXPORTED);
        else host.registerReceiver(mounts,filter);
    }

    void publish(JSONObject state) throws JSONException { state.put("devices",devices.message()); }
    boolean transferring() { return job != null; }
    boolean visible() { return screen != null || popup != null; }

    void resume() {
        if (closed) return;
        active = true;
        if (fullAccess != Devices.full()) {
            // Folder grants use paths relative to that folder. Full storage
            // uses a different root. Never interpret a pending path under both.
            fullAccess = Devices.full();
            current = "/";
            if (job == null && clip != null && !clip.remote()) {
                clip = null;
                signal(false,false);
            }
        }
        changed.run();
        if (screen != null && job == null) refreshDrives();
        if (pendingMessage != null) {
            String message = pendingMessage;
            pendingMessage = null;
            toast(message);
        }
    }

    void pause() {
        active = false;
        if (popup != null) { popup.dismiss(); popup = null; }
    }

    private void refreshDrives() {
        if (drive == null) return;
        Devices.Drive available = devices.get(drive.id());
        if (available == null || !Devices.key(drive).equals(Devices.key(available))) {
            nas();
            toast("Der Speicher wurde entfernt.");
            return;
        }
        drive = available;
        reload();
    }

    void receive(WebView view, WebMessagePort sender, String origin, JSONObject request) throws JSONException {
        if (!active || closed || job != null || popup != null || screen != null) return;
        String action = request.getString("action");
        if (view != page || port != sender) {
            if (!"open".equals(action)) return;
            clip = null;
            page = view;
            port = sender;
            server = origin;
        }
        if (!origin.equals(server)) return;
        try {
            switch (action) {
                case "open":
                    Devices.Drive chosen = devices.get(request.getString("id"));
                    if (chosen == null) { changed.run(); toast("Speicher nicht verfügbar."); return; }
                    JSONArray rows = request.optJSONArray("paths");
                    if (rows != null && rows.length() > 0) {
                        ArrayList<String> selection = new ArrayList<>();
                        for (int i=0;i<rows.length();i++) selection.add(Transfer.path(rows.getString(i)));
                        boolean owner = request.optBoolean("owner");
                        clip = new Clip(new NasDisk(server,request.optString("token"),owner),"NAS",selection,
                                request.optBoolean("moving"),owner);
                    } else if (clip != null && clip.remote()) clip = null;
                    light = request.optBoolean("light");
                    screen = new StorageView(host,this,light);
                    root.addView(screen,new FrameLayout.LayoutParams(-1,-1));
                    disk(chosen.id());
                    break;
                case "clear": clear(); break;
                case "state": signal(false,false); break;
                case "paste":
                    if (clip == null || clip.remote()) return;
                    String path = Transfer.path(request.getString("path"));
                    Transfer.Volume output = new NasDisk(server,request.optString("token"),request.optBoolean("owner"));
                    confirm(output,path,"NAS · "+server+("\n"+path));
                    break;
            }
        } catch (IOException | RuntimeException e) { toast("Prüfe die Dateiauswahl und deine Anmeldung."); }
    }

    private void signal(boolean clear, boolean reload) {
        if (port == null) return;
        try {
            boolean local = clip != null && !clip.remote();
            JSONObject data = new JSONObject().put("type","storage").put("clear",clear).put("reload",reload)
                    .put("count",local ? clip.paths().size() : 0).put("moving",local && clip.moving());
            port.postMessage(new WebMessage(data.toString()));
        } catch (JSONException | IllegalStateException ignored) { }
    }

    private void toast(String message) {
        if (closed) return;
        if (!active) { pendingMessage = message; return; }
        Toast.makeText(host,message,Toast.LENGTH_LONG).show();
    }

    @Override public void disk(String id) {
        if (!active || job != null || screen == null) return;
        Devices.Drive next = devices.get(id);
        if (next == null) { toast("Speicher nicht verfügbar."); return; }
        drive = next;
        current = "/";
        reload();
    }

    @Override public void open(String path) {
        if (job != null || screen == null) return;
        current = path;
        reload();
    }

    @Override public void reload() {
        if (screen == null || !active || job != null || drive == null) return;
        int checked = ++revision;
        Devices.Drive selected = drive;
        String path = current;
        screen.location(devices.list(),drive.id(),devices.rootLabel(drive) + (path.equals("/") ? "" : path));
        screen.status("Ordner öffnen …");
        place = null;
        worker.execute(() -> {
            try {
                Transfer.Volume disk = devices.disk(selected);
                List<Transfer.Item> contents = disk == null ? Collections.emptyList() : disk.children(path);
                if (disk != null) contents.sort((a,b) -> a.folder() == b.folder() ?
                        String.CASE_INSENSITIVE_ORDER.compare(a.name(),b.name()) : (a.folder() ? -1 : 1));
                ui.post(() -> {
                    if (screen == null || revision != checked || closed) return;
                    place = disk;
                    if (disk == null) screen.accessPrompt();
                    else screen.render(contents,clip==null?0:clip.paths().size(),clip!=null && clip.moving());
                });
            } catch (IOException | RuntimeException e) {
                ui.post(() -> {
                    if (screen == null || revision != checked || closed) return;
                    screen.status("Dieser Ordner ist nicht zugänglich. Prüfe den Speicherzugriff oder gehe zurück.");
                });
            }
        });
    }

    @Override public void nas() {
        if (screen == null || job != null) return;
        ++revision;
        root.removeView(screen);
        screen = null;
        place = null;
        drive = null;
        if (clip != null && clip.remote()) clip = null;
        if (page != null) page.requestFocus();
        signal(false,false);
        ui.post(() -> { if (!closed && active) changed.run(); });
    }

    @Override public void back() {
        if (screen == null || job != null || screen.clearSelection()) return;
        if (!current.equals("/")) open(Transfer.parent(current));
        else nas();
    }

    @Override public void choose(boolean full) {
        if (!active || drive == null || job != null) return;
        try {
            if (full) devices.grantFull();
            else devices.select(drive);
        } catch (RuntimeException e) { toast("Android konnte die Speicherfreigabe nicht öffnen."); }
    }

    @Override public void access() {
        if (!active || drive == null || job != null || popup != null) return;
        AlertDialog.Builder info = new AlertDialog.Builder(host).setTitle("Speicherzugriff")
                .setNegativeButton("Schließen",null);
        if (Devices.full()) {
            info.setMessage("Android erlaubt Zugriff auf den gemeinsamen Speicher. Du kannst diese Freigabe in Android ändern.")
                    .setPositiveButton("Android-Einstellungen",(d,w)->choose(true));
        } else if (place != null) {
            String[] options = Build.VERSION.SDK_INT >= 30
                    ? new String[]{"Anderen Ordner auswählen","Gesamten Speicher freigeben","Ordnerfreigabe aufheben"}
                    : new String[]{"Anderen Ordner auswählen","Ordnerfreigabe aufheben"};
            info.setItems(options,(dialog,index) -> {
                if (index == 0) choose(false);
                else if (index == options.length-1) {
                    devices.forget(drive);
                    current = "/";
                    clear();
                } else choose(true);
            });
        } else {
            info.setMessage("Wähle für „"+drive.label()+"“ den Ordner aus, den du in Dateien sehen möchtest.")
                    .setPositiveButton("Ordner auswählen",(d,w)->choose(false));
            if (Build.VERSION.SDK_INT >= 30) info.setNeutralButton("Gesamter Speicher",(d,w)->choose(true));
        }
        show(info);
    }

    boolean result(int request, int code, Intent data) {
        if (request != Devices.CHOOSE) return false;
        if (code == Activity.RESULT_OK && data != null && drive != null) {
            try {
                devices.remember(drive,data);
                if (clip != null && clip.origin().id().equals(Devices.key(drive))) clip = null;
                current = "/";
            } catch (IOException e) { toast(e.getMessage()); }
            catch (RuntimeException e) { toast("Speicherzugriff konnte nicht übernommen werden."); }
        }
        reload();
        return true;
    }

    private void show(AlertDialog.Builder builder) {
        if (!active || popup != null || closed) return;
        AlertDialog dialog = builder.create();
        popup = dialog;
        dialog.setOnDismissListener(d -> {
            if (popup == dialog) popup = null;
            if (active && !closed && screen == null && job == null) changed.run();
        });
        dialog.show();
    }

    @Override public void folder() {
        if (!active || place == null || job != null) return;
        EditText name = new EditText(host);
        name.setSingleLine(true);
        name.setHint("Ordnername");
        name.setSaveEnabled(false);
        show(new AlertDialog.Builder(host).setTitle("Neuer Ordner").setView(name)
                .setNegativeButton("Abbrechen",null).setPositiveButton("Erstellen",(d,w) -> {
                    String part = name.getText().toString().trim();
                    if (!Endpoint.filePart(part)) { toast("Bitte wähle einen gültigen Namen."); return; }
                    Transfer.Volume disk = place;
                    String base = current;
                    if (disk == null || !active) return;
                    worker.execute(() -> {
                        try {
                            disk.folder(Transfer.child(base,part));
                            ui.post(this::reload);
                        } catch (IOException | RuntimeException e) {
                            ui.post(() -> toast("Ordner konnte nicht angelegt werden. Prüfe Namen und Speicherzugriff."));
                        }
                    });
                }));
    }

    @Override public void copy(List<String> selection, boolean move) {
        if (!active || place == null || selection.isEmpty() || job != null) return;
        clip = new Clip(place,drive.label(),selection,move,false);
        signal(true,false);
        reload();
    }

    @Override public void paste() {
        if (!active || place == null || clip == null || job != null) return;
        confirm(place,current,devices.rootLabel(drive) + (current.equals("/") ? "" : current));
    }

    @Override public void clear() {
        if (job != null) return;
        boolean remote = clip != null && clip.remote();
        clip = null;
        signal(remote,false);
        reload();
    }

    private static String displayPath(String name) {
        return name.replaceAll("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]", " ");
    }

    private void confirm(Transfer.Volume target, String path, String name) {
        Clip selected = clip;
        if (selected == null || job != null || !active) return;
        String action = selected.moving() ? "Verschieben" : "Kopieren";
        StringBuilder text = new StringBuilder(selected.title());
        if (selected.remote()) text.append(" · ").append(server);
        text.append("\n");
        int count = selected.paths().size();
        for (int i=0;i<Math.min(3,count);i++) {
            text.append("• ").append(displayPath(Transfer.base(selected.paths().get(i)))).append("\n");
        }
        if (count > 3) text.append("und ").append(count-3).append(" weitere\n");
        text.append("\nZiel\n").append(displayPath(name)).append("\n\nBei gleichem Namen werden beide Versionen behalten.");
        if (selected.moving()) {
            text.append(selected.remote() && selected.owner()
                    ? "\nNach der Prüfung werden die Originale in den NAS-Papierkorb verschoben."
                    : "\nNach der Prüfung werden die Originale an der Quelle gelöscht.");
        }
        show(new AlertDialog.Builder(host).setTitle(action+"?").setMessage(text)
                .setNegativeButton("Abbrechen",null)
                .setPositiveButton(action,(d,w)->{
                    if (clip == selected && job == null && active) begin(selected,target,path);
                }));
    }

    private void begin(Clip selection, Transfer.Volume target, String path) {
        ++revision;
        lastUpdate = 0;
        lastPhase = null;
        Transfer transfer = new Transfer(selection.origin(),target,this::progress);
        job = transfer;
        progressBar = new LinearLayout(host);
        progressBar.setGravity(Gravity.CENTER_VERTICAL);
        progressBar.setBackgroundColor(CARD);
        int p = dp(host,12);
        progressBar.setPadding(p,p,p,p);
        progressText = label(host,"Auswahl prüfen …",14,TEXT,true);
        progressText.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        progressBar.addView(progressText,new LinearLayout.LayoutParams(0,-2,1));
        progressBar.addView(button(host,"Abbrechen",SURFACE,transfer::cancel));
        FrameLayout back = new FrameLayout(host);
        back.setBackgroundColor(0x70000000);
        back.setClickable(true);
        back.addView(progressBar,new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM));
        root.addView(back,new FrameLayout.LayoutParams(-1,-1));
        host.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        worker.execute(() -> {
            try {
                Transfer.Result result = transfer.run(selection.paths(),path,selection.moving());
                String files = result.files()+(result.files()==1 ? " Datei" : " Dateien");
                String folders = result.folders()+" Ordner";
                String items = result.folders()==0 ? files : result.files()==0 ? folders : files+" und "+folders;
                String message = items+(selection.moving() ? " verschoben." : " kopiert.");
                if (result.renamed() > 0) message += " Beide Versionen wurden behalten.";
                String done = message;
                ui.post(() -> finish(transfer,back,done,true));
            } catch (IOException | RuntimeException e) {
                String reason = transfer.stopped() ? "Übertragung abgebrochen." :
                        e instanceof Transfer.Failure ? e.getMessage() :
                        "Übertragung unvollständig. Prüfe Verbindung, Speicher und Berechtigungen.";
                ui.post(() -> finish(transfer,back,reason,false));
            }
        });
    }

    private void progress(String phase, int files, long bytes, long total) {
        long now = SystemClock.elapsedRealtime();
        if (now - lastUpdate < 400 && phase.equals(lastPhase)) return;
        lastUpdate = now;
        lastPhase = phase;
        String text = phase+" · "+files+" geprüft\n"+Formatter.formatShortFileSize(host,bytes)+
                (total > 0 ? " / "+Formatter.formatShortFileSize(host,total) : "");
        ui.post(() -> { if (!closed && job != null) progressText.setText(text); });
    }

    private void finish(Transfer transfer, FrameLayout mask, String message, boolean success) {
        if (closed || job != transfer) return;
        job = null;
        root.removeView(mask);
        host.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        boolean remote = clip != null && clip.remote();
        if (success || remote || transfer.stopped() || (clip != null && clip.moving())) clip = null;
        signal(remote, true);
        if (page == null) nas();
        else reload();
        toast(message);
        changed.run();
    }

    void leaving(WebView leaving) {
        if (page != leaving) return;
        if (job == null) {
            if (popup != null) popup.dismiss();
            nas();
        }
        clip = null;
        page = null;
        port = null;
    }

    void close() {
        closed = true;
        pause();
        host.unregisterReceiver(mounts);
        ui.removeCallbacksAndMessages(null);
        Transfer run = job;
        if (run != null) run.cancel();
        worker.shutdownNow();
        clip = null;
        port = null;
        page = null;
    }
}
