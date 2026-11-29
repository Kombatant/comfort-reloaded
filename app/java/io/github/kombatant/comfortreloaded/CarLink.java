package io.github.kombatant.comfortreloaded;

import android.content.Context;
import android.content.Intent;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The app's link to its UID-1000 daemon: {@code whoami}, {@code vehicle}, {@code vehicle-do}, {@code setting-get},
 * {@code setting-set}), answered by Comfort's own UID-1000 daemon ({@link WelcomeDaemon} /
 * {@link CarLinkServer}) over a private abstract Unix socket.
 *
 * Wire format:
 * request "LFD1", u32 argc, argc x (u32 len, UTF-8 bytes); reply 'O' text frames, then 'X' u32 code.
 * Little-endian u32s.
 */
public final class CarLink {
    /** NEMESIS package id */
    public static final String PACKAGE_ID = "comfort-reloaded";
    /** Android package of the Comfort Reloaded app */
    public static final String APP_PACKAGE = "io.github.kombatant.comfortreloaded";
    /** abstract-namespace socket the daemon listens on */
    public static final String SOCKET_NAME = "comfort-reloaded.carlink";
    /** sent by the app itself after its settings change (kept for ComfortService's receiver) */
    public static final String ACTION_STATE_CHANGED = "io.github.kombatant.comfortreloaded.STATE_CHANGED";

    /** a refusal or failure from the daemon (code != 0); the message is the daemon's text */
    public static final class CarLinkException extends IOException {
        public final int code;

        public CarLinkException(int code, String message) {
            super(message);
            this.code = code;
        }
    }

    public static final class Result {
        public int code = -1;
        public String text = "";
    }

    private int timeoutMs = 5000;

    private CarLink() {}

    public static CarLink connect() {
        return new CarLink();
    }

    public CarLink timeout(int ms) {
        timeoutMs = ms;
        return this;
    }

    /** true if the daemon answers */
    public boolean available() {
        try {
            return call("ping").code == 0;
        } catch (IOException e) {
            return false;
        }
    }

    /** the owner's saved settings (only the keys the owner changed; ComfortEngine.parseConfig adds defaults) */
    public JSONObject settings() throws IOException {
        String t = ok(call("setting-get")).trim();
        try {
            return new JSONObject(t.isEmpty() ? "{}" : t);
        } catch (JSONException e) {
            throw new IOException("settings aren't JSON: " + e.getMessage());
        }
    }

    /** saves all of the owner's values (replaces the file) */
    public void saveSettings(JSONObject values) throws IOException {
        ok(call("setting-set", values.toString()));
    }

    /** vehicle readings by name; each value is a number as text, or "-" when the car doesn't answer */
    public Map<String, String> vehicle(String... names) throws IOException {
        String[] args = new String[names.length + 1];
        args[0] = "vehicle";
        System.arraycopy(names, 0, args, 1, names.length);
        Map<String, String> out = new LinkedHashMap<String, String>();
        for (String l : ok(call(args)).split("\n")) {
            int sp = l.indexOf(' ');
            if (sp > 0) out.put(l.substring(0, sp), l.substring(sp + 1).trim());
        }
        return out;
    }

    /** a guarded vehicle command; a refusal throws CarLinkException with the reason, success returns "ok ..." */
    public String command(String name, String... args) throws IOException {
        String[] a = new String[args.length + 2];
        a[0] = "vehicle-do";
        a[1] = name;
        System.arraycopy(args, 0, a, 2, args.length);
        return ok(call(a)).trim();
    }

    /** the car's own on-screen notice (shown over any app, CarPlay and Android Auto too) */
    public static void toast(Context ctx, String text) {
        ctx.sendBroadcast(new Intent("com.hkmc.intent.action.TOAST")
                .putExtra("com.hkmc.intent.extra.TOAST_MESSAGE", text)
                .putExtra("com.hkmc.intent.extra.TOAST_POPUPSHOWING", true));
    }

