package io.github.kombatant.comfortreloaded;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;


import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Background coordinator for Comfort & Startup:
 * - Event-driven startup notice dismissal on cold boot and QuickBoot wake
 * - Multi-tier cold/warm seat & steering wheel climate on EV Ready and plugged-in/Utility cabin sessions
 */
public final class ComfortEngine {
    private static final String TAG = "ComfortReloaded";
    private static final String HW_PREFS = "comfort_hw_caps";
    private static final String SETTINGS_PREFS = "comfort_settings_cache";
    private static final File OPENLINK_BT_FILE = new File("/dev/.openlink-bt");
    private static final long COLD_BOOT_UPTIME_GUARD_MS = 26_000L;
    static final String[] READ_KEYS = {
        "hv.ready", "gear.park", "charging", "outside_temp_f", "outside_temp", "wheel_heat", "rear_defog", "front_defog",
        "seat_heat.driver", "seat_heat.passenger", "seat_heat.rear_left", "seat_heat.rear_right",
        "seat_vent.driver", "seat_vent.passenger",
        "seat_state.driver", "seat_state.passenger", "seat_state.rear_left", "seat_state.rear_right"
    };

    public interface Listener {
        void onStateUpdated(Snapshot snapshot);
    }

    public static final class Snapshot {
        public final ComfortConfig config;
        public final Map<String, String> readings;
        public final OccupantSignalProbe.PassengerPresence passengerPresence;
        public final OccupantSignalProbe.CabinState cabinState;
        public final OccupantSignalProbe.SeatCapabilities seatCaps;
        public final String lastClimateStatus;
        public final String lastWelcomeStatus;
        public final boolean connected;
        public final boolean metricUnits;
        public final long configSeq;

        Snapshot(
                ComfortConfig config,
                Map<String, String> readings,
                OccupantSignalProbe.PassengerPresence passengerPresence,
                OccupantSignalProbe.CabinState cabinState,
                OccupantSignalProbe.SeatCapabilities seatCaps,
                String lastClimateStatus,
                String lastWelcomeStatus,
                boolean connected) {
            this(config, readings, passengerPresence, cabinState, seatCaps,
                    lastClimateStatus, lastWelcomeStatus, connected, false, 0L);
        }

        Snapshot(
                ComfortConfig config,
                Map<String, String> readings,
                OccupantSignalProbe.PassengerPresence passengerPresence,
                OccupantSignalProbe.CabinState cabinState,
                OccupantSignalProbe.SeatCapabilities seatCaps,
                String lastClimateStatus,
                String lastWelcomeStatus,
                boolean connected,
                boolean metricUnits) {
            this(config, readings, passengerPresence, cabinState, seatCaps,
                    lastClimateStatus, lastWelcomeStatus, connected, metricUnits, 0L);
        }

        Snapshot(
                ComfortConfig config,
                Map<String, String> readings,
                OccupantSignalProbe.PassengerPresence passengerPresence,
                OccupantSignalProbe.CabinState cabinState,
                OccupantSignalProbe.SeatCapabilities seatCaps,
                String lastClimateStatus,
                String lastWelcomeStatus,
                boolean connected,
                boolean metricUnits,
                long configSeq) {
            this.config = config;
            this.readings = readings;
            this.passengerPresence = passengerPresence == null
                    ? OccupantSignalProbe.PassengerPresence.UNAVAILABLE
                    : passengerPresence;
            this.cabinState = cabinState == null
                    ? OccupantSignalProbe.CabinState.UNAVAILABLE
                    : cabinState;
            this.seatCaps = seatCaps == null
                    ? OccupantSignalProbe.SeatCapabilities.UNKNOWN
                    : seatCaps;
            this.lastClimateStatus = lastClimateStatus;
            this.lastWelcomeStatus = lastWelcomeStatus;
            this.connected = connected;
            this.metricUnits = metricUnits;
            this.configSeq = configSeq;
        }
    }

    private static ComfortEngine instance;

    public static synchronized ComfortEngine getInstance(Context ctx) {
        if (instance == null) {
            instance = new ComfortEngine(ctx.getApplicationContext());
        }
        return instance;
    }

    /**
     * Reads vehicle telemetry in <= 8-key batches (the daemon's wire format takes at most 32 arguments),
     * falling back per-key if a batch fails.
     */
    static Map<String, String> readVehicleReadings(CarLink api, String[] keys) throws IOException {
        Map<String, String> merged = new LinkedHashMap<String, String>();
        List<String[]> batches = ComfortPolicy.chunkVehicleKeys(keys, ComfortPolicy.MAX_VEHICLE_BATCH_KEYS);
        for (int i = 0; i < batches.size(); i++) {
            String[] batch = batches.get(i);
            try {
                Map<String, String> part = api.vehicle(batch);
                if (part != null) {
                    merged.putAll(part);
                }
            } catch (CarLink.CarLinkException e) {
                String msg = e.getMessage() == null ? "" : e.getMessage();
                if (msg.contains("not declared")) {
                    for (int k = 0; k < batch.length; k++) {
                        String key = batch[k];
                        try {
                            Map<String, String> single = api.vehicle(key);
                            String val = single == null ? null : single.get(key);
                            merged.put(key, val == null ? "-" : val);
                        } catch (CarLink.CarLinkException e2) {
                            String m2 = e2.getMessage() == null ? "" : e2.getMessage();
                            if (m2.contains("not declared")) {
                                merged.put(key, "-");
                            } else {
                                throw e2;
                            }
                        }
                    }
                } else {
                    throw e;
                }
            }
        }
        return merged;
    }

    private final Context appContext;
    private final List<Listener> listeners = new ArrayList<Listener>();
    private final ComfortPolicy.DriveTracker driveTracker = new ComfortPolicy.DriveTracker();
    private final TempFollower follower = new TempFollower();
    private final ComfortPolicy.PassengerBoardingTracker boardingTracker =
            new ComfortPolicy.PassengerBoardingTracker();
    private final ComfortPolicy.WelcomeTracker welcomeTracker =
            new ComfortPolicy.WelcomeTracker(SystemClock.elapsedRealtime());
    private final OccupantSignalProbe.LoopbackClient occupancyClient =
            new OccupantSignalProbe.LoopbackClient(OccupantSignalProbe.DEFAULT_PORT, null);

    private volatile ComfortConfig config = ComfortConfig.defaults();
    private volatile Map<String, String> lastReadings = new LinkedHashMap<String, String>();
    private volatile OccupantSignalProbe.PassengerPresence lastPassengerPresence =
            OccupantSignalProbe.PassengerPresence.UNAVAILABLE;
    private volatile OccupantSignalProbe.CabinState lastCabinState =
            OccupantSignalProbe.CabinState.UNAVAILABLE;
    private volatile OccupantSignalProbe.SeatCapabilities seatCaps =
            OccupantSignalProbe.SeatCapabilities.UNKNOWN;
    private volatile int tempUnit = OccupantSignalProbe.TEMP_UNIT_UNKNOWN;
    private volatile String lastClimateStatus = "Waiting for vehicle start";
    private volatile String lastWelcomeStatus = "Armed for startup";
    private volatile boolean connected;
    private volatile boolean running;
    private volatile boolean reloadSettings = true;
    private volatile boolean forceClimateRun;
    private volatile boolean forceWelcomeRun;
    private volatile String pendingRearDefog;   // "on" / "off" from the Overview button
    private volatile String pendingFrontDefog;  // "on" / "off" from the Overview button
    private volatile boolean mobisAwake = true;
    private volatile boolean uiForeground;
    private final Object wakeLock = new Object();
    private final ComfortPolicy.SettingsSyncGuard syncGuard =
            new ComfortPolicy.SettingsSyncGuard();
    private ComfortConfig saveBase;   // guarded by syncGuard: the config the pending edits started from
    private boolean wakeSignaled;
    private Thread worker;
    private Thread saveWorker;
    private int welcomeAttempts;
    private int outOfParkWelcomeChecks;
    private int tempTimeoutRetries;
    private long lastEngineSleepGap = Long.MIN_VALUE;
    private int lastEngineMobisSleeping = -1;
    private boolean showingAccStandbyNote;

