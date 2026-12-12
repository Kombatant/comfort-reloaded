package io.github.kombatant.comfortreloaded;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;

/**
 * The car's own services, called by method name. The names come from Open-HMG/HMG-API's framework map
 * (AGPL-3.0), where each is found on all 20 firmware builds it maps.
 * Runs inside {@link WelcomeDaemon} as UID 1000; nothing here sends CAN frames of its own.
 *
 *   seat heat/vent  IUSMService.setFrontSeatHeatDrvStep / AstStep, setRearSeatHeatLeftStep / RightStep (int step)
 *   seat state      IBCMService.get{Drv,Ast,RL,RR}SeatHeatState / ...Option
 *   wheel heat      IVRService.set_StrgWhlHeated_Cmd_AVN (int 0/1)
 *   rear window     IVRService.set_RrDefogger_Cmd_AVN (int 0/1; the stock voice command's call, seen working on a
 *                   Gen5W Ioniq 6 by carplay-ultra-lite-gen5w; confirmed on the Sportage PHEV with the car on)
 *   front defrost   IDATCService.getVRClimateStatus (DATCFlag.FRONT_DEFOG, 10) -> 0/1;
 *                   setVRClimateStatus (FRONT_DEFOG, 1|0, 0), or setFrontClimateControl (FRONT_DEFOG, 1|0)
 *   front windows   IVRService.set_DrvWDW_Cmd_AVN / set_AstWDW_Cmd_AVN (int: 6 close fully, 5 open, 4 half, 3 a little;
 *                   the stock voice command's values). Confirmed on the Sportage PHEV with the car on and right
 *                   after it is switched off; about a minute later the car ignores it.
 *   window state    IBCMService.getDrvWdwOpenState / getAstWdwOpenState (logged only)
 *   startup notice  IMicomFactoryService.hideConsentScreen ()
 *   gear in P       ISystemService.getGearPStatus ()
 *   EV ready        IHEVService.getHEVStatus (HEVManager.HEVFlag.EV_RDY)
 *   charging        ITM_HSCANService.getChargingStatus ()
 *   outside temp, wheel heat and rear window state: pushed by DATC / BCM listeners ({@link CabinPushBridge})
 */
final class GenFiveCar implements CarCommands.Car {
    private final OccupantSignalProbe.PushTelemetrySource push;
    private final CarSettings settings;
    private final Map<String, Object> services = new HashMap<String, Object>();
    private final Map<String, Method> methods = new HashMap<String, Method>();
    private int evReadyFlag = Integer.MIN_VALUE;
    private int frontDefogFlag = Integer.MIN_VALUE;
    private volatile int noticeGen;

    GenFiveCar(OccupantSignalProbe.PushTelemetrySource push, CarSettings settings) {
        this.push = push;
        this.settings = settings;
    }

    // ---- services ----

    private static final String[][] SERVICES = {
        // key, com.hkmc.Service field, fallback name, interface
        { "bcm", "BCM_SERVICE", "com.hkmc.micom.bcm", "com.hkmc.bcm.IBCMService" },
        { "datc", "DATC_SERVICE", "com.hkmc.micom.datc", "com.hkmc.datc.IDATCService" },
        { "system", "SYSTEM_SERVICE", "com.hkmc.micom.system", "com.hkmc.micom.ISystemService" },
        { "usm", "USM_SERVICE", "com.hkmc.micom.usm", "com.hkmc.usm.IUSMService" },
        { "vr", "VR_SERVICE", "com.hkmc.micom.vr", "com.hkmc.vr.IVRService" },
        { "hev", "HEV_SERVICE", "com.hkmc.micom.hev", "com.hkmc.hev.IHEVService" },
        { "factory", "FACTORY_SERVICE", "com.hkmc.micom.factory", "com.hkmc.factory.IMicomFactoryService" },
    };

    private synchronized Object service(String key) throws Exception {
        Object s = services.get(key);
        if (s != null) return s;
        if ("hscan".equals(key)) {
            s = bind(hcanLoader(), "com.hkmc.telematics.hscan.tm_interface.TM_HSCANAdapter", "TM_HSCAN_SERVICE",
                    "tm_hscan_service", "com.hkmc.telematics.hscan.tm_interface.ITM_HSCANService");
        } else {
            for (String[] row : SERVICES) {
                if (row[0].equals(key)) {
                    s = bind(GenFiveCar.class.getClassLoader(), "com.hkmc.Service", row[1], row[2], row[3]);
                    break;
                }
            }
        }
        if (s == null) throw new IllegalStateException("the car's " + key + " service isn't up");
        services.put(key, s);
        return s;
    }

