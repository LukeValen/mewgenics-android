package ch.plum.mewgenics;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.util.Locale;

/** Start screen: game data import, PC save import/export, display & touch options, and launch. */
public class Launcher extends Activity {
    private static final int PICK_FOLDER = 1;
    private static final int PICK_SAVE_IMPORT = 2;
    private static final int PICK_SAVE_EXPORT = 3;

    static final String PREFS = "mewgenics";
    static final String PREF_FULL_RES = "full_res";          // legacy boolean
    static final String PREF_RENDER_MODE = "render_mode";    // 0 = 1280p Perf, 1 = 1920p Std, 2 = Native
    static final String PREF_TOUCH_PILL = "touch_pill";      // floating R / M helper pill
    static final String PREF_PILL_X = "pill_x";
    static final String PREF_PILL_Y = "pill_y";

    private TextView status, saveStatus;
    private ProgressBar bar;
    private Button play, importBtn, importSaveBtn, exportSaveBtn;
    private GameImporter importer;
    private int pendingExportSlot = 0;
    private final Handler ui = new Handler(Looper.getMainLooper());

    /** Where the game data is imported to (Launcher import, USB copy). */
    static File importDir(Activity a) { return new File(a.getExternalFilesDir(null), "game"); }
    /** Where Plum Hub's store puts the app's companion files (its OBB folder). */
    static File obbDir(Activity a) { return a.getObbDir(); }
    /** The game data the game runs from: the imported copy, else the Plum Hub download. */
    static File gameDir(Activity a) {
        File imp = importDir(a);
        if (GameImporter.installed(imp)) return imp;
        File obb = obbDir(a);
        if (obb != null && GameImporter.installed(obb)) return obb;
        return imp;
    }
    static File userDir(Activity a) { return new File(a.getExternalFilesDir(null), "user"); }

    static int getRenderMode(SharedPreferences prefs) {
        if (prefs.contains(PREF_RENDER_MODE)) return prefs.getInt(PREF_RENDER_MODE, 1);
        return prefs.getBoolean(PREF_FULL_RES, false) ? 2 : 1;
    }