    private ComfortEngine(Context appContext) {
        this.appContext = appContext;
        this.seatCaps = loadCachedSeatCapabilities(appContext);
        this.tempUnit = loadCachedTempUnit(appContext);
        this.config = loadCachedConfig(appContext);
        this.reloadSettings = true;
    }

    /**
     * the owner's settings as last confirmed by the daemon, so a fresh app process starts from them and not from the
     * defaults (Follow outside temperature off); the defaults only when there is no copy yet (first run, or the app
     * data was wiped by a NEMESIS update)
     */
    private static ComfortConfig loadCachedConfig(Context ctx) {
        if (ctx == null) return ComfortConfig.defaults();
        try {
            String raw = ctx.getSharedPreferences(SETTINGS_PREFS, Context.MODE_PRIVATE).getString("settings", null);
            return raw == null ? ComfortConfig.defaults() : parseConfig(new JSONObject(raw));
        } catch (Throwable ignored) {
            return ComfortConfig.defaults();
        }
    }

    private void cacheConfig(JSONObject saved) {
        if (appContext == null || saved == null) return;
        try {
            appContext.getSharedPreferences(SETTINGS_PREFS, Context.MODE_PRIVATE).edit()
                    .putString("settings", saved.toString()).commit();
        } catch (Throwable ignored) {
        }
    }

    private static OccupantSignalProbe.SeatCapabilities loadCachedSeatCapabilities(Context ctx) {
        if (ctx == null) return OccupantSignalProbe.SeatCapabilities.UNKNOWN;
        try {
            SharedPreferences sp = ctx.getSharedPreferences(HW_PREFS, Context.MODE_PRIVATE);
            return new OccupantSignalProbe.SeatCapabilities(
                    sp.getInt("front_vent", -1),
                    sp.getInt("rear_left_heat", -1),
                    sp.getInt("rear_right_heat", -1));
        } catch (Throwable ignored) {
            return OccupantSignalProbe.SeatCapabilities.UNKNOWN;
        }
    }

    private static int loadCachedTempUnit(Context ctx) {
        if (ctx == null) return OccupantSignalProbe.TEMP_UNIT_UNKNOWN;
        try {
            SharedPreferences sp = ctx.getSharedPreferences(HW_PREFS, Context.MODE_PRIVATE);
            int u = sp.getInt("temp_unit", OccupantSignalProbe.TEMP_UNIT_UNKNOWN);
            return (u == OccupantSignalProbe.TEMP_UNIT_C || u == OccupantSignalProbe.TEMP_UNIT_F)
                    ? u
                    : OccupantSignalProbe.TEMP_UNIT_UNKNOWN;
        } catch (Throwable ignored) {
            return OccupantSignalProbe.TEMP_UNIT_UNKNOWN;
        }
    }

    private boolean isMetricUnits() {
        return tempUnit == OccupantSignalProbe.TEMP_UNIT_C;
    }

    private void updateSeatCapabilities(OccupantSignalProbe.SeatCapabilities live) {
        if (live == null) return;
        OccupantSignalProbe.SeatCapabilities prev = this.seatCaps;
        OccupantSignalProbe.SeatCapabilities next = prev.mergeKnown(live);
        if (!next.equals(prev)) {
            this.seatCaps = next;
            try {
                SharedPreferences sp = appContext.getSharedPreferences(HW_PREFS, Context.MODE_PRIVATE);
                sp.edit()
                        .putInt("front_vent", next.frontVent)
                        .putInt("rear_left_heat", next.rearLeftHeat)
                        .putInt("rear_right_heat", next.rearRightHeat)
                        .apply();
            } catch (Throwable ignored) {
            }
            Log.i(TAG, "[comfort-reloaded] detected seat hardware capabilities: " + next.summary());
        }
    }

    private void updateTempUnit(int liveUnit, Map<String, String> rawReadings) {
        int next = OccupantSignalProbe.TEMP_UNIT_UNKNOWN;
        if (liveUnit == OccupantSignalProbe.TEMP_UNIT_C || liveUnit == OccupantSignalProbe.TEMP_UNIT_F) {
            next = liveUnit;
        } else if (this.tempUnit == OccupantSignalProbe.TEMP_UNIT_UNKNOWN && rawReadings != null) {
            float f = ComfortPolicy.parseAmbientF(rawReadings.get("outside_temp_f"));
            float c = ComfortPolicy.parseAmbientC(rawReadings.get("outside_temp"));
            if (Float.isNaN(f) && !Float.isNaN(c)) {
                next = OccupantSignalProbe.TEMP_UNIT_C;
            }
        }
        if ((next == OccupantSignalProbe.TEMP_UNIT_C || next == OccupantSignalProbe.TEMP_UNIT_F)
                && next != this.tempUnit) {
            this.tempUnit = next;
            try {
                SharedPreferences sp = appContext.getSharedPreferences(HW_PREFS, Context.MODE_PRIVATE);
                sp.edit().putInt("temp_unit", next).apply();
            } catch (Throwable ignored) {
            }
            Log.i(TAG, "[comfort-reloaded] detected vehicle temperature unit: "
                    + (next == OccupantSignalProbe.TEMP_UNIT_C ? "C" : "F"));
        }
    }

    public synchronized void ensureStarted() {
        if (running && worker != null && worker.isAlive()) return;
        running = true;
        worker = new Thread("ComfortEngineLoop") {
            @Override
            public void run() {
                loop();
            }
        };
        worker.setDaemon(true);
        worker.start();
    }

    public synchronized void stop() {
        flushPendingSettingsSave();
        running = false;
        wakeWorker();
        if (worker != null) {
            worker.interrupt();
            worker = null;
        }
    }

    public void addListener(Listener l) {
        synchronized (listeners) {
            if (!listeners.contains(l)) listeners.add(l);
        }
        l.onStateUpdated(snapshot());
    }

    public void removeListener(Listener l) {
        synchronized (listeners) {
            listeners.remove(l);
        }
    }

    public long getConfigSeq() {
        return syncGuard.getConfigSeq();
    }

    public Snapshot snapshot() {
        ComfortConfig cfg;
        long seq;
        synchronized (syncGuard) {
            cfg = config;
            seq = syncGuard.getConfigSeq();
        }
        return new Snapshot(cfg, new LinkedHashMap<String, String>(lastReadings),
                lastPassengerPresence, lastCabinState, seatCaps,
                lastClimateStatus, lastWelcomeStatus, connected, isMetricUnits(), seq);
    }

