package io.github.kombatant.comfortreloaded;

import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.os.SystemClock;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.OutputStream;
import java.lang.reflect.Field;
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

    /**
     * Binds the socket and starts the accept thread. Throws if the name can't be bound (e.g. an old comfortd
     * still holds it); the caller may call it again later. Once it has succeeded, further calls do nothing.
     */
    synchronized void start() throws Exception {
        if (server != null) return;
        LocalServerSocket s = new LocalServerSocket(CarLink.SOCKET_NAME);
        server = s;
        Thread t = new Thread("ComfortCarLink") {
            @Override
            public void run() {
                acceptLoop();
            }
        };
        t.setDaemon(true);
        try {
            t.start();
        } catch (Throwable e) {
            // don't keep the name bound with nobody accepting, or every later bind would fail too
            server = null;
            try {
                s.close();
            } catch (Throwable ignored) {
            }
            throw e instanceof Exception ? (Exception) e : new RuntimeException(e);
        }
    }

    /** while the car link isn't bound, WelcomeDaemon tries again this often (from its main loop) */
    static final long BIND_RETRY_MS = 3000L;
    /** while binding keeps failing, log the 1st failure and then every Nth (~5 min apart) */
    static final int BIND_LOG_EVERY = 100;

    /** whether a bind attempt is due: never once bound, otherwise every {@link #BIND_RETRY_MS} */
    static boolean bindRetryDue(boolean bound, long now, long lastAttemptMs) {
        return !bound && now - lastAttemptMs >= BIND_RETRY_MS;
    }

    /** whether to log failed bind attempt number {@code failures} (1-based) */
    static boolean logBindFailure(int failures) {
        return failures == 1 || failures % BIND_LOG_EVERY == 0;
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
            adoptAcceptedFd(s);
            int n = accepted.incrementAndGet();
            if (n % FD_CHECK_EVERY == 0) checkFds(n);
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

    // ---- accepted sockets and file descriptors ----

    /** look at the descriptor count every Nth connection (the app makes ~3 per poll) */
    static final int FD_CHECK_EVERY = 64;
    /** restart cleanly this close to the limit rather than wait for accept() to fail */
    static final int FD_HEADROOM = 64;
    static final int FD_LIMIT_DEFAULT = 1024;

    private final AtomicInteger accepted = new AtomicInteger();
    private int lastLoggedFds = -1;

    private static Field socketImplField;
    private static Field fdOwnedField;
    private static boolean adoptLogged;

    /**
     * Android 4.4.2's {@code LocalSocketImpl.accept()} doesn't set {@code mFdCreatedInternally} on the accepted
     * socket, so {@code close()} only forgets its descriptor instead of closing it (fixed in 4.4.3). Every
     * connection from the app leaked one descriptor, and after ~1000 of them (14-19 minutes) accept() failed with
     * "Too many open files". Set the flag the way 4.4.3 does, so close() really closes it.
     */
    static void adoptAcceptedFd(LocalSocket s) {
        try {
            Field implF = socketImplField;
            if (implF == null) {
                implF = LocalSocket.class.getDeclaredField("impl");
                implF.setAccessible(true);
                socketImplField = implF;
            }
            Object impl = implF.get(s);
            if (impl == null) return;
            Field ownedF = fdOwnedField;
            if (ownedF == null) {
                ownedF = impl.getClass().getDeclaredField("mFdCreatedInternally");
                ownedF.setAccessible(true);
                fdOwnedField = ownedF;
            }
            boolean owned = ownedF.getBoolean(impl);
            if (!owned) ownedF.setBoolean(impl, true);
            if (!adoptLogged) {
                adoptLogged = true;
                WelcomeDaemon.log(owned
                        ? "carlink: this firmware closes accepted sockets itself"
                        : "carlink: firmware doesn't close accepted sockets (Android 4.4.2 bug); closing them ourselves");
            }
        } catch (Throwable t) {
            if (!adoptLogged) {
                // no such field: a firmware without the ownership flag closes every socket it has
                adoptLogged = true;
                WelcomeDaemon.log("carlink: socket ownership flag not found (" + t + ")");
            }
        }
    }

    private void checkFds(int connections) {
        int fds = openFds();
        if (fds < 0) return;
        int limit = fdLimit();
        if (fds >= limit - FD_HEADROOM) {
            WelcomeDaemon.log("carlink: " + fds + " of " + limit + " file descriptors in use after " + connections
                    + " connections; restarting comfortd before it runs out");
            System.exit(1);   // NEMESIS restarts comfortd (mode=restart)
        }
        if (lastLoggedFds < 0 || connections == 1024 || fds - lastLoggedFds >= 16) {
            WelcomeDaemon.log("carlink: " + connections + " connections, fds=" + fds + "/" + limit);
            lastLoggedFds = fds;
        }
    }

    /** the daemon's open file descriptors, or -1 when /proc can't be read */
    static int openFds() {
        String[] l = new File("/proc/self/fd").list();
        return l == null ? -1 : l.length;
    }

    private static int fdLimit = -1;

    static synchronized int fdLimit() {
        if (fdLimit < 0) {
            int n = parseFdLimit(ComfortPolicy.readSmallTextFile("/proc/self/limits"));
            fdLimit = n > 0 ? n : FD_LIMIT_DEFAULT;
        }
        return fdLimit;
    }

    /** the soft limit from a /proc/self/limits text ("Max open files  1024  4096  files"), -1 if absent */
    static int parseFdLimit(String limits) {
        if (limits == null) return -1;
        String[] lines = limits.split("\n");
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (!line.startsWith("Max open files")) continue;
            String[] f = line.substring("Max open files".length()).trim().split("\\s+");
            try {
                return Integer.parseInt(f[0]);
            } catch (Throwable e) {
                return -1;   // "unlimited"
            }
        }
        return -1;
    }

    /** "fds=N/limit" for the daemon's log lines */
    static String fdSummary() {
        int n = openFds();
        return n < 0 ? "fds=?" : "fds=" + n + "/" + fdLimit();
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
        if ("note".equals(op)) {
            // a line from the app (follow-mode decisions, drive state) for comfortd.log, which owners can send in
            if (a.length != 2) return r(2, "note <text>");
            if (!noteAllowed(System.nanoTime() / 1000000L)) return r(0, "ok (rate-limited)");
            WelcomeDaemon.log("app: " + clip(a[1], NOTE_MAX_CHARS));
            return r(0, "ok");
        }
        if ("setting-get".equals(op)) {
            try {
                return r(0, settings.read().toString());
            } catch (Exception e) {
                return r(75, "settings can't be read now: " + e);   // the app keeps what it has and asks again
            }
        }
        if ("setting-set".equals(op)) {
            if (a.length != 2) return r(2, "setting-set <json object>");
            settings.save(new JSONObject(a[1]));
            WelcomeDaemon.log("settings saved");
            return r(0, "ok");
        }
        return r(2, "unknown op " + op);
    }

    static final int NOTE_MAX_CHARS = 300;
    static final int NOTES_PER_MINUTE = 30;
    private long noteWindowStart;
    private int notesInWindow;

    /** at most {@link #NOTES_PER_MINUTE} app lines a minute, so a misbehaving app can't flood the log */
    synchronized boolean noteAllowed(long now) {
        if (now - noteWindowStart >= 60000L) {
            noteWindowStart = now;
            notesInWindow = 0;
        }
        return ++notesInWindow <= NOTES_PER_MINUTE;
    }

    static String clip(String s, int max) {
        String one = s.replace('\n', ' ').replace('\r', ' ');
        return one.length() <= max ? one : one.substring(0, max) + "...";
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
