package io.github.kombatant.comfortreloaded;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * "Follow outside temperature" (off by default): after the start-of-drive climate has run, keeps the seats and
 * the wheel in step with the outside temperature for the rest of the drive, using the same thresholds and seat
 * policies as the start. Plain Java, so the host tests can drive it.
 *
 * Rules:
 * - A seat or the wheel comes on (or up) at its threshold, as at the start of the drive; it goes off (or down)
 *   only once the temperature is a margin (1 °C / 2 °F) past the threshold, so a reading hovering on a threshold
 *   doesn't toggle it. Either way the change has to hold for a minute. If the temperature moves on the same way
 *   during that minute (it keeps dropping past another threshold), the minute keeps running and what applies at
 *   its end is what the temperature then asks for; it starts again only if things go the other way.
 * - Only seats and the wheel that are still where Comfort put them are changed (a seat Bluelink set higher at
 *   the start is left as it is).
 * - A manual change takes just that seat (both heat and ventilation) or the wheel out of automation until boot.
 *
 * Seat states are encoded as numbers: heat level 1..3, ventilation -1..-3, off 0; the wheel 1 on / 0 off.
 */
final class TempFollower {
    static final long GRACE_MS = 15000L;    // after Comfort changes something, the car's readings settle
    static final long STABLE_MS = 60000L;   // a new temperature band must hold this long

    static final int NONE = 0, MANUAL = 1, APPLY = 2;

    /** a failed change (daemon restarting, car busy) is tried again this many times per control and drive */
    static final int MAX_RETRIES = 3;

    static final class Result {
        final int type;
        final String control;                       // MANUAL: which seat or the wheel changed
        final List<ComfortPolicy.Action> actions;   // APPLY
        final List<String> keys;                    // APPLY: the control each action is for
        final String summary;                       // APPLY
        final String detail;                        // MANUAL: "was X, now Y"

        Result(int type, String control, List<ComfortPolicy.Action> actions, List<String> keys, String summary,
                String detail) {
            this.type = type;
            this.control = control;
            this.actions = actions;
            this.keys = keys;
            this.summary = summary;
            this.detail = detail;
        }

        static final Result NOTHING = new Result(NONE, null, null, null, null, null);
    }

    private Map<String, Integer> baseline;      // what the controls showed once Comfort's last change settled
    private Map<String, Integer> lastDesired;   // what Comfort last put (or found) each control at
    private Map<String, Integer> candidate;
    private long candidateSince;
    private long graceUntil;
    private final Set<String> manualControls = new HashSet<String>();
    private final Set<String> twoStepSeats = new HashSet<String>();
    private final Map<String, Integer> stepFrom = new LinkedHashMap<String, Integer>();   // last APPLY: key -> before
    private final Map<String, Integer> failures = new LinkedHashMap<String, Integer>();
    private String event;   // something worth a log line since the last takeEvent()

    synchronized void restart(long now) {
        manualControls.clear();
        twoStepSeats.clear();
        reset();
        graceUntil = now + GRACE_MS;
    }

    synchronized boolean isManual(String key) {
        return manualControls.contains(key);
    }

    synchronized ComfortPolicy.Plan automaticPlan(ComfortPolicy.Plan plan) {
        if (manualControls.isEmpty()) return plan;
        List<ComfortPolicy.Action> actions = new ArrayList<ComfortPolicy.Action>();
        List<String> summary = new ArrayList<String>();
        for (ComfortPolicy.Action action : plan.actions) {
            String key = "wheel_heat".equals(action.command) ? "wheel" : action.target;
            if (manualControls.contains(key)) continue;
            actions.add(action);
            summary.add(action.toString().replace('_', ' '));
        }
        if (actions.size() == plan.actions.size()) return plan;
        return new ComfortPolicy.Plan(actions, actions.isEmpty() ? "Keeping manual settings" : join(summary));
    }

