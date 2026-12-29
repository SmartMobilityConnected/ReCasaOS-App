package local.recasaos.mobile;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

final class NativeUi {
    static final int BACK = Color.rgb(12, 17, 24), SURFACE = Color.rgb(31, 32, 35),
            CARD = Color.rgb(42, 43, 48), TEXT = Color.rgb(240, 241, 245),
            MUTED = Color.rgb(186, 190, 199), BLUE = Color.rgb(30, 114, 245);
    private NativeUi() {}

    static int dp(Context c, int value) { return Math.round(c.getResources().getDisplayMetrics().density * value); }

    static GradientDrawable background(Context c, int color, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(c, radius));
        return shape;
    }

    static TextView label(Context c, String text, int sp, int color, boolean bold) {
        TextView view = new TextView(c);
        view.setText(text);
        view.setTextSize(sp);
        view.setTextColor(color);
        if (bold) view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return view;
    }

    static Button button(Context c, String label, int color, Runnable action) {
        Button button = new Button(c);
        button.setAllCaps(false);
        button.setText(label);
        button.setTextColor(TEXT);
        button.setTextSize(15);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setMinHeight(dp(c, 46));
        button.setMinimumHeight(dp(c, 46));
        button.setPadding(dp(c, 12), dp(c, 6), dp(c, 12), dp(c, 6));
        button.setBackground(background(c, color, 24));
        button.setOnClickListener(v -> action.run());
        button.setGravity(Gravity.CENTER);
        return button;
    }

    static void stack(LinearLayout list, View view, int margin) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(list.getContext(), margin);
        list.addView(view, lp);
    }

    static void systemInsets(Window window, View root) {
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false);
            root.setOnApplyWindowInsetsListener((v, insets) -> {
                android.graphics.Insets edges = insets.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                v.setPadding(edges.left, edges.top, edges.right, edges.bottom);
                return WindowInsets.CONSUMED;
            });
        }
    }
}
