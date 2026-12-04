package io.github.kombatant.comfortreloaded;

import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.Calendar;
import java.util.Locale;

/**
 * ccNC design tokens for Comfort's screen, so it sits alongside the ccNC apps for Gen5W
 * (github.com/JacobPantuso/ccnc-gen5w, MIT License, Copyright (c) 2026 Jacob Pantuso). The theme table, the
 * theme-pack reading and the derived colours below follow its dev.ccnc.common.Themes / ThemePacks / Fonts / Palette.
 *
 * When ccNC is installed, Comfort follows what the owner picked in ccNC, through ccNC Home's exported provider
 * content://dev.ccnc.home.theme:
 *   .../theme   columns "theme" (a built-in id, "auto", or "pack.<id>"), "accent" (0 = the theme's own) and,
 *               from ccNC 2.0.7, "font" (a pack id, "~usb" for the owner's own font, or empty for ccNC's);
 *   .../packs   installed theme packs ("id", "json" = the pack's theme.json: colours, light, wallpaper, font);
 *   .../userfont the owner's USB font (same columns; ccNC 2.0.7+);
 *   .../file/<id>/<path>  a pack's (or "~usb"'s) files, read-only: wallpaper, font files.
 * ccNC's own wallpapers and Hyundai/Kia fonts are borrowed from ccNC's APK assets at run time: nothing of Kia's or
 * Hyundai's is shipped in Comfort. Without ccNC: the ccNC Nebula colours over a plain gradient, in the system's
 * sans-serif. Older ccNC Homes (no "font" column, no .../userfont) simply give ccNC's own font.
 */
final class CcncLook {
    private CcncLook() {}

    // ---- current palette (dark Nebula by default) ----
    static String themeId = "";
    static boolean LIGHT = false;
    static int[] BG = { 0xFF05070A, 0xFF0B1118, 0xFF101922, 0xFF06090C };
    static int GLOW1 = 0, GLOW2 = 0, SHADE = 0x99000000;
    static int CARD = 0x5C2A343D;
    static int BORDER = 0x24FFFFFF, PRESS = 0x26FFFFFF, DIVIDER = 0x1FFFFFFF;
    static int TEXT = 0xFFFFFFFF, SUBTEXT = 0xFFB4BEC6, HINT = 0xFF6E7B87;
    static int ACCENT = 0xFF4FB3E8, ACCENT_DIM = 0x664FB3E8;
    /** a ccNC wallpaper name (APK assets ccnc/wallpaper/<name>.jpg), a pack file "pack:<id>/<path>", or null */
    static String WALLPAPER = "nebula";

    /** ccNC's seat-popup colours: heating orange, ventilation blue */
    static final int HEAT = 0xFFF26A2E;
    static final int VENT = 0xFF4F94EA;
    static final int ON = 0xFF2FD06F;
    static final int OFF = 0xFF5B6873;

    private static final String PROVIDER = "content://dev.ccnc.home.theme";
    private static final String PACK = "pack:";
    /** ccNC's id for the owner's own font from a USB stick (ThemePacks.USER_FONT) */
    private static final String USER_FONT = "~usb";

