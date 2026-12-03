package ch.plum.mewgenics;

import android.content.ContentResolver;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Import and export Mewgenics PC save files (steamcampaign01.sav .. steamcampaign03.sav).
 *
 * On Windows Steam, saves live in %APPDATA%\Glaiel Games\Mewgenics\<SteamID64>\saves\.
 * This port uses fake SteamID 76561197960265729 (0x0110000100000001). On import, we validate
 * the SQLite3 database, back up any existing save in the target slot, remove stale WAL/SHM
 * sidecars, and align properties.owner_steamid so any Steam account's save loads seamlessly.
 */
final class SaveManager {
    static final String STEAM_ID = "76561197960265729";
    static final String[] SLOT_FILES = {
        "steamcampaign01.sav",
        "steamcampaign02.sav",
        "steamcampaign03.sav"
    };

    static final class Result {
        final boolean ok;
        final String message;
        Result(boolean ok, String message) { this.ok = ok; this.message = message; }
    }

    static File savesDir(File userDir) {
        return new File(userDir, "pref/Glaiel Games/Mewgenics/" + STEAM_ID + "/saves");
    }

    static File slotFile(File userDir, int slotIndex) {
        return new File(savesDir(userDir), SLOT_FILES[slotIndex]);
    }

    static String displayName(ContentResolver cr, Uri uri) {
        try (Cursor c = cr.query(uri, new String[] { OpenableColumns.DISPLAY_NAME }, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                String s = c.getString(0);
                if (s != null && !s.isEmpty()) return s;
            }
        } catch (Exception ignored) {}
        String p = uri.getLastPathSegment();
        return p != null ? p : "save.sav";
    }

    /** Guess target slot (0..2) from filename like steamcampaign02.sav, defaulting to 0. */
    static int guessSlot(String filename) {
        if (filename == null) return 0;
        String l = filename.toLowerCase(Locale.ROOT);
        if (l.contains("03") || l.contains("slot3") || l.endsWith("3.sav")) return 2;
        if (l.contains("02") || l.contains("slot2") || l.endsWith("2.sav")) return 1;
        return 0;
    }

    static String slotSummary(File userDir, int slotIndex) {
        File f = slotFile(userDir, slotIndex);
        if (!f.isFile() || f.length() == 0) return "Slot " + (slotIndex + 1) + ": leer";
        SimpleDateFormat fmt = new SimpleDateFormat("dd.MM. HH:mm", Locale.getDefault());
        return String.format(Locale.ROOT, "Slot %d: %.0f KB (%s)", slotIndex + 1,
                Math.max(1.0, f.length() / 1024.0), fmt.format(new Date(f.lastModified())));
    }

