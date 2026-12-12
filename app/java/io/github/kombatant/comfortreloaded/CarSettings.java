package io.github.kombatant.comfortreloaded;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;

/**
 * The owner's settings, kept by the daemon (setting-get / setting-set).
 *
 * Lives outside the package folder because a NEMESIS update removes the old version (its folder and
 * the APK's data) before installing the new one: /data/nemesis/userdata/comfort-reloaded/settings.json
 * survives updates. NEMESIS's Wipe removes it with the rest of /data/nemesis.
 */
final class CarSettings {
    static final String DIR = "/data/nemesis/userdata/" + CarLink.PACKAGE_ID;
    static final int MAX_BYTES = 16 * 1024;

    private final File file;
    private JSONObject values = new JSONObject();
    private long loadedMtime = -1L;

    CarSettings() {
        this(new File(DIR, "settings.json"));
    }

    CarSettings(File file) {
        this.file = file;
    }

    /** the saved values (only what the owner changed); re-read if the file changed */
    synchronized JSONObject get() {
        long m = file.isFile() ? file.lastModified() : 0L;
        if (m != loadedMtime) {
            loadedMtime = m;
            JSONObject v = new JSONObject();
            if (m > 0L) {
                try {
                    String raw = ComfortPolicy.readSmallTextFile(file.getAbsolutePath());
                    if (!raw.trim().isEmpty()) v = new JSONObject(raw);
                } catch (Throwable t) {
                    WelcomeDaemon.log("settings unreadable, using defaults: " + t);
                }
            }
            values = v;
        }
        return values;
    }

    /** replaces the file (temp + rename, so a power cut leaves the old or the new copy) */
    synchronized void save(JSONObject next) throws Exception {
        byte[] b = next.toString().getBytes("UTF-8");
        if (b.length > MAX_BYTES) throw new IllegalArgumentException("settings too large");
        File dir = file.getParentFile();
        if (dir != null && !dir.isDirectory() && !dir.mkdirs()) throw new IllegalStateException("can't create " + dir);
        File tmp = new File(file.getPath() + ".tmp");
        FileOutputStream out = new FileOutputStream(tmp);
        try {
            out.write(b);
            out.getFD().sync();
        } finally {
            out.close();
        }
        if (!tmp.renameTo(file)) throw new IllegalStateException("can't replace " + file);
        values = next;
        loadedMtime = file.lastModified();
    }

    /** off unless the owner turned it on in Comfort Reloaded */
    boolean welcomeDismiss() {
        return get().optBoolean("welcome_dismiss", ComfortConfig.defaults().welcomeDismiss);
    }

    static final String KEY_CLOSE_WINDOWS = "close_windows_on_off";

    /** on unless the owner turned it off in Comfort Reloaded */
    boolean closeWindowsOnOff() {
        return get().optBoolean(KEY_CLOSE_WINDOWS, ComfortConfig.defaults().closeWindowsOnOff);
    }

    int welcomeDelayMs() {
        int d = get().optInt("welcome_delay_ms", ComfortConfig.defaults().welcomeDelayMs);
        return Math.max(0, Math.min(10000, d));
    }
}