    // id, light, bg x4, glow1, glow2, shade, card, subtext, accent, wallpaper
    private static final Object[][] THEMES = {
        { "nebula", false, new int[] { 0xFF05070A, 0xFF0B1118, 0xFF101922, 0xFF06090C }, 0, 0, 0x99000000, 0x5C2A343D, 0xFFB4BEC6, 0xFF4FB3E8, "nebula" },
        { "starfield", false, new int[] { 0xFF060A14, 0xFF0B1426, 0xFF0E1A30, 0xFF060A14 }, 0, 0, 0x80000000, 0x5C27354A, 0xFFB4C2D2, 0xFF6FA8FF, "starfield" },
        { "hyundai", false, new int[] { 0xFF0A1220, 0xFF0F1D33, 0xFF142846, 0xFF0A1220 }, 0x40285AA0, 0x2018408A, 0x80040A14, 0x6A1C2E4A, 0xFFA8BBD6, 0xFF00AAD2, null },
        { "midnight", false, new int[] { 0xFF0A131A, 0xFF16242F, 0xFF1F3240, 0xFF0E1820 }, 0x553C5E78, 0x302C4A60, 0x80050A0E, 0x6A2E3B45, 0xFFB4BEC6, 0xFFE39A5B, null },
        { "graphite", false, new int[] { 0xFF080808, 0xFF151617, 0xFF1C1D1F, 0xFF0B0B0C }, 0x40505356, 0x20404244, 0x90000000, 0x702A2B2D, 0xFFA9ACB0, 0xFFD9D9D9, null },
        { "ocean", false, new int[] { 0xFF03161C, 0xFF07303A, 0xFF0B4350, 0xFF041D24 }, 0x6036A3B5, 0x40207E8E, 0x80021014, 0x70154550, 0xFFA9D3DA, 0xFF5FE0D0, null },
        { "sunset", false, new int[] { 0xFF1A0E1F, 0xFF34172E, 0xFF4A1F2C, 0xFF1C0D16 }, 0x60D2694A, 0x408E3F7A, 0x800C050A, 0x703C2434, 0xFFD8B9C4, 0xFFFF9C6B, null },
        { "forest", false, new int[] { 0xFF07120C, 0xFF102419, 0xFF183222, 0xFF09150E }, 0x504E8A5E, 0x30305E40, 0x80030805, 0x70263A2E, 0xFFB5C8BB, 0xFFB7D96A, null },
        { "ember", false, new int[] { 0xFF140A08, 0xFF2A130E, 0xFF3A1A12, 0xFF160B08 }, 0x60C8501E, 0x40803214, 0x80080302, 0x703A2018, 0xFFD9B8A8, 0xFFFF6B35, null },
        { "mono", false, new int[] { 0xFF000000, 0xFF0A0A0A, 0xFF121212, 0xFF000000 }, 0, 0, 0x99000000, 0x66222222, 0xFFC8C8C8, 0xFFFFFFFF, null },
        // flat #F0F0F0, the stock Gen5W launcher's day background (ccNC after 2.0.7; before, a pale gradient)
        { "day", true, new int[] { 0xFFF0F0F0, 0xFFF0F0F0, 0xFFF0F0F0, 0xFFF0F0F0 }, 0, 0, 0, 0xD0FFFFFF, 0xFF5B6873, 0xFFE07A3C, null },
    };

    private static Object[] builtIn(String id) {
        for (Object[] row : THEMES) if (row[0].equals(id)) return row;
        return THEMES[0];   // unknown or uninstalled: ccNC Nebula, as ccNC does
    }

