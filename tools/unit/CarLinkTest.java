package io.github.kombatant.comfortreloaded;

import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Host tests for the daemon backend: CarCommands guards (against a fake car), the CarLink
 * wire format, CarSettings storage, and CarLinkServer.dispatch with the real GenFiveCar on a machine
 * that has no car services (every reading must come back "-", every command "failed:", never a crash).
 */
public final class CarLinkTest {
    private static int failures;

    private static void check(String name, Object want, Object got) {
        boolean ok = want == null ? got == null : want.equals(got);
        System.out.println((ok ? "ok    " : "FAIL  ") + name + (ok ? "" : "  want=<" + want + "> got=<" + got + ">"));
        if (!ok) failures++;
    }

    private static void contains(String name, String needle, String got) {
        boolean ok = got != null && got.contains(needle);
        System.out.println((ok ? "ok    " : "FAIL  ") + name + (ok ? "" : "  want contains <" + needle + "> got=<" + got + ">"));
        if (!ok) failures++;
    }

    static final class FakeCar implements CarCommands.Car {
        boolean park = true, allowed = true, throwNotice;
        int rearOption = 1, frontOption = 6;
        final List<String> sent = new ArrayList<String>();

        public boolean park() { return park; }
        public int seatOption(String seat) { return seat.startsWith("rear") ? rearOption : frontOption; }
        public void seatStep(String seat, int step) { sent.add(seat + "=" + step); }
        public void wheelHeat(int on) { sent.add("wheel=" + on); }
        public void rearDefog(int on) { sent.add("rear=" + on); }
        public void frontDefog(int on) { sent.add("front=" + on); }
        public void closeWindow(String side) { sent.add("window=" + side); }
        public void hideStartupNotice() throws Exception {
            if (throwNotice) throw new IllegalStateException("factory service down");
            sent.add("notice");
        }
        public boolean noticeAllowed() { return allowed; }
        public void log(String line) {}
    }

    private static String run(CarCommands c, String cmd, String... args) {
        return c.run(cmd, args);
    }

