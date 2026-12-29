package local.recasaos.mobile;

import static local.recasaos.mobile.NativeUi.*;

import android.app.Activity;
import android.content.Context;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.function.BiConsumer;

/** No WebView navigation or connectivity probes until the user chooses a server. */
final class ServerSetup extends ScrollView {
    private final EditText wifi, mobile;
    private final TextView error;
    private final BiConsumer<String, String> submit;

    ServerSetup(Activity host, BiConsumer<String, String> submit) {
        super(host);
        this.submit = submit;
        setFillViewport(true);
        setBackgroundColor(BACK);
        LinearLayout wrap = new LinearLayout(host);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setGravity(Gravity.CENTER);
        addView(wrap, new FrameLayout.LayoutParams(-1, -2));
        LinearLayout form = new LinearLayout(host) {
            @Override protected void onMeasure(int width, int height) {
                int limit = Math.min(MeasureSpec.getSize(width), dp(getContext(), 504));
                super.onMeasure(MeasureSpec.makeMeasureSpec(limit, MeasureSpec.EXACTLY), height);
            }
        };
        form.setOrientation(LinearLayout.VERTICAL);
        int edge = dp(host, 24);
        form.setPadding(edge, edge, edge, edge);
        wrap.addView(form, new LinearLayout.LayoutParams(-1, -2));
        ImageView mark = new ImageView(host);
        mark.setImageResource(R.drawable.recasa);
        mark.setBackground(background(host, SURFACE, 18));
        form.addView(mark, dp(host, 64), dp(host, 64));
        stack(form, label(host, "ReCasaOS", 29, TEXT, true), 18);
        stack(form, label(host, "Verbinde dein NAS. Die Adressen kannst du später unter Einstellungen › Verbindung ändern.", 16, MUTED, false), 8);
        wifi = field(form, "NAS-Adresse im WLAN", "https://…", EditorInfo.IME_ACTION_NEXT);
        mobile = field(form, "Mobile Daten · optional", "Wie im WLAN", EditorInfo.IME_ACTION_DONE);
        stack(form, label(host, "Für unterwegs kannst du eine Tailscale-Adresse angeben. Ohne Protokoll verwenden wir HTTPS. HTTP ist unverschlüsselt.", 14, MUTED, false), 12);
        error = label(host, "", 14, 0xffffa69e, false);
        error.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        error.setVisibility(GONE);
        stack(form, error, 12);
        stack(form, button(host, "Verbinden", BLUE, this::connect), 22);
        mobile.setOnEditorActionListener((view, action, event) -> {
            if (action != EditorInfo.IME_ACTION_DONE) return false;
            connect();
            return true;
        });
    }

    private EditText field(LinearLayout form, String title, String hint, int action) {
        Context c = getContext();
        TextView label = label(c, title, 15, TEXT, true);
        stack(form, label, 22);
        EditText input = new EditText(c);
        input.setId(View.generateViewId());
        label.setLabelFor(input.getId());
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setImeOptions(action | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        input.setImportantForAutofill(IMPORTANT_FOR_AUTOFILL_NO);
        input.setTextColor(TEXT);
        input.setTextSize(16);
        input.setHint(hint);
        input.setHintTextColor(MUTED);
        input.setBackground(background(c, CARD, 14));
        input.setPadding(dp(c, 16), dp(c, 14), dp(c, 16), dp(c, 14));
        stack(form, input, 8);
        return input;
    }

    private String address(EditText field) {
        try {
            return Endpoint.normalize(field.getText().toString());
        } catch (IllegalArgumentException ex) {
            field.requestFocus();
            error.setText(field == wifi ? "Prüfe die WLAN-Adresse. Gib nur den Host und bei Bedarf den Port ein."
                    : "Prüfe die mobile Adresse oder lass das Feld leer.");
            error.setVisibility(VISIBLE);
            error.post(() -> smoothScrollTo(0, getChildAt(0).getHeight()));
            return null;
        }
    }

    private void connect() {
        String local = address(wifi);
        if (local == null) return;
        String remote = mobile.getText().toString().trim().isEmpty() ? local : address(mobile);
        if (remote == null) return;
        getContext().getSystemService(InputMethodManager.class).hideSoftInputFromWindow(getWindowToken(), 0);
        submit.accept(local, remote);
    }
}