    /**
     * Reads the owner's ccNC theme, accent and font (if ccNC is installed) and points the palette at them.
     * Returns true when anything changed, so the screen should be rebuilt.
     */
    static boolean apply(Context c) {
        String id = null, fontId = null;
        int accent = 0;
        Cursor cur = null;
        try {
            cur = c.getContentResolver().query(Uri.parse(PROVIDER + "/theme"), null, null, null, null);
            if (cur != null && cur.moveToFirst()) {
                id = cur.getString(0);
                accent = cur.getInt(1);
                int fc = cur.getColumnIndex("font");   // ccNC 2.0.7+
                fontId = fc >= 0 ? cur.getString(fc) : null;
            }
        } catch (Throwable ignored) {   // ccNC isn't installed: Nebula
        } finally {
            if (cur != null) try { cur.close(); } catch (Throwable ignored) {}
        }
        if (id == null) id = "nebula";
        if ("auto".equals(id)) {   // ccNC's Auto: Day 07:00-19:00, Nebula otherwise
            int h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
            id = h >= 7 && h < 19 ? "day" : "nebula";
        }

        Object[] t = null;
        String packJson = null;
        if (id.startsWith("pack.")) {
            String packId = id.substring(5);
            packJson = packJson(c, "/packs", packId);
            t = packJson == null ? null : packTheme(packId, packJson);
        }
        if (t == null) { t = builtIn(id); packJson = null; }

        // the font: a pack's (or the owner's USB font), when chosen and readable; else ccNC's own
        String[] files = null;
        String fontKey = "";
        if (fontId != null && fontId.length() > 0) {
            String json = USER_FONT.equals(fontId) ? packJson(c, "/userfont", USER_FONT) : packJson(c, "/packs", fontId);
            files = json == null ? null : packFont(fontId, json);
            if (files != null) fontKey = fontId + "@" + json.hashCode();
        }

        String key = t[0] + "/" + Integer.toHexString(accent) + "/" + (packJson == null ? 0 : packJson.hashCode()) + "/" + fontKey;
        if (key.equals(themeId)) return false;
        themeId = key;
        LIGHT = (Boolean) t[1];
        BG = (int[]) t[2];
        GLOW1 = (Integer) t[3];
        GLOW2 = (Integer) t[4];
        SHADE = (Integer) t[5];
        CARD = (Integer) t[6];
        SUBTEXT = (Integer) t[7];
        ACCENT = accent != 0 ? accent : (Integer) t[8];
        ACCENT_DIM = (ACCENT & 0x00FFFFFF) | 0x66000000;
        WALLPAPER = (String) t[9];
        BORDER = LIGHT ? 0x26203040 : 0x24FFFFFF;
        PRESS = LIGHT ? 0x1A203040 : 0x26FFFFFF;
        DIVIDER = LIGHT ? 0x20203040 : 0x1FFFFFFF;
        TEXT = LIGHT ? 0xFF16212A : 0xFFFFFFFF;
        HINT = LIGHT ? 0xFF7A8691 : 0xFF6E7B87;
        synchronized (CcncLook.class) {
            wallpaperBitmap = null;
            wallpaperTried = false;
            if (!fontKey.equals(loadedFontKey)) {
                loadedFontKey = fontKey;
                packFontFiles = files;
                for (int i = 0; i < faces.length; i++) faces[i] = null;
            }
        }
        return true;
    }

    static int alpha(int color, int a) {
        return (a << 24) | (color & 0x00FFFFFF);
    }

    /** an inactive level bar / control track */
    static int idle() {
        return LIGHT ? 0x33203040 : 0x40FFFFFF;
    }

    // ---- theme packs (ccNC's ThemePacks) ----

    /**
     * The theme.json of pack {@code id} from {@code .../packs} (or the USB font's from {@code .../userfont}), or null.
     * An older ccNC Home answers unknown paths with the theme row, so the columns are checked.
     */
    private static String packJson(Context c, String path, String id) {
        Cursor cur = null;
        try {
            cur = c.getContentResolver().query(Uri.parse(PROVIDER + path), null, null, null, null);
            if (cur == null || cur.getColumnIndex("id") != 0 || cur.getColumnIndex("json") != 1) return null;
            while (cur.moveToNext()) {
                if (id.equals(cur.getString(0))) return cur.getString(1);
            }
        } catch (Throwable ignored) {
        } finally {
            if (cur != null) try { cur.close(); } catch (Throwable ignored) {}
        }
        return null;
    }

    /** A pack's theme row (same layout as THEMES); missing colours come from Day (light) or Nebula. Null if unreadable. */
    static Object[] packTheme(String packId, String json) {
        try {
            JSONObject o = new JSONObject(json);
            JSONObject k = o.optJSONObject("colors");
            if (k == null) k = new JSONObject();
            boolean light = o.optBoolean("light", false);
            Object[] base = builtIn(light ? "day" : "nebula");
            int[] bg = ((int[]) base[2]).clone();
            JSONArray a = k.optJSONArray("background");
            if (a != null) for (int i = 0; i < 4 && i < a.length(); i++) bg[i] = color(a.optString(i), bg[i]);
            String wall = o.optString("wallpaper", "");
            return new Object[] { "pack." + packId, light, bg,
                    color(k.optString("glow1"), (Integer) base[3]), color(k.optString("glow2"), (Integer) base[4]),
                    color(k.optString("shade"), (Integer) base[5]), color(k.optString("card"), (Integer) base[6]),
                    color(k.optString("subtext"), (Integer) base[7]), color(k.optString("accent"), (Integer) base[8]),
                    wall.length() == 0 || "null".equals(wall) ? null : PACK + packId + "/" + wall };
        } catch (Throwable e) {
            return null;
        }
    }