    public static void main(String[] args) throws Exception {
        // ---- seat & wheel guards: the car's steps (2 off, 3-5 vent, 6-8 heat) ----
        FakeCar car = new FakeCar();
        CarCommands c = new CarCommands(car);
        check("seat_heat driver low -> ok", "ok driver seat heat low", run(c, "seat_heat", "driver", "low"));
        check("seat_heat driver low -> step 6", "driver=6", car.sent.get(car.sent.size() - 1));
        run(c, "seat_heat", "driver", "high");
        check("seat_heat driver high -> step 8", "driver=8", car.sent.get(car.sent.size() - 1));
        run(c, "seat_heat", "passenger", "medium");
        check("seat_heat passenger medium -> step 7", "passenger=7", car.sent.get(car.sent.size() - 1));
        run(c, "seat_heat", "driver", "off");
        check("seat off -> step 2", "driver=2", car.sent.get(car.sent.size() - 1));
        run(c, "seat_vent", "driver", "low");
        check("seat_vent driver low -> step 3", "driver=3", car.sent.get(car.sent.size() - 1));
        run(c, "seat_vent", "passenger", "high");
        check("seat_vent passenger high -> step 5", "passenger=5", car.sent.get(car.sent.size() - 1));
        contains("rear seat medium on a two-level seat refused (engine retries with high)", "two levels",
                run(c, "seat_heat", "rear_left", "medium"));
        run(c, "seat_heat", "rear_right", "high");
        check("rear two-level high -> step 8", "rear_right=8", car.sent.get(car.sent.size() - 1));
        contains("rear ventilation refused as permanent", "no ventilation", run(c, "seat_vent", "rear_left", "low"));
        check("ComfortPolicy treats rear vent refusal as permanent", true,
                ComfortPolicy.isPermanentCommandRefusal(run(c, "seat_vent", "rear_left", "low")));
        contains("bad seat refused", "refused:", run(c, "seat_heat", "trunk", "low"));
        contains("bad level refused", "refused:", run(c, "seat_heat", "driver", "max"));
        check("wheel on", "ok wheel heat on", run(c, "wheel_heat", "on"));
        check("wheel on -> 1", "wheel=1", car.sent.get(car.sent.size() - 1));
        run(c, "wheel_heat", "off");
        check("wheel off -> 0", "wheel=0", car.sent.get(car.sent.size() - 1));
        check("rear window on", "ok rear window heat on", run(c, "rear_defog", "on"));
        check("rear window on -> 1", "rear=1", car.sent.get(car.sent.size() - 1));
        run(c, "rear_defog", "off");
        check("rear window off -> 0", "rear=0", car.sent.get(car.sent.size() - 1));
        contains("rear window bad arg refused", "refused: rear_defog on|off", run(c, "rear_defog", "toggle"));
        check("front defrost on", "ok front defrost on", run(c, "front_defog", "on"));
        check("front defrost on -> 1", "front=1", car.sent.get(car.sent.size() - 1));
        run(c, "front_defog", "off");
        check("front defrost off -> 0", "front=0", car.sent.get(car.sent.size() - 1));
        contains("front defrost bad arg refused", "refused: front_defog on|off", run(c, "front_defog", "max"));
        check("close driver window", "ok driver window closing", run(c, "window_close", "driver"));
        check("close driver window -> driver", "window=driver", car.sent.get(car.sent.size() - 1));
        run(c, "window_close", "passenger");
        check("close passenger window -> passenger", "window=passenger", car.sent.get(car.sent.size() - 1));
        int sentBefore = car.sent.size();
        contains("rear windows can't be closed", "refused: window_close driver|passenger", run(c, "window_close", "rear_left"));
        contains("no open command", "refused: window_close driver|passenger", run(c, "window_close", "open"));
        check("refused window commands send nothing", sentBefore, car.sent.size());
        check("front defrost reading: 1 on, 0 off, -1 unknown", "1 0 null",
                GenFiveCar.onOffText(1) + " " + GenFiveCar.onOffText(0) + " " + GenFiveCar.onOffText(-1));
        contains("unknown command refused as permanent", "unknown command", run(c, "charge_door", "open"));

        // ---- startup notice: owner switch, Park, once per start ----
        car.allowed = false;
        contains("notice refused while the owner's switch is off", "hasn't allowed", run(c, "startup_notice", "dismiss"));
        car.allowed = true;
        car.park = false;
        contains("notice refused outside Park", "isn't in P", run(c, "startup_notice", "dismiss"));
        car.park = true;
        check("notice dismissed in Park", "ok startup notice dismissed", run(c, "startup_notice", "dismiss"));
        contains("second dismiss: once per start", "once per start", run(c, "startup_notice", "dismiss"));
        c.onNewSession();
        check("after a wake it can dismiss again", "ok startup notice dismissed", run(c, "startup_notice", "dismiss"));
        c.onNewSession();
        car.throwNotice = true;
        contains("a failing factory call is reported, not thrown", "failed:", run(c, "startup_notice", "dismiss"));
        car.throwNotice = false;
        check("... and doesn't use up the start", "ok startup notice dismissed", run(c, "startup_notice", "dismiss"));
        contains("startup_notice with a wrong argument refused", "refused:", run(c, "startup_notice", "show"));

        // ---- wire format ----
        byte[] req = CarLink.encodeRequest(new String[] { "vehicle-do", "seat_heat", "driver", "low" });
        String[] back = CarLink.decodeRequest(new ByteArrayInputStream(req));
        check("request round trip", "vehicle-do|seat_heat|driver|low", join(back));
        byte[] bad = req.clone();
        bad[0] = 'X';
        check("bad magic rejected", null, CarLink.decodeRequest(new ByteArrayInputStream(bad)));
        check("zero args rejected", null, CarLink.decodeRequest(new ByteArrayInputStream(CarLink.encodeRequest(new String[0]))));
        ByteArrayOutputStream rep = new ByteArrayOutputStream();
        CarLink.writeReply(rep, 1, "refused: the car isn't in P °");
        CarLink.Result r = CarLink.readReply(new ByteArrayInputStream(rep.toByteArray()));
        check("reply code", 1, r.code);
        check("reply text (UTF-8)", "refused: the car isn't in P °", r.text);
        rep.reset();
        CarLink.writeReply(rep, 0, "");
        r = CarLink.readReply(new ByteArrayInputStream(rep.toByteArray()));
        check("empty ok reply", "0:", r.code + ":" + r.text);
        try {
            CarLink.ok(r);
            CarLink.Result refused = new CarLink.Result();
            refused.code = 1;
            refused.text = "refused: this seat has two levels (low, high)\n";
            CarLink.ok(refused);
            check("ok() throws on refusal", "threw", "returned");
        } catch (CarLink.CarLinkException e) {
            check("ok() throws CarLinkException with the daemon's text", "refused: this seat has two levels (low, high)", e.getMessage());
        }

        // ---- settings ----
        File dir = new File(System.getProperty("java.io.tmpdir"), "carlink-test-" + System.nanoTime());
        File f = new File(new File(dir, "sub"), "settings.json");
        CarSettings s = new CarSettings(f);
        check("no file: empty settings", "{}", s.get().toString());
        check("startup notice off by default", false, s.welcomeDismiss());
        check("default delay", 800, s.welcomeDelayMs());
        check("close windows on by default", true, s.closeWindowsOnOff());
        s.save(new JSONObject("{\"welcome_dismiss\":true,\"welcome_delay_ms\":99999,\"heat_low_f\":48}"));
        check("save creates the folder and file", true, f.isFile());
        check("tmp file gone after save", false, new File(f.getPath() + ".tmp").exists());
        CarSettings s2 = new CarSettings(f);
        check("saved owner switch read back", true, s2.welcomeDismiss());
        check("delay clamped to 10 s", 10000, s2.welcomeDelayMs());
        check("other keys kept", 48, s2.get().optInt("heat_low_f"));
        check("parseConfig sees saved threshold", 48, ComfortEngine.parseConfig(s2.get()).heatLowF);
        check("ComfortConfig default: notice off", false, ComfortConfig.defaults().welcomeDismiss);
        check("ComfortConfig default: close windows on", true, ComfortConfig.defaults().closeWindowsOnOff);
        JSONObject off = ComfortEngine.toJson(ComfortConfig.defaults().withCloseWindowsOnOff(false));
        check("close windows off saved", false, off.getBoolean("close_windows_on_off"));
        check("close windows off parsed back", false, ComfortEngine.parseConfig(off).closeWindowsOnOff);
        check("close windows kept by other builders", false,
                ComfortEngine.parseConfig(off).withFollowTemp(true).withFrontDefogEnabled(false).closeWindowsOnOff);
        File fw = new File(new File(dir, "sub"), "settings-windows.json");
        new CarSettings(fw).save(off);
        check("daemon sees close windows off", false, new CarSettings(fw).closeWindowsOnOff());

        // ---- a failed read is never "nothing saved" (Follow outside temperature turned itself off) ----
        File fr = new File(new File(dir, "sub"), "settings-read.json");
        CarSettings sr = new CarSettings(fr);
        sr.save(new JSONObject("{\"climate_follow_temp\":true,\"welcome_dismiss\":true}"));
        CarSettings sr2 = new CarSettings(fr);
        check("follow on read back", true, ComfortEngine.parseConfig(sr2.read()).followTemp);
        java.io.FileOutputStream w = new java.io.FileOutputStream(fr);
        w.write("{\"climate_follow_temp\":true,\"welcome_dismiss\":false}".getBytes("UTF-8"));
        w.close();
        fr.setLastModified(fr.lastModified() + 5000L);   // a new mtime, so it's read again
        boolean canBlock = fr.setReadable(false, false) && !fr.canRead();   // not as root
        if (canBlock) {
            boolean threwRead = false;
            try {
                sr2.read();
            } catch (Exception e) {
                threwRead = true;
            }
            check("unreadable file: read() throws instead of returning {}", true, threwRead);
            check("unreadable file: the daemon keeps the last values", true, sr2.welcomeDismiss());
            check("unreadable file: still follow on", true, sr2.get().optBoolean("climate_follow_temp"));
            fr.setReadable(true, false);
            check("readable again: the change is read", false, sr2.welcomeDismiss());
        } else {
            System.out.println("SKIP unreadable-file checks (running as root?)");
            fr.setReadable(true, false);
        }
        File fe = new File(new File(dir, "sub"), "settings-empty.json");
        new java.io.FileOutputStream(fe).close();
        check("empty file: nothing saved", "{}", new CarSettings(fe).read().toString());
        fe.delete();
        fr.delete();

        // ---- an edit saves only what it changed ----
        JSONObject owner = new JSONObject("{\"climate_follow_temp\":true,\"heat_low_c\":12,\"heat_high_c\":-5,"
                + "\"front_defog_enabled\":false}");
        ComfortConfig stale = ComfortConfig.defaults();   // the app just started and couldn't read the settings yet
        JSONObject merged = ComfortEngine.mergeEdit(owner, stale, stale.withWheelEnabled(false));
        check("edit from the defaults: follow stays on", true, ComfortEngine.parseConfig(merged).followTemp);
        check("... thresholds kept", 12, merged.getInt("heat_low_c"));
        check("... front defrost kept off", false, merged.getBoolean("front_defog_enabled"));
        check("... the edit itself saved", false, merged.getBoolean("wheel_enabled"));
        check("turning follow off is saved", false, ComfortEngine.parseConfig(ComfortEngine.mergeEdit(owner,
                ComfortEngine.parseConfig(owner), ComfortEngine.parseConfig(owner).withFollowTemp(false))).followTemp);
        check("turning follow on is saved", true, ComfortEngine.mergeEdit(new JSONObject(), stale,
                stale.withFollowTemp(true)).getBoolean("climate_follow_temp"));
        check("no saved file: the edit alone", 1, ComfortEngine.mergeEdit(null, stale, stale.withWheelEnabled(false)).length());

        // ---- raw reading normalisation (out-of-range values are unknown, not "out of P" / "charging") ----
        check("gear 1 = in P", "1", GenFiveCar.gearText(1));
        check("gear 0 = out of P", "0", GenFiveCar.gearText(0));
        check("gear -1 unknown", null, GenFiveCar.gearText(-1));
        check("gear 2 unknown", null, GenFiveCar.gearText(2));
        check("gear 255 unknown", null, GenFiveCar.gearText(0xff));
        check("gear no answer unknown", null, GenFiveCar.gearText(Integer.MIN_VALUE));
        check("charging 0", "0", GenFiveCar.chargingText(0));
        check("charging 3", "3", GenFiveCar.chargingText(3));
        check("charging 254", "254", GenFiveCar.chargingText(254));
        check("charging 255 sentinel unknown", null, GenFiveCar.chargingText(0xff));
        check("charging -1 unknown", null, GenFiveCar.chargingText(-1));
        check("seat state 0", "0", GenFiveCar.seatStateText(0));
        check("seat state 15", "15", GenFiveCar.seatStateText(0xf));
        check("seat state 7", "7", GenFiveCar.seatStateText(7));
        check("seat state -1 unknown", null, GenFiveCar.seatStateText(-1));
        Map<String, String> unknownGear = new HashMap<String, String>();
        unknownGear.put("hv.ready", "1");
        unknownGear.put("gear.park", "-");
        check("unknown gear is not confirmed out of P", false, ComfortPolicy.isConfirmedOutOfPark(unknownGear));
        Map<String, String> sentinelCharging = new HashMap<String, String>();
        sentinelCharging.put("charging", "-");
        check("unknown charging is not charging", false, ComfortPolicy.isChargingActive(sentinelCharging));

        // ---- dispatch with the real GenFiveCar on a host with no car services ----
        GenFiveCar real = new GenFiveCar(null, s2);
        final OccupantSignalProbe.CabinState fakeCabin = new OccupantSignalProbe.CabinState(
                OccupantSignalProbe.PassengerPresence.fromRaw(2, 2, 1, 1), "28.4", "-2.0", "1",
                1, 1, 1, 0, false, OccupantSignalProbe.SeatCapabilities.ALL_EQUIPPED, OccupantSignalProbe.TEMP_UNIT_C);
        final int[] wakes = { 0 };
        OccupantSignalProbe probe = new OccupantSignalProbe(new OccupantSignalProbe.SignalSource() {
            public OccupantSignalProbe.PassengerPresence readPassengerPresence() { return fakeCabin.passenger; }
            public OccupantSignalProbe.CabinState readCabinState() { return fakeCabin; }
            public int readMobisSleepingFast() { return 0; }
            public void onWake() { wakes[0]++; }
        });
        CarLinkServer srv = new CarLinkServer(real, new CarCommands(real), s2, probe);
        String[] cs = srv.dispatch(new String[] { "cabin-state" });
        check("cabin-state code", "0", cs[0]);
        OccupantSignalProbe.CabinState got = OccupantSignalProbe.CabinState.decode(cs[1]);
        check("cabin-state carries pushed outside temp F", "28.4", got.outsideTempF);
        check("cabin-state carries pushed outside temp C", "-2.0", got.outsideTempC);
        check("cabin-state carries wheel heat", "1", got.wheelHeat);
        check("cabin-state carries ignition", 1, got.ignOn);
        check("cabin-state carries passenger", true, got.passenger.occupied);
        check("cabin-state carries temp unit", OccupantSignalProbe.TEMP_UNIT_C, got.tempUnit);
        check("occupancy op", true, OccupantSignalProbe.PassengerPresence.decode(
                srv.dispatch(new String[] { "occupancy" })[1]).occupied);
        srv.dispatch(new String[] { "wake" });
        check("wake op reaches the probe", 1, wakes[0]);
        check("no probe: cabin-state refused, not a crash", "1",
                new CarLinkServer(real, new CarCommands(real), s2, null).dispatch(new String[] { "cabin-state" })[0]);
        check("ping", "0:pong", join2(srv.dispatch(new String[] { "ping" })));

        // app lines for comfortd.log, and the descriptor helpers
        check("note op", "0:ok", join2(srv.dispatch(new String[] { "note", "follow: on" })));
        check("note needs one text", "2", srv.dispatch(new String[] { "note" })[0]);
        CarLinkServer quiet = new CarLinkServer(real, new CarCommands(real), s2, null);
        for (int i = 0; i < CarLinkServer.NOTES_PER_MINUTE; i++) quiet.noteAllowed(1000L);
        check("notes are rate-limited", false, quiet.noteAllowed(2000L));
        check("... per minute", true, quiet.noteAllowed(62000L));
        check("note clipped to one line", "a b...", CarLinkServer.clip("a\nbcd", 3));
        check("fd limit parsed", 1024, CarLinkServer.parseFdLimit(
                "Limit                     Soft Limit           Hard Limit           Units     \n"
                + "Max cpu time              unlimited            unlimited            seconds   \n"
                + "Max open files            1024                 4096                 files     \n"));
        check("fd limit unlimited/absent", -1, CarLinkServer.parseFdLimit("Max open files  unlimited  unlimited  files\n"));
        check("fd limit no text", -1, CarLinkServer.parseFdLimit(null));
        check("whoami (non-empty, not root)", "0:comfort-reloaded", join2(srv.dispatch(new String[] { "whoami" })));
        check("readings without the car are '-'", "0:gear.park -\nhv.ready -\nseat_heat.driver -\noutside_temp_f -\n",
                join2(srv.dispatch(new String[] { "vehicle", "gear.park", "hv.ready", "seat_heat.driver", "outside_temp_f" })));
        String[] cmd = srv.dispatch(new String[] { "vehicle-do", "seat_heat", "driver", "low" });
        check("command without the car: code 1", "1", cmd[0]);
        contains("... reported as failed (transient, engine retries)", "failed:", cmd[1]);
        check("... which isn't a permanent refusal", false, ComfortPolicy.isPermanentCommandRefusal(cmd[1]));
        contains("notice without the car: not in P (no Park confirmed)", "isn't in P",
                srv.dispatch(new String[] { "vehicle-do", "startup_notice", "dismiss" })[1]);
        check("setting-get", "0:" + s2.get().toString(), join2(srv.dispatch(new String[] { "setting-get" })));
        check("setting-set", "0:ok", join2(srv.dispatch(new String[] { "setting-set", "{\"welcome_dismiss\":false}" })));
        check("setting-set replaced the file", false, new CarSettings(f).welcomeDismiss());
        boolean threw = false;
        try {
            srv.dispatch(new String[] { "setting-set", "not json" });
        } catch (Exception e) {
            threw = true;
        }
        check("setting-set rejects non-JSON", true, threw);
        check("setting-set kept the old file", false, new CarSettings(f).welcomeDismiss());
        check("unknown op", "2", srv.dispatch(new String[] { "frobnicate" })[0]);

        f.delete();
        f.getParentFile().delete();
        dir.delete();

        // ---- HcanJar: one loader per process (a loader per lookup leaked fds: "Too many open files") ----
        File jar = File.createTempFile("hcan", ".jar");
        final int[] made = { 0 };
        HcanJar.resetForTest();
        HcanJar.path = jar.getPath();
        HcanJar.factory = new HcanJar.Factory() {
            public ClassLoader create(String path, ClassLoader parent) {
                made[0]++;
                return new ClassLoader(parent) {};
            }
        };
        ClassLoader first = HcanJar.loader();
        boolean same = true;
        for (int i = 0; i < 500; i++) same &= HcanJar.loader() == first;
        check("hcan loader made once", 1, made[0]);
        check("hcan loader reused", true, same);
        check("hcan loader is the jar's", false, first == HcanJar.class.getClassLoader());
        HcanJar.resetForTest();
        HcanJar.path = jar.getPath();
        HcanJar.factory = new HcanJar.Factory() {
            public ClassLoader create(String path, ClassLoader parent) throws Exception {
                made[0]++;
                throw new java.io.IOException("Too many open files");
            }
        };
        made[0] = 0;
        ClassLoader fallback = HcanJar.loader();
        for (int i = 0; i < 500; i++) HcanJar.loader();
        check("failed hcan loader not retried", 1, made[0]);
        check("failed hcan loader falls back to the apk's", HcanJar.class.getClassLoader(), fallback);
        HcanJar.resetForTest();
        jar.delete();
        HcanJar.path = jar.getPath();
        made[0] = 0;
        check("missing hcan jar -> apk loader", HcanJar.class.getClassLoader(), HcanJar.loader());
        check("missing hcan jar -> no loader made", 0, made[0]);
        HcanJar.resetForTest();

        // ---- accept loop: quiet logging, and give up so NEMESIS restarts comfortd ----
        check("accept log 1st failure", true, CarLinkServer.logAcceptFailure(1));
        check("accept log skips 2nd", false, CarLinkServer.logAcceptFailure(2));
        check("accept log every 60th", true, CarLinkServer.logAcceptFailure(60));
        check("accept log skips 61st", false, CarLinkServer.logAcceptFailure(61));
        check("accept: one failure isn't fatal", false, CarLinkServer.giveUpOnAccept(1, 60000L));
        check("accept: brief failures aren't fatal", false, CarLinkServer.giveUpOnAccept(20, 29000L));
        check("accept: 30 s of failures -> restart", true, CarLinkServer.giveUpOnAccept(31, 30000L));

        // ---- bind retry: a name still held at startup is retried every 3 s, quietly, until bound ----
        check("bind: not due right after a failure", false, CarLinkServer.bindRetryDue(false, 10000L, 9000L));
        check("bind: due 3 s after a failure", true, CarLinkServer.bindRetryDue(false, 12000L, 9000L));
        check("bind: never once bound", false, CarLinkServer.bindRetryDue(true, 99000L, 9000L));
        check("bind log 1st failure", true, CarLinkServer.logBindFailure(1));
        check("bind log skips 2nd", false, CarLinkServer.logBindFailure(2));
        check("bind log every 100th", true, CarLinkServer.logBindFailure(100));

        System.out.println(failures == 0 ? "PASS CarLinkTest" : "FAILED " + failures);
        if (failures != 0) System.exit(1);
    }

    private static String join(String[] a) {
        if (a == null) return null;
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < a.length; i++) b.append(i == 0 ? "" : "|").append(a[i]);
        return b.toString();
    }

    private static String join2(String[] a) {
        return a[0] + ":" + a[1];
    }
}