    static String allSlotsSummary(File userDir) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < SLOT_FILES.length; i++) {
            if (i > 0) sb.append("  ·  ");
            sb.append(slotSummary(userDir, i));
        }
        return sb.toString();
    }

    static Result importSave(ContentResolver cr, Uri srcUri, File userDir, int slotIndex) {
        File dir = savesDir(userDir);
        dir.mkdirs();
        File target = slotFile(userDir, slotIndex);
        File tmp = new File(dir, target.getName() + ".import_tmp");
        try {
            try (InputStream in = cr.openInputStream(srcUri)) {
                if (in == null) return new Result(false, "Datei konnte nicht geöffnet werden.");
                byte[] hdr = new byte[16];
                int hread = readFully(in, hdr);
                byte[] magic = "SQLite format 3\0".getBytes(StandardCharsets.US_ASCII);
                if (hread < 16 || !bytesEqual(hdr, magic)) {
                    return new Result(false, "Ungültige Datei: Kein Mewgenics-Spielstand (SQLite-.sav erwartet).");
                }
                try (OutputStream out = new FileOutputStream(tmp)) {
                    out.write(hdr, 0, hread);
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                }
            }

            // Validate Mewgenics tables & align owner_steamid to the port's SteamID
            String alignNote = "";
            try (SQLiteDatabase db = SQLiteDatabase.openDatabase(tmp.getAbsolutePath(), null, SQLiteDatabase.OPEN_READWRITE)) {
                boolean hasProps = tableExists(db, "properties");
                boolean hasCats = tableExists(db, "cats");
                if (!hasProps && !hasCats) {
                    tmp.delete();
                    return new Result(false, "SQLite-Datei enthält keine Mewgenics-Tabellen (properties/cats).");
                }
                if (hasProps) {
                    db.execSQL("INSERT OR REPLACE INTO properties(key, data) VALUES('owner_steamid', ?)", new Object[] { STEAM_ID });
                    alignNote = " (Steam-ID angepasst)";
                }
                // Force DELETE journal mode so no stray -wal/-shm sidecars remain
                try (Cursor c = db.rawQuery("PRAGMA journal_mode=DELETE", null)) { c.moveToFirst(); }
            } catch (Exception e) {
                tmp.delete();
                return new Result(false, "Spielstand-Datenbank ungültig: " + e.getMessage());
            }

            // Back up any existing save in this slot before replacing
            if (target.isFile() && target.length() > 0) {
                File bakDir = new File(dir, "backups");
                bakDir.mkdirs();
                String ts = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(new Date());
                File bak = new File(bakDir, target.getName() + ".pre_import_" + ts + ".sav");
                copyFile(target, bak);
            }

            // Remove stale WAL/SHM/journal sidecars
            new File(target.getPath() + "-wal").delete();
            new File(target.getPath() + "-shm").delete();
            new File(target.getPath() + "-journal").delete();
            new File(tmp.getPath() + "-wal").delete();
            new File(tmp.getPath() + "-shm").delete();
            new File(tmp.getPath() + "-journal").delete();

            if (!tmp.renameTo(target)) {
                target.delete();
                if (!tmp.renameTo(target)) {
                    tmp.delete();
                    return new Result(false, "Konnte Ziel-Slot nicht überschreiben.");
                }
            }
            return new Result(true, String.format(Locale.ROOT, "PC-Spielstand in Slot %d (%s) importiert%s!",
                    slotIndex + 1, target.getName(), alignNote));
        } catch (Exception e) {
            tmp.delete();
            return new Result(false, "Spielstand-Import fehlgeschlagen: " + e.getMessage());
        }
    }

    static Result exportSave(ContentResolver cr, File userDir, int slotIndex, Uri dstUri) {
        File src = slotFile(userDir, slotIndex);
        if (!src.isFile() || src.length() == 0) {
            return new Result(false, "Slot " + (slotIndex + 1) + " ist leer.");
        }
        try (InputStream in = new FileInputStream(src); OutputStream out = cr.openOutputStream(dstUri)) {
            if (out == null) return new Result(false, "Zieldatei konnte nicht geschrieben werden.");
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return new Result(true, "Slot " + (slotIndex + 1) + " (" + src.getName() + ") exportiert!");
        } catch (Exception e) {
            return new Result(false, "Export fehlgeschlagen: " + e.getMessage());
        }
    }

    private static boolean tableExists(SQLiteDatabase db, String name) {
        try (Cursor c = db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?", new String[] { name })) {
            return c.moveToFirst();
        }
    }

    private static int readFully(InputStream in, byte[] dst) throws IOException {
        int off = 0;
        while (off < dst.length) {
            int n = in.read(dst, off, dst.length - off);
            if (n <= 0) break;
            off += n;
        }
        return off;
    }

    private static boolean bytesEqual(byte[] a, byte[] b) {
        if (a.length != b.length) return false;
        for (int i = 0; i < a.length; i++) if (a[i] != b[i]) return false;
        return true;
    }

    private static void copyFile(File src, File dst) throws IOException {
        try (InputStream in = new FileInputStream(src); OutputStream out = new FileOutputStream(dst)) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
    }
}