    /**
     * A pack's font files by REGULAR, SEMIBOLD, BOLD, NUMERIC as "pack:<id>/fonts/...", with ccNC's fallbacks
     * (semibold to bold to regular, bold to semibold to regular, numeric to regular); null when it has no font.
     */
    static String[] packFont(String packId, String json) {
        try {
            JSONObject f = new JSONObject(json).optJSONObject("font");
            if (f == null) return null;
            String[] keys = { "regular", "semibold", "bold", "numeric" };
            String[] v = new String[4];
            for (int i = 0; i < 4; i++) {
                String s = f.optString(keys[i], "");
                v[i] = s.startsWith("fonts/") && s.indexOf("..") < 0 ? PACK + packId + "/" + s : null;
            }
            if (v[REGULAR] == null) return null;
            return new String[] {
                    v[REGULAR],
                    v[SEMIBOLD] != null ? v[SEMIBOLD] : v[BOLD] != null ? v[BOLD] : v[REGULAR],
                    v[BOLD] != null ? v[BOLD] : v[SEMIBOLD] != null ? v[SEMIBOLD] : v[REGULAR],
                    v[NUMERIC] != null ? v[NUMERIC] : v[REGULAR] };
        } catch (Throwable e) {
            return null;
        }
    }

    private static int color(String s, int def) {
        if (s == null || s.length() == 0) return def;
        try { return Color.parseColor(s.trim()); } catch (Throwable e) { return def; }
    }

    /** Opens a pack file ("pack:<id>/<path>") through ccNC Home's provider. */
    private static InputStream openPack(Context c, String packPath) throws Exception {
        return c.getContentResolver().openInputStream(Uri.parse(PROVIDER + "/file/" + packPath.substring(PACK.length())));
    }

    // ---- borrowed ccNC assets ----

    /** ccNC apps that carry the fonts and wallpapers in their APK assets, most likely first */
    private static final String[] CCNC_PACKAGES = { "dev.ccnc.home", "dev.ccnc.settings", "dev.ccnc.climate" };

    static final int REGULAR = 0, SEMIBOLD = 1, BOLD = 2, NUMERIC = 3;
    private static final Typeface[] faces = new Typeface[4];
    /** the chosen pack font ("" = ccNC's own) and its files */
    private static String loadedFontKey = "";
    private static String[] packFontFiles;
    private static Bitmap wallpaperBitmap;
    private static boolean wallpaperTried;

    static synchronized Typeface font(Context c, int which) {
        if (faces[which] != null) return faces[which];
        Typeface t = packFontFiles == null ? null : fromPack(c, packFontFiles[which], loadedFontKey);
        String[] names = { "sans_regular.ttf", "sans_semibold.ttf", "sans_bold.ttf", "numeric_regular.ttf" };
        if (t == null) t = borrowFont(c, "fonts/" + brand() + "/" + names[which]);
        if (t == null && which == NUMERIC) t = borrowFont(c, "fonts/" + brand() + "/" + names[REGULAR]);
        if (t == null) {
            t = which == REGULAR || which == NUMERIC
                    ? Typeface.create("sans-serif", Typeface.NORMAL)
                    : Typeface.create("sans-serif", Typeface.BOLD);
        }
        faces[which] = t;
        return t;
    }

