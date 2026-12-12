package io.github.kombatant.comfortreloaded;

import android.content.ComponentName;
import android.content.Intent;
import android.os.SystemClock;

import java.io.File;
import java.io.FileInputStream;
import java.lang.reflect.Method;

/**
 * Low-overhead startup & QuickBoot STR resume daemon run under app_process as UID 1000 by NEMESIS's
 * service manager (svc/comfortd.sh, service comfort-reloaded/comfortd). It
 * serves the Comfort Reloaded app: vehicle readings, the guarded seat / wheel / startup-notice
 * commands and the owner's settings ({@link CarLinkServer}, {@link CarCommands}, {@link GenFiveCar}).
 *
 *  - Launches once sys.boot_completed=1 so zero Dalvik startup work runs during early zygote boot.
 *  - Suppresses startup_notice dismissal and service wakeups during silent parked wakes
 *    (Bluelink polls, charge checks, door unlock, or Mobis BlackScreen / AV-PowerOff).
 *  - Defers starting ComfortService by 12 s on cold boot (or until Wireless AA / CarPlay TCP
 *    projection is already established) so the projection connect window stays contention-free.
 *  - Starts ComfortService directly via ActivityManagerNative Binder IPC (0 am shell forks).
 */
public final class WelcomeDaemon {
    private static final File OPENLINK_BT_FILE = new File("/dev/.openlink-bt");

    private static Method getPropMethod;
    private static Object cachedAm;
    private static Method cachedStartService;
    private static int cachedStartServiceArity;

    private static volatile OccupantSignalProbe activeProbe;
    private static volatile CarLinkServer activeServer;
    private static boolean welcomeDismiss = false;
    private static int welcomeDelayMs = 0;
    private static boolean closeWindowsOnOff = ComfortConfig.DEFAULT_CLOSE_WINDOWS;
    /** the ignition at the last tick, for "close front windows when the car turns off" (-1 unknown) */
    private static int windowIgn = -1;

    private static final CarSettings settings = new CarSettings();
    private static volatile CarCommands commands;
    private static volatile GenFiveCar car;

    private WelcomeDaemon() {}