    /**
     * Updates in-memory configuration immediately on UI edit and schedules a single
     * debounced {@code setting-set} write so rapid stepper taps never snap back or
     * spawn concurrent {@code Engine publish-state} Dalvik forks.
     */
    public void applyUserConfig(ComfortConfig next) {
        if (next == null) return;
        synchronized (syncGuard) {
            // what this edit was made from: the save writes only what differs from it into the saved file. Don't
            // cancel a pending settings read here: before the first one the UI may still show defaults
            if (saveBase == null) saveBase = this.config;
            this.config = next;
            syncGuard.onLocalEdit(next, SystemClock.elapsedRealtime());
            ensureSaveWorkerLocked();
            syncGuard.notifyAll();
        }
    }

    public void flushPendingSettingsSave() {
        synchronized (syncGuard) {
            if (!syncGuard.hasPendingOrInFlightSave()) {
                return;
            }
            syncGuard.requestImmediateFlush(SystemClock.elapsedRealtime());
            ensureSaveWorkerLocked();
            syncGuard.notifyAll();
        }
    }

    private void ensureSaveWorkerLocked() {
        if (saveWorker != null && saveWorker.isAlive()) {
            return;
        }
        saveWorker = new Thread("ComfortSettingsSaver") {
            @Override
            public void run() {
                runSaveLoop();
            }
        };
        saveWorker.setDaemon(true);
        saveWorker.start();
    }

    private void runSaveLoop() {
        while (true) {
            ComfortConfig toWrite;
            ComfortConfig base;
            synchronized (syncGuard) {
                long waitMs = syncGuard.msUntilNextSave(SystemClock.elapsedRealtime());
                if (waitMs < 0L) {
                    saveWorker = null;
                    return;
                }
                if (waitMs > 0L) {
                    try {
                        syncGuard.wait(waitMs);
                    } catch (InterruptedException ignored) {
                    }
                    continue;
                }
                toWrite = syncGuard.takeDueSave(SystemClock.elapsedRealtime());
                if (toWrite == null) {
                    continue;
                }
                base = saveBase == null ? toWrite : saveBase;
                saveBase = null;   // edits from now on are made from toWrite
            }

            try {
                for (int attempt = 0; attempt < 2; attempt++) {
                    try {
                        // only what the owner changed goes over the saved file: an edit made while the app still
                        // showed the defaults (just started, the daemon not answering yet) keeps the other settings
                        CarLink api = CarLink.connect().timeout(3000);
                        JSONObject payload = mergeEdit(api.settings(), base, toWrite);
                        api.saveSettings(payload);
                        cacheConfig(payload);
                        reloadSettings = true;   // show the merged result once nothing is pending
                        break;
                    } catch (Throwable err) {
                        if (attempt == 0 && syncGuard.msUntilNextSave(SystemClock.elapsedRealtime()) < 0L) {
                            sleepQuietly(300);
                        } else {
                            Log.w(TAG, "[comfort-reloaded] settings save failed: " + err);
                        }
                    }
                }
            } catch (Throwable err) {
                Log.w(TAG, "[comfort-reloaded] settings encode failed: " + err);
            } finally {
                synchronized (syncGuard) {
                    syncGuard.onSaveFinished(SystemClock.elapsedRealtime());
                }
            }
        }
    }

    public void setUiForeground(boolean foreground) {
        this.uiForeground = foreground;
        if (foreground) {
            mobisAwake = true;
            wakeWorker();
        }
    }

    public void onScreenOff() {
        mobisAwake = false;
        welcomeTracker.onScreenOff();
        welcomeAttempts = 0;
        outOfParkWelcomeChecks = 0;
        wakeWorker();
    }

    public void onScreenOn() {
        mobisAwake = true;
        welcomeTracker.onScreenOn(SystemClock.elapsedRealtime());
        welcomeAttempts = 0;
        outOfParkWelcomeChecks = 0;
        wakeWorker();
    }

    public void onVehiclePowerOff() {
        mobisAwake = false;
        resetClimateForBoot();
        welcomeTracker.onScreenOff();
        welcomeAttempts = 0;
        outOfParkWelcomeChecks = 0;
        wakeWorker();
    }

    private void resetClimateForBoot() {
        driveTracker.onPowerOff();
        boardingTracker.reset();
        follower.restart(SystemClock.elapsedRealtime());
        tempTimeoutRetries = 0;
        showingAccStandbyNote = false;
    }

    public void onSupervisorPing() {
        wakeWorker();
    }

    public void requestSettingsReload() {
        if (syncGuard.hasPendingOrInFlightSave()) {
            return;
        }
        reloadSettings = true;
        wakeWorker();
    }

    public void onExternalStateChanged() {
        if (syncGuard.isSettlingLocalSave(SystemClock.elapsedRealtime())) {
            return;
        }
        reloadSettings = true;
        wakeWorker();
    }

    public void triggerClimateNow() {
        forceClimateRun = true;
        wakeWorker();
    }

    /** the Overview's front-defrost and rear-window buttons: sent from the worker thread on its next tick */
    public void requestFrontDefog(boolean on) {
        pendingFrontDefog = on ? "on" : "off";
        wakeWorker();
    }

    public void requestRearDefog(boolean on) {
        pendingRearDefog = on ? "on" : "off";
        wakeWorker();
    }

    public void triggerWelcomeNow() {
        forceWelcomeRun = true;
        wakeWorker();
    }

    private boolean isDisplayOn() {
        try {
            PowerManager pm = (PowerManager) appContext.getSystemService(Context.POWER_SERVICE);
            return pm == null || pm.isScreenOn();
        } catch (Throwable ignored) {
            return true;
        }
    }

    private boolean isScreenInteractive(OccupantSignalProbe.CabinState cabin) {
        if (uiForeground) {
            return true;
        }
        if (cabin != null) {
            if (cabin.avAwake == 1) {
                return isDisplayOn();
            }
            if (cabin.avAwake == 0) {
                return false;
            }
        }
        return mobisAwake && isDisplayOn();
    }

    private OccupantSignalProbe.CabinState readMergedTelemetry(CarLink api) throws IOException {
        Map<String, String> raw = readVehicleReadings(api, READ_KEYS);
        OccupantSignalProbe.CabinState cabin = occupancyClient.queryCabinState();
        if (cabin == null) {
            cabin = OccupantSignalProbe.CabinState.UNAVAILABLE;
        }
        updateSeatCapabilities(cabin.seatCaps);
        updateTempUnit(cabin.tempUnit, raw);
        Map<String, String> merged = ComfortPolicy.mergeCabinFallback(raw, cabin);
        lastReadings = merged;
        lastCabinState = cabin;
        lastPassengerPresence = cabin.passenger;
        return cabin;
    }

    private void wakeWorker() {
        synchronized (wakeLock) {
            wakeSignaled = true;
            wakeLock.notifyAll();
        }
    }

    private void waitQuietly(long ms) {
        if (ms <= 0L) return;
        synchronized (wakeLock) {
            if (!wakeSignaled && running) {
                try {
                    wakeLock.wait(ms);
                } catch (InterruptedException ignored) {
                }
            }
            wakeSignaled = false;
        }
    }