    static String ok(Result r) throws CarLinkException {
        if (r.code != 0) {
            throw new CarLinkException(r.code,
                    r.text.trim().isEmpty() ? "comfort daemon: code " + r.code : r.text.trim());
        }
        return r.text;
    }

    /** one raw daemon op */
    public Result call(String... args) throws IOException {
        LocalSocket s = new LocalSocket();
        try {
            try {
                s.connect(new LocalSocketAddress(SOCKET_NAME, LocalSocketAddress.Namespace.ABSTRACT));
            } catch (IOException e) {
                throw new CarLinkException(-1, "Comfort daemon isn't running (NEMESIS service "
                        + PACKAGE_ID + "/comfortd)");
            }
            s.setSoTimeout(timeoutMs);
            OutputStream out = s.getOutputStream();
            out.write(encodeRequest(args));
            out.flush();
            return readReply(s.getInputStream());
        } finally {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
    }

    // ---- wire helpers shared with CarLinkServer ----

    static final int MAX_ARGS = 32;
    static final int MAX_ARG_BYTES = 64 * 1024;
    static final int MAX_REPLY_BYTES = 1 << 20;

    static byte[] encodeRequest(String[] args) throws IOException {
        ByteArrayOutputStream req = new ByteArrayOutputStream();
        req.write(new byte[] { 'L', 'F', 'D', '1' });
        u32(req, args.length);
        for (String a : args) {
            byte[] b = (a == null ? "" : a).getBytes("UTF-8");
            u32(req, b.length);
            req.write(b);
        }
        return req.toByteArray();
    }

    /** reads a request; null if it is malformed */
    static String[] decodeRequest(InputStream raw) throws IOException {
        DataInputStream in = new DataInputStream(raw);
        byte[] magic = new byte[4];
        in.readFully(magic);
        if (magic[0] != 'L' || magic[1] != 'F' || magic[2] != 'D' || magic[3] != '1') return null;
        int argc = readU32(in);
        if (argc < 1 || argc > MAX_ARGS) return null;
        String[] args = new String[argc];
        for (int i = 0; i < argc; i++) {
            int len = readU32(in);
            if (len < 0 || len > MAX_ARG_BYTES) return null;
            byte[] b = new byte[len];
            in.readFully(b);
            args[i] = new String(b, "UTF-8");
        }
        return args;
    }

    static void writeReply(OutputStream out, int code, String text) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] t = (text == null ? "" : text).getBytes("UTF-8");
        if (t.length > 0) {
            b.write('O');
            u32(b, t.length);
            b.write(t);
        }
        b.write('X');
        u32(b, 4);
        u32(b, code);
        out.write(b.toByteArray());
        out.flush();
    }

    static Result readReply(InputStream raw) throws IOException {
        DataInputStream in = new DataInputStream(raw);
        Result r = new Result();
        ByteArrayOutputStream text = new ByteArrayOutputStream();
        while (true) {
            int type = in.read();
            if (type < 0) break;
            int len = readU32(in);
            if (len < 0 || len > MAX_REPLY_BYTES) throw new IOException("comfort daemon: bad frame");
            byte[] data = new byte[len];
            in.readFully(data);
            if (type == 'O') {
                text.write(data);
            } else if (type == 'X' && len == 4) {
                r.code = (data[0] & 0xff) | (data[1] & 0xff) << 8 | (data[2] & 0xff) << 16 | (data[3] & 0xff) << 24;
                break;
            }
        }
        r.text = text.toString("UTF-8");
        return r;
    }

    private static int readU32(DataInputStream in) throws IOException {
        byte[] n = new byte[4];
        in.readFully(n);
        return (n[0] & 0xff) | (n[1] & 0xff) << 8 | (n[2] & 0xff) << 16 | (n[3] & 0xff) << 24;
    }

    private static void u32(ByteArrayOutputStream o, int v) {
        o.write(v & 0xff);
        o.write(v >> 8 & 0xff);
        o.write(v >> 16 & 0xff);
        o.write(v >> 24 & 0xff);
    }
}
