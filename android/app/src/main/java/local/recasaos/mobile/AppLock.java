package local.recasaos.mobile;

import static local.recasaos.mobile.NativeUi.*;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.ArrayAdapter;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.crypto.Cipher;

/** A native screen is placed above all pages, including popups and file viewers. */
final class AppLock {
    private static final int[] MINUTES = { 0, 1, 5, 15, 30 };
    private final Activity host;
    private final LockStore store;
    private final View pages;
    private final Runnable unlocked, changed;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private Screen screen;
    private CancellationSignal signal;
    private boolean foreground, locked, closed;
    private long backgroundAt;

    AppLock(Activity host, View pages, Runnable unlocked, Runnable changed) {
        this.host = host;
        this.pages = pages;
        this.unlocked = unlocked;
        this.changed = changed;
        store = new LockStore(host);
        locked = store.enabled();
        protect();
    }

    private void protect() {
        if (store.enabled()) host.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        else host.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
    }

    boolean enabled() { return store.enabled(); }
    int minutes() { return store.delay(); }
    boolean biometric() { return store.biometric(); }
    boolean blocked() { return !foreground || locked || screen != null; }

    void start() {
        foreground = true;
        if (enabled() && backgroundAt > 0 && SystemClock.elapsedRealtime() - backgroundAt >= store.delay() * 60000L)
            locked = true;
        backgroundAt = 0;
        if (locked && enabled()) lock();
        else reveal();
    }

    void stop() {
        foreground = false;
        backgroundAt = SystemClock.elapsedRealtime();
        if (enabled() || screen != null) {
            pages.setVisibility(View.INVISIBLE);
            dismiss();
        }
    }

    void lock() {
        if (!enabled() || !foreground) return;
        locked = true;
        pages.setVisibility(View.INVISIBLE);
        dismiss();
        screen = new Screen(true);
        screen.show();
    }

    void settings() {
        if (blocked()) return;
        screen = new Screen(false);
        screen.show();
    }

    private void reveal() {
        if (closed || !foreground) return;
        dismiss();
        locked = false;
        pages.setVisibility(View.VISIBLE);
        unlocked.run();
    }

    private void cancelBio() {
        CancellationSignal old = signal;
        signal = null;
        if (old != null) old.cancel();
    }

    private void dismiss() {
        cancelBio();
        Screen old = screen;
        screen = null;
        if (old != null) {
            old.wipe();
            old.dialog.dismiss();
        }
    }

    void close() {
        closed = true;
        dismiss();
        worker.shutdownNow();
        ui.removeCallbacksAndMessages(null);
    }

    private final class Screen {
        final boolean gate, existing;
        final Dialog dialog;
        final TextView message;
        final LinearLayout list;
        EditText current, password, repeat;
        CheckBox biometric;
        Spinner delay;
        boolean busy;