    private void loop() {
        Log.i(TAG, "[comfort-reloaded] background coordinator started");
        boolean firstColdTick = true;
        while (running) {
            try {
                // Dormant standby: no daemon calls and no OEM Binder queries while screen is off / silent wake
                boolean darkStandby = !uiForeground
                        && !forceClimateRun
                        && !forceWelcomeRun
                        && !"1".equals(lastReadings.get("hv.ready"))
                        && (OPENLINK_BT_FILE.isFile() || (!mobisAwake && !isDisplayOn()));
                if (darkStandby) {
                    waitQuietly(15_000L);
                    continue;
                }

                // Honor the cold-boot AA/CarPlay connection runway unless the Comfort UI is open
                if (!uiForeground
                        && !forceClimateRun
                        && !forceWelcomeRun
                        && SystemClock.elapsedRealtime() < COLD_BOOT_UPTIME_GUARD_MS
                        && !ComfortPolicy.isProjectionTcpConnected()) {
                    waitQuietly(2000L);
                    continue;
                }

                long now = SystemClock.elapsedRealtime();
                long sleepGap = now - SystemClock.uptimeMillis();
                if (lastEngineSleepGap != Long.MIN_VALUE && sleepGap - lastEngineSleepGap >= 3000L) {
                    mobisAwake = isDisplayOn();
                    occupancyClient.notifyWake();
                    resetClimateForBoot();
                    welcomeAttempts = 0;
                    outOfParkWelcomeChecks = 0;
                }
                lastEngineSleepGap = sleepGap;

                driveTracker.onSuspendCheck(sleepGap);
                welcomeTracker.onSuspendCheck(sleepGap, now);

                if (firstColdTick) {
                    firstColdTick = false;
                    if (!forceWelcomeRun && occupancyClient.pingDaemon()) {
                        // WelcomeDaemon already owns cold-boot dismissal; skip a duplicate command
                        welcomeTracker.markDone();
                        lastWelcomeStatus = stamp("Dismissed on start (fast-path)");
                    }
                }

                if (seatCaps.frontVent == -1 || seatCaps.rearLeftHeat == -1 || seatCaps.rearRightHeat == -1
                        || tempUnit == OccupantSignalProbe.TEMP_UNIT_UNKNOWN) {
                    OccupantSignalProbe.CabinState earlyCabin = occupancyClient.queryCabinState();
                    if (earlyCabin != null) {
                        updateSeatCapabilities(earlyCabin.seatCaps);
                        updateTempUnit(earlyCabin.tempUnit, null);
                    }
                }

                CarLink api = CarLink.connect().timeout(5000);
                if (!connected) {
                    CarLink.Result who;
                    try {
                        who = api.call("whoami");
                    } catch (IOException e) {
                        connected = false;
                        notifyListeners();
                        waitQuietly(1500L);
                        continue;
                    }
                    String whoText = who.text == null ? "" : who.text.trim();
                    if (who.code != 0 || whoText.isEmpty()) {
                        // daemon busy (code 75) or refusing this uid for now: back off briefly without dropping state
                        waitQuietly(800L);
                        continue;
                    }
                    connected = true;
                }

                // while an edit is being saved the read waits (the save loop asks for it again when done), so the
                // first read after the app starts is never dropped
                if (reloadSettings && !syncGuard.hasPendingOrInFlightSave()) {
                    long seqBefore = syncGuard.getConfigSeq();
                    try {
                        JSONObject saved = api.settings();
                        ComfortConfig parsed = parseConfig(saved);
                        synchronized (syncGuard) {
                            if (syncGuard.canApplyDirectSettings(seqBefore)) {
                                config = parsed;
                                syncGuard.onExternalSettingsApplied();
                                cacheConfig(saved);
                            }
                            reloadSettings = false;
                        }
                    } catch (IOException e) {
                        Log.w(TAG, "[comfort-reloaded] settings read retry later: " + e);
                    }
                }

                // 1. Startup safety notice fallback dismissal (give WelcomeDaemon 600 ms head start on wake)
                int effectiveWelcomeDelay = Math.max(config.welcomeDelayMs, 600);
                if (forceWelcomeRun || (config.welcomeDismiss
                        && welcomeTracker.readyToDismiss(SystemClock.elapsedRealtime(), effectiveWelcomeDelay))) {
                    boolean manual = forceWelcomeRun;
                    forceWelcomeRun = false;
                    handleWelcome(api, manual);
                }

                String rearReq = pendingRearDefog;
                if (rearReq != null) {
                    pendingRearDefog = null;
                    runWindowCommand(api, "rear_defog", "Rear window heat", rearReq);
                }
                String frontReq = pendingFrontDefog;
                if (frontReq != null) {
                    pendingFrontDefog = null;
                    runWindowCommand(api, "front_defog", "Front defrost", frontReq);
                }

                OccupantSignalProbe.CabinState cabin;
                try {
                    cabin = readMergedTelemetry(api);
                } catch (IOException e) {
                    connected = false;
                    throw e;
                }
                Map<String, String> v = lastReadings;

                // AV-Off / black screen with ignition still ON (e.g. the AV button while driving) isn't power-off
                boolean carOn = "1".equals(v.get("hv.ready")) || cabin.ignOn == 1;
                if (cabin.mobisSleeping == 1) {
                    mobisAwake = false;
                    if (!carOn) {
                        resetClimateForBoot();
                        welcomeTracker.onScreenOff();
                        welcomeAttempts = 0;
                        outOfParkWelcomeChecks = 0;
                    }
                    lastEngineMobisSleeping = 1;
                } else if (cabin.mobisSleeping == 0) {
                    mobisAwake = true;
                    if (lastEngineMobisSleeping == 1) {
                        if (!carOn) {
                            resetClimateForBoot();
                        }
                        welcomeTracker.onScreenOn(SystemClock.elapsedRealtime());
                        welcomeAttempts = 0;
                        outOfParkWelcomeChecks = 0;
                    }
                    lastEngineMobisSleeping = 0;
                }

                OccupantSignalProbe.PassengerPresence presence = cabin.passenger;

                // 2. Cold/Warm auto-climate on EV Ready or plugged-in/Utility cabin session (or manual test button)
                boolean manualClimate = forceClimateRun;
                forceClimateRun = false;
                boolean interactive = isScreenInteractive(cabin);
                boolean startSession = driveTracker.shouldTrigger(v, interactive, cabin.ignOn);
                if (!driveTracker.isCompleted() && !startSession) {
                    boardingTracker.reset();
                }

                boolean runClimate = manualClimate || (config.climateEnabled && startSession);
                if (runClimate) {
                    showingAccStandbyNote = false;
                    runClimateSequence(api, manualClimate);
                }

                followTick(api, v, cabin, presence, interactive);
                if (!runClimate && !follower.isManual("passenger") && boardingTracker.shouldTriggerLateBoarding(
                        config, v, interactive, cabin.ignOn, presence)) {
                    runPassengerBoardingSequence(api, v, presence);
                } else if (!runClimate && config.climateEnabled
                        && !driveTracker.isCompleted()
                        && ComfortPolicy.isPluggedInAccStandby(v, interactive, cabin.ignOn)) {
                    String ambDisp = ComfortPolicy.formatAmbientDisplay(v, isMetricUnits());
                    String ambTag = ambDisp.isEmpty() ? "" : (" (" + ambDisp + ")");
                    String nextMsg = "Charging (ACC)" + ambTag
                            + " — press Start (no brake) for Ignition ON & heaters";
                    if (!showingAccStandbyNote || !lastClimateStatus.endsWith(nextMsg)) {
                        lastClimateStatus = stamp(nextMsg);
                        showingAccStandbyNote = true;
                    }
                } else if (showingAccStandbyNote && !driveTracker.isCompleted()) {
                    showingAccStandbyNote = false;
                    lastClimateStatus = "Waiting for vehicle start";
                }

                notifyListeners();
                long pollSleepMs = (config.welcomeDismiss && welcomeTracker.isPending())
                        ? 400L
                        : ((uiForeground || showingAccStandbyNote)
                                ? 1200L
                                : (driveTracker.isCompleted() ? 3500L : 2500L));
                waitQuietly(pollSleepMs);
            } catch (Throwable t) {
                Log.w(TAG, "[comfort-reloaded] loop error: " + t);
                notifyListeners();
                waitQuietly(1500L);
            }
        }
        Log.i(TAG, "[comfort-reloaded] background coordinator stopped");
    }

