package local.recasaos.mobile;

import android.app.Activity;
import android.app.Instrumentation;
import android.app.UiAutomation;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.webkit.WebView;

import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

/** Instrument only the isolated preview. Never sent to a NAS or shipped in the app. */
public final class Checks extends Instrumentation {
    private UiAutomation automation;
    private Activity activity;
    private Context context;
    private String stage, selected;
    private int count;

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        selected = args == null ? null : args.getString("suite");
        start();
    }

    private void step(String value) {
        stage = value;
        Bundle state = new Bundle();
        state.putString("step", value);
        sendStatus(0, state);
    }

    private void check(boolean value, String test) {
        if (!value) throw new AssertionError(test);
        count++;
    }

    private void until(BooleanSupplier test, String label) {
        // The Windows test host can run the AVD in pure software. Give its
        // keystore and system picker enough time even during a cold start.
        long end = SystemClock.uptimeMillis() + 120000;
        while (SystemClock.uptimeMillis() < end) {
            if (test.getAsBoolean()) { count++; return; }
            SystemClock.sleep(250);
        }
        throw new AssertionError(label);
    }

    private void walk(AccessibilityNodeInfo node, Predicate<AccessibilityNodeInfo> wanted,
                      ArrayList<AccessibilityNodeInfo> results) {
        if (node == null) return;
        if (wanted.test(node)) results.add(node);
        for (int i = 0; i < node.getChildCount(); i++) walk(node.getChild(i), wanted, results);
    }

    private ArrayList<AccessibilityNodeInfo> nodes(Predicate<AccessibilityNodeInfo> wanted) {
        ArrayList<AccessibilityNodeInfo> results = new ArrayList<>();
        walk(automation.getRootInActiveWindow(), wanted, results);
        return results;
    }

    private AccessibilityNodeInfo find(String name) {
        ArrayList<AccessibilityNodeInfo> items = nodes(n -> context.getPackageName().equals(String.valueOf(n.getPackageName()))
                && (name.toUpperCase(java.util.Locale.GERMAN).equals(String.valueOf(n.getText()).toUpperCase(java.util.Locale.GERMAN)) || name.equals(String.valueOf(n.getContentDescription()))));
        return items.isEmpty() ? null : items.get(0);
    }

    private void waitLabel(String name) { until(() -> find(name) != null, "expected " + name); }

    private void click(String name) {
        until(() -> {
            AccessibilityNodeInfo item = find(name);
            return item != null && item.performAction(AccessibilityNodeInfo.ACTION_CLICK);
        }, "tap " + name);
    }

    private void type(int pos, String testValue) {
        until(() -> {
            ArrayList<AccessibilityNodeInfo> fields = nodes(n -> n.isPassword() && n.isEditable());
            if (fields.size() <= pos) return false;
            Bundle args = new Bundle();
            args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, testValue);
            return fields.get(pos).performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
        }, "native password input " + pos);
    }

    private WebView lastWeb(View parent) {
        if (parent instanceof WebView) return (WebView) parent;
        if (parent instanceof ViewGroup group) {
            for (int i = group.getChildCount() - 1; i >= 0; i--) {
                WebView result = lastWeb(group.getChildAt(i));
                if (result != null) return result;
            }
        }
        return null;
    }

    private String evaluate(String code) {
        AtomicReference<String> result = new AtomicReference<>();
        CountDownLatch latch = new CountDownLatch(1);
        runOnMainSync(() -> {
            WebView web = lastWeb(activity.getWindow().getDecorView());
            if (web == null || !web.isShown()) { latch.countDown(); return; }
            web.evaluateJavascript(code, value -> { result.set(value); latch.countDown(); });
        });
        try { latch.await(8, TimeUnit.SECONDS); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        return result.get();
    }

    private void expect(String code, String label) { until(() -> "true".equals(evaluate("Boolean(" + code + ")")), label); }
    private void home() { expect("document.querySelector('[data-phone-tab=settings]') && document.querySelector('[data-phone-store]')", "dashboard"); }
    private void settings() {
        evaluate("document.querySelector('[data-phone-tab=settings]').click()");
        expect("document.querySelector('[data-settings-tab=accounts]')?.getClientRects().length", "category list");
        evaluate("document.querySelector('[data-settings-tab=accounts]').click()");
        expect("document.querySelector('#settings-accounts [data-phone-group=lock][data-ready] .phone-lock')?.getClientRects().length", "lock in accounts");
    }

    private void password() {
        step("Kennwort einrichten und falsche Eingaben abweisen");
        LockStore store = new LockStore(context);
        String first = UUID.randomUUID().toString();
        String other = UUID.randomUUID().toString();
        settings();
        evaluate("document.querySelector('.phone-lock').click()");
        waitLabel("Sperre aktivieren");
        type(0, first);
        type(1, other);
        click("Sperre aktivieren");
        waitLabel("Die Kennwörter stimmen nicht überein.");
        check(!store.enabled(), "mismatch did not enable");
        type(1, first);
        click("Sperre aktivieren");
        until(store::enabled, "enabled");
        expect("!document.querySelector('.phone-lock-now').hidden", "settings refreshed after activation");
        evaluate("document.querySelector('.phone-lock-now').click()");
        waitLabel("Entsperren");
        type(0, other);
        click("Entsperren");
        waitLabel("Das App-Kennwort stimmt nicht.");
        type(0, first);
        click("Entsperren");
        until(() -> find("Entsperren") == null, "unlocked");
        step("Beim App-Wechsel sperren und Kennwort ändern");
        runOnMainSync(() -> {
            callActivityOnStop(activity);
            callActivityOnStart(activity);
        });
        waitLabel("Entsperren");
        type(0, first);
        click("Entsperren");
        until(() -> find("Entsperren") == null, "resumed");
        expect("document.querySelector('#settings-accounts .phone-lock')?.getClientRects().length", "same window");
        evaluate("document.querySelector('.phone-lock').click()");
        waitLabel("Änderungen speichern");
        type(0, first);
        type(1, other);
        type(2, other);
        click("Änderungen speichern");
        until(() -> find("Änderungen speichern") == null, "changed");
        evaluate("document.querySelector('.phone-lock-now').click()");
        waitLabel("Entsperren");
        type(0, first);
        click("Entsperren");
        waitLabel("Das App-Kennwort stimmt nicht.");
        type(0, other);
        click("Entsperren");
        until(() -> find("Entsperren") == null, "new credential");
        step("Nur mit aktuellem Kennwort deaktivieren");
        evaluate("document.querySelector('.phone-lock').click()");
        waitLabel("Sperre ausschalten");
        type(0, first);
        click("Sperre ausschalten");
        waitLabel("Das App-Kennwort stimmt nicht.");
        check(store.enabled(), "still enabled");
        type(0, other);
        click("Sperre ausschalten");
        until(() -> !store.enabled(), "disabled");
        expect("document.querySelector('.phone-lock-now').hidden", "disabled status");
        evaluate("document.querySelector('._settings-close').click()");
    }

    private void biometric() throws Exception {
        step("Verfügbarkeit und Android-Keystore für Biometrie prüfen");
        check(Biometrics.available(context), "enrolled test sensor");
        try {
            Biometrics.prepare();
            check(Biometrics.operation() != null, "keystore operation");
        } finally { Biometrics.remove(); }
        step("Virtuellen Fingerabdruck aktivieren");
        LockStore store = new LockStore(context);
        String secret = UUID.randomUUID().toString();
        settings();
        evaluate("document.querySelector('.phone-lock').click()");
        waitLabel("Sperre aktivieren");
        type(0, secret);
        type(1, secret);
        click("Biometrisch entsperren");
        until(() -> find("Biometrisch entsperren") != null && find("Biometrisch entsperren").isChecked(), "checkbox active");
        step("Kennwort und biometrische Anmeldung speichern");
        click("Sperre aktivieren");
        until(() -> {
            if (find("Biometrie ist nicht verfügbar. Versuche es ohne Biometrie.") != null)
                throw new AssertionError("setup failed");
            return store.biometric();
        }, "biometric login enabled");
        expect("!document.querySelector('.phone-lock-now').hidden", "settings refreshed after activation");
        evaluate("document.querySelector('.phone-lock-now').click()");
        until(() -> evaluate("true") == null, "native lock hides the dashboard");
        step("Fingerabdruck im Android-Systemdialog bestätigen");
        expect("document.querySelector('#settings-accounts .phone-lock')?.getClientRects().length", "biometric unlock");
        evaluate("document.querySelector('.phone-lock').click()");
        waitLabel("Sperre ausschalten");
        type(0, secret);
        click("Sperre ausschalten");
        until(() -> !store.enabled(), "disabled");
    }

    private void navigation() {
        step("App-Store, separates Fenster, Android-Zurück und Dateimanager");
        evaluate("document.querySelector('[data-phone-tab=appstore]').click()");
        expect("document.querySelector('._store-app')", "catalogue");
        evaluate("document.querySelector('.app-panel .modal-close-container button.ml-2').click()");
        expect("location.hash.startsWith('#/appstore')", "app store window");
        expect("document.querySelector('.phone-panel-close')", "standalone store controls");
        sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        expect("location.hash==='#/' && document.querySelector('.app-panel.modal')", "original panel still present");
        sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        expect("!document.querySelector('.app-panel.modal')", "closed original panel");
        evaluate("document.querySelector('[data-phone-tab=files]').click()");
        expect("document.querySelector('.modal.file-panel .modal-close-container div.close-button')?.getClientRects().length || location.hash.startsWith('#/files')", "files opened");
        sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        // The dashboard caches the file manager and toggles visibility on close.
        expect("![...document.querySelectorAll('.modal.is-active')].some(n=>n.getClientRects().length) && location.hash==='#/'", "files closed");
        evaluate("window.open('/ready','_blank'); true");
        expect("location.pathname==='/ready'", "extra window");
        sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        home();
    }

    private void systemClick(String... values) {
        until(() -> {
            ArrayList<AccessibilityNodeInfo> items = nodes(n -> String.valueOf(n.getPackageName()).endsWith(".documentsui")
                    && java.util.Arrays.stream(values).anyMatch(value -> value.equalsIgnoreCase(String.valueOf(n.getText()))));
            for (AccessibilityNodeInfo node : items) {
                for (AccessibilityNodeInfo p = node; p != null; p = p.getParent())
                    if (p.isEnabled() && p.isClickable() && p.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true;
            }
            return false;
        }, "Android picker " + values[0]);
    }

    // Two user-granted document trees in the disposable emulator. The first
    // contains our four-byte A.txt. The second is a folder on a virtual SD card.
    private void localPanel() throws Exception {
        step("Originale Dateiansicht auf dem isolierten Android-Testgerät");
        check(Devices.full(), "test storage permission");
        Devices volumes = new Devices(activity);
        Transfer.Volume phone = volumes.disk(volumes.get("phone"));
        String root = "/ReCasaTest-"+UUID.randomUUID().toString().substring(0,8);
        phone.folder(root);
        phone.folder(root+"/Fotos");
        phone.put(root+"/Fotos/.bytes",new java.io.ByteArrayInputStream(new byte[1536]),1536);
        phone.put(root+"/.hidden",new java.io.ByteArrayInputStream(new byte[0]),0);
        phone.put(root+"/A.txt",new java.io.ByteArrayInputStream(new byte[0]),0);
        evaluate("document.querySelector('[data-phone-tab=files]').click()");
        expect("document.querySelector('[data-device=phone]')","NAS tab loaded");
        expect("window.phoneSettings.files.currentPath && !window.phoneSettings.files.isLoading","NAS folder ready");
        evaluate("window.testRoot=phoneSettings.files.currentPath;phoneSettings.files.getFileList(testRoot+'/Documents')");
        expect("phoneSettings.files.currentPath===testRoot+'/Documents'","second NAS folder");
        sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        expect("phoneSettings.files.currentPath===testRoot && phoneSettings.files.$el.getClientRects().length","Back stays in Files");
        evaluate("document.querySelector('[data-device=phone]').click()");
        expect("location.origin==='https://android-files.invalid'", "offline origin");
        step("Lokale Dateien laden");
        expect("!!window.phoneDisk", "local data port after router startup");
        expect("document.querySelector('.grid-card')", "offline panel");
        step("Geräteordner, Ansicht und Zwischenablage prüfen");
        evaluate("Array.from(document.querySelectorAll('.node-card')).find(x=>x.textContent.includes('"+root.substring(1)+"')).click()");
        expect("document.querySelectorAll('.grid-card').length===2 && document.body.innerText.includes('A.txt')", "hidden by default");
        evaluate("Array.from(document.querySelectorAll('.grid-card')).find(x=>x.textContent.includes('Fotos')).querySelector('.action-btn').click()");
        expect("document.querySelector('.context-menu .is-active')?.innerText.includes('Details')","Details in local menu");
        evaluate("Array.from(document.querySelectorAll('.context-menu .dropdown-item')).find(x=>x.innerText.trim()==='Details').click()");
        expect("document.querySelector('.phone-details')?.innerText.includes('1.536 Bytes')","native folder size with hidden file");
        sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        expect("!document.querySelector('.phone-details') && document.body.innerText.includes('A.txt')","Back closes Details");
        evaluate("Array.from(document.querySelectorAll('.node-card')).find(x=>x.textContent.includes('Fotos')).click()");
        expect("document.querySelectorAll('.grid-card').length===0 && document.body.innerText.includes('Fotos')","open subfolder");
        sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        expect("document.querySelectorAll('.grid-card').length===2 && document.body.innerText.includes('A.txt')","Back to local folder");
        String button = "document.querySelectorAll('.view-btns p[role=button]')";
        evaluate(button+"[0].click()");
        expect("document.querySelectorAll('.grid-card').length===3 && document.body.innerText.includes('.hidden')", "show hidden");
        evaluate(button+"[0].click();"+button+"[2].click()");
        expect("document.querySelectorAll('.node-list .tbody .tr').length===2", "list view");
        evaluate("document.querySelector('.tool-bar input').click()");
        expect("document.querySelector('.operation-toolbar .toolbar-item')","selection");
        evaluate("document.querySelectorAll('.operation-toolbar .toolbar-item')[1].click()");
        expect("document.querySelector('.phone-paste')","copy to local clipboard");
        evaluate("document.querySelector('.phone-volumes button').click()");
        expect("location.origin==='http://127.0.0.1:39147' && document.querySelector('.phone-paste .button')","NAS paste");
        check("false".equals(evaluate("document.body.innerText.includes('"+root.substring(1)+"')")), "local names isolated");
        for (Transfer.Item file : phone.children(root+"/Fotos")) phone.remove(file);
        for (Transfer.Item file : phone.children(root)) phone.remove(file);
        phone.remove(Transfer.index(phone.children("/")).get(root));
    }

    private void betweenStores() throws Exception {
        step("Test-API für die Dateioberfläche initialisieren");
        String base = "http://127.0.0.1:39147/";
        expect("location.origin==='http://127.0.0.1:39147'","loopback only");
        String session = "fixture-" + UUID.randomUUID();
        FileApiChecks.reset(base,session);
        NasDisk remote = new NasDisk(base,session,true);
        Devices devices = new Devices(activity);
        Transfer.Volume phone = devices.disk(devices.get("phone"));
        Transfer.Volume card = devices.disk(devices.get("card-1"));
        check(phone != null && card != null, "two test trees");
        boolean provision = Devices.full();
        if (provision) {
            check(!Transfer.index(phone.children("/")).containsKey("/A.txt"), "empty emulator test path");
            phone.put("/A.txt",new java.io.ByteArrayInputStream(new byte[]{1,2,3,4}),4);
        }
        check(Transfer.index(phone.children("/")).get("/A.txt").bytes()==4,"local fixture exists");
        String dest = "/ViaNAS-" + UUID.randomUUID().toString().substring(0,6);
        card.folder(dest);
        step("Handyspeicher auswählen und auf das Test-NAS kopieren");
        evaluate("document.querySelector('[data-phone-tab=files]').click()");
        expect("window.phoneSettings.files?.currentPath==='/DATA' && window.phoneSettings.files?.canChangeHere " +
                "&& document.querySelectorAll('.phone-volumes [data-device]').length===2 " +
                "&& !document.querySelector('.file-panel .loading-overlay')","NAS tab loaded");
        evaluate("document.querySelector('[data-device=phone]').click()");
        expect("document.querySelector('.grid-card') && document.body.innerText.includes('A.txt')","test phone files");
        evaluate("Array.from(document.querySelectorAll('.grid-card')).find(x=>x.textContent.includes('A.txt')).querySelector('input').click()");
        expect("document.querySelector('.operation-toolbar .toolbar-item')","selection");
        evaluate("document.querySelectorAll('.operation-toolbar .toolbar-item')[1].click()");
        expect("document.querySelector('.phone-paste')","copy selected");
        evaluate("document.querySelector('.phone-volumes button').click()");
        expect("document.querySelector('.phone-paste .button')?.innerText==='Einfügen'", "paste on NAS");
        // The dashboard refreshes its account from its own session on each
        // request. Supply the short-lived test identity on the same UI turn.
        evaluate("window.phoneSettings.files.$store.commit('SET_ACCESS_TOKEN','"+session+"');"+
                "document.querySelector('.phone-paste .button').click()");
        step("Hochladen im Android-Dialog bestätigen");
        waitLabel("Kopieren?");
        click("Kopieren");
        step("Hochladen abgeschlossen und Testdatei auf dem NAS prüfen");
        expect("!document.querySelector('.phone-paste')", "upload clipboard consumed");
        for(int i=0;i<200 && TransferService.busy();i++)Thread.sleep(100);
        check(!TransferService.busy(),"queue settled");
        check(Transfer.index(remote.children("/DATA")).get("/DATA/A.txt").bytes()==4,"NAS content");
        step("NAS-Auswahl auf die virtuelle SD-Karte übertragen");
        evaluate("window.phoneSettings.files.$store.commit('SET_OPERATE_OBJECT',"+
                "{type:'move',item:[{from:'/DATA/A.txt'}]});true");
        expect("window.phoneSettings.files.$store.state.operateObject?.type==='move'", "NAS selection");
        evaluate("window.phoneSettings.files.$store.commit('SET_ACCESS_TOKEN','"+session+"');"+
                "document.querySelector('[data-device=card-1]').click()");
        expect("document.querySelector('.grid-card') && document.body.innerText.includes('"+dest.substring(1)+"')","card contents");
        evaluate("Array.from(document.querySelectorAll('.node-card')).find(x=>x.textContent.includes('"+dest.substring(1)+"')).click()");
        expect("!document.querySelector('.grid-card') && document.body.innerText.includes('"+dest.substring(1)+"') && document.querySelector('.modal-card-head .is-success')","open destination");
        evaluate("document.querySelector('.modal-card-head .is-success').click()");
        step("Verschieben im Android-Dialog bestätigen");
        waitLabel("Verschieben?");
        click("Verschieben");
        step("SD-Karten-Ziel und Prüfsumme abgleichen");
        expect("document.querySelector('.grid-card') && document.body.innerText.includes('A.txt')","card file");
        check(!Transfer.index(remote.children("/DATA")).containsKey("/DATA/A.txt"),"moved off NAS");
        java.util.concurrent.atomic.AtomicBoolean stop = new java.util.concurrent.atomic.AtomicBoolean();
        check(card.digest(dest + "/A.txt",4,stop).equals(phone.digest("/A.txt",4,stop)),"SD contents verified");
        evaluate("document.querySelector('.phone-volumes button').click()");
        expect("!window.phoneSettings.files.$store.state.operateObject && !document.querySelector('.phone-paste')",
                "clear both selections");
        evaluate("window.phoneSettings.files.$store.commit('SET_ACCESS_TOKEN','');true");
        if (provision) {
            card.remove(Transfer.index(card.children(dest)).get(dest+"/A.txt"));
            card.remove(Transfer.index(card.children("/")).get(dest));
            phone.remove(Transfer.index(phone.children("/")).get("/A.txt"));
        }
    }

    private void directory() {
        step("Ordner über Android auswählen");
        evaluate("document.querySelector('[data-phone-tab=files]').click()");
        expect("document.querySelector('#upfolder-btn [data-phone-folder]')", "folder upload");
        // Exercise the real upload input without sending any file to a server.
        evaluate("window.folderList=null; window.phoneSettings.files.uploaderInstance.addFiles=async list=>{" +
                "window.folderList=(await Promise.all([...list].map(async f=>f.relativePath+'='+await f.text()))).sort()};"+
                "const button=document.createElement('button');button.id='checkFile';"+
                "button.onclick=()=>document.querySelector('#upfolder-btn').click();"+
                "button.style.cssText='position:fixed;inset:0;width:100%;height:100%;z-index:1000000';document.body.appendChild(button);true");
        expect("document.elementFromPoint(innerWidth/2,innerHeight/2)?.id==='checkFile'", "folder tap target");
        SystemClock.sleep(900);
        openTestPicker();
        step("Testordner im Android-Systemdialog freigeben");
        SystemClock.sleep(1600);
        if (!nodes(n -> "Download".equals(String.valueOf(n.getText()))).isEmpty()
            && nodes(n -> "ReCasaOrdner".equals(String.valueOf(n.getText()))).isEmpty()) {
            systemClick("Download");
            SystemClock.sleep(1300);
        }
        if (nodes(n -> "Unterordner".equals(String.valueOf(n.getText()))).isEmpty())
            systemClick("ReCasaOrdner");
        systemClick("Diesen Ordner verwenden", "Use this folder");
        systemClick("Zulassen", "Allow");
        expect("window.folderList?.length===2", "two files handed to the dashboard");
        expect("window.folderList.join('|')==='ReCasaOrdner/A.txt=eins|ReCasaOrdner/Unterordner/A.txt=zwei'", "same names and separate paths");
    }

    private void openTestPicker() {
        expect("document.elementFromPoint(innerWidth/2,innerHeight/2)?.id==='checkFile'", "picker tap target");
        SystemClock.sleep(900);
        int[] point = new int[2];
        runOnMainSync(() -> {
            WebView web = lastWeb(activity.getWindow().getDecorView());
            web.getLocationOnScreen(point);
            point[0] += web.getWidth() / 2;
            point[1] += web.getHeight() / 2;
        });
        step("Einmalig auf die Android-Dateiauswahl tippen");
        long start = SystemClock.uptimeMillis();
        for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
            MotionEvent event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, point[0], point[1], 0);
            event.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
            try { automation.injectInputEvent(event, true); }
            finally { event.recycle(); }
            SystemClock.sleep(120);
        }
        // Never tap twice. Accessibility can still show the previous window
        // after DocumentsUI is already in the foreground on a slow emulator.
        until(() -> {
            AccessibilityNodeInfo window = automation.getRootInActiveWindow();
            return window != null && String.valueOf(window.getPackageName()).endsWith(".documentsui");
        }, "foreground Android document picker");
    }

    private void documents(boolean download) {
        String file = "RC" + SystemClock.uptimeMillis() + ".txt";
        step(download ? "Datei als Netzwerkstream speichern" : "Großen Export über Android speichern");
        evaluate("window.sent=false; window.respond=window.phoneSettings.transfer;" +
                "window.phoneSettings.transfer=msg=>{if(msg.action==='stop')window.sent=true;return window.respond(msg)};" +
                (download ? "window.expected='ready';window.phoneSettings.saveFile('/ready','" + file + "')" :
                    "window.expected='ReCasaOS'.repeat(17001);" +
                    "const a=document.createElement('a');a.href=URL.createObjectURL(new Blob([window.expected],{type:'text/plain'}));" +
                    "a.download='" + file + "';a.click();URL.revokeObjectURL(a.href);true"));
        systemClick("Save", "Speichern");
        expect("window.sent", "file saved");
        step("Export über Android auswählen und Inhalt vergleichen");
        evaluate("window.readBack=false;const f=document.createElement('input');f.type='file';f.accept='text/plain';f.multiple=true;f.id='checkFile';" +
                "f.onchange=async()=>window.readBack=(await f.files[0].text())===window.expected;" +
                "f.style.cssText='position:fixed;inset:0;width:100%;height:100%;z-index:1000000';document.body.appendChild(f);true");
        expect("document.elementFromPoint(innerWidth/2,innerHeight/2)?.type==='file'", "picker tap target");
        openTestPicker();
        step("Datei im Systemdialog auswählen");
        systemClick(file);
        expect("window.readBack", "Android document round trip");
        evaluate("document.getElementById('checkFile').remove();window.phoneSettings.transfer=window.respond;true");
    }

    private void phoneFeatures() throws Exception {
        DashboardActivity host=(DashboardActivity)activity;
        step("Interne PDF-Vorschau mit zwei Testseiten");
        java.io.File file=new java.io.File(context.getCacheDir(),"demo.pdf");
        try {
            android.graphics.pdf.PdfDocument doc=new android.graphics.pdf.PdfDocument();
            try(java.io.OutputStream out=new java.io.FileOutputStream(file)) {
                for(int n=1;n<3;n++) {
                    var sheet=doc.startPage(new android.graphics.pdf.PdfDocument.PageInfo.Builder(210,297,n).create());
                    sheet.getCanvas().drawText("Test "+n,15,50,new android.graphics.Paint());
                    doc.finishPage(sheet);
                }
                doc.writeTo(out);
            }finally{doc.close();}
            DeviceDisk disk=new DeviceDisk("preview",context.getCacheDir());
            runOnMainSync(()->Preview.open(host,disk,"/demo.pdf"));
            waitLabel("1 / 2");
            click("Weiter");
            waitLabel("2 / 2");
            click("Schließen");
        } finally {file.delete();}
        step("Teilen in einen NAS-Ordner und Übertragungsmanager");
        String base="http://127.0.0.1:39147/";
        String session="fixture-"+UUID.randomUUID();
        FileApiChecks.reset(base,session);
        android.content.ContentResolver resolver=context.getContentResolver();
        var values=new android.content.ContentValues();
        String name="demo-"+UUID.randomUUID()+".txt";
        values.put("_display_name",name);
        values.put("mime_type","text/plain");
        android.net.Uri uri=resolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI,values);
        check(uri!=null,"temporary media row");
        try {
            try(java.io.OutputStream out=resolver.openOutputStream(uri)){out.write(new byte[]{1,2,3,4});}
            Intent shared=new Intent(Intent.ACTION_SEND).setType("text/plain");
            shared.setClipData(android.content.ClipData.newRawUri("demo",uri));
            shared.putExtra(Intent.EXTRA_STREAM,uri);
            shared.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            context.grantUriPermission(context.getPackageName(),uri,Intent.FLAG_GRANT_READ_URI_PERMISSION);
            evaluate("document.querySelector('[data-phone-tab=files]').click()");
            expect("window.phoneSettings.files?.currentPath==='/DATA'","test folder loaded");
            evaluate("window.phoneSettings.files.$store.commit('SET_ACCESS_TOKEN','"+session+"');true");
            waitForIdleSync();
            runOnMainSync(()->host.onNewIntent(shared));
            waitLabel("Hier speichern");
            click("Hier speichern");
            waitLabel("Kopieren?");
            click("Kopieren");
            NasDisk nas=new NasDisk(base,session,true);
            for(int i=0;i<100 && !Transfer.index(nas.children("/DATA")).containsKey("/DATA/"+name);i++)Thread.sleep(150);
            check(Transfer.index(nas.children("/DATA")).get("/DATA/"+name).bytes()==4,"shared bytes");
            runOnMainSync(()->TransferService.show(host));
            waitLabel("Übertragungen");
            click("Schließen");
        }finally{resolver.delete(uri,null,null);}
        step("NAS-Profil anlegen und zum vorherigen Profil zurückwechseln");
        android.content.SharedPreferences prefs=context.getSharedPreferences("phone",0);
        if(!Biometrics.available(host)){
            prefs.edit().putBoolean("guard",true).apply();
            try{
                AtomicReference<Boolean> allowed=new AtomicReference<>();
                runOnMainSync(()->host.authorize("shutdown",allowed::set));
                check(Boolean.FALSE.equals(allowed.get()),"fail closed without biometric");
            }finally{prefs.edit().remove("guard").apply();}
        }
        String original=new Profile(prefs).address(false);
        runOnMainSync(()->new Servers(host,()->{}).show());
        click("+  NAS hinzufügen");
        waitLabel("Speichern und öffnen");
        until(()->nodes(n->n.isEditable()).size()==3,"profile fields");
        String[] fields={"Testprofil","https://nas.example.org","https://mobile.example.org"};
        for(int i=0;i<fields.length;i++){
            Bundle args=new Bundle();
            args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,fields[i]);
            check(nodes(n->n.isEditable()).get(i).performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,args),"profile input");
        }
        click("Speichern und öffnen");
        until(()->new Servers(host,()->{}).name().equals("Testprofil"),"new profile");
        check(new Profile(prefs).address(true).equals("https://mobile.example.org/"),"mobile address");
        runOnMainSync(()->new Servers(host,()->{}).save(0));
        check(new Profile(prefs).address(false).equals(original),"previous profile");
    }

    private void integrations() throws Exception {
        String base="http://127.0.0.1:39147/";
        String session="fixture-"+UUID.randomUUID();
        FileApiChecks.reset(base,session);
        step("Android-Dateidialog mit Test-NAS");
        String auth=NasDocuments.authority(context);
        android.content.ContentResolver resolver=context.getContentResolver();
        android.net.Uri roots=android.provider.DocumentsContract.buildRootsUri(auth);
        NasDocuments.bind(context,base,session,true,"Test");
        try {
            String id;
            try(android.database.Cursor c=resolver.query(roots,new String[]{"document_id"},null,null,null)) {
                check(c!=null && c.moveToFirst(),"root registered");
                id=c.getString(0);
            }
            android.net.Uri root=android.provider.DocumentsContract.buildDocumentUri(auth,id);
            android.net.Uri uri=android.provider.DocumentsContract.createDocument(resolver,root,"text/plain","probe.txt");
            check(uri!=null,"create provider document");
            try(java.io.OutputStream out=resolver.openOutputStream(uri)){out.write(new byte[]{1,2,3,4});}
            NasDisk disk=new NasDisk(base,session,true);
            for(int i=0;i<80 && !Transfer.index(disk.children("/DATA")).containsKey("/DATA/probe.txt");i++)
                Thread.sleep(100);
            try(java.io.InputStream in=resolver.openInputStream(uri)){
                check(in.read()==1 && in.read()==2 && in.read()==3 && in.read()==4 && in.read()==-1,"provider bytes");
            }
            NasDocuments.bind(context,base,"fixture-"+UUID.randomUUID(),true,"Other");
            try {
                try(java.io.InputStream in=resolver.openInputStream(uri)){check(in==null,"stale URI rejected");}
            } catch(java.io.FileNotFoundException expected){check(true,"expired grant");}
        } finally {NasDocuments.bind(context,null,null,false,null);}
        try(android.database.Cursor c=resolver.query(roots,null,null,null,null)) {
            check(c!=null && c.getCount()==0,"no session");
        }
        step("Widgetwerte, Navigation und Vorschauformate");
        NasWidget.clear(context);
        NasWidget.sample(context,new org.json.JSONArray("[25,50,5,20,45,1048576,421.666666]"));
        android.content.SharedPreferences values=context.getSharedPreferences("widget",0);
        check(values.getString("tx","").replace(',','.').equals("↑  421.67 B/s"),"widget speed");
        check(values.getString("info","").contains("25 %"),"widget storage");
        NasWidget.clear(context);
        check(values.getAll().isEmpty(),"widget reset");
        for(String ext:new String[]{"JPG","webp","mp4","mp3","ogg","pdf"})check(Preview.supports("/file."+ext),ext);
        check(!Preview.supports("/file.mp3.zip"),"unsupported format");
        Profile profile=new Profile(context.getSharedPreferences("demo",0));
        org.json.JSONObject state=profile.message(false,"online",false,false,0);
        state.put("tabs",new org.json.JSONArray().put("files").put("settings"));
        profile.save(state);
        check(profile.message(false,"online",false,false,0).getJSONArray("tabs").getString(0).equals("files"),"nav order");
        try {profile.save(state.put("tabs",new org.json.JSONArray().put("files")));throw new AssertionError();}
        catch(IllegalArgumentException expected){check(true,"keep settings");}
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        try {
            context = getTargetContext();
            check(context.getPackageName().equals(BuildConfig.APPLICATION_ID) && BuildConfig.PREVIEW, "preview only");
            check(android.os.Build.MODEL.contains("sdk") || android.os.Build.HARDWARE.startsWith("ranchu"), "emulator only");
            if ("integrations".equals(selected)) {
                integrations();
                result.putString("result", "OK: " + count);
                finish(Activity.RESULT_OK, result);
                return;
            }
            if ("api".equals(selected)) {
                step("Dateien zwischen Android und lokaler Test-API übertragen");
                int tested = FileApiChecks.run(context);
                result.putString("result", "OK: " + (count + tested));
                finish(Activity.RESULT_OK, result);
                return;
            }
            automation = getUiAutomation();
            step("Android-Vorschau starten");
            LockStore store = new LockStore(context);
            if (store.enabled()) store.remove();
            activity = startActivitySync(new Intent(context, DashboardActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
            home();
            if (selected == null || "lock".equals(selected)) password();
            if ("bio".equals(selected)) biometric();
            if (selected == null || "handoff".equals(selected)) {
                step("Sitzungswechsel und Abmeldung zwischen lokalen Testseiten");
                SessionChecks test = new SessionChecks();
                runOnMainSync(() -> test.open(activity));
                try { check(test.await(), "isolated handoff"); }
                finally { runOnMainSync(test::close); }
            }
            if (selected == null || "ui".equals(selected) || "navigation".equals(selected)) navigation();
            if (selected == null || "ui".equals(selected) || "documents".equals(selected)) documents(false);
            if (selected == null || "stream".equals(selected)) documents(true);
            if ("folder".equals(selected)) directory();
            if ("phoneFeatures".equals(selected)) phoneFeatures();
            if ("between".equals(selected)) betweenStores();
            if ("localPanel".equals(selected)) localPanel();
            result.putString("result", "OK: " + count);
            finish(Activity.RESULT_OK, result);
        } catch (Throwable failure) {
            result.putString("step", stage);
            result.putString("result", failure instanceof AssertionError ? failure.getMessage() : failure.getClass().getName());
            result.putString("at", failure.getStackTrace()[0].toString());
            StringBuilder trace = new StringBuilder();
            for (StackTraceElement line : failure.getStackTrace()) {
                if (trace.length() > 380) break;
                trace.append(line.getMethodName()).append(" ").append(line.getLineNumber()).append(" / ");
            }
            result.putString("methods", trace.toString());
            if (failure.getCause() != null) result.putString("cause", failure.getCause().getClass().getName());
            finish(Activity.RESULT_CANCELED, result);
        }
    }
}
