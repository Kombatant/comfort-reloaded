package io.github.kombatant.comfortreloaded;

import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.os.SystemClock;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.FileReader;
import java.io.OutputStream;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Comfort's daemon side of {@link CarLink}: an abstract Unix socket inside {@link WelcomeDaemon}
 * (UID 1000) that serves the app: vehicle readings, the four guarded commands,
 * and the owner's settings.
 *
 * Only root, system (1000) and the Comfort app's own UID may connect (checked with the socket's
 * peer credentials), so no other app on the head unit can drive the seats or the startup notice.
 */
final class CarLinkServer {
    private static final String PACKAGES_LIST = "/data/system/packages.list";
    private static final int MAX_CLIENTS = 6;

    private final GenFiveCar car;
    private final CarCommands commands;
    private final CarSettings settings;
    /** the cabin telemetry probe (occupancy, ignition, pushed outside temperature and wheel heat); may be null in tests */
    private final OccupantSignalProbe probe;
    private final AtomicInteger clients = new AtomicInteger();
    private volatile long lastClientAt;
    private LocalServerSocket server;
    private int appUid = -1;
    private long appUidReadAt = -60000L;

    CarLinkServer(GenFiveCar car, CarCommands commands, CarSettings settings, OccupantSignalProbe probe) {
        this.car = car;
        this.commands = commands;
        this.settings = settings;
        this.probe = probe;
    }

    /** how long since an allowed client last called (WelcomeDaemon restarts ComfortService when it goes quiet) */
    long msSinceLastClient() {
        long last = lastClientAt;
        return last == 0L ? Long.MAX_VALUE : Math.max(0L, SystemClock.elapsedRealtime() - last);
    }

    void start() throws Exception {
        server = new LocalServerSocket(CarLink.SOCKET_NAME);
        Thread t = new Thread("ComfortCarLink") {
            @Override
            public void run() {
                acceptLoop();
            }
        };
        t.setDaemon(true);
        t.start();
    }

    /** a stuck accept() (e.g. out of file descriptors) is not retried forever: after this, the daemon exits */
    static final long ACCEPT_GIVE_UP_MS = 30000L;
    /** while accept() keeps failing, log the 1st failure and then every Nth */
    static final int ACCEPT_LOG_EVERY = 60;

    /** whether to log failure number {@code failures} (1-based) */
    static boolean logAcceptFailure(int failures) {
        return failures == 1 || failures % ACCEPT_LOG_EVERY == 0;
    }

    /** whether accept() has failed long enough that only a restart will help */
    static boolean giveUpOnAccept(int failures, long msFailing) {
        return failures >= 2 && msFailing >= ACCEPT_GIVE_UP_MS;
    }

    private void acceptLoop() {
        int failures = 0;
        long failingSince = 0L;
        while (true) {
            final LocalSocket s;
            try {
                s = server.accept();
            } catch (Throwable t) {
                long now = SystemClock.elapsedRealtime();
                if (failures == 0) failingSince = now;
                failures++;
                if (logAcceptFailure(failures)) {
                    WelcomeDaemon.log("carlink accept failed (" + failures + "x): " + t);
                }
                if (giveUpOnAccept(failures, now - failingSince)) {
                    // the process can't recover by itself (a leaked descriptor stays leaked); NEMESIS runs
                    // comfortd with mode=restart, so exiting brings the car link back
                    WelcomeDaemon.log("carlink: accept failing for " + (now - failingSince) / 1000
                            + " s, exiting so NEMESIS restarts comfortd");
                    System.exit(1);
                }
                SystemClock.sleep(1000);
                continue;
            }
            if (failures > 0) {
                WelcomeDaemon.log("carlink accept recovered after " + failures + " failures");
                failures = 0;
            }
            if (clients.incrementAndGet() > MAX_CLIENTS) {
                clients.decrementAndGet();
                reply(s, 75, "busy");
                continue;
            }
            Thread w = new Thread("ComfortCarLinkClient") {
                @Override
                public void run() {
                    try {
                        handle(s);
                    } finally {
                        clients.decrementAndGet();
                    }
                }
            };
            w.setDaemon(true);
            w.start();
        }
    }

