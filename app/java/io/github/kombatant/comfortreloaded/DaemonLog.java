package io.github.kombatant.comfortreloaded;

import android.util.Log;

/**
 * The daemon's log line: stdout (which NEMESIS writes to {@code comfort-reloaded/comfortd.log}) and logcat.
 * Its own class so the probe and loader helpers can log without depending on {@link WelcomeDaemon}.
 */
final class DaemonLog {
    private static final String TAG = "ComfortReloaded";

    private DaemonLog() {}

    static void log(String msg) {
        String line = "[comfort-reloaded] " + new java.text.SimpleDateFormat("MM-dd HH:mm:ss.SSS", java.util.Locale.US)
                .format(new java.util.Date()) + " " + msg;
        System.out.println(line);
        try {
            Log.i(TAG, line);
        } catch (Throwable ignored) {}
    }
}