    /**
     * A change from the last APPLY didn't go through (a transient error): put that control back to what it was,
     * so the next step tries again, up to {@link #MAX_RETRIES} times per control and drive.
     */
    synchronized void onStepFailed(String key) {
        Integer before = stepFrom.get(key);
        if (before == null || lastDesired == null) return;
        Integer n = failures.get(key);
        int tries = n == null ? 1 : n + 1;
        failures.put(key, tries);
        if (tries > MAX_RETRIES) {
            note(describeControl(key) + ": giving up after " + MAX_RETRIES + " failed tries");
            return;
        }
        lastDesired.put(key, before);
        note(describeControl(key) + ": change failed, will try again (" + tries + "/" + MAX_RETRIES + ")");
    }

    /** the latest event for the log (a new plan, a step waiting to apply, a retry), or null; clears it */
    synchronized String takeEvent() {
        String e = event;
        event = null;
        return e;
    }

    private void note(String e) {
        event = event == null ? e : event + "; " + e;
    }

    synchronized void onComfortApplied(long now) {
        candidate = null;
        graceUntil = now + GRACE_MS;
    }

    synchronized void onTwoStepFallback(String key) {
        twoStepSeats.add(key);
    }

    private boolean matchesPlan(String key, int actual, int planned) {
        if (twoStepSeats.contains(key) && Math.abs(planned) == 2) return actual == planned / 2;
        return same(key, actual, planned);
    }

    synchronized void onComfortApplied(long now, Map<String, String> verified,
            OccupantSignalProbe.SeatCapabilities caps) {
        stepFrom.clear();
        baseline = verified == null ? null : observe(verified, caps);
        onComfortApplied(now);
    }