    private void handleWelcome(CarLink api, boolean manual) {
        try {
            String res = api.command("startup_notice", "dismiss");
            welcomeTracker.markDone();
            welcomeAttempts = 0;
            outOfParkWelcomeChecks = 0;
            lastWelcomeStatus = stamp("Dismissed (" + res + ")");
            Log.i(TAG, "[comfort-reloaded] startup_notice dismiss -> " + res);
        } catch (CarLink.CarLinkException e) {
            String msg = e.getMessage() == null ? "" : e.getMessage();
            if (msg.contains("once per start")) {
                welcomeTracker.markDone();
                welcomeAttempts = 0;
                outOfParkWelcomeChecks = 0;
                lastWelcomeStatus = stamp("Dismissed on start (fast-path)");
                Log.i(TAG, "[comfort-reloaded] startup_notice -> already dismissed by WelcomeDaemon");
            } else if ((msg.contains("isn't in P") || msg.contains("not in P")) && !manual) {
                Map<String, String> pCheck = lastReadings;
                try {
                    pCheck = api.vehicle("gear.park", "hv.ready");
                } catch (Throwable ignored) {}
                if (ComfortPolicy.isConfirmedOutOfPark(pCheck)) {
                    outOfParkWelcomeChecks++;
                    if (outOfParkWelcomeChecks >= 3) {
                        welcomeTracker.markDone();
                        welcomeAttempts = 0;
                        outOfParkWelcomeChecks = 0;
                        lastWelcomeStatus = stamp("Skipped (shifted out of Park)");
                        Log.i(TAG, "[comfort-reloaded] startup_notice -> " + msg);
                        return;
                    }
                } else {
                    outOfParkWelcomeChecks = 0;
                }
                welcomeAttempts++;
                if (welcomeAttempts >= 40) {
                    welcomeTracker.markDone();
                    welcomeAttempts = 0;
                    outOfParkWelcomeChecks = 0;
                    lastWelcomeStatus = stamp("Gave up waiting for Park: " + msg);
                } else {
                    lastWelcomeStatus = stamp("Waiting for Park signal (" + welcomeAttempts + ")...");
                }
            } else if (msg.contains("hasn't allowed")) {
                welcomeTracker.markDone();
                welcomeAttempts = 0;
                outOfParkWelcomeChecks = 0;
                lastWelcomeStatus = stamp(msg);
                Log.i(TAG, "[comfort-reloaded] startup_notice -> " + msg);
            } else {
                welcomeAttempts++;
                if (welcomeAttempts >= 40) {
                    welcomeTracker.markDone();
                    welcomeAttempts = 0;
                    outOfParkWelcomeChecks = 0;
                    lastWelcomeStatus = stamp("Gave up: " + msg);
                } else {
                    lastWelcomeStatus = stamp("Retrying (" + welcomeAttempts + "): " + msg);
                }
            }
        } catch (IOException e) {
            welcomeAttempts++;
            if (welcomeAttempts >= 20) {
                welcomeTracker.markDone();
                welcomeAttempts = 0;
                outOfParkWelcomeChecks = 0;
            }
            lastWelcomeStatus = stamp("Error: " + e.getMessage());
        }
    }

    private void runClimateSequence(CarLink api, boolean manual) throws IOException {
        if (!manual) {
            if (config.welcomeDismiss
                    && welcomeTracker.readyToDismiss(SystemClock.elapsedRealtime(), config.welcomeDelayMs)) {
                handleWelcome(api, false);
            }
            sleepQuietly(1500);   // let BCM/USM/VR settle after EV Ready / cabin power transition
        }
        // Wait up to 60 s for valid post-wake outside temperature (°C or °F) and BCM seat climate readiness
        // (bounded to 5 s when manually tapped in ACC standby so the UI responds promptly)
        Map<String, String> v = null;
        OccupantSignalProbe.CabinState cabin = lastCabinState;
        boolean hasTemp = false;
        long tempValidSince = 0L;
        int powerLostTicks = 0;
        boolean initialAccManual = manual
                && cabin.ignOn == 0
                && !"1".equals(lastReadings.get("hv.ready"))
                && !ComfortPolicy.isBcmSeatClimateReady(lastReadings);
        long deadline = SystemClock.elapsedRealtime() + (initialAccManual ? 5000L : 60000L);
        while (running && SystemClock.elapsedRealtime() < deadline) {
            if (config.welcomeDismiss
                    && welcomeTracker.readyToDismiss(SystemClock.elapsedRealtime(), config.welcomeDelayMs)) {
                handleWelcome(api, false);
            }
            try {
                cabin = readMergedTelemetry(api);
                v = lastReadings;
            } catch (IOException e) {
                Log.w(TAG, "[comfort-reloaded] vehicle read retry during climate wait: " + e);
                sleepQuietly(1200);
                continue;
            }
            if (!manual) {
                if ("0".equals(v.get("hv.ready"))
                        && !ComfortPolicy.isBcmSeatClimateReady(v)
                        && cabin.ignOn != 1) {
                    powerLostTicks++;
                    if (powerLostTicks >= 2) {
                        lastClimateStatus = stamp("Aborted (vehicle turned off)");
                        return;
                    }
                } else {
                    powerLostTicks = 0;
                }
            }
            hasTemp = !Float.isNaN(ComfortPolicy.readAmbientF(v));
            boolean inAccStandby = !"1".equals(v.get("hv.ready"))
                    && !ComfortPolicy.isBcmSeatClimateReady(v)
                    && cabin.ignOn == 0;
            if (manual && inAccStandby && (hasTemp || cabin.datcSentinel)) {
                String ambDisp = ComfortPolicy.formatAmbientDisplay(v, isMetricUnits());
                String ambTag = ambDisp.isEmpty() ? "" : (" (" + ambDisp + ")");
                lastClimateStatus = stamp("Ignition in ACC" + ambTag
                        + " — press Start (no brake) for Ignition ON & heaters");
                return;
            }
            if (hasTemp) {
                if (tempValidSince == 0L) {
                    tempValidSince = SystemClock.elapsedRealtime();
                }
                if (manual
                        || ComfortPolicy.isBcmSeatClimateReady(v)
                        || SystemClock.elapsedRealtime() - tempValidSince >= 10000L) {
                    break;
                }
                lastClimateStatus = stamp("Waiting for seat climate controller...");
                notifyListeners();
                sleepQuietly(1000);
                continue;
            }
            lastClimateStatus = stamp("Waiting for valid outside temperature...");
            notifyListeners();
            sleepQuietly(1500);
        }

        if (manual
                && v != null
                && !"1".equals(v.get("hv.ready"))
                && !ComfortPolicy.isBcmSeatClimateReady(v)
                && cabin.ignOn == 0) {
            String ambDisp = ComfortPolicy.formatAmbientDisplay(v, isMetricUnits());
            String ambTag = ambDisp.isEmpty() ? "" : (" (" + ambDisp + ")");
            lastClimateStatus = stamp("Ignition in ACC" + ambTag
                    + " — press Start (no brake) for Ignition ON & heaters");
            return;
        }

        if (!hasTemp || v == null) {
            if (manual) {
                lastClimateStatus = stamp("Outside temperature unavailable (check Ignition ON)");
                return;
            }
            if (tempTimeoutRetries < 2) {
                tempTimeoutRetries++;
                lastClimateStatus = stamp("Outside temperature delayed (retry " + tempTimeoutRetries + "/2)...");
                Log.w(TAG, "[comfort-reloaded] outside temperature unavailable after 60 s; will retry ("
                        + tempTimeoutRetries + "/2)");
                return;
            }
            driveTracker.markCompleted();
            lastClimateStatus = stamp("Skipped (outside temperature unavailable)");
            Log.w(TAG, "[comfort-reloaded] outside temperature unavailable; skipping climate for this session");
            return;
        }

        OccupantSignalProbe.PassengerPresence presence = cabin.passenger;
        if (!manual
                && config.passengerAutoDetect
                && !ComfortConfig.POLICY_OFF.equals(config.passengerPolicy)
                && !presence.available) {
            for (int i = 0; i < 5 && running && !presence.available; i++) {
                sleepQuietly(500);
                OccupantSignalProbe.CabinState refreshed = occupancyClient.queryCabinState();
                if (refreshed != null) {
                    cabin = refreshed;
                    updateSeatCapabilities(cabin.seatCaps);
                    updateTempUnit(cabin.tempUnit, null);
                    presence = cabin.passenger;
                }
            }
        }
        lastCabinState = cabin;
        lastPassengerPresence = presence;

        tempTimeoutRetries = 0;
        ComfortPolicy.Plan plan = ComfortPolicy.evaluateClimate(
                config, v, presence, seatCaps, isMetricUnits());
        if (!manual) plan = follower.automaticPlan(plan);
        String ambient = ComfortPolicy.formatAmbientDisplay(v, isMetricUnits());
        if (plan.actions.isEmpty()) {
            driveTracker.markCompleted();
            boardingTracker.onSessionClimateEvaluated(config, presence);
            lastClimateStatus = stamp(plan.summary);
            note(api, "start climate at " + ambient + ": " + plan.summary);
            return;
        }

        boolean appliedAll = executeActionsWithRetry(api, plan.actions);
        follower.onComfortApplied(SystemClock.elapsedRealtime(), appliedAll ? lastReadings : null, seatCaps);
        driveTracker.markCompleted();
        boardingTracker.onSessionClimateEvaluated(config, presence);
        lastClimateStatus = stamp(plan.summary + (appliedAll ? "" : " (partial)"));
        note(api, "start climate at " + ambient + ": " + plan.summary + (appliedAll ? "" : " (partial)"));
        if (config.toastOnApply) {
            CarLink.toast(appContext, "Comfort Reloaded: " + plan.summary);
        }
    }

