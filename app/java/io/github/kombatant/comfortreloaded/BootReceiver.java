package io.github.kombatant.comfortreloaded;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;

import java.io.File;

/**
 * Starts {@link ComfortService} on QuickBoot Mobis SCREEN_ON, APK update, or live mod enablement.
 * Cold-boot startup is owned solely by {@link WelcomeDaemon} (post-runway Binder launch) so neither
 * late {@code BOOT_COMPLETED} broadcast queues nor silent parked wakes spawn {@code ComfortService}.
 */
public final class BootReceiver extends BroadcastReceiver {
    private static final File OPENLINK_BT_FILE = new File("/dev/.openlink-bt");
    private static final long COLD_BOOT_UPTIME_GUARD_MS = 26_000L;

    @Override
    public void onReceive(final Context context, final Intent intent) {
        if (context == null) return;
        if (OPENLINK_BT_FILE.isFile()) return;

        final String action = intent == null ? null : intent.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(action)) {
            return;
        }

        if (!Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)
                && SystemClock.elapsedRealtime() < COLD_BOOT_UPTIME_GUARD_MS
                && !ComfortPolicy.isProjectionTcpConnected()) {
            // WelcomeDaemon starts ComfortService via Binder right after the 12 s post-boot runway.
            return;
        }

        try {
            Intent svc = new Intent(context, ComfortService.class);
            if (action != null) svc.setAction(action);
            context.startService(svc);
        } catch (Throwable ignored) {
        }
    }
}
