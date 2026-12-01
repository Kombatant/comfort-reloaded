package io.github.kombatant.comfortreloaded;

import java.util.HashMap;
import java.util.Map;

/** Host tests for "Follow outside temperature" (TempFollower) and the followTemp setting. */
public final class TempFollowerTest {
    private static int failures;

    private static void check(String name, Object want, Object got) {
        boolean ok = want == null ? got == null : want.equals(got);
        System.out.println((ok ? "ok    " : "FAIL  ") + name + (ok ? "" : "  want=<" + want + "> got=<" + got + ">"));
        if (!ok) failures++;
    }

    private static final OccupantSignalProbe.SeatCapabilities CAPS = OccupantSignalProbe.SeatCapabilities.ALL_EQUIPPED;
    private static final OccupantSignalProbe.PassengerPresence NOBODY = OccupantSignalProbe.PassengerPresence.UNAVAILABLE;

    /** readings for driver / passenger / rear L / rear R heat (negative = vent) and the wheel */
    private static Map<String, String> car(int drv, int pas, int rl, int rr, int wheel) {
        Map<String, String> r = new HashMap<String, String>();
        put(r, "driver", drv);
        put(r, "passenger", pas);
        put(r, "rear_left", rl);
        put(r, "rear_right", rr);
        r.put("wheel_heat", String.valueOf(wheel));
        return r;
    }

    private static void put(Map<String, String> r, String k, int v) {
        r.put("seat_heat." + k, String.valueOf(Math.max(0, v)));
        r.put("seat_vent." + k, String.valueOf(Math.max(0, -v)));
    }

    private static String acts(TempFollower.Result r) {
        if (r.actions == null) return "";
        StringBuilder b = new StringBuilder();
        for (ComfortPolicy.Action a : r.actions) b.append(b.length() == 0 ? "" : "; ").append(a);
        return b.toString();
    }