    private void handle(LocalSocket s) {
        try {
            s.setSoTimeout(15000);
            int uid = s.getPeerCredentials().getUid();
            if (!allowed(uid)) {
                WelcomeDaemon.log("carlink: refused uid " + uid);
                reply(s, 1, "not allowed: uid " + uid + " isn't the Comfort app");
                return;
            }
            lastClientAt = SystemClock.elapsedRealtime();
            String[] args = CarLink.decodeRequest(s.getInputStream());
            if (args == null) {
                reply(s, 2, "bad request");
                return;
            }
            String[] out = dispatch(args);
            reply(s, Integer.parseInt(out[0]), out[1]);
        } catch (Throwable t) {
            reply(s, 1, "comfort daemon error: " + t);
        }
    }

    /** {code, text} */
    String[] dispatch(String[] a) throws Exception {
        String op = a[0];
        if ("ping".equals(op)) return r(0, "pong");
        if ("whoami".equals(op)) return r(0, CarLink.PACKAGE_ID);
        if ("vehicle".equals(op)) {
            StringBuilder b = new StringBuilder();
            for (int i = 1; i < a.length; i++) {
                b.append(a[i]).append(' ').append(car.read(a[i])).append('\n');
            }
            return r(0, b.toString());
        }
        if ("vehicle-do".equals(op)) {
            if (a.length < 2) return r(2, "refused: vehicle-do <command> <args>");
            String[] rest = new String[a.length - 2];
            System.arraycopy(a, 2, rest, 0, rest.length);
            String ans = commands.run(a[1], rest);
            return r(ans.startsWith("ok") ? 0 : 1, ans);
        }
        // The cabin telemetry bridge. Not TCP: a NEMESIS service runs as uid 1000 without the inet group,
        // so Android 4.4 refuses it TCP sockets.
        if ("cabin-state".equals(op)) {
            return probe == null ? r(1, "no cabin probe") : r(0, probe.readCabinState().encode());
        }
        if ("occupancy".equals(op)) {
            return probe == null ? r(1, "no cabin probe") : r(0, probe.readPassengerPresence().encode());
        }
        if ("wake".equals(op)) {
            if (probe != null) probe.onWake();
            return r(0, "ok");
        }
        if ("setting-get".equals(op)) return r(0, settings.get().toString());
        if ("setting-set".equals(op)) {
            if (a.length != 2) return r(2, "setting-set <json object>");
            settings.save(new JSONObject(a[1]));
            WelcomeDaemon.log("settings saved");
            return r(0, "ok");
        }
        return r(2, "unknown op " + op);
    }

    private static String[] r(int code, String text) {
        return new String[] { String.valueOf(code), text };
    }

    private synchronized boolean allowed(int uid) {
        if (uid == 0 || uid == 1000) return true;
        if (uid == appUid) return true;
        long now = SystemClock.elapsedRealtime();
        if (now - appUidReadAt < 5000L) return false;   // an unknown uid can't make us re-read the list in a loop
        appUidReadAt = now;
        appUid = readAppUid();
        return uid == appUid;
    }

    /** the Comfort app's uid from PackageManager's list ("<package> <uid> <debug> <data dir> ...") */
    private static int readAppUid() {
        BufferedReader in = null;
        try {
            in = new BufferedReader(new FileReader(PACKAGES_LIST));
            for (String l; (l = in.readLine()) != null; ) {
                String[] f = l.trim().split(" ");
                if (f.length >= 2 && CarLink.APP_PACKAGE.equals(f[0])) return Integer.parseInt(f[1]);
            }
        } catch (Throwable ignored) {
        } finally {
            if (in != null) try { in.close(); } catch (Throwable ignored) {}
        }
        return -1;
    }

    private static void reply(LocalSocket s, int code, String text) {
        try {
            OutputStream out = s.getOutputStream();
            CarLink.writeReply(out, code, text);
        } catch (Throwable ignored) {
        } finally {
            try {
                s.close();
            } catch (Throwable ignored) {
            }
        }
    }
}