    /**
     * the Overview's front-defrost and rear-window buttons: switch it and report what the car did (it only switches
     * with the car on). cmd is the daemon command and the reading's name ("rear_defog", "front_defog").
     */
    private void runWindowCommand(CarLink api, String cmd, String label, String onOff) {
        boolean on = "on".equals(onOff);
        OccupantSignalProbe.CabinState cabin = lastCabinState;
        boolean carOn = "1".equals(lastReadings.get("hv.ready")) || (cabin != null && cabin.ignOn == 1);
        String result;
        if (on && !carOn) {
            // the car takes the command but does nothing with the ignition off (seen on the Sportage PHEV)
            result = label + " needs the car on (Ignition ON or EV Ready)";
        } else {
            try {
                api.command(cmd, onOff);
                sleepQuietly(700);   // the car answers within ~50 ms; give the push / climate state time to follow
                readMergedTelemetry(api);
                String now = lastReadings.get(cmd);
                result = (on ? "1".equals(now) : "0".equals(now))
                        ? label + " " + onOff
                        : label + " " + onOff + " sent, the car hasn't confirmed it";
            } catch (IOException e) {
                String m = e.getMessage() == null ? String.valueOf(e) : e.getMessage();
                result = label + " " + onOff + " failed: " + m;
            }
        }
        lastClimateStatus = stamp(result);
        note(api, "by hand: " + result);
        notifyListeners();
    }

    private void runPassengerBoardingSequence(
            CarLink api,
            Map<String, String> v,
            OccupantSignalProbe.PassengerPresence presence) throws IOException {
        if (Float.isNaN(ComfortPolicy.readAmbientF(v))) {
            return;
        }
        ComfortPolicy.Plan plan = ComfortPolicy.evaluatePassengerBoarding(
                config, v, presence, seatCaps, isMetricUnits());
        boardingTracker.markBoardingHandled();
        if (plan.actions.isEmpty()) {
            Log.i(TAG, "[comfort-reloaded] " + plan.summary);
            return;
        }
        boolean appliedAll = executeActionsWithRetry(api, plan.actions);
        follower.onComfortApplied(SystemClock.elapsedRealtime(), appliedAll ? lastReadings : null, seatCaps);
        lastClimateStatus = stamp(plan.summary + (appliedAll ? "" : " (partial)"));
        Log.i(TAG, "[comfort-reloaded] " + lastClimateStatus);
        if (config.toastOnApply) {
            CarLink.toast(appContext, "Comfort Reloaded: " + plan.summary);
        }
    }

    private void followTick(CarLink api, Map<String, String> v, OccupantSignalProbe.CabinState cabin,
            OccupantSignalProbe.PassengerPresence presence, boolean interactive) {
        boolean session = ComfortPolicy.isActiveClimateSession(v, interactive, cabin.ignOn);
        noteDriveSignals(api, v, cabin, session);
        String state = !config.followTemp ? "off"
                : !config.climateEnabled ? "off (auto climate is off)"
                : !session ? "paused (no drive)"
                : !driveTracker.isCompleted() ? "waiting for the start-of-drive climate"
                : "on";
        if (!state.equals(lastFollowState)) {
            lastFollowState = state;
            note(api, "follow outside temperature: " + state);
        }
        if (!config.climateEnabled || !session || !driveTracker.isCompleted()) {
            follower.reset();
            return;
        }
        long now = SystemClock.elapsedRealtime();
        boolean metric = isMetricUnits();
        float t = metric ? ComfortPolicy.readAmbientC(v) : ComfortPolicy.readAmbientF(v);
        TempFollower.Result r = follower.tick(config, v, t, metric, presence, seatCaps, now);
        if (r.type == TempFollower.MANUAL && config.followTemp) {
            String msg = "Auto climate paused for " + TempFollower.controlName(r.control) + " until the head unit restarts";
            lastClimateStatus = stamp(msg);
            Log.i(TAG, "[comfort] " + msg);
            if (config.toastOnApply) CarLink.toast(appContext, "Comfort Reloaded: " + msg);
        } else if (r.type == TempFollower.APPLY) {
            note(api, "follow: " + r.summary);
            boolean ok = executeFollowActions(api, r);
            follower.onComfortApplied(SystemClock.elapsedRealtime());
            lastClimateStatus = stamp(r.summary + (ok ? "" : " (partial)"));
            Log.i(TAG, "[comfort] follow: " + lastClimateStatus);
            if (config.toastOnApply) CarLink.toast(appContext, "Comfort Reloaded: " + r.summary);
        }
        String ev = follower.takeEvent();
        if (ev != null) note(api, "follow: " + ev);
    }