        Screen(boolean gate) {
            this.gate = gate;
            existing = enabled();
            dialog = new Dialog(host, android.R.style.Theme_Material_NoActionBar);
            Window window = dialog.getWindow();
            window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE);
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            dialog.setCanceledOnTouchOutside(false);
            dialog.setOnCancelListener(d -> {
                if (gate) host.moveTaskToBack(true);
                dismiss();
            });
            FrameLayout frame = new FrameLayout(host);
            frame.setBackgroundColor(SURFACE);
            systemInsets(window, frame);
            ScrollView scroll = new ScrollView(host);
            scroll.setFillViewport(true);
            frame.addView(scroll, new FrameLayout.LayoutParams(-1, -1));
            LinearLayout container = new LinearLayout(host);
            container.setOrientation(LinearLayout.VERTICAL);
            container.setGravity(Gravity.CENTER);
            scroll.addView(container);
            list = new LinearLayout(host);
            list.setOrientation(LinearLayout.VERTICAL);
            int pad = dp(host, 24);
            list.setPadding(pad, pad, pad, pad);
            container.addView(list, new LinearLayout.LayoutParams(-1, -2));
            container.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
                int inset = Math.max(0, (r - l - dp(host, 490)) / 2);
                if (v.getPaddingLeft() != inset) v.setPadding(inset, 0, inset, 0);
            });
            if (gate) {
                ImageView icon = new ImageView(host);
                icon.setImageResource(R.mipmap.ic_launcher);
                list.addView(icon, new LinearLayout.LayoutParams(dp(host, 64), dp(host, 64)));
            }
            stack(list, label(host, gate ? "ReCasaOS" : "Kennwortsperre", 25, TEXT, true), gate ? 20 : 0);
            stack(list, label(host, gate ? "Gib dein App-Kennwort ein, um fortzufahren." :
                    existing ? "Bestätige Änderungen mit dem aktuellen App-Kennwort. Lass die neuen Kennwortfelder leer, um dein Kennwort zu behalten." :
                    "Wähle ein eigenes Kennwort für dieses Gerät. Dein NAS-Kennwort bleibt unverändert.", 15, MUTED, false), 10);

            if (existing) current = input(gate ? "App-Kennwort" : "Aktuelles Kennwort", gate);
            if (!gate) {
                password = input(existing ? "Neues Kennwort" : "App-Kennwort", false);
                repeat = input("Kennwort wiederholen", true);
                biometric = new CheckBox(dialog.getContext());
                boolean possible = Biometrics.available(host);
                biometric.setChecked(store.biometric() && possible);
                biometric.setEnabled(possible);
                biometric.setText(R.string.biometric_unlock);
                biometric.setTextSize(16);
                biometric.setTextColor(possible ? TEXT : MUTED);
                biometric.setMinHeight(dp(host, 48));
                stack(list, biometric, 12);
                if (!possible) stack(list, label(host, "Auf diesem Gerät ist derzeit keine geeignete Biometrie eingerichtet.", 14, MUTED, false), 2);
                stack(list, label(host, "Nach Verlassen der App sperren", 15, TEXT, true), 18);
                delay = new Spinner(dialog.getContext());
                String[] choices = { "Sofort", "Nach 1 Minute", "Nach 5 Minuten", "Nach 15 Minuten", "Nach 30 Minuten" };
                ArrayAdapter<String> adapter = new ArrayAdapter<>(dialog.getContext(), android.R.layout.simple_spinner_item, choices);
                adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
                delay.setAdapter(adapter);
                for (int i = 0; i < MINUTES.length; i++) if (MINUTES[i] == store.delay()) delay.setSelection(i);
                delay.setMinimumHeight(dp(host, 48));
                stack(list, delay, 4);
                stack(list, label(host, "Bei jedem Neustart der App musst du sie entsperren. Bewahre dein Kennwort sicher auf.", 14, MUTED, false), 8);
            }
            message = label(host, "", 14, Color.rgb(255, 142, 128), false);
            message.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            stack(list, message, 12);
            stack(list, button(host, gate ? "Entsperren" : existing ? "Änderungen speichern" : "Sperre aktivieren", BLUE, () -> submit(false)), 10);
            if (gate && store.biometric() && Biometrics.available(host))
                stack(list, button(host, "Biometrisch entsperren", CARD, this::authenticate), 12);
            if (!gate) {
                if (existing) {
                    android.widget.Button remove = button(host, "Sperre ausschalten", CARD, () -> submit(true));
                    remove.setTextColor(Color.rgb(255, 142, 128));
                    stack(list, remove, 12);
                }
                stack(list, button(host, "Abbrechen", CARD, () -> {
                    if (!busy) dismiss();
                }), 12);
            }
            dialog.setContentView(frame);
        }

        EditText input(String hint, boolean last) {
            EditText field = new EditText(dialog.getContext());
            field.setSingleLine(true);
            field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
            field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
            field.setSaveEnabled(false);
            field.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING |
                    (last ? EditorInfo.IME_ACTION_DONE : EditorInfo.IME_ACTION_NEXT));
            field.setTextSize(16);
            field.setHint(hint);
            field.setHintTextColor(MUTED);
            field.setTextColor(TEXT);
            field.setBackground(background(host, CARD, 13));
            int pad = dp(host, 14);
            field.setPadding(pad, pad, pad, pad);
            if (last) field.setOnEditorActionListener((v, action, e) -> {
                if (action != EditorInfo.IME_ACTION_DONE) return false;
                submit(false);
                return true;
            });
            stack(list, field, 14);
            return field;
        }

        void show() {
            dialog.show();
            dialog.getWindow().setLayout(-1, -1);
            if (gate && store.biometric() && Biometrics.available(host))
                ui.postDelayed(this::authenticate, 250);
        }

        void authenticate() {
            if (this != screen || busy || signal != null || !foreground) return;
            final CancellationSignal request = new CancellationSignal();
            signal = request;
            message.setTextColor(MUTED);
            message.setText(R.string.biometric_confirm);
            worker.execute(() -> {
                try {
                    Cipher operation = Biometrics.operation();
                    ui.post(() -> {
                        if (this != screen || signal != request || !foreground || busy) return;
                        try {
                            Biometrics.prompt(host, operation, request, ok -> {
                                if (screen != this || signal != request || !foreground || busy) return;
                                signal = null;
                                if (ok) {
                                    store.clearFailures();
                                    reveal();
                                } else showError("Du kannst dein App-Kennwort verwenden.");
                            });
                        } catch (RuntimeException e) { unavailable(request); }
                    });
                } catch (Exception e) { ui.post(() -> unavailable(request)); }
            });
        }

        void unavailable(CancellationSignal request) {
            if (this != screen || signal != request) return;
            cancelBio();
            showError("Biometrie ist nicht verfügbar. Verwende dein App-Kennwort.");
        }

        char[] chars(EditText field) {
            if (field == null) return new char[0];
            char[] result = new char[field.length()];
            field.getText().getChars(0, result.length, result, 0);
            return result;
        }

        void wipe() {
            for (EditText e : new EditText[]{current, password, repeat}) if (e != null) e.getText().clear();
        }

        void showError(String text) {
            message.setTextColor(Color.rgb(255, 142, 128));
            message.setText(text);
        }

        void submit(boolean disable) {
            if (busy || this != screen || !foreground) return;
            if (existing && current.length() == 0) {
                showError("Gib dein bisheriges App-Kennwort ein.");
                current.requestFocus();
                return;
            }
            if (existing && store.remaining() > 0) {
                showError("Bitte warte noch " + Math.max(1, (store.remaining() + 999) / 1000) + " Sekunden.");
                return;
            }
            if (!existing && password.length() == 0) {
                showError("Gib ein App-Kennwort ein.");
                password.requestFocus();
                return;
            }
            final char[] next = chars(disable ? null : password);
            final char[] check = chars(disable ? null : repeat);
            boolean matching = Arrays.equals(next, check);
            Arrays.fill(check, '\0');
            if (!matching) {
                Arrays.fill(next, '\0');
                showError("Die Kennwörter stimmen nicht überein.");
                repeat.requestFocus();
                return;
            }
            final char[] old = chars(current);
            final int minutes = gate ? 0 : MINUTES[delay.getSelectedItemPosition()];
            final boolean useBio = !gate && biometric.isChecked();
            cancelBio();
            busy = true;
            dialog.setCancelable(false);
            message.setTextColor(MUTED);
            message.setText(gate ? "Kennwort wird geprüft …" : "Einstellungen werden gespeichert …");
            host.getSystemService(InputMethodManager.class).hideSoftInputFromWindow(message.getWindowToken(), 0);
            worker.execute(() -> {
                String error = null;
                try {
                    if (existing && !store.check(old)) error = "Das App-Kennwort stimmt nicht.";
                    else if (!gate) {
                        if (disable) store.remove();
                        else store.configure(next, minutes, useBio);
                    }
                } catch (Exception e) {
                    error = gate ? "Kennwort konnte nicht geprüft werden. Versuche es erneut."
                            : useBio ? "Biometrie ist nicht verfügbar. Versuche es ohne Biometrie."
                            : "Sperre konnte nicht geändert werden. Versuche es erneut.";
                } finally {
                    Arrays.fill(old, '\0');
                    Arrays.fill(next, '\0');
                }
                final String result = error;
                ui.post(() -> complete(result));
            });
        }

        void complete(String result) {
            if (closed) return;
            protect();
            if (this != screen || !foreground) {
                if (!gate && result == null) {
                    changed.run();
                    if (enabled()) {
                        locked = true;
                        if (foreground) lock();
                    }
                }
                return;
            }
            dialog.setCancelable(true);
            busy = false;
            if (result != null) {
                if (current != null) {
                    current.getText().clear();
                    current.requestFocus();
                }
                showError(result);
                return;
            }
            if (gate) reveal();
            else {
                dismiss();
                changed.run();
            }
        }
    }
}