    /** the option is off or no drive is active */
    synchronized void reset() {
        baseline = null;
        lastDesired = null;
        candidate = null;
        stepFrom.clear();
        failures.clear();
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

        cur.keySet().removeAll(manualControls);
        if (baseline == null) baseline = new LinkedHashMap<String, Integer>();
        Result change = Result.NOTHING;
        for (Map.Entry<String, Integer> e : cur.entrySet()) {
            String key = e.getKey();
            Integer was = baseline.put(key, e.getValue());
            Integer expected = stepFrom.remove(key) != null && lastDesired != null ? lastDesired.get(key) : null;
            if (was == null || was.equals(e.getValue())) continue;
            if (expected != null && matchesPlan(key, e.getValue(), expected)) continue;
            manualControls.add(key);
            if (lastDesired != null) lastDesired.remove(key);
            if (candidate != null) candidate.remove(key);
            String detail = "was " + stateName(key, was) + ", now " + stateName(key, e.getValue());
            note(describeControl(key) + " manual until next boot (" + detail + ")");
            if (change.type == NONE) change = new Result(MANUAL, key, null, null, null, detail);
        }

        if (!cfg.followTemp || !tempOk) {
            if (!cfg.followTemp) lastDesired = null;
            candidate = null;   // a gap in the temperature doesn't count towards the minute
            return change;
        }
        if (lastDesired == null) {
            start(cfg, temp, metric, presence, caps, cur);
            return change;
        }

        // a control with no plan yet (it didn't read when follow started, or it was just switched on in the
        // settings) starts from what it shows now, like at the start
        Map<String, Integer> now1 = desired(cfg, temp, metric, presence, caps);
        now1.keySet().removeAll(manualControls);
        takeOn(now1, cur);

        // what the thresholds want: switching on or up at the threshold, like the start of the drive; switching
        // off or down only once the temperature is a margin past it, so a hovering reading changes nothing. A
        // change that is already waiting is held the same way: it's dropped only once the temperature is a margin
        // back past its threshold, so a reading bouncing on a threshold doesn't restart the minute.
        float m = metric ? 1f : 2f;
        Map<String, Integer> colder = desired(cfg, temp - m, metric, presence, caps);
        Map<String, Integer> warmer = desired(cfg, temp + m, metric, presence, caps);
        Map<String, Integer> settled = new LinkedHashMap<String, Integer>();
        for (Map.Entry<String, Integer> e : now1.entrySet()) {
            String k = e.getKey();
            Integer keep = lastDesired.get(k);
            if (keep == null) continue;   // never read yet: nothing to step from
            Integer waiting = candidate == null ? null : candidate.get(k);
            settled.put(k, withMargin(waiting != null ? waiting : keep, e.getValue(), colder.get(k), warmer.get(k)));
        }
        String label = metric ? ComfortPolicy.formatTenths(temp) + "°C" : Math.round(temp) + "°F";
        if (settled.equals(lastDesired)) {
            if (candidate != null) note("back within the thresholds at " + label + ", nothing to change");
            candidate = null;
            return change;
        }
        if (candidate == null || !sameWay(lastDesired, candidate, settled)) {
            candidate = settled;
            candidateSince = now;
            note("at " + label + " the thresholds want " + diff(lastDesired, settled)
                    + "; changing it if that holds for " + STABLE_MS / 1000 + " s");
            return change;
        }
        if (!candidate.equals(settled)) {
            // the temperature moved on the same way (further, or back but not past a threshold's margin): the
            // minute keeps running, and what applies is what the temperature asks for when it's up
            candidate = settled;
            long left = Math.max(0L, STABLE_MS - (now - candidateSince));
            note("at " + label + " the thresholds now want " + diff(lastDesired, settled)
                    + "; changing it in " + (left + 999) / 1000 + " s");
        }
        if (now - candidateSince < STABLE_MS) return change;

        List<ComfortPolicy.Action> actions = new ArrayList<ComfortPolicy.Action>();
        List<String> keys = new ArrayList<String>();
        List<String> notes = new ArrayList<String>();
        stepFrom.clear();
        for (Map.Entry<String, Integer> e : settled.entrySet()) {
            String k = e.getKey();
            int want = e.getValue();
            Integer before = lastDesired.get(k);
            Integer now0 = cur.get(k);
            if (before == want) continue;
            if (now0 == null) {
                // the control doesn't read right now: keep the old plan for it so the step isn't lost
                e.setValue(before);
                note(describeControl(k) + " doesn't read right now; trying again later");
                continue;
            }
            // only controls still where Comfort's last plan put them (a two-level rear seat reads 2 for High)
            if (!matchesPlan(k, now0, before)) continue;
            if (matchesPlan(k, now0, want)) continue;
            ComfortPolicy.Action a = action(k, want, now0);
            if (a != null) {
                actions.add(a);
                keys.add(k);
                notes.add(describe(k, want));
                stepFrom.put(k, before);
            }
        }
        lastDesired = settled;
        candidate = null;
        if (actions.isEmpty()) return change;
        return new Result(APPLY, null, actions, keys, "Outside now " + label + ": " + join(notes), null);
    }

    /**
     * Follow just started (a new drive, or the option was turned on): what the controls are at now is the
     * starting point (one that doesn't read gets its starting point when it first does), except where they already give at least what the thresholds ask for. So a seat that's off
     * while it's already cold gets turned on, and a seat someone set higher than the thresholds is left alone.
     */
    private void start(ComfortConfig cfg, float temp, boolean metric,
            OccupantSignalProbe.PassengerPresence presence, OccupantSignalProbe.SeatCapabilities caps,
            Map<String, Integer> cur) {
        Map<String, Integer> want = desired(cfg, temp, metric, presence, caps);
        want.keySet().removeAll(manualControls);
        lastDesired = new LinkedHashMap<String, Integer>();
        takeOn(want, cur);
        String label = metric ? ComfortPolicy.formatTenths(temp) + "°C" : Math.round(temp) + "°F";
        String pending = diff(lastDesired, want);
        note("following from " + label + ": " + states(cur)
                + (pending.isEmpty() ? "" : "; the thresholds want " + pending));
    }