    private String lastFollowState = "";
    private final String[] driveSignals = { "", "" };   // logged, seen once
    private final String[] notedTemp = { "", "" };

    /**
     * a line in comfortd.log when the drive signals or the outside temperature (0.5° steps) change and hold for
     * two polls (a one-poll blip of a reading isn't logged)
     */
    private void noteDriveSignals(CarLink api, Map<String, String> v, OccupantSignalProbe.CabinState cabin,
            boolean session) {
        String signals = "hv.ready=" + v.get("hv.ready") + " gear.park=" + v.get("gear.park") + " ign=" + cabin.ignOn
                + " drive=" + (session ? "yes" : "no");
        if (changedAndHeld(driveSignals, signals)) note(api, "car: " + signals);
        if (!session) return;
        boolean metric = isMetricUnits();
        float t = metric ? ComfortPolicy.readAmbientC(v) : ComfortPolicy.readAmbientF(v);
        if (Float.isNaN(t)) return;
        String temp = metric ? ComfortPolicy.formatTenths(Math.round(t * 2f) / 2f) + "°C" : Math.round(t) + "°F";
        if (changedAndHeld(notedTemp, temp)) note(api, "outside " + temp);
    }

    /** {logged, seenOnce}: true (and remembered) when {@code now} differs from what was logged two polls running */
    static boolean changedAndHeld(String[] state, String now) {
        if (now.equals(state[0])) {
            state[1] = "";
            return false;
        }
        if (now.equals(state[1])) {
            state[0] = now;
            state[1] = "";
            return true;
        }
        state[1] = now;
        return false;
    }

    /** logcat, and comfortd.log through the daemon (best effort: never fails the caller) */
    private void note(CarLink api, String msg) {
        Log.i(TAG, "[comfort] " + msg);
        try {
            api.call("note", msg);
        } catch (Throwable ignored) {
        }
    }

    /**
     * one try per change (two-level rear seats get Low for Medium); a change that failed for a passing reason
     * (daemon restarting, car busy) is tried again at the next follow step
     */
    private boolean executeFollowActions(CarLink api, TempFollower.Result r) {
        boolean all = true;
        for (int i = 0; i < r.actions.size(); i++) {
            ComfortPolicy.Action a = r.actions.get(i);
            String failure = null;
            try {
                api.command(a.command, a.args());
            } catch (CarLink.CarLinkException e) {
                String msg = e.getMessage() == null ? "" : e.getMessage();
                if (msg.contains("two levels") && "medium".equals(a.level)) {
                    try {
                        api.command(a.command, a.target, ComfortPolicy.fallbackTwoStep(a.level));
                        follower.onTwoStepFallback(a.target);
                        continue;
                    } catch (IOException e2) {
                        msg = String.valueOf(e2.getMessage());
                    }
                }
                failure = msg;
            } catch (IOException e) {
                failure = String.valueOf(e);
            }
            if (failure == null) continue;
            all = false;
            Log.w(TAG, "[comfort] follow " + a + ": " + failure);
            note(api, "follow: " + a + " failed: " + failure);
            if (!ComfortPolicy.isPermanentCommandRefusal(failure)) follower.onStepFailed(r.keys.get(i));
        }
        return all;
    }

    private boolean executeActionsWithRetry(CarLink api, List<ComfortPolicy.Action> actions) throws IOException {
        List<ComfortPolicy.Action> pending = new ArrayList<ComfortPolicy.Action>(actions);
        boolean hadPermanentRefusal = false;
        for (int attempt = 0; attempt < 6 && !pending.isEmpty() && running; ) {
            if (config.welcomeDismiss
                    && welcomeTracker.readyToDismiss(SystemClock.elapsedRealtime(), config.welcomeDelayMs)) {
                handleWelcome(api, false);
            }
            List<ComfortPolicy.Action> candidates = new ArrayList<ComfortPolicy.Action>();
            for (ComfortPolicy.Action act : pending) {
                ComfortPolicy.Action actual = act;
                try {
                    api.command(act.command, act.args());
                    candidates.add(actual);
                } catch (CarLink.CarLinkException e) {
                    String msg = e.getMessage() == null ? "" : e.getMessage();
                    if (msg.contains("two levels") && "medium".equals(act.level)) {
                        actual = new ComfortPolicy.Action(
                                act.command, act.target, ComfortPolicy.fallbackTwoStep(act.level));
                        try {
                            api.command(actual.command, actual.args());
                            candidates.add(actual);
                        } catch (CarLink.CarLinkException e2) {
                            String msg2 = e2.getMessage() == null ? "" : e2.getMessage();
                            if (ComfortPolicy.isPermanentCommandRefusal(msg2)) {
                                hadPermanentRefusal = true;
                            } else {
                                candidates.add(actual);
                            }
                            Log.w(TAG, "[comfort-reloaded] two-step fallback (" + actual + "): " + msg2);
                        } catch (IOException e2) {
                            candidates.add(actual);
                            Log.w(TAG, "[comfort-reloaded] two-step fallback I/O (" + actual + "): " + e2);
                        }
                    } else if (ComfortPolicy.isPermanentCommandRefusal(msg)) {
                        hadPermanentRefusal = true;
                        Log.w(TAG, "[comfort-reloaded] permanent command refusal (" + act + "): " + msg);
                    } else {
                        candidates.add(actual);
                        Log.w(TAG, "[comfort-reloaded] transient command failure (" + act + ", attempt "
                                + (attempt + 1) + "): " + msg);
                    }
                } catch (IOException e) {
                    candidates.add(actual);
                    Log.w(TAG, "[comfort-reloaded] command I/O error (" + act + ", attempt "
                            + (attempt + 1) + "): " + e);
                }
                sleepQuietly(250);
            }

            if (candidates.isEmpty()) {
                return false;
            }

            attempt++;
            sleepQuietly(2000);   // let BCM/VR report the new state before verifying

            try {
                readMergedTelemetry(api);
                Map<String, String> check = lastReadings;
                List<ComfortPolicy.Action> retry = new ArrayList<ComfortPolicy.Action>();
                for (ComfortPolicy.Action act : candidates) {
                    if (!ComfortPolicy.isActionConfirmed(act, check)) {
                        retry.add(act);
                    }
                }
                pending = retry;
            } catch (IOException e) {
                Log.w(TAG, "[comfort-reloaded] verification read failed: " + e);
                pending = candidates;
            }
        }
        return pending.isEmpty() && !hadPermanentRefusal;
    }