    static Object bind(ClassLoader cl, String holder, String field, String fallback, String iface) throws Exception {
        String name = null;
        try {
            Object v = Class.forName(holder, true, cl).getField(field).get(null);
            if (v instanceof String && !((String) v).trim().isEmpty()) name = ((String) v).trim();
        } catch (Throwable ignored) {
        }
        if (name == null) name = fallback;
        if (name == null) return null;
        Class<?> sm = Class.forName("android.os.ServiceManager");
        Object binder = sm.getMethod("getService", String.class).invoke(null, name);
        if (binder == null) return null;
        Class<?> ib = Class.forName("android.os.IBinder");
        Class<?> stub = Class.forName(iface + "$Stub", true, cl);
        return stub.getMethod("asInterface", ib).invoke(null, binder);
    }

    private static ClassLoader hcanLoader() {
        return HcanJar.loader();   // one per process: see HcanJar
    }

    /** calls a method by name; a service that died is looked up again next time */
    private Object call(String key, String method, Object... args) throws Exception {
        Object target = service(key);
        Method m;
        String id = key + "." + method + "/" + args.length;
        synchronized (this) {
            m = methods.get(id);
            if (m == null) {
                for (Class<?> c = target.getClass(); c != null && m == null; c = c.getSuperclass()) {
                    for (Class<?> i : c.getInterfaces()) {
                        m = find(i, method, args.length);
                        if (m != null) break;
                    }
                }
                if (m == null) m = find(target.getClass(), method, args.length);
                if (m == null) throw new NoSuchMethodException(method + " isn't on this firmware's " + key + " service");
                methods.put(id, m);
            }
        }
        try {
            return m.invoke(target, args);
        } catch (InvocationTargetException e) {
            synchronized (this) {
                services.remove(key);
            }
            Throwable c = e.getCause();
            throw c instanceof Exception ? (Exception) c : e;
        }
    }

    private static Method find(Class<?> c, String name, int argc) {
        for (Method m : c.getMethods()) {
            if (m.getName().equals(name) && m.getParameterTypes().length == argc) return m;
        }
        return null;
    }

    private static int num(Object o) {
        if (o instanceof Number) return ((Number) o).intValue();
        if (o instanceof Boolean) return ((Boolean) o).booleanValue() ? 1 : 0;
        return Integer.MIN_VALUE;
    }

    private int callInt(String key, String method, Object... args) {
        try {
            return num(call(key, method, args));
        } catch (Throwable t) {
            return Integer.MIN_VALUE;
        }
    }

    // ---- readings (names and value formats the engine expects) ----

    // Raw values outside the known range read as unknown (null -> "-"), as upstream does: an
    // uninitialised gear must not look like "out of P" (it would end the startup-notice retries
    // early) and a 255 charging sentinel must not look like charging.

    /** gear P status: 1 in P, 0 out of P, anything else unknown */
    static String gearText(int g) {
        return g == 1 ? "1" : (g == 0 ? "0" : null);
    }

    /** HSCAN charging status 0..254; 255 (0xff) is the "no value" sentinel */
    static String chargingText(int c) {
        return c >= 0 && c < 0xff ? String.valueOf(c) : null;
    }

    /** BCM seat heat state; negative means the call returned nothing usable */
    static String seatStateText(int st) {
        return st >= 0 ? String.valueOf(st) : null;
    }

    /** a reading as text, or "-" when the car doesn't answer */
    String read(String name) {
        try {
            String v = readOrNull(name);
            return v == null || v.isEmpty() ? "-" : v;
        } catch (Throwable t) {
            return "-";
        }
    }

    private String readOrNull(String name) throws Exception {
        if ("gear.park".equals(name)) return gearText(callInt("system", "getGearPStatus"));
        if ("charging".equals(name)) return chargingText(callInt("hscan", "getChargingStatus"));
        if ("hv.ready".equals(name)) {
            int v = hev(evReadyFlag());
            return v < 0 ? null : String.valueOf(v);
        }
        if (name.startsWith("seat_heat.") || name.startsWith("seat_vent.") || name.startsWith("seat_state.")) {
            String seat = name.substring(name.indexOf('.') + 1);
            String id = bcmSeat(seat);
            if (id == null) return null;
            int st = callInt("bcm", "get" + id + "SeatHeatState");
            if (st == Integer.MIN_VALUE) return null;
            if (name.startsWith("seat_state.")) return seatStateText(st);
            if (st == 0 || st == 0xf || st < 0) return null;   // not known yet / invalid
            if (name.startsWith("seat_heat.")) {
                if (st < 6 || st > 8) return "0";
                boolean two = callInt("bcm", "get" + id + "SeatHeatOption") == CarCommands.TWO_STEP;
                return String.valueOf(two ? (st == 6 ? 1 : 2) : st - 5);
            }
            return String.valueOf(st >= 3 && st <= 5 ? st - 2 : 0);
        }
        if ("wheel_heat".equals(name)) return push == null ? null : push.wheelHeat();
        if ("rear_defog".equals(name)) return push == null ? null : push.rearDefog();
        if ("front_defog".equals(name)) {
            return onOffText(callInt("datc", "getVRClimateStatus", Integer.valueOf(frontDefogFlag())));
        }
        if ("outside_temp_f".equals(name)) return push == null ? null : push.outsideTempF();
        if ("outside_temp".equals(name)) return push == null ? null : push.outsideTempC();
        return null;
    }