    /**
     * Where a control goes from {@code keep} when the thresholds want {@code want} now, {@code colder} a margin
     * colder and {@code warmer} a margin warmer. More heat, ventilation or the wheel come on at the threshold;
     * heat (and the wheel) goes off or down only as far as it would a margin colder, ventilation only as far as
     * it would a margin warmer.
     */
    static int withMargin(int keep, int want, Integer colder, Integer warmer) {
        if (keep > 0 && want < keep) return Math.max(want, Math.min(keep, colder == null ? want : colder));
        if (keep < 0 && want > keep) return Math.min(want, Math.max(keep, warmer == null ? want : warmer));
        return want;
    }

    /**
     * Whether {@code next} changes things from {@code from} the same way as {@code waiting} does: every control
     * either stays where it is or moves the same way (all colder: more heat, less ventilation, wheel on; or all
     * warmer). Each control's number only goes up as it gets colder, so the sign of the difference is the way.
     */
    static boolean sameWay(Map<String, Integer> from, Map<String, Integer> waiting, Map<String, Integer> next) {
        int way = 0;
        for (Map<String, Integer> m : Arrays.asList(waiting, next)) {
            for (Map.Entry<String, Integer> e : m.entrySet()) {
                Integer base = from.get(e.getKey());
                if (base == null) continue;
                int d = Integer.signum(e.getValue() - base);
                if (d == 0) continue;
                if (way != 0 && d != way) return false;
                way = d;
            }
        }
        return true;
    }

    /** give each wanted control that reads and has no plan yet its starting point */
    private void takeOn(Map<String, Integer> want, Map<String, Integer> cur) {
        for (Map.Entry<String, Integer> e : startingPoint(want, cur).entrySet()) {
            String k = e.getKey();
            if (cur.containsKey(k) && !lastDesired.containsKey(k)) lastDesired.put(k, e.getValue());
        }
    }

    static Map<String, Integer> startingPoint(Map<String, Integer> want, Map<String, Integer> cur) {
        Map<String, Integer> out = new LinkedHashMap<String, Integer>();
        for (Map.Entry<String, Integer> e : want.entrySet()) {
            String k = e.getKey();
            int w = e.getValue();
            Integer c = cur.get(k);
            out.put(k, c == null || same(k, c, w) || covers(c, w) ? w : c);
        }
        return out;
    }

    /** {@code have} gives at least what {@code want} asks for (when it asks for nothing, anything will do) */
    static boolean covers(int have, int want) {
        if (want == 0) return true;
        return want > 0 ? have >= want : have <= want;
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

    static String describeControl(String k) {
        return "wheel".equals(k) ? "wheel" : k.replace('_', ' ') + " seat";
    }

    static String stateName(String k, int v) {
        if ("wheel".equals(k)) return v == 1 ? "on" : "off";
        if (v == 0) return "off";
        return (v > 0 ? "heat " : "vent ") + ComfortPolicy.levelName(Math.abs(v));
    }

    /** "driver heat low, wheel off" */
    private static String states(Map<String, Integer> m) {
        List<String> parts = new ArrayList<String>();
        for (Map.Entry<String, Integer> e : m.entrySet()) parts.add(describe(e.getKey(), e.getValue()));
        return parts.isEmpty() ? "no seat or wheel reads" : join(parts);
    }

    /** the controls whose value differs, as "wheel on, driver heat low" */
    private static String diff(Map<String, Integer> from, Map<String, Integer> to) {
        List<String> parts = new ArrayList<String>();
        for (Map.Entry<String, Integer> e : to.entrySet()) {
            Integer f = from.get(e.getKey());
            if (f == null || !same(e.getKey(), f, e.getValue())) parts.add(describe(e.getKey(), e.getValue()));
        }
        return join(parts);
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