    public static ComfortConfig parseConfig(JSONObject j) {
        ComfortConfig d = ComfortConfig.defaults();
        if (j == null) return d;
        boolean welcomeDismiss = j.optBoolean("welcome_dismiss", d.welcomeDismiss);
        int welcomeDelayMs = j.optInt("welcome_delay_ms", d.welcomeDelayMs);
        boolean climateEnabled = j.optBoolean("climate_enabled", d.climateEnabled);
        int heatHighF = j.optInt("heat_high_f", d.heatHighF);
        int heatMedF = j.optInt("heat_med_f", d.heatMedF);
        int heatLowF = j.optInt("heat_low_f", d.heatLowF);
        boolean wheelEnabled = j.optBoolean("wheel_enabled", d.wheelEnabled);
        int wheelF = j.optInt("wheel_f", d.wheelF);
        String passengerPolicy = j.optString("passenger_policy", d.passengerPolicy);
        boolean passengerAutoDetect = j.optBoolean("passenger_auto_detect", d.passengerAutoDetect);
        String rearLeftPolicy = j.optString("rear_left_policy", d.rearLeftPolicy);
        String rearRightPolicy = j.optString("rear_right_policy", d.rearRightPolicy);
        boolean ventEnabled = j.optBoolean("vent_enabled", d.ventEnabled);
        int ventLowF = j.optInt("vent_low_f", d.ventLowF);
        int ventMedF = j.optInt("vent_med_f", d.ventMedF);
        int ventHighF = j.optInt("vent_high_f", d.ventHighF);
        boolean toastOnApply = j.optBoolean("toast_on_apply", d.toastOnApply);
        boolean followTemp = j.optBoolean("climate_follow_temp", d.followTemp);
        boolean rightHandDrive = j.optBoolean("right_hand_drive", d.rightHandDrive);
        return parseBase(j, d, welcomeDismiss, welcomeDelayMs, climateEnabled, heatHighF, heatMedF, heatLowF,
                wheelEnabled, wheelF, passengerPolicy, passengerAutoDetect, rearLeftPolicy, rearRightPolicy,
                ventEnabled, ventLowF, ventMedF, ventHighF, toastOnApply, followTemp, rightHandDrive)
                .withRearDefog(j.optBoolean("rear_defog_enabled", d.rearDefogEnabled),
                        j.optInt("rear_defog_f", d.rearDefogF),
                        j.optInt("rear_defog_c", j.has("rear_defog_f")
                                ? ComfortConfig.fToC(j.optInt("rear_defog_f", d.rearDefogF)) : d.rearDefogC))
                .withFrontDefog(j.optBoolean("front_defog_enabled", d.frontDefogEnabled),
                        j.optInt("front_defog_f", d.frontDefogF),
                        j.optInt("front_defog_c", j.has("front_defog_f")
                                ? ComfortConfig.fToC(j.optInt("front_defog_f", d.frontDefogF)) : d.frontDefogC))
                .withCloseWindowsOnOff(j.optBoolean(CarSettings.KEY_CLOSE_WINDOWS, d.closeWindowsOnOff));
    }

    private static ComfortConfig parseBase(JSONObject j, ComfortConfig d, boolean welcomeDismiss, int welcomeDelayMs,
            boolean climateEnabled, int heatHighF, int heatMedF, int heatLowF, boolean wheelEnabled, int wheelF,
            String passengerPolicy, boolean passengerAutoDetect, String rearLeftPolicy, String rearRightPolicy,
            boolean ventEnabled, int ventLowF, int ventMedF, int ventHighF, boolean toastOnApply,
            boolean followTemp, boolean rightHandDrive) {
        if (j.has("heat_high_c")) {
            return new ComfortConfig(
                    welcomeDismiss, welcomeDelayMs,
                    climateEnabled, heatHighF, heatMedF, heatLowF,
                    wheelEnabled, wheelF,
                    passengerPolicy, passengerAutoDetect,
                    rearLeftPolicy, rearRightPolicy,
                    ventEnabled, ventLowF, ventMedF, ventHighF,
                    toastOnApply,
                    j.optInt("heat_high_c", ComfortConfig.fToC(heatHighF)),
                    j.optInt("heat_med_c", ComfortConfig.fToC(heatMedF)),
                    j.optInt("heat_low_c", ComfortConfig.fToC(heatLowF)),
                    j.optInt("wheel_c", ComfortConfig.fToC(wheelF)),
                    j.optInt("vent_low_c", ComfortConfig.fToC(ventLowF)),
                    j.optInt("vent_med_c", ComfortConfig.fToC(ventMedF)),
                    j.optInt("vent_high_c", ComfortConfig.fToC(ventHighF)),
                    followTemp, rightHandDrive);
        }
        return new ComfortConfig(
                welcomeDismiss, welcomeDelayMs,
                climateEnabled, heatHighF, heatMedF, heatLowF,
                wheelEnabled, wheelF,
                passengerPolicy, passengerAutoDetect,
                rearLeftPolicy, rearRightPolicy,
                ventEnabled, ventLowF, ventMedF, ventHighF,
                toastOnApply).withFollowTemp(followTemp).withRightHandDrive(rightHandDrive);
    }

    /**
     * what to save for an edit: the daemon's saved values with only the keys where {@code next} differs from
     * {@code base} (the config the edit was made from). So an edit made while the app still had the defaults
     * (it had just started and couldn't read the settings yet) never writes them over the owner's other settings.
     */
    static JSONObject mergeEdit(JSONObject saved, ComfortConfig base, ComfortConfig next) throws JSONException {
        JSONObject out = new JSONObject(saved == null ? "{}" : saved.toString());
        JSONObject from = toJson(base);
        JSONObject to = toJson(next);
        java.util.Iterator<?> keys = to.keys();
        while (keys.hasNext()) {
            String k = (String) keys.next();
            Object v = to.get(k);
            if (!v.equals(from.opt(k))) out.put(k, v);
        }
        return out;
    }

    public static JSONObject toJson(ComfortConfig c) throws JSONException {
        JSONObject j = new JSONObject();
        j.put("welcome_dismiss", c.welcomeDismiss);
        j.put("welcome_delay_ms", c.welcomeDelayMs);
        j.put("climate_enabled", c.climateEnabled);
        j.put("heat_high_f", c.heatHighF);
        j.put("heat_med_f", c.heatMedF);
        j.put("heat_low_f", c.heatLowF);
        j.put("wheel_enabled", c.wheelEnabled);
        j.put("wheel_f", c.wheelF);
        j.put("passenger_policy", c.passengerPolicy);
        j.put("passenger_auto_detect", c.passengerAutoDetect);
        j.put("rear_left_policy", c.rearLeftPolicy);
        j.put("rear_right_policy", c.rearRightPolicy);
        j.put("vent_enabled", c.ventEnabled);
        j.put("vent_low_f", c.ventLowF);
        j.put("vent_med_f", c.ventMedF);
        j.put("vent_high_f", c.ventHighF);
        j.put("toast_on_apply", c.toastOnApply);
        j.put("climate_follow_temp", c.followTemp);
        j.put("right_hand_drive", c.rightHandDrive);
        j.put("heat_high_c", c.heatHighC);
        j.put("heat_med_c", c.heatMedC);
        j.put("heat_low_c", c.heatLowC);
        j.put("wheel_c", c.wheelC);
        j.put("vent_low_c", c.ventLowC);
        j.put("vent_med_c", c.ventMedC);
        j.put("vent_high_c", c.ventHighC);
        j.put("rear_defog_enabled", c.rearDefogEnabled);
        j.put("rear_defog_f", c.rearDefogF);
        j.put("rear_defog_c", c.rearDefogC);
        j.put("front_defog_enabled", c.frontDefogEnabled);
        j.put("front_defog_f", c.frontDefogF);
        j.put("front_defog_c", c.frontDefogC);
        j.put(CarSettings.KEY_CLOSE_WINDOWS, c.closeWindowsOnOff);
        return j;
    }

    private void notifyListeners() {
        Snapshot s = snapshot();
        List<Listener> copy;
        synchronized (listeners) {
            copy = new ArrayList<Listener>(listeners);
        }
        for (Listener l : copy) {
            try {
                l.onStateUpdated(s);
            } catch (Throwable ignored) {}
        }
    }

    private static String stamp(String msg) {
        String t = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
        return "[" + t + "] " + msg;
    }

    private static void sleepQuietly(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {}
    }
}
