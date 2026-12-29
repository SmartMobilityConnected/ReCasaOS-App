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
final class StorageDesk {
    private final Activity host;
    private final FrameLayout root;
    private final Devices devices;
    private final Runnable changed;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final BroadcastReceiver mounts = new BroadcastReceiver() {
        public void onReceive(Context context, Intent intent) {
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
    private Runnable afterUnlock;
    private java.util.Map<String,Transfer.Item> listed = Collections.emptyMap();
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
        if (afterUnlock != null) { Runnable next = afterUnlock; afterUnlock = null; next.run(); }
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
                    screen = new StorageView(host,this,light,request.optString("lang","de_de"));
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

    public void disk(String id) {
        if (!active || job != null || screen == null) return;
        Devices.Drive next = devices.get(id);
        if (next == null) { toast("Speicher nicht verfügbar."); return; }
        drive = next;
        current = "/";
        reload();
    }

    public void open(String path) {
        if (job != null || screen == null) return;
        current = path;
        reload();
    }

    public void reload() {
        if (screen == null || !active || job != null || drive == null) return;
        int checked = ++revision;
        Devices.Drive selected = drive;
        String path = current;
        screen.location(devices,drive,path,checked);
        listed = Collections.emptyMap();
        place = null;
        worker.execute(() -> {
            try {
                Transfer.Volume disk = devices.disk(selected);
                List<Transfer.Item> contents = disk == null ? Collections.emptyList() : disk.children(path);
                java.util.Map<String,Transfer.Item> index = Transfer.index(contents);
                long[] space = devices.space(selected);
                ui.post(() -> {
                    if (screen == null || revision != checked || closed) return;
                    place = disk;
                    listed = index;
                    screen.render(disk,contents,clip==null?0:clip.paths().size(),clip!=null && clip.moving(),space,null);
                });
            } catch (IOException | RuntimeException e) {
                ui.post(() -> {
                    if (screen == null || revision != checked || closed) return;
                    screen.render(null,Collections.emptyList(),0,false,new long[2],"Dieser Ordner ist nicht zugänglich. Prüfe den Speicherzugriff oder gehe zurück.");
                });
            }
        });
    }

    public void nas() {
        if (screen == null || job != null) return;
        ++revision;
        root.removeView(screen);
        screen.dispose();
        picker = null;
        afterUnlock = null;
        listed = Collections.emptyMap();
        screen = null;
        place = null;
        drive = null;
        if (clip != null && clip.remote()) clip = null;
        if (page != null) page.requestFocus();
        signal(false,false);
        ui.post(() -> { if (!closed && active) changed.run(); });
    }

    public void back() {
        if (screen != null && job == null) screen.back();
    }

    public void choose(boolean full) {
        if (!active || drive == null || job != null) return;
        try {
            if (full) devices.grantFull();
            else devices.select(drive);
        } catch (RuntimeException e) { toast("Android konnte die Speicherfreigabe nicht öffnen."); }
    }

    public void access() {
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
        if (request == PICK_LOCAL) { picked(code,data); return true; }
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

    // Only the isolated, asset-only browser has this port. Never route a
    // storage command from the network-facing page into local().
    void local(StorageView sender, JSONObject command) throws JSONException, IOException {
        if (closed || !active || sender != screen || job != null || popup != null || drive == null) return;
        String action = command.getString("action");
        if (!"nas".equals(action) && !"close".equals(action) && command.getInt("revision") != revision) return;
        switch (action) {
            case "nas": nas(); return;
            case "close":
                nas();
                if (port != null) port.postMessage(new WebMessage("{\"type\":\"closeFiles\"}"));
                return;
            case "disk": disk(command.getString("id")); return;
            case "open": open(Transfer.path(command.getString("path"))); return;
            case "up": if (current.equals("/")) nas(); else open(Transfer.parent(current)); return;
            case "reload": reload(); return;
            case "access": access(); return;
            case "choose": choose(false); return;
            case "full": choose(true); return;
            case "clear": clear(); return;
        }
        if (place == null) return;
        Transfer.Volume disk = place;
        Devices.Drive selected = drive;
        String base = current;
        if ("view".equals(action) || "directory".equals(action)) {
            String path = action.equals("view") ? Transfer.path(command.getString("path")) : current;
            int request = revision;
            worker.execute(() -> {
                try {
                    Intent open = LocalFiles.open(host,disk,path,"directory".equals(action));
                    ui.post(() -> {
                        if (screen != sender || revision != request || !active) return;
                        try { host.startActivity(open); }
                        catch (RuntimeException e) { toast("Auf diesem Gerät ist keine passende App verfügbar."); }
                    });
                } catch (IOException | RuntimeException e) { ui.post(() -> toast("Öffnen nicht möglich.")); }
            });
            return;
        }
        switch (action) {
            case "folder": case "newFile":
                nameDialog(action,null); return;
            case "paste": paste(); return;
            case "importFiles": case "importTree":
                pick(action,List.of()); return;
        }
        List<Transfer.Item> selection = new ArrayList<>();
        List<String> paths = new ArrayList<>();
        JSONArray entries = command.optJSONArray("paths");
        if (entries == null) entries = new JSONArray().put(command.getString("path"));
        for (int i=0; i<entries.length(); i++) {
            String path = Transfer.path(entries.getString(i));
            Transfer.Item item = listed.get(path);
            if (item == null || !Transfer.parent(path).equals(current)) throw new IOException();
            selection.add(item);
            paths.add(path);
        }
        if (selection.isEmpty()) return;
        Transfer.Item first = selection.get(0);
        switch (action) {
            case "rename": nameDialog(action,first); break;
            case "move": case "copy": copy(paths,"move".equals(action)); break;
            case "export": pick(action,paths); break;
            case "checksum":
                int request = revision;
                toast("Prüfsumme wird berechnet …");
                worker.execute(() -> {
                    try {
                        String sum = disk.digest(first.path(),first.bytes(),new java.util.concurrent.atomic.AtomicBoolean());
                        ui.post(() -> {
                            if (request != revision || sender != screen || !active) return;
                            show(new AlertDialog.Builder(host).setTitle("SHA-256").setMessage(sum)
                                .setPositiveButton("Schließen",null).setNeutralButton("Kopieren",(d,w) ->
                                host.getSystemService(android.content.ClipboardManager.class).setPrimaryClip(
                                android.content.ClipData.newPlainText("SHA-256",sum))));
                        });
                    } catch (IOException | RuntimeException e) { ui.post(() -> toast("Prüfsumme nicht verfügbar.")); }
                });
                break;
            case "remove":
                int ticket = revision;
                String label = selection.size()==1 ? "„"+displayPath(first.name())+"“" : selection.size()+" Elemente";
                show(new AlertDialog.Builder(host).setTitle("Endgültig löschen?")
                        .setMessage(displayPath(devices.rootLabel(selected)+base)+"\n\n"+label+
                            " einschließlich aller enthaltenen Dateien und Unterordner löschen? Dies kann nicht rückgängig gemacht werden.")
                        .setNegativeButton("Abbrechen",null).setPositiveButton("Löschen",(d,w) -> {
                            if (revision == ticket && disk == place && active) {
                                clearLocalClip(disk);
                                mutate(() -> LocalFiles.remove(disk,selection));
                            }
                        }));
                break;
        }
    }

    private void clearLocalClip(Transfer.Volume volume) {
        if (clip != null && !clip.remote() && volume.id().equals(clip.origin().id())) {
            clip = null;
            signal(false,false);
        }
    }

    private interface Edit { void run() throws IOException; }

    private void mutate(Edit action) {
        int request = ++revision;
        place = null;
        worker.execute(() -> {
            try { action.run(); }
            catch (IOException | RuntimeException error) {
                String reason = error instanceof Transfer.Failure ? error.getMessage() :
                        "Die Änderung konnte nicht vollständig ausgeführt werden. Prüfe den Speicherzugriff.";
                ui.post(() -> toast(reason));
            } finally { ui.post(() -> { if (!closed && revision == request) reload(); }); }
        });
    }

    private void nameDialog(String action, Transfer.Item old) {
        boolean folder = "folder".equals(action);
        EditText name = new EditText(host);
        name.setSingleLine(true);
        name.setHint(folder ? "Ordnername" : "Name");
        name.setSaveEnabled(false);
        if (old != null) { name.setText(old.name()); name.selectAll(); }
        Transfer.Volume disk = place;
        String base = current;
        int ticket = revision;
        show(new AlertDialog.Builder(host).setTitle(old != null ? "Umbenennen" : folder ? "Neuer Ordner" : "Neue Datei")
                .setView(name).setNegativeButton("Abbrechen",null)
                .setPositiveButton(old != null ? "Umbenennen" : "Erstellen",(d,w) -> {
                    String part = name.getText().toString().trim();
                    if (!Endpoint.filePart(part)) { toast("Bitte wähle einen gültigen Namen."); return; }
                    if (ticket != revision || disk != place || !active) return;
                    if (old != null) clearLocalClip(disk);
                    mutate(() -> {
                        String path = Transfer.child(base,part);
                        if (old != null) {
                            if (disk instanceof DeviceDisk direct) direct.rename(old,part);
                            else if (disk instanceof TreeDisk tree) tree.rename(old,part);
                            else throw new IOException();
                        } else if (folder) disk.folder(path);
                        else disk.put(path,new java.io.ByteArrayInputStream(new byte[0]),0);
                    });
                }));
    }

    private static final int PICK_LOCAL = 8036;
    private record Pick(String action, Transfer.Volume disk, String folder, String driveKey, List<String> paths) {}
    private Pick picker;

    private void pick(String action, List<String> paths) {
        if (picker != null) return;
        Intent intent;
        if ("importFiles".equals(action)) {
            intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("*/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true);
        } else intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        picker = new Pick(action,place,current,Devices.key(drive),paths);
        try { host.startActivityForResult(intent,PICK_LOCAL); }
        catch (RuntimeException e) { picker = null; toast("Dateiauswahl ist nicht verfügbar."); }
    }

    private void picked(int code, Intent data) {
        Pick chosen = picker;
        picker = null;
        if (chosen == null || screen == null || data == null || code != Activity.RESULT_OK) return;
        worker.execute(() -> {
            try {
                LocalFiles.Picked content = LocalFiles.pick(host,chosen.action(),data);
                ui.post(() -> {
                    if (closed || screen == null || drive == null || !chosen.driveKey().equals(Devices.key(drive))
                            || !current.equals(chosen.folder()) || fullAccess != Devices.full()) return;
                    boolean exporting = "export".equals(chosen.action());
                    Clip selection = exporting ? new Clip(chosen.disk(),drive.label(),chosen.paths(),false,false)
                            : new Clip(content.volume(),content.title(),content.paths(),false,false);
                    Transfer.Volume target = exporting ? content.volume() : chosen.disk();
                    String dest = exporting ? "/" : chosen.folder();
                    String label = exporting ? content.title() : devices.rootLabel(drive)+dest;
                    Runnable ask = () -> {
                        if (screen == null || !active || closed || job != null || popup != null) return;
                        clip = selection;
                        signal(true,false);
                        confirm(target,dest,label);
                    };
                    if (active) ask.run(); else afterUnlock = ask;
                });
            } catch (IOException | RuntimeException e) { ui.post(() -> toast("Die Auswahl ist nicht zugänglich.")); }
        });
    }

    public void copy(List<String> selection, boolean move) {
        if (!active || place == null || selection.isEmpty() || job != null) return;
        clip = new Clip(place,drive.label(),selection,move,false);
        signal(true,false);
        reload();
    }

    public void paste() {
        if (!active || place == null || clip == null || job != null) return;
        confirm(place,current,devices.rootLabel(drive) + (current.equals("/") ? "" : current));
    }

    public void clear() {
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
        if (screen != null) { root.removeView(screen); screen.dispose(); screen = null; }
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
