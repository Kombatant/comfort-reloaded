package io.github.kombatant.comfortreloaded;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * "Follow outside temperature" (off by default): after the start-of-drive climate has run, keeps the seats and
 * the wheel in step with the outside temperature for the rest of the drive, using the same thresholds and seat
 * policies as the start. Plain Java, so the host tests can drive it.
 *
 * Rules:
 * - A change happens only when the temperature has moved past a threshold by a margin (1 °C / 2 °F) and stayed
 *   there for a minute, so a reading hovering on a threshold doesn't toggle the seats.
 * - Only seats and the wheel that are still where Comfort put them are changed (a seat Bluelink set higher at
 *   the start is left as it is).
 * - Any change to a seat or the wheel that Comfort didn't make is the driver's: {@link #tick} answers MANUAL and
 *   the engine turns this option off.
 *
 * Seat states are encoded as numbers: heat level 1..3, ventilation -1..-3, off 0; the wheel 1 on / 0 off.
 */
final class TempFollower {
    static final long GRACE_MS = 15000L;    // after Comfort changes something, the car's readings settle
    static final long STABLE_MS = 60000L;   // a new temperature band must hold this long

    static final int NONE = 0, MANUAL = 1, APPLY = 2;

    static final class Result {
        final int type;
        final String control;                       // MANUAL: which seat or the wheel changed
        final List<ComfortPolicy.Action> actions;   // APPLY
        final String summary;                       // APPLY

        Result(int type, String control, List<ComfortPolicy.Action> actions, String summary) {
            this.type = type;
            this.control = control;
            this.actions = actions;
            this.summary = summary;
        }

        static final Result NOTHING = new Result(NONE, null, null, null);
    }

    private Map<String, Integer> baseline;      // what the controls showed once Comfort's last change settled
    private Map<String, Integer> lastDesired;   // what the thresholds asked for at Comfort's last change
    private Map<String, Integer> candidate;
    private long candidateSince;
    private long graceUntil;

    /** a new drive (or the option was just turned on): forget everything, wait for the car to settle */
    synchronized void restart(long now) {
        baseline = null;
        lastDesired = null;
        candidate = null;
        graceUntil = now + GRACE_MS;
    }

    /** Comfort just changed some controls itself (start of drive, passenger boarding, Run Now, a follow step) */
    synchronized void onComfortApplied(long now) {
        baseline = null;
        candidate = null;
        graceUntil = now + GRACE_MS;
    }

    /** the option is off or no drive is active */
    synchronized void reset() {
        baseline = null;
        lastDesired = null;
        candidate = null;
        graceUntil = 0L;
    }

    /**
     * One look at the car. {@code temp} is the outside temperature in the car's unit (NaN when unknown).
     */
    synchronized Result tick(ComfortConfig cfg, Map<String, String> readings, float temp, boolean metric,
            OccupantSignalProbe.PassengerPresence presence, OccupantSignalProbe.SeatCapabilities caps, long now) {
        if (now < graceUntil) return Result.NOTHING;
        Map<String, Integer> cur = observe(readings, caps);
        boolean tempOk = metric ? ComfortPolicy.validAmbientC(temp) : ComfortPolicy.validAmbientF(temp);

        if (baseline == null) {
            baseline = cur;
            if (lastDesired == null && tempOk) lastDesired = desired(cfg, temp, metric, presence, caps);
            return Result.NOTHING;
        }

        // the driver (or a passenger) changed something: the option goes off
        for (Map.Entry<String, Integer> e : cur.entrySet()) {
            Integer was = baseline.get(e.getKey());
            if (was == null) {
                baseline.put(e.getKey(), e.getValue());   // first time this control reads: just note it
            } else if (!was.equals(e.getValue())) {
                return new Result(MANUAL, e.getKey(), null, null);
            }
        }

        if (!tempOk) return Result.NOTHING;
        if (lastDesired == null) {
            lastDesired = desired(cfg, temp, metric, presence, caps);
            return Result.NOTHING;
        }

        // what the thresholds want, with a margin either way so a hovering reading changes nothing
        float m = metric ? 1f : 2f;
        Map<String, Integer> below = desired(cfg, temp - m, metric, presence, caps);
        Map<String, Integer> above = desired(cfg, temp + m, metric, presence, caps);
        Map<String, Integer> settled = new LinkedHashMap<String, Integer>();
        for (Map.Entry<String, Integer> e : below.entrySet()) {
            Integer a = above.get(e.getKey());
            Integer keep = lastDesired.get(e.getKey());
            settled.put(e.getKey(), e.getValue().equals(a) || keep == null ? e.getValue() : keep);
        }
        if (settled.equals(lastDesired)) {
            candidate = null;
            return Result.NOTHING;
        }
        if (candidate == null || !candidate.equals(settled)) {
            candidate = settled;
            candidateSince = now;
            return Result.NOTHING;
        }
        if (now - candidateSince < STABLE_MS) return Result.NOTHING;

        List<ComfortPolicy.Action> actions = new ArrayList<ComfortPolicy.Action>();
        List<String> notes = new ArrayList<String>();
        for (Map.Entry<String, Integer> e : settled.entrySet()) {
            String k = e.getKey();
            int want = e.getValue();
            Integer before = lastDesired.get(k);
            Integer now0 = cur.get(k);
            if (before != null && before == want) continue;
            // only controls still where Comfort's last plan put them (a two-level rear seat reads 2 for High)
            if (before == null || now0 == null || !same(k, now0, before)) continue;
            if (same(k, now0, want)) continue;
            ComfortPolicy.Action a = action(k, want, now0);
            if (a != null) {
                actions.add(a);
                notes.add(describe(k, want));
            }
        }
        lastDesired = settled;
        candidate = null;
        if (actions.isEmpty()) return Result.NOTHING;
        String label = metric ? ComfortPolicy.formatTenths(temp) + "°C" : Math.round(temp) + "°F";
        return new Result(APPLY, null, actions, "Outside now " + label + ": " + join(notes));
    }

    // ---- what the thresholds and seat policies ask for at a temperature ----

    static Map<String, Integer> desired(ComfortConfig cfg, float t, boolean metric,
            OccupantSignalProbe.PassengerPresence presence, OccupantSignalProbe.SeatCapabilities caps) {
        Map<String, Integer> out = new LinkedHashMap<String, Integer>();
        if (!cfg.climateEnabled) return out;
        int heat = 0, vent = 0;
        boolean wheelOn;
        if (metric) {
            if (t <= cfg.heatHighC) heat = 3;
            else if (t <= cfg.heatMedC) heat = 2;
            else if (t <= cfg.heatLowC) heat = 1;
            if (heat == 0 && cfg.ventEnabled && t >= cfg.ventLowC) vent = t >= cfg.ventHighC ? 3 : t >= cfg.ventMedC ? 2 : 1;
            wheelOn = t <= cfg.wheelC;
        } else {
            if (t <= cfg.heatHighF) heat = 3;
            else if (t <= cfg.heatMedF) heat = 2;
            else if (t <= cfg.heatLowF) heat = 1;
            if (heat == 0 && cfg.ventEnabled && t >= cfg.ventLowF) vent = t >= cfg.ventHighF ? 3 : t >= cfg.ventMedF ? 2 : 1;
            wheelOn = t <= cfg.wheelF;
        }
        boolean ventOk = caps != null && caps.isFrontVentSupported();
        if (!ventOk) vent = 0;
        out.put("driver", heat > 0 ? heat : -vent);
        boolean passengerThere = !cfg.passengerAutoDetect
                || (presence != null && presence.available && presence.occupied);
        if (!ComfortConfig.POLICY_OFF.equals(cfg.passengerPolicy) && passengerThere) {
            out.put("passenger", heat > 0
                    ? ComfortPolicy.followerLevel(heat, cfg.passengerPolicy)
                    : -ComfortPolicy.followerLevel(vent, cfg.passengerPolicy));
        }
        if (caps != null && caps.isRearLeftHeatSupported() && !ComfortConfig.POLICY_OFF.equals(cfg.rearLeftPolicy)) {
            out.put("rear_left", ComfortPolicy.followerLevel(heat, cfg.rearLeftPolicy));
        }
        if (caps != null && caps.isRearRightHeatSupported() && !ComfortConfig.POLICY_OFF.equals(cfg.rearRightPolicy)) {
            out.put("rear_right", ComfortPolicy.followerLevel(heat, cfg.rearRightPolicy));
        }
        if (cfg.wheelEnabled) out.put("wheel", wheelOn ? 1 : 0);
        return out;
    }

    // ---- what the car shows ----

    /** every seat the car has, and the wheel; a control that doesn't read is left out */
    static Map<String, Integer> observe(Map<String, String> r, OccupantSignalProbe.SeatCapabilities caps) {
        Map<String, Integer> out = new LinkedHashMap<String, Integer>();
        if (r == null) return out;
        boolean ventOk = caps != null && caps.isFrontVentSupported();
        seat(out, r, "driver", ventOk);
        seat(out, r, "passenger", ventOk);
        if (caps == null || caps.isRearLeftHeatSupported()) seat(out, r, "rear_left", false);
        if (caps == null || caps.isRearRightHeatSupported()) seat(out, r, "rear_right", false);
        String w = r.get("wheel_heat");
        if ("1".equals(w)) out.put("wheel", 1);
        else if ("0".equals(w)) out.put("wheel", 0);
        return out;
    }

    private static void seat(Map<String, Integer> out, Map<String, String> r, String k, boolean vent) {
        int h = num(r.get("seat_heat." + k));
        if (h < 0) return;
        int v = vent ? num(r.get("seat_vent." + k)) : 0;
        out.put(k, h > 0 ? h : (v > 0 ? -v : 0));
    }

    private static int num(String s) {
        if (s == null) return -1;
        try {
            return Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** equal states; a rear seat with two heat levels reads 2 for High, so 2 and 3 count as the same there */
    static boolean same(String k, int a, int b) {
        if (a == b) return true;
        return k.startsWith("rear") && a >= 2 && b >= 2;
    }

    static ComfortPolicy.Action action(String k, int want, int current) {
        if ("wheel".equals(k)) return new ComfortPolicy.Action("wheel_heat", want == 1 ? "on" : "off", "");
        if (want > 0) return new ComfortPolicy.Action("seat_heat", k, ComfortPolicy.levelName(want));
        if (want < 0) return new ComfortPolicy.Action("seat_vent", k, ComfortPolicy.levelName(-want));
        return new ComfortPolicy.Action(current < 0 ? "seat_vent" : "seat_heat", k, "off");
    }

    private static String describe(String k, int want) {
        String who = "wheel".equals(k) ? "wheel" : k.replace('_', ' ');
        if ("wheel".equals(k)) return "wheel " + (want == 1 ? "on" : "off");
        if (want == 0) return who + " off";
        return who + (want > 0 ? " heat " : " vent ") + ComfortPolicy.levelName(Math.abs(want));
    }

    private static String join(List<String> parts) {
        StringBuilder b = new StringBuilder();
        for (String p : parts) b.append(b.length() == 0 ? "" : ", ").append(p);
        return b.toString();
    }

    static String controlName(String k) {
        return "wheel".equals(k) ? "the steering wheel heat" : "the " + k.replace('_', ' ') + " seat";
    }
}
