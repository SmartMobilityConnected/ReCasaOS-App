package local.recasaos.mobile;

import static local.recasaos.mobile.NativeUi.*;

import android.app.Activity;
import android.graphics.Color;
import android.os.Build;
import android.text.TextUtils;
import android.text.format.Formatter;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Native storage browser above the Files panel. The remote site never
 * receives the names or contents of other documents in the phone. */
@android.annotation.SuppressLint("ViewConstructor") // Built in Java with its activity and navigation callbacks only.
final class StorageView extends LinearLayout {
    interface Commands {
        void back();
        void nas();
        void disk(String id);
        void choose(boolean full);
        void access();
        void folder();
        void open(String path);
        void copy(List<String> selection, boolean move);
        void paste();
        void clear();
        void reload();
    }
    private final Activity host;
    private final Commands actions;
    private final int ink, muted, card, surface, accent;
    private final FrameLayout body;
    private final LinearLayout bar, bottom, tabs;
    private final TextView path, summary;
    private final ImageButton add;
    private final ListView list;
    private final Button all;
    private final Set<String> selected = new LinkedHashSet<>();
    private final List<Transfer.Item> content = new ArrayList<>();
    private final Files adapter = new Files();
    private int waiting;
    private boolean moving, listing;

    StorageView(Activity host, Commands commands, boolean light) {
        super(host);
        this.host = host;
        actions = commands;
        ink = light ? Color.rgb(32,34,41) : TEXT;
        muted = light ? Color.rgb(92,101,121) : MUTED;
        card = light ? Color.rgb(239,241,245) : CARD;
        surface = light ? Color.WHITE : SURFACE;
        accent = light ? Color.rgb(16,91,209) : Color.rgb(98,163,255);
        setBackgroundColor(surface);
        setOrientation(VERTICAL);
        setClickable(true);
        bar = line();
        pad(bar,5,3);
        bar.addView(icon(R.drawable.nav_back,"Zurück",actions::back));
        bar.addView(label(host,"Dateien",19,ink,true),new LayoutParams(0,-2,1));
        add = icon(R.drawable.phone_new_folder,"Neuer Ordner",actions::folder);
        bar.addView(add);
        bar.addView(icon(R.drawable.nav_reload,"Aktualisieren",actions::reload));
        bar.addView(icon(R.drawable.nav_close,"Zurück zum NAS",actions::nas));
        addView(bar,new LayoutParams(-1,-2));

        HorizontalScrollView volumes = new HorizontalScrollView(host);
        volumes.setHorizontalScrollBarEnabled(false);
        volumes.setFillViewport(true);
        pad(volumes,10,3);
        tabs = line();
        tabs.setBackground(background(host,card,15));
        pad(tabs,3,3);
        volumes.addView(tabs,new FrameLayout.LayoutParams(-1,-2));
        addView(volumes,new LayoutParams(-1,-2));

        path = label(host,"",14,muted,false);
        path.setSingleLine(true);
        path.setEllipsize(TextUtils.TruncateAt.START);
        path.setOnClickListener(v -> actions.access());
        pad(path,16,10);
        addView(path,new LayoutParams(-1,-2));

        LinearLayout tools = line();
        pad(tools,14,2);
        summary = label(host,"",13,muted,false);
        tools.addView(summary,new LayoutParams(0,-2,1));
        all = chip("Alle",false,() -> {
            if (selected.size() == content.size()) selected.clear();
            else for (Transfer.Item item : content) selected.add(item.path());
            update();
        });
        tools.addView(all);
        Button access = chip("Zugriff",false,actions::access);
        tools.addView(access);
        addView(tools,new LayoutParams(-1,-2));
        body = new FrameLayout(host);
        addView(body,new LayoutParams(-1,0,1));
        list = new ListView(host);
        list.setDivider(null);
        list.setClipToPadding(false);
        pad(list,8,2);
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent,view,index,id) -> {
            Transfer.Item item = content.get(index);
            if (selected.isEmpty() && item.folder()) actions.open(item.path());
            else toggle(item.path());
        });
        list.setOnItemLongClickListener((parent,view,index,id) -> { toggle(content.get(index).path()); return true; });
        bottom = line();
        bottom.setBackgroundColor(card);
        pad(bottom,10,8);
        addView(bottom,new LayoutParams(-1,-2));
    }

    private LinearLayout line() {
        LinearLayout row = new LinearLayout(host);
        row.setOrientation(HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        return row;
    }

    private void pad(View view, int x, int y) { view.setPadding(dp(host,x),dp(host,y),dp(host,x),dp(host,y)); }

    private ImageButton icon(int drawable, String title, Runnable command) {
        ImageButton button = new ImageButton(host);
        button.setContentDescription(title);
        button.setImageResource(drawable);
        button.setColorFilter(ink);
        button.setScaleType(ImageView.ScaleType.FIT_CENTER);
        button.setBackground(background(host,surface,22));
        pad(button,11,11);
        button.setOnClickListener(v -> command.run());
        button.setLayoutParams(new LayoutParams(dp(host,46),dp(host,46)));
        return button;
    }

    private Button chip(String text, boolean current, Runnable action) {
        Button b = button(host,text,current ? BLUE : Color.TRANSPARENT,action);
        b.setBackground(background(host,current ? BLUE : Color.TRANSPARENT,12));
        b.setTextColor(current ? Color.WHITE : ink);
        b.setTextSize(13);
        b.setMinimumHeight(dp(host,40));
        b.setMinHeight(dp(host,40));
        pad(b,8,4);
        return b;
    }

    void location(List<Devices.Drive> drives, String active, String folder) {
        path.setText(folder);
        tabs.removeAllViews();
        tabs.addView(chip("NAS",false,actions::nas),new LayoutParams(-2,-2,1));
        for (Devices.Drive drive : drives) {
            boolean current = drive.id().equals(active);
            Button button = chip(drive.label(), current, () -> actions.disk(drive.id()));
            button.setSelected(current);
            button.setSingleLine(true);
            tabs.addView(button,new LayoutParams(-2,-2,1));
        }
    }

    void accessPrompt() {
        screen(false);
        ScrollView scroll = new ScrollView(host);
        LinearLayout panel = new LinearLayout(host);
        panel.setOrientation(VERTICAL);
        pad(panel,22,18);
        scroll.addView(panel);
        stack(panel,label(host,"Speicher freigeben",20,ink,true),0);
        stack(panel,label(host,"Wähle einen Ordner zum Kopieren und Verschieben. Die App zeigt nur freigegebene Inhalte an.",15,muted,false),10);
        stack(panel,button(host,"Ordner auswählen",BLUE,() -> actions.choose(false)),20);
        if (Build.VERSION.SDK_INT >= 30) {
            stack(panel,label(host,"Du kannst der App in Android auch Zugriff auf alle gemeinsamen Dateien von Handyspeicher und SD-Karte gewähren.",14,muted,false),20);
            Button settings = button(host,"Gesamten Speicher freigeben",card,() -> actions.choose(true));
            settings.setTextColor(ink);
            stack(panel,settings,12);
        }
        body.addView(scroll);
    }

    private void screen(boolean active) {
        listing = active;
        selected.clear();
        content.clear();
        body.removeAllViews();
        add.setVisibility(active ? VISIBLE : INVISIBLE);
        update();
    }

    void status(String text) {
        screen(false);
        note(text);
    }

    private void note(String text) {
        TextView note = label(host,text,15,muted,false);
        pad(note,20,16);
        note.setGravity(Gravity.CENTER);
        body.addView(note,new FrameLayout.LayoutParams(-1,-1));
    }

    void render(List<Transfer.Item> files, int count, boolean move) {
        screen(true);
        waiting = count;
        moving = move;
        content.addAll(files);
        if (files.isEmpty()) note("Dieser Ordner ist leer.");
        else {
            body.addView(list,new FrameLayout.LayoutParams(-1,-1));
            list.setSelection(0);
        }
        update();
    }

    boolean clearSelection() {
        if (selected.isEmpty()) return false;
        selected.clear();
        update();
        return true;
    }

    private void toggle(String name) {
        if (!selected.add(name)) selected.remove(name);
        update();
    }

    private void update() {
        int count = selected.size();
        String text = !listing ? "" : count > 0 ? count + " ausgewählt" :
                content.size() + (content.size()==1 ? " Element" : " Elemente");
        summary.setText(text);
        all.setVisibility(!listing || content.isEmpty() ? GONE : VISIBLE);
        all.setText(count == content.size() ? "Keine" : "Alle");
        bottom.removeAllViews();
        bottom.setVisibility(listing && (count>0 || waiting>0) ? VISIBLE : GONE);
        if (count > 0) {
            bottom.addView(icon(R.drawable.nav_close,"Auswahl aufheben",this::clearSelection));
            bottom.addView(chip("Kopieren",true,() -> actions.copy(new ArrayList<>(selected),false)),new LayoutParams(0,-2,1));
            bottom.addView(chip("Verschieben",false,() -> actions.copy(new ArrayList<>(selected),true)),new LayoutParams(0,-2,1));
        } else if (waiting>0) {
            String what = waiting + (waiting == 1 ? " Element" : " Elemente") + (moving ? " verschieben" : " kopieren");
            bottom.addView(label(host,what,14,ink,false),new LayoutParams(0,-2,1));
            bottom.addView(chip("Einfügen",true,actions::paste));
            bottom.addView(icon(R.drawable.nav_close,"Auftrag aufheben",actions::clear));
        }
        adapter.notifyDataSetChanged();
    }

    private final class Files extends BaseAdapter {
        @Override public int getCount() { return content.size(); }
        @Override public Transfer.Item getItem(int position) { return content.get(position); }
        @Override public long getItemId(int position) { return position; }
        @Override public View getView(int position, View recycled, ViewGroup parent) {
            Row row = recycled == null ? new Row() : (Row) recycled.getTag();
            Transfer.Item item = getItem(position);
            row.check.setChecked(selected.contains(item.path()));
            row.check.setOnClickListener(v -> toggle(item.path()));
            row.check.setContentDescription(item.name() + " auswählen");
            row.name.setText(item.name());
            row.meta.setText(item.folder() ? "Ordner" : item.bytes() < 0 ? "Datei" :
                    Formatter.formatShortFileSize(host,item.bytes()));
            row.image.setImageResource(item.folder() ? R.drawable.phone_folder : R.drawable.phone_file);
            row.view.setBackground(background(host, row.check.isChecked() ? card : Color.TRANSPARENT,13));
            return row.view;
        }
    }

    private final class Row {
        final LinearLayout view = line();
        final ImageView image = new ImageView(host);
        final CheckBox check = new CheckBox(host);
        final TextView name = label(host,"",15,ink,true);
        final TextView meta = label(host,"",13,muted,false);
        Row() {
            view.setTag(this);
            pad(view,8,7);
            view.setMinimumHeight(dp(host,68));
            view.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
            view.addView(image,new LayoutParams(dp(host,40),dp(host,40)));
            LinearLayout col = new LinearLayout(host);
            col.setOrientation(VERTICAL);
            pad(col,12,0);
            name.setMaxLines(2);
            name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            stack(col,name,0);
            stack(col,meta,3);
            view.addView(col,new LayoutParams(0,-2,1));
            check.setButtonTintList(android.content.res.ColorStateList.valueOf(accent));
            view.addView(check,new LayoutParams(dp(host,46),dp(host,46)));
        }
    }
}
