package io.github.kombatant.comfortreloaded;

import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.format.DateFormat;
import android.util.StateSet;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * ccNC-style views for Comfort's screen, drawn on Canvas so they look the same on any Gen5W firmware.
 * The background, top bar and pill switch follow ccnc-gen5w's dev.ccnc.common Bg / Chrome / Widgets.Switch
 * (MIT License, Copyright (c) 2026 Jacob Pantuso; full notice in THIRD_PARTY_NOTICES.md); the seat cells follow
 * its seat pop-up, with ccNC's seat / wheel icons taken from the installed ccNC Climate app (see {@link #icon}).
 */
final class CcncViews {
    private CcncViews() {}

    static int px(Context c, float dp) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp, c.getResources().getDisplayMetrics()));
    }

    static TextView text(Context c, String s, float sp, int color, int face) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setTypeface(CcncLook.font(c, face));
        t.setIncludeFontPadding(false);
        return t;
    }

    static GradientDrawable rounded(int fill, int stroke, int strokePx, float radiusPx) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(radiusPx);
        if (stroke != 0 && strokePx > 0) g.setStroke(strokePx, stroke);
        return g;
    }

    /** a pressable background: the fill, with ccNC's press tint over it */
    static Drawable pressable(int fill, int stroke, int strokePx, float radiusPx) {
        StateListDrawable s = new StateListDrawable();
        GradientDrawable pressed = rounded(blend(fill, CcncLook.PRESS), stroke, strokePx, radiusPx);
        s.addState(new int[] { android.R.attr.state_pressed }, pressed);
        s.addState(StateSet.WILD_CARD, rounded(fill, stroke, strokePx, radiusPx));
        return s;
    }

    /** {@code over} (with its alpha) painted on {@code base} */
    static int blend(int base, int over) {
        float a = ((over >>> 24) & 0xff) / 255f;
        int ba = (base >>> 24) & 0xff;
        int r = Math.round(((base >> 16) & 0xff) * (1 - a) + ((over >> 16) & 0xff) * a);
        int g = Math.round(((base >> 8) & 0xff) * (1 - a) + ((over >> 8) & 0xff) * a);
        int b = Math.round((base & 0xff) * (1 - a) + (over & 0xff) * a);
        int outA = Math.max(ba, (over >>> 24) & 0xff);
        return (outA << 24) | (r << 16) | (g << 8) | b;
    }

    // ---- full-screen background: the theme's wallpaper, or ccNC's gradient with two glows ----

    static final class Bg extends View {
        private final Paint base = new Paint(), glow1 = new Paint(Paint.ANTI_ALIAS_FLAG),
                glow2 = new Paint(Paint.ANTI_ALIAS_FLAG), shade = new Paint(), bmp = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final RectF dst = new RectF();
        private int drawnW = -1, drawnH = -1;
        private Bitmap wall;

        Bg(Context c) {
            super(c);
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight();
            if (w != drawnW || h != drawnH) {
                drawnW = w;
                drawnH = h;
                base.setShader(new LinearGradient(0, 0, w, h, CcncLook.BG, new float[] { 0f, 0.35f, 0.6f, 1f }, Shader.TileMode.CLAMP));
                glow1.setShader(new RadialGradient(w * 0.4f, -h * 0.1f, Math.max(w, h) * 0.5f,
                        CcncLook.GLOW1, CcncLook.GLOW1 & 0x00FFFFFF, Shader.TileMode.CLAMP));
                glow2.setShader(new RadialGradient(w * 0.8f, h * 0.3f, Math.max(w, h) * 0.32f,
                        CcncLook.GLOW2, CcncLook.GLOW2 & 0x00FFFFFF, Shader.TileMode.CLAMP));
                shade.setShader(new LinearGradient(0, h * 0.55f, 0, h,
                        CcncLook.SHADE & 0x00FFFFFF, CcncLook.SHADE, Shader.TileMode.CLAMP));
                wall = CcncLook.wallpaper(getContext());
            }
            if (wall != null) {
                float k = Math.max(w / (float) wall.getWidth(), h / (float) wall.getHeight());
                float bw = wall.getWidth() * k, bh = wall.getHeight() * k;
                dst.set((w - bw) / 2f, (h - bh) / 2f, (w + bw) / 2f, (h + bh) / 2f);
                c.drawBitmap(wall, null, dst, bmp);
                c.drawRect(0, 0, w, h, shade);
                return;
            }
            c.drawRect(0, 0, w, h, base);
            c.drawRect(0, 0, w, h, glow1);
            c.drawRect(0, 0, w, h, glow2);
            c.drawRect(0, 0, w, h, shade);
        }
    }

    // ---- top bar: title left, date centred, Bluetooth and clock right ----

    static final class TopBar extends View {
        private final Paint title = new Paint(Paint.ANTI_ALIAS_FLAG), date = new Paint(Paint.ANTI_ALIAS_FLAG),
                time = new Paint(Paint.ANTI_ALIAS_FLAG), ampm = new Paint(Paint.ANTI_ALIAS_FLAG), bt = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float dp;
        private String text;
        private final Runnable tick = new Runnable() {
            @Override
            public void run() {
                invalidate();
                postDelayed(this, 15000);
            }
        };

        TopBar(Context c, String text) {
            super(c);
            this.text = text;
            dp = c.getResources().getDisplayMetrics().density;
            float sp = c.getResources().getDisplayMetrics().scaledDensity;
            title.setTypeface(CcncLook.font(c, CcncLook.SEMIBOLD));
            title.setTextSize(20 * sp);
            date.setTypeface(CcncLook.font(c, CcncLook.SEMIBOLD));
            date.setTextSize(16 * sp);
            date.setTextAlign(Paint.Align.CENTER);
            time.setTypeface(CcncLook.font(c, CcncLook.SEMIBOLD));
            time.setTextSize(20 * sp);
            ampm.setTypeface(CcncLook.font(c, CcncLook.SEMIBOLD));
            ampm.setTextSize(10 * sp);
            bt.setStyle(Paint.Style.STROKE);
            bt.setStrokeWidth(1.6f * dp);
            bt.setStrokeJoin(Paint.Join.ROUND);
            bt.setStrokeCap(Paint.Cap.ROUND);
        }

        void setTitle(String t) {
            text = t;
            invalidate();
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            post(tick);
        }

        @Override
        protected void onDetachedFromWindow() {
            removeCallbacks(tick);
            super.onDetachedFromWindow();
        }

        @Override
        protected void onDraw(Canvas c) {
            int col = CcncLook.TEXT;
            title.setColor(col);
            date.setColor(col);
            time.setColor(col);
            ampm.setColor(col);
            bt.setColor(col);
            float w = getWidth(), h = getHeight(), base = h / 2f + 7 * dp;
            c.drawText(text == null ? "" : text, 32 * dp, base, title);
            Date now = new Date();
            Locale loc = Locale.getDefault();
            c.drawText(new SimpleDateFormat("EEE, MMM", loc).format(now) + ". " + new SimpleDateFormat("d", loc).format(now),
                    w / 2f, base, date);
            boolean h24 = DateFormat.is24HourFormat(getContext());
            String t = new SimpleDateFormat(h24 ? "H:mm" : "h:mm", loc).format(now);
            String ap = h24 ? "" : new SimpleDateFormat("a", Locale.US).format(now).toUpperCase(Locale.US);
            float right = w - 24 * dp, apW = ap.isEmpty() ? 0 : ampm.measureText(ap) + 3 * dp, tW = time.measureText(t);
            if (!ap.isEmpty()) c.drawText(ap, right - apW + 3 * dp, base, ampm);
            c.drawText(t, right - apW - tW, base, time);
            boolean btOn = false;
            try {
                BluetoothAdapter ad = BluetoothAdapter.getDefaultAdapter();
                btOn = ad != null && ad.isEnabled();
            } catch (Throwable ignored) {
            }
            if (btOn) {
                float cx = right - apW - tW - 20 * dp, cy = base - 7 * dp, s = 8 * dp;
                Path q = new Path();
                q.moveTo(cx - s * 0.55f, cy - s * 0.45f);
                q.lineTo(cx + s * 0.5f, cy + s * 0.45f);
                q.lineTo(cx, cy + s);
                q.lineTo(cx, cy - s);
                q.lineTo(cx + s * 0.5f, cy - s * 0.45f);
                q.lineTo(cx - s * 0.55f, cy + s * 0.45f);
                c.drawPath(q, bt);
            }
        }
    }

    // ---- back / home pill (bottom-left, as on every ccNC page) ----

    static View navPill(final Activity a) {
        LinearLayout pill = new LinearLayout(a);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setBackground(rounded(CcncLook.CARD, CcncLook.BORDER, 1, px(a, 14)));
        View back = new GlyphButton(a, Glyph.BACK);
        back.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                a.finish();
            }
        });
        View home = new GlyphButton(a, Glyph.HOME);
        home.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    a.startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                } catch (Throwable t) {
                    a.finish();
                }
            }
        });
        pill.addView(back, new LinearLayout.LayoutParams(0, -1, 1f));
        pill.addView(home, new LinearLayout.LayoutParams(0, -1, 1f));
        return pill;
    }

    static final class GlyphButton extends View {
        private final Glyph g;

        GlyphButton(Context c, int kind) {
            super(c);
            g = new Glyph(kind, CcncLook.TEXT, px(c, 1.8f));
            setClickable(true);
            setBackground(pressable(0, 0, 0, px(c, 14)));
        }

        @Override
        protected void onDraw(Canvas c) {
            int s = px(getContext(), 24);
            int l = (getWidth() - s) / 2, t = (getHeight() - s) / 2;
            g.setBounds(l, t, l + s, t + s);
            g.draw(c);
        }
    }

    // ---- line glyphs (24-unit viewport, thin strokes like ccNC's icons) ----

    static final class Glyph extends Drawable {
        /** the seat glyphs face right (heat / fan on the right of the seat): the car's left side; mirror for the right */
        static final int SEAT_HEAT = 1, SEAT_VENT = 2, WHEEL_HEAT = 3, BACK = 4, HOME = 5, MINUS = 6, PLUS = 7;
        private final int kind;
        private final float stroke;
        private final int color;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final RectF r = new RectF();

        Glyph(int kind, int color, float strokePx) {
            this.kind = kind;
            this.color = color;
            this.stroke = strokePx;
        }

        @Override
        public void draw(Canvas c) {
            Rect b = getBounds();
            float size = Math.min(b.width(), b.height());
            if (size <= 0) return;
            float s = size / 24f;
            c.save();
            c.translate(b.left + (b.width() - size) / 2f, b.top + (b.height() - size) / 2f);
            p.setColor(color);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(stroke);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
            path.reset();
            switch (kind) {
                case SEAT_HEAT:
                case SEAT_VENT:
                    seat(c, s, -2.5f);
                    if (kind == SEAT_HEAT) {
                        wave(c, s, 15.0f, 3.5f, 10.5f);
                        wave(c, s, 18.0f, 3.5f, 10.5f);
                        wave(c, s, 21.0f, 3.5f, 10.5f);
                    } else {
                        fan(c, s, 18.2f, 7.2f, 3.6f);
                    }
                    break;
                case WHEEL_HEAT:
                    c.drawCircle(12f * s, 15f * s, 7f * s, p);
                    c.drawCircle(12f * s, 15f * s, 2f * s, p);
                    c.drawLine(5.2f * s, 14.2f * s, 10f * s, 14.8f * s, p);
                    c.drawLine(18.8f * s, 14.2f * s, 14f * s, 14.8f * s, p);
                    c.drawLine(12f * s, 17f * s, 12f * s, 21.8f * s, p);
                    wave(c, s, 9f, 1.5f, 6.0f);
                    wave(c, s, 12f, 1.5f, 6.0f);
                    wave(c, s, 15f, 1.5f, 6.0f);
                    break;
                case BACK:
                    path.moveTo(15f * s, 4.5f * s);
                    path.lineTo(7.5f * s, 12f * s);
                    path.lineTo(15f * s, 19.5f * s);
                    c.drawPath(path, p);
                    break;
                case HOME:
                    path.moveTo(3.5f * s, 11.5f * s);
                    path.lineTo(12f * s, 4f * s);
                    path.lineTo(20.5f * s, 11.5f * s);
                    path.moveTo(6f * s, 9.5f * s);
                    path.lineTo(6f * s, 20f * s);
                    path.lineTo(18f * s, 20f * s);
                    path.lineTo(18f * s, 9.5f * s);
                    c.drawPath(path, p);
                    break;
                case MINUS:
                    c.drawLine(6f * s, 12f * s, 18f * s, 12f * s, p);
                    break;
                case PLUS:
                    c.drawLine(6f * s, 12f * s, 18f * s, 12f * s, p);
                    c.drawLine(12f * s, 6f * s, 12f * s, 18f * s, p);
                    break;
                default:
                    break;
            }
            c.restore();
        }

        /** a side-view car seat (headrest, backrest, cushion), shifted left by dx to make room for heat / fan */
        private void seat(Canvas c, float s, float dx) {
            float x = dx;
            r.set((7.2f + x) * s, 1.8f * s, (11.2f + x) * s, 5.0f * s);
            c.drawRoundRect(r, 1.4f * s, 1.4f * s, p);
            path.moveTo((7.6f + x) * s, 6.6f * s);
            path.lineTo((5.8f + x) * s, 15.6f * s);
            path.quadTo((5.4f + x) * s, 18.0f * s, (7.8f + x) * s, 18.0f * s);
            path.lineTo((16.2f + x) * s, 18.0f * s);
            path.quadTo((18.0f + x) * s, 18.0f * s, (18.0f + x) * s, 16.4f * s);
            path.quadTo((18.0f + x) * s, 14.6f * s, (16.2f + x) * s, 14.6f * s);
            path.lineTo((9.6f + x) * s, 14.6f * s);
            path.lineTo((11.0f + x) * s, 7.4f * s);
            path.quadTo((11.2f + x) * s, 6.2f * s, (10.0f + x) * s, 6.2f * s);
            path.quadTo((8.0f + x) * s, 6.2f * s, (7.6f + x) * s, 6.6f * s);
            c.drawPath(path, p);
            path.reset();
            c.drawLine((8.5f + x) * s, 18.0f * s, (7.5f + x) * s, 21.5f * s, p);
            c.drawLine((15.5f + x) * s, 18.0f * s, (16.5f + x) * s, 21.5f * s, p);
        }

        private void wave(Canvas c, float s, float x, float top, float bottom) {
            Path w = new Path();
            float h = (bottom - top) / 3f;
            w.moveTo(x * s, bottom * s);
            w.quadTo((x - 1.1f) * s, (bottom - h * 0.5f) * s, x * s, (bottom - h) * s);
            w.quadTo((x + 1.1f) * s, (bottom - h * 1.5f) * s, x * s, (bottom - 2 * h) * s);
            w.quadTo((x - 1.1f) * s, (bottom - h * 2.5f) * s, x * s, top * s);
            c.drawPath(w, p);
        }

        private void fan(Canvas c, float s, float cx, float cy, float rad) {
            c.drawCircle(cx * s, cy * s, 0.8f * s, p);
            for (int i = 0; i < 3; i++) {
                double a = Math.toRadians(-90 + i * 120);
                float bx = (float) (cx + Math.cos(a) * rad), by = (float) (cy + Math.sin(a) * rad);
                double a2 = a + Math.toRadians(70);
                float tx = (float) (cx + Math.cos(a2) * rad * 0.9), ty = (float) (cy + Math.sin(a2) * rad * 0.9);
                Path blade = new Path();
                blade.moveTo(cx * s, cy * s);
                blade.quadTo(bx * s, by * s, tx * s, ty * s);
                c.drawPath(blade, p);
            }
        }

        @Override
        public void setAlpha(int alpha) {
            p.setAlpha(alpha);
        }

        @Override
        public void setColorFilter(ColorFilter cf) {
            p.setColorFilter(cf);
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    // ---- pill switch ----

    interface OnToggle {
        void onToggle(boolean on);
    }

    static final class Switch extends View {
        private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG), thumb = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final int pad;
        private boolean on;
        private final OnToggle listener;

        Switch(Context c, boolean on, OnToggle l) {
            super(c);
            this.on = on;
            this.listener = l;
            pad = px(c, 3);
            setOnClickListener(new OnClickListener() {
                @Override
                public void onClick(View v) {
                    Switch.this.on = !Switch.this.on;
                    invalidate();
                    if (listener != null) listener.onToggle(Switch.this.on);
                }
            });
        }

        /** from the saved settings: no callback */
        void setQuiet(boolean value) {
            if (on != value) {
                on = value;
                invalidate();
            }
        }

        @Override
        protected void onMeasure(int w, int h) {
            setMeasuredDimension(resolveSize(px(getContext(), 54), w), resolveSize(px(getContext(), 30), h));
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight();
            rect.set(0, 0, w, h);
            track.setColor(on ? CcncLook.ACCENT_DIM : CcncLook.alpha(CcncLook.OFF, CcncLook.LIGHT ? 0x8C : 0x66));
            c.drawRoundRect(rect, h / 2f, h / 2f, track);
            int s = h - pad * 2;
            int left = on ? w - pad - s : pad;
            thumb.setColor(on ? CcncLook.ACCENT : CcncLook.LIGHT ? 0xFFFFFFFF : 0xFFDDE3E8);
            rect.set(left, pad, left + s, pad + s);
            c.drawOval(rect, thumb);
        }
    }

    // ---- option selector (Off / −1 Step / Match) ----

    interface OnPick {
        void onPick(String value);
    }

    static final class Options extends LinearLayout {
        private final String[][] options;
        private final TextView[] cells;
        private String value;

        Options(Context c, String[][] options, String value, final OnPick l) {
            super(c);
            this.options = options;
            this.value = value;
            setOrientation(HORIZONTAL);
            setBackground(rounded(CcncLook.CARD, CcncLook.BORDER, 1, px(c, 22)));
            setPadding(px(c, 3), px(c, 3), px(c, 3), px(c, 3));
            cells = new TextView[options.length];
            for (int i = 0; i < options.length; i++) {
                final String v = options[i][0];
                TextView t = text(c, options[i][1], 16f, CcncLook.SUBTEXT, CcncLook.REGULAR);
                t.setGravity(Gravity.CENTER);
                t.setPadding(px(c, 18), 0, px(c, 18), 0);
                t.setMinWidth(px(c, 92));
                t.setClickable(true);
                t.setOnClickListener(new OnClickListener() {
                    @Override
                    public void onClick(View x) {
                        setValue(v);
                        if (l != null) l.onPick(v);
                    }
                });
                cells[i] = t;
                addView(t, new LayoutParams(-2, px(c, 40)));
            }
            paint();
        }

        void setValue(String v) {
            if (v != null && !v.equals(value)) {
                value = v;
                paint();
            }
        }

        private void paint() {
            for (int i = 0; i < cells.length; i++) {
                boolean sel = options[i][0].equals(value);
                cells[i].setTextColor(sel ? CcncLook.TEXT : CcncLook.SUBTEXT);
                cells[i].setTypeface(CcncLook.font(getContext(), sel ? CcncLook.SEMIBOLD : CcncLook.REGULAR));
                cells[i].setBackground(sel
                        ? rounded(CcncLook.ACCENT_DIM, 0, 0, px(getContext(), 19))
                        : pressable(0, 0, 0, px(getContext(), 19)));
            }
        }
    }

    // ---- stepper: [−] value [+] ----

    static LinearLayout stepper(Context c, TextView value, int minWidthDp, View.OnClickListener minus, View.OnClickListener plus) {
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.addView(roundButton(c, Glyph.MINUS, minus), new LinearLayout.LayoutParams(px(c, 46), px(c, 46)));
        value.setTextColor(CcncLook.TEXT);
        value.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f);
        value.setTypeface(CcncLook.font(c, CcncLook.NUMERIC));
        value.setGravity(Gravity.CENTER);
        value.setSingleLine(true);
        value.setMinWidth(px(c, minWidthDp));
        box.addView(value);
        box.addView(roundButton(c, Glyph.PLUS, plus), new LinearLayout.LayoutParams(px(c, 46), px(c, 46)));
        return box;
    }

    static View roundButton(Context c, int glyph, View.OnClickListener click) {
        GlyphButton b = new GlyphButton(c, glyph);
        b.setBackground(pressable(CcncLook.CARD, CcncLook.BORDER, 1, px(c, 23)));
        b.setOnClickListener(click);
        return b;
    }

    /** a text button: card fill, accent text (the ccNC look for an action in a settings row) */
    static TextView button(Context c, String label, View.OnClickListener click) {
        TextView t = text(c, label, 17f, CcncLook.ACCENT, CcncLook.SEMIBOLD);
        t.setGravity(Gravity.CENTER);
        t.setPadding(px(c, 24), 0, px(c, 24), 0);
        t.setMinWidth(px(c, 140));
        t.setMinHeight(px(c, 46));
        t.setBackground(pressable(CcncLook.CARD, CcncLook.BORDER, 1, px(c, 23)));
        t.setClickable(true);
        t.setOnClickListener(click);
        return t;
    }

    // ---- seat / wheel icons: ccNC's, borrowed from the installed ccNC Climate app at run time ----
    // They're Hyundai/Kia artwork (ccNC takes them from a ccNC firmware image, outside its MIT licence), so
    // Comfort doesn't ship them, like the fonts and wallpapers in CcncLook. Without ccNC: Comfort's own Glyph.

    static final int ICON_SEAT_HEAT = 0, ICON_SEAT_VENT = 1, ICON_WHEEL_HEAT = 2;
    /** ccNC Climate's assets, by Comfort's left / right side: ccNC's "_r" seats have the heat / fan on the right
     *  of the seat (towards the middle from the car's left side), so the left side uses them */
    private static final String[] ICON_ASSETS = {
            "clm_ic_seat_heat_r", "clm_ic_seat_heat_l", "clm_ic_seat_vent_r", "clm_ic_seat_vent_l", "clm_ic_sw_heat" };
    /** the seat icons are in ccNC Climate only; the wheel's is also in Home */
    private static final String[] ICON_PACKAGES = { "dev.ccnc.climate", "dev.ccnc.home" };
    private static final Bitmap[] icons = new Bitmap[ICON_ASSETS.length];
    private static final boolean[] iconTried = new boolean[ICON_ASSETS.length];

    /** ccNC's icon for the seat's side of the car (left: heat / fan towards the middle), cropped to the
     *  artwork; null when ccNC isn't installed or doesn't have it */
    static synchronized Bitmap icon(Context c, int kind, boolean rightSide) {
        int i = kind == ICON_WHEEL_HEAT ? 4 : kind * 2 + (rightSide ? 1 : 0);
        if (!iconTried[i]) {
            iconTried[i] = true;
            icons[i] = borrowIcon(c, "ccnc/climate/" + ICON_ASSETS[i] + ".png");
        }
        return icons[i];
    }

    private static Bitmap borrowIcon(Context c, String path) {
        for (String pkg : ICON_PACKAGES) {
            InputStream in = null;
            try {
                in = c.createPackageContext(pkg, Context.CONTEXT_IGNORE_SECURITY).getAssets().open(path);
                Bitmap b = trim(BitmapFactory.decodeStream(in));
                if (b != null) return b;
            } catch (Throwable ignored) {
            } finally {
                if (in != null) try { in.close(); } catch (Throwable ignored) {}
            }
        }
        return null;
    }

    /** the bitmap without its transparent margin, so the icons are sized by their drawing; null if empty */
    private static Bitmap trim(Bitmap b) {
        if (b == null) return null;
        int w = b.getWidth(), h = b.getHeight();
        int[] px = new int[w * h];
        b.getPixels(px, 0, w, 0, 0, w, h);
        int left = w, top = h, right = -1, bottom = -1;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                if ((px[y * w + x] >>> 24) == 0) continue;
                if (x < left) left = x;
                if (x > right) right = x;
                if (y < top) top = y;
                bottom = y;
            }
        }
        if (right < 0) return null;
        if (left == 0 && top == 0 && right == w - 1 && bottom == h - 1) return b;
        return Bitmap.createBitmap(b, left, top, right - left + 1, bottom - top + 1);
    }

    // ---- seat cell: as in ccNC's seat pop-up (icon, three level bars, outlined in heat / vent colour) ----

    static final class SeatCell extends View {
        static final int IDLE = 0, HEATING = 1, VENTING = 2;
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), edge = new Paint(Paint.ANTI_ALIAS_FLAG),
                bar = new Paint(Paint.ANTI_ALIAS_FLAG), label = new Paint(Paint.ANTI_ALIAS_FLAG), badge = new Paint(Paint.ANTI_ALIAS_FLAG),
                art = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final RectF r = new RectF();
        private final String title;
        private final boolean wheel;
        private boolean rightSide;
        private int tint;
        private Glyph glyph;
        private int mode = IDLE, level;
        private boolean known;
        private String badgeText = "";

        /** rightSide: the seat is on the car's right, so it gets the mirrored icon; ignored for the wheel */
        SeatCell(Context c, String title, boolean wheel, boolean rightSide) {
            super(c);
            this.title = title;
            this.wheel = wheel;
            this.rightSide = rightSide;
            float sp = c.getResources().getDisplayMetrics().scaledDensity;
            label.setTypeface(CcncLook.font(c, CcncLook.SEMIBOLD));
            label.setTextSize(16 * sp);
            label.setTextAlign(Paint.Align.CENTER);
            badge.setTypeface(CcncLook.font(c, CcncLook.REGULAR));
            badge.setTextSize(13 * sp);
            badge.setTextAlign(Paint.Align.CENTER);
            edge.setStyle(Paint.Style.STROKE);
        }

        /** front seats swap sides with the driver's-seat setting */
        void setRightSide(boolean v) {
            if (rightSide != v) {
                rightSide = v;
                invalidate();
            }
        }

        /** mode IDLE / HEATING / VENTING, level 0-3; known=false shows the bars as "no reading" */
        void update(int mode, int level, boolean known) {
            if (this.mode == mode && this.level == level && this.known == known) return;
            this.mode = mode;
            this.level = level;
            this.known = known;
            invalidate();
        }

        void setBadge(String text) {
            String t = text == null ? "" : text;
            if (!t.equals(badgeText)) {
                badgeText = t;
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), dp = getResources().getDisplayMetrics().density;
            int active = mode == HEATING ? CcncLook.HEAT : mode == VENTING ? CcncLook.VENT : 0;
            r.set(dp, dp, w - dp, h - dp);
            fill.setColor(CcncLook.CARD);
            c.drawRoundRect(r, 14 * dp, 14 * dp, fill);
            edge.setStrokeWidth((active != 0 ? 1.6f : 1f) * dp);
            edge.setColor(active != 0 ? active : CcncLook.BORDER);
            c.drawRoundRect(r, 14 * dp, 14 * dp, edge);

            label.setColor(CcncLook.TEXT);
            c.drawText(title, w / 2f, 30 * dp, label);
            if (!badgeText.isEmpty()) {
                badge.setColor(CcncLook.HINT);
                c.drawText(badgeText, w / 2f, 48 * dp, badge);
            }

            int kind = wheel ? ICON_WHEEL_HEAT : mode == VENTING ? ICON_SEAT_VENT : ICON_SEAT_HEAT;
            Bitmap icon = icon(getContext(), kind, rightSide);
            float cy = h - 62 * dp;
            if (icon != null) {
                if (art.getColorFilter() == null || tint != CcncLook.TEXT) {
                    tint = CcncLook.TEXT;
                    art.setColorFilter(new PorterDuffColorFilter(tint, PorterDuff.Mode.SRC_IN));
                }
                // same height for every icon, centred where the 40 dp glyph sits
                float ih = 34 * dp, iw = ih * icon.getWidth() / icon.getHeight();
                r.set(w / 2f - iw / 2f, cy - ih / 2f, w / 2f + iw / 2f, cy + ih / 2f);
                c.drawBitmap(icon, null, r, art);
            } else {
                // no ccNC: Comfort's own line glyph, mirrored for a seat on the car's right
                int gk = kind == ICON_WHEEL_HEAT ? Glyph.WHEEL_HEAT : kind == ICON_SEAT_VENT ? Glyph.SEAT_VENT : Glyph.SEAT_HEAT;
                if (glyph == null || glyph.kind != gk || glyph.color != CcncLook.TEXT) {
                    glyph = new Glyph(gk, CcncLook.TEXT, 1.6f * dp);
                }
                int gs = Math.round(40 * dp), gl = Math.round(w / 2f - gs / 2f), gt = Math.round(cy - gs / 2f);
                glyph.setBounds(gl, gt, gl + gs, gt + gs);
                boolean mirror = rightSide && !wheel;
                if (mirror) {
                    c.save();
                    c.scale(-1f, 1f, w / 2f, cy);
                }
                glyph.draw(c);
                if (mirror) c.restore();
            }

            int bars = wheel ? 1 : 3;
            float bw = (wheel ? 40 : 20) * dp, gap = 6 * dp, bh = 4 * dp;
            float total = bars * bw + (bars - 1) * gap, x = w / 2f - total / 2f, y = h - 22 * dp;
            for (int i = 0; i < bars; i++) {
                boolean lit = known && active != 0 && level > i;
                bar.setColor(lit ? active : (known ? CcncLook.idle() : CcncLook.alpha(CcncLook.idle(), 0x18)));
                r.set(x, y, x + bw, y + bh);
                c.drawRoundRect(r, bh / 2f, bh / 2f, bar);
                x += bw + gap;
            }
        }
    }

    // ---- temperature scale for the thresholds page ----

    static final class Scale extends View {
        private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG), tick = new Paint(Paint.ANTI_ALIAS_FLAG),
                txt = new Paint(Paint.ANTI_ALIAS_FLAG), pin = new Paint(Paint.ANTI_ALIAS_FLAG), pinTxt = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private int[] heat = new int[0], vent = new int[0];
        private int wheel = Integer.MIN_VALUE;
        private float now = Float.NaN;
        private String unit = "°F";

        Scale(Context c) {
            super(c);
            float sp = c.getResources().getDisplayMetrics().scaledDensity;
            txt.setTypeface(CcncLook.font(c, CcncLook.REGULAR));
            txt.setTextSize(13 * sp);
            txt.setTextAlign(Paint.Align.CENTER);
            pinTxt.setTypeface(CcncLook.font(c, CcncLook.SEMIBOLD));
            pinTxt.setTextSize(15 * sp);
            pinTxt.setTextAlign(Paint.Align.CENTER);
        }

        /** thresholds in the car's unit: heat high/med/low, wheel, vent low/med/high (vent may be empty) */
        void update(int[] heat, int wheel, int[] vent, float now, String unit) {
            this.heat = heat;
            this.wheel = wheel;
            this.vent = vent;
            this.now = now;
            this.unit = unit;
            invalidate();
        }

        @Override
        protected void onMeasure(int w, int h) {
            setMeasuredDimension(MeasureSpec.getSize(w), px(getContext(), 92));
        }

        @Override
        protected void onDraw(Canvas c) {
            float dp = getResources().getDisplayMetrics().density;
            float w = getWidth(), pad = 24 * dp, y = 50 * dp, bh = 6 * dp;
            int lo = Integer.MAX_VALUE, hi = Integer.MIN_VALUE;
            for (int v : heat) { lo = Math.min(lo, v); hi = Math.max(hi, v); }
            for (int v : vent) { lo = Math.min(lo, v); hi = Math.max(hi, v); }
            if (wheel != Integer.MIN_VALUE) { lo = Math.min(lo, wheel); hi = Math.max(hi, wheel); }
            if (lo == Integer.MAX_VALUE) return;
            if (!Float.isNaN(now)) { lo = Math.min(lo, Math.round(now)); hi = Math.max(hi, Math.round(now)); }
            float span = Math.max(10, hi - lo);
            float min = lo - span * 0.12f, max = hi + span * 0.12f;
            int coldHi = heat.length > 0 ? max(heat) : lo;
            int warmLo = vent.length > 0 ? min(vent) : Math.round(max);
            float xCold = xOf(coldHi, min, max, pad, w), xWarm = xOf(warmLo, min, max, pad, w);
            int idle = CcncLook.idle();
            float fc = clamp01((xCold - pad) / (w - 2 * pad)), fw = clamp01((xWarm - pad) / (w - 2 * pad));
            float[] stops = { 0f, fc, fc + 0.04f, fw - 0.04f, fw, 1f };
            for (int i = 1; i < stops.length; i++) stops[i] = Math.max(stops[i - 1], clamp01(stops[i]));   // must not decrease
            track.setShader(new LinearGradient(pad, 0, w - pad, 0,
                    new int[] { CcncLook.HEAT, CcncLook.alpha(CcncLook.HEAT, 0x70), idle, idle, CcncLook.alpha(CcncLook.VENT, 0x70), CcncLook.VENT },
                    stops, Shader.TileMode.CLAMP));
            r.set(pad, y - bh / 2f, w - pad, y + bh / 2f);
            c.drawRoundRect(r, bh / 2f, bh / 2f, track);
            for (int v : heat) mark(c, v, min, max, pad, w, y, CcncLook.HEAT, dp);
            if (wheel != Integer.MIN_VALUE) mark(c, wheel, min, max, pad, w, y, CcncLook.alpha(CcncLook.HEAT, 0xB0), dp);
            for (int v : vent) mark(c, v, min, max, pad, w, y, CcncLook.VENT, dp);
            if (!Float.isNaN(now)) {
                float x = xOf(now, min, max, pad, w);
                pin.setColor(CcncLook.TEXT);
                c.drawCircle(x, y, 8 * dp, pin);
                pin.setColor(CcncLook.ACCENT);
                c.drawCircle(x, y, 5 * dp, pin);
                pinTxt.setColor(CcncLook.TEXT);
                c.drawText("Now " + Math.round(now) + unit, x, y - 18 * dp, pinTxt);
            }
        }

        private void mark(Canvas c, int v, float min, float max, float pad, float w, float y, int color, float dp) {
            float x = xOf(v, min, max, pad, w);
            tick.setColor(color);
            tick.setStrokeWidth(2 * dp);
            c.drawLine(x, y - 9 * dp, x, y + 9 * dp, tick);
            txt.setColor(CcncLook.SUBTEXT);
            c.drawText(v + "°", x, y + 28 * dp, txt);
        }

        private static float xOf(float v, float min, float max, float pad, float w) {
            return pad + (v - min) / (max - min) * (w - 2 * pad);
        }

        private static float clamp01(float f) {
            return Math.max(0f, Math.min(1f, f));
        }

        private static int max(int[] a) {
            int m = Integer.MIN_VALUE;
            for (int v : a) m = Math.max(m, v);
            return m;
        }

        private static int min(int[] a) {
            int m = Integer.MAX_VALUE;
            for (int v : a) m = Math.min(m, v);
            return m;
        }
    }

}
