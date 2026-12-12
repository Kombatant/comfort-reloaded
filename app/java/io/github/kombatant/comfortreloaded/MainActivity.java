package io.github.kombatant.comfortreloaded;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Map;

/**
 * Comfort's screen in the ccNC style (1920x720 Gen5W, full screen): the ccNC top bar, a category list on the
 * left with the accent bar on the selected one, and plain rows separated by hairlines on the right. Colours,
 * wallpaper and fonts follow the owner's ccNC theme when ccNC is installed ({@link CcncLook}).
 *
 * Categories: Overview (outside temperature, live seats as in ccNC's seat pop-up, recent activity, climate
 * check), Seats & Wheel (automatic climate switches, passenger and rear policies), Thresholds, Startup Notice.
 */
public final class MainActivity extends Activity implements ComfortEngine.Listener {
    private static final int TAB_OVERVIEW = 0;
    private static final int TAB_SEATS = 1;
    private static final int TAB_THRESHOLDS = 2;
    private static final int TAB_STARTUP = 3;
    private static final String[] TAB_NAMES = { "Overview", "Seats & Wheel", "Thresholds", "Startup Notice" };

    private static final String[][] POLICY_OPTIONS = {
        { ComfortConfig.POLICY_OFF, "Off" },
        { ComfortConfig.POLICY_LOWER, "−1 Step" },
        { ComfortConfig.POLICY_MATCH, "Match" }
    };

    private static final String[][] SIDE_OPTIONS = { { "left", "Left" }, { "right", "Right" } };

    private static int activeTab = TAB_OVERVIEW;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private ComfortEngine engine;
    private ComfortConfig current = ComfortConfig.defaults();
    private ComfortEngine.Snapshot lastSnap;
    private float latestAmbientF = Float.NaN;
    private float latestAmbientC = Float.NaN;
    private boolean latestMetric;
    private OccupantSignalProbe.PassengerPresence latestPresence = OccupantSignalProbe.PassengerPresence.UNAVAILABLE;
    private OccupantSignalProbe.CabinState latestCabin = OccupantSignalProbe.CabinState.UNAVAILABLE;
    private OccupantSignalProbe.SeatCapabilities latestCaps = OccupantSignalProbe.SeatCapabilities.UNKNOWN;

    // navigation
    private final View[] pages = new View[4];
    private final TextView[] navLabels = new TextView[4];
    private final View[] navBars = new View[4];

    // overview
    private TextView lblTemp;
    private TextView lblTempSub;
    private TextView chipPower;
    private TextView chipGear;
    private TextView chipLink;
    private CcncViews.SeatCell cellDriver, cellPassenger, cellRearLeft, cellRearRight, cellWheel;
    private LinearLayout seatsRow;
    private Boolean seatsRhd;   // the layout seatsRow was last built for (null = not yet)
    private TextView lblClimateMsg, lblClimateTime, lblWelcomeMsg, lblWelcomeTime;
    private TextView lblRearWindowSub, btnRearWindow, lblFrontDefogSub, btnFrontDefog;
    private boolean rearWindowOn, frontDefogOn;

    // seats & wheel
    private CcncViews.Switch swClimate, swFollow, swWheel, swVent, swToast, swPassengerAuto, swRearDefog, swFrontDefog, swCloseWindows;
    private View rowVent, rowFollow;
    private TextView lblOtherSeatsHeader;
    private TextView lblPassengerSub;
    private CcncViews.Options optPassenger, optRearLeft, optRearRight;
    private View rowPassengerAuto, rowRearLeft, rowRearRight;
    private TextView lblPassengerAutoSub;
    private CcncViews.Options optDriverSide;

    // thresholds
    private CcncViews.Scale scale;
    private TextView lblHeatHigh, lblHeatMed, lblHeatLow, lblWheel, lblVentLow, lblVentMed, lblVentHigh, lblRearDefog, lblFrontDefog;
    private View summerHeader, rowVentLow, rowVentMed, rowVentHigh;

