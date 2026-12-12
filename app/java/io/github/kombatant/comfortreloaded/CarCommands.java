package io.github.kombatant.comfortreloaded;

import java.util.Arrays;
import java.util.List;

/**
 * The vehicle commands Comfort Reloaded uses, with their safety guards (ported from Open-HMG/HMG-API's
 * vehicle commands, AGPL-3.0). Plain Java so
 * the host tests can drive it against a fake car; {@link GenFiveCar} is the real one.
 *
 * Answers start with "ok" or "refused:" (or "failed:" when the car's service threw). The refusal
 * texts are fixed because {@link ComfortEngine} and {@link WelcomeDaemon} match on them
 * ("two levels", "isn't in P", "hasn't allowed", "once per start", "no ventilation", "unknown command").
 */
final class CarCommands {
    interface Car {
        /** gear P confirmed by the car (false when unknown) */
        boolean park();

        /** body control's seat option: 1 two heat levels; -1 unknown */
        int seatOption(String seat);

        /** a seat's climate step: 2 off, 3-5 ventilation low-high, 6-8 heat low-high */
        void seatStep(String seat, int step) throws Exception;

        void wheelHeat(int on) throws Exception;

        /** the heated rear window (and mirrors): 1 on, 0 off */
        void rearDefog(int on) throws Exception;

        /** the climate's front defrost (air on the windshield): 1 on, 0 off */
        void frontDefog(int on) throws Exception;

        /** closes a front window fully, as Kia's "close the window" voice command does: "driver" or "passenger" */
        void closeWindow(String side) throws Exception;

        void hideStartupNotice() throws Exception;

        /** the owner's switch: Comfort's "Auto-dismiss startup notice" setting */
        boolean noticeAllowed();

        void log(String line);
    }

    static final int SEAT_OFF = 2, SEAT_LOW = 6, VENT_LOW = 3;
    static final int TWO_STEP = 1;
    static final List<String> SEATS = Arrays.asList("driver", "passenger", "rear_left", "rear_right");
    static final List<String> COMMANDS = Arrays.asList("seat_heat", "seat_vent", "wheel_heat", "rear_defog", "front_defog",
            "window_close", "startup_notice");

    private final Car car;
    private boolean noticeDone;
    private String lastLogged;

    CarCommands(Car car) {
        this.car = car;
    }

    /** a new start (cold boot, QuickBoot resume, screen back from Mobis sleep): the notice may be dismissed again */
    synchronized void onNewSession() {
        noticeDone = false;
    }

    synchronized String run(String cmd, String[] args) {
        String a0 = args.length > 0 ? args[0] : "";
        String a1 = args.length > 1 ? args[1] : "";
        String answer;
        try {
            answer = decide(cmd, a0, a1);
        } catch (Throwable t) {
            Throwable c = t.getCause() != null ? t.getCause() : t;
            answer = "failed: the car's service didn't take it (" + c.getClass().getSimpleName()
                    + (c.getMessage() == null ? "" : ": " + c.getMessage()) + ")";
        }
        StringBuilder b = new StringBuilder(cmd);
        for (String a : args) b.append(' ').append(a);
        String line = b + " -> " + answer;
        if (!line.equals(lastLogged)) {   // retry loops repeat the same refusal: log it once
            car.log(line);
            lastLogged = line;
        }
        return answer;
    }

    private String decide(String cmd, String a0, String a1) throws Exception {
        if ("seat_heat".equals(cmd) || "seat_vent".equals(cmd)) {
            boolean heat = "seat_heat".equals(cmd);
            if (!SEATS.contains(a0)) return "refused: " + cmd + " driver|passenger|rear_left|rear_right off|low|medium|high";
            if (!heat && a0.startsWith("rear")) return "refused: the rear seats have no ventilation";
            int level = "off".equals(a1) ? 0 : "low".equals(a1) ? 1 : "medium".equals(a1) ? 2 : "high".equals(a1) ? 3 : -1;
            if (level < 0) return "refused: off, low, medium or high";
            boolean twoStep = car.seatOption(a0) == TWO_STEP;
            if (twoStep && level == 2) return "refused: this seat has two levels (low, high)";
            int step = level == 0 ? SEAT_OFF : (heat ? SEAT_LOW : VENT_LOW) + level - 1;
            car.seatStep(a0, step);
            return "ok " + a0 + " seat " + (heat ? "heat " : "ventilation ") + a1;
        }
        if ("wheel_heat".equals(cmd)) {
            if (!"on".equals(a0) && !"off".equals(a0)) return "refused: wheel_heat on|off";
            car.wheelHeat("on".equals(a0) ? 1 : 0);
            return "ok wheel heat " + a0;
        }
        if ("rear_defog".equals(cmd)) {
            if (!"on".equals(a0) && !"off".equals(a0)) return "refused: rear_defog on|off";
            car.rearDefog("on".equals(a0) ? 1 : 0);
            return "ok rear window heat " + a0;
        }
        if ("front_defog".equals(cmd)) {
            if (!"on".equals(a0) && !"off".equals(a0)) return "refused: front_defog on|off";
            car.frontDefog("on".equals(a0) ? 1 : 0);
            return "ok front defrost " + a0;
        }
        if ("window_close".equals(cmd)) {
            // close only: Comfort never opens a window
            if (!"driver".equals(a0) && !"passenger".equals(a0)) return "refused: window_close driver|passenger";
            car.closeWindow(a0);
            return "ok " + a0 + " window closing";
        }
        if ("startup_notice".equals(cmd)) {
            if (!"dismiss".equals(a0)) return "refused: startup_notice dismiss";
            if (!car.noticeAllowed()) {
                return "refused: the owner hasn't allowed it (Comfort: Auto-dismiss startup notice is off)";
            }
            if (noticeDone) return "refused: once per start";
            if (!car.park()) return "refused: the car isn't in P";
            car.hideStartupNotice();   // a throw leaves noticeDone false, so the next try isn't "once per start"
            noticeDone = true;
            return "ok startup notice dismissed";
        }
        return "refused: unknown command " + cmd;
    }
}