    private int dp(int v) { return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()); }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        // Relaunched from the home screen while the game runs further up the same task: show the game.
        if (!isTaskRoot() && Intent.ACTION_MAIN.equals(getIntent().getAction())
                && getIntent().hasCategory(Intent.CATEGORY_LAUNCHER)) {
            finish();
            return;
        }
        importDir(this).mkdirs();
        userDir(this).mkdirs();

        SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(28), dp(24), dp(28), dp(28));
        col.setBackgroundColor(Color.rgb(24, 18, 30));

        TextView title = new TextView(this);
        title.setText("MEWGENICS");
        title.setTextColor(Color.rgb(255, 214, 120));
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 32);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        col.addView(title);

        TextView sub = new TextView(this);
        sub.setText("Statische Rekompilierung für Android (v0.2.3)");
        sub.setTextColor(Color.rgb(190, 180, 200));
        sub.setPadding(0, 0, 0, dp(16));
        col.addView(sub);

        status = new TextView(this);
        status.setTextColor(Color.rgb(230, 230, 235));
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        status.setPadding(0, 0, 0, dp(8));
        col.addView(status);

        bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(1000);
        bar.setVisibility(View.GONE);
        col.addView(bar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(14)));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(10), 0, 0);
        play = new Button(this);
        play.setText("Spielen");
        play.setOnClickListener(v -> startGame());
        importBtn = new Button(this);
        importBtn.setText("Spieldaten importieren");
        importBtn.setOnClickListener(v -> pickFolder());
        row.addView(play);
        row.addView(importBtn);
        col.addView(row);

        // --- PC Save Import / Export ---
        TextView saveHdr = sectionHeader("Spielstände (PC ↔ Android)");
        col.addView(saveHdr);

        saveStatus = new TextView(this);
        saveStatus.setTextColor(Color.rgb(205, 200, 215));
        saveStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        saveStatus.setPadding(0, dp(2), 0, dp(8));
        col.addView(saveStatus);

        LinearLayout saveRow = new LinearLayout(this);
        saveRow.setOrientation(LinearLayout.HORIZONTAL);
        importSaveBtn = new Button(this);
        importSaveBtn.setText("PC-Save importieren (.sav)");
        importSaveBtn.setOnClickListener(v -> pickSaveImport());
        exportSaveBtn = new Button(this);
        exportSaveBtn.setText("Save exportieren");
        exportSaveBtn.setOnClickListener(v -> pickSaveExportSlot());
        saveRow.addView(importSaveBtn);
        saveRow.addView(exportSaveBtn);
        col.addView(saveRow);

        // --- Render Resolution (3-tier for Mali / mid-range smooth rain & battles) ---
        TextView gfxHdr = sectionHeader("Render-Auflösung");
        col.addView(gfxHdr);

        RadioGroup resGroup = new RadioGroup(this);
        resGroup.setOrientation(LinearLayout.VERTICAL);
        String[] resLabels = {
            "Leistung (max. 1280 px Breite – flüssiger bei Regen & großen Kämpfen)",
            "Standard (max. 1920 px Breite – guter Mix aus Schärfe & Tempo)",
            "Volle Bildschirmauflösung (am schärfsten, braucht mehr GPU-Leistung)"
        };
        int curMode = getRenderMode(prefs);
        for (int i = 0; i < resLabels.length; i++) {
            RadioButton rb = new RadioButton(this);
            rb.setId(1000 + i);
            rb.setText(resLabels[i]);
            rb.setTextColor(Color.rgb(230, 230, 235));
            rb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            resGroup.addView(rb);
        }
        resGroup.check(1000 + curMode);
        resGroup.setOnCheckedChangeListener((g, id) -> {
            int mode = Math.max(0, Math.min(2, id - 1000));
            prefs.edit().putInt(PREF_RENDER_MODE, mode).putBoolean(PREF_FULL_RES, mode == 2).apply();
        });
        col.addView(resGroup);

        // --- Touch Mouse Helper Pill ---
        TextView touchHdr = sectionHeader("Touch-Steuerung");
        col.addView(touchHdr);

        CheckBox touchPill = new CheckBox(this);
        touchPill.setText("Schwebende Maus-Buttons (R = Rechtsklick, M = Mittelklick / Taktikansicht)");
        touchPill.setTextColor(Color.rgb(230, 230, 235));
        touchPill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        touchPill.setChecked(prefs.getBoolean(PREF_TOUCH_PILL, true));
        touchPill.setOnCheckedChangeListener((v, on) ->
                prefs.edit().putBoolean(PREF_TOUCH_PILL, on).apply());
        col.addView(touchPill);

        TextView touchHelp = new TextView(this);
        touchHelp.setTextColor(Color.rgb(175, 168, 190));
        touchHelp.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        touchHelp.setPadding(dp(4), dp(4), 0, 0);
        touchHelp.setText("• R tippen → nächster Tipp ist ein Rechtsklick (Untersuchen / Umdrehen). R gedrückt halten → Dauer-Rechtsklick.\n"
                + "• M tippen → Mittelklick (Taktikansicht ein/aus). Auch per 3-Finger-Tipp oder 2-Finger-Tipp (Rechtsklick) nutzbar.\n"
                + "• Die Leiste lässt sich am Griff verschieben oder mit › einklappen.");
        col.addView(touchHelp);

        TextView help = new TextView(this);
        help.setTextColor(Color.rgb(150, 142, 165));
        help.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        help.setPadding(0, dp(16), 0, 0);
        help.setText("Spieldaten: Mewgenics.exe und resources.gpak (~5,1 GB) aus deiner eigenen Steam-Installation "
                + "(Import-Ordner: " + importDir(this).getAbsolutePath() + " oder Plum Hub OBB: "
                + (obbDir(this) != null ? obbDir(this).getAbsolutePath() : "Android/obb/ch.plum.mewgenics")
                + ").\n\nPC-Saves findest du unter %APPDATA%\\Glaiel Games\\Mewgenics\\<SteamID>\\saves\\steamcampaign01.sav.");
        col.addView(help);

        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.setBackgroundColor(Color.rgb(24, 18, 30));
        sv.addView(col);
        setContentView(sv);
        refresh();
    }

    private TextView sectionHeader(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(Color.rgb(255, 214, 120));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(0, dp(16), 0, dp(4));
        return tv;
    }

    @Override protected void onResume() {
        super.onResume();
        if (play != null && importer == null) refresh();
    }

    private void refresh() {
        boolean ok = GameImporter.installed(gameDir(this));
        play.setEnabled(ok);
        if (ok) {
            File g = new File(gameDir(this), "resources.gpak");
            status.setText(String.format(Locale.ROOT, "Spieldaten gefunden (resources.gpak %.2f GB, %s).", g.length() / 1e9,
                    gameDir(this).equals(importDir(this)) ? "importiert" : "von Plum Hub"));
        } else {
            status.setText("Noch keine Spieldaten. Bitte importieren.");
        }
        if (saveStatus != null) saveStatus.setText(SaveManager.allSlotsSummary(userDir(this)));
    }

    private void startGame() {
        startActivity(new Intent(this, MewActivity.class));
    }

    private void pickFolder() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        startActivityForResult(i, PICK_FOLDER);
    }

    private void pickSaveImport() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        startActivityForResult(i, PICK_SAVE_IMPORT);
    }

    private void pickSaveExportSlot() {
        String[] items = new String[SaveManager.SLOT_FILES.length];
        for (int i = 0; i < items.length; i++) items[i] = SaveManager.slotSummary(userDir(this), i);
        new AlertDialog.Builder(this)
                .setTitle("Welchen Spielstand exportieren?")
                .setItems(items, (d, which) -> {
                    File f = SaveManager.slotFile(userDir(this), which);
                    if (!f.isFile() || f.length() == 0) {
                        status.setText("Slot " + (which + 1) + " ist leer.");
                        return;
                    }
                    pendingExportSlot = which;
                    Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                    i.addCategory(Intent.CATEGORY_OPENABLE);
                    i.setType("application/octet-stream");
                    i.putExtra(Intent.EXTRA_TITLE, SaveManager.SLOT_FILES[which]);
                    startActivityForResult(i, PICK_SAVE_EXPORT);
                })
                .setNegativeButton("Abbrechen", null)
                .show();
    }

    private void askImportSlotAndRun(Uri srcUri) {
        String name = SaveManager.displayName(getContentResolver(), srcUri);
        int suggested = SaveManager.guessSlot(name);
        String[] items = new String[SaveManager.SLOT_FILES.length];
        for (int i = 0; i < items.length; i++) {
            items[i] = SaveManager.slotSummary(userDir(this), i) + (i == suggested ? "  ★" : "");
        }
        new AlertDialog.Builder(this)
                .setTitle("„" + name + "“ importieren nach …")
                .setItems(items, (d, which) -> {
                    status.setText("Importiere Spielstand in Slot " + (which + 1) + " …");
                    new Thread(() -> {
                        SaveManager.Result r = SaveManager.importSave(getContentResolver(), srcUri, userDir(this), which);
                        ui.post(() -> {
                            refresh();
                            status.setText(r.message);
                        });
                    }, "save-import").start();
                })
                .setNegativeButton("Abbrechen", null)
                .show();
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        if (req == PICK_SAVE_IMPORT) {
            askImportSlotAndRun(uri);
            return;
        }
        if (req == PICK_SAVE_EXPORT) {
            int slot = pendingExportSlot;
            new Thread(() -> {
                SaveManager.Result r = SaveManager.exportSave(getContentResolver(), userDir(this), slot, uri);
                ui.post(() -> status.setText(r.message));
            }, "save-export").start();
            return;
        }
        if (req != PICK_FOLDER) return;
        play.setEnabled(false);
        importBtn.setEnabled(false);
        bar.setVisibility(View.VISIBLE);
        importer = new GameImporter(getContentResolver(), importDir(this), (file, done, total, bps) -> ui.post(() -> {
            bar.setProgress(total > 0 ? (int) (done * 1000 / total) : 0);
            status.setText(String.format(Locale.ROOT, "Kopiere %s … %.2f / %.2f GB%s", file, done / 1e9, total / 1e9,
                    bps > 0 ? String.format(Locale.ROOT, " (%.0f MB/s)", bps / 1e6) : ""));
        }));
        new Thread(() -> {
            GameImporter.Result r = importer.importTree(uri);
            ui.post(() -> {
                importer = null;
                bar.setVisibility(View.GONE);
                importBtn.setEnabled(true);
                refresh();
                if (!r.ok || !GameImporter.installed(gameDir(this))) status.setText(r.message);
                else status.setText(r.message + " Bereit zum Spielen.");
            });
        }, "import").start();
    }
}