    /**
     * A pack's font file, copied once into the cache (per pack version): KitKat makes typefaces from files only.
     * Null when it can't be read or isn't a font Android can use; that weight then falls back to ccNC's.
     */
    private static Typeface fromPack(Context c, String packPath, String key) {
        if (packPath == null) return null;
        File out = new File(c.getCacheDir(), "ccnc_packfont_" + Integer.toHexString((key + "|" + packPath).hashCode()) + ".ttf");
        try {
            if (!out.isFile() || out.length() == 0) {
                File tmp = new File(out.getPath() + ".tmp");
                InputStream in = openPack(c, packPath);
                if (in == null) return null;
                FileOutputStream fos = new FileOutputStream(tmp);
                try {
                    byte[] buf = new byte[16384];
                    for (int n; (n = in.read(buf)) > 0; ) fos.write(buf, 0, n);
                } finally {
                    fos.close();
                    in.close();
                }
                if (!tmp.renameTo(out)) { tmp.delete(); return null; }
            }
            return Typeface.createFromFile(out);
        } catch (Throwable e) {
            out.delete();
            return null;
        }
    }

    private static Typeface borrowFont(Context c, String path) {
        for (String pkg : CCNC_PACKAGES) {
            InputStream in = null;
            try {
                Context other = c.createPackageContext(pkg, Context.CONTEXT_IGNORE_SECURITY);
                in = other.getAssets().open(path);
                // KitKat's createFromAsset leaks the stream and fails on compressed assets: copy to cache first
                File out = new File(c.getCacheDir(), "ccnc_" + path.replace('/', '_'));
                FileOutputStream fos = new FileOutputStream(out);
                try {
                    byte[] buf = new byte[8192];
                    for (int n; (n = in.read(buf)) > 0; ) fos.write(buf, 0, n);
                } finally {
                    fos.close();
                }
                return Typeface.createFromFile(out);
            } catch (Throwable ignored) {
            } finally {
                if (in != null) try { in.close(); } catch (Throwable ignored) {}
            }
        }
        return null;
    }

    /** the theme's wallpaper (a pack's own, or ccNC's from its assets; 1920x720 JPEG), or null for the gradient */
    static synchronized Bitmap wallpaper(Context c) {
        if (wallpaperTried) return wallpaperBitmap;
        wallpaperTried = true;
        if (WALLPAPER == null) return null;
        if (WALLPAPER.startsWith(PACK)) {
            InputStream in = null;
            try {
                in = openPack(c, WALLPAPER);
                wallpaperBitmap = decode(in);
            } catch (Throwable ignored) {
            } finally {
                if (in != null) try { in.close(); } catch (Throwable ignored) {}
            }
            return wallpaperBitmap;
        }
        for (String pkg : CCNC_PACKAGES) {
            InputStream in = null;
            try {
                in = c.createPackageContext(pkg, Context.CONTEXT_IGNORE_SECURITY)
                        .getAssets().open("ccnc/wallpaper/" + WALLPAPER + ".jpg");
                wallpaperBitmap = decode(in);
                if (wallpaperBitmap != null) return wallpaperBitmap;
            } catch (Throwable ignored) {
            } finally {
                if (in != null) try { in.close(); } catch (Throwable ignored) {}
            }
        }
        return null;
    }

    private static Bitmap decode(InputStream in) {
        if (in == null) return null;
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inPreferredConfig = Bitmap.Config.ARGB_8888;   // as ccNC: RGB_565 bands the dark gradients
        o.inScaled = false;
        return BitmapFactory.decodeStream(in, null, o);
    }

    // ---- brand (for the font bundle): as ccNC detects it ----

    private static String brand;

    static synchronized String brand() {
        if (brand != null) return brand;
        String o = prop("persist.sys.ccnc.brand").toLowerCase(Locale.US);
        if (o.equals("kia") || o.equals("hyundai")) return brand = o;
        String product = prop("ro.build.product").toUpperCase(Locale.US);
        if (product.startsWith("CVEV")) return brand = "kia";
        if (product.startsWith("CEEV") || product.startsWith("NEEV")) return brand = "hyundai";
        String b = prop("ro.product.brand").toLowerCase(Locale.US);
        if (b.contains("kia") || b.endsWith("kmc")) return brand = "kia";
        return brand = "hyundai";
    }

    private static String prop(String key) {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            Object v = sp.getMethod("get", String.class, String.class).invoke(null, key, "");
            return v == null ? "" : String.valueOf(v).trim();
        } catch (Throwable t) {
            return "";
        }
    }
}