    // startup notice
    private CcncViews.Switch swWelcome;
    private View rowDelay;
    private TextView lblDelay;
    private TextView lblWelcomeMsg2, lblWelcomeTime2;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        CcncLook.apply(this);
        setTheme(android.R.style.Theme_Holo_NoActionBar_Fullscreen);
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        startService(new Intent(this, ComfortService.class).setAction(ComfortService.ACTION_ENSURE_RUNNING));
        engine = ComfortEngine.getInstance(this);
        ComfortEngine.Snapshot initSnap = engine.snapshot();
        current = initSnap.config;
        latestCaps = initSnap.seatCaps;
        latestMetric = initSnap.metricUnits;
        engine.ensureStarted();
        build();
    }

    private void build() {
        setContentView(buildRoot());
        applyHardwareCapabilities();
        selectTab(activeTab);
        updateControls(current);
        if (lastSnap != null) render(lastSnap);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (CcncLook.apply(this)) build();   // the owner changed the ccNC theme meanwhile
        if (engine != null) {
            engine.setUiForeground(true);
            engine.addListener(this);
            engine.requestSettingsReload();
        }
    }

    @Override
    protected void onPause() {
        if (engine != null) {
            engine.flushPendingSettingsSave();
            engine.setUiForeground(false);
            engine.removeListener(this);
        }
        super.onPause();
    }

    @Override
    public void onStateUpdated(final ComfortEngine.Snapshot snap) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                if (!isFinishing()) render(snap);
            }
        });
    }

    // ---- layout ----

    private View buildRoot() {
        FrameLayout root = new FrameLayout(this);
        root.addView(new CcncViews.Bg(this), new FrameLayout.LayoutParams(-1, -1));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(new CcncViews.TopBar(this, "Comfort Reloaded"), new LinearLayout.LayoutParams(-1, d(56)));

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.HORIZONTAL);

        // left: categories, then the back / home pill at the bottom
        FrameLayout left = new FrameLayout(this);
        LinearLayout nav = new LinearLayout(this);
        nav.setOrientation(LinearLayout.VERTICAL);
        nav.setPadding(0, d(6), 0, 0);
        for (int i = 0; i < TAB_NAMES.length; i++) nav.addView(navItem(i), new LinearLayout.LayoutParams(-1, d(66)));
        left.addView(nav, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));
        FrameLayout.LayoutParams pillLp = new FrameLayout.LayoutParams(d(220), d(58), Gravity.BOTTOM | Gravity.LEFT);
        pillLp.bottomMargin = d(24);
        left.addView(CcncViews.navPill(this), pillLp);
        body.addView(left, new LinearLayout.LayoutParams(d(310), -1));

        // right: the selected category's rows
        FrameLayout stage = new FrameLayout(this);
        pages[TAB_OVERVIEW] = scroll(buildOverview());
        pages[TAB_SEATS] = scroll(buildSeats());
        pages[TAB_THRESHOLDS] = scroll(buildThresholds());
        pages[TAB_STARTUP] = scroll(buildStartup());
        for (View p : pages) stage.addView(p, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout.LayoutParams stageLp = new LinearLayout.LayoutParams(0, -1, 1f);
        stageLp.rightMargin = d(48);   // clear of the Gen5W split-screen handle on the right edge
        body.addView(stage, stageLp);

        col.addView(body, new LinearLayout.LayoutParams(-1, 0, 1f));
        root.addView(col, new FrameLayout.LayoutParams(-1, -1));
        return root;
    }

    private View navItem(final int index) {
        FrameLayout item = new FrameLayout(this);
        item.setClickable(true);
        item.setBackground(CcncViews.pressable(0, 0, 0, 0));
        item.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                selectTab(index);
            }
        });
        View bar = new View(this);
        bar.setBackground(CcncViews.rounded(CcncLook.ACCENT, 0, 0, d(3)));
        item.addView(bar, new FrameLayout.LayoutParams(d(5), d(34), Gravity.LEFT | Gravity.CENTER_VERTICAL));
        TextView t = CcncViews.text(this, TAB_NAMES[index], 25f, CcncLook.SUBTEXT, CcncLook.REGULAR);
        t.setSingleLine(true);
        FrameLayout.LayoutParams tl = new FrameLayout.LayoutParams(-2, -2, Gravity.LEFT | Gravity.CENTER_VERTICAL);
        tl.leftMargin = d(34);
        item.addView(t, tl);
        navLabels[index] = t;
        navBars[index] = bar;
        return item;
    }

    private void selectTab(int index) {
        if (index < 0 || index >= pages.length) index = TAB_OVERVIEW;
        activeTab = index;
        for (int i = 0; i < pages.length; i++) {
            boolean sel = i == index;
            pages[i].setVisibility(sel ? View.VISIBLE : View.GONE);
            navBars[i].setVisibility(sel ? View.VISIBLE : View.INVISIBLE);
            navLabels[i].setTextColor(sel ? CcncLook.TEXT : CcncLook.SUBTEXT);
        }
    }

    private ScrollView scroll(View content) {
        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        sv.setOverScrollMode(View.OVER_SCROLL_NEVER);
        sv.addView(content, new FrameLayout.LayoutParams(-1, -2));
        return sv;
    }

    private LinearLayout column() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(d(4), d(4), 0, d(28));
        return c;
    }

    // ---- Overview ----

    private View buildOverview() {
        LinearLayout c = column();

        // outside temperature and the car's state
        LinearLayout hero = new LinearLayout(this);
        hero.setOrientation(LinearLayout.HORIZONTAL);
        hero.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout temp = new LinearLayout(this);
        temp.setOrientation(LinearLayout.VERTICAL);
        lblTemp = CcncViews.text(this, "--°", 46f, CcncLook.TEXT, CcncLook.NUMERIC);
        lblTempSub = CcncViews.text(this, "Outside", 15f, CcncLook.SUBTEXT, CcncLook.REGULAR);
        lblTempSub.setPadding(d(2), d(6), 0, 0);
        temp.addView(lblTemp);
        temp.addView(lblTempSub);
        hero.addView(temp, new LinearLayout.LayoutParams(0, -2, 1f));
        chipPower = chip();
        chipGear = chip();
        chipLink = chip();
        hero.addView(chipPower);
        hero.addView(chipGear, chipLp());
        hero.addView(chipLink, chipLp());
        LinearLayout.LayoutParams heroLp = new LinearLayout.LayoutParams(-1, -2);
        heroLp.topMargin = d(4);
        heroLp.bottomMargin = d(16);
        c.addView(hero, heroLp);

        // the seats, as in ccNC's seat pop-up (laid out by layoutSeats for the driver's side)
        seatsRow = new LinearLayout(this);
        seatsRow.setOrientation(LinearLayout.HORIZONTAL);
        cellDriver = new CcncViews.SeatCell(this, "Driver", false, false);
        cellPassenger = new CcncViews.SeatCell(this, "Passenger", false, true);
        cellRearLeft = new CcncViews.SeatCell(this, "Rear Left", false, false);
        cellRearRight = new CcncViews.SeatCell(this, "Rear Right", false, true);
        cellWheel = new CcncViews.SeatCell(this, "Steering Wheel", true, false);
        layoutSeats(current.rightHandDrive);
        c.addView(seatsRow);

        // front defrost and the heated rear window (and mirrors): one button each, labelled by what it will do
        c.addView(section("Windows"));
        btnFrontDefog = CcncViews.button(this, "Turn On", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (engine != null) engine.requestFrontDefog(!frontDefogOn);
            }
        });
        View frontRow = row("Front defrost", "State not known yet", btnFrontDefog, false);
        lblFrontDefogSub = (TextView) frontRow.getTag();
        c.addView(frontRow);
        btnRearWindow = CcncViews.button(this, "Turn On", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (engine != null) engine.requestRearDefog(!rearWindowOn);
            }
        });
        View rearRow = row("Rear window heat", "State not known yet", btnRearWindow, false);
        lblRearWindowSub = (TextView) rearRow.getTag();
        c.addView(rearRow);

        c.addView(section("Recent activity"));
        lblClimateMsg = new TextView(this);
        lblClimateTime = new TextView(this);
        c.addView(statusRow("Auto climate", lblClimateMsg, lblClimateTime));
        lblWelcomeMsg = new TextView(this);
        lblWelcomeTime = new TextView(this);
        c.addView(statusRow("Startup notice", lblWelcomeMsg, lblWelcomeTime));

        c.addView(row("Climate check", "Apply your thresholds now. The car must be ON (Ignition ON or EV Ready).",
                CcncViews.button(this, "Run Now", new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (engine != null) {
                            engine.triggerClimateNow();
                            Toast.makeText(MainActivity.this, "Running cabin climate check…", Toast.LENGTH_SHORT).show();
                        }
                    }
                }), false));
        return c;
    }

    /** front seats in the order they sit in the car (driver on the left or right); rear and wheel stay put */
    private void layoutSeats(boolean rhd) {
        if (seatsRhd != null && seatsRhd == rhd) return;
        seatsRhd = rhd;
        cellDriver.setRightSide(rhd);
        cellPassenger.setRightSide(!rhd);
        CcncViews.SeatCell[] cells = rhd
                ? new CcncViews.SeatCell[] { cellPassenger, cellDriver, cellRearLeft, cellRearRight, cellWheel }
                : new CcncViews.SeatCell[] { cellDriver, cellPassenger, cellRearLeft, cellRearRight, cellWheel };
        seatsRow.removeAllViews();
        for (int i = 0; i < cells.length; i++) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, d(150), 1f);
            if (i > 0) lp.leftMargin = d(12);
            seatsRow.addView(cells[i], lp);
        }
    }

    private TextView chip() {
        TextView t = CcncViews.text(this, "--", 16f, CcncLook.SUBTEXT, CcncLook.REGULAR);
        t.setGravity(Gravity.CENTER);
        t.setPadding(d(18), 0, d(18), 0);
        t.setMinHeight(d(40));
        t.setCompoundDrawablePadding(d(9));
        t.setBackground(CcncViews.rounded(CcncLook.CARD, CcncLook.BORDER, 1, d(20)));
        return t;
    }

    private LinearLayout.LayoutParams chipLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.leftMargin = d(10);
        return lp;
    }

    private void setChip(TextView chip, String text, int dot) {
        chip.setText(text);
        chip.setTextColor(dot == CcncLook.OFF ? CcncLook.SUBTEXT : CcncLook.TEXT);
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
        g.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        g.setColor(dot);
        g.setSize(d(9), d(9));
        chip.setCompoundDrawablesWithIntrinsicBounds(g, null, null, null);
    }

    // ---- Seats & Wheel ----

    private View buildSeats() {
        LinearLayout c = column();
        c.addView(section("Automatic climate"));
        swClimate = new CcncViews.Switch(this, current.climateEnabled, new CcncViews.OnToggle() {
            @Override
            public void onToggle(boolean on) {
                save(current.withClimateEnabled(on));
            }
        });
        c.addView(row("Auto seat & wheel climate",
                "Checks the outside temperature when the car is started or the cabin is powered while charging", swClimate, true));
        swFollow = new CcncViews.Switch(this, current.followTemp, new CcncViews.OnToggle() {
            @Override
            public void onToggle(boolean on) {
                save(current.withFollowTemp(on));
            }
        });
        rowFollow = row("Follow outside temperature",
                "Adjusts as the temperature changes. A manual change pauses only that seat or the wheel until the head unit restarts",
                swFollow, true);
        c.addView(rowFollow);
        swWheel = new CcncViews.Switch(this, current.wheelEnabled, new CcncViews.OnToggle() {
            @Override
            public void onToggle(boolean on) {
                save(current.withWheelEnabled(on));
            }
        });
        c.addView(row("Steering wheel heat", "Warms the wheel at or below its threshold", swWheel, true));
        swFrontDefog = new CcncViews.Switch(this, current.frontDefogEnabled, new CcncViews.OnToggle() {
            @Override
            public void onToggle(boolean on) {
                save(current.withFrontDefogEnabled(on));
            }
        });
        c.addView(row("Front defrost",
                "Switches the climate's front defrost on at the start of a drive at or below its threshold. "
                        + "You switch it off", swFrontDefog, true));
        swRearDefog = new CcncViews.Switch(this, current.rearDefogEnabled, new CcncViews.OnToggle() {
            @Override
            public void onToggle(boolean on) {
                save(current.withRearDefogEnabled(on));
            }
        });
        c.addView(row("Rear window heat",
                "Switches the heated rear window (and mirrors) on at the start of a drive at or below its threshold. "
                        + "The car switches it off after about 20 minutes", swRearDefog, true));
        swVent = new CcncViews.Switch(this, current.ventEnabled, new CcncViews.OnToggle() {
            @Override
            public void onToggle(boolean on) {
                save(current.withVentEnabled(on));
            }
        });
        rowVent = row("Summer seat ventilation", "Cools the front seats above the summer thresholds", swVent, true);
        c.addView(rowVent);
        swToast = new CcncViews.Switch(this, current.toastOnApply, new CcncViews.OnToggle() {
            @Override
            public void onToggle(boolean on) {
                save(current.withToastOnApply(on));
            }
        });
        c.addView(row("Confirmation message", "Shows a notice on the screen when levels are applied", swToast, true));

        lblOtherSeatsHeader = section("Other seats");
        c.addView(lblOtherSeatsHeader);
        optPassenger = new CcncViews.Options(this, POLICY_OPTIONS, current.passengerPolicy, new CcncViews.OnPick() {
            @Override
            public void onPick(String v) {
                save(current.withPassengerPolicy(v));
            }
        });
        View rp = row("Front passenger", "Heating and ventilation, compared with the driver's level", optPassenger, false);
        lblPassengerSub = (TextView) rp.getTag();
        c.addView(rp);
        swPassengerAuto = new CcncViews.Switch(this, current.passengerAutoDetect, new CcncViews.OnToggle() {
            @Override
            public void onToggle(boolean on) {
                save(current.withPassengerAutoDetect(on));
            }
        });
        rowPassengerAuto = row("Only when a passenger is detected",
                "Uses the seat and seat-belt sensors, and turns on if a passenger sits down later", swPassengerAuto, true);
        lblPassengerAutoSub = (TextView) rowPassengerAuto.getTag();
        c.addView(rowPassengerAuto);
        optRearLeft = new CcncViews.Options(this, POLICY_OPTIONS, current.rearLeftPolicy, new CcncViews.OnPick() {
            @Override
            public void onPick(String v) {
                save(current.withRearLeftPolicy(v));
            }
        });
        rowRearLeft = row("Rear left", "Heating. Two-level seats use Low for Medium", optRearLeft, false);
        c.addView(rowRearLeft);
        optRearRight = new CcncViews.Options(this, POLICY_OPTIONS, current.rearRightPolicy, new CcncViews.OnPick() {
            @Override
            public void onPick(String v) {
                save(current.withRearRightPolicy(v));
            }
        });
        rowRearRight = row("Rear right", "Heating. Two-level seats use Low for Medium", optRearRight, false);
        c.addView(rowRearRight);

        c.addView(section("Windows"));
        swCloseWindows = new CcncViews.Switch(this, current.closeWindowsOnOff, new CcncViews.OnToggle() {
            @Override
            public void onToggle(boolean on) {
                save(current.withCloseWindowsOnOff(on));
            }
        });
        c.addView(row("Close front windows when switched off",
                "Closes the driver's and front passenger's windows the moment you switch the car off, "
                        + "before a door opens", swCloseWindows, true));
        c.addView(section("Car"));
        optDriverSide = new CcncViews.Options(this, SIDE_OPTIONS, current.rightHandDrive ? "right" : "left", new CcncViews.OnPick() {
            @Override
            public void onPick(String v) {
                save(current.withRightHandDrive("right".equals(v)));
            }
        });
        c.addView(row("Driver's seat", "Which side the driver sits on. Sets the seat order and icons on the Overview",
                optDriverSide, false));
        return c;
    }

    // ---- Thresholds ----

    private View buildThresholds() {
        LinearLayout c = column();
        scale = new CcncViews.Scale(this);
        c.addView(scale, new LinearLayout.LayoutParams(-1, -2));

        c.addView(section("Winter heating · at or below"));
        lblHeatHigh = new TextView(this);
        lblHeatMed = new TextView(this);
        lblHeatLow = new TextView(this);
        lblWheel = new TextView(this);
        c.addView(thresholdRow("Driver seat High", "Level 3, the coldest days", lblHeatHigh, 0));
        c.addView(thresholdRow("Driver seat Medium", "Level 2", lblHeatMed, 1));
        c.addView(thresholdRow("Driver seat Low", "Level 1, a mild chill", lblHeatLow, 2));
        c.addView(thresholdRow("Steering wheel heat", "On at or below", lblWheel, 3));
        lblFrontDefog = new TextView(this);
        c.addView(row("Front defrost", "On at or below, at the start of a drive",
                CcncViews.stepper(this, lblFrontDefog, 96, new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        save(current.withAdjustedFrontDefog(-1, latestMetric));
                    }
                }, new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        save(current.withAdjustedFrontDefog(1, latestMetric));
                    }
                }), false));
        lblRearDefog = new TextView(this);
        c.addView(row("Rear window heat", "On at or below, at the start of a drive",
                CcncViews.stepper(this, lblRearDefog, 96, new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        save(current.withAdjustedRearDefog(-1, latestMetric));
                    }
                }, new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        save(current.withAdjustedRearDefog(1, latestMetric));
                    }
                }), false));

        summerHeader = section("Summer ventilation · at or above");
        c.addView(summerHeader);
        lblVentLow = new TextView(this);
        lblVentMed = new TextView(this);
        lblVentHigh = new TextView(this);
        rowVentLow = thresholdRow("Front seats Low", "Level 1, warm", lblVentLow, 4);
        rowVentMed = thresholdRow("Front seats Medium", "Level 2, hot", lblVentMed, 5);
        rowVentHigh = thresholdRow("Front seats High", "Level 3, the hottest days", lblVentHigh, 6);
        c.addView(rowVentLow);
        c.addView(rowVentMed);
        c.addView(rowVentHigh);

        c.addView(row("Default thresholds", "Puts every threshold back to its original value",
                CcncViews.button(this, "Reset", new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        save(current.withDefaultThresholds());
                        Toast.makeText(MainActivity.this, "Thresholds reset to defaults", Toast.LENGTH_SHORT).show();
                    }
                }), false));
        TextView note = CcncViews.text(this,
                "Seat and wheel heat already set by Bluelink or by hand is never turned down.", 14f, CcncLook.HINT, CcncLook.REGULAR);
        note.setPadding(0, d(14), 0, 0);
        c.addView(note);
        return c;
    }

    private View thresholdRow(String title, String sub, TextView value, final int which) {
        return row(title, sub, CcncViews.stepper(this, value, 96, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                save(current.withAdjustedThreshold(which, -1, latestMetric));
            }
        }, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                save(current.withAdjustedThreshold(which, 1, latestMetric));
            }
        }), false);
    }

    // ---- Startup Notice ----

    private View buildStartup() {
        LinearLayout c = column();
        swWelcome = new CcncViews.Switch(this, current.welcomeDismiss, new CcncViews.OnToggle() {
            @Override
            public void onToggle(boolean on) {
                save(current.withWelcomeDismiss(on));
            }
        });
        c.addView(row("Auto-dismiss startup notice",
                "Confirms the safety notice for you on start and when the screen wakes. Only in Park, once per start.",
                swWelcome, true));
        lblDelay = new TextView(this);
        rowDelay = row("Delay after wake", "Wait before confirming (0 = right away)",
                CcncViews.stepper(this, lblDelay, 110, new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        save(current.withWelcomeDelayMs(ComfortConfig.clamp(current.welcomeDelayMs - 200, 0, 10000)));
                    }
                }, new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        save(current.withWelcomeDelayMs(ComfortConfig.clamp(current.welcomeDelayMs + 200, 0, 10000)));
                    }
                }), false);
        c.addView(rowDelay);
        lblWelcomeMsg2 = new TextView(this);
        lblWelcomeTime2 = new TextView(this);
        c.addView(statusRow("Last result", lblWelcomeMsg2, lblWelcomeTime2));
        return c;
    }

    // ---- row builders ----

    private TextView section(String title) {
        TextView t = CcncViews.text(this, title, 16f, CcncLook.ACCENT, CcncLook.SEMIBOLD);
        t.setPadding(0, d(24), 0, d(4));
        return t;
    }

    /**
     * A settings row: title and description on the left, a control on the right, a hairline under it.
     * The returned view's tag is the description TextView. {@code tapToggles}: the whole row flips the control.
     */
    private View row(String title, String sub, final View control, boolean tapToggles) {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setMinimumHeight(d(80));
        r.setPadding(0, d(14), 0, d(14));
        LinearLayout text = new LinearLayout(this);
        text.setOrientation(LinearLayout.VERTICAL);
        text.addView(CcncViews.text(this, title, 20f, CcncLook.TEXT, CcncLook.SEMIBOLD));
        TextView subView = CcncViews.text(this, sub == null ? "" : sub, 14.5f, CcncLook.SUBTEXT, CcncLook.REGULAR);
        subView.setPadding(0, d(6), d(16), 0);
        subView.setMaxLines(2);
        subView.setEllipsize(TextUtils.TruncateAt.END);
        subView.setLineSpacing(d(2), 1f);
        if (sub == null || sub.isEmpty()) subView.setVisibility(View.GONE);
        text.addView(subView);
        r.addView(text, new LinearLayout.LayoutParams(0, -2, 1f));
        if (control != null) r.addView(control);
        if (tapToggles && control != null) {
            r.setClickable(true);
            r.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    control.performClick();
                }
            });
        }
        wrap.addView(r);
        wrap.addView(hairline());
        wrap.setTag(subView);
        return wrap;
    }

    /** a status line: what, the latest message under it, its time on the right */
    private View statusRow(String title, TextView msg, TextView time) {
        msg.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 15f);
        msg.setTextColor(CcncLook.SUBTEXT);
        msg.setTypeface(CcncLook.font(this, CcncLook.REGULAR));
        msg.setIncludeFontPadding(false);
        msg.setMaxLines(2);
        msg.setEllipsize(TextUtils.TruncateAt.END);
        msg.setPadding(0, d(6), d(16), 0);
        time.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 16f);
        time.setTextColor(CcncLook.SUBTEXT);
        time.setTypeface(CcncLook.font(this, CcncLook.NUMERIC));
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setMinimumHeight(d(76));
        r.setPadding(0, d(12), 0, d(12));
        LinearLayout text = new LinearLayout(this);
        text.setOrientation(LinearLayout.VERTICAL);
        text.addView(CcncViews.text(this, title, 20f, CcncLook.TEXT, CcncLook.SEMIBOLD));
        text.addView(msg);
        r.addView(text, new LinearLayout.LayoutParams(0, -2, 1f));
        r.addView(time);
        wrap.addView(r);
        wrap.addView(hairline());
        return wrap;
    }

    private View hairline() {
        View v = new View(this);
        v.setBackgroundColor(CcncLook.DIVIDER);
        v.setLayoutParams(new LinearLayout.LayoutParams(-1, Math.max(1, d(1))));
        return v;
    }

    // ---- state ----

    private void save(ComfortConfig next) {
        current = next;
        updateControls(next);
        if (engine != null) engine.applyUserConfig(next);
    }

    private void applyHardwareCapabilities() {
        boolean ventOk = latestCaps.isFrontVentSupported();
        boolean rlOk = latestCaps.isRearLeftHeatSupported();
        boolean rrOk = latestCaps.isRearRightHeatSupported();
        boolean anyRear = rlOk || rrOk;

        cellRearLeft.setVisibility(rlOk ? View.VISIBLE : View.GONE);
        cellRearRight.setVisibility(rrOk ? View.VISIBLE : View.GONE);

        rowVent.setVisibility(ventOk ? View.VISIBLE : View.GONE);
        lblOtherSeatsHeader.setText(anyRear ? "Other seats" : "Passenger seat");
        lblPassengerSub.setText(ventOk
                ? "Heating and ventilation, compared with the driver's level"
                : "Heating, compared with the driver's level");
        rowRearLeft.setVisibility(rlOk ? View.VISIBLE : View.GONE);
        rowRearRight.setVisibility(rrOk ? View.VISIBLE : View.GONE);

        int vis = ventOk ? View.VISIBLE : View.GONE;
        summerHeader.setVisibility(vis);
        rowVentLow.setVisibility(vis);
        rowVentMed.setVisibility(vis);
        rowVentHigh.setVisibility(vis);
    }

    private void render(ComfortEngine.Snapshot s) {
        lastSnap = s;
        if (engine == null || s.configSeq >= engine.getConfigSeq()) current = s.config;
        Map<String, String> r = s.readings;
        latestPresence = s.passengerPresence == null ? OccupantSignalProbe.PassengerPresence.UNAVAILABLE : s.passengerPresence;
        latestCabin = s.cabinState == null ? OccupantSignalProbe.CabinState.UNAVAILABLE : s.cabinState;
        OccupantSignalProbe.SeatCapabilities nextCaps = s.seatCaps == null ? OccupantSignalProbe.SeatCapabilities.UNKNOWN : s.seatCaps;
        latestMetric = s.metricUnits;
        if (!nextCaps.equals(latestCaps)) {
            latestCaps = nextCaps;
            applyHardwareCapabilities();
        }
        boolean ventOk = latestCaps.isFrontVentSupported();

        // outside temperature in the car's unit
        latestAmbientF = ComfortPolicy.readAmbientF(r);
        latestAmbientC = ComfortPolicy.readAmbientC(r);
        if (latestMetric) {
            lblTemp.setText(Float.isNaN(latestAmbientC) ? "--°C" : ComfortPolicy.formatTenths(latestAmbientC) + "°C");
            lblTempSub.setText(Float.isNaN(latestAmbientF) ? "Outside" : "Outside · " + Math.round(latestAmbientF) + "°F");
        } else {
            lblTemp.setText(Float.isNaN(latestAmbientF) ? "--°F" : Math.round(latestAmbientF) + "°F");
            lblTempSub.setText(Float.isNaN(latestAmbientC) ? "Outside" : "Outside · " + ComfortPolicy.formatTenths(latestAmbientC) + "°C");
        }

        // the car's state
        boolean evReady = r != null && "1".equals(r.get("hv.ready"));
        boolean charging = ComfortPolicy.isChargingActive(r);
        boolean cabinOn = ComfortPolicy.isBcmSeatClimateReady(r) || latestCabin.ignOn == 1;
        boolean evOff = r != null && "0".equals(r.get("hv.ready"));
        if (evReady) setChip(chipPower, "EV Ready", CcncLook.ON);
        else if (charging && cabinOn) setChip(chipPower, "Charging · ON", CcncLook.ON);
        else if (charging && latestCabin.ignOn == 0) setChip(chipPower, "Charging · ACC", CcncLook.VENT);
        else if (charging) setChip(chipPower, "Charging", CcncLook.VENT);
        else if (cabinOn) setChip(chipPower, "Cabin On", CcncLook.ACCENT);
        else setChip(chipPower, evOff ? "Standby" : "Power --", CcncLook.OFF);
        boolean inPark = r != null && "1".equals(r.get("gear.park"));
        boolean inDrive = r != null && "0".equals(r.get("gear.park"));
        setChip(chipGear, inPark ? "Park" : inDrive ? "Drive" : "Gear --", inPark ? CcncLook.ACCENT : CcncLook.OFF);
        setChip(chipLink, s.connected ? "Service connected" : "Service starting…", s.connected ? CcncLook.ON : CcncLook.OFF);

        // seats and wheel
        seatCell(cellDriver, r, "driver", ventOk);
        seatCell(cellPassenger, r, "passenger", ventOk);
        seatCell(cellRearLeft, r, "rear_left", false);
        seatCell(cellRearRight, r, "rear_right", false);
        String wh = r == null ? null : r.get("wheel_heat");
        boolean wheelKnown = "1".equals(wh) || "0".equals(wh);
        cellWheel.update("1".equals(wh) ? CcncViews.SeatCell.HEATING : CcncViews.SeatCell.IDLE, 1, wheelKnown);
        String fd = r == null ? null : r.get("front_defog");
        frontDefogOn = "1".equals(fd);
        btnFrontDefog.setText(frontDefogOn ? "Turn Off" : "Turn On");
        lblFrontDefogSub.setText(frontDefogOn ? "On. Stays on until you switch it off"
                : "0".equals(fd) ? "Off. Switches on with the car on (Ignition ON or EV Ready)"
                : "Not known yet. Switches on with the car on (Ignition ON or EV Ready)");
        String rd = r == null ? null : r.get("rear_defog");
        rearWindowOn = "1".equals(rd);
        btnRearWindow.setText(rearWindowOn ? "Turn Off" : "Turn On");
        lblRearWindowSub.setText(rearWindowOn ? "On, with the mirrors. The car switches it off after about 20 minutes"
                : "0".equals(rd) ? "Off. Switches on with the car on (Ignition ON or EV Ready)"
                : "Not known yet. Switches on with the car on (Ignition ON or EV Ready)");
        cellPassenger.setBadge(!latestPresence.available ? "" : latestPresence.occupied ? "Occupied" : "Empty");

        bindActivity(s.lastClimateStatus, lblClimateTime, lblClimateMsg);
        bindActivity(s.lastWelcomeStatus, lblWelcomeTime, lblWelcomeMsg);
        bindActivity(s.lastWelcomeStatus, lblWelcomeTime2, lblWelcomeMsg2);
        updateControls(current);
    }

    private void seatCell(CcncViews.SeatCell cell, Map<String, String> r, String key, boolean hasVent) {
        String hs = r == null ? null : r.get("seat_heat." + key);
        int heat = parseIntSafe(hs);
        int vent = hasVent ? parseIntSafe(r == null ? null : r.get("seat_vent." + key)) : 0;
        boolean known = heat >= 0;
        if (heat > 0) cell.update(CcncViews.SeatCell.HEATING, Math.min(3, heat), true);
        else if (vent > 0) cell.update(CcncViews.SeatCell.VENTING, Math.min(3, vent), true);
        else cell.update(CcncViews.SeatCell.IDLE, 0, known);
    }

    private void bindActivity(String raw, TextView time, TextView msg) {
        if (raw == null || raw.isEmpty()) {
            time.setText("");
            msg.setText("Nothing yet");
            return;
        }
        if (raw.startsWith("[") && raw.length() > 10 && raw.charAt(9) == ']') {
            time.setText(raw.substring(1, 6));   // HH:mm
            msg.setText(raw.substring(10).trim());
        } else {
            time.setText("");
            msg.setText(raw);
        }
    }

    private void updateControls(ComfortConfig c) {
        swWelcome.setQuiet(c.welcomeDismiss);
        rowDelay.setAlpha(c.welcomeDismiss ? 1f : 0.45f);
        lblDelay.setText(c.welcomeDelayMs == 0 ? "0 ms" : c.welcomeDelayMs + " ms");

        swClimate.setQuiet(c.climateEnabled);
        swFollow.setQuiet(c.followTemp);
        rowFollow.setAlpha(c.climateEnabled ? 1f : 0.45f);
        swWheel.setQuiet(c.wheelEnabled);
        swRearDefog.setQuiet(c.rearDefogEnabled);
        swFrontDefog.setQuiet(c.frontDefogEnabled);
        swCloseWindows.setQuiet(c.closeWindowsOnOff);
        swVent.setQuiet(c.ventEnabled);
        swToast.setQuiet(c.toastOnApply);

        optPassenger.setValue(c.passengerPolicy);
        swPassengerAuto.setQuiet(c.passengerAutoDetect);
        rowPassengerAuto.setAlpha(ComfortConfig.POLICY_OFF.equals(c.passengerPolicy) ? 0.45f : 1f);
        lblPassengerAutoSub.setText(latestPresence.available
                ? "Seat sensor: " + (latestPresence.occupied ? "occupied" : "empty") + ". Turns on if a passenger sits down later"
                : "Uses the seat and seat-belt sensors, and turns on if a passenger sits down later");
        optRearLeft.setValue(c.rearLeftPolicy);
        optRearRight.setValue(c.rearRightPolicy);
        optDriverSide.setValue(c.rightHandDrive ? "right" : "left");
        layoutSeats(c.rightHandDrive);

        String u = latestMetric ? "°C" : "°F";
        int[] heat = latestMetric ? new int[] { c.heatHighC, c.heatMedC, c.heatLowC } : new int[] { c.heatHighF, c.heatMedF, c.heatLowF };
        int wheel = latestMetric ? c.wheelC : c.wheelF;
        int[] vent = latestMetric ? new int[] { c.ventLowC, c.ventMedC, c.ventHighC } : new int[] { c.ventLowF, c.ventMedF, c.ventHighF };
        lblHeatHigh.setText(heat[0] + u);
        lblHeatMed.setText(heat[1] + u);
        lblHeatLow.setText(heat[2] + u);
        lblWheel.setText(wheel + u);
        lblRearDefog.setText((latestMetric ? c.rearDefogC : c.rearDefogF) + u);
        lblFrontDefog.setText((latestMetric ? c.frontDefogC : c.frontDefogF) + u);
        lblVentLow.setText(vent[0] + u);
        lblVentMed.setText(vent[1] + u);
        lblVentHigh.setText(vent[2] + u);
        float now = latestMetric ? latestAmbientC : latestAmbientF;
        scale.update(heat, c.wheelEnabled ? wheel : Integer.MIN_VALUE,
                latestCaps.isFrontVentSupported() && c.ventEnabled ? vent : new int[0], now, u);
    }

    // ---- helpers ----

    private static int parseIntSafe(String s) {
        if (s == null) return -1;
        try {
            return Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private int d(float dp) {
        return CcncViews.px(this, dp);
    }
}
