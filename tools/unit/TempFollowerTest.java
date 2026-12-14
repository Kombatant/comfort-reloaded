package io.github.kombatant.comfortreloaded;

import java.util.HashMap;
import java.util.LinkedHashMap;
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

        Map<String, String> wheelOff = car(2, 1, 2, 0, 0);
        r = f.tick(cfg, wheelOff, 30, false, NOBODY, CAPS, t += 3000);
        check("driver changed the wheel: MANUAL", TempFollower.MANUAL, r.type);
        check("... which control", "wheel", r.control);
        check("... said plainly", "the steering wheel heat", TempFollower.controlName(r.control));
        check("a seat by hand: named", "the rear left seat", TempFollower.controlName("rear_left"));

        ComfortConfig match = cfg.withPassengerPolicy(ComfortConfig.POLICY_MATCH);
        f = new TempFollower();
        f.restart(0);
        Map<String, String> medium = car(2, 2, 2, 0, 1);
        Map<String, String> passengerHigh = car(2, 3, 2, 0, 1);
        f.tick(match, medium, 3, true, NOBODY, CAPS, t = 16000);
        r = f.tick(match, passengerHigh, 3, true, NOBODY, CAPS, t += 3000);
        check("at 3°C passenger changes medium to high", "passenger", r.control);
        f.tick(match, passengerHigh, -6, true, NOBODY, CAPS, t += 3000);
        r = f.tick(match, passengerHigh, -6, true, NOBODY, CAPS, t += 61000);
        check("driver still steps up", "seat_heat driver high", acts(r));
        f.onComfortApplied(t);
        Map<String, String> allHigh = car(3, 3, 2, 0, 1);
        f.tick(match, allHigh, -6, true, NOBODY, CAPS, t += 16000);
        f.tick(match, allHigh, 15, true, NOBODY, CAPS, t += 3000);
        r = f.tick(match, allHigh, 15, true, NOBODY, CAPS, t += 61000);
        check("passenger stays manual even after thresholds matched high",
                "seat_heat driver off; seat_heat rear_left off; wheel_heat off", acts(r));
        f.restart(t);
        f.tick(match, medium, 3, true, NOBODY, CAPS, t += 16000);
        f.tick(match, medium, 15, true, NOBODY, CAPS, t += 3000);
        r = f.tick(match, medium, 15, true, NOBODY, CAPS, t += 61000);
        check("new boot follows passenger again",
                "seat_heat driver off; seat_heat passenger off; seat_heat rear_left off; wheel_heat off", acts(r));

        f.restart(t);
        f.tick(match, medium, 3, true, NOBODY, CAPS, t += 16000);
        f.tick(match, medium, -6, true, NOBODY, CAPS, t += 3000);
        f.tick(match, passengerHigh, -6, true, NOBODY, CAPS, t += 30000);
        r = f.tick(match, passengerHigh, -6, true, NOBODY, CAPS, t += 31000);
        check("driver keeps the pending step", "seat_heat driver high", acts(r));

        f = new TempFollower();
        f.onComfortApplied(0, medium, CAPS);
        Map<String, String> twoChanges = car(2, 0, 2, 0, 0);
        f.tick(match, twoChanges, 3, true, NOBODY, CAPS, t = 16000);
        check("passenger off after verified startup is manual", true, f.isManual("passenger"));
        check("wheel off on the same poll is also manual", true, f.isManual("wheel"));
        check("unchanged driver still automatic", false, f.isManual("driver"));
        check("no repeated manual event", TempFollower.NONE,
                f.tick(match, twoChanges, 3, true, NOBODY, CAPS, t += 3000).type);
        f.reset();
        Map<String, String> cabinOff = car(0, 0, 0, 0, 0);
        cabinOff.put("outside_temp", "3");
        ComfortPolicy.Plan resumed = f.automaticPlan(ComfortPolicy.evaluateClimate(match, cabinOff, NOBODY, CAPS, true));
        check("resuming the cabin without booting respects both overrides",
                "[seat_heat driver medium, seat_heat rear_left medium]", resumed.actions.toString());
        f.tick(match, cabinOff, 30, true, NOBODY, CAPS, t += 16000);
        f.tick(match, cabinOff, 30, true, NOBODY, CAPS, t += 3000);
        r = f.tick(match, cabinOff, 30, true, NOBODY, CAPS, t += 61000);
        check("passenger override covers ventilation too", "seat_vent driver medium", acts(r));
        f.onComfortApplied(t);
        Map<String, String> venting = car(-2, 0, 0, 0, 0);
        f.tick(match, venting, 2, true, NOBODY, CAPS, t += 16000);
        r = f.tick(match, venting, 2, true, NOBODY, CAPS, t += 61000);
        check("wheel and passenger stay manual after a follow step",
                "seat_heat driver medium; seat_heat rear_left medium", acts(r));

        f.restart(t);
        ComfortConfig startOnly = detect.withFollowTemp(false);
        f.tick(startOnly, medium, 3, true, NOBODY, CAPS, t += 16000);
        f.tick(startOnly, twoChanges, 3, true, NOBODY, CAPS, t += 3000);
        check("manual passenger off blocks late boarding even without follow", true, f.isManual("passenger"));
        check("disabled follow never steps other controls", TempFollower.NONE,
                f.tick(startOnly, twoChanges, 30, true, NOBODY, CAPS, t += 61000).type);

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

        f.restart(t);
        Map<String, String> allOff = car(0, 0, 0, 0, 0);
        f.tick(match, allOff, 15, true, NOBODY, CAPS, t += 16000);
        f.tick(match, allOff, 3, true, NOBODY, CAPS, t += 3000);
        r = f.tick(match, allOff, 3, true, NOBODY, CAPS, t += 61000);
        check("follow requests medium and wheel heat",
                "seat_heat driver medium; seat_heat passenger medium; seat_heat rear_left medium; wheel_heat on", acts(r));
        f.onTwoStepFallback("rear_left");
        f.onComfortApplied(t);
        Map<String, String> actual = car(2, 2, 1, 0, 0);
        f.tick(match, actual, 3, true, NOBODY, CAPS, t += 16000);
        check("unchanged wheel after a no-op isn't manual", false, f.isManual("wheel"));
        check("two-level fallback to low isn't manual", false, f.isManual("rear_left"));
        f.tick(match, actual, 15, true, NOBODY, CAPS, t += 3000);
        r = f.tick(match, actual, 15, true, NOBODY, CAPS, t += 61000);
        check("fallback seat follows the next change", "seat_heat driver off; seat_heat passenger off; seat_heat rear_left off", acts(r));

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

        // ---- out of a warm garage (seat low at 10 °C, wheel at 7 °C): on at the threshold, like the start;
        //      off only a margin past it ----
        f = new TempFollower();
        f.restart(0);
        Map<String, String> garage = car(0, 0, 0, 0, 0);
        f.tick(c, garage, 14f, true, NOBODY, CAPS, t = 16000);
        f.tick(c, garage, 10f, true, NOBODY, CAPS, t += 3000);
        r = f.tick(c, garage, 10f, true, NOBODY, CAPS, t += 61000);
        check("10 °C (the seat threshold): seats on", "seat_heat driver low; seat_heat rear_left low", acts(r));
        f.onComfortApplied(t);
        Map<String, String> seatsOn = car(1, 0, 1, 0, 0);
        f.tick(c, seatsOn, 10f, true, NOBODY, CAPS, t += 16000);
        f.tick(c, seatsOn, 7f, true, NOBODY, CAPS, t += 3000);
        r = f.tick(c, seatsOn, 7f, true, NOBODY, CAPS, t += 61000);
        check("7 °C (the wheel threshold): wheel on", "wheel_heat on", acts(r));
        f.onComfortApplied(t);
        Map<String, String> wheelOn = car(1, 0, 1, 0, 1);
        f.tick(c, wheelOn, 7f, true, NOBODY, CAPS, t += 16000);
        f.tick(c, wheelOn, 8f, true, NOBODY, CAPS, t += 3000);
        check("back up to 8 °C: wheel stays on", TempFollower.NONE, f.tick(c, wheelOn, 8f, true, NOBODY, CAPS, t += 61000).type);
        f.tick(c, wheelOn, 8.5f, true, NOBODY, CAPS, t += 3000);
        r = f.tick(c, wheelOn, 8.5f, true, NOBODY, CAPS, t += 61000);
        check("8.5 °C, past the margin: wheel off", "wheel_heat off", acts(r));
        f.onComfortApplied(t);
        Map<String, String> wheelOff2 = car(1, 0, 1, 0, 0);
        f.tick(c, wheelOff2, 8.5f, true, NOBODY, CAPS, t += 16000);
        f.tick(c, wheelOff2, 10.5f, true, NOBODY, CAPS, t += 3000);
        check("10.5 °C: seats stay on", TempFollower.NONE, f.tick(c, wheelOff2, 10.5f, true, NOBODY, CAPS, t += 61000).type);
        f.tick(c, wheelOff2, 11.5f, true, NOBODY, CAPS, t += 3000);
        r = f.tick(c, wheelOff2, 11.5f, true, NOBODY, CAPS, t += 61000);
        check("11.5 °C: seats off", "seat_heat driver off; seat_heat rear_left off", acts(r));

        // ---- the temperature keeps dropping during the minute: the minute keeps running, and what applies at
        //      its end is what the temperature asks for then (0.3.14) ----
        f = new TempFollower();
        f.restart(0);
        f.tick(c, garage, 14f, true, NOBODY, CAPS, t = 16000);
        long crossed = t += 3000;
        check("7 °C: wheel and seats wanted, minute starts", TempFollower.NONE,
                f.tick(c, garage, 7f, true, NOBODY, CAPS, t).type);
        check("3 °C within the minute: still waiting", TempFollower.NONE,
                f.tick(c, garage, 3f, true, NOBODY, CAPS, t += 20000).type);
        check("... the minute wasn't restarted", TempFollower.NONE,
                f.tick(c, garage, 3f, true, NOBODY, CAPS, t = crossed + 59000).type);
        r = f.tick(c, garage, 3f, true, NOBODY, CAPS, t = crossed + 60000);
        check("a minute after crossing 7 °C: the settings for 3 °C",
                "seat_heat driver medium; seat_heat passenger low; seat_heat rear_left medium; wheel_heat on", acts(r));

        // same from the seat threshold: crossing the wheel threshold too doesn't restart the minute
        f = new TempFollower();
        f.restart(0);
        f.tick(c, garage, 14f, true, NOBODY, CAPS, t = 16000);
        f.tick(c, garage, 10f, true, NOBODY, CAPS, crossed = t += 3000);
        f.tick(c, garage, 7f, true, NOBODY, CAPS, t += 40000);
        r = f.tick(c, garage, 6f, true, NOBODY, CAPS, t = crossed + 60000);
        check("seat threshold then wheel threshold: one minute from the first",
                "seat_heat driver low; seat_heat rear_left low; wheel_heat on", acts(r));

        // a reading bouncing on the wheel threshold (7.0 / 7.5) doesn't restart the minute
        f = new TempFollower();
        f.restart(0);
        f.tick(c, garage, 14f, true, NOBODY, CAPS, t = 16000);
        crossed = t += 3000;
        for (int i = 0; i < 19; i++) {
            check("bouncing 7.0/7.5: waiting (" + i + ")", TempFollower.NONE,
                    f.tick(c, garage, i % 2 == 0 ? 7f : 7.5f, true, NOBODY, CAPS, t = crossed + i * 3000L).type);
        }
        r = f.tick(c, garage, 7.5f, true, NOBODY, CAPS, t = crossed + 60000);
        check("bouncing 7.0/7.5: on after the minute", "seat_heat driver low; seat_heat rear_left low; wheel_heat on",
                acts(r));

        // ... but going back a margin past the threshold drops that part; the rest still applies on time
        f = new TempFollower();
        f.restart(0);
        f.tick(c, garage, 14f, true, NOBODY, CAPS, t = 16000);
        f.tick(c, garage, 7f, true, NOBODY, CAPS, crossed = t += 3000);
        f.tick(c, garage, 8.5f, true, NOBODY, CAPS, t += 20000);
        r = f.tick(c, garage, 8.5f, true, NOBODY, CAPS, t = crossed + 60000);
        check("back to 8.5 °C during the minute: seats only", "seat_heat driver low; seat_heat rear_left low", acts(r));

        // turning back the other way restarts the minute
        f = new TempFollower();
        f.restart(0);
        f.tick(c, seatsOn, 10f, true, NOBODY, CAPS, t = 16000);
        f.tick(c, seatsOn, 7f, true, NOBODY, CAPS, crossed = t += 3000);   // wheel on wanted
        f.tick(c, seatsOn, 12f, true, NOBODY, CAPS, t += 20000);           // now seats off: the other way
        check("the other way: the minute starts again", TempFollower.NONE,
                f.tick(c, seatsOn, 12f, true, NOBODY, CAPS, t = crossed + 60000).type);
        r = f.tick(c, seatsOn, 12f, true, NOBODY, CAPS, t = crossed + 20000 + 60000);
        check("... and applies a minute after turning", "seat_heat driver off; seat_heat rear_left off", acts(r));

        Map<String, Integer> from = new LinkedHashMap<String, Integer>();
        from.put("driver", 1);
        from.put("wheel", 0);
        Map<String, Integer> up = new LinkedHashMap<String, Integer>(from);
        up.put("wheel", 1);
        Map<String, Integer> further = new LinkedHashMap<String, Integer>(up);
        further.put("driver", 2);
        Map<String, Integer> down = new LinkedHashMap<String, Integer>(from);
        down.put("driver", 0);
        check("sameWay: further the same way", true, TempFollower.sameWay(from, up, further));
        check("sameWay: the other way", false, TempFollower.sameWay(from, up, down));

        // ventilation the other way round: on at the threshold, off a margin below it
        check("vent on at the threshold", -1, TempFollower.withMargin(0, -1, -1, -1));
        check("vent kept a degree below", -1, TempFollower.withMargin(-1, 0, 0, -1));
        check("vent off past the margin", 0, TempFollower.withMargin(-1, 0, 0, 0));
        check("heat stepped down only as far as a margin colder", 2, TempFollower.withMargin(3, 1, 2, 1));

        // ---- unknown readings never count as manual ----
        f = new TempFollower();
        f.restart(0);
        f.tick(cfg, start, 40, false, NOBODY, CAPS, 16000);
        Map<String, String> blank = new HashMap<String, String>(start);
        blank.put("seat_heat.driver", "-");
        blank.put("wheel_heat", "-");
        check("a reading that drops out isn't a change", TempFollower.NONE, f.tick(cfg, blank, 40, false, NOBODY, CAPS, 19000).type);
        check("no temperature: no change", TempFollower.NONE, f.tick(cfg, start, Float.NaN, false, NOBODY, CAPS, 80000).type);

        // ---- turned on mid-drive when it's already cold: seat and wheel off get turned on ----
        f = new TempFollower();
        t = 0;
        f.restart(t);
        Map<String, String> off = car(0, 0, 0, 0, 0);
        f.tick(c, off, 5f, true, NOBODY, CAPS, t = 16000);
        String ev = f.takeEvent();
        check("starting point is logged", true, ev != null && ev.startsWith("following from 5°C: driver off"));
        check("... with what the thresholds want", true, ev != null && ev.contains("the thresholds want driver heat low, rear left heat low, wheel on"));
        check("already cold: waits a minute", TempFollower.NONE, f.tick(c, off, 5f, true, NOBODY, CAPS, t += 3000).type);
        check("... the wait is logged", true, String.valueOf(f.takeEvent()).contains("changing it if that holds for 60 s"));
        r = f.tick(c, off, 5f, true, NOBODY, CAPS, t += 61000);
        check("already cold: turns seat and wheel on", "seat_heat driver low; seat_heat rear_left low; wheel_heat on", acts(r));
        check("... keys line up with the actions", "[driver, rear_left, wheel]", String.valueOf(r.keys));

        // ---- the wheel command failed (daemon restarting): tried again ----
        f.onStepFailed("wheel");
        check("a failed step is logged", true, String.valueOf(f.takeEvent()).contains("wheel: change failed, will try again (1/3)"));
        f.onComfortApplied(t);
        Map<String, String> noWheel = car(1, 0, 1, 0, 0);
        check("after a failure: settles", TempFollower.NONE, f.tick(c, noWheel, 5f, true, NOBODY, CAPS, t += 16000).type);
        check("... notices the wheel is still off", TempFollower.NONE, f.tick(c, noWheel, 5f, true, NOBODY, CAPS, t += 3000).type);
        r = f.tick(c, noWheel, 5f, true, NOBODY, CAPS, t += 61000);
        check("... and tries the wheel again", "wheel_heat on", acts(r));
        f.onStepFailed("wheel");
        f.onStepFailed("wheel");
        f.takeEvent();
        f.onStepFailed("wheel");
        check("gives up after 3 retries", true, String.valueOf(f.takeEvent()).contains("giving up after 3 failed tries"));

        // ---- the driver seat doesn't read when the step is due: the step isn't lost ----
        f = new TempFollower();
        t = 0;
        f.restart(t);
        Map<String, String> warmish = car(1, 0, 1, 0, 1);   // 5 °C: low, wheel on
        f.tick(c, warmish, 5f, true, NOBODY, CAPS, t = 16000);
        Map<String, String> noDriver = new HashMap<String, String>(warmish);
        noDriver.put("seat_heat.driver", "-");
        f.tick(c, noDriver, -6f, true, NOBODY, CAPS, t += 3000);
        r = f.tick(c, noDriver, -6f, true, NOBODY, CAPS, t += 61000);
        check("unreadable driver seat skipped for now", "seat_heat passenger medium; seat_heat rear_left high", acts(r));
        f.onComfortApplied(t);
        Map<String, String> back = car(1, 2, 3, 0, 1);
        f.tick(c, back, -6f, true, NOBODY, CAPS, t += 16000);
        f.tick(c, back, -6f, true, NOBODY, CAPS, t += 3000);
        r = f.tick(c, back, -6f, true, NOBODY, CAPS, t += 61000);
        check("... and set once it reads again", "seat_heat driver high", acts(r));

        // ---- the wheel doesn't read when follow starts in the cold: turned on once it does ----
        f = new TempFollower();
        f.restart(0);
        Map<String, String> late = car(1, 0, 1, 0, 0);
        late.put("wheel_heat", "-");
        f.tick(c, late, 5f, true, NOBODY, CAPS, t = 16000);
        check("unread wheel: nothing to do yet", TempFollower.NONE, f.tick(c, late, 5f, true, NOBODY, CAPS, t += 61000).type);
        f.tick(c, car(1, 0, 1, 0, 0), 5f, true, NOBODY, CAPS, t += 3000);
        r = f.tick(c, car(1, 0, 1, 0, 0), 5f, true, NOBODY, CAPS, t += 61000);
        check("... reads off later: turned on", "wheel_heat on", acts(r));

        // ---- the wheel switch turned on mid-drive while cold ----
        f = new TempFollower();
        f.restart(0);
        ComfortConfig noWheelCfg = c.withWheelEnabled(false);
        f.tick(noWheelCfg, car(1, 0, 1, 0, 0), 5f, true, NOBODY, CAPS, t = 16000);
        f.tick(noWheelCfg, car(1, 0, 1, 0, 0), 5f, true, NOBODY, CAPS, t += 3000);
        f.tick(c, car(1, 0, 1, 0, 0), 5f, true, NOBODY, CAPS, t += 3000);
        r = f.tick(c, car(1, 0, 1, 0, 0), 5f, true, NOBODY, CAPS, t += 61000);
        check("wheel switched on mid-drive: turned on", "wheel_heat on", acts(r));

        // ---- the temperature drops out during the minute: the wait starts again ----
        f = new TempFollower();
        f.restart(0);
        Map<String, String> warm = car(0, 0, 0, 0, 0);
        f.tick(c, warm, 20f, true, NOBODY, CAPS, t = 16000);
        f.tick(c, warm, 5f, true, NOBODY, CAPS, t += 3000);
        f.tick(c, warm, Float.NaN, true, NOBODY, CAPS, t += 3000);
        check("temperature back after a gap: waits again", TempFollower.NONE, f.tick(c, warm, 5f, true, NOBODY, CAPS, t += 61000).type);
        r = f.tick(c, warm, 5f, true, NOBODY, CAPS, t += 61000);
        check("... then steps", "seat_heat driver low; seat_heat rear_left low; wheel_heat on", acts(r));

        // ---- starting point: what the controls already give ----
        Map<String, Integer> want = new java.util.LinkedHashMap<String, Integer>();
        want.put("driver", 1);
        want.put("passenger", 0);
        want.put("wheel", 1);
        Map<String, Integer> have = new java.util.LinkedHashMap<String, Integer>();
        have.put("driver", 3);
        have.put("passenger", -2);
        have.put("wheel", 0);
        check("higher seat kept, idle-wanted vent kept, wheel off taken over",
                "{driver=1, passenger=0, wheel=0}", TempFollower.startingPoint(want, have).toString());
        check("vent on while heat is wanted is taken over", false, TempFollower.covers(-1, 2));

        // ---- MANUAL says what changed ----
        f = new TempFollower();
        f.restart(0);
        f.tick(c, warmish, 5f, true, NOBODY, CAPS, 16000);
        r = f.tick(c, car(0, 0, 1, 0, 1), 5f, true, NOBODY, CAPS, 19000);
        check("manual change detail", "was heat low, now off", r.detail);

        // ---- log lines only for changes that hold two polls ----
        String[] st = { "", "" };
        check("new value: not yet", false, ComfortEngine.changedAndHeld(st, "ign=1"));
        check("... held a second poll: logged", true, ComfortEngine.changedAndHeld(st, "ign=1"));
        check("... unchanged: not again", false, ComfortEngine.changedAndHeld(st, "ign=1"));
        check("one-poll blip: not logged", false, ComfortEngine.changedAndHeld(st, "ign=-1"));
        check("... back to the logged value: nothing", false, ComfortEngine.changedAndHeld(st, "ign=1"));
        check("a real change, first poll", false, ComfortEngine.changedAndHeld(st, "ign=0"));
        check("... second poll: logged", true, ComfortEngine.changedAndHeld(st, "ign=0"));

        System.out.println(failures == 0 ? "PASS TempFollowerTest" : "FAILED " + failures);
        if (failures != 0) System.exit(1);
    }
}