    public static void main(String[] args) {
        initSystemProperties();
        log("welcome fast-path daemon started");

        while (!"1".equals(getProp("sys.boot_completed"))) {
            sleepQuietly(50);
        }

        long bootReadyAtMs = SystemClock.elapsedRealtime();
        startProbeServer();
        refreshSettings(true);

        long lastSleepGap = currentSleepGap();

        if (!isSilentWakeNow() && welcomeDismiss) {
            dismissWithRetry("cold-boot", true);
            lastSleepGap = currentSleepGap();
        }

        OccupantSignalProbe p0 = activeProbe;
        int lastMobisSleeping = p0 == null ? -1 : p0.readMobisSleepingFast();
        int lastIgnOn = p0 == null ? -1 : p0.readIgnStatusFast();
        boolean wasSilent = isSilentWakeNow();
        boolean serviceStartedOnce = false;
        long lastStartAttemptMs = 0L;
        long lastSupervisorMs = SystemClock.elapsedRealtime();
        int mobisTick = 0;

        // Resident QuickBoot STR, wake.sh, Mobis BlackScreen/AV-Off, and ComfortService supervisor
        while (true) {
            sleepQuietly(wasSilent ? 1500L : 200L);
            refreshSettings(false);

            long now = SystemClock.elapsedRealtime();
            // before the silent-standby skip: the app needs the link even while parked
            if (CarLinkServer.bindRetryDue(activeServer != null, now, lastBindAttemptMs)) {
                tryBindCarLink(now);
            }
            long gap = currentSleepGap();
            boolean gapWoke = gap - lastSleepGap >= 3000L;
            lastSleepGap = gap;
            watchIgnitionForWindows(gapWoke);

            boolean mobisWoke = false;
            boolean ignWoke = false;
            boolean silentCleared = false;
            mobisTick++;
            if (wasSilent || gapWoke || mobisTick >= 7) {
                mobisTick = 0;
                OccupantSignalProbe p = activeProbe;
                int ms = p == null ? -1 : p.readMobisSleepingFast();
                int ign = p == null ? -1 : p.readIgnStatusFast();
                int pwr = p == null ? -1 : p.readPowerStatusFast();
                boolean silentNow = ComfortPolicy.isSilentParkedStandby(
                        OPENLINK_BT_FILE.isFile(), pwr, ms, ign);

                if (ms == 0 || ms == 1) {
                    if (lastMobisSleeping == 1 && ms == 0) {
                        mobisWoke = true;
                    } else if (lastMobisSleeping == 0 && ms == 1 && ign != 1 && p != null) {
                        p.onWake();
                    }
                    lastMobisSleeping = ms;
                }
                if (ign == 0 || ign == 1) {
                    if (lastIgnOn == 0 && ign == 1) {
                        ignWoke = true;
                    }
                    lastIgnOn = ign;
                }
                if (wasSilent && !silentNow) {
                    silentCleared = true;
                }
                wasSilent = silentNow;
            }

            if (wasSilent) {
                continue;
            }

            if (gapWoke || mobisWoke || silentCleared) {
                CarCommands cmds = commands;
                if (cmds != null) cmds.onNewSession();
                OccupantSignalProbe p = activeProbe;
                if (p != null) {
                    p.onWake();
                }
                if (startComfortServiceDirect(ComfortService.ACTION_MOBIS_SCREEN_ON)) {
                    serviceStartedOnce = true;
                    lastStartAttemptMs = now;
                    lastSupervisorMs = now;
                }
                if (welcomeDismiss) {
                    String trigger = gapWoke ? "quickboot-gap"
                            : (mobisWoke ? "mobis-wake" : "standby-wake");
                    dismissWithRetry(trigger, false);
                    lastSleepGap = currentSleepGap();
                    if (p != null) {
                        int msAfter = p.readMobisSleepingFast();
                        int ignAfter = p.readIgnStatusFast();
                        int pwrAfter = p.readPowerStatusFast();
                        if (msAfter == 0 || msAfter == 1) lastMobisSleeping = msAfter;
                        if (ignAfter == 0 || ignAfter == 1) lastIgnOn = ignAfter;
                        wasSilent = ComfortPolicy.isSilentParkedStandby(
                                OPENLINK_BT_FILE.isFile(), pwrAfter, msAfter, ignAfter);
                    }
                }
                continue;
            }

            if (ignWoke) {
                CarCommands cmds = commands;
                if (cmds != null) cmds.onNewSession();
                OccupantSignalProbe p = activeProbe;
                if (p != null) {
                    p.onWake();
                }
                if (startComfortServiceDirect(ComfortService.ACTION_MOBIS_SCREEN_ON)) {
                    serviceStartedOnce = true;
                    lastStartAttemptMs = now;
                    lastSupervisorMs = now;
                }
                continue;
            }

            if (!serviceStartedOnce) {
                if (now - lastStartAttemptMs >= 3000L
                        && ComfortPolicy.isColdBootRunwayReady(
                                now,
                                bootReadyAtMs,
                                ComfortPolicy.COLD_BOOT_RUNWAY_MS,
                                ComfortPolicy.isProjectionTcpConnected(),
                                false)) {
                    lastStartAttemptMs = now;
                    if (startComfortServiceDirect(ComfortService.ACTION_ENSURE_RUNNING)) {
                        serviceStartedOnce = true;
                        lastSupervisorMs = now;
                        log("started ComfortService via Binder after cold-boot runway");
                    }
                }
            } else if (now - lastSupervisorMs >= 60000L) {
                lastSupervisorMs = now;
                CarLinkServer srv = activeServer;
                if (srv == null || srv.msSinceLastClient() > 45000L) {
                    startComfortServiceDirect(ComfortService.ACTION_ENSURE_RUNNING);
                }
            }
        }
    }

    private static boolean isSilentWakeNow() {
        OccupantSignalProbe p = activeProbe;
        int pwr = p == null ? -1 : p.readPowerStatusFast();
        int ms = p == null ? -1 : p.readMobisSleepingFast();
        int ign = p == null ? -1 : p.readIgnStatusFast();
        return ComfortPolicy.isSilentParkedStandby(OPENLINK_BT_FILE.isFile(), pwr, ms, ign);
    }

