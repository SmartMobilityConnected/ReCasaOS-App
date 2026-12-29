package local.recasaos.mobile;

import static local.recasaos.mobile.NativeUi.*;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.view.WindowManager;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;

/** Native certificate management. Web content cannot provide the peer certificate or approve a pin. */
final class CertificateReview {
    private final Activity host;
    private final Profile profile;
    private final Supplier<String> active;
    private final Runnable refresh;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private AlertDialog dialog;
    private int generation;

    CertificateReview(Activity host, Profile profile, Supplier<String> active, Runnable refresh) {
        this.host = host;
        this.profile = profile;
        this.active = active;
        this.refresh = refresh;
    }

    private void present(AlertDialog next) {
        if (dialog != null) dialog.dismiss();
        dialog = next;
        next.setOnDismissListener(d -> {
            if (dialog == d) { generation++; dialog = null; }
        });
        next.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        next.show();
    }

    void show() {
        String origin = active.get();
        if (dialog != null || !ServerTrust.configurable(origin)) return;
        int ticket = ++generation;
        X509Certificate stored = ServerTrust.stored(origin);
        present(new AlertDialog.Builder(host).setTitle("NAS-Zertifikat")
                .setMessage("Zertifikat wird geprüft …").setNegativeButton("Abbrechen", null).create());
        worker.execute(() -> {
            try {
                X509Certificate cert = stored != null ? stored : ServerTrust.inspect(origin);
                String digest = ServerTrust.fingerprint(cert);
                ui.post(() -> {
                    if (ticket == generation && origin.equals(active.get()) && dialog != null)
                        details(origin, cert, digest, stored != null);
                });
            } catch (IOException | GeneralSecurityException | RuntimeException error) {
                ui.post(() -> {
                    if (ticket == generation && dialog != null)
                        failure("Prüfe die HTTPS-Adresse, die Gültigkeit und den Namen im Zertifikat. Nur ein gültiges, selbst signiertes Serverzertifikat für genau diese Adresse kann gespeichert werden.");
                });
            }
        });
    }

    private void failure(String reason) {
        present(new AlertDialog.Builder(host).setTitle("Zertifikat nicht bestätigt")
                .setMessage(reason).setPositiveButton("Schließen", null).create());
    }

    private void details(String origin, X509Certificate cert, String digest, boolean stored) {
        List<String> origins = new ArrayList<>();
        origins.add(origin);
        String other = profile.address(!origin.equals(profile.address(true)));
        boolean offerOther = !stored && !origin.equals(other) && ServerTrust.configurable(other)
                && ServerTrust.stored(other) == null && ServerTrust.validFor(other, cert);
        ScrollView scroll = new ScrollView(host);
        LinearLayout form = new LinearLayout(host);
        form.setOrientation(LinearLayout.VERTICAL);
        int inset = dp(host, 22);
        form.setPadding(inset, dp(host, 8), inset, dp(host, 8));
        scroll.addView(form);
        stack(form, label(host, origin, 16, TEXT, true), 4);
        stack(form, label(host, stored ? "Auf diesem Gerät gespeichert · SHA-256" : "Fingerabdruck · SHA-256", 14, MUTED, false), 14);
        TextView hash = label(host, digest, 15, TEXT, false);
        hash.setTypeface(Typeface.MONOSPACE);
        hash.setTextIsSelectable(true);
        hash.setBackground(background(host, BACK, 12));
        int pad = dp(host, 12);
        hash.setPadding(pad, pad, pad, pad);
        stack(form, hash, 8);
        String date = android.text.format.DateFormat.getDateFormat(host).format(cert.getNotAfter());
        stack(form, label(host, "Gültig bis " + date, 14, MUTED, false), 8);
        CheckBox verified = new CheckBox(host);
        verified.setTextColor(TEXT);
        verified.setFilterTouchesWhenObscured(true);
        CheckBox additional = new CheckBox(host);
        if (!stored) {
            stack(form, label(host, "Vergleiche alle Zeichen mit dem Fingerabdruck aus einer vertrauenswürdigen Quelle, etwa direkt vom NAS. Bei Abweichungen abbrechen.", 15, TEXT, false), 14);
            if (offerOther) {
                additional.setText(host.getString(R.string.certificate_other, other));
                additional.setTextColor(TEXT);
                additional.setFilterTouchesWhenObscured(true);
                stack(form, additional, 10);
            }
            verified.setText(R.string.certificate_verified);
            stack(form, verified, 10);
        } else {
            stack(form, label(host, "Wenn das Zertifikat deines NAS erneuert wurde, entferne die bisherige Freigabe und prüfe das neue Zertifikat.", 15, TEXT, false), 14);
        }
        AlertDialog confirm = new AlertDialog.Builder(host)
                .setTitle(stored ? "Gespeichertes Zertifikat" : "NAS-Zertifikat prüfen")
                .setView(scroll).setNegativeButton("Abbrechen", null)
                .setPositiveButton(stored ? "Entfernen" : "Speichern", null).create();
        present(confirm);
        android.widget.Button save = confirm.getButton(AlertDialog.BUTTON_POSITIVE);
        save.setFilterTouchesWhenObscured(true);
        save.setEnabled(stored);
        verified.setOnCheckedChangeListener((button, checked) -> save.setEnabled(checked));
        save.setOnClickListener(v -> {
            if (confirm != dialog || !origin.equals(active.get())) return;
            if (stored) {
                ServerTrust.forget(host, origin);
            } else {
                if (!verified.isChecked()) return;
                if (offerOther && additional.isChecked()) origins.add(other);
                try { ServerTrust.approve(host, origins, cert); }
                catch (GeneralSecurityException | IOException | RuntimeException error) {
                    failure("Das Zertifikat konnte nicht gespeichert werden.");
                    return;
                }
            }
            dismiss();
            refresh.run();
        });
    }

    void dismiss() {
        generation++;
        if (dialog != null) dialog.dismiss();
        dialog = null;
    }

    void close() {
        dismiss();
        worker.shutdownNow();
        ui.removeCallbacksAndMessages(null);
    }
}