    public static void main(String[] args) throws Exception {
        ComfortConfig d = ComfortConfig.defaults();
        check("followTemp off by default", false, d.followTemp);
        ComfortConfig cfg = d.withPassengerPolicy(ComfortConfig.POLICY_LOWER).withPassengerAutoDetect(false)
                .withRearLeftPolicy(ComfortConfig.POLICY_MATCH).withFollowTemp(true);
        check("withFollowTemp", true, cfg.followTemp);
        check("other builders keep followTemp (threshold)", true, cfg.withAdjustedThreshold(0, 1, false).followTemp);
        check("other builders keep followTemp (metric threshold)", true, cfg.withAdjustedThreshold(2, -1, true).followTemp);
        check("other builders keep followTemp (reset thresholds)", true, cfg.withDefaultThresholds().followTemp);
        check("other builders keep followTemp (switch)", true, cfg.withWheelEnabled(false).followTemp);
        check("saved and read back", true, ComfortEngine.parseConfig(ComfortEngine.toJson(cfg)).followTemp);
        check("saved off reads back off", false, ComfortEngine.parseConfig(ComfortEngine.toJson(cfg.withFollowTemp(false))).followTemp);
        check("old settings without the key: off", false,
                ComfortEngine.parseConfig(new org.json.JSONObject("{\"heat_low_f\":50}")).followTemp);

        // driver's seat side (UI only)
        check("left-hand drive by default", false, d.rightHandDrive);
        ComfortConfig rhd = cfg.withRightHandDrive(true);
        check("withRightHandDrive", true, rhd.rightHandDrive);
        check("withRightHandDrive keeps followTemp", true, rhd.followTemp);
        check("withFollowTemp keeps rightHandDrive", true, rhd.withFollowTemp(false).rightHandDrive);
        check("other builders keep rightHandDrive (threshold)", true, rhd.withAdjustedThreshold(0, 1, false).rightHandDrive);
        check("other builders keep rightHandDrive (metric threshold)", true, rhd.withAdjustedThreshold(2, -1, true).rightHandDrive);
        check("other builders keep rightHandDrive (reset thresholds)", true, rhd.withDefaultThresholds().rightHandDrive);
        check("other builders keep rightHandDrive (policy)", true, rhd.withRearRightPolicy(ComfortConfig.POLICY_OFF).rightHandDrive);
        check("right-hand drive saved and read back", true, ComfortEngine.parseConfig(ComfortEngine.toJson(rhd)).rightHandDrive);
        check("old settings without the key: left-hand drive", false,
                ComfortEngine.parseConfig(new org.json.JSONObject("{\"heat_low_f\":50}")).rightHandDrive);
        check("old °F-only settings keep right-hand drive", true,
                ComfortEngine.parseConfig(new org.json.JSONObject("{\"heat_low_f\":50,\"right_hand_drive\":true}")).rightHandDrive);

        // what the thresholds want (°F defaults: heat 25/38/50, wheel 45, vent 75/85/95)
        check("40°F: driver low, passenger -1 step = off, rear match low, wheel on",
                "{driver=1, passenger=0, rear_left=1, wheel=1}", TempFollower.desired(cfg, 40, false, NOBODY, CAPS).toString());
        check("30°F: driver medium, passenger low",
                "{driver=2, passenger=1, rear_left=2, wheel=1}", TempFollower.desired(cfg, 30, false, NOBODY, CAPS).toString());
        check("60°F: everything off",
                "{driver=0, passenger=0, rear_left=0, wheel=0}", TempFollower.desired(cfg, 60, false, NOBODY, CAPS).toString());
        check("90°F: driver vent medium, passenger vent low",
                "{driver=-2, passenger=-1, rear_left=0, wheel=0}", TempFollower.desired(cfg, 90, false, NOBODY, CAPS).toString());
        ComfortConfig detect = cfg.withPassengerAutoDetect(true);
        check("passenger seat not managed while nobody is detected", false,
                TempFollower.desired(detect, 30, false, NOBODY, CAPS).containsKey("passenger"));
        check("climate off: nothing managed", "{}", TempFollower.desired(cfg.withClimateEnabled(false), 30, false, NOBODY, CAPS).toString());

        // ---- a drive that gets colder ----
        TempFollower f = new TempFollower();
        long t = 0;
        f.restart(t);
        Map<String, String> start = car(1, 0, 1, 0, 1);   // what the start of the drive set at 40°F
        check("waits while the car settles", TempFollower.NONE, f.tick(cfg, start, 40, false, NOBODY, CAPS, t + 5000).type);
        t = 16000;
        check("first look: notes the seats", TempFollower.NONE, f.tick(cfg, start, 40, false, NOBODY, CAPS, t).type);
        check("same temperature: nothing", TempFollower.NONE, f.tick(cfg, start, 40, false, NOBODY, CAPS, t += 3000).type);
        check("38.5°F hovers on the 38° threshold: nothing", TempFollower.NONE, f.tick(cfg, start, 38.5f, false, NOBODY, CAPS, t += 3000).type);
        check("... still nothing a minute later", TempFollower.NONE, f.tick(cfg, start, 38.5f, false, NOBODY, CAPS, t += 61000).type);
        check("drops to 30°F: waits a minute first", TempFollower.NONE, f.tick(cfg, start, 30, false, NOBODY, CAPS, t += 3000).type);
        check("... 30 s later still waiting", TempFollower.NONE, f.tick(cfg, start, 30, false, NOBODY, CAPS, t += 30000).type);
        TempFollower.Result r = f.tick(cfg, start, 30, false, NOBODY, CAPS, t += 31000);
        check("... after a minute: steps up", TempFollower.APPLY, r.type);
        check("... driver medium, passenger low, rear medium; wheel already on",
                "seat_heat driver medium; seat_heat passenger low; seat_heat rear_left medium", acts(r));
        check("... summary", "Outside now 30°F: driver heat medium, passenger heat low, rear left heat medium", r.summary);
        f.onComfortApplied(t);
        Map<String, String> colder = car(2, 1, 2, 0, 1);   // the car took it (rear left two-level would read 2 too)
        check("Comfort's own change isn't manual", TempFollower.NONE, f.tick(cfg, colder, 30, false, NOBODY, CAPS, t += 16000).type);
        check("... and after the car settled", TempFollower.NONE, f.tick(cfg, colder, 30, false, NOBODY, CAPS, t += 3000).type);

        // ---- the driver turns the wheel off: the option goes off ----
        Map<String, String> wheelOff = car(2, 1, 2, 0, 0);
        r = f.tick(cfg, wheelOff, 30, false, NOBODY, CAPS, t += 3000);
        check("driver changed the wheel: MANUAL", TempFollower.MANUAL, r.type);
        check("... which control", "wheel", r.control);
        check("... said plainly", "the steering wheel heat", TempFollower.controlName(r.control));
        check("a seat by hand: named", "the rear left seat", TempFollower.controlName("rear_left"));

        // ---- a drive that warms up, with ventilation later ----
        f = new TempFollower();
        t = 0;
        f.restart(t);
        Map<String, String> s0 = car(1, 0, 1, 0, 1);
        f.tick(cfg, s0, 44, false, NOBODY, CAPS, t = 16000);
        f.tick(cfg, s0, 56, false, NOBODY, CAPS, t += 3000);
        r = f.tick(cfg, s0, 56, false, NOBODY, CAPS, t += 61000);
        check("warms to 56°F: heat and wheel off", "seat_heat driver off; seat_heat rear_left off; wheel_heat off", acts(r));
        f.onComfortApplied(t);
        Map<String, String> s1 = car(0, 0, 0, 0, 0);
        f.tick(cfg, s1, 56, false, NOBODY, CAPS, t += 16000);
        f.tick(cfg, s1, 80, false, NOBODY, CAPS, t += 3000);
        r = f.tick(cfg, s1, 80, false, NOBODY, CAPS, t += 61000);
        check("80°F: ventilation low for the driver (passenger -1 step = off)", "seat_vent driver low", acts(r));
        f.onComfortApplied(t);
        Map<String, String> s2 = car(-1, 0, 0, 0, 0);
        f.tick(cfg, s2, 80, false, NOBODY, CAPS, t += 16000);
        f.tick(cfg, s2, 60, false, NOBODY, CAPS, t += 3000);
        r = f.tick(cfg, s2, 60, false, NOBODY, CAPS, t += 61000);
        check("cools to 60°F: ventilation off", "seat_vent driver off", acts(r));

        // ---- a seat Bluelink set higher at the start is left alone ----
        f = new TempFollower();
        t = 0;
        f.restart(t);
        Map<String, String> bl = car(3, 0, 1, 0, 1);   // driver High from Bluelink, Comfort wanted Low at 40°F
        f.tick(cfg, bl, 40, false, NOBODY, CAPS, t = 16000);
        f.tick(cfg, bl, 30, false, NOBODY, CAPS, t += 3000);
        r = f.tick(cfg, bl, 30, false, NOBODY, CAPS, t += 61000);
        check("Bluelink's High driver seat untouched, the rest follows",
                "seat_heat passenger low; seat_heat rear_left medium", acts(r));

        // ---- two-level rear seat: reads 2 for High, still followed ----
        f = new TempFollower();
        t = 0;
        f.restart(t);
        Map<String, String> cold = car(3, 2, 2, 0, 1);   // 20°F: driver high, passenger medium, rear (two-level) high = 2
        f.tick(cfg, cold, 20, false, NOBODY, CAPS, t = 16000);
        f.tick(cfg, cold, 44, false, NOBODY, CAPS, t += 3000);
        r = f.tick(cfg, cold, 44, false, NOBODY, CAPS, t += 61000);
        check("two-level rear High is recognised and stepped down",
                "seat_heat driver low; seat_heat passenger off; seat_heat rear_left low", acts(r));

        // ---- °C ----
        ComfortConfig c = cfg;   // defaults in °C: heat -4/3/10, wheel 7
        f = new TempFollower();
        t = 0;
        f.restart(t);
        Map<String, String> m0 = car(1, 0, 1, 0, 1);   // 5 °C: low
        f.tick(c, m0, 5f, true, NOBODY, CAPS, t = 16000);
        check("°C: 3.5 hovers on 3 °C: nothing", TempFollower.NONE, f.tick(c, m0, 3.5f, true, NOBODY, CAPS, t += 3000).type);
        f.tick(c, m0, 1f, true, NOBODY, CAPS, t += 61000);
        r = f.tick(c, m0, 1f, true, NOBODY, CAPS, t += 61000);
        check("°C: 1 °C steps to medium", "seat_heat driver medium; seat_heat passenger low; seat_heat rear_left medium", acts(r));
        check("°C summary", "Outside now 1°C: driver heat medium, passenger heat low, rear left heat medium", r.summary);

        // ---- unknown readings never count as manual ----
        f = new TempFollower();
        f.restart(0);
        f.tick(cfg, start, 40, false, NOBODY, CAPS, 16000);
        Map<String, String> blank = new HashMap<String, String>(start);
        blank.put("seat_heat.driver", "-");
        blank.put("wheel_heat", "-");
        check("a reading that drops out isn't a change", TempFollower.NONE, f.tick(cfg, blank, 40, false, NOBODY, CAPS, 19000).type);
        check("no temperature: no change", TempFollower.NONE, f.tick(cfg, start, Float.NaN, false, NOBODY, CAPS, 80000).type);

        System.out.println(failures == 0 ? "PASS TempFollowerTest" : "FAILED " + failures);
        if (failures != 0) System.exit(1);
    }
}