    /** DATC's front defrost: 1 on, 0 off; anything else (-1 before the climate reports) is unknown */
    static String onOffText(int v) {
        return v == 1 ? "1" : (v == 0 ? "0" : null);
    }

    /** DATCFlag.FRONT_DEFOG (10 on every Gen5W build seen) */
    private synchronized int frontDefogFlag() {
        if (frontDefogFlag == Integer.MIN_VALUE) {
            try {
                frontDefogFlag = Class.forName("com.hkmc.datc.DATCFlag").getField("FRONT_DEFOG").getInt(null);
            } catch (Throwable t) {
                frontDefogFlag = 10;
            }
        }
        return frontDefogFlag;
    }

    private synchronized int evReadyFlag() throws Exception {
        if (evReadyFlag == Integer.MIN_VALUE) {
            evReadyFlag = Class.forName("com.hkmc.hev.HEVManager$HEVFlag").getField("EV_RDY").getInt(null);
        }
        return evReadyFlag;
    }

    private int hev(int flag) {
        int v = callInt("hev", "getHEVStatus", Integer.valueOf(flag));
        return v == Integer.MIN_VALUE || v == 0xffff ? -1 : v;   // 0xffff: the car's "invalid"
    }

    static String bcmSeat(String seat) {
        return "driver".equals(seat) ? "Drv" : "passenger".equals(seat) ? "Ast"
                : "rear_left".equals(seat) ? "RL" : "rear_right".equals(seat) ? "RR" : null;
    }

    // ---- CarCommands.Car ----

    @Override
    public boolean park() {
        return callInt("system", "getGearPStatus") == 1;
    }

    @Override
    public int seatOption(String seat) {
        String id = bcmSeat(seat);
        if (id == null) return -1;
        int v = callInt("bcm", "get" + id + "SeatHeatOption");
        return v == Integer.MIN_VALUE ? -1 : v;
    }

    @Override
    public void seatStep(String seat, int step) throws Exception {
        String m = "driver".equals(seat) ? "setFrontSeatHeatDrvStep"
                : "passenger".equals(seat) ? "setFrontSeatHeatAstStep"
                : "rear_left".equals(seat) ? "setRearSeatHeatLeftStep" : "setRearSeatHeatRightStep";
        call("usm", m, Integer.valueOf(step));
    }

    @Override
    public void wheelHeat(int on) throws Exception {
        call("vr", "set_StrgWhlHeated_Cmd_AVN", Integer.valueOf(on));
    }

    @Override
    public void rearDefog(int on) throws Exception {
        call("vr", "set_RrDefogger_Cmd_AVN", Integer.valueOf(on));
    }

    /** the climate's own command (as the voice control uses); setFrontClimateControl only if a firmware lacks it */
    @Override
    public void frontDefog(int on) throws Exception {
        Integer flag = Integer.valueOf(frontDefogFlag());
        try {
            call("datc", "setVRClimateStatus", flag, Integer.valueOf(on), Integer.valueOf(0));
        } catch (NoSuchMethodException e) {
            call("datc", "setFrontClimateControl", flag, Integer.valueOf(on));
        }
    }

    /** hide, then confirm a few times while still in P (the screen can come back right after boot) */
    static final int WINDOW_CLOSE = 6;

    @Override
    public void closeWindow(String side) throws Exception {
        if ("driver".equals(side)) {
            call("vr", "set_DrvWDW_Cmd_AVN", Integer.valueOf(WINDOW_CLOSE));
        } else if ("passenger".equals(side)) {
            call("vr", "set_AstWDW_Cmd_AVN", Integer.valueOf(WINDOW_CLOSE));
        } else {
            throw new IllegalArgumentException("no window " + side);
        }
    }

    /** the body control's open state of a front window as text for the log, "-" when it doesn't answer */
    String windowState(String side) {
        int v = callInt("bcm", "driver".equals(side) ? "getDrvWdwOpenState" : "getAstWdwOpenState");
        return v == Integer.MIN_VALUE ? "-" : String.valueOf(v);
    }

    @Override
    public void hideStartupNotice() throws Exception {
        final int gen = ++noticeGen;
        call("factory", "hideConsentScreen");
        Thread t = new Thread("startup-notice-confirm") {
            @Override
            public void run() {
                long[] gaps = { 150, 250, 400, 700, 1100 };
                for (long g : gaps) {
                    try {
                        Thread.sleep(g);
                    } catch (InterruptedException e) {
                        return;
                    }
                    if (noticeGen != gen || !park()) return;
                    try {
                        call("factory", "hideConsentScreen");
                    } catch (Throwable ignored) {
                    }
                }
            }
        };
        t.setDaemon(true);
        t.start();
    }

    @Override
    public boolean noticeAllowed() {
        return settings.welcomeDismiss();
    }

    @Override
    public void log(String line) {
        WelcomeDaemon.log(line);
    }
}
