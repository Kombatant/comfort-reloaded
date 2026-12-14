package io.github.kombatant.comfortreloaded;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;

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

    /**
     * the saved values for the daemon's own options: when the file can't be read right now, the last values read
     * (never the defaults over what the owner saved); re-read if the file changed
     */
    synchronized JSONObject get() {
        try {
            return read();
        } catch (Exception e) {
            return values;
        }
    }

    /**
     * the saved values (only what the owner changed), for setting-get: re-read if the file changed. Throws when
     * the file is there but can't be read (an I/O error, e.g. out of file descriptors), so a failed read is never
     * taken for "nothing saved" and the app never falls back to the defaults (Follow outside temperature off)
     * over the owner's settings. No file at all is the first run: nothing saved yet.
     */
    synchronized JSONObject read() throws Exception {
        long m = file.isFile() ? file.lastModified() : 0L;
        if (m == loadedMtime) return values;
        JSONObject v = new JSONObject();
        if (m > 0L) {
            String raw;
            try {
                raw = readFile();
            } catch (Exception e) {
                if (m != failedMtime) WelcomeDaemon.log("settings can't be read now, keeping the last read: " + e);
                failedMtime = m;
                throw e;   // loadedMtime stays: the next call tries again
            }
            try {
                if (!raw.trim().isEmpty()) v = new JSONObject(raw);
            } catch (Exception e) {
                // the file itself is broken (temp + rename makes that unlikely): nothing to retry
                WelcomeDaemon.log("settings file isn't JSON, using defaults: " + e);
            }
        }
        values = v;
        loadedMtime = m;
        return values;
    }

    private long failedMtime = -1L;

    private String readFile() throws IOException {
        long len = file.length();
        if (len > MAX_BYTES) throw new IOException("settings file too large (" + len + " bytes)");
        FileInputStream in = new FileInputStream(file);
        try {
            byte[] buf = new byte[(int) Math.max(len, 0L) + 1];
            int total = 0;
            while (total < buf.length) {
                int n = in.read(buf, total, buf.length - total);
                if (n < 0) break;
                total += n;
            }
            if (total >= buf.length) throw new IOException("settings file grew while reading");
            return new String(buf, 0, total, "UTF-8");
        } finally {
            in.close();
        }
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