    private static void dismissWithRetry(String trigger, boolean coldBoot) {
        int delay = welcomeDelayMs;
        if (coldBoot && delay < 1500) {
            // Wait briefly after sys.boot_completed=1 so the OEM consent screen is subscribed.
            delay = 1500;
        }
        if (delay > 0) {
            sleepQuietly(delay);
        }
        int maxAttempts = coldBoot ? 50 : 36;
        long retryMs = coldBoot ? 500L : 250L;
        int confirmedOutOfPark = 0;

        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            refreshSettings(false);
            if (isSilentWakeNow()) {
                log("welcome fast-path (" + trigger + "): skipped (silent standby)");
                return;
            }
            CarCommands cmds = commands;
            GenFiveCar c = car;
            if (cmds == null || c == null) {
                sleepQuietly(retryMs);
                continue;
            }
            String res = cmds.run("startup_notice", new String[] { "dismiss" });
            if (res.startsWith("ok")) {
                log("welcome fast-path (" + trigger + ", attempt " + attempt + ") -> " + res);
                return;
            }
            if (res.contains("once per start") || res.contains("hasn't allowed")) {
                log("welcome fast-path (" + trigger + "): " + res);
                return;
            }
            if (res.contains("isn't in P")) {
                java.util.Map<String, String> v = new java.util.HashMap<String, String>();
                v.put("gear.park", c.read("gear.park"));
                v.put("hv.ready", c.read("hv.ready"));
                if (ComfortPolicy.isConfirmedOutOfPark(v)) {
                    confirmedOutOfPark++;
                    if (confirmedOutOfPark >= 3) {
                        log("welcome fast-path (" + trigger + "): " + res);
                        return;
                    }
                } else {
                    confirmedOutOfPark = 0;
                }
            }
            sleepQuietly(retryMs);
        }
        log("welcome fast-path (" + trigger + "): timed out waiting for vehicle hub / Park");
    }

    private static boolean startComfortServiceDirect(String action) {
        if (!"1".equals(getProp("sys.boot_completed"))) {
            return false;
        }
        try {
            Intent svc = new Intent(action);
            svc.setComponent(new ComponentName(CarLink.APP_PACKAGE, "io.github.kombatant.comfortreloaded.ComfortService"));
            Object am = cachedAm;
            Method m = cachedStartService;
            int arity = cachedStartServiceArity;
            if (am == null || m == null) {
                Class<?> amn = Class.forName("android.app.ActivityManagerNative");
                am = amn.getMethod("getDefault").invoke(null);
                if (am != null) {
                    Method[] methods = am.getClass().getMethods();
                    for (int i = 0; i < methods.length; i++) {
                        Method cand = methods[i];
                        if (!"startService".equals(cand.getName())) continue;
                        int len = cand.getParameterTypes().length;
                        if (len == 4 || len == 5 || len == 3) {
                            m = cand;
                            arity = len;
                            break;
                        }
                    }
                }
                if (am != null && m != null) {
                    cachedAm = am;
                    cachedStartService = m;
                    cachedStartServiceArity = arity;
                }
            }
            if (am != null && m != null) {
                Object comp;
                if (arity == 4) {
                    comp = m.invoke(am, null, svc, null, Integer.valueOf(0));
                } else if (arity == 5) {
                    comp = m.invoke(am, null, svc, null, "android", Integer.valueOf(0));
                } else {
                    comp = m.invoke(am, null, svc, null);
                }
                return comp != null;
            }
        } catch (Throwable ignored) {
            cachedAm = null;
            cachedStartService = null;
        }
        // Fallback only if ActivityManagerNative reflection was unavailable on this firmware
        Process p = null;
        try {
            p = new ProcessBuilder(
                    "/system/bin/am", "startservice", "--user", "0",
                    "-a", action,
                    "-n", CarLink.APP_PACKAGE + "/io.github.kombatant.comfortreloaded.ComfortService")
                    .redirectErrorStream(true)
                    .start();
            closeQuietly(p.getOutputStream());
            drainAndClose(p.getInputStream());   // am's output; an unread full pipe would block it
            return p.waitFor() == 0;
        } catch (Throwable ignored) {
            return false;
        } finally {
            // the pipes are file descriptors: release them now rather than at some later GC
            if (p != null) {
                closeQuietly(p.getInputStream());
                closeQuietly(p.getErrorStream());
                closeQuietly(p.getOutputStream());
                p.destroy();
            }
        }
    }

    private static void drainAndClose(java.io.InputStream in) {
        try {
            byte[] buf = new byte[512];
            while (in.read(buf) >= 0) {
                // discard
            }
        } catch (Throwable ignored) {
        } finally {
            closeQuietly(in);
        }
    }

    private static void closeQuietly(java.io.Closeable c) {
        if (c == null) return;
        try {
            c.close();
        } catch (Throwable ignored) {
        }
    }

    private static void startProbeServer() {
        CabinPushBridge bridge = new CabinPushBridge();
        OccupantSignalProbe probe = new OccupantSignalProbe(
                new OccupantSignalProbe.ReflectionGen5wSignalSource(bridge));
        activeProbe = probe;
        GenFiveCar c = new GenFiveCar(bridge, settings);
        CarCommands cmds = new CarCommands(c);
        car = c;
        commands = cmds;
        pendingServer = new CarLinkServer(c, cmds, settings, probe);
        tryBindCarLink(SystemClock.elapsedRealtime());
    }

    /** built once in startProbeServer and bound by tryBindCarLink; activeServer is set once it's listening */
    private static CarLinkServer pendingServer;
    private static long lastBindAttemptMs;
    private static int bindFailures;

    /**
     * Binds the car link socket. If the name is still held (an old comfortd not yet gone during an update or
     * restart), the main loop calls this again every {@link CarLinkServer#BIND_RETRY_MS} until it works, with
     * the same probe / commands, so the startup notice's once-per-start state is kept. Main thread only;
     * synchronized so a retry can never start a second server.
     */
    private static synchronized void tryBindCarLink(long now) {
        CarLinkServer srv = pendingServer;
        if (srv == null || activeServer != null) return;
        lastBindAttemptMs = now;
        try {
            srv.start();
        } catch (Throwable t) {
            bindFailures++;
            if (CarLinkServer.logBindFailure(bindFailures)) {
                log("car link unavailable (" + bindFailures + "x): " + t
                        + (bindFailures == 1 ? "; retrying every " + CarLinkServer.BIND_RETRY_MS / 1000 + " s" : ""));
            }
            return;
        }
        activeServer = srv;
        log("car link listening on @" + CarLink.SOCKET_NAME
                + (bindFailures > 0 ? " (bound after " + bindFailures + " failed attempts)" : ""));
        bindFailures = 0;
        startCabinDiag(activeProbe);
    }

    private static void startCabinDiag(final OccupantSignalProbe p) {
        if (p == null) return;
        try {
            Thread diag = new Thread("ComfortCabinDiag") {
                @Override
                public void run() {
                    for (int i = 0; i < 3; i++) {   // the pushed values can take a few seconds after registering
                        SystemClock.sleep(8000L);
                        try {
                            GenFiveCar gc = car;
                            String drive = gc == null ? "" : " hv.ready=" + gc.read("hv.ready")
                                    + " gear.park=" + gc.read("gear.park") + " rear_defog=" + gc.read("rear_defog");
                            log("cabin check " + (i + 1) + ": " + p.readCabinState().summary() + drive
                                    + " " + CarLinkServer.fdSummary());
                        } catch (Throwable t) {
                            log("cabin check failed: " + t);
                        }
                    }
                }
            };
            diag.setDaemon(true);
            diag.start();
        } catch (Throwable t) {
            log("cabin check unavailable: " + t);
        }
    }

    private static void refreshSettings(boolean force) {
        // CarSettings re-reads the file only when it changed, so this is cheap on every tick
        welcomeDismiss = settings.welcomeDismiss();
        welcomeDelayMs = settings.welcomeDelayMs();
        closeWindowsOnOff = settings.closeWindowsOnOff();
    }

    /**
     * Every tick (200 ms while the car is on): the car takes a window command only for a moment after it is
     * switched off (seconds; a minute later it ignores it), so this can't wait for the slower standby checks.
     */
    private static void watchIgnitionForWindows(boolean sleptSinceLast) {
        OccupantSignalProbe p = activeProbe;
        int ign = p == null ? -1 : p.readIgnStatusFast();
        if (ComfortPolicy.closeWindowsNow(windowIgn, ign, sleptSinceLast, closeWindowsOnOff)) {
            closeFrontWindows(p);
        }
        if (ign == 0 || ign == 1) {
            windowIgn = ign;
        } else if (sleptSinceLast) {
            windowIgn = -1;
        }
    }

    private static void closeFrontWindows(final OccupantSignalProbe p) {
        final CarCommands cmds = commands;
        final GenFiveCar c = car;
        if (cmds == null || c == null) return;
        Thread t = new Thread("ComfortWindows") {
            @Override
            public void run() {
                // a second look, so one odd reading while driving can never close the windows
                sleepQuietly(150L);
                int again = p.readIgnStatusFast();
                if (again != 0) {
                    log("windows: ignition read off, then " + again + " - not closing");
                    return;
                }
                log("windows: car switched off, closing the front windows (open state driver "
                        + c.windowState("driver") + ", passenger " + c.windowState("passenger") + ")");
                cmds.run("window_close", new String[] { "driver" });
                sleepQuietly(1500L);   // one at a time, like the stock voice command; the test closed both this way
                cmds.run("window_close", new String[] { "passenger" });
            }
        };
        t.setDaemon(true);
        t.start();
    }

    private static long currentSleepGap() {
        return SystemClock.elapsedRealtime() - SystemClock.uptimeMillis();
    }

    private static void initSystemProperties() {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            getPropMethod = sp.getMethod("get", String.class);
        } catch (Throwable ignored) {}
    }

    private static String getProp(String key) {
        if (getPropMethod != null) {
            try {
                Object v = getPropMethod.invoke(null, key);
                return v == null ? "" : String.valueOf(v).trim();
            } catch (Throwable ignored) {}
        }
        return "";
    }

    private static void sleepQuietly(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    static void log(String msg) {
        DaemonLog.log(msg);
    }
}
